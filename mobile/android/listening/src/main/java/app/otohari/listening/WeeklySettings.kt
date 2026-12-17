package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.*

@Composable
internal fun ColumnScope.WeeklySettings(account: DroppedNeedle.Session, television: Boolean, expired: () -> Unit, close: () -> Unit) {
    var original by remember { mutableStateOf<DiscoverPreferences?>(null) }
    var draft by remember { mutableStateOf<DiscoverPreferences?>(null) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun request(save: Boolean) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try {
                if (save) {
                    account.saveDiscoverPreferences(checkNotNull(original), checkNotNull(draft))
                    ensureActive()
                    close()
                } else {
                    val value = account.discoverPreferences()
                    ensureActive()
                    original = value
                    draft = value
                    if (value == null) notice = "Manage weekly settings in DroppedNeedle on this server."
                }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: AnswerChanged) { notice = "Settings changed on another device. Reload before editing." }
              catch (_: Exception) { notice = "Couldn’t verify weekly settings. Reload to check." }
              finally { busy = false }
        }
    }
    LaunchedEffect(account) { request(false) }
    BackHandler { if (!busy || original == null) close() }
    val value = draft
    Row(verticalAlignment = Alignment.CenterVertically) {
        EntryKey("Cancel", television) { if (!busy || original == null) close() }
        Spacer(Modifier.weight(1f))
        Heading("Weekly settings")
        Spacer(Modifier.weight(1f))
        if (!busy && value != null && original != value && notice.isEmpty()) Key("Save", true) {
            if (original?.playlists == true && !value.playlists) confirm = true else request(true)
        }
    }
    when {
        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
        notice.isNotEmpty() -> { Text(notice); Key("Reload") { request(false) } }
        value != null -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Changes apply to your DN account. This week’s picks stay the same.", color = muted)
            Heading("New picks each week")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (day in SetDay.entries) Key(day.name, value.day == day) { draft = value.copy(day = day) }
            }
            Text("Starts next week at midnight on your server.", color = muted)
            Heading("How far to explore")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (depth in PickDepth.entries) Key(depth.label, value.depth == depth) { draft = value.copy(depth = depth) }
            }
            Text(value.depth.explanation, color = muted)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Keep Discover playlists in DN", Modifier.weight(1f))
                DraftCheck(value.playlists, onCheckedChange = { draft = value.copy(playlists = it) })
            }
            Text("Includes your weekly set, From your shelves and Daily Mixes.", color = muted)
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Remove Discover playlists?") },
        text = { Text("DN will remove these generated playlists from your account on all devices. Your own playlists stay.") },
        confirmButton = { Key("Remove and save") { confirm = false; request(true) } },
        dismissButton = { Key("Cancel") { confirm = false } })
}
