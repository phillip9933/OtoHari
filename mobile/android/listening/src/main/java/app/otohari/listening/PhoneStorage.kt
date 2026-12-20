package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.SavedMusic

@Composable
internal fun StoragePanel(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Column(Modifier.fillMaxWidth().phonePanel(panel, shape)
        .padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content)
}

internal fun storageSize(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val unit = when {
        bytes >= 1073741824 -> 1073741824L to "GiB"
        bytes >= 1048576 -> 1048576L to "MiB"
        else -> 1024L to "KiB"
    }
    return java.text.NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
        .format(bytes.toDouble() / unit.first) + " " + unit.second
}

@Composable
private fun StorageLine(label: String, bytes: Long) {
    Row(Modifier.heightIn(min = 30.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), color = muted)
        Text(storageSize(bytes), color = lettering)
    }
}

@Composable
internal fun DeviceStorage(store: SavedMusic, open: () -> Unit) {
    val context = LocalContext.current
    val ambient = remember(context) { AmbientMediaStore.get(context) }
    val ambientStates by ambient.states.collectAsState()
    val ambientBytes = remember(ambientStates) { ambient.downloadedBytes() }
    val state by store.status.collectAsState()
    var confirm by remember(store) { mutableStateOf(false) }
    Text("On this device", color = lime, style = MaterialTheme.typography.titleMedium)
    if (!state.ready) {
        Text("Checking storage…", color = muted)
        return
    }
    val usage = remember(state.songs) {
        val sizes = LongArray(3)
        for (song in state.songs) sizes[if (song.cached) 2 else if (song.automatic) 1 else 0] += song.bytes
        sizes
    }
    StoragePanel {
        StorageLine("Saved downloads", usage[0])
        HorizontalDivider(color = muted.copy(alpha = .35f))
        StorageLine("Automatic downloads", usage[1])
        HorizontalDivider(color = muted.copy(alpha = .35f))
        StorageLine("Playback cache", usage[2])
        HorizontalDivider(color = muted.copy(alpha = .35f))
        StorageLine("Fireplace videos", ambientBytes)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Key("Open offline music", click = open)
        TextButton(onClick = { confirm = true }, enabled = usage[2] > 0 && !state.busy) { Text("Clear playback cache") }
        if (ambientBytes > 0) {
            TextButton(onClick = { AmbientScene.entries.forEach(ambient::remove) }) { Text("Remove fireplace videos") }
        }
    }
    state.message?.let { Text(it, color = muted) }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Clear cached songs?") },
        text = { Text("Saved downloads, automatic downloads and songs in use or waiting to sync edits will stay on this device.") },
        confirmButton = { TextButton(enabled = !state.busy, onClick = {
            confirm = false
            store.clearPlaybackCache()
        }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}
