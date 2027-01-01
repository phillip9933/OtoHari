package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
                // Only the per-entry song endpoint has no idempotency key.
                retry = ask?.takeIf { !it.song || it.bulkSongs }
            } finally { busy = false }
        }
    }
    BackHandler { if (!busy) close() }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.focusRequester(back)) { Key("Back") { if (!busy) close() } }
            Text("Missing songs", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, color = lime)
            if (!busy) Key("Refresh") { run() }
        }
        Text(pin.title, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false) { if (!busy) close() }
            Column(Modifier.weight(1f)) {
                Text("Missing songs", Modifier.semantics { heading() }, color = lettering,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(pin.title, color = muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!busy) PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { run() }
        }
    }
    LaunchedEffect(session, pin.id) {
        if (television) back.requestFocus()
        run()
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it, Modifier.padding(vertical = 8.dp), color = lime) }
    retry?.let { ask ->
        val label = if (ask.bulkSongs) "Retry song requests" else "Retry album request"
        if (television) Key(label) { confirm = ask }
        else SecondaryButton(onClick = { confirm = ask }, shape = RoundedCornerShape(12.dp)) { Text(label) }
    }
    review?.let { state ->
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(top = 10.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
            state.songNotice?.let { notice -> item { Text(notice, color = muted) } }
            if (!state.checkingSongs && state.songs > 0) item {
                val label = "Request missing songs (" + state.songs + ")"
                if (television) Key(label) { confirm = PlaylistAsk(state, song = true) }
                else SecondaryButton(onClick = { confirm = PlaylistAsk(state, song = true) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(label) }
            }
            if (!state.checkingSongs && state.albums > 0) item {
                if (television) Key("Request missing albums (${state.albums})") { confirm = PlaylistAsk(state) }
                else PrimaryButton(onClick = { confirm = PlaylistAsk(state) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Icon(painterResource(R.drawable.oh_download), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Request missing albums (${state.albums})", fontWeight = FontWeight.Bold)
                }
            }
            if (state.rows.isEmpty()) item { Text("No songs waiting for requests.", color = muted) }
            items(state.rows, key = { it.entry.id }) { row ->
                val actionable = !state.checkingSongs && row.canAskSong
                val detail = listOf(row.entry.artist, row.entry.album, row.label).filter(String::isNotBlank).joinToString(" · ")
                if (television) {
                    Column(Modifier.fillMaxWidth().focusable(!actionable)) {
                        Text(row.entry.title, style = MaterialTheme.typography.titleMedium)
                        Text(detail, color = muted, style = MaterialTheme.typography.bodyMedium)
                        if (actionable) {
                            @OptIn(ExperimentalLayoutApi::class)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Key("Request song") { confirm = PlaylistAsk(state, row, song = true) }
                                if (row.canAskAlbum) Key("Request album") { confirm = PlaylistAsk(state, row) }
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(top = 8.dp), color = muted.copy(alpha = .25f))
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(row.entry.title, color = lettering, style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (detail.isNotBlank()) Text(detail, color = muted, style = MaterialTheme.typography.bodySmall)
                            if (actionable) {
                                @OptIn(ExperimentalLayoutApi::class)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    SecondaryButton(onClick = { confirm = PlaylistAsk(state, row, song = true) },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Request song") }
                                    if (row.canAskAlbum) SecondaryButton(onClick = { confirm = PlaylistAsk(state, row) },
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Request album") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    confirm?.let { ask ->
        val target = ask.row?.entry
        val description = when {
            ask.bulkSongs -> "Request missing songs (" + ask.songCount + ") from “" + pin.title +
                "”? DN requests up to 200 individual songs, including those missing from albums you own."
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
