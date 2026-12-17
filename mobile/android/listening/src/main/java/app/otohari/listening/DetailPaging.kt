package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.DetailSequence
import app.otohari.core.SwipePage
import app.otohari.core.pin
import app.otohari.core.PlayerPane
import app.otohari.playback.LibraryPlayer

/** Match a preview line back to the containing LazyColumn when moving across several detail pages. */
internal fun lineKey(shelf: String, line: Int) = "shelf:$line:$shelf"

internal class ShelfPosition(private val start: Int, private val width: Int, private val initial: Int) {
    fun returning(scroll: LazyListState, index: Int): LazyListState =
        if (index / width == initial / width) scroll else LazyListState(start + index / width)

    companion object {
        fun capture(scroll: LazyListState, shelf: String, width: Int, index: Int): ShelfPosition? {
            val line = index / width
            val row = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.key == lineKey(shelf, line) } ?: return null
            return ShelfPosition(row.index - line, width, index)
        }
    }
}

@Composable
internal fun DetailControls(run: DetailSequence, refocus: Int, move: (Int) -> Unit,
                            loading: Boolean, moreLabel: String, load: () -> Unit, restored: () -> Unit) {
    val previous = remember { FocusRequester() }
    val next = remember { FocusRequester() }
    val kind = run.current.label.lowercase()
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        if (run.previous != null) Box(Modifier.focusRequester(previous)) {
            Key("‹ Previous $kind") { move(-1) }
        }
        Text("${run.position + 1} of ${run.size}" + if (run.request != null) "+" else "", color = muted)
        if (run.next != null) Box(Modifier.focusRequester(next)) {
            Key("Next $kind ›") { move(1) }
        } else if (run.request != null) {
            if (loading) Text("Loading more…", color = muted)
            else Box(Modifier.focusRequester(next)) { Key(moreLabel, click = load) }
        }
    }
    // Keep the forward focus intent across a slow page boundary.
    val waiting = refocus > 0 && run.next == null && loading
    if (refocus != 0 && !waiting) LaunchedEffect(run.current.key, refocus) {
        withFrameNanos { }
        if (run.previous == null || refocus > 0 && (run.next != null || run.request != null)) next.requestFocus() else previous.requestFocus()
        restored()
    }
}

/** Keep this state outside the keyed song list so replacing a page doesn't cancel its entrance. */
@Composable
internal fun Modifier.detailSwipe(run: DetailSequence?, albumTurn: AlbumTurn? = null, move: (Int) -> Unit): Modifier {
    if (run == null) return this
    val page = SwipePage(run.current.key, run.current.label.lowercase(), run.previous != null, run.next != null)
    // Keep the mini-player and tabs anchored below the moving album list.
    val region = if (albumTurn != null && run.current.kind == app.otohari.core.Kind.Album) remember { DragRegion() } else null
    return pageSwipe(page, region = region, move = move) { step ->
        SwipeTarget.Detail(if (step == 1) requireNotNull(run.next) else requireNotNull(run.previous), albumTurn)
    }
}

@Composable
internal fun Modifier.trackSwipe(library: LibraryPlayer, touch: Boolean): Modifier {
    if (!touch) return this
    val player = library.player
    val token by library.occurrence.collectAsState()
    val origin = token
    val index = player.currentMediaItemIndex
    val order by library.upcoming.collectAsState()
    val count = order.count
    val paged by library.hasMoreSongs.collectAsState()
    val autoplay by library.preferences.autoplay.collectAsState()
    val wrap = repeatMode(player) == androidx.media3.common.Player.REPEAT_MODE_ALL && count > 1
    val station by library.stationStatus.collectAsState()
    val forward = paged && library.canPageForward || autoplay && library.canAutoplayNext ||
        station != null && library.canRequestStationNext
    if ((count < 2 && !forward) || index !in 0 until count) return this
    val page = SwipePage(origin.toString(), "track", wrap || index > 0, wrap || forward || index < count - 1)
    return pageSwipe(page, region = remember { DragRegion() }, move = { step ->
        if (library.occurrence.value == origin) {
            if (step == 1) library.next() else player.seekToPreviousMediaItem()
        }
    }) { step -> SwipeTarget.Song(step) }
}

// Media3 sees only the loaded window. LibraryPlayer.next() must page before wrapping.
internal fun LibraryPlayer.swipeNeighbor(step: Int): app.otohari.core.Pin? {
    if (step == 1 && nextNeedsRequest) return null
    val neighbor = if (step == 1) player.nextMediaItemIndex else player.previousMediaItemIndex
    return queue.getOrNull(neighbor)?.pin()
}

@Composable
private fun Modifier.pageSwipe(page: SwipePage, region: DragRegion? = null, move: (Int) -> Unit,
                               preview: (Int) -> SwipeTarget): Modifier {
    val current by rememberUpdatedState(page)
    return semantics {
        customActions = buildList {
            if (page.previous) add(CustomAccessibilityAction("Previous " + page.label) { move(-1); true })
            if (page.next) add(CustomAccessibilityAction("Next " + page.label) { move(1); true })
        }
    }.dragPage(page.id, region = region, target = preview, accepts = { current.accepts(page.id, it) }, move = move)
}

// A parent observes unconsumed vertical drags. Sliders, dials and scrollable children get first refusal.
@Composable
internal fun Modifier.playerSwipe(pane: PlayerPane, enabled: Boolean, move: (PlayerPane) -> Unit): Modifier {
    if (!enabled) return this
    fun destination(step: Int) = if (step == 1) pane.up else pane.down
    return dragPage(pane, vertical = true, target = { SwipeTarget.Player(requireNotNull(destination(it))) },
        accepts = { destination(it) != null }, move = { destination(it)?.let(move) })
}
