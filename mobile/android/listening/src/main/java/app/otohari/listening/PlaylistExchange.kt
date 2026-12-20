package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
private fun ExchangeHeader(title: String, pin: Pin, close: () -> Unit) {
    val language = LocalLanguage.current.active
    BackHandler(onBack = close)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = close)
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.semantics { heading() }, color = lettering, style = MaterialTheme.typography.titleLarge)
            Text(pin.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = muted)
        }
    }
}

@Composable
internal fun ColumnScope.PlaylistExport(session: DroppedNeedle.Session, pin: Pin, owner: String?, expired: () -> Unit, close: () -> Unit) {
    val language = LocalLanguage.current.active
    val context = LocalContext.current
    val prefs = context.getSharedPreferences("playlist-export-prefix", 0)
    val scope = rememberCoroutineScope()
    var format by remember { mutableStateOf(PlaylistFormat.M3U8) }
    var prefix by remember(owner) { mutableStateOf(owner?.let { prefs.getString(it, null) }.orEmpty()) }
    val valid = remember(prefix) { runCatching { format.prefix(prefix) }.getOrNull() }
    var file by remember { mutableStateOf<PlaylistFile?>(null) }
    var busy by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(format.mime)) { uri ->
        val document = file
        file = null
        if (uri == null || document == null) {
            busy = false
            if (uri != null) message = "Prepare the playlist again to save it."
        } else {
            writing = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        require(uri.scheme == "content")
                        checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(document.bytes) }
                    }
                    if (owner != null) prefs.edit().putString(owner, valid).apply()
                    message = "Saved " + document.filename + ". " + when (document.skipped) {
                        null -> "Skipped track count unavailable."
                        0 -> "No tracks skipped."
                        1 -> "One track had no exportable file."
                        else -> document.skipped.toString() + " tracks had no exportable file."
                    }
                } catch (e: CancellationException) { throw e }
                  catch (_: Exception) { message = "Couldn’t save this file. Choose another location." }
                finally { writing = false; busy = false }
            }
        }
    }
    ExchangeHeader(language[InterfaceLabel.ExportPlaylist], pin) { if (!writing) close() }
    LazyColumn(Modifier.weight(1f).imePadding(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            if (!busy) {
                PhoneChoice(language[InterfaceLabel.FileFormat], PlaylistFormat.entries, format, { it.label }) { format = it; message = null }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(prefix, { prefix = it; message = null }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(language[InterfaceLabel.PathPrefix]) }, placeholder = { Text("Music/") }, isError = valid == null)
                Text(if (valid == null) language[InterfaceLabel.PathLimit]
                    else language[InterfaceLabel.PrefixHelp],
                    color = if (valid == null) warning else muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        item {
            message?.let { Text(it, color = lettering) }
            if (busy) Text(if (writing) language[InterfaceLabel.SavingPlaylist] else language[InterfaceLabel.PreparingPlaylist], color = muted)
            else PrimaryButton(enabled = valid != null, onClick = {
                if (busy || valid == null) return@PrimaryButton
                busy = true
                message = null
                scope.launch {
                    try {
                        val ready = session.exportPlaylist(pin, format, valid)
                        file = ready
                        save.launch(ready.filename)
                    } catch (e: CancellationException) { throw e }
                      catch (_: SessionExpired) { expired() }
                      catch (_: Exception) {
                        file = null; busy = false
                        message = "Couldn’t prepare the export. Check your playlist access, DN version and file picker. The size limit is 64 MiB."
                    }
                }
            }) { Text(language[InterfaceLabel.ExportFile]) }
        }
    }
}

private data class AccessChange(val title: String, val detail: String, val people: List<PlaylistListener>? = null)

@Composable
internal fun ColumnScope.PlaylistAccess(session: DroppedNeedle.Session, pin: Pin, leave: Boolean,
                                        expired: () -> Unit, close: (Boolean) -> Unit) {
    val language = LocalLanguage.current.active
    var access by remember { mutableStateOf<PlaylistSharing?>(null) }
    var query by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<AccessChange?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun run(change: AccessChange? = null) {
        if (busy) return
        val before = access
        busy = true; pending = null; message = null
        scope.launch {
            try {
                when {
                    change == null -> access = session.playlistSharing(pin)
                    leave -> { session.leavePlaylist(pin); close(true) }
                    before != null -> {
                        access = if (change.people != null) session.setPlaylistListeners(before, change.people)
                        else session.setPlaylistVisibility(before, !before.everyone)
                        query = ""
                        message = language[InterfaceLabel.SharingUpdated]
                    }
                }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: PlaylistChanged) {
                access = null
                message = language[InterfaceLabel.SharingChanged]
            } catch (_: Exception) {
                access = null
                message = when {
                    leave -> "Couldn’t confirm you left. Reopen Playlists to check access."
                    change == null -> "Sharing is unavailable. Check your connection and playlist ownership."
                    else -> "Couldn’t confirm your changes. Reload before trying again."
                }
            } finally { busy = false }
        }
    }
    LaunchedEffect(session, pin.id) { if (!leave) run() }
    ExchangeHeader(if (leave) language[InterfaceLabel.LeavePlaylist] else language[InterfaceLabel.SharePlaylist], pin) { if (!busy) close(false) }
    if (busy) { LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    message?.let { Text(it, color = lettering) }
    val current = access
    if (leave) {
        Text(language[InterfaceLabel.LeavePlaylistDetail], color = muted)
        if (message == null) TextButton(onClick = { pending = AccessChange(language[InterfaceLabel.LeavePlaylistPrompt], pin.title) }) {
            Text(language[InterfaceLabel.LeavePlaylist], color = warning)
        }
    } else if (current == null) {
        SecondaryButton(onClick = { run() }) { Text(language[InterfaceLabel.ReloadSharing]) }
    } else {
        val matches = remember(current, query) { current.matches(query) }
        LazyColumn(Modifier.weight(1f).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Text(language[InterfaceLabel.WhoCanListen], color = lettering, style = MaterialTheme.typography.titleMedium)
                PhoneChoice(language[InterfaceLabel.WhoCanListen], listOf(false, true), current.everyone,
                    { if (it) language[InterfaceLabel.EveryoneOnServer] else language[InterfaceLabel.SelectedOnly] }) { everyone ->
                    if (everyone != current.everyone) pending = if (everyone)
                        AccessChange(language[InterfaceLabel.ShareEveryone], "Anyone on this server will be able to listen to " + pin.title + ".")
                    else AccessChange(language[InterfaceLabel.LimitAccess], "Only you and selected listeners will have access to " + pin.title + ".")
                }
            }
            item {
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(language[InterfaceLabel.FindListener]) })
                if (query.isNotBlank() && matches.isEmpty()) Text(language[InterfaceLabel.NoListeners], color = muted)
            }
            items(matches, key = { "add:" + it.id }) { person ->
                MenuAction(false, R.drawable.oh_plus, "Add " + person.name) {
                    pending = AccessChange(language[InterfaceLabel.AddListener], person.name + " will be able to listen to " + pin.title + ".", current.members + person)
                }
            }
            item {
                Text(language[InterfaceLabel.SelectedListeners], color = lettering, style = MaterialTheme.typography.titleMedium)
                if (current.members.isEmpty()) Text(language[InterfaceLabel.NoneSelected], color = muted)
            }
            items(current.members, key = { "member:" + it.id }) { person ->
                Text(person.name, color = lettering)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        PhoneChoice("Access for " + person.name, listOf(false, true), person.editor,
                            { if (it) language[InterfaceLabel.EditTracks] else language[InterfaceLabel.CanListen] }) { edit ->
                            if (edit != person.editor) pending = AccessChange(language[InterfaceLabel.ChangeAccess],
                                person.name + (if (edit) " will be able to edit tracks." else " will only be able to listen."),
                                current.members.map { if (it.id == person.id) person.copy(editor = edit) else it })
                        }
                    }
                    AlbumIcon("Remove " + person.name, R.drawable.oh_trash, raised = false) {
                        pending = AccessChange(language[InterfaceLabel.RemoveListener], person.name + (if (current.everyone)
                            " can still listen because the playlist is public." else " will lose access to this playlist."),
                            current.members.filterNot { it.id == person.id })
                    }
                }
            }
        }
    }
    pending?.let { change ->
        AlertDialog(onDismissRequest = { pending = null }, title = { Text(change.title) }, text = { Text(change.detail) },
            confirmButton = { TextButton(onClick = { run(change) }) { Text(if (leave) language[InterfaceLabel.LeavePlaylist] else language[InterfaceLabel.Confirm]) } },
            dismissButton = { TextButton(onClick = { pending = null }) { Text(language[InterfaceLabel.Cancel]) } })
    }
}
