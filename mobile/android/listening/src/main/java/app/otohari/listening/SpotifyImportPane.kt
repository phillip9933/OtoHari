package app.otohari.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private fun SpotifySource.description() = listOfNotNull(
    owner.takeIf { it.isNotBlank() },
    count?.let { if (it == 1L) "1 track" else "$it tracks" },
    when {
        needsReconnect -> "Reconnect Spotify in DroppedNeedle to enable Liked Songs"
        synced -> "Synced"
        importedId != null -> "Already imported"
        else -> null
    }
).joinToString(" · ")

private fun SpotifyAccessError.notice() = when (reason) {
    SpotifyAccessError.Reason.Link -> "Connect Spotify in DroppedNeedle first."
    SpotifyAccessError.Reason.Reconnect -> "Reconnect Spotify in DroppedNeedle to enable Liked Songs."
    SpotifyAccessError.Reason.Denied -> "This account can’t import Spotify playlists."
    SpotifyAccessError.Reason.Unsupported -> "Spotify import isn’t available on this server."
    SpotifyAccessError.Reason.Busy -> "The server is busy. Try again later."
}

@Composable
internal fun ColumnScope.SpotifyImportPane(
    session: DroppedNeedle.Session, expired: () -> Unit, close: () -> Unit, sendState: MutableState<Boolean>,
    imported: () -> Unit
) {
    var sending by sendState
    val scope = rememberCoroutineScope()
    val position = rememberLazyListState()
    var reading by remember { mutableStateOf(false) }
    var sources by remember { mutableStateOf<List<SpotifySource>?>(null) }
    var chosen by remember { mutableStateOf<SpotifySource?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var finished by remember { mutableStateOf(false) }

    fun load() {
        if (reading || sending) return
        reading = true
        error = null
        scope.launch {
            try {
                val rows = session.spotifySources()
                ensureActive()
                sources = rows
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (e: SpotifyAccessError) { error = e.notice() }
              catch (_: Exception) { error = "Couldn’t load Spotify playlists. Try again later." }
              finally { reading = false }
        }
    }

    fun submit(source: SpotifySource) {
        if (sending || chosen != source || source.needsReconnect || finished) return
        sending = true
        error = null
        scope.launch {
            try {
                session.queueSpotifyImport(source)
                ensureActive()
                finished = true
                imported()
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: SpotifySourcesChanged) {
                  error = "The playlist or its sync settings changed. Reload and review it again."
                  chosen = null
                  sources = null
              }
              catch (e: SpotifyAccessError) { error = e.notice(); chosen = null; sources = null }
              catch (_: Exception) {
                  error = "Couldn’t confirm the import. Check your playlists in DroppedNeedle before trying again."
                  chosen = null
                  sources = null
              }
              finally { sending = false }
        }
    }

    val source = chosen
    val rows = sources
    if (!finished && source == null && rows != null) {
        Text("Choose a playlist to review.", Modifier.padding(vertical = 10.dp), color = muted)
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = position) {
            items(rows, key = { it.spotifyId ?: "liked" }) { item ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .clickable(enabled = !item.needsReconnect, role = Role.Button) { chosen = item }
                        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(painterResource(if (item.spotifyId == null) R.drawable.oh_heart else R.drawable.oh_list_music),
                        null, Modifier.size(20.dp), tint = if (item.needsReconnect) muted else lime)
                    Column(Modifier.weight(1f)) {
                        Text(item.name, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        val detail = item.description()
                        if (detail.isNotEmpty()) Text(detail, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    if (!item.needsReconnect) Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                }
                HorizontalDivider(color = muted.copy(alpha = .25f))
            }
        }
    } else key(finished, source) {
        Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when {
                finished -> Text("DroppedNeedle is processing “${source?.name}” in the background. Songs may take a while to appear.")
                source == null -> {
                    Text("Use the Spotify account already connected to DroppedNeedle.")
                    Text("DroppedNeedle will ask Spotify for your playlists and Liked Songs count. You’ll review one list before importing.",
                        color = muted, style = MaterialTheme.typography.bodyMedium)
                    if (reading) LinearProgressIndicator(Modifier.fillMaxWidth())
                    error?.let { Text(it, color = warning) }
                }
                else -> {
                    Text(source.name, style = MaterialTheme.typography.titleMedium)
                    val detail = source.description()
                    if (detail.isNotEmpty()) Text(detail, color = muted)
                    Text(when (source.mode) {
                        SpotifyImportMode.Create -> "Create a playlist in DroppedNeedle using these Spotify tracks."
                        SpotifyImportMode.Sync -> "Ask DroppedNeedle to sync now. New songs will be added and existing tracks kept."
                        SpotifyImportMode.Replace -> "Replace every track in the DroppedNeedle playlist with the current Spotify list. Songs you added manually and changes to the order will be lost."
                    })
                    Text("Your Spotify account won’t be changed.", color = muted, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
    FlowRow(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
        if (finished) PrimaryButton(onClick = close) { Text("Done") }
        else if (source == null) {
            TextButton(onClick = close) { Text("Cancel") }
            if (rows == null) PrimaryButton(onClick = ::load, enabled = !reading) {
                Text(if (error == null) "Show playlists" else "Reload playlists")
            }
        } else {
            TextButton(onClick = { chosen = null }, enabled = !sending) { Text("Back") }
            val destructive = source.mode == SpotifyImportMode.Replace
            PrimaryButton(enabled = !sending, onClick = { submit(source) },
                colors = if (destructive) ButtonDefaults.buttonColors(warning, MaterialTheme.colorScheme.onError)
                    else ButtonDefaults.buttonColors(actionFill, actionInk)) {
                Text(if (sending) "Sending…" else when (source.mode) {
                    SpotifyImportMode.Create -> "Import playlist"
                    SpotifyImportMode.Replace -> "Replace tracks"
                    SpotifyImportMode.Sync -> "Sync now"
                })
            }
        }
    }
}
