package app.otohari.listening

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.otohari.core.DeviceReport
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun review(context: Context, player: LibraryPlayer, offline: Boolean): String {
    val app = context.packageManager.getPackageInfo(context.packageName, 0)
    val store = player.downloads
    val music = store?.status?.value?.takeIf { it.ready }
    val history = player.offlineHistory?.status?.value
    return DeviceReport.preview(app.versionName, androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(app),
        Build.VERSION.SDK_INT, currentConnection(context),
        offline, music?.songs, music?.index?.policy,
        music?.takeUnless { it.busy || it.recoveryError }?.unfinished?.size, store?.lastManualFailures,
        history?.takeIf { it.ready && !it.failed }?.pending, music?.current != null)
}

/** The export never recomputes a report or accepts one from an Intent. */
@Composable
internal fun DeviceDiagnostics(player: LibraryPlayer, offline: Boolean, close: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var report by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val reviewed = report
        if (uri == null || reviewed == null || !saving) saving = false
        else scope.launch {
            val written = withContext(Dispatchers.IO) {
                runCatching {
                    require(uri.scheme == "content")
                    checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use {
                        it.write(reviewed.encodeToByteArray())
                    }
                }.isSuccess
            }
            message = if (written) "Report saved." else "Couldn’t save the report. Choose another file."
            saving = false
        }
    }
    AlertDialog(onDismissRequest = { if (!saving) close() },
        title = { Text("Device diagnostic report") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Review app and connection details, offline storage and pending activity. Server addresses, account details and song names are excluded.")
                Text("Nothing is sent automatically.", color = muted)
                message?.let { Text(it) }
                TextButton(enabled = !saving, onClick = {
                    message = null
                    report = runCatching { review(context, player, offline) }.getOrNull()
                    if (report == null) message = "Couldn’t prepare the report. Try again."
                }) { Text(if (report == null) "Review report" else "Refresh report") }
                report?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            }
        },
        confirmButton = {
            report?.let { reviewed ->
                Column {
                    TextButton(enabled = !saving, onClick = {
                        message = null
                        saving = true
                        try { save.launch("otohari-diagnostics.json") }
                        catch (_: Exception) { saving = false; message = "Couldn’t open the file picker." }
                    }) { Text("Save file") }
                    PrimaryButton(enabled = !saving, onClick = {
                        message = null
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, reviewed)
                        try { context.startActivity(Intent.createChooser(send, "Share report")) }
                        catch (_: Exception) { message = "Couldn’t share the report. Try Save file." }
                    }) { Text("Share report") }
                }
            }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = close) { Text("Close") } })
}
