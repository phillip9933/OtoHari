package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
    val canSave = !busy && value != null && original != value && notice.isEmpty()
    val triggerSave: () -> Unit = {
        if (value != null) {
            if (original?.playlists == true && !value.playlists) confirm = true else request(true)
        }
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EntryKey("Cancel", true) { if (!busy || original == null) close() }
            Spacer(Modifier.weight(1f))
            Heading("Weekly settings")
            Spacer(Modifier.weight(1f))
            if (canSave) Key("Save", true, click = triggerSave)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false) { if (!busy || original == null) close() }
            Text("Weekly settings", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (canSave) PrimaryButton(onClick = triggerSave, modifier = Modifier.heightIn(min = 42.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Save", fontWeight = FontWeight.Bold)
            }
        }
    }
    @Composable fun choice(label: String, selected: Boolean, click: () -> Unit) {
        if (television) Key(label, selected, click)
        else FilterChip(selected, click, label = { Text(label) }, border = null, colors = phoneChipColors())
    }
    when {
        busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
        notice.isNotEmpty() -> {
            Text(notice, color = muted)
            if (television) Key("Reload") { request(false) }
            else SecondaryButton(onClick = { request(false) }, shape = RoundedCornerShape(12.dp)) { Text("Reload") }
        }
        value != null -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Changes apply to your DN account. This week’s picks stay the same.", color = muted,
                style = MaterialTheme.typography.bodyMedium)
            if (television) {
                Heading("New picks each week")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (day in SetDay.entries) choice(day.name, value.day == day) { draft = value.copy(day = day) }
                }
                Text("Starts next week at midnight on your server.", color = muted)
                Heading("How far to explore")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (depth in PickDepth.entries) choice(depth.label, value.depth == depth) { draft = value.copy(depth = depth) }
                }
                Text(value.depth.explanation, color = muted)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Keep Discover playlists in DN", Modifier.weight(1f))
                    DraftCheck(value.playlists, onCheckedChange = { draft = value.copy(playlists = it) })
                }
                Text("Includes your weekly set, From your shelves and Daily Mixes.", color = muted)
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Heading("New picks each week")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (day in SetDay.entries) choice(day.name, value.day == day) { draft = value.copy(day = day) }
                        }
                        Text("Starts next week at midnight on your server.", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Heading("How far to explore")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (depth in PickDepth.entries) choice(depth.label, value.depth == depth) { draft = value.copy(depth = depth) }
                        }
                        Text(value.depth.explanation, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Keep Discover playlists in DN", Modifier.weight(1f), color = lettering, fontWeight = FontWeight.SemiBold)
                            DraftCheck(value.playlists, onCheckedChange = { draft = value.copy(playlists = it) })
                        }
                        Text("Includes your weekly set, From your shelves and Daily Mixes.", color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Remove Discover playlists?") },
        text = { Text("DN will remove these generated playlists from your account on all devices. Your own playlists stay.") },
        confirmButton = {
            if (television) Key("Remove and save") { confirm = false; request(true) }
            else PrimaryButton(onClick = { confirm = false; request(true) }) { Text("Remove and save", fontWeight = FontWeight.Bold) }
        },
        dismissButton = {
            if (television) Key("Cancel") { confirm = false }
            else TextButton(onClick = { confirm = false }) { Text("Cancel") }
        })
}
