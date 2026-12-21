package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal sealed interface PlaylistTool {
    data object Create : PlaylistTool
    data class Export(val pin: Pin) : PlaylistTool
    data class Sharing(val pin: Pin, val leave: Boolean) : PlaylistTool
    data class ManageOnTV(val pin: Pin) : PlaylistTool
    data class Missing(val pin: Pin) : PlaylistTool
    data class Recording(val song: CatalogRecording) : PlaylistTool
    data class Add(val tracks: List<Track>) : PlaylistTool
}

/** Full-screen on both form factors. One request at a time and explicit confirmation for removal. */
@Composable
internal fun ColumnScope.PlaylistTools(session: DroppedNeedle.Session, tool: PlaylistTool, owner: String?, television: Boolean, expired: () -> Unit,
                                      changed: (Pin, Boolean) -> Unit, close: (Boolean) -> Unit) {
    if (!television && tool is PlaylistTool.Export) {
        PlaylistExport(session, tool.pin, owner, expired) { close(false) }
        return
    }
    if (!television && tool is PlaylistTool.Sharing) {
        PlaylistAccess(session, tool.pin, tool.leave, expired) { left ->
            if (left) changed(tool.pin, true)
            close(left)
        }
        return
    }
    if (tool is PlaylistTool.Missing) {
        if (!serverRequestsAllowed) LaunchedEffect(Unit) { close(false) }
        else PlaylistRequests(session, tool.pin, television, expired) { close(false) }
        return
    }
    val scope = rememberCoroutineScope()
    val preferences = LocalContext.current.getSharedPreferences("playlist-destinations", 0)
    fun recent() = owner?.let { preferences.getString(it, null) }
    val target = (tool as? PlaylistTool.ManageOnTV)?.pin
    val songs = (tool as? PlaylistTool.Add)?.tracks.orEmpty()
    val recording = (tool as? PlaylistTool.Recording)?.song
    val adding = recording != null || songs.isNotEmpty()
    var options by remember { mutableStateOf(emptyList<Pin>()) }
    var creating by remember { mutableStateOf(tool == PlaylistTool.Create) }
    var warning by remember(tool) { mutableStateOf<CopyWarning?>(null) }
    var active by remember { mutableStateOf<PlaylistDocument?>(null) }
    var confirm by remember { mutableStateOf<PlaylistChange?>(null) }
    var moving by remember { mutableStateOf<PlaylistEntry?>(null) }
    val scroll = rememberLazyListState()
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var receipt by remember { mutableStateOf<String?>(null) }

    fun back() {
        if (busy) return
        when {
            confirm != null -> confirm = null
            adding && receipt == null && (creating || active != null) -> {
                active = null; name = ""; creating = false; error = null; warning = null
            }
            else -> close(dirty || active != null)
        }
    }
    BackHandler { back() }

    fun runRequest(write: Boolean = false, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        if (write) dirty = true
        scope.launch {
            try { work() }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: PlaylistChanged) { error = "This playlist changed. Reload to check the latest version." }
            catch (_: Exception) {
                error = if (write) "Couldn’t confirm the change. Check DroppedNeedle before trying again."
                    else "Couldn’t load this playlist. Check your connection and permissions."
            } finally { busy = false }
        }
    }
    fun select(value: PlaylistDocument) {
        warning = null
        active = value
        name = value.pin.title
        creating = false
        if (target != null) changed(value.pin, false)
    }
    fun load() = runRequest {
        if (target != null) select(session.playlistDetail(target.id))
        else {
            val last = recent()
            options = session.editablePlaylists().playlistDestinations(last)
            active = null; creating = false; name = ""
            if (last != null && options.firstOrNull()?.id == last) select(session.playlistDetail(last))
        }
    }
    LaunchedEffect(tool) { if (tool != PlaylistTool.Create) load() }
    fun edit(doc: PlaylistDocument, change: PlaylistChange, check: Boolean = false) = runRequest(write = !check) {
        if (check) {
            warning = session.otherCopies(doc.pin.id, songs, recording)
            if (warning != null) return@runRequest
            dirty = true
        }
        warning = null
        val result = session.changePlaylist(doc, change)
        if (owner != null) {
            if (result == null && recent() == doc.pin.id) preferences.edit().remove(owner).apply()
            if (result != null && (change is PlaylistChange.Append || change is PlaylistChange.AddRecording))
                preferences.edit().putString(owner, result.pin.id).apply()
        }
        when {
            result == null -> { changed(doc.pin, true); close(true) }
            change is PlaylistChange.AddRecording -> receipt = "Added “${change.recording.title}” to ${doc.pin.title}"
            change is PlaylistChange.Append -> receipt = "Added " + change.songs.size +
                (if (change.songs.size == 1) " track to " else " tracks to ") + result.pin.title
            else -> {
                select(result)
                if (change is PlaylistChange.Move) {
                    // The title and optional rename controls precede the entries.
                    scroll.scrollToItem(change.to + if (result.canRename) 2 else 1)
                }
            }
        }
    }

    val doc = active
    val headingText = when {
        receipt != null -> "Playlist updated"
        creating -> "New playlist"
        adding -> "Add to playlist"
        else -> "Playlist details"
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!busy) {
                val backFocus = remember { FocusRequester() }
                Box(Modifier.focusRequester(backFocus)) { Key(if (receipt == null) "Back" else "Done", click = ::back) }
                if (adding) LaunchedEffect(doc, creating, receipt, error) {
                    withFrameNanos { }
                    backFocus.requestFocus()
                }
            }
            Spacer(Modifier.width(14.dp))
            Heading(headingText)
        }
        Text("DroppedNeedle account", color = muted)
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!busy) {
                AlbumIcon(if (receipt == null) "Back" else "Done",
                    if (receipt == null) R.drawable.oh_arrow_left else R.drawable.oh_check, raised = false, click = ::back)
            }
            Column(Modifier.weight(1f)) {
                Text(headingText, Modifier.semantics { heading() }, color = lettering,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("DroppedNeedle account", color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    val problem = error
    if (problem != null) {
        if (television) {
            Text(problem, color = MaterialTheme.colorScheme.error)
            if (adding && options.isNotEmpty()) Key("Change playlist") {
                active = null; error = null; creating = false; name = ""
            }
            if (tool != PlaylistTool.Create) Key("Reload", click = ::load)
        } else {
            Surface(Modifier.fillMaxWidth().padding(vertical = 12.dp), shape = RoundedCornerShape(14.dp),
                color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (tool != PlaylistTool.Create) PrimaryButton(onClick = ::load) { Text("Reload") }
                        if (adding && options.isNotEmpty()) SecondaryButton(onClick = {
                            active = null; error = null; creating = false; name = ""
                        }) { Text("Change playlist") }
                    }
                }
            }
        }
        return
    }
    receipt?.let { message ->
        if (television) {
            Text(message, color = lime)
        } else {
            Surface(Modifier.fillMaxWidth().padding(vertical = 12.dp), shape = RoundedCornerShape(14.dp),
                color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(painterResource(R.drawable.oh_check), null, Modifier.size(22.dp), tint = lime)
                        Text(message, color = lettering, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    PrimaryButton(onClick = ::back, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Text("Done", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        return
    }
    if (busy && doc == null) return
    if (adding) {
        if (television) {
            if (recording != null) {
                Text(recording.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("Adds a missing track without requesting a download.", color = muted)
            } else Text(songs.singleOrNull()?.title ?: "${songs.size} loaded tracks", maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else {
            Surface(Modifier.fillMaxWidth().padding(top = 6.dp), shape = RoundedCornerShape(12.dp),
                color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(painterResource(R.drawable.oh_list_plus), null, Modifier.size(20.dp), tint = lime)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val targetLabel = recording?.title ?: songs.singleOrNull()?.title ?: "${songs.size} loaded tracks"
                        Text(targetLabel, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (recording != null) {
                            Text("Adds a missing track without requesting a download.", color = muted, style = MaterialTheme.typography.bodySmall)
                        } else {
                            songs.singleOrNull()?.artist?.takeIf { it.isNotBlank() }?.let {
                                Text(it, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
    moving?.let { row ->
        doc?.moves(row)?.let { choices ->
            val entry = { index: Int -> doc.entries[index].let { it.title + " · " + it.artist } }
            val place = { to: Int ->
                moving = null
                edit(doc, PlaylistChange.Move(row.id, to))
            }
            MoveDialog(row.title, "DN playlist", choices, entry, { moving = null }, place)
        }
    }
    LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(top = 14.dp, bottom = 24.dp + if (television) 0.dp else LocalDockInset.current)) {
        if (creating || doc != null && !adding && doc.canRename) item {
            if (television) {
                OutlinedTextField(name, { name = it }, singleLine = true, enabled = !busy,
                    modifier = Modifier.fillMaxWidth(), label = { Text("Playlist name") })
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (!busy && name.isNotBlank() && (creating || name.trim() != doc?.pin?.title)) {
                        Key(if (creating) "Create playlist" else "Save name") {
                            if (creating) runRequest(write = true) {
                                val new = session.createPlaylist(name)
                                if (!adding) receipt = "Created " + new.pin.title
                                else { options = (options + new.pin).playlistDestinations(recent()); select(new) }
                            } else if (doc != null) edit(doc, PlaylistChange.Rename(name))
                        }
                    }
                    if (!busy && !creating && doc?.canDelete == true) Key("Delete playlist") { confirm = PlaylistChange.Delete }
                }
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedTextField(name, { name = it }, singleLine = true, enabled = !busy,
                            shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
                            label = { Text("Playlist name") })
                        val canSubmit = !busy && name.isNotBlank() && (creating || name.trim() != doc?.pin?.title)
                        PrimaryButton(onClick = {
                            if (creating) runRequest(write = true) {
                                val new = session.createPlaylist(name)
                                if (!adding) receipt = "Created " + new.pin.title
                                else { options = (options + new.pin).playlistDestinations(recent()); select(new) }
                            } else if (doc != null) edit(doc, PlaylistChange.Rename(name))
                        }, enabled = canSubmit, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(painterResource(if (creating) R.drawable.oh_plus else R.drawable.oh_check), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(if (creating) "Create playlist" else "Save name", fontWeight = FontWeight.Bold)
                        }
                        if (!busy && !creating && doc?.canDelete == true) {
                            TextButton(onClick = { confirm = PlaylistChange.Delete }, modifier = Modifier.fillMaxWidth()) {
                                Text("Delete playlist", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        if (!creating && doc == null && adding) {
            item {
                if (television) Key("New playlist") { creating = true }
                else SecondaryButton(onClick = { creating = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) {
                    Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New playlist", fontWeight = FontWeight.SemiBold)
                }
            }
            if (!television && options.isEmpty()) item {
                Text("No editable playlists yet. Create one above.", color = muted, style = MaterialTheme.typography.bodyMedium)
            }
            items(options, key = { it.id }) { pin ->
                if (television) {
                    Row { MusicRow(pin.title, pin.detail, false) { runRequest { select(session.playlistDetail(pin.id)) } } }
                } else {
                    Surface(onClick = { runRequest { select(session.playlistDetail(pin.id)) } },
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp),
                        color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(20.dp), tint = lime)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(pin.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (pin.detail.isNotBlank()) Text(pin.detail, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                }
            }
        }
        if (!creating && doc != null) {
            item {
                if (television) {
                    Text(doc.pin.title, color = lime)
                    Text("${doc.entries.size} entries", color = muted)
                    if (!doc.canEdit) Text("Track editing is unavailable for this playlist.", color = muted)
                    if (!busy && !doc.canRename && doc.canDelete && !adding)
                        Key("Delete playlist") { confirm = PlaylistChange.Delete }
                    if (adding && doc.canEdit && !busy)
                        Key("Add to this playlist") { edit(doc, recording?.let { PlaylistChange.AddRecording(it) } ?: PlaylistChange.Append(songs), check = true) }
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(22.dp), tint = lime)
                                Column(Modifier.weight(1f)) {
                                    Text(doc.pin.title, color = lettering, style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(if (doc.entries.size == 1) "1 entry" else "${doc.entries.size} entries",
                                        color = muted, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            if (!doc.canEdit) Text("Track editing is unavailable for this playlist.", color = muted, style = MaterialTheme.typography.bodyMedium)
                            if (adding && doc.canEdit && !busy) {
                                PrimaryButton(onClick = {
                                    edit(doc, recording?.let { PlaylistChange.AddRecording(it) } ?: PlaylistChange.Append(songs), check = true)
                                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                    Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add to this playlist", fontWeight = FontWeight.Bold)
                                }
                            }
                            if (adding && !busy) {
                                SecondaryButton(onClick = ::back, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                    shape = RoundedCornerShape(12.dp)) {
                                    Text("Change playlist")
                                }
                            }
                            if (!busy && !doc.canRename && doc.canDelete && !adding) {
                                TextButton(onClick = { confirm = PlaylistChange.Delete }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Delete playlist", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }
                    }
                }
            }
            if (television && adding && !busy) item { Key("Change playlist", click = ::back) }
            if (!adding) itemsIndexed(doc.entries, key = { _, row -> row.id }) { index, row ->
                Column {
                    Text("${index + 1}. " + row.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(row.artist, row.album, row.source).filter { it.isNotBlank() }.joinToString(" · "),
                        color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (doc.canEdit) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (index > 0) Key("Up") { edit(doc, PlaylistChange.Move(row.id, index - 1)) }
                        if (index < doc.entries.lastIndex) Key("Down") { edit(doc, PlaylistChange.Move(row.id, index + 1)) }
                        if (doc.entries.size > 1) Key("Move to…") { if (!busy) moving = row }
                        Key("Remove") { if (!busy) confirm = PlaylistChange.Remove(row.id) }
                    }
                }
            }
        }
    }
    if (doc != null) warning?.let { duplicates ->
        val fresh = songs.filterIndexed { index, _ -> index !in duplicates.indexes }
        AlertDialog(onDismissRequest = { warning = null },
            title = { Text("Already in this playlist") },
            text = {
                Column {
                    Text("Songs already here, including other copies: " + duplicates.indexes.size)
                    if (duplicates.albums.isNotEmpty()) Text(duplicates.albums.take(3).joinToString(" · "))
                }
            },
            confirmButton = {
                Column {
                    if (fresh.isNotEmpty()) TextButton(onClick = { edit(doc, PlaylistChange.Append(fresh)) }) {
                        Text("Add only new songs")
                    }
                    TextButton(onClick = {
                        edit(doc, recording?.let { PlaylistChange.AddRecording(it) } ?: PlaylistChange.Append(songs))
                    }) { Text("Add anyway") }
                }
            },
            dismissButton = { TextButton(onClick = { warning = null }) { Text("Cancel") } })
    }
    confirm?.let { change ->
        if (doc != null) {
            val row = (change as? PlaylistChange.Remove)?.let { item -> doc.entries.firstOrNull { it.id == item.row } }
            AlertDialog(onDismissRequest = { confirm = null },
                title = { Text(if (row == null) "Delete playlist?" else "Remove track?") },
                text = { Text(if (row == null) "Delete “${doc.pin.title}” from DroppedNeedle?"
                    else "Remove “${row.title}” from “${doc.pin.title}”?") },
                dismissButton = {
                    if (television) Key("Cancel") { confirm = null }
                    else TextButton(onClick = { confirm = null }) { Text("Cancel") }
                },
                confirmButton = { TextButton(onClick = { confirm = null; edit(doc, change) }) {
                    Text(if (row == null) "Delete" else "Remove", color = MaterialTheme.colorScheme.error)
                } })
        }
    }
}
