package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    val backLabel = if (actions || cancel != null) "Back" else "Cancel"
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key(backLabel, click = back)
            Spacer(Modifier.weight(1f))
            Text("${draft.count} of ${draft.rows.size} loaded", color = lime)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon(backLabel, R.drawable.oh_arrow_left, raised = false, click = back)
            Column(Modifier.weight(1f)) {
                Text(if (actions) "Selected tracks" else "Select tracks", Modifier.semantics { heading() },
                    color = lettering, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("${draft.count} of ${draft.rows.size} loaded", color = lime, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (actions) {
        val tracks = remember(draft) { draft.selected() }
        val remoteQueue = if (television) remember(player, draft) { RemoteQueueTarget(player) } else null
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (television) 8.dp else 10.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
            item {
                val play = { player.play(tracks, 0); close() }
                if (television) RemoteDialogAction("Play", initial = true, click = play)
                else PrimaryButton(onClick = play, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Play", fontWeight = FontWeight.Bold)
                }
            }
            item {
                if (television) Key("Shuffle") { player.playShuffled(tracks); close() }
                else SecondaryButton(onClick = { player.playShuffled(tracks); close() },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                    Icon(painterResource(R.drawable.oh_shuffle), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Shuffle")
                }
            }
            if (remoteQueue != null) item {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    remoteQueue.Choices(tracks, close)
                    if (remoteQueue.changed) RemoteDialogAction(LocalLanguage.current.active[InterfaceLabel.Back], initial = true, click = back)
                }
            } else {
                item {
                    SecondaryButton(onClick = { player.enqueue(tracks, QueuePlacement.Next); close() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.oh_list_start), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Play next")
                    }
                }
                item {
                    SecondaryButton(onClick = { player.enqueue(tracks, QueuePlacement.UpNext); close() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.oh_list_plus), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add to Up Next")
                    }
                }
                item {
                    SecondaryButton(onClick = { player.enqueue(tracks, QueuePlacement.End); close() },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.oh_list_end), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Add to queue")
                    }
                }
            }
            item {
                if (television) Key("Add to playlist") { add(tracks) }
                else SecondaryButton(onClick = { add(tracks) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) {
                    Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add to playlist")
                }
            }
            player.downloads?.let { store -> item { DownloadControl(store, tracks) } }
        }
    } else {
        CheckRows(draft.rows, scroll, television, { it in draft }, { draft = draft.toggle(it) },
            { it.title }, { listOf(it.artist, it.album).filter(String::isNotBlank).joinToString(" · ") }) {
            if (television) {
                Key("Select all") { draft = draft.all() }
                Key("Clear") { draft = draft.clear() }
                if (draft.count > 0) Key("Actions", true) { actions = true }
            } else {
                SecondaryButton(onClick = { draft = draft.all() }, shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text("Select all") }
                SecondaryButton(onClick = { draft = draft.clear() }, shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text("Clear") }
                if (draft.count > 0) PrimaryButton(onClick = { actions = true },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Actions", fontWeight = FontWeight.Bold)
                }
            }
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
        LazyColumn(modifier, state = scroll, verticalArrangement = Arrangement.spacedBy(if (television) 2.dp else 8.dp),
            contentPadding = PaddingValues(vertical = 8.dp)) {
            itemsIndexed(entries) { i, entry ->
                val picked = contains(i)
                if (television) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val label = (if (picked) "✓  " else "○  ") + title(entry)
                        val row = Modifier.semantics { selected = picked }
                            .then(if (i == initialRow) Modifier.focusRequester(initialFocus) else Modifier)
                            .focusProperties { canFocus = true; right = controls }
                        MusicRow(label, subtitle(entry), picked, row) { toggle(i) }
                        Text((i + 1).toString(), color = muted)
                    }
                } else {
                    Surface(onClick = { toggle(i) },
                        modifier = Modifier.fillMaxWidth().semantics { selected = picked },
                        shape = RoundedCornerShape(12.dp), color = panel,
                        border = BorderStroke(1.dp, if (picked) lime.copy(alpha = .55f) else MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            DraftCheck(picked, onCheckedChange = null)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(title(entry), color = if (picked) lime else lettering, fontWeight = FontWeight.SemiBold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                val sub = subtitle(entry)
                                if (sub.isNotBlank()) Text(sub, color = muted, style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Text((i + 1).toString(), color = muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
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
        HorizontalDivider(color = muted.copy(alpha = .25f))
        FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { choices() }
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
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key("Cancel", click = cancel)
            Spacer(Modifier.weight(1f))
            Text(draft.count.toString() + " of " + draft.rows.size + " loaded", color = lime)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false, click = cancel)
            Column(Modifier.weight(1f)) {
                Text("Select music", Modifier.semantics { heading() }, color = lettering,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(draft.count.toString() + " of " + draft.rows.size + " loaded", color = lime, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (pending) {
        Text("Preparing selected music…", color = muted)
        if (!television) LinearProgressIndicator(Modifier.fillMaxWidth())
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
        Text(message ?: "Tracks follow the order you select. Repeated songs are kept.", color = muted,
            style = MaterialTheme.typography.bodySmall)
        CheckRows(draft.rows, scroll, television, { it in draft }, { draft = draft.toggle(it); message = null },
            { it.title }, { listOf(it.label, it.detail).filter(String::isNotBlank).joinToString(" · ") }) {
            if (television) {
                Key("Select all") { draft = draft.all(); message = null }
                Key("Clear") { draft = draft.clear(); message = null }
                if (draft.count > 0) Key("Review tracks", true) { message = null; pending = true }
            } else {
                SecondaryButton(onClick = { draft = draft.all(); message = null }, shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text("Select all") }
                SecondaryButton(onClick = { draft = draft.clear(); message = null }, shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) { Text("Clear") }
                if (draft.count > 0) PrimaryButton(onClick = { message = null; pending = true },
                    modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    Text("Review tracks", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
