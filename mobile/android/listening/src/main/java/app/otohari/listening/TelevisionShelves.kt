package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import app.otohari.playback.LibraryPlayer
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel

// A new dialog window can start in touch mode even when a remote opened it.
@Composable
internal fun RemoteDialogAction(label: String, initial: Boolean = false, click: () -> Unit) {
    val focus = remember { FocusRequester() }
    Box(Modifier.focusProperties { canFocus = true }.focusRequester(focus)) { Key(label, click = click) }
    LaunchedEffect(initial) {
        if (initial) {
            withFrameNanos { }
            focus.requestFocus()
        }
    }
}

@Composable
internal fun RemoteQueueActions(initial: Boolean, add: (QueuePlacement) -> Unit) {
    val language = LocalLanguage.current.active
    RemoteDialogAction(language[InterfaceLabel.AlbumNext], initial) { add(QueuePlacement.Next) }
    RemoteDialogAction(language[InterfaceLabel.AddToUpNext]) { add(QueuePlacement.UpNext) }
    RemoteDialogAction(language[InterfaceLabel.AlbumQueueEnd]) { add(QueuePlacement.End) }
}

/** Keep the original destination even if the player switches while the menu is visible. */
internal class RemoteQueueTarget(private val player: LibraryPlayer) {
    private val origin = player.manualQueueID
    var changed by mutableStateOf(false)
        private set

    @Composable
    fun Choices(tracks: List<Track>, close: () -> Unit) {
        if (origin == null) return
        if (changed) Text(LocalLanguage.current.active[InterfaceLabel.QueueUnavailable])
        else RemoteQueueActions(initial = false) { placement ->
            if (player.enqueueQuick(origin, tracks, placement)) close()
            else changed = true
        }
    }
}

/** Keep the shelf mounted so Back and queue edits return to the same card. */
@Composable
internal fun ShelfSongMenu(player: LibraryPlayer, track: Track, compact: Boolean = false, options: (Track) -> Unit) {
    val language = LocalLanguage.current.active
    var origin by remember(track.id) { mutableStateOf<Long?>(null) }
    var stale by remember(track.id) { mutableStateOf(false) }
    val more = language[InterfaceLabel.More]
    var queued by remember(track.id) { mutableStateOf(false) }
    if (queued) LaunchedEffect(track.id) {
        kotlinx.coroutines.delay(2200)
        queued = false
    }
    val label = when {
        queued -> language[InterfaceLabel.SongQueued]
        compact -> language[InterfaceLabel.MorePick]
        else -> more
    }
    LabeledKey(label, more + " · " + track.title) {
        queued = false
        stale = false
        origin = player.manualQueueID
        if (origin == null) options(track)
    }
    val queue = origin ?: return
    fun add(placement: QueuePlacement) {
        if (origin == null || stale) return
        if (player.enqueueQuick(queue, track, placement)) {
            queued = true
            origin = null
        } else stale = true
    }
    AlertDialog(onDismissRequest = { origin = null },
        title = { Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(track.artist, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (stale) Text(language[InterfaceLabel.QueueUnavailable])
                else RemoteQueueActions(initial = true, add = ::add)
                RemoteDialogAction(language[InterfaceLabel.SongOptions]) { origin = null; options(track) }
            }
        }, confirmButton = {
            RemoteDialogAction(language[InterfaceLabel.Close], stale) { origin = null }
        })
}

/** Keep each shelf a single vertical stop with its own horizontal scroll position. */
@Composable
internal fun TelevisionShelf(
    session: DroppedNeedle.Session, picks: List<Pick>, model: HomeModel,
    showPin: Boolean = true, songMenu: (@Composable (Track) -> Unit)? = null,
    playMix: ((List<Track>) -> Unit)? = null,
    restoreKey: String? = null, onRestored: () -> Unit = {},
    manage: ((Pin) -> Unit)? = null, select: (Int, Pin) -> Unit
) {
    val target = if (restoreKey == null) -1 else picks.indexOfFirst { it.pin.key == restoreKey }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = target.coerceAtLeast(0))
    val requester = remember { FocusRequester() }
    // A retained row may be scrolled several screens away from the selected sibling.
    LaunchedEffect(restoreKey, target) {
        if (restoreKey == null) return@LaunchedEffect
        if (target < 0) onRestored()
        else if (state.layoutInfo.visibleItemsInfo.none { it.index == target }) state.scrollToItem(target)
    }
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 6.dp)) {
        itemsIndexed(picks) { index, pick ->
            val pin = pick.pin
            val collage = pick.art.parts.ifEmpty { model.gallery.art(pin.key).parts }
            val cover = when (pin.kind) {
                Kind.Album -> pin.id
                Kind.Track -> pin.albumId
                else -> pick.tracks.firstOrNull { it.albumId.isNotBlank() }?.albumId.orEmpty()
            }
            if (index == target) LaunchedEffect(restoreKey) {
                withFrameNanos { }
                requester.requestFocus()
                onRestored()
            }
            var focused by remember(pin.key) { mutableStateOf(false) }
            Column(Modifier.width(148.dp)) {
                Surface(onClick = { select(index, pin) }, shape = RoundedCornerShape(16.dp),
                    color = if (focused) lime else panel, modifier = (if (index == target) Modifier.focusRequester(requester) else Modifier).onFocusChanged { focused = it.isFocused }) {
                    Column(Modifier.fillMaxWidth().padding(6.dp)) {
                        if (pin.catalogOnly) Cover(session, "", Modifier.fillMaxWidth().aspectRatio(1f), tile = pin.catalogTile)
                        else if (pin.kind == Kind.Artist) Cover(session, pin.id, Modifier.fillMaxWidth().aspectRatio(1f), artist = pin)
                        else if (pin.isCollection && (collage.isNotEmpty() || pin.hasCoverEditor || cover.isBlank()))
                            CollectionCover(session, collage, Modifier.fillMaxWidth().aspectRatio(1f), pin = pin)
                        else if (cover.isNotBlank()) Cover(session, cover, Modifier.fillMaxWidth().aspectRatio(1f))
                        else LetterCover(pin)
                        Text(pin.title, Modifier.padding(top = 6.dp), color = if (focused) ink else lettering,
                            fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val language = LocalLanguage.current.active
                        val detail = pick.mix?.summary(language) ?: when {
                            pick.tracks.isNotEmpty() -> language.trackCount(pick.tracks.size)
                            pick.serverPlays != null -> pick.subtitle
                            else -> pin.caption(language)
                        }
                        Text(detail, color = if (focused) ink else muted, fontSize = 13.sp,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val song = pin.directTrack
                if (song != null && songMenu != null) songMenu(song)
                if (showPin) Row {
                    if (playMix != null && pick.tracks.isNotEmpty()) Key("Play") { playMix(pick.tracks) }
                    PinButton(pin, model) { label, click -> Key(label, click = click) }
                }
                if (manage != null && pin.hasCoverEditor) LabeledKey("Manage", "Manage " + pin.title) { manage(pin) }
            }
        }
    }
}

@Composable
private fun LetterCover(pin: Pin) {
    val colors = listOf(Color(0xFF356957), Color(0xFF52407F), Color(0xFF785539), Color(0xFF2C536E))
    val accent = colors[pin.key.hashCode() and 3]
    Box(Modifier.fillMaxWidth().aspectRatio(1f).background(Brush.linearGradient(listOf(accent, ink)), RoundedCornerShape(12.dp))
        .padding(10.dp)) {
        Text(pin.title.take(1).uppercase(), Modifier.align(Alignment.Center), color = Color.White,
            fontSize = 52.sp, fontWeight = FontWeight.Black)
        Text(pin.label(LocalLanguage.current.active).uppercase(), Modifier.align(Alignment.BottomStart), color = lime, fontSize = 12.sp)
    }
}
