package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.style.TextOverflow
import app.otohari.core.QueueSnapshot
import app.otohari.core.QueueHit
import app.otohari.core.QueuePlacement
import app.otohari.core.Track
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceLabel
import app.otohari.core.QueueName
import app.otohari.core.DroppedNeedle
import app.otohari.core.SavedQueues
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*
import java.util.UUID

internal data class SavedQueuePosition(val id: UUID, val downloadsOnly: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedQueueList(library: LibraryPlayer, store: SavedQueues,
                            session: DroppedNeedle.Session, expired: () -> Unit,
                            playlist: ((List<Track>, SavedQueuePosition) -> Unit)?, television: Boolean,
                            downloadsOnly: Boolean = false, loaded: (() -> Unit)? = null,
                            initialReview: UUID? = null,
                            earlierReader: app.otohari.core.EarlierNamedReader? = null, close: () -> Unit) {
    @Composable
    fun contents() = SavedQueueContents(library, store, session, expired, playlist, television, downloadsOnly, loaded,
        initialReview, earlierReader, close)
    if (television) contents()
    else ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp), containerColor = panel,
        contentColor = lettering, tonalElevation = 0.dp, dragHandle = {
            BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = muted)
        }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) { contents() }
    }
}

@Composable
private fun SavedQueueContents(library: LibraryPlayer, store: SavedQueues,
                               session: DroppedNeedle.Session, expired: () -> Unit,
                               playlist: ((List<Track>, SavedQueuePosition) -> Unit)?, television: Boolean,
                               downloadsOnly: Boolean, loaded: (() -> Unit)?, initialReview: UUID?,
                               earlierReader: app.otohari.core.EarlierNamedReader?, close: () -> Unit) {
    val language = LocalLanguage.current.active
    val current by library.queueName.collectAsState()
    val previous by library.previousTitle.collectAsState(initial = null)
    val didLoad = loaded ?: close
    var rows by remember(store) { mutableStateOf(emptyList<QueueName>()) }
    var earlier by remember(store, session) { mutableStateOf(emptyList<app.otohari.core.EarlierQueue>()) }
    var candidates by remember(store, session) { mutableStateOf(emptyList<QueueName>()) }
    var selected by remember(store, session) { mutableStateOf<app.otohari.core.EarlierNamedQueue?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val reader = earlierReader ?: remember(context) { app.otohari.core.EarlierNamedReader { owner, id ->
        checkNotNull(context.earlierStorage).queues(context, owner, id)
    } }
    var notice by remember(store, session) { mutableStateOf<String?>(null) }
    val canImport = remember(store, library) { library.downloads != null && store.hasEarlierQueue() }
    var editing by remember { mutableStateOf<QueueName?>(null) }
    var deleting by remember { mutableStateOf<QueueName?>(null) }
    var name by remember { mutableStateOf("") }
    var onlyDownloads by remember { mutableStateOf(session.offlineOnly || downloadsOnly) }
    var review by remember { mutableStateOf<Pair<QueueName, QueueSnapshot>?>(null) }
    val savedScroll = rememberLazyListState()
    var returnToReview by remember(store) { mutableStateOf<UUID?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun reset() { editing = null; name = ""; error = null }
    fun run(initial: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        notice = null
        // Queue files are read on IO. Resume on the player's application thread
        // before capturing the previous queue or handing a snapshot to Media3.
        scope.launch(Dispatchers.Main.immediate) {
            try {
                action()
                rows = withContext(Dispatchers.IO) { store.list(library.queueName.value?.id) }
                if (initial && television && rows.isNotEmpty()) {
                    val index = rows.indexOfFirst { it.id == initialReview }.coerceAtLeast(0)
                    // Compose the destination before requesting D-pad focus. Item zero is the editor.
                    if (index > 0) savedScroll.requestScrollToItem(index + 1)
                    returnToReview = rows[index].id
                }
            } catch (e: CancellationException) { throw e }
              catch (_: app.otohari.core.SessionExpired) { ensureActive(); expired() }
              catch (_: app.otohari.core.AccountQueueChanged) {
                  earlier = emptyList()
                  error = "The queue changed. Check the earlier queues again."
              }
              catch (_: Exception) { error = "Couldn’t open or update saved queues on this device." }
            finally { busy = false }
        }
    }

    fun available() = library.downloads?.status?.value?.takeIf { it.ready }?.songs?.mapTo(hashSetOf()) { it.track.id }
    fun open(row: QueueName, preview: Boolean) {
        run {
            val queue = withContext(Dispatchers.IO) { store.load(row.id) }
            val state = if (onlyDownloads) {
                val ids = available()
                if (ids == null) {
                    error = "Still checking downloads. Try again shortly."
                    return@run
                }
                val subset = queue.downloaded(ids)
                if (subset == null) {
                    error = "No downloaded tracks in this queue."
                    return@run
                }
                subset
            } else queue
            if (preview || state.tracks.size < row.count) review = row to state
            else {
                library.load(row, state)
                didLoad()
            }
        }
    }
    LaunchedEffect(store) { run(initial = true) {} }
    review?.let { (row, state) ->
        val origin = remember(row) { library.queueID }
        QueueReview(row, state, television, { if (television) returnToReview = row.id; review = null },
            if (session.offlineOnly || playlist == null) null else ({
                review = null
                close()
                playlist(state.tracks, SavedQueuePosition(row.id, onlyDownloads))
            }),
            if (library.current == null || library.stationStatus.value != null) null else ({ placement ->
                review = null
                val ids = if (onlyDownloads) available().orEmpty() else null
                if (ids != null && state.tracks.any { it.id !in ids }) error = "Downloads changed. Review the queue again."
                else if (library.enqueueQuick(origin, state.tracks, placement)) close()
                else error = "The playing queue changed. Review the queue again."
            })) { hit ->
            val selected = state.savedStart(hit, if (onlyDownloads) available().orEmpty() else null)
            review = null
            if (selected == null) error = "Downloads changed. Review the queue again."
            else {
                library.load(row, selected)
                didLoad()
            }
        }
        return
    }
    fun back() {
        when {
            editing != null -> reset()
            busy -> close()
            selected != null -> selected = null
            earlier.isNotEmpty() -> earlier = emptyList()
            candidates.isNotEmpty() -> candidates = emptyList()
            else -> close()
        }
    }
    BackHandler { back() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (television) {
            Key(language[InterfaceLabel.Back]) { back() }
            Text(language[InterfaceLabel.SavedQueues], Modifier.weight(1f).padding(horizontal = 8.dp), color = lime,
                style = MaterialTheme.typography.titleMedium, maxLines = 2)
        } else Text(language[InterfaceLabel.SavedQueues], Modifier.weight(1f), color = lettering,
            fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!session.offlineOnly && earlier.isEmpty()) AccountQueueButton(session, library, editing == null && !busy, expired, didLoad)
        if (!television) AlbumIcon(language[InterfaceLabel.Back],
            if (editing != null || earlier.isNotEmpty() || candidates.isNotEmpty()) R.drawable.oh_arrow_left else R.drawable.oh_x,
            click = ::back)
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val more by library.hasMoreSongs.collectAsState()
    val start by library.windowStart.collectAsState()
    val paged = more || start > 0
    val order by library.upcoming.collectAsState()
    val editor = editing
    val area = if (television) Modifier.fillMaxSize() else Modifier.fillMaxWidth().padding(top = 12.dp)
    LazyColumn(area, state = savedScroll, contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(language[InterfaceLabel.LocalQueues], color = muted)
            if (!television) Spacer(Modifier.height(10.dp))
            if (earlier.isEmpty() && (!television || editor != null || library.current != null)) {
                if (editor == null && paged) {
                    Text(if (start > 0) "Loaded songs only (" + order.count + "). This copy starts at #" + (start + 1) + "."
                        else "Loaded songs only (" + order.count + "). Later songs won’t be added to this copy.", color = muted)
                }
                val field = if (editor == null) language[InterfaceLabel.QueueName] else language[InterfaceLabel.NewName]
                val save = if (editor != null) language[InterfaceLabel.SaveName] else if (paged) language[InterfaceLabel.SaveLoaded] else language[InterfaceLabel.SaveQueue]
                if (television) OutlinedTextField(name, { if (it.length <= 100) name = it }, singleLine = true, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().remoteSearchNavigation(true), label = { Text(field) })
                else {
                    Text(field, Modifier.padding(bottom = 6.dp))
                    OutlinedTextField(name, { if (it.length <= 100) name = it }, singleLine = true, enabled = !busy && (editor != null || library.current != null),
                        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().semantics { contentDescription = field })
                }
                val enabled = name.isNotBlank() && !busy && (editor != null || library.current != null)
                val submit: () -> Unit = {
                    val value = name.trim()
                    val source = library.queue
                    val partial = paged
                    val captured = if (partial) library.loadedSnapshot() else library.snapshot()
                    if (editor == null && captured == null) {
                        error = "Choose a queue of up to 10,000 loaded tracks."
                    } else run {
                        if (editor != null) {
                            val updated = withContext(Dispatchers.IO) { store.rename(editor.id, value) }
                            library.updateName(editor, updated)
                        } else if (captured != null) {
                            val saved = withContext(Dispatchers.IO) { store.save(value, captured) }
                            if (!partial) library.nameIfCurrent(saved, source)
                        }
                        reset()
                    }
                }
                if (television) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (enabled) Key(save, click = submit)
                    if (editor != null) Key(language[InterfaceLabel.Cancel]) { reset() }
                } else FlowRow(Modifier.padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(onClick = submit, enabled = enabled, shape = RoundedCornerShape(12.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                        Icon(painterResource(R.drawable.oh_bookmark), null, Modifier.size(17.dp))
                        Text(save, Modifier.padding(start = 6.dp), fontWeight = FontWeight.Bold)
                    }
                    if (editor != null) TextButton(onClick = ::reset) { Text(language[InterfaceLabel.Cancel]) }
                }
            }
            if (session.offlineOnly) Text("Offline mode · Downloaded songs only", color = muted)
            else if (editor == null && library.downloads != null && rows.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Load downloaded tracks only", modifier = Modifier.weight(1f))
                    ListeningSwitch(onlyDownloads, { onlyDownloads = it; error = null }, enabled = !busy)
                }
            }
            if (earlier.isEmpty() && editor == null && !onlyDownloads && !busy) previous?.let { title ->
                Key(language[InterfaceLabel.RestoreQueue]) {
                    library.restorePrevious()
                    didLoad()
                }
                Text(title, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (canImport && editor == null && !session.offlineOnly && candidates.isEmpty()) {
                if (!busy && earlier.isEmpty()) Key("Check for earlier play queues") {
                    run {
                        earlier = store.earlierQueues(session)
                        if (earlier.isEmpty()) notice = "No readable queues for this sign-in. Android needs the original device session."
                    }
                }
                if (earlier.isNotEmpty()) {
                    Text(if (onlyDownloads) "Save a copy to load downloaded tracks only."
                        else "Load paused to replace the play queue, or save a copy for later. The original stays on this phone.", color = muted)
                    for (entry in earlier) {
                        Heading(entry.name)
                        Text(entry.snapshot.summary(), maxLines = 4, overflow = TextOverflow.Ellipsis)
                        if (entry.window) Text("Only tracks loaded when the queue was saved are available.", color = muted)
                        if (!busy && !onlyDownloads) Key(language[InterfaceLabel.LoadPaused]) {
                            run {
                                library.resumeEarlierQueue(store, entry)
                                didLoad()
                            }
                        }
                        if (!busy) Key("Save a copy") {
                            run {
                                earlier = emptyList()
                                val copy = store.importEarlier(session, entry)
                                notice = "Saved " + copy.name + ". Choose Load paused to resume."
                            }
                        }
                    }
                    if (!busy) Key(language[InterfaceLabel.Cancel]) { earlier = emptyList() }
                }
            }
            if (!television && !session.offlineOnly && editor == null && earlier.isEmpty() &&
                (earlierReader != null || context.earlierStorage != null)) {
                val entry = selected
                if (entry != null) {
                    Heading(entry.item.name)
                    Text(entry.snapshot.summary(), maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Text("Playback and the original queue stay unchanged.", color = muted)
                    if (!busy) Key("Save a copy") {
                        run {
                            selected = null
                            candidates = emptyList()
                            val copy = store.importNamed(session, reader, entry)
                            notice = "Saved " + copy.name + ". Choose Load paused to resume."
                        }
                    }
                } else if (candidates.isNotEmpty()) Heading("Earlier saved queues")
                else if (!busy) MenuAction(false, R.drawable.oh_clock_arrow_left, "Import earlier saved queues") {
                    run {
                        candidates = store.earlierNames(session, reader)
                        if (candidates.isEmpty()) notice = "No other saved queues for this sign-in on this phone."
                    }
                }
                if (candidates.isNotEmpty() && !busy) Key(language[InterfaceLabel.Cancel]) { back() }
            }
            notice?.let { Text(it, color = muted) }
            if (busy) LinearProgressIndicator()
            if (!busy && rows.isEmpty() && earlier.isEmpty() && candidates.isEmpty()) Text(language[InterfaceLabel.EmptyQueues], color = muted)
        }
        if (candidates.isNotEmpty() && selected == null && !session.offlineOnly) items(candidates, key = { "old-" + it.id }) { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(item.count.toString() + " tracks", color = muted)
                }
                if (!busy) Key("Review") {
                    run { selected = store.reviewNamed(session, reader, item) }
                }
            }
        }
        if (editor == null && earlier.isEmpty() && candidates.isEmpty()) items(rows, key = { it.id.toString() }) { row ->
            if (!television) {
                HorizontalDivider(color = muted.copy(alpha = .35f))
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (current?.id == row.id) Text(language[InterfaceLabel.CurrentQueue], color = lime,
                            style = MaterialTheme.typography.bodySmall)
                        Text(row.name, color = lettering, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(if (row.count == 1) "1 track" else "${row.count} tracks", color = muted,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    AlbumIcon(language[InterfaceLabel.ReviewQueue], R.drawable.oh_eye, raised = false) { open(row, true) }
                    AlbumIcon(language[InterfaceLabel.RenameQueue], R.drawable.oh_pencil, raised = false) {
                        if (!busy) { editing = row; name = row.name }
                    }
                    val remove = language[InterfaceLabel.DeleteQueue]
                    IconButton(onClick = { if (!busy) deleting = row }, modifier = Modifier.semantics { text = AnnotatedString(remove) }) {
                        Icon(painterResource(R.drawable.oh_x), null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    }
                }
                SecondaryButton(onClick = { open(row, false) }, enabled = !busy, shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                    Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(17.dp))
                    Text(language[InterfaceLabel.LoadPaused], Modifier.padding(start = 6.dp), fontWeight = FontWeight.Bold)
                }
            } else Column {
                if (current?.id == row.id) Text(language[InterfaceLabel.CurrentQueue], color = lime)
                Text(row.name, maxLines = 2)
                Text("${row.count} tracks", color = muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Key(language[InterfaceLabel.LoadPaused]) { open(row, false) }
                    val reviewFocus = remember { FocusRequester() }
                    Box(Modifier.focusRequester(reviewFocus)) {
                        Key(language[InterfaceLabel.ReviewQueue]) { open(row, true) }
                    }
                    LaunchedEffect(returnToReview) {
                        if (returnToReview == row.id) {
                            withFrameNanos { }
                            reviewFocus.requestFocus()
                            returnToReview = null
                        }
                    }
                    Key(language[InterfaceLabel.RenameQueue]) { if (!busy) { editing = row; name = row.name } }
                    Key(language[InterfaceLabel.DeleteQueue]) { if (!busy) deleting = row }
                }
            }
        }
    }
    deleting?.let { row ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete saved queue?") },
            text = { Text(row.name) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    run {
                        withContext(Dispatchers.IO) { store.remove(row.id) }
                        library.updateName(row, null)
                    }
                }) { Text(language[InterfaceLabel.DeleteQueue], color = MaterialTheme.colorScheme.error) }
            }, dismissButton = { Key(language[InterfaceLabel.Cancel]) { deleting = null } })
    }
}

@Composable
private fun QueueReview(row: QueueName, state: QueueSnapshot, television: Boolean, close: () -> Unit,
                        playlist: (() -> Unit)?, queue: ((QueuePlacement) -> Unit)?, load: (QueueHit) -> Unit) {
    val language = LocalLanguage.current.active
    var finding by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<QueueHit?>(null) }
    val tracks = state.tracks
    val resume = tracks[state.index]
    val seconds = state.offsetMs / 1000
    val time = (seconds / 60).toString() + ":" + (seconds % 60).toString().padStart(2, '0')
    val skipped = row.count - tracks.size
    BackHandler(onBack = close)
    val back = remember { FocusRequester() }
    LaunchedEffect(row.id) {
        if (television) {
            withFrameNanos { }
            back.requestFocus()
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (television) Box(Modifier.focusRequester(back)) { Key(language[InterfaceLabel.Back], click = close) }
        else AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = close)
        Text(row.name, Modifier.weight(1f), color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Key(language[InterfaceLabel.LoadPaused]) { load(QueueHit(state.index, resume.id)) }
        if (television) Key("Options") { options = true }
        else AlbumIcon("Options", R.drawable.oh_ellipsis_vertical) { options = true }
    }
    if (options) AlertDialog(onDismissRequest = { options = false },
        title = { Text(tracks.size.toString() + " tracks") },
        text = {
            Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                val firstAction = remember { FocusRequester() }
                LaunchedEffect(television) {
                    if (television) {
                        withFrameNanos { }
                        firstAction.requestFocus()
                    }
                }
                Box(Modifier.focusRequester(firstAction)) {
                    Key(language[InterfaceLabel.FindInQueue]) { options = false; finding = true }
                }
                if (queue != null) {
                    Key("Play next") { options = false; queue(QueuePlacement.Next) }
                    Key("Add to Up Next") { options = false; queue(QueuePlacement.UpNext) }
                    Key("Add to queue") { options = false; queue(QueuePlacement.End) }
                }
                if (playlist != null) Key("Add to playlist") { options = false; playlist() }
            }
        }, confirmButton = { Key("Close") { options = false } })
    if (finding) QueueFinder(tracks, state.index, saved = true, television = television, close = { finding = false }) { hit ->
        finding = false
        if (hit.matches(tracks)) selected = hit
    }
    if (skipped > 0) {
        val count = if (skipped == 1) "1 unavailable track" else "$skipped unavailable tracks"
        Text("Skipping $count. The saved queue stays intact.", color = lime)
    }
    Text("Resume at $time · " + resume.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text("Choose a different starting track below.", color = muted)
    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(initialFirstVisibleItemIndex = state.index),
        contentPadding = PaddingValues(vertical = 16.dp)) {
        itemsIndexed(tracks) { index, song ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((index + 1).toString(), color = muted)
                MusicRow(song.title, song.artist, index == state.index) { selected = QueueHit(index, song.id) }
            }
        }
    }
    selected?.let { hit ->
        AlertDialog(onDismissRequest = { selected = null },
            title = { Text("Load paused here?") },
            text = { Text((hit.position + 1).toString() + " · " + tracks[hit.position].title +
                if (hit.position == state.index) " · " + time else " · 0:00") },
            confirmButton = { Key(language[InterfaceLabel.LoadPaused]) { selected = null; load(hit) } },
            dismissButton = { Key(language[InterfaceLabel.Cancel]) { selected = null } })
    }
}
