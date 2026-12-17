package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import app.droppedneedle.mobile.OfflineListening
import app.otohari.core.InterfaceLabel

@Composable
internal fun HistorySettings(history: OfflineListening) {
    val state by history.status.collectAsState()
    var confirm by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) { Heading(LocalLanguage.current.active[InterfaceLabel.History]) }
        ListeningSwitch(state.enabled, history::setEnabled)
    }
    Text("Send completed offline plays to DroppedNeedle when connected. Turning this off also pauses sending. Pending listens expire after 14 days.", color = muted)
    if (state.failed) Text("Offline history storage unavailable.", color = lime)
    if (state.pending > 0 || state.failed) {
        Key("Discard pending listens (" + state.pending + ")") { confirm = true }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Discard pending listens?") },
        confirmButton = { Key("Discard") { confirm = false; history.discard() } },
        dismissButton = { Key("Cancel") { confirm = false } })
}
