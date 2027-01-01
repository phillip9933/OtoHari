package app.otohari.listening

import android.content.ActivityNotFoundException
import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun readPlaylist(resolver: ContentResolver, uri: Uri): PlaylistImportFile {
    require(uri.scheme == ContentResolver.SCHEME_CONTENT)
    val filename = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
    }
    return PlaylistImportFile.read(requireNotNull(filename)) { requireNotNull(resolver.openInputStream(uri)) }
}

@Composable
internal fun PlaylistImportButton(session: DroppedNeedle.Session, expired: () -> Unit, compact: Boolean, imported: () -> Unit) {
    if (session.offlineOnly) return
    key(session) {
        var open by remember { mutableStateOf(false) }
        if (compact) AlbumIcon("Import playlist", R.drawable.oh_upload) { open = true }
        else SecondaryButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            modifier = Modifier.semantics { contentDescription = "Import playlist" }) {
            Icon(painterResource(R.drawable.oh_upload), null, Modifier.size(18.dp))
            Text("Import", Modifier.padding(start = 4.dp))
        }
        if (open) PlaylistImportDialog(session, expired, imported) { open = false }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistImportDialog(session: DroppedNeedle.Session, expired: () -> Unit, imported: () -> Unit, close: () -> Unit) {
    val allowSpotify = serverRequestsAllowed && !LocalTelevision.current && !session.offlineOnly
    var spotify by remember(session, allowSpotify) { mutableStateOf(false) }
    var queued by remember(session) { mutableStateOf(false) }
    var file by remember { mutableStateOf<PlaylistImportFile?>(null) }
    var name by remember { mutableStateOf("") }
    var libraryOnly by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    val sendState = remember { mutableStateOf(false) }
    var sending by sendState
    var error by remember { mutableStateOf<String?>(null) }
    var report by remember { mutableStateOf<PlaylistImportReport?>(null) }
    val scope = rememberCoroutineScope()
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        // Cancel preserves the previous choice. A rejected replacement must not silently submit that file.
        if (uri != null && !reading && !sending && report == null) {
            reading = true
            error = null
            file = null
            name = ""
            scope.launch {
                try {
                    val selected = withContext(Dispatchers.IO) { readPlaylist(resolver, uri) }
                    file = selected
                    name = selected.suggestedName
                } catch (e: CancellationException) { throw e }
                  catch (e: PlaylistFileError) { error = e.message }
                  catch (_: Exception) { error = "Couldn’t read this file. Choose another playlist." }
                finally { reading = false }
            }
        }
    }
    val canSubmit = file != null && PlaylistImportFile.validName(name) && !reading && !sending
    fun submit() {
        val selected = file ?: return
        if (!canSubmit || sending || report != null) return
        sending = true
        error = null
        scope.launch {
            try {
                report = session.importPlaylist(selected, name, libraryOnly)
                file = null
                imported()
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: Exception) { error = "Couldn’t confirm the import. Check your playlists before trying again." }
            finally { sending = false }
        }
    }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !sending })
    ModalBottomSheet(onDismissRequest = { if (!sending) close() }, sheetState = sheet,
        containerColor = panel, contentColor = lettering) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Text(when {
                queued -> "Import queued"
                report != null -> "Playlist imported"
                else -> "Import playlist"
            }, style = MaterialTheme.typography.titleLarge)
            if (allowSpotify && report == null && !queued) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    listOf("File", "Spotify").forEachIndexed { index, label ->
                        SegmentedButton(selected = spotify == (index == 1), enabled = !reading && !sending,
                            onClick = { spotify = index == 1 }, shape = SegmentedButtonDefaults.itemShape(index, 2),
                            colors = phoneSegmentColors()) { Text(label) }
                    }
                }
            }
            if (allowSpotify && spotify) {
                SpotifyImportPane(session, expired, close, sendState) {
                    queued = true
                    imported()
                }
                return@Column
            }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().padding(vertical = 12.dp)
                .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val result = report
                if (result != null) ImportSummary(result)
                else {
                    Text("Playlist file · M3U, M3U8 or CSV up to 2 MiB", color = muted)
                    SecondaryButton(onClick = {
                        // Android file managers disagree on MIME types for M3U. Verify the extension and bytes instead.
                        try { picker.launch(arrayOf("*/*")) }
                        catch (_: ActivityNotFoundException) { error = "No file picker available." }
                    }, enabled = !reading && !sending) { Text(if (reading) "Reading…" else "Choose file") }
                    file?.let {
                        Text(it.filename, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val invalid = name.isNotBlank() && !PlaylistImportFile.validName(name)
                        OutlinedTextField(name, { next -> name = next }, label = { Text("Playlist name") },
                            singleLine = true, enabled = !sending, isError = invalid)
                        if (invalid) Text("Choose a shorter name without control characters (200 bytes maximum).",
                            color = MaterialTheme.colorScheme.error)
                    }
                    Row(Modifier.fillMaxWidth().toggleable(libraryOnly, enabled = !sending, role = Role.Checkbox) { libraryOnly = it },
                        verticalAlignment = Alignment.CenterVertically) {
                        Text("Only songs already in the library", Modifier.weight(1f).padding(end = 8.dp))
                        DraftCheck(libraryOnly, null, enabled = !sending)
                    }
                    Text("DroppedNeedle receives the file contents, including any paths. Supported servers can keep missing songs with a title and artist for later requests.",
                        color = muted, style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                }
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End) {
                if (report != null) PrimaryButton(onClick = close) { Text("Done") }
                else {
                    TextButton(onClick = close, enabled = !sending) { Text("Cancel") }
                    Spacer(Modifier.width(8.dp))
                    PrimaryButton(onClick = ::submit, enabled = canSubmit) { Text(if (sending) "Importing…" else "Create from file") }
                }
            }
        }
    }
}

@Composable
private fun ImportSummary(report: PlaylistImportReport) {
    val count = if (report.matched == 1) "1 track" else "${report.matched} tracks"
    Text("${report.name} · $count added")
    if (report.kept > 0) Text("Songs kept to request: ${report.kept}")
    if (report.unmatchedCount > 0) {
        var expanded by remember { mutableStateOf(false) }
        TextButton(onClick = { expanded = !expanded }) {
            Text("Unmatched entries (${report.unmatchedCount})")
            Icon(painterResource(if (expanded) R.drawable.oh_chevron_down else R.drawable.oh_chevron_right), null)
        }
        if (expanded) {
            report.unmatched.forEach { row ->
                val reason = when (row.reason) {
                    "names_nothing" -> "No filename"
                    "no_match" -> "No matching local file"
                    "duplicate" -> "Duplicate entry"
                    else -> "Not matched"
                }
                Text(listOf(row.title.ifBlank { "Untitled" }, row.artist, reason).filter(String::isNotBlank).joinToString(" · "),
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            if (report.unmatchedCount > report.unmatched.size) Text("Showing the first 200 entries.", color = muted)
        }
    }
    if (report.overLimit > 0) Text("${report.overLimit} entries exceeded DN’s 10,000-entry import limit.")
}
