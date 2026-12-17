package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.Track
import app.otohari.core.DeviceList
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
        song != null && (song.automatic || song.cached) -> FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (song.cached) Text("Playback cache", color = muted)
            Key("Keep manually") { store.keep(song) }
            TextButton(onClick = { confirm = true }) { Text("Remove download", color = MaterialTheme.colorScheme.error) }
        }
        song != null -> TextButton(onClick = { confirm = true }) { Text("Remove download", color = MaterialTheme.colorScheme.error) }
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
internal fun UnfinishedDownloads(store: SavedMusic, state: DownloadState) {
    if (!state.ready || state.busy || state.unfinished.isEmpty() && !state.recoveryError) return
    var confirm by remember { mutableStateOf(false) }
    if (state.recoveryError) Text("Couldn’t read the unfinished download list.", color = warning)
    else {
        Text("Unfinished downloads · " + state.unfinished.size, color = lime)
        Text(state.unfinished.first().title, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!state.recoveryError && !store.offlineOnly) Key("Resume") { store.save(state.unfinished) }
        Key("Clear unfinished") { confirm = true }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Clear unfinished downloads?") },
        text = { Text("Songs already saved will stay on this phone.") },
        confirmButton = { Key("Clear") { confirm = false; store.discardUnfinished() } },
        dismissButton = { Key("Cancel") { confirm = false } })
}

@Composable
internal fun EarlierDownloadImport(store: SavedMusic, state: DownloadState) {
    if (!state.ready || state.busy || store.offlineOnly || !store.hasEarlierDownloads) return
    val review by store.earlierReview.collectAsState()
    Key("Check for earlier downloads") { store.checkEarlier() }
    review?.let { plan ->
        val size = android.text.format.Formatter.formatFileSize(androidx.compose.ui.platform.LocalContext.current, plan.bytes)
        AlertDialog(onDismissRequest = store::cancelReview,
            title = { Text("Import earlier downloads?") },
            text = { Text((if (plan.count == 0) "" else "Copy " + (if (plan.count == 1) "1 song" else "${plan.count} songs") + " ($size) plus available artwork, lyrics and waveforms. Original files stay in place.") +
                (if (plan.pending > 0) "\nUnfinished songs · " + plan.pending + ". Add them to Downloads to resume later." else "") +
                (if (plan.queueUnavailable) "\nCouldn’t read unfinished downloads from the earlier app." else "") +
                (if (plan.automatic > 0) "\n" + plan.automatic + " automatic downloads will become manual saves." else "") +
                (if (plan.skipped > 0) "\nUnreadable files skipped · " + plan.skipped else "")) },
            confirmButton = {
                if (plan.pending > 0) Key(if (plan.count > 0) "Import all" else "Add to paused") { store.checkEarlier(plan, true) }
                if (plan.count > 0) Key(if (plan.pending > 0) "Files only" else "Import") { store.checkEarlier(plan) }
            },
            dismissButton = { Key("Cancel", click = store::cancelReview) })
    }
}

@Composable
internal fun OfflineSmartButton(store: SavedMusic, list: DeviceList, play: (List<Track>) -> Unit) {
    val state by store.status.collectAsState()
    val ids by produceState(emptyList<String>(), store, list) { value = store.matches(list) }
    val tracks = remember(state.songs, ids) {
        val lookup = state.songs.associate { it.track.id to it.track }
        ids.mapNotNull(lookup::get)
    }
    if (tracks.isNotEmpty()) Key("Play downloaded (" + tracks.size + ")") { play(tracks) }
}
