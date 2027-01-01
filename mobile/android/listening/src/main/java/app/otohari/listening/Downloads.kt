package app.otohari.listening

import app.otohari.core.InterfaceLabel
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.rotate

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.Track
import app.otohari.core.DeviceList
import app.otohari.core.DownloadedLibrary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import app.otohari.playback.DownloadState
import app.otohari.playback.SavedMusic

@Composable
internal fun GridDownload(store: SavedMusic?, track: Track, tile: app.otohari.core.PlayerTile) {
    if (store == null) {
        TransportKey("Downloads unavailable", Transport.Download, enabled = false, glyph = tile.iconSize) {}
        return
    }
    val state by store.status.collectAsState()
    val saved = remember(state.songs, track.id) { state.songs.any { it.track.id == track.id } }
    var open by remember(track.id) { mutableStateOf(false) }
    TransportKey(if (saved) "Manage download" else "Download", if (saved) Transport.Downloaded else Transport.Download,
        active = saved, glyph = tile.iconSize) { open = true }
    if (open) CompositionLocalProvider(LocalDeckKey provides null) {
        AlertDialog(onDismissRequest = { open = false },
            title = { Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DownloadControl(store, listOf(track), single = true)
                }
            },
            confirmButton = { Key("Close") { open = false } })
    }
}

@Composable
internal fun DownloadControl(store: SavedMusic, tracks: List<Track>, single: Boolean = false, menu: Boolean = false,
                             dropdown: (() -> Unit)? = null) {
    val state by store.status.collectAsState()
    val saved = remember(state.songs) { state.songs.associateBy { it.track.id } }
    val count = remember(tracks, saved) { tracks.distinctBy { it.id }.count { it.id !in saved } }
    val cached = remember(tracks, saved) { tracks.distinctBy { it.id }.count { saved[it.id]?.cached == true } }
    val song = if (single) tracks.firstOrNull()?.let { saved[it.id] } else null
    var confirm by remember(song) { mutableStateOf(false) }
    when {
        !state.ready -> Text("Checking downloads…", color = muted)
        state.busy -> TransferStatus(store, state)
        song != null && (song.automatic || song.cached) -> if (menu) {
            if (song.cached) Text("Playback cache", Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                color = muted, style = MaterialTheme.typography.labelMedium)
            MenuAction(false, R.drawable.oh_download, "Keep manually") { store.keep(song) }
            MenuAction(false, R.drawable.oh_trash, "Remove download") { confirm = true }
        } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (song.cached) Text("Playback cache", color = muted)
            Key("Keep manually") { store.keep(song) }
            TextButton(onClick = { confirm = true }) { Text("Remove download", color = MaterialTheme.colorScheme.error) }
        }
        song != null -> if (menu) {
            MenuAction(false, R.drawable.oh_trash, "Remove download") { confirm = true }
        } else TextButton(onClick = { confirm = true }) { Text("Remove download", color = MaterialTheme.colorScheme.error) }
        count == 0 && cached > 0 -> {
            val label = if (cached == 1) "Keep cached song" else "Keep $cached cached songs"
            if (dropdown != null) DropdownMenuItem(text = { Text(label) }, onClick = { dropdown(); store.save(tracks) })
            else if (menu) MenuAction(false, R.drawable.oh_download, label) { store.save(tracks) }
            else Key(label) { store.save(tracks) }
        }
        count > 0 && store.offlineOnly -> Text("Not downloaded", color = muted)
        count > 0 && dropdown != null -> DropdownMenuItem(text = { Text("Save offline") },
            onClick = { dropdown(); store.save(tracks) })
        count > 0 && menu -> MenuAction(false, R.drawable.oh_download, "Save offline") { store.save(tracks) }
        count > 0 -> Key(if (single) "Download" else "Download $count shown") { store.save(tracks) }
        else -> Text("Available offline", color = muted)
    }
    if (state.current == null) state.message?.let { Text(it, color = muted) }
    if (confirm && song != null) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Remove downloaded copy?") }, text = { Text(song.track.title + "\nIt will stay excluded from automatic downloads until you save it again.") },
        confirmButton = { Key("Remove") { confirm = false; store.remove(song) } },
        dismissButton = { Key("Cancel") { confirm = false } })
}

@Composable
internal fun TransferStatus(store: SavedMusic, state: DownloadState) {
    if (!state.busy) return
    val song = state.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            if (song == null) Text("Updating downloads…", color = lime)
            else {
                Text("Saving · ${state.remaining} left", color = lime)
                Text(song.title, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.progress < 0f) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
            }
        }
        Key(if (state.manual) "Pause" else "Cancel", click = store::cancel)
    }
}

@Composable
internal fun DownloadMaintenance(store: SavedMusic, state: DownloadState, television: Boolean) {
    val online = state.songs.isNotEmpty() && !store.offlineOnly
    if (state.busy || !online && state.played == null) return
    var expanded by remember(store) { mutableStateOf(false) }
    var clear by remember(store) { mutableStateOf(false) }
    if (!television) {
        HorizontalDivider()
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
            Icon(painterResource(R.drawable.oh_clock_arrow_left), null, Modifier.size(19.dp))
            Spacer(Modifier.width(12.dp))
            Text(LocalLanguage.current.active[InterfaceLabel.OfflineHistory], Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
            Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(20.dp).rotate(if (expanded) 180f else 0f))
        }
        if (!expanded) return
    }
    if (online) {
        MenuAction(television, R.drawable.oh_heart, "Refresh favorites and ratings") { store.refreshMarks() }
        MenuAction(television, R.drawable.oh_info, "Refresh song details") { store.refreshDetails() }
        Text("Update library details without downloading audio again.", color = muted, style = MaterialTheme.typography.bodySmall)
        MenuAction(television, R.drawable.oh_clock_arrow_left,
            if (state.played == null) "Save recent plays" else "Refresh recent plays") { store.refreshPlayed() }
        Text("Save up to 100 downloads in DN play order. Refresh here to include newer plays.", color = muted,
            style = MaterialTheme.typography.bodySmall)
    }
    if (state.played != null) MenuAction(television, R.drawable.oh_trash, "Clear saved play order") {
        if (television) store.clearPlayed() else clear = true
    }
    if (clear) AlertDialog(onDismissRequest = { clear = false },
        title = { Text("Clear saved play order?") },
        text = { Text("Only the order on this device will be cleared. Downloads and DN listening history will stay intact.") },
        confirmButton = { TextButton({ clear = false; store.clearPlayed() }) { Text("Clear", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton({ clear = false }) { Text("Cancel") } })
}

@Composable
internal fun UnfinishedDownloads(store: SavedMusic, state: DownloadState) {
    if (!state.ready || state.busy || state.unfinished.isEmpty() && !state.recoveryError) return
    UnfinishedActions(state, store.offlineOnly, { store.save(it) }, { store.discardUnfinished() })
}

@Composable
internal fun UnfinishedActions(state: DownloadState, offline: Boolean, resume: (List<Track>) -> Unit, clear: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val failed = state.retryable
    if (state.recoveryError) Text("Couldn’t read the unfinished download list.", color = warning)
    else {
        Text("Unfinished downloads · " + state.unfinished.size, color = lime)
        if (failed.isEmpty()) Text(state.unfinished.first().title, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        else {
            Text("Couldn’t download", color = warning)
            failed.forEach { track ->
                Text(listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" · "),
                    color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!state.recoveryError && !offline) {
            if (failed.isNotEmpty()) Key("Retry failed") { resume(failed) }
            if (failed.size < state.unfinished.size) {
                Key(if (failed.isEmpty()) "Resume" else "Resume all") { resume(state.unfinished) }
            }
        }
        Key("Clear unfinished") { confirm = true }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Clear unfinished downloads?") },
        text = { Text("Songs already saved will stay on this phone.") },
        confirmButton = { Key("Clear") { confirm = false; clear() } },
        dismissButton = { Key("Cancel") { confirm = false } })
}

@Composable
internal fun OfflineSmartButton(store: SavedMusic, list: DeviceList, play: (List<Track>) -> Unit) {
    val state by store.status.collectAsState()
    val marks by store.feedback.collectAsState()
    var tracks by remember(store, list, state.ready, state.songs, state.index, marks) {
        mutableStateOf(emptyList<Track>())
    }
    LaunchedEffect(store, list, state.ready, state.songs, state.index, marks) {
        if (state.ready) {
            val confirmed = store.matches(list)
            tracks = withContext(Dispatchers.Default) {
                DownloadedLibrary(state.songs.map { it.track }, state.index, marks).deviceTracks(list, confirmed)
            }
        }
    }
    if (tracks.isNotEmpty()) Key(LocalLanguage.current.active[InterfaceLabel.MixPlayDownloaded].replace("{n}", tracks.size.toString())) {
        store.selection(tracks, null)?.let { play(it.tracks) }
    }
}
