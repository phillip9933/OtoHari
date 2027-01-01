package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private val AlbumBatch.action: String get() = when (before) {
    AlbumPlace.Server -> if (needsApproval) "Ask to add" else "Add to my library"
    AlbumPlace.Yours -> "Remove from my library"
    AlbumPlace.Waiting -> "Stop pending additions"
    AlbumPlace.Missing -> error("Unavailable album")
}

@Composable
internal fun AlbumBatchReview(session: DroppedNeedle.Session, pins: List<Pin>, allowAdd: Boolean,
                             expired: () -> Unit, cancel: () -> Unit, refresh: () -> Unit) {
    var batches by remember { mutableStateOf<List<AlbumBatch>?>(null) }
    var active by remember { mutableIntStateOf(0) }
    var submitting by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var changed by remember { mutableStateOf(false) }
    var undo by remember(session, pins) { mutableStateOf<AlbumUndo?>(null) }
    var restoring by remember(session, pins) { mutableStateOf(false) }
    val batch = batches?.getOrNull(active)
    LaunchedEffect(session, pins, submitting, restoring) {
        try {
            if (restoring) {
                val receipt = requireNotNull(undo)
                undo = null
                session.restoreAlbums(receipt)
                message = "Restored to your library."
            } else if (pins.size > 100) message = "Choose up to 100 albums at a time."
            else if (!submitting) {
                val groups = session.reviewAlbums(pins).filter { allowAdd || it.before != AlbumPlace.Server }
                if (groups.isEmpty()) message = "None of these albums can be changed here."
                else batches = groups
            } else {
                val result = session.applyAlbums(requireNotNull(batch))
                ensureActive()
                changed = true
                undo = result.undo
                message = listOfNotNull(
                    "Added · ${result.added}".takeIf { result.added > 0 },
                    "Waiting for approval · ${result.waiting}".takeIf { result.waiting > 0 },
                    "Unavailable · ${result.unavailable}".takeIf { result.unavailable > 0 },
                    "Removal request accepted.".takeIf { result.removalRequested > 0 }
                ).joinToString("\n")
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: RequestChanged) { changed = true; message = "Your library changed. Review the selection again." }
          catch (_: Exception) {
              changed = submitting
              message = if (submitting) "Couldn’t confirm changes. Check your library before trying again."
                        else "Couldn’t check the selected albums. Try again."
          }
    }
    val locked = submitting && message == null
    fun close() { if (!locked) { if (changed) refresh() else cancel() } }
    AlertDialog(onDismissRequest = ::close, title = { Text("My library") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (message != null) Text(message.orEmpty())
            else if (batch == null || locked) {
                Text(if (locked) "Updating library…" else "Checking selected albums…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                val groups = batches.orEmpty()
                if (groups.size > 1) PhoneChoice("Action", groups, batch, { it.action }) { active = groups.indexOf(it) }
                Text("${batch.rows.size} of ${batch.selected} selected", color = lime)
                Text(when (batch.before) {
                    AlbumPlace.Server -> "Incomplete albums may request missing tracks and use your request quota." +
                        if (batch.needsApproval) " An administrator must approve additions." else ""
                    AlbumPlace.Waiting -> "Stops waiting for these albums. If approval arrives first, the album will be removed from your library. Files stay on the server."
                    else -> "This also stops pending additions for these albums. Server files and downloads stay in place."
                })
                batch.rows.forEach { row ->
                    Column {
                        Text(row.title, color = lettering, style = MaterialTheme.typography.titleSmall)
                        if (row.artist.isNotBlank()) Text(row.artist, color = muted)
                        if (row.mine != null && row.tracks != null) Text("${row.mine} of ${row.tracks} tracks in your library", color = muted)
                        if (row.partial) Text("Incomplete · ${row.tracks} of ${row.expected} tracks", color = lime)
                    }
                }
            }
        }
    }, confirmButton = {
        if (message != null) TextButton(onClick = ::close) { Text("Done") }
        else if (batch != null && !locked) {
            if (batch.before == AlbumPlace.Server) PrimaryButton(onClick = { submitting = true }) { Text(batch.action) }
            else TextButton(onClick = { submitting = true }) { Text(batch.action, color = warning) }
        }
    }, dismissButton = {
        if (!locked && undo != null) TextButton(onClick = { message = null; restoring = true }) { Text("Undo") }
        if (!locked && message == null) TextButton(onClick = ::close) { Text("Cancel") }
    })
}
