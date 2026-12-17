package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import app.otohari.playback.LibraryPlayer

@Composable
internal fun ColumnScope.TrackPicker(initial: TrackSelection, player: LibraryPlayer, television: Boolean, add: (List<Track>) -> Unit,
                                     cancel: (() -> Unit)? = null, close: () -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var actions by remember { mutableStateOf(false) }
    val scroll = rememberLazyListState(initial.first ?: 0)
    val back = { if (actions) actions = false else (cancel ?: close)() }
    BackHandler(onBack = back)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Key(if (actions || cancel != null) "Back" else "Cancel", click = back)
        Spacer(Modifier.weight(1f))
        Text("${draft.count} of ${draft.rows.size} loaded", color = lime)
    }
    if (actions) {
        val tracks = remember(draft) { draft.selected() }
        val remoteQueue = if (television) remember(player, draft) { RemoteQueueTarget(player) } else null
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                val play = { player.play(tracks, 0); close() }
                if (television) RemoteDialogAction("Play", initial = true, click = play)
                else Key("Play", click = play)
            }
            item { Key("Shuffle") { player.playShuffled(tracks); close() } }
            if (remoteQueue != null) item {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    remoteQueue.Choices(tracks, close)
                    if (remoteQueue.changed) RemoteDialogAction(LocalLanguage.current.active[InterfaceLabel.Back], initial = true, click = back)
                }
            } else {
                item { Key("Play next") { player.enqueue(tracks, QueuePlacement.Next); close() } }
                item { Key("Add to Up Next") { player.enqueue(tracks, QueuePlacement.UpNext); close() } }
                item { Key("Add to queue") { player.enqueue(tracks, QueuePlacement.End); close() } }
            }
            item { Key("Add to playlist") { add(tracks) } }
            player.downloads?.let { store -> item { DownloadControl(store, tracks) } }
        }
    } else {
        CheckRows(draft.rows, scroll, television, { it in draft }, { draft = draft.toggle(it) },
            { it.title }, { listOf(it.artist, it.album).filter(String::isNotBlank).joinToString(" · ") }) {
            Key("Select all") { draft = draft.all() }
            Key("Clear") { draft = draft.clear() }
            if (draft.count > 0) Key("Actions", true) { actions = true }
        }
    }
}

@Composable
private fun <T> ColumnScope.CheckRows(entries: List<T>, scroll: androidx.compose.foundation.lazy.LazyListState,
                                      television: Boolean, contains: (Int) -> Boolean, toggle: (Int) -> Unit,
                                      title: (T) -> String, subtitle: (T) -> String, choices: @Composable () -> Unit) {
    val controls = remember { FocusRequester() }
    val initialRow = remember(scroll) { scroll.firstVisibleItemIndex }
    val initialFocus = remember { FocusRequester() }
    if (television && initialRow in entries.indices) LaunchedEffect(scroll) {
        withFrameNanos { }
        initialFocus.requestFocus()
    }
    val rows: @Composable (Modifier) -> Unit = { modifier ->
        LazyColumn(modifier, state = scroll) {
            itemsIndexed(entries) { i, entry ->
                val picked = contains(i)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val label = (if (picked) "✓  " else "○  ") + title(entry)
                    val row = Modifier.semantics { selected = picked }
                        .then(if (television && i == initialRow) Modifier.focusRequester(initialFocus) else Modifier)
                        .focusProperties { if (television) { canFocus = true; right = controls } }
                    MusicRow(label, subtitle(entry), picked, row) { toggle(i) }
                    Text((i + 1).toString(), color = muted)
                }
            }
        }
    }
    if (television) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            rows(Modifier.weight(1f))
            Column(Modifier.focusRequester(controls), verticalArrangement = Arrangement.spacedBy(10.dp)) { choices() }
        }
    } else {
        rows(Modifier.weight(1f))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) { choices() }
    }
}

@Composable
internal fun ColumnScope.CollectionPicker(initial: CollectionSelection, session: DroppedNeedle.Session, layout: HomeLayout,
                                         player: LibraryPlayer, television: Boolean, expired: () -> Unit,
                                         add: (List<Track>) -> Unit, close: () -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var review by remember { mutableStateOf<TrackSelection?>(null) }
    var pending by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scroll = rememberLazyListState(initial.first ?: 0)
    review?.let {
        TrackPicker(it, player, television, add, cancel = { review = null }, close = close)
        return
    }
    val cancel = { if (pending) pending = false else close() }
    BackHandler(onBack = cancel)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Key("Cancel", click = cancel)
        Spacer(Modifier.weight(1f))
        Text(draft.count.toString() + " of " + draft.rows.size + " loaded", color = lime)
    }
    if (pending) {
        Text("Preparing selected music…", color = muted)
        LaunchedEffect(session, draft) {
            try {
                val tracks = draft.review(session, layout)
                ensureActive()
                if (pending) review = tracks
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { ensureActive(); expired() }
              catch (e: EmptyCollection) { message = "No playable library tracks in “" + e.title + "”." }
              catch (_: CollectionLimit) { message = "Too much music. Choose fewer items." }
              catch (_: SmartLimit) { message = "A smart playlist has too many matches. Narrow its rules." }
              catch (_: Exception) { message = "Couldn’t load the selection. Try again." }
            finally { if (isActive) pending = false }
        }
    } else {
        Text(message ?: "Tracks follow the order you select. Repeated songs are kept.", color = muted)
        CheckRows(draft.rows, scroll, television, { it in draft }, { draft = draft.toggle(it); message = null },
            { it.title }, { listOf(it.label, it.detail).filter(String::isNotBlank).joinToString(" · ") }) {
            Key("Select all") { draft = draft.all(); message = null }
            Key("Clear") { draft = draft.clear(); message = null }
            if (draft.count > 0) Key("Review tracks", true) { message = null; pending = true }
        }
    }
}
