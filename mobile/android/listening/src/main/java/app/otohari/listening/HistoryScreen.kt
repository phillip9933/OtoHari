package app.otohari.listening

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import app.otohari.core.*
import kotlinx.coroutines.*
import java.text.DateFormat
import java.util.Date

@Composable
internal fun HistoryBanner(stage: ImportStage, television: Boolean, open: () -> Unit, dismiss: () -> Unit) {
    val language = LocalLanguage.current.active
    val offer = stage == ImportStage.None
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(language[if (offer) InterfaceLabel.HistoryBring else stage.title],
            color = lettering, fontWeight = FontWeight.SemiBold)
        if (offer) Text(language[InterfaceLabel.HistoryStartNote], color = muted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Key(language[if (offer) InterfaceLabel.HistoryImport else InterfaceLabel.HistoryDetails], click = open)
            if (offer) {
                if (television) Key(language[InterfaceLabel.PickNotNow], click = dismiss)
                else TextButton(onClick = dismiss) { Text(language[InterfaceLabel.PickNotNow], color = lime) }
            }
        }
    }
}

private enum class HistoryAction { Refresh, Import, Forget }

@Composable
internal fun HistoryScreen(session: DroppedNeedle.Session, television: Boolean, foreground: Boolean,
                           expired: () -> Unit, started: (ImportStage) -> Unit = {}, close: (Boolean) -> Unit) {
    var status by remember { mutableStateOf<HistoryStatus?>(null) }
    var confirm by remember { mutableStateOf<HistoryAction?>(null) }
    var busy by remember { mutableStateOf<HistoryAction?>(null) }
    val language = LocalLanguage.current.active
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
                if (action == HistoryAction.Import && next != null) started(next.history.stage)
                if (old?.history?.stage?.active == true && old.history != next?.history) changed = true
                message = when {
                    next == null -> language[InterfaceLabel.HistoryUnavailable]
                    action == HistoryAction.Forget -> language[InterfaceLabel.HistoryRemoved]
                    action == HistoryAction.Import -> language[InterfaceLabel.HistoryRequested]
                    else -> ""
                }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: HistoryConsentRequired) { status = null; consent = true }
              catch (_: AnswerChanged) { status = null; message = language[InterfaceLabel.HistoryChanged] }
              catch (_: Exception) {
                  status = null
                  message = if (action == HistoryAction.Forget)
                      language[InterfaceLabel.HistoryRemoveFailed]
                  else language[InterfaceLabel.HistoryCheckFailed]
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
                Image(it, language[InterfaceLabel.HistoryProfile], Modifier.weight(1f).aspectRatio(1f))
            }
            Column(Modifier.weight(1.25f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Heading(language[InterfaceLabel.HistoryUpload])
                Text(language[InterfaceLabel.HistoryUploadHelp])
                Text(page, color = muted, maxLines = 4)
                Key(language[InterfaceLabel.Back], click = ::back)
            }
        }
        return
    }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (television) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Key(language[InterfaceLabel.Back], click = ::back)
                Heading(language[InterfaceLabel.DiscoverHistory])
            }
        } else {
            SubpageHeader(
                title = language[InterfaceLabel.DiscoverHistory],
                backLabel = language[InterfaceLabel.Back],
                back = ::back,
                eyebrow = language[InterfaceLabel.Discover],
                subtitle = language[InterfaceLabel.HistoryScope],
                trailing = {
                    SubpageCircleButton(
                        label = language[InterfaceLabel.HistoryRefresh],
                        icon = R.drawable.oh_refresh_cw,
                        raised = true,
                        click = { run(HistoryAction.Refresh) }
                    )
                }
            )
        }
        if (busy != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (television) Text(language[InterfaceLabel.HistoryScope], color = muted)
            if (message.isNotEmpty()) Text(message, color = lime)
            if (consent) {
                if (television) {
                    Text(language[InterfaceLabel.HistoryWarn])
                    Key(language[InterfaceLabel.HistoryCheck]) { legacy = true; run(HistoryAction.Refresh) }
                } else {
                    val cardShape = RoundedCornerShape(14.dp)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .phonePanel(panel, cardShape)
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, cardShape)
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(language[InterfaceLabel.HistoryWarn],
                            color = lettering)
                        PrimaryButton(onClick = { legacy = true; run(HistoryAction.Refresh) },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Text(language[InterfaceLabel.HistoryCheck], fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else {
                val current = status
                if (current != null) {
                    val history = current.history
                    if (television) {
                        Heading(language[history.stage.title])
                        Text(language[InterfaceLabel.HistoryPlays] + " · " + history.plays)
                        Text(language[InterfaceLabel.HistoryListens] + " · " + history.importedListens)
                        history.account?.let { Text("ListenBrainz · " + it) }
                        history.lastSyncedAt?.takeIf { it in 1..253402300799L }?.let {
                            Text(language[InterfaceLabel.HistoryChecked] + " · " + DateFormat.getDateTimeInstance().format(Date(it * 1000)), color = muted)
                        }
                        if (current.canImport) {
                            Key(if (history.stage == ImportStage.None) language[InterfaceLabel.HistoryImport] else language[InterfaceLabel.HistoryAgain]) {
                                if (busy == null) confirm = HistoryAction.Import
                            }
                        }
                    } else {
                        val cardShape = RoundedCornerShape(14.dp)
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .phonePanel(panel, cardShape)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, cardShape)
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(language[history.stage.title], color = lime, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text(language[InterfaceLabel.HistoryPlays] + " · " + history.plays, color = lettering)
                            Text(language[InterfaceLabel.HistoryListens] + " · " + history.importedListens, color = lettering)
                            history.account?.let { Text("ListenBrainz · " + it, color = muted) }
                            history.lastSyncedAt?.takeIf { it in 1..253402300799L }?.let {
                                Text(language[InterfaceLabel.HistoryChecked] + " · " + DateFormat.getDateTimeInstance().format(Date(it * 1000)),
                                    color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (current.canImport) {
                                Spacer(Modifier.height(4.dp))
                                PrimaryButton(onClick = { if (busy == null) confirm = HistoryAction.Import },
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                    Icon(painterResource(R.drawable.oh_download), null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(if (history.stage == ImportStage.None) language[InterfaceLabel.HistoryImport] else language[InterfaceLabel.HistoryAgain],
                                        fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
                if (television) Key(language[InterfaceLabel.HistoryRefresh]) { run(HistoryAction.Refresh) }
                else SecondaryButton(onClick = { run(HistoryAction.Refresh) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) {
                    Icon(painterResource(R.drawable.oh_refresh_cw), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(language[InterfaceLabel.HistoryRefresh])
                }
                if (current != null) {
                    val page = session.historyUploadPage
                    if (television) {
                        Key(language[InterfaceLabel.HistoryUploadTV]) { if (busy == null) showLink = true }
                        Key(language[InterfaceLabel.HistoryRemove]) { if (busy == null) confirm = HistoryAction.Forget }
                    } else {
                        SecondaryButton(onClick = {
                            try { context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
                            catch (_: android.content.ActivityNotFoundException) { message = language[InterfaceLabel.HistoryBrowser] + " · " + page }
                        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp)) {
                            Icon(painterResource(R.drawable.oh_upload), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(language[InterfaceLabel.HistoryUploadPhone])
                        }
                        HorizontalDivider(Modifier.padding(vertical = 4.dp), color = muted.copy(alpha = .25f))
                        TextButton(onClick = { if (busy == null) confirm = HistoryAction.Forget },
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                            Icon(painterResource(R.drawable.oh_trash), null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                            Spacer(Modifier.width(6.dp))
                            Text(language[InterfaceLabel.HistoryRemove], color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }
    }
    confirm?.let { action ->
        val forget = action == HistoryAction.Forget
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (forget) language[InterfaceLabel.HistoryRemoveQuestion] else language[InterfaceLabel.HistoryStartQuestion]) },
            text = { Text(if (forget) language[InterfaceLabel.HistoryRemoveNote]
                        else language[InterfaceLabel.HistoryStartNote]) },
            confirmButton = {
                if (television) Key(if (forget) language[InterfaceLabel.HistoryForget] else language[InterfaceLabel.HistoryStart]) { confirm = null; run(action) }
                else if (forget) TextButton(onClick = { confirm = null; run(action) }) {
                    Text(language[InterfaceLabel.HistoryForget], color = MaterialTheme.colorScheme.error)
                } else PrimaryButton(onClick = { confirm = null; run(action) }) { Text(language[InterfaceLabel.HistoryStart], fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                if (television) Key(language[InterfaceLabel.Cancel]) { confirm = null }
                else TextButton(onClick = { confirm = null }) { Text(language[InterfaceLabel.Cancel]) }
            })
    }
}
