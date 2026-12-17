package app.otohari.listening

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.launch

internal class SongRequests {
    var confirm by mutableStateOf<CatalogRecording?>(null)
    val receipts = mutableStateMapOf<String, String>()
}

// Keep confirmations and receipts above lazy rows. Scrolling a row off screen must
// not cancel an accepted request or send it twice when it comes back into view.
@Composable
internal fun rememberSongRequests(session: DroppedNeedle.Session, source: Any?, television: Boolean,
                                  expired: () -> Unit): SongRequests? {
    if (source == null || session.offlineOnly || !serverRequestsAllowed) return null
    val state = remember(session, source) { SongRequests() }
    val scope = rememberCoroutineScope()
    state.confirm?.let { song ->
        AlertDialog(onDismissRequest = { state.confirm = null }, title = { Text("Request song?") },
            text = { Text("Request “" + song.title + "” by " + song.artist + " on your DN server?") },
            dismissButton = { SongCancelKey(television, "Cancel") { state.confirm = null } },
            confirmButton = {
                Key("Request") {
                    state.confirm = null
                    if (!session.offlineOnly && song.id !in state.receipts) {
                        state.receipts[song.id] = "Requesting…"
                        scope.launch {
                            state.receipts[song.id] = optional(expired) { session.requestRecording(song) }
                                ?: "Couldn’t confirm. Check Requests before trying again."
                        }
                    }
                }
            })
    }
    return state
}

@Composable
internal fun RequestSong(requests: SongRequests, song: CatalogRecording) {
    val receipt = requests.receipts[song.id]
    if (receipt == null) LabeledKey("Request", "Request song " + song.title) { requests.confirm = song }
    else Text(receipt, color = muted, modifier = Modifier.widthIn(max = 130.dp))
}

@Composable
internal fun MissingSongRow(entry: MissingAlbumSong, player: LibraryPlayer, requests: SongRequests?,
                            television: Boolean, expired: () -> Unit) {
    val song = entry.song
    val preview = entry.preview?.takeIf { player.listeningAlong.collectAsState().value == null }
    val request = entry.request?.takeIf { requests != null }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)
        .focusable(television && preview == null && (request == null || requests?.receipts?.containsKey(request.id) == true)),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(song.number, color = muted)
        Column(Modifier.weight(1f)) {
            Text(song.title)
            if (song.duration.isNotBlank()) Text(song.duration, color = muted)
        }
        if (preview != null) Box(Modifier.width(if (television) 138.dp else 48.dp)) {
            SampleButton(preview, player, television, expired, headphones = true)
        }
        if (requests != null && request != null) RequestSong(requests, request)
    }
}
