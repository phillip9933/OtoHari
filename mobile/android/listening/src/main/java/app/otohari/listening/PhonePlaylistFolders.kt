package app.otohari.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private data class FolderScope(val id: String?) // null id = root, absent scope = flat list
private data class FolderVisit(val index: Int, val offset: Int, val shelf: String?, val query: String)
internal sealed interface FolderAction {
    data class Create(val parent: String?) : FolderAction
    data class Manage(val folder: PlaylistFolder) : FolderAction
    data class Rename(val folder: PlaylistFolder) : FolderAction
    data class Delete(val folder: PlaylistFolder) : FolderAction
    data class Move(val folder: PlaylistFolder) : FolderAction
    data class File(val playlists: List<Pin>) : FolderAction {
        constructor(playlist: Pin) : this(listOf(playlist))
        init { require(playlists.isNotEmpty() && playlists.all { it.kind == Kind.Playlist }) }
    }
}

/** Bound to one LibraryState (one authenticated session). No disk or cross-user cache. */
@Stable
internal class PhonePlaylistFolders(private val state: LibraryState) {
    private val positions = mutableMapOf<FolderScope?, FolderVisit>()
    private var scope by mutableStateOf<FolderScope?>(null)
    var current by mutableStateOf<PlaylistFolders?>(null)
        private set
    var sheet by mutableStateOf<FolderAction?>(null)
    var unsupported by mutableStateOf(false)
    val available get() = !state.television && !state.account.offlineOnly && state.store?.online != false && !unsupported
    val scoped get() = scope != null
    val activeId get() = scope?.id
    val children get() = current?.folders.orEmpty().filter { it.parentId == activeId }
    val home get() = state.home
    var notice by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    private var folderSort by mutableStateOf<Boolean?>(null)
    val folderOrder get() = activeId != null && folderSort == null
    val descending get() = if (activeId != null) folderSort == true else state.descendingPlaylists

    fun cycleSort() {
        if (activeId == null) state.descendingPlaylists = !state.descendingPlaylists
        else folderSort = when (folderSort) { null -> false; false -> true; true -> null }
        positions.clear()
        state.scroll = LazyListState()
    }

    fun filtered(picks: List<Pick>): List<Pick> {
        if (!scoped) return picks
        val snapshot = current ?: return emptyList()
        if (activeId == null) return picks.filter { snapshot.folderFor(it.pin) == null }
        return if (snapshot[activeId] == null) emptyList() else snapshot.scoped(picks, activeId)
    }

    fun update(snapshot: PlaylistFolders) {
        if (activeId != null && snapshot[activeId] == null) {
            select(null)
            notice = "This folder is no longer available."
        }
        current = snapshot
        home.refreshFolderPins(snapshot)
    }

    fun toggle() {
        notice = null
        if (scoped) all() else { loading = true; select(null) }
    }

    fun openPin(id: String) {
        loading = true
        select(id)
    }

    fun clear() {
        positions.clear()
        notice = null
        loading = false
        scope = null
        sheet = null
        current = null
        folderSort = null
    }

    fun back(): Boolean {
        if (!scoped) return false
        if (activeId == null) all() else select(current?.get(activeId)?.parentId)
        return true
    }

    fun all() { loading = false; navigate(null) }
    fun select(id: String?) = navigate(FolderScope(id))
    private fun navigate(to: FolderScope?) {
        if (to == scope) return
        val scroll = state.scroll
        positions[scope] = FolderVisit(scroll.firstVisibleItemIndex, scroll.firstVisibleItemScrollOffset,
            state.playlistFilter, state.source.query)
        scope = to
        val visit = positions.remove(to)
        state.playlistFilter = visit?.shelf
        state.scroll = if (visit != null && visit.query == state.source.query)
            LazyListState(visit.index, visit.offset) else LazyListState()
        state.restored = null
    }
}

@Composable
internal fun PlaylistFolderHost(state: LibraryState, foreground: Boolean) {
    val browser = state.folders
    val action = browser.sheet
    // The flat list never waits on folders. Hydrate on entry and reconcile
    // remote moves on foregrounding. A newer edit wins over a slow read.
    LaunchedEffect(browser, foreground, browser.available, browser.scoped) {
        if (!browser.available) {
            browser.all()
            browser.sheet = null
            return@LaunchedEffect
        }
        if (!foreground || !browser.scoped) return@LaunchedEffect
        val previous = browser.current
        try {
            val fresh = state.account.playlistFolders()
            ensureActive()
            if (browser.current === previous) browser.update(fresh)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { state.signOut() }
          catch (e: Exception) {
              if (browser.current === previous) {
                  browser.all()
                  browser.unsupported = e is PlaylistFoldersUnavailable
                  browser.notice = if (browser.unsupported) "Playlist folders aren’t available on this server."
                      else "Couldn’t load folders. Tap the folder button to try again."
              }
          } finally { browser.loading = false }
    }
    if (action != null) key(browser, action) {
        FolderSheet(state.account, browser, action, state.signOut)
    }
}

@Composable
internal fun PlaylistBreadcrumbs(browser: PhonePlaylistFolders) {
    val path = browser.activeId?.takeIf { browser.current?.get(it) != null }?.let { browser.current?.path(it) }.orEmpty()
    if (path.isEmpty()) return
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { browser.select(null) }) { Text("Playlists") }
        for (folder in path) {
            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(14.dp), tint = muted)
            if (folder.id == browser.activeId) {
                Text(folder.name, Modifier.padding(horizontal = 8.dp).widthIn(max = 200.dp).semantics { heading() },
                    color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                AlbumIcon("Manage folder " + folder.name, R.drawable.oh_ellipsis_vertical, raised = false) {
                    browser.sheet = FolderAction.Manage(folder)
                }
            } else TextButton({ browser.select(folder.id) }) {
                Text(folder.name, Modifier.widthIn(max = 160.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun PlaylistFolderRow(name: String, open: () -> Unit, manage: () -> Unit, pinned: Boolean = false) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 56.dp).clickable(role = Role.Button, onClick = open),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(48.dp).phonePanel(phoneRaised, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.oh_folder), null, Modifier.size(24.dp), tint = lime)
            }
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (pinned) Text("Playlist folder", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(16.dp), tint = muted)
        }
        if (pinned) AlbumIcon("Unpin folder $name", R.drawable.oh_pin, raised = false, active = true, click = manage)
        else AlbumIcon("Manage folder $name", R.drawable.oh_ellipsis_vertical, raised = false, click = manage)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderSheet(account: DroppedNeedle.Session, browser: PhonePlaylistFolders, initial: FolderAction, expired: () -> Unit) {
    var action by remember { mutableStateOf(initial) }
    var revision by remember { mutableIntStateOf(0) }
    var snapshot by remember { mutableStateOf<PlaylistFolders?>(null) }
    var edit by remember { mutableStateOf<PlaylistFolderChange?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var unsupported by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    val saving = edit != null
    val files = (initial as? FolderAction.File)?.playlists.orEmpty().distinctBy { it.id }
    fun close() {
        if (!saving) {
            browser.sheet = null
            if (unsupported) browser.unsupported = true
        }
    }
    fun show(next: FolderAction) { message = null; action = next }
    LaunchedEffect(revision, edit) {
        val change = edit
        if (change == null && !loading) return@LaunchedEffect
        var moved = 0
        var created: PlaylistFolder? = null
        try {
            val before = snapshot
            var next = if (change == null) account.playlistFolders() else requireNotNull(before)
            if (change != null && change !is PlaylistFolderChange.File) {
                next = account.changePlaylistFolders(next, change)
                ensureActive()
                if (change is PlaylistFolderChange.Create) {
                    created = next.folders.singleOrNull { before?.get(it.id) == null &&
                        it.name == change.name.trim() && it.parentId == change.parentId }
                    if (created == null) throw PlaylistFoldersChanged(next)
                }
                if (change is PlaylistFolderChange.Delete && browser.activeId == change.id) browser.back()
                browser.update(next)
            }
            if (files.isNotEmpty() && change != null) {
                val target = created?.id ?: (change as PlaylistFolderChange.File).folderId
                // DN accepts one playlist per write. Each response becomes the
                // next expected revision. Stop on conflict or unknown outcome.
                for (file in files) {
                    if (next.folderFor(file) == target) continue
                    next = account.changePlaylistFolders(next, PlaylistFolderChange.File(file, target))
                    ensureActive()
                    if (next.folderFor(file) != target) throw PlaylistFoldersChanged(next)
                    moved++
                    browser.update(next)
                }
            }
            ensureActive()
            browser.update(next)
            snapshot = next
            when {
                change != null -> {
                    if (created != null && files.isEmpty()) browser.select(created.id)
                    if (files.isNotEmpty()) browser.notice = if (moved == 1) "Moved 1 playlist." else "Moved $moved playlists."
                    browser.sheet = null
                }
                initial is FolderAction.Manage -> {
                    val fresh = next[initial.folder.id]
                    if (fresh == null) { browser.notice = "This folder is no longer available."; close() }
                    else action = FolderAction.Manage(fresh)
                }
                initial is FolderAction.Create && initial.parent != null && next[initial.parent] == null -> {
                    browser.notice = "This folder is no longer available."
                    close()
                }
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (e: Exception) {
              snapshot = null
              action = initial
              unsupported = e is PlaylistFoldersUnavailable
              if (unsupported) browser.all()
              message = buildString {
                  if (created != null) append("Folder created. ")
                  if (moved > 0) append("Moved $moved of " + files.size + ". ")
                  append(when {
                      unsupported -> "Playlist folders aren’t available on this server."
                      e is PlaylistFoldersChanged -> "Folders changed in DroppedNeedle. Reload and review before continuing."
                      change == null -> "Couldn’t load folders. Your playlists are still available."
                      else -> "Couldn’t confirm the last change. Reload and review before continuing."
                  })
              }
          } finally {
              loading = false
              edit = null
          }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || edit == null })
    // Observe the response in the same composition that launches the read. A fast
    // reply can arrive before the dialog has attached its own snapshot observer.
    val data = snapshot
    val pending = loading || saving
    ModalBottomSheet(onDismissRequest = ::close, sheetState = sheet, containerColor = panel, contentColor = lettering) {
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 18.dp).padding(bottom = 16.dp)) {
            val screen = action
            val title = when (screen) {
                is FolderAction.Create -> "New folder"
                is FolderAction.Manage -> screen.folder.name
                is FolderAction.Rename -> "Rename folder"
                is FolderAction.Move -> "Move folder"
                is FolderAction.Delete -> "Delete folder?"
                is FolderAction.File -> "Move to folder"
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (screen !is FolderAction.Manage && screen != initial) AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false) {
                    if (!saving) show(initial)
                }
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = ::close, enabled = !saving) { Text("Cancel") }
            }
            when {
                pending -> LinearProgressIndicator(Modifier.fillMaxWidth())
                data == null -> Column(Modifier.verticalScroll(rememberScrollState())) {
                    message?.let { Text(it, Modifier.padding(vertical = 8.dp), color = muted) }
                    if (!unsupported) TextButton(onClick = { loading = true; message = null; revision++ }) {
                        Text("Reload folders")
                    }
                }
                screen is FolderAction.File || screen is FolderAction.Move ->
                    FolderList(browser, screen, data, ::show) { edit = it }
                else -> FolderEditor(screen, data, browser, files.isNotEmpty(), ::show) { edit = it }
            }
        }
    }
}

@Composable
private fun ColumnScope.FolderList(browser: PhonePlaylistFolders, screen: FolderAction, data: PlaylistFolders,
                                   show: (FolderAction) -> Unit, save: (PlaylistFolderChange) -> Unit) {
    val files = (screen as? FolderAction.File)?.playlists.orEmpty()
    val move = (screen as? FolderAction.Move)?.folder
    val origins = files.map { data.folderFor(it) }.distinct()
    val origin = if (move != null) move.parentId else origins.singleOrNull()
    var choice by remember(screen, data) { mutableStateOf(origin) }
    var picked by remember(screen, data) { mutableStateOf(origins.size <= 1) }
    val rows = remember(data, move) { data.destinations(move?.id) }
    key(screen, data) {
        LazyColumn(Modifier.weight(1f, fill = false)) {
            item {
                Text(move?.name ?: files.singleOrNull()?.title ?: (files.size.toString() + " playlists"),
                    Modifier.padding(vertical = 6.dp), color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            if (files.isNotEmpty()) item {
                MenuAction(false, R.drawable.oh_plus, "New folder") { show(FolderAction.Create(browser.activeId)) }
            }
            item { HorizontalDivider(color = muted.copy(alpha = .28f)) }
            item {
                val label = if (move != null) "Top level" else if (origins.any { it != null }) "Move out of folder" else "Unfiled"
                FolderChoice(label, picked && choice == null, 0, R.drawable.oh_list) { choice = null; picked = true }
            }
            items(rows, key = { it.folder.id }) { row ->
                FolderChoice(row.folder.name, picked && choice == row.folder.id, row.depth, R.drawable.oh_folder) {
                    choice = row.folder.id
                    picked = true
                }
            }
        }
    }
    val destination = if (!picked) "Choose a folder" else choice?.let { data.path(it).joinToString(" › ") { folder -> folder.name } }
        ?: if (move == null) "Unfiled" else "Top level"
    HorizontalDivider(color = muted.copy(alpha = .28f))
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(destination, Modifier.weight(1f), color = muted, style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.StartEllipsis)
        PrimaryButton(onClick = {
            save(if (move == null) PlaylistFolderChange.File(files.first(), choice)
                else PlaylistFolderChange.Move(move.id, choice))
        }, enabled = picked && (origins.size > 1 || choice != origin)) { Text("Move here") }
    }
}

@Composable
private fun FolderChoice(title: String, active: Boolean, depth: Int, icon: Int, choose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = (depth.coerceAtMost(4) * 14).dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(role = Role.Button, onClick = choose)
            .semantics { selected = active }.padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            val ink = if (active) lime else lettering
            Icon(painterResource(icon), null, Modifier.size(20.dp), tint = ink)
            Text(title, Modifier.weight(1f), color = ink,
                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
            if (active) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(20.dp), tint = lime)
        }
    }
}

@Composable
private fun FolderEditor(screen: FolderAction, data: PlaylistFolders, browser: PhonePlaylistFolders,
                         filing: Boolean, show: (FolderAction) -> Unit, save: (PlaylistFolderChange) -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        when (screen) {
            is FolderAction.Manage -> {
                val f = data[screen.folder.id] ?: return@Column
                if (browser.home.canEdit) {
                    val pinned = f.id in browser.home.folderPins
                    MenuAction(false, R.drawable.oh_pin, if (pinned) "Unpin from Home" else "Pin to Home") {
                        browser.home.pinFolder(f.id, if (pinned) null else f.name)
                        browser.sheet = null
                    }
                }
                MenuAction(false, R.drawable.oh_plus, "New subfolder") { show(FolderAction.Create(f.id)) }
                MenuAction(false, R.drawable.oh_pencil, "Rename folder") { show(FolderAction.Rename(f)) }
                MenuAction(false, R.drawable.oh_folder, "Move folder") { show(FolderAction.Move(f)) }
                HorizontalDivider()
                MenuAction(false, R.drawable.oh_trash, "Delete folder") { show(FolderAction.Delete(f)) }
            }
            is FolderAction.Delete -> {
                Text(screen.folder.name, style = MaterialTheme.typography.titleMedium)
                Text("Subfolders move up one level and playlists become unfiled. No playlists or music will be deleted.", color = muted)
                PrimaryButton(onClick = { save(PlaylistFolderChange.Delete(screen.folder.id)) },
                    colors = ButtonDefaults.buttonColors(warning, MaterialTheme.colorScheme.onError)) { Text("Delete folder") }
            }
            is FolderAction.Create, is FolderAction.Rename -> {
                val old = (screen as? FolderAction.Rename)?.folder
                val parent = (screen as? FolderAction.Create)?.parent ?: old?.parentId
                var name by remember(screen) { mutableStateOf(old?.name.orEmpty()) }
                val valid = PlaylistFolders.validName(name)
                Text(parent?.let { data.path(it).joinToString(" / ") { f -> f.name } } ?: "Top level", color = muted)
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), singleLine = true,
                    shape = RoundedCornerShape(12.dp), label = { Text("Folder name") }, isError = name.isNotEmpty() && !valid)
                if (name.isNotEmpty() && !valid) Text("Use 1 to 200 characters on one line.", color = warning)
                PrimaryButton(enabled = valid && name.trim() != old?.name, onClick = {
                    save(if (old == null) PlaylistFolderChange.Create(name, parent) else PlaylistFolderChange.Rename(old.id, name))
                }) { Text(if (filing) "Create and move" else if (old == null) "Create folder" else "Save") }
            }
            else -> Unit
        }
    }
}
