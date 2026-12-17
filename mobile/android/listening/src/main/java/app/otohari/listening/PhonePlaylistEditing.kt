package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import kotlinx.coroutines.CancellationException

/** Each command retains the exact document the listener saw, including repeated files. */
internal class PhonePlaylistEditing {
    var editing by mutableStateOf(false)
    var rename by mutableStateOf(false)
    var remove by mutableStateOf<PlaylistEntry?>(null)
    var delete by mutableStateOf(false)
    var moving by mutableStateOf<PlaylistEntry?>(null)
    private var request by mutableStateOf<Pair<PlaylistDocument, PlaylistChange>?>(null)
    private var error by mutableStateOf<String?>(null)

    fun submit(doc: PlaylistDocument, change: PlaylistChange) {
        if (request != null || error != null) return
        rename = false
        delete = false
        moving = null
        remove = null
        request = doc to change
    }

    @Composable
    fun Dialogs(session: DroppedNeedle.Session, doc: PlaylistDocument, scroll: LazyListState,
                expired: () -> Unit, reload: () -> Unit, updated: (TrackPage?) -> Unit) {
        val pending = request
        if (pending != null) {
            Dialog(onDismissRequest = {}) {
                Surface(shape = MaterialTheme.shapes.large, color = panel) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text("Updating playlist…", Modifier.padding(start = 12.dp))
                    }
                }
            }
            LaunchedEffect(pending) {
                try {
                    val (before, change) = pending
                    val result = session.changePlaylistPage(before, change)
                    if (result?.playlistDocument?.entries.isNullOrEmpty()) editing = false
                    updated(result)
                    if (change is PlaylistChange.Move && scroll.layoutInfo.visibleItemsInfo.none { it.index == change.to + 1 })
                        scroll.requestScrollToItem(change.to + 1)
                } catch (e: CancellationException) { throw e }
                catch (_: SessionExpired) { expired() }
                catch (_: PlaylistChanged) { error = "This playlist changed. Reload to check the latest version." }
                catch (_: Exception) { error = "Couldn’t confirm the change. Reload to check the playlist." }
                finally { request = null }
            }
            return
        }
        error?.let { message ->
            fun refresh() { error = null; editing = false; reload() }
            AlertDialog(onDismissRequest = ::refresh, title = { Text("Check playlist") },
                text = { Text(message) }, confirmButton = { TextButton(onClick = ::refresh) { Text("Reload") } })
            return
        }
        if (rename) {
            var name by remember(doc) { mutableStateOf(doc.pin.title) }
            AlertDialog(onDismissRequest = { rename = false }, title = { Text("Rename playlist") },
                modifier = Modifier.padding(horizontal = 20.dp).widthIn(max = 420.dp).fillMaxWidth(),
                properties = DialogProperties(usePlatformDefaultWidth = false),
                text = { OutlinedTextField(name, { name = it }, singleLine = true,
                    label = { Text("Playlist name") }, modifier = Modifier.fillMaxWidth()) },
                dismissButton = { TextButton(onClick = { rename = false }) { Text("Cancel") } },
                confirmButton = {
                    PrimaryButton(onClick = { submit(doc, PlaylistChange.Rename(name.trim())) },
                        enabled = name.isNotBlank() && name.trim() != doc.pin.title && name.none(Char::isISOControl)) {
                        Text("Save")
                    }
                })
        }
        moving?.let { row ->
            doc.moves(row)?.let { range ->
                MoveDialog(row.title, "DN playlist", range,
                    { doc.entries[it].let { entry -> entry.title + " · " + entry.artist } },
                    { moving = null }) { submit(doc, PlaylistChange.Move(row.id, it)) }
            }
        }
        val row = remove
        if (delete || row != null) {
            fun cancel() { delete = false; remove = null }
            AlertDialog(onDismissRequest = ::cancel,
                modifier = Modifier.padding(horizontal = 20.dp).widthIn(max = 420.dp).fillMaxWidth(),
                properties = DialogProperties(usePlatformDefaultWidth = false),
                title = { Text(if (row == null) "Delete playlist?" else "Remove track?") },
                text = {
                    Text(if (row == null) "Delete “" + doc.pin.title + "” from DroppedNeedle? Your music will stay in the library."
                        else "Remove track " + (doc.entries.indexOf(row) + 1) + " · “" + row.title + "” from “" + doc.pin.title + "”?")
                },
                dismissButton = { TextButton(onClick = ::cancel) { Text("Cancel") } },
                confirmButton = {
                    TextButton(onClick = { submit(doc, if (row == null) PlaylistChange.Delete else PlaylistChange.Remove(row.id)) }) {
                        Text(if (row == null) "Delete" else "Remove", color = MaterialTheme.colorScheme.error)
                    }
                })
        }
    }
}

@Composable
internal fun PlaylistEditBar(canMove: Boolean, done: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("Edit tracks", fontWeight = FontWeight.Bold, color = lettering, style = MaterialTheme.typography.titleMedium)
            Text(if (canMove) "Drag a handle or tap it to choose a position. Changes save immediately."
                else "Changes save immediately.", style = MaterialTheme.typography.bodySmall, color = muted)
        }
        PrimaryButton(onClick = done) { Text("Done") }
    }
}

@Composable
internal fun PlaylistEditRow(row: PlaylistEntry, index: Int, edits: PhonePlaylistEditing, moves: RowMoves?, unavailable: Boolean) {
    Row(Modifier.fillMaxWidth().then(moves?.marker(index) ?: Modifier).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { edits.remove = row }) {
            Icon(painterResource(R.drawable.oh_minus), "Remove track " + (index + 1) + " · " + row.title,
                tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(20.dp))
        }
        Text((index + 1).toString(), Modifier.widthIn(min = 32.dp), color = muted)
        Column(Modifier.weight(1f)) {
            Text(row.title.ifBlank { "Untitled track" }, fontWeight = FontWeight.Bold, color = lettering, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val detail = if (unavailable) LocalLanguage.current.active[InterfaceLabel.PlaylistUnavailable] else row.album
            Text(listOf(row.artist, detail).filter(String::isNotBlank).joinToString(" · "),
                color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        moves?.Grip(index, row.title) { edits.moving = row }
    }
    HorizontalDivider(color = muted.copy(alpha = .35f))
}
