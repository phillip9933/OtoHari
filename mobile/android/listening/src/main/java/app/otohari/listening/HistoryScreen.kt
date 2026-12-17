package app.otohari.listening

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.otohari.core.*
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

private enum class HistoryAction { Refresh, Import, Forget }

@Composable
internal fun HistoryScreen(session: DroppedNeedle.Session, television: Boolean, foreground: Boolean,
                           expired: () -> Unit, close: (Boolean) -> Unit) {
    var status by remember { mutableStateOf<HistoryStatus?>(null) }
    var confirm by remember { mutableStateOf<HistoryAction?>(null) }
    var busy by remember { mutableStateOf<HistoryAction?>(null) }
    var message by remember { mutableStateOf("") }
    var legacy by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf(false) }
    var changed by remember { mutableStateOf(false) }
    var showLink by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    fun run(action: HistoryAction) {
        if (busy != null) return
        val old = status
        if (old == null && action != HistoryAction.Refresh) return
        busy = action
        consent = false
        message = ""
        scope.launch {
            try {
                // A write might have succeeded even if the response was lost.
                if (action != HistoryAction.Refresh) changed = true
                val next = when (action) {
                    HistoryAction.Refresh -> session.discoverHistory(legacy)
                    HistoryAction.Import -> session.startHistoryImport(checkNotNull(old), legacy)
                    HistoryAction.Forget -> session.forgetDiscoverHistory(checkNotNull(old), legacy)
                }
                ensureActive()
                status = next
                if (old?.history?.stage?.active == true && old.history != next?.history) changed = true
                message = when {
                    next == null -> "This server doesn’t support Discover history controls."
                    action == HistoryAction.Forget -> "Discover history forgotten."
                    action == HistoryAction.Import -> "Import requested."
                    else -> ""
                }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: HistoryConsentRequired) { status = null; consent = true }
              catch (_: AnswerChanged) { status = null; message = "History or import eligibility changed. Refresh to check." }
              catch (_: Exception) {
                  status = null
                  message = if (action == HistoryAction.Forget)
                      "Couldn’t verify removal. Some history may remain. Refresh before trying again."
                  else "Couldn’t verify history. Refresh to check."
              } finally { busy = null }
        }
    }

    LaunchedEffect(session) { run(HistoryAction.Refresh) }
    LaunchedEffect(foreground, status, busy, confirm, showLink) {
        if (!showLink && foreground && status?.history?.stage?.active == true && busy == null && confirm == null) {
            delay(30_000)
            run(HistoryAction.Refresh)
        }
    }
    fun back() {
        if (showLink) showLink = false
        else if (busy == null || busy == HistoryAction.Refresh) close(changed)
    }
    BackHandler { back() }
    if (showLink) {
        val page = session.historyUploadPage
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically) {
            remember(page) { linkQR(page) }?.let {
                Image(it, "DN profile", Modifier.weight(1f).aspectRatio(1f))
            }
            Column(Modifier.weight(1.25f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Heading("Upload listening history")
                Text("Scan or open this page on your phone. Sign in to your DN profile to upload the ListenBrainz ZIP.")
                Text(page, color = muted, maxLines = 4)
                Key("Back", click = ::back)
            }
        }
        return
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Key("Back", click = ::back)
            Heading("Discover history")
        }
        if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Your DroppedNeedle account · all devices", color = muted)
            if (message.isNotEmpty()) Text(message)
            if (consent) {
                Text("This server may start a ListenBrainz import when you check history. ListenBrainz may email you about the export.")
                Key("Continue and check history") { legacy = true; run(HistoryAction.Refresh) }
            } else {
                val current = status
                if (current != null) {
                    val history = current.history
                    Heading(history.stage.label)
                    Text("Plays in DroppedNeedle · " + history.plays)
                    Text("Imported listens · " + history.importedListens)
                    history.account?.let { Text("ListenBrainz · " + it) }
                    history.lastSyncedAt?.takeIf { it in 1..253402300799L }?.let {
                        Text("Last checked · " + DateFormat.getDateTimeInstance().format(Date(it * 1000)), color = muted)
                    }
                    if (current.canImport) {
                        Key(if (history.stage == ImportStage.None) "Import listening history" else "Import again") {
                            if (busy == null) confirm = HistoryAction.Import
                        }
                    }
                }
                Key("Refresh status") { run(HistoryAction.Refresh) }
                if (current != null) {
                    val page = session.historyUploadPage
                    if (television) {
                        Key("Upload a ListenBrainz ZIP from your phone") { if (busy == null) showLink = true }
                    } else Key("Upload a ListenBrainz ZIP on DN") {
                        try { context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
                        catch (_: android.content.ActivityNotFoundException) { message = "Open this page in a browser · " + page }
                    }
                    Key("Forget Discover history") { if (busy == null) confirm = HistoryAction.Forget }
                }
            }
        }
    }
    confirm?.let { action ->
        val forget = action == HistoryAction.Forget
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (forget) "Forget Discover history on all devices?" else "Import from ListenBrainz?") },
            text = { Text(if (forget) "DN will remove past recommendations, play endings and imported listens. Your music, play counts and explicit feedback stay. Imports pause until you start one again."
                        else "DN will request a copy of your listening history. ListenBrainz will email you when the export is ready.") },
            confirmButton = { Key(if (forget) "Forget history" else "Start import") { confirm = null; run(action) } },
            dismissButton = { Key("Cancel") { confirm = null } })
    }
}
