package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.PlaylistRequests(session: DroppedNeedle.Session, pin: Pin, television: Boolean,
                                         expired: () -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var review by remember { mutableStateOf<MissingPlaylistReview?>(null) }
    var confirm by remember { mutableStateOf<PlaylistAsk?>(null) }
    var retry by remember { mutableStateOf<PlaylistAsk?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val back = remember { FocusRequester() }
    fun run(ask: PlaylistAsk? = null) {
        if (busy || session.offlineOnly) return
        busy = true
        confirm = null
        retry = null
        review = null
        message = null
        scope.launch {
            try {
                if (ask != null) message = session.requestMissing(ask)
                else {
                    review = session.reviewPlaylistRequests(pin.id)
                    if (review == null) message = "Requests aren’t available for this playlist."
                }
            } catch (error: CancellationException) { throw error }
              catch (_: SessionExpired) { expired() }
              catch (_: PlaylistChanged) { message = "The playlist or request status changed. Refresh to review it again." }
              catch (_: Exception) {
                message = if (ask == null) "Couldn’t load request details."
                    else "Couldn’t confirm the request. Check Requests before trying again."
                // Only albums have a DN idempotency key. Never blindly repeat a song request.
                retry = ask?.takeUnless { it.song }
            } finally { busy = false }
        }
    }
    BackHandler { if (!busy) close() }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.focusRequester(back)) { Key("Back") { if (!busy) close() } }
        Text("Missing songs", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = lime)
        if (!busy) Key("Refresh") { run() }
    }
    LaunchedEffect(session, pin.id) {
        if (television) back.requestFocus()
        run()
    }
    Text(pin.title, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it, Modifier.padding(vertical = 10.dp)) }
    retry?.let { ask -> Key("Retry album request") { confirm = ask } }
    review?.let { state ->
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 12.dp)) {
            if (state.albums > 0) item {
                Key("Request missing albums (${state.albums})") { confirm = PlaylistAsk(state) }
            }
            if (state.rows.isEmpty()) item { Text("No songs waiting for requests.") }
            items(state.rows, key = { it.entry.id }) { row ->
                Column(Modifier.fillMaxWidth().focusable(television && !row.canAskSong)) {
                    Text(row.entry.title, style = MaterialTheme.typography.titleMedium)
                    Text(listOf(row.entry.artist, row.entry.album, row.label).filter(String::isNotBlank).joinToString(" · "),
                        color = muted, style = MaterialTheme.typography.bodyMedium)
                    if (row.canAskSong) {
                        @OptIn(ExperimentalLayoutApi::class)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Key("Request song") { confirm = PlaylistAsk(state, row, song = true) }
                            if (row.canAskAlbum) Key("Request album") { confirm = PlaylistAsk(state, row) }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(top = 8.dp), color = muted.copy(alpha = .25f))
            }
        }
    }
    confirm?.let { ask ->
        val target = ask.row?.entry
        val description = when {
            target == null -> "Request missing albums from “${pin.title}”? DN accepts up to 200 albums at once."
            ask.song -> "Request “${target.title}” by ${target.artist}?"
            else -> "Request the album containing “${target.title}” by ${target.artist}?"
        }
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("Request from DN") },
            text = { Text("$description Your account’s quota and approval rules apply.") },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
            confirmButton = { PrimaryButton(onClick = { run(ask) }) { Text("Send request") } })
    }
}
