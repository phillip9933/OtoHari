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
import app.otohari.core.AppLanguage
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
    var creating by remember { mutableStateOf(false) }
    val naming = creating || editing != null
    var deleting by remember { mutableStateOf<QueueName?>(null) }
    var name by remember { mutableStateOf("") }
    var onlyDownloads by remember { mutableStateOf(session.offlineOnly || downloadsOnly) }
    var review by remember { mutableStateOf<Pair<QueueName, QueueSnapshot>?>(null) }
    val savedScroll = rememberLazyListState()
    var returnToReview by remember(store) { mutableStateOf<UUID?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun reset() { creating = false; editing = null; name = ""; error = null }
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
                  error = language[InterfaceLabel.QueueRecheck]
              }
              catch (_: Exception) { error = language[InterfaceLabel.QueueStorageError] }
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
                    error = language[InterfaceLabel.QueueChecking]
                    return@run
                }
                val subset = queue.downloaded(ids, restoringSavedQueue = true)
                if (subset == null) {
                    error = language[InterfaceLabel.QueueNoneLocal]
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
        QueueReview(library, onlyDownloads, row, state, television, { if (television) returnToReview = row.id; review = null },
            if (session.offlineOnly || playlist == null) null else ({
                review = null
                close()
                playlist(state.tracks, SavedQueuePosition(row.id, onlyDownloads))
            }),
            if (library.current == null || library.stationStatus.value != null) null else ({ placement ->
                review = null
                val ids = if (onlyDownloads) available().orEmpty() else null
                if (ids != null && state.tracks.any { it.id !in ids }) error = language[InterfaceLabel.QueueLocalChanged]
                else if (library.enqueueQuick(origin, state.tracks, placement)) close()
                else error = language[InterfaceLabel.QueuePlayChanged]
            })) { hit ->
            val selected = state.savedStart(hit, if (onlyDownloads) available().orEmpty() else null)
            review = null
            if (selected == null) error = language[InterfaceLabel.QueueLocalChanged]
            else {
                library.load(row, selected)
                didLoad()
            }
        }
        return
    }
    fun back() {
        when {
            naming -> reset()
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
        if (!session.offlineOnly && earlier.isEmpty()) AccountQueueButton(session, library, !naming && !busy, expired, didLoad)
        if (!television) AlbumIcon(language[InterfaceLabel.Back],
            if (naming || earlier.isNotEmpty() || candidates.isNotEmpty()) R.drawable.oh_arrow_left else R.drawable.oh_x,
            click = ::back)
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val more by library.hasMoreSongs.collectAsState()
    val start by library.windowStart.collectAsState()
    val paged = more || start > 0
    val order by library.upcoming.collectAsState()
    val editor = editing
    val hasQueue = order.count > 0 && library.current != null
    val browsing = !naming && earlier.isEmpty() && candidates.isEmpty()
    val listScroll = if (!television && naming) rememberLazyListState() else savedScroll
    val area = if (television) Modifier.fillMaxSize() else Modifier.fillMaxWidth().padding(top = 12.dp)
    LazyColumn(area, state = listScroll, contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Text(language[InterfaceLabel.LocalQueues], color = muted)
            if (!television) Spacer(Modifier.height(10.dp))
            if (!television && browsing) {
                if (!busy && rows.isEmpty() && error == null) {
                    Text(language[InterfaceLabel.EmptyQueues], color = lettering, fontWeight = FontWeight.SemiBold)
                    if (!hasQueue) Text(language[InterfaceLabel.EmptyQueueHint], color = muted)
                }
                if (hasQueue) {
                    SecondaryButton(onClick = {
                        error = null
                        notice = null
                        creating = true
                    }, enabled = !busy, modifier = Modifier.padding(vertical = 4.dp)) {
                        Icon(painterResource(R.drawable.oh_bookmark), null, Modifier.size(18.dp))
                        Text(language[InterfaceLabel.SaveQueue], Modifier.padding(start = 6.dp))
                    }
                }
            }
            if (earlier.isEmpty() && (naming || television && library.current != null)) {
                if (editor == null && paged) {
                    val notice = language[if (start > 0) InterfaceLabel.QueuePageOffset else InterfaceLabel.QueuePage]
                    Text(notice.replace("{n}", order.count.toString()).replace("{first}", (start + 1).toString()), color = muted)
                }
                val field = if (editor == null) language[InterfaceLabel.QueueName] else language[InterfaceLabel.NewName]
                val save = language[when {
                    editor != null -> InterfaceLabel.SaveName
                    paged -> InterfaceLabel.SaveLoaded
                    television -> InterfaceLabel.SaveQueue
                    else -> InterfaceLabel.PinSave
                }]
                if (television) OutlinedTextField(name, { if (it.length <= 100) name = it }, singleLine = true, enabled = !busy,
                    modifier = Modifier.fillMaxWidth().remoteSearchNavigation(true), label = { Text(field) })
                else {
                    val focus = remember { FocusRequester() }
                    Text(field, Modifier.padding(bottom = 6.dp))
                    OutlinedTextField(name, { if (it.length <= 100) name = it }, singleLine = true, enabled = !busy && (editor != null || hasQueue),
                        shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = field })
                    LaunchedEffect(focus) { focus.requestFocus() }
                }
                val enabled = name.isNotBlank() && !busy && (editor != null || library.current != null)
                val submit: () -> Unit = {
                    val value = name.trim()
                    val source = library.queue
                    val partial = paged
                    val captured = if (partial) library.loadedSnapshot() else library.snapshot()
                    if (editor == null && captured == null) {
                        error = language[InterfaceLabel.QueueLimit]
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
                    PrimaryButton(onClick = submit, enabled = enabled) { Text(save) }
                    TextButton(onClick = ::reset, enabled = !busy) { Text(language[InterfaceLabel.Cancel]) }
                }
            }
            if (session.offlineOnly) Text(language[InterfaceLabel.QueueOffline], color = muted)
            else if (!naming && library.downloads != null && rows.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(language[InterfaceLabel.QueueLoadLocal], modifier = Modifier.weight(1f))
                    ListeningSwitch(onlyDownloads, { onlyDownloads = it; error = null }, enabled = !busy)
                }
            }
            if (browsing && !onlyDownloads && !busy) previous?.let { title ->
                Key(language[InterfaceLabel.RestoreQueue]) {
                    library.restorePrevious()
                    didLoad()
                }
                Text(title, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (canImport && !naming && !session.offlineOnly && candidates.isEmpty()) {
                if (!busy && earlier.isEmpty()) Key(language[InterfaceLabel.QueueCheckEarlier]) {
                    run {
                        earlier = store.earlierQueues(session)
                        if (earlier.isEmpty()) notice = language[InterfaceLabel.QueueAndroidSession]
                    }
                }
                if (earlier.isNotEmpty()) {
                    Text(if (onlyDownloads) language[InterfaceLabel.QueueCopyLocal]
                        else language[InterfaceLabel.QueueReplace], color = muted)
                    for (entry in earlier) {
                        Heading(entry.name)
                        Text(entry.snapshot.summary(), maxLines = 4, overflow = TextOverflow.Ellipsis)
                        if (entry.window) Text(language[InterfaceLabel.QueuePartial], color = muted)
                        if (!busy && !onlyDownloads) Key(language[InterfaceLabel.LoadPaused]) {
                            run {
                                library.resumeEarlierQueue(store, entry)
                                didLoad()
                            }
                        }
                        if (!busy) Key(language[InterfaceLabel.QueueCopy]) {
                            run {
                                earlier = emptyList()
                                val copy = store.importEarlier(session, entry)
                                notice = language[InterfaceLabel.QueueSavedAs].replace("{name}", copy.name)
                            }
                        }
                    }
                    if (!busy) Key(language[InterfaceLabel.Cancel]) { earlier = emptyList() }
                }
            }
            notice?.let { Text(it, color = muted) }
            if (busy) LinearProgressIndicator()
            if (television && !busy && rows.isEmpty() && earlier.isEmpty() && candidates.isEmpty()) Text(language[InterfaceLabel.EmptyQueues], color = muted)
        }
        if (browsing) items(rows, key = { it.id.toString() }) { row ->
            if (!television) {
                HorizontalDivider(color = muted.copy(alpha = .35f))
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        if (current?.id == row.id) Text(language[InterfaceLabel.CurrentQueue], color = lime,
                            style = MaterialTheme.typography.bodySmall)
                        Text(row.name, color = lettering, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(language.trackCount(row.count), color = muted,
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    AlbumIcon(language[InterfaceLabel.ReviewQueue], R.drawable.oh_eye, raised = false) { open(row, true) }
                    AlbumIcon(language[InterfaceLabel.RenameQueue], R.drawable.oh_pencil, raised = false) {
                        if (!busy) { error = null; notice = null; editing = row; name = row.name }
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
                Text(language.trackCount(row.count), color = muted)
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
        if (!television && !session.offlineOnly && !naming && earlier.isEmpty() &&
            (earlierReader != null || context.earlierStorage != null)) item(key = "import") {
            val entry = selected
            if (entry != null) {
                Heading(entry.item.name)
                Text(entry.snapshot.summary(), maxLines = 4, overflow = TextOverflow.Ellipsis)
                Text(language[InterfaceLabel.QueueOriginal], color = muted)
                if (!busy) Key(language[InterfaceLabel.QueueCopy]) {
                    run {
                        selected = null
                        candidates = emptyList()
                        val copy = store.importNamed(session, reader, entry)
                        notice = language[InterfaceLabel.QueueSavedAs].replace("{name}", copy.name)
                    }
                }
            } else if (candidates.isNotEmpty()) Heading(language[InterfaceLabel.QueueEarlier])
            else if (!busy) MenuAction(false, R.drawable.oh_clock_arrow_left, language[InterfaceLabel.QueueImport]) {
                run {
                    candidates = store.earlierNames(session, reader)
                    if (candidates.isEmpty()) notice = language[InterfaceLabel.QueueNoOther]
                }
            }
            if (candidates.isNotEmpty() && !busy) Key(language[InterfaceLabel.Cancel]) { back() }
        }
        if (candidates.isNotEmpty() && selected == null && !session.offlineOnly) items(candidates, key = { "old-" + it.id }) { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(language.trackCount(item.count), color = muted)
                }
                if (!busy) Key(language[InterfaceLabel.ReviewQueue]) {
                    run { selected = store.reviewNamed(session, reader, item) }
                }
            }
        }
    }
    deleting?.let { row ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text(language[InterfaceLabel.QueueDeletePrompt]) },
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
private fun QueueReview(library: LibraryPlayer, cacheOnly: Boolean, row: QueueName, state: QueueSnapshot, television: Boolean, close: () -> Unit,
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
        if (television) Key(language[InterfaceLabel.QueueMenu]) { options = true }
        else AlbumIcon(language[InterfaceLabel.QueueMenu], R.drawable.oh_ellipsis_vertical) { options = true }
    }
    if (options) AlertDialog(onDismissRequest = { options = false },
        title = { Text(language.trackCount(tracks.size)) },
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
                    Key(language[InterfaceLabel.AlbumNext]) { options = false; queue(QueuePlacement.Next) }
                    Key(language[InterfaceLabel.AddToUpNext]) { options = false; queue(QueuePlacement.UpNext) }
                    Key(language[InterfaceLabel.AlbumQueueEnd]) { options = false; queue(QueuePlacement.End) }
                }
                if (playlist != null) Key(language[InterfaceLabel.QueueToPlaylist]) { options = false; playlist() }
            }
        }, confirmButton = { Key(language[InterfaceLabel.Close]) { options = false } })
    if (finding) QueueFinder(tracks, state.index, saved = true, television = television, close = { finding = false }) { hit ->
        finding = false
        if (hit.matches(tracks)) selected = hit
    }
    if (skipped > 0) {
        val notice = language[if (skipped == 1) InterfaceLabel.QueueSkipOne else InterfaceLabel.QueueSkipMany]
        Text(notice.replace("{n}", skipped.toString()), color = lime)
    }
    Text(language[InterfaceLabel.QueueStartAt].replace("{time}", time) + " · " + resume.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
    Text(language[InterfaceLabel.QueuePickStart], color = muted)
    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(initialFirstVisibleItemIndex = state.index),
        contentPadding = PaddingValues(vertical = 16.dp)) {
        itemsIndexed(tracks) { index, song ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text((index + 1).toString(), color = muted)
                MusicRow(song.title, song.artist, index == state.index,
                    leading = { QueueCover(library, song, if (television) 52 else 44, cacheOnly) }
                ) { selected = QueueHit(index, song.id) }
            }
        }
    }
    selected?.let { hit ->
        AlertDialog(onDismissRequest = { selected = null },
            title = { Text(language[InterfaceLabel.QueueHere]) },
            text = { Text((hit.position + 1).toString() + " · " + tracks[hit.position].title +
                if (hit.position == state.index) " · " + time else " · 0:00") },
            confirmButton = { Key(language[InterfaceLabel.LoadPaused]) { selected = null; load(hit) } },
            dismissButton = { Key(language[InterfaceLabel.Cancel]) { selected = null } })
    }
}
