package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
private fun HeldFilesLink(open: () -> Unit) {
    val language = LocalLanguage.current.active
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(language[InterfaceLabel.DNDownloadLocation],
            color = muted, style = MaterialTheme.typography.bodyMedium)
        Surface(onClick = open, color = panel, shape = MaterialTheme.shapes.medium) {
            Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.oh_list_checks), null, Modifier.size(24.dp), tint = lime)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(language[InterfaceLabel.ReviewHeldFiles], style = MaterialTheme.typography.titleMedium, color = lettering)
                    Text(language[InterfaceLabel.HeldFilesHint], color = muted, style = MaterialTheme.typography.bodySmall)
                }
                Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(20.dp), tint = muted)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.ServerDownloadList(
    account: DroppedNeedle.Session, player: app.otohari.playback.LibraryPlayer, television: Boolean, foreground: Boolean,
    expired: () -> Unit, group: String? = null, close: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var page by remember { mutableIntStateOf(1) }
    var revision by remember { mutableIntStateOf(0) }
    var result by remember(page) { mutableStateOf<TransferPage?>(null) }
    var failed by remember(page) { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var writing by remember { mutableStateOf(false) }
    var decision by remember { mutableStateOf<Decision?>(null) }
    var reviewing by remember { mutableStateOf<Pair<ServerDownload, TransferReview>?>(null) }
    val searches = remember { mutableStateMapOf<String, TransferReview>() }
    val scroll = key(page) { rememberLazyListState() }

    var held by remember { mutableStateOf<String?>(null) }
    held?.let { id ->
        HeldReviewScreen(account, player, id.ifEmpty { null }, television, expired) {
            held = null
            revision++
        }
        return
    }

    fun submit(send: suspend () -> Unit) {
        if (writing) return
        writing = true
        decision = null
        val prior = reviewing
        reviewing = null
        scope.launch {
            try {
                send()
                if (prior != null) {
                    searches.remove(prior.first.id)
                    notice = "Search updated."
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: AlbumDismissalUnavailable) { notice = "DN didn’t confirm album-only dismissal. Nothing was hidden." }
            catch (_: RequestChanged) { notice = "Download changed. Check the latest status before trying again." }
            catch (_: Exception) { notice = "Couldn’t confirm the change. Check DroppedNeedle before trying again." }
            finally {
                revision++
                writing = false
            }
        }
    }
    if (writing) {
        BackHandler {}
        Text("Updating DN downloads…")
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    decision?.let { action ->
        AlertDialog(onDismissRequest = { decision = null }, title = { Text(action.label) }, text = { Text(action.effect) },
            confirmButton = {
                if (television) Key(action.label) { submit(action.send) }
                else PrimaryButton(onClick = { submit(action.send) }) { Text(action.label) }
            }, dismissButton = {
                if (television) Key("Back") { decision = null }
                else SecondaryButton(onClick = { decision = null }) { Text("Back") }
            })
    }
    reviewing?.let { (row, review) ->
        ReviewMatches(account, row.title, { account.releaseReview(review) }, television, expired,
            { reviewing = null }, { decision = it }, ::submit)
        return
    }
    BackHandler(onBack = close)
    LaunchedEffect(page, revision, foreground, decision == null) {
        if (!foreground || decision != null) return@LaunchedEffect
        failed = false
        try {
            do {
                val response = account.serverDownloads(page, group)
                ensureActive()
                result = response
                if (response.items.none { it.active }) break
                delay(20_000)
            } while (true)
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { ensureActive(); failed = true }
    }
    if (!television && group == null) {
        PhoneRequestHeader(true, close, close)
    } else if (!television) {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = close)
            Text("Album downloads", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = lettering)
            PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { revision++; notice = "" }
        }
    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Key("Back", click = close)
        Text(if (group == null) "DN downloads" else "Album downloads", Modifier.weight(1f), color = lime)
        Key("Refresh") { revision++; notice = "" }
    }
    val language = LocalLanguage.current.active
    if (television && group == null) Key(language[InterfaceLabel.ReviewHeldFiles]) { held = "" }
    val error = language[InterfaceLabel.ServerDownloadsFailed]
    if (television && notice.isNotEmpty()) Text(notice, color = muted)
    if (television && failed) Text(error, color = muted)
    val response = result
    if (response == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
    val paging = page > 1 || response?.hasMore == true
    BrowseViewport(!television && group == null, response == null && !failed && revision > 0, { revision++; notice = "" }) {
        LazyColumn(Modifier.fillMaxSize(), state = scroll,
            verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
            contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            // Keep the first item stable. Prepending an error before a keyed held-files
            // row leaves it above the visible region when the initial read fails.
            if (!television) item(key = "download-header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (notice.isNotEmpty()) Surface(Modifier.fillMaxWidth().padding(top = 8.dp),
                        shape = RoundedCornerShape(12.dp), color = lime.copy(alpha = 0.14f)) {
                        Text(notice, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = lime, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (failed) BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val retry = @Composable {
                            TextButton(onClick = { revision++ }) { Text(language[InterfaceLabel.Retry]) }
                        }
                        if (maxWidth < 380.dp) Column {
                            Text(error, color = muted, style = MaterialTheme.typography.bodyMedium)
                            retry()
                        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(error, Modifier.weight(1f), color = muted, style = MaterialTheme.typography.bodyMedium)
                            retry()
                        }
                    }
                    if (group == null) HeldFilesLink { held = "" }
                }
            }
            if (!failed) response?.let { page ->
                page.sourceNotice?.let { message ->
                    item(key = "source-health") {
                        Column {
                            Text(message, Modifier.padding(vertical = 8.dp), color = lettering)
                            WebDetail(account.downloadSourcesPage(page), "Check download sources in DN", television)
                        }
                    }
                }
            }
            if (response?.items?.isEmpty() == true) item {
                Text(when {
                    group != null && page == 1 -> language[InterfaceLabel.DNAlbumDownloadsEmpty]
                    page == 1 -> language[InterfaceLabel.DNDownloadsEmpty]
                    else -> language[InterfaceLabel.DownloadPageEmpty]
                }, Modifier.padding(vertical = 12.dp), color = muted)
            }
            response?.items?.groupBy { it.stage }?.forEach { (stage, rows) ->
                item(key = "section:" + stage.name) {
                    Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = if (television) 10.dp else 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(stage.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (television) FontWeight.Normal else FontWeight.Bold, color = lime)
                        Text(rows.size.toString(), color = muted)
                    }
                }
                if (stage == TransferStage.History && response.canHideHistory && !failed) item {
                    val hide = {
                        decision = Decision(response.historyAction + " " + response.historyScope, response.historyPrompt) {
                            val count = account.hideDownloadHistory(response)
                            notice = if (count == 1L) "1 download hidden." else "$count downloads hidden."
                            page = 1
                            result = null
                        }
                    }
                    if (television) Key(response.historyAction, click = hide)
                    else SecondaryButton(onClick = hide) { Text(response.historyAction) }
                }
                items(rows, key = { "task:" + it.id }) { row ->
                    val manual = searches[row.id]?.takeIf { it.belongsTo(row) }
                    val review = row.review ?: manual
                    val actions = row.actions.filterNot { it.isSearch && manual != null }
                    if (television) {
                        RequestRow(television && !row.held && review == null && actions.isEmpty()) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium)
                            Text(row.detail, color = muted)
                            Text(row.status + (row.progress?.let { " · $it%" } ?: ""), color = lime)
                            row.progress?.let { LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth()) }
                            if (row.files.isNotEmpty()) Text(row.files, color = muted)
                            if (row.reason.isNotEmpty()) Text(row.reason)
                            row.retryAt?.let { Text("Retry " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                .format(Date((it * 1000).toLong())), color = muted) }
                            if (row.held) Key(language[InterfaceLabel.ReviewHeldFiles]) { held = row.id }
                            if (review != null) Key(if (manual == null) "Review matches" else "Review manual search") {
                                reviewing = row to review
                            }
                            if (actions.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                for (action in actions) {
                                    Key(action.label) {
                                        decision = Decision(action.label, row.title + "\n" + row.detail + "\n\n" + action.effect) {
                                            val outcome = account.changeTransfer(row, action)
                                            notice = outcome.message
                                            outcome.review?.let {
                                                searches[row.id] = it
                                                reviewing = row to it
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        HorizontalDivider()
                    } else {
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lettering)
                                if (row.detail.isNotEmpty()) Text(row.detail, style = MaterialTheme.typography.bodyMedium, color = muted)
                                Text(row.status + (row.progress?.let { " · $it%" } ?: ""),
                                    Modifier.background(lime.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, color = lime)
                                row.progress?.let { LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth()) }
                                if (row.files.isNotEmpty()) Text(row.files, style = MaterialTheme.typography.bodySmall, color = muted)
                                if (row.reason.isNotEmpty()) Text(row.reason, style = MaterialTheme.typography.bodyMedium, color = lettering)
                                row.retryAt?.let {
                                    Text("Retry " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                                        .format(Date((it * 1000).toLong())), style = MaterialTheme.typography.bodySmall, color = muted)
                                }
                                if (row.held) SecondaryButton(onClick = { held = row.id }) { Text(language[InterfaceLabel.ReviewHeldFiles]) }
                                if (review != null) {
                                    PrimaryButton(onClick = { reviewing = row to review }) {
                                        Text(if (manual == null) "Review matches" else "Review manual search")
                                    }
                                }
                                if (actions.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for (action in actions) {
                                        SecondaryButton(onClick = {
                                            decision = Decision(action.label, row.title + "\n" + row.detail + "\n\n" + action.effect) {
                                                val outcome = account.changeTransfer(row, action)
                                                notice = outcome.message
                                                outcome.review?.let {
                                                    searches[row.id] = it
                                                    reviewing = row to it
                                                }
                                            }
                                        }) { Text(action.label) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if (!television && paging) item(key = "pages") {
                RequestPages(page, language[InterfaceLabel.DownloadPageNumber].replace("{n}", page.toString()),
                    response?.hasMore == true) { page = it; notice = "" }
            }
        }
    }
    if (television && paging) Row(Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (page > 1) Key("Previous") { page--; notice = "" }
        Text("Page $page")
        if (response?.hasMore == true) Key("Next") { page++; notice = "" }
    }
}
