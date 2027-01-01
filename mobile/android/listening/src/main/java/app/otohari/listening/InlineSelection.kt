package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlin.math.abs

// A repeated track is a separate occurrence. Never apply indexes to a reordered list.
internal class InlineRows private constructor(val songs: List<Track>, val albums: CollectionSelection?, val offline: Boolean) {
    constructor(songs: List<Track>, offline: Boolean = false) : this(songs, null, offline)
    constructor(collections: CollectionSelection) : this(emptyList(), collections, false)

    private val positions = albums?.rows?.mapIndexed { index, pin -> pin.key to index }?.toMap().orEmpty()
    fun index(pin: Pin) = positions[pin.key]
    val size get() = albums?.rows?.size ?: songs.size
    fun label(index: Int) = albums?.rows?.get(index)?.title ?: songs[index].title
    suspend fun resolve(chosen: Set<Int>, session: DroppedNeedle.Session, layout: HomeLayout): List<Track> =
        albums?.choosing(chosen)?.review(session, layout)?.selected() ?: chosen.map(songs::get)
}

// Keep row measurements stable while the checkmark replaces the row controls.
internal val LocalSelectingCell = compositionLocalOf { false }
internal val LocalSelection = staticCompositionLocalOf<InlineSelection?> { null }

internal class InlineSelection(val scroll: LazyListState) {
    var rows by mutableStateOf<InlineRows?>(null)
        private set
    var chosen by mutableStateOf<Set<Int>>(emptySet())
        private set
    var busy by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var viewport: LayoutCoordinates? = null
    val cells = mutableMapOf<Pair<InlineRows, Int>, LayoutCoordinates>()
    var pointer by mutableStateOf<Offset?>(null)
    var dragging = false
    private var origin = -1
    private var previous = -1
    private var before = emptySet<Int>()

    fun close() {
        rows = null
        pointer = null
        dragging = false
        chosen = emptySet()
        before = emptySet()
        busy = false
        error = null
    }

    fun activate(group: InlineRows) {
        close()
        rows = group
    }

    fun begin(group: InlineRows, index: Int) {
        if (busy || index !in 0 until group.size) return
        if (rows !== group) close()
        rows = group
        before = chosen
        dragging = true
        origin = index
        previous = index
        toggle(index)
    }

    fun toggle(index: Int) {
        if (!busy && index in 0 until (rows?.size ?: 0)) {
            error = null
            chosen = if (index in chosen) chosen - index else chosen + index
        }
    }

    fun all(select: Boolean) {
        if (busy) return
        error = null
        chosen = if (select) chosen + (0 until (rows?.size ?: 0)) else emptySet()
    }

    fun visit(point: Offset) {
        val group = rows ?: return
        val bounds = viewport?.takeIf { it.isAttached }?.boundsInRoot() ?: return
        if (!dragging || busy || bounds.height < 2f || bounds.width < 2f) return
        val hit = Offset((bounds.left + point.x).coerceIn(bounds.left + 1f, bounds.right - 1f),
            (bounds.top + point.y).coerceIn(bounds.top + 1f, bounds.bottom - 1f))
        val index = cells.entries.firstOrNull { (key, cell) ->
            key.first === group && cell.isAttached && hit in cell.boundsInRoot()
        }?.key?.second ?: return
        if (index == previous) return
        previous = index
        // Rebuild from the pre-gesture set so backtracking also restores earlier choices.
        val range = minOf(origin, index)..maxOf(origin, index)
        chosen = before.toMutableSet().apply {
            if (origin in before) removeAll(range.toSet()) else addAll(range)
        }
    }
}

/** Keep the viewport stationary when selection replaces category actions. */
@Composable
internal fun CategoryActionsSlot(active: Boolean, bar: @Composable () -> Unit, actions: @Composable () -> Unit) {
    val density = LocalDensity.current
    var height by remember { mutableIntStateOf(0) }
    if (active) {
        Column(Modifier.heightIn(min = with(density) { height.toDp() }), verticalArrangement = Arrangement.Center) { bar() }
    } else Column(Modifier.onGloballyPositioned { height = it.size.height }) { actions() }
}

/** Observe from the viewport so scrolling the original cell off screen doesn't end a drag. */
@Composable
internal fun ColumnScope.SelectionViewport(state: InlineSelection?, content: @Composable ColumnScope.() -> Unit) {
    if (state == null) { content(); return }
    // Keep the parent gesture installed across selection changes. Removing an
    // ancestor pointer handler cancels the ongoing long press on Android.
    val zone = with(LocalDensity.current) { 56.dp.toPx() }
    LaunchedEffect(state, state.pointer?.let { it.y < zone || it.y > (state.viewport?.size?.height ?: 0) - zone }) {
        var previous = 0L
        var since = 0L
        var direction = 0
        while (isActive) {
            val point = state.pointer ?: break
            val height = state.viewport?.size?.height ?: break
            val edge = minOf(zone, height / 4f).coerceAtLeast(1f)
            val speed = when {
                point.y < edge -> (point.y - edge) / edge
                point.y > height - edge -> (point.y - height + edge) / edge
                else -> break
            }.coerceIn(-1f, 1f)
            val time = withFrameMillis { it }
            if (direction != speed.compareTo(0f)) { direction = speed.compareTo(0f); since = time }
            val delta = (time - previous).coerceIn(1L, 32L)
            previous = time
            val acceleration = ((time - since - 450) / 1800f).coerceIn(0f, 1f)
            val moved = state.scroll.scrollBy(speed * delta * (0.7f + acceleration * 1.4f))
            if (abs(moved) < .1f) break
            state.pointer?.let(state::visit)
        }
    }
    CompositionLocalProvider(LocalSelection provides state) {
        Column(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { state.viewport = it }
            .pointerInput(state) {
                awaitEachGesture {
                    val down = awaitFirstDown(false, PointerEventPass.Initial)
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            val touch = event.changes.singleOrNull() ?: break
                            if (!touch.pressed) break
                            if (state.rows != null && (state.pointer != null || (touch.position - down.position).getDistance() > viewConfiguration.touchSlop)) {
                                if (!state.dragging) break
                                state.pointer = touch.position
                                state.visit(touch.position)
                                touch.consume()
                            }
                        }
                    } finally {
                        state.dragging = false
                        state.pointer = null
                    }
                }
            }, content = content)
    }
}

@Composable
internal fun SelectionCell(rows: InlineRows?, index: Int?, grid: Boolean = false, content: @Composable (hold: () -> Unit) -> Unit) {
    val state = LocalSelection.current
    if (state == null || rows == null || index == null || index !in 0 until rows.size) {
        content({})
        return
    }
    val key = rows to index
    DisposableEffect(state, key) { onDispose { state.cells.remove(key) } }
    val holding = { state.begin(rows, index) }
    val active = state.rows === rows
    val checked = active && index in state.chosen
    Box(Modifier.onGloballyPositioned { state.cells[key] = it }) {
        CompositionLocalProvider(LocalSelectingCell provides active) {
            Box(if (active) Modifier.clearAndSetSemantics {} else Modifier) { content(holding) }
        }
        if (active) {
            val shape = RoundedCornerShape(9.dp)
            Box(Modifier.matchParentSize()
                .then(if (checked) Modifier.background(lime.copy(alpha = .17f), shape).border(2.dp, lime, shape) else Modifier)
                .semantics {
                    selected = checked
                    toggleableState = androidx.compose.ui.state.ToggleableState(checked)
                    contentDescription = rows.label(index)
                }
                .combinedClickable(role = Role.Checkbox, onLongClick = holding, onClick = { state.toggle(index) })) {
                Box(Modifier.align(if (grid) Alignment.TopEnd else Alignment.CenterEnd).padding(8.dp).size(32.dp)
                    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                  Box(Modifier.size(24.dp)
                    .background(if (checked) actionFill else MaterialTheme.colorScheme.surface, RoundedCornerShape(5.dp))
                    .border(1.dp, if (checked) lime else muted, RoundedCornerShape(5.dp)), contentAlignment = Alignment.Center) {
                    if (checked) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(16.dp),
                        tint = actionInk)
                  }
                }
            }
        }
    }
}

internal enum class SelectionAction(val label: String, val icon: Int) {
    Play("Play", R.drawable.oh_play), Shuffle("Shuffle", R.drawable.oh_shuffle),
    Next("Play next", R.drawable.oh_list_start), UpNext("Add to Up Next", R.drawable.oh_list_plus),
    Queue("Add to queue", R.drawable.oh_list_end), Playlist("Add to playlist", R.drawable.oh_list_music),
    Download("Save offline", R.drawable.oh_download)
}

internal class PlaylistRemoval(val title: String, val entries: List<String>, val submit: (List<String>) -> Unit)

@Composable
internal fun SelectionBar(state: InlineSelection, session: DroppedNeedle.Session, layout: HomeLayout, player: LibraryPlayer,
                          expired: () -> Unit, playlist: (List<Track>) -> Unit, removal: PlaylistRemoval? = null,
                          manageDownloads: Boolean = false, libraryChanged: (() -> Unit)? = null, singleRow: Boolean = false,
                          filePlaylists: ((List<Pin>) -> Unit)? = null) {
    val rows = state.rows ?: return
    val store = if (manageDownloads && rows.offline && rows.albums == null) player.downloads else null
    val copies = remember(store, session, rows, state.chosen) {
        store?.selectedCopies(session, state.chosen.map(rows.songs::get))
    }
    var removingCopies by remember(copies) { mutableStateOf(false) }
    fun editCopies(keep: Boolean) {
        removingCopies = false
        if (copies == null || store == null || player.downloads !== store || !store.editCopies(copies, keep)) {
            state.error = "Downloads changed or are busy. Check the selection and try again."
        } else state.close()
    }
    if (removingCopies && copies != null) {
        val count = if (copies.files.size == 1) "1 offline copy" else copies.files.size.toString() + " offline copies"
        AlertDialog(onDismissRequest = { removingCopies = false },
            title = { Text("Remove $count from this device?") },
            text = { Text("Your library won’t change. These songs will be excluded from automatic downloads until you save them again.") },
            dismissButton = { TextButton(onClick = { removingCopies = false }) { Text("Keep music") } },
            confirmButton = { TextButton(onClick = { editCopies(false) }) {
                Text("Remove", color = MaterialTheme.colorScheme.error)
            } })
    }
    var confirmRemoval by remember(state, rows, removal) { mutableStateOf(false) }
    if (removal != null && confirmRemoval && state.chosen.isNotEmpty()) {
        val selected = state.chosen.map(removal.entries::get)
        val count = if (selected.size == 1) "1 track" else selected.size.toString() + " tracks"
        AlertDialog(onDismissRequest = { confirmRemoval = false },
            title = { Text("Remove from playlist?") },
            text = { Text("Remove " + count + " from “" + removal.title + "”? Your music will stay in the library.") },
            dismissButton = { TextButton(onClick = { confirmRemoval = false }) { Text("Cancel") } },
            confirmButton = { TextButton(onClick = {
                confirmRemoval = false
                state.close()
                removal.submit(selected)
            }) { Text("Remove", color = MaterialTheme.colorScheme.error) } })
    }
    var pending by remember(state, rows) { mutableStateOf<SelectionAction?>(null) }
    BackHandler { state.close() }
    LaunchedEffect(state, rows, pending) {
        val action = pending ?: return@LaunchedEffect
        try {
            val chosen = rows.resolve(state.chosen, session, layout)
            ensureActive()
            if (!state.busy || chosen.isEmpty()) return@LaunchedEffect
            val tracks = if (rows.offline || session.offlineOnly) {
                val saved = player.downloads?.selection(chosen, null)
                if (saved == null || saved.tracks.size != chosen.size) {
                    state.error = "Some songs are no longer downloaded."
                    return@LaunchedEffect
                }
                saved.tracks
            } else chosen
            when (action) {
                SelectionAction.Play -> player.play(tracks, 0)
                SelectionAction.Shuffle -> player.playShuffled(tracks)
                SelectionAction.Next -> player.enqueue(tracks, QueuePlacement.Next)
                SelectionAction.UpNext -> player.enqueue(tracks, QueuePlacement.UpNext)
                SelectionAction.Queue -> player.enqueue(tracks, QueuePlacement.End)
                SelectionAction.Playlist -> playlist(tracks)
                SelectionAction.Download -> {
                    val store = player.downloads
                    if (store == null || !store.status.value.ready || store.status.value.busy) {
                        state.error = "Downloads are busy. Try again shortly."
                        return@LaunchedEffect
                    }
                    store.save(tracks)
                }
            }
            state.close()
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (e: EmptyCollection) { state.error = "No playable tracks in “" + e.title + "”." }
          catch (_: CollectionLimit) { state.error = "Too much music. Choose fewer items." }
          catch (_: SmartLimit) { state.error = "Too many matches. Narrow your playlist rules." }
          catch (_: Exception) { state.error = "Couldn’t load the selection. Try again." }
        finally { pending = null; state.busy = false }
    }
    var reviewing by remember(state, rows, session) { mutableStateOf<List<Pin>?>(null) }
    val albums = remember(rows, state.chosen) {
        rows.albums?.rows?.let { available ->
            val chosen = state.chosen
            chosen.mapNotNull(available::getOrNull).takeIf { list ->
                list.isNotEmpty() && list.size == chosen.size && list.all { it.kind == Kind.Album }
            }
        }
    }
    reviewing?.let { selected ->
        AlbumBatchReview(session, selected, serverRequestsAllowed, expired, { reviewing = null }) {
            reviewing = null
            state.close()
            libraryChanged?.invoke()
        }
    }
    if (singleRow) state.error?.let { message ->
        // A multi-line failure could otherwise cover the last selectable row.
        val close = { state.error = null }
        AlertDialog(onDismissRequest = close,
            text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = close) { Text(LocalLanguage.current.active[InterfaceLabel.Close]) } })
    }
    PhoneSelectionBar(state.chosen.size, state::all, offline = session.offlineOnly || rows.offline,
        canDownload = player.downloads != null, busy = state.busy, error = if (singleRow) null else state.error, close = state::close,
        singleRow = singleRow,
        perform = { action ->
            if (!state.busy && state.chosen.isNotEmpty()) {
                state.error = null
                state.busy = true
                pending = action
            }
        }) { dismiss ->
        if (filePlaylists != null && rows.albums != null) {
            val selected = state.chosen.mapNotNull(rows.albums.rows::getOrNull)
            val supported = selected.isNotEmpty() && selected.size == state.chosen.size && selected.all { it.kind == Kind.Playlist }
            DropdownMenuItem(
                text = { Text(if (supported) "Move to folder" else "Folders require regular playlists") },
                enabled = supported && !state.busy,
                leadingIcon = { Icon(painterResource(R.drawable.oh_folder), null, Modifier.size(20.dp)) },
                onClick = { dismiss(); state.close(); filePlaylists(selected) })
        }
        if (albums != null && libraryChanged != null && !session.offlineOnly && session.libraryAccess != null)
            DropdownMenuItem(text = { Text("Edit my library") },
                leadingIcon = { Icon(painterResource(R.drawable.oh_library_big), null, Modifier.size(20.dp)) },
                onClick = { dismiss(); reviewing = albums })
        if (copies != null) {
            if (copies.canKeep) DropdownMenuItem(
                text = { Text("Keep downloads") },
                leadingIcon = { Icon(painterResource(R.drawable.oh_download), null, Modifier.size(20.dp)) },
                onClick = { dismiss(); editCopies(true) })
            DropdownMenuItem(
                text = { Text("Remove selected") },
                leadingIcon = { Icon(painterResource(R.drawable.oh_trash), null, Modifier.size(20.dp)) },
                onClick = { dismiss(); removingCopies = true })
        }
        if (removal != null) DropdownMenuItem(
            text = { Text("Remove from playlist") },
            leadingIcon = { Icon(painterResource(R.drawable.oh_trash), null, Modifier.size(20.dp)) },
            onClick = { dismiss(); confirmRemoval = true })
    }
}

/** Same controls for inline Library selection and the resolved track list in Discover. */
@Composable
internal fun PhoneSelectionBar(
    selectedCount: Int, selectAll: (Boolean) -> Unit, offline: Boolean, canDownload: Boolean,
    busy: Boolean = false, error: String? = null, close: (() -> Unit)? = null,
    singleRow: Boolean = false, perform: (SelectionAction) -> Unit, extras: @Composable (() -> Unit) -> Unit = {}
) {
    val enabled = !busy && selectedCount > 0
    var menu by remember { mutableStateOf(false) }
    fun apply(action: SelectionAction) {
        menu = false
        if (enabled) perform(action)
    }
    Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(16.dp)) {
        BoxWithConstraints {
            val scale = LocalDensity.current.fontScale
            val compact = maxWidth < (320 * scale).dp
            val showLabel = maxWidth >= (188 + 48 * scale).dp
            val count = "${selectedCount} selected"
            @Composable
            fun More() {
                Box {
                    IconButton(modifier = Modifier.size(48.dp), onClick = { menu = true }, enabled = enabled) {
                        Icon(painterResource(R.drawable.oh_ellipsis_vertical), "More selection actions")
                    }
                    ListeningMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        Text(count, Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            color = lime, style = MaterialTheme.typography.titleSmall)
                        val actions = if (singleRow) SelectionAction.entries
                            else listOf(SelectionAction.UpNext, SelectionAction.Queue, SelectionAction.Playlist, SelectionAction.Download)
                        for (action in actions) {
                            if (action == SelectionAction.Download && !canDownload) continue
                            if (offline && action in listOf(SelectionAction.Download, SelectionAction.Playlist)) continue
                            DropdownMenuItem(text = { Text(action.label) }, leadingIcon = {
                                Icon(painterResource(action.icon), null, Modifier.size(20.dp))
                            }, onClick = { apply(action) })
                        }
                        extras { menu = false }
                    }
                }
            }
            Column {
                Row(Modifier.fillMaxWidth().padding(start = if (close == null) 12.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (close != null) IconButton(modifier = Modifier.size(48.dp), onClick = close) { Icon(painterResource(R.drawable.oh_x), "Cancel selection") }
                    Text(count, color = lime, style = MaterialTheme.typography.titleSmall,
                        maxLines = if (singleRow) 1 else Int.MAX_VALUE, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                    if (compact || singleRow) {
                        IconButton(modifier = Modifier.size(48.dp), onClick = { selectAll(true) }, enabled = !busy) {
                            Icon(painterResource(R.drawable.oh_list_checks), "Select loaded")
                        }
                    } else {
                        TextButton(onClick = { selectAll(true) }, enabled = !busy) { Text("Select loaded") }
                    }
                    TextButton(onClick = { selectAll(false) }, enabled = enabled) { Text("Clear") }
                    if (singleRow) More()
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, Modifier.padding(horizontal = 12.dp), color = MaterialTheme.colorScheme.error) }
                if (!singleRow) Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(onClick = { apply(SelectionAction.Play) }, enabled = enabled, modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Icon(painterResource(R.drawable.oh_play_filled), if (showLabel) null else "Play", Modifier.size(18.dp))
                        if (showLabel) {
                            Spacer(Modifier.width(6.dp))
                            Text("Play")
                        }
                    }
                    for (action in listOf(SelectionAction.Shuffle, SelectionAction.Next)) {
                        FilledIconButton(modifier = Modifier.size(48.dp), onClick = { apply(action) }, enabled = enabled,
                            colors = IconButtonDefaults.filledIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.surface,
                                contentColor = MaterialTheme.colorScheme.onSurface)) {
                            Icon(painterResource(action.icon), action.label, Modifier.size(20.dp))
                        }
                    }
                    More()
                }
            }
        }
    }
}
