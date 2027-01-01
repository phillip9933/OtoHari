package app.otohari.listening

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.DroppedNeedle

@Composable
internal fun RequestAlertSwitch(account: DroppedNeedle.Session, monitor: RequestAlertMonitor = RequestAlerts.monitor(LocalContext.current)) {
    if (!serverRequestsAllowed || LocalTelevision.current || !account.mayCheckRequests) return
    val owner = remember(account) { account.offlineScope }
    val phase by monitor.state.collectAsState()
    val waiting = phase == RequestAlertState.Starting
    val grant = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) monitor.start(owner) else monitor.stop(RequestAlertState.Blocked)
    }
    val subtitle = when (phase) {
        RequestAlertState.Off -> "Ready, incomplete or declined requests. Admins also get approval alerts."
        RequestAlertState.Starting -> "Checking current requests…"
        RequestAlertState.Enabled -> "Checks about every 15 minutes. Android may delay alerts."
        RequestAlertState.Failed -> "Couldn’t start checks. Check your connection and try again."
        RequestAlertState.Blocked -> "Allow Music requests in Android notification settings, then try again."
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(painterResource(R.drawable.oh_list_checks), null, Modifier.size(20.dp), tint = lime)
        Column(Modifier.weight(1f)) {
            Text("Request alerts", color = lettering, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, color = muted, style = MaterialTheme.typography.bodySmall)
        }
        ListeningSwitch(phase == RequestAlertState.Enabled || waiting, { enabled ->
            if (!enabled) monitor.stop()
            else if (!monitor.permission) grant.launch(Manifest.permission.POST_NOTIFICATIONS)
            else monitor.start(owner)
        }, Modifier.semantics { contentDescription = "Request alerts" })
    }
}
