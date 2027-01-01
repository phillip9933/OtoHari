package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.foundation.shape.CircleShape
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
import app.otohari.core.DeviceReport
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
import kotlinx.coroutines.flow.first
import java.util.UUID

internal data class SavedQueuePosition(val id: UUID, val downloadsOnly: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedQueueList(library: LibraryPlayer, store: SavedQueues,
                            session: DroppedNeedle.Session, expired: () -> Unit,
                            playlist: ((List<Track>, SavedQueuePosition) -> Unit)?, television: Boolean,
                            downloadsOnly: Boolean = false, loaded: (() -> Unit)? = null,
                            initialReview: UUID? = null,
                            close: () -> Unit) {
    @Composable
    fun contents() = SavedQueueContents(library, store, session, expired, playlist, television, downloadsOnly, loaded,
        initialReview, close)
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
                               close: () -> Unit) {
    val language = LocalLanguage.current.active
    val current by library.queueName.collectAsState()
    val previous by library.previousTitle.collectAsState(initial = null)
    val didLoad = loaded ?: close
    var rows by remember(store) { mutableStateOf(emptyList<QueueName>()) }
    var editing by remember { mutableStateOf<QueueName?>(null) }
    var creating by remember { mutableStateOf(false) }
    val naming = creating || editing != null
    var deleting by remember { mutableStateOf<QueueName?>(null) }
    var name by remember { mutableStateOf("") }
    val forcedOffline by library.preferences.offlineOnly.collectAsState()
    val route = rememberConnection()
    val offline = session.offlineOnly || forcedOffline || library.downloads?.online == false ||
        route == DeviceReport.Connection.Offline
    var onlyDownloads by remember(session.offlineOnly, downloadsOnly) { mutableStateOf(offline || downloadsOnly) }
    val filterToLocal = session.offlineOnly || (offline && library.downloads != null) || onlyDownloads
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
              catch (_: Exception) { error = language[InterfaceLabel.QueueStorageError] }
            finally { busy = false }
        }
    }

    fun available() = library.downloads?.status?.value?.takeIf { it.ready }?.songs?.mapTo(hashSetOf()) { it.track.id }
    suspend fun resolveAvailable(): Set<String>? {
        val store = library.downloads ?: return null
        val ready = if (store.status.value.ready) store.status.value
        else withTimeoutOrNull(1000) { store.status.first { it.ready } }
        return ready?.songs?.mapTo(hashSetOf()) { it.track.id }
    }
    fun open(row: QueueName, preview: Boolean) {
        run {
            val queue = withContext(Dispatchers.IO) { store.load(row.id) }
            val state = if (filterToLocal) {
                val ids = resolveAvailable()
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
        QueueReview(library, filterToLocal, row, state, television, { if (television) returnToReview = row.id; review = null },
            if (offline || playlist == null) null else ({
                review = null
                close()
                playlist(state.tracks, SavedQueuePosition(row.id, filterToLocal))
            }),
            if (library.current == null || library.stationStatus.value != null) null else ({ placement ->
                review = null
                val ids = if (filterToLocal) available().orEmpty() else null
                if (ids != null && state.tracks.any { it.id !in ids }) error = language[InterfaceLabel.QueueLocalChanged]
                else if (library.enqueueQuick(origin, state.tracks, placement)) close()
                else error = language[InterfaceLabel.QueuePlayChanged]
            })) { hit ->
            val selected = state.savedStart(hit, if (filterToLocal) available().orEmpty() else null)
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
        if (!offline) AccountQueueButton(session, library, !naming && !busy, expired, didLoad)
        if (!television) AlbumIcon(language[InterfaceLabel.Back],
            if (naming) R.drawable.oh_arrow_left else R.drawable.oh_x,
            click = ::back)
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val more by library.hasMoreSongs.collectAsState()
    val start by library.windowStart.collectAsState()
    val paged = more || start > 0
    val order by library.upcoming.collectAsState()
    val editor = editing
    val hasQueue = order.count > 0 && library.current != null
    val browsing = !naming
    val listScroll = if (!television && naming) rememberLazyListState() else savedScroll
    val area = if (television) Modifier.fillMaxSize() else Modifier.fillMaxWidth().padding(top = 12.dp)
    LazyColumn(area, state = listScroll, contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!television && browsing && (current != null || hasQueue)) item(key = "active-queue-status") {
            ActiveQueueStatusCard(
                current = current,
                trackCount = if (hasQueue) order.count else current?.count ?: 0,
                canSave = hasQueue && !offline,
                busy = busy,
                language = language,
                onSave = {
                    error = null
                    creating = true
                }
            )
        }
        item {
            if (!television) {
                val headerCardShape = RoundedCornerShape(14.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .phonePanel(panel, headerCardShape)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f), headerCardShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(language[InterfaceLabel.LocalQueues], color = muted, style = MaterialTheme.typography.labelLarge)
                    if (browsing) {
                        if (!busy && rows.isEmpty() && error == null) {
                            Text(language[InterfaceLabel.EmptyQueues], color = lettering, fontWeight = FontWeight.SemiBold)
                            if (!hasQueue) Text(language[InterfaceLabel.EmptyQueueHint], color = muted)
                        }
                        if (hasQueue && (current != null || offline)) {
                            SecondaryButton(onClick = {
                                error = null
                                creating = true
                            }, enabled = !busy) {
                                Icon(painterResource(R.drawable.oh_bookmark), null, Modifier.size(18.dp))
                                Text(language[InterfaceLabel.SaveQueue], Modifier.padding(start = 6.dp))
                            }
                        }
                    }
                    if (naming) {
                        if (editor == null && paged) {
                            val notice = language[if (start > 0) InterfaceLabel.QueuePageOffset else InterfaceLabel.QueuePage]
                            Text(notice.replace("{n}", order.count.toString()).replace("{first}", (start + 1).toString()), color = muted)
                        }
                        val field = if (editor == null) language[InterfaceLabel.QueueName] else language[InterfaceLabel.NewName]
                        val save = language[when {
                            editor != null -> InterfaceLabel.SaveName
                            paged -> InterfaceLabel.SaveLoaded
                            else -> InterfaceLabel.PinSave
                        }]
                        val focus = remember { FocusRequester() }
                        Text(field, color = lettering, fontWeight = FontWeight.Medium)
                        OutlinedTextField(name, { if (it.length <= 100) name = it }, singleLine = true, enabled = !busy && (editor != null || hasQueue),
                            shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = field })
                        LaunchedEffect(focus) { focus.requestFocus() }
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
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrimaryButton(onClick = submit, enabled = enabled) { Text(save) }
                            TextButton(onClick = ::reset, enabled = !busy) { Text(language[InterfaceLabel.Cancel]) }
                        }
                    }
                    if (session.offlineOnly || (offline && library.downloads != null)) {
                        Text(language[InterfaceLabel.QueueOffline], color = muted)
                    } else if (!naming && library.downloads != null && rows.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(language[InterfaceLabel.QueueLoadLocal], modifier = Modifier.weight(1f), color = lettering)
                            ListeningSwitch(onlyDownloads, { onlyDownloads = it; error = null }, enabled = !busy)
                        }
                    }
                    if (browsing && !filterToLocal && !busy) previous?.let { title ->
                        HorizontalDivider(color = muted.copy(alpha = 0.25f))
                        SecondaryButton(onClick = {
                            library.restorePrevious()
                            didLoad()
                        }) {
                            Text(language[InterfaceLabel.RestoreQueue])
                        }
                        Text(title, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else {
                Text(language[InterfaceLabel.LocalQueues], color = muted)
                if (naming || library.current != null) {
                    if (editor == null && paged) {
                        val notice = language[if (start > 0) InterfaceLabel.QueuePageOffset else InterfaceLabel.QueuePage]
                        Text(notice.replace("{n}", order.count.toString()).replace("{first}", (start + 1).toString()), color = muted)
                    }
                    val field = if (editor == null) language[InterfaceLabel.QueueName] else language[InterfaceLabel.NewName]
                    val save = language[when {
                        editor != null -> InterfaceLabel.SaveName
                        paged -> InterfaceLabel.SaveLoaded
                        else -> InterfaceLabel.SaveQueue
                    }]
                    OutlinedTextField(name, { if (it.length <= 100) name = it }, singleLine = true, enabled = !busy,
                        modifier = Modifier.fillMaxWidth().remoteSearchNavigation(true), label = { Text(field) })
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (enabled) Key(save, click = submit)
                        if (editor != null) Key(language[InterfaceLabel.Cancel]) { reset() }
                    }
                }
                if (session.offlineOnly || (offline && library.downloads != null)) Text(language[InterfaceLabel.QueueOffline], color = muted)
                else if (!naming && library.downloads != null && rows.isNotEmpty()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(language[InterfaceLabel.QueueLoadLocal], modifier = Modifier.weight(1f))
                        ListeningSwitch(onlyDownloads, { onlyDownloads = it; error = null }, enabled = !busy)
                    }
                }
                if (browsing && !filterToLocal && !busy) previous?.let { title ->
                    Key(language[InterfaceLabel.RestoreQueue]) {
                        library.restorePrevious()
                        didLoad()
                    }
                    Text(title, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (busy) LinearProgressIndicator()
                if (!busy && rows.isEmpty()) Text(language[InterfaceLabel.EmptyQueues], color = muted)
            }
        }
        if (browsing) items(rows, key = { it.id.toString() }) { row ->
            if (!television) {
                val activeRow = current?.id == row.id
                val rowShape = RoundedCornerShape(14.dp)
                val rowBorder = if (activeRow) lime else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .phonePanel(panel, rowShape)
                        .border(if (activeRow) 1.5.dp else 1.dp, rowBorder, rowShape)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            if (activeRow) Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                ActiveQueueBadge()
                                Text(language[InterfaceLabel.CurrentQueue], color = lime,
                                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }
                            Text(row.name, color = lettering, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(language.trackCount(row.count), color = muted,
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        AlbumIcon(language[InterfaceLabel.ReviewQueue], R.drawable.oh_eye, raised = false) { open(row, true) }
                        AlbumIcon(language[InterfaceLabel.RenameQueue], R.drawable.oh_pencil, raised = false) {
                            if (!busy) { error = null; editing = row; name = row.name }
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
internal fun QueueReview(library: LibraryPlayer, cacheOnly: Boolean, row: QueueName, state: QueueSnapshot, television: Boolean, close: () -> Unit,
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
    val notice = if (skipped > 0) language[if (skipped == 1) InterfaceLabel.QueueSkipOne else InterfaceLabel.QueueSkipMany]
        .replace("{n}", skipped.toString()) else null
    val resumeLabel = language[InterfaceLabel.QueueStartAt].replace("{time}", time) + " · " + resume.title
    val list = rememberLazyListState(initialFirstVisibleItemIndex = if (television) state.index else 0)
    val scope = rememberCoroutineScope()
    fun loadBookmark() = load(QueueHit(state.index, resume.id))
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
        if (television) {
            Text(row.name, Modifier.weight(1f), color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Key(language[InterfaceLabel.LoadPaused], click = ::loadBookmark)
            Key(language[InterfaceLabel.QueueMenu]) { options = true }
        } else {
            Text(row.name, Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            AlbumIcon(language[InterfaceLabel.QueueMenu], R.drawable.oh_ellipsis_vertical) { options = true }
        }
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
                if (!television) Key(language[InterfaceLabel.LoadPaused]) {
                    options = false
                    loadBookmark()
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
    if (television) {
        notice?.let { Text(it, color = lime) }
        Text(resumeLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(language[InterfaceLabel.QueuePickStart], color = muted)
    }
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(vertical = 16.dp)) {
        // Always show the skipped-song warning first. Only the list index has
        // a summary offset. The saved queue and repeated songs keep their positions.
        if (!television) item(key = "summary") {
            Column(Modifier.fillMaxWidth().padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                notice?.let { Text(it, color = lime) }
                Text(resumeLabel, color = lettering, style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(onClick = ::loadBookmark) { Text(language[InterfaceLabel.LoadPaused]) }
                    if (state.index > 0) {
                        val hint = language[InterfaceLabel.QueueJumpHint]
                        SecondaryButton(onClick = { scope.launch { list.scrollToItem(state.index + 1) } },
                            modifier = Modifier.semantics { onClick(label = hint, action = null) }) {
                            Icon(painterResource(R.drawable.oh_bookmark), null, Modifier.size(18.dp))
                            Text(language[InterfaceLabel.QueueResume], Modifier.padding(start = 6.dp))
                        }
                    }
                }
                Text(language[InterfaceLabel.QueuePickStart], color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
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
            text = {
                val detail = (hit.position + 1).toString() + " · " + tracks[hit.position].title +
                    if (hit.position == state.index) " · " + time else " · 0:00"
                Text(detail, if (television) Modifier else Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()))
            },
            confirmButton = { Key(language[InterfaceLabel.LoadPaused]) { selected = null; load(hit) } },
            dismissButton = { Key(language[InterfaceLabel.Cancel]) { selected = null } })
    }
}

@Composable
internal fun ActiveQueueStatusCard(
    current: QueueName?,
    trackCount: Int,
    canSave: Boolean,
    busy: Boolean,
    language: AppLanguage,
    onSave: () -> Unit
) {
    val statusShape = RoundedCornerShape(14.dp)
    val statusBorder = if (current != null) lime.copy(alpha = 0.55f) else MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier
            .fillMaxWidth()
            .phonePanel(panel, statusShape)
            .border(1.dp, statusBorder, statusShape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            ActiveQueueBadge()
            Text(language.trackCount(trackCount), color = muted, style = MaterialTheme.typography.bodySmall)
        }
        Text(
            current?.name ?: language[InterfaceLabel.QueueNotSaved],
            color = lettering,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (current != null) {
            Text(
                language[InterfaceLabel.QueueKeepsOrder],
                color = muted,
                style = MaterialTheme.typography.bodySmall
            )
        } else if (canSave) {
            PrimaryButton(onClick = onSave, enabled = !busy) {
                Icon(painterResource(R.drawable.oh_bookmark), null, Modifier.size(18.dp))
                Text(language[InterfaceLabel.SaveQueue], Modifier.padding(start = 6.dp))
            }
        }
    }
}

@Composable
private fun ActiveQueueBadge() {
    Surface(
        color = actionFill,
        contentColor = actionInk,
        shape = CircleShape
    ) {
        Text(
            LocalLanguage.current.active[InterfaceLabel.QueueActiveBadge],
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}
