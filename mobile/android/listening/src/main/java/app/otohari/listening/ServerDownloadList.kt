package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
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
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("These downloads go to your DN library. Find songs saved on this device in Library → Downloads.",
            color = muted, style = MaterialTheme.typography.bodyMedium)
        Surface(onClick = open, color = panel, shape = MaterialTheme.shapes.medium) {
            Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.oh_list_checks), null, Modifier.size(24.dp), tint = lime)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Review held files", style = MaterialTheme.typography.titleMedium, color = lettering)
                    Text("Check files DN couldn’t import automatically.", color = muted, style = MaterialTheme.typography.bodySmall)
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
            confirmButton = { Key(action.label) { submit(action.send) } }, dismissButton = { Key("Back") { decision = null } })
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
    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Key("Back", click = close)
        Text(if (group == null) "DN downloads" else "Album downloads", Modifier.weight(1f), color = lime)
        Key("Refresh") { revision++; notice = "" }
    }
    if (television && group == null) Key("Review held files") { held = "" }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (failed) Text("Couldn’t refresh DN downloads. Check your connection or server version.", color = muted)
    val response = result
    if (response == null && !failed) LinearProgressIndicator(Modifier.fillMaxWidth())
    val paging = page > 1 || response?.hasMore == true
    BrowseViewport(!television && group == null, response == null && !failed && revision > 0, { revision++; notice = "" }) {
        LazyColumn(Modifier.fillMaxSize(), state = scroll,
            contentPadding = PaddingValues(bottom = if (paging) 0.dp else LocalDockInset.current)) {
            if (!television && group == null) item(key = "held-files") { HeldFilesLink { held = "" } }
            if (response?.items?.isEmpty() == true) item {
                Text(when {
                    group != null && page == 1 -> "No DN downloads for this album."
                    page == 1 -> "No DN downloads yet."
                    else -> "No downloads on this page."
                }, Modifier.padding(vertical = 12.dp))
            }
            response?.items?.groupBy { it.stage }?.forEach { (stage, rows) ->
                item(key = "section:" + stage.name) {
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stage.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = lime)
                        Text(rows.size.toString(), color = muted)
                    }
                }
                if (stage == TransferStage.History && response.canHideHistory && !failed) item {
                    Key(response.historyAction) {
                        decision = Decision(response.historyAction + " " + response.historyScope, response.historyPrompt) {
                            val count = account.hideDownloadHistory(response)
                            notice = if (count == 1L) "1 download hidden." else "$count downloads hidden."
                            page = 1
                            result = null
                        }
                    }
                }
                items(rows, key = { "task:" + it.id }) { row ->
                    val manual = searches[row.id]?.takeIf { it.belongsTo(row) }
                    val review = row.review ?: manual
                    val actions = row.actions.filterNot { it.isSearch && manual != null }
                    RequestRow(television && !row.held && review == null && actions.isEmpty()) {
                        Text(row.title, style = MaterialTheme.typography.titleMedium)
                        Text(row.detail, color = muted)
                        Text(row.status + (row.progress?.let { " · $it%" } ?: ""), color = lime)
                        row.progress?.let { LinearProgressIndicator(progress = { it / 100f }, modifier = Modifier.fillMaxWidth()) }
                        if (row.files.isNotEmpty()) Text(row.files, color = muted)
                        if (row.reason.isNotEmpty()) Text(row.reason)
                        row.retryAt?.let { Text("Retry " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date((it * 1000).toLong())), color = muted) }
                        if (row.held) Key("Review held files") { held = row.id }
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
                }
            }
        }
    }
    if (paging) Row(Modifier.padding(bottom = LocalDockInset.current), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (page > 1) Key("Previous") { page--; notice = "" }
        Text("Page $page")
        if (response?.hasMore == true) Key("Next") { page++; notice = "" }
    }
}
