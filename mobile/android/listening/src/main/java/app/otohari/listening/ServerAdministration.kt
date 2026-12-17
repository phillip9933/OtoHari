package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

internal enum class AdminPage(val title: String, @field:DrawableRes val icon: Int, val keywords: String) {
    Diagnostics("Server diagnostics", R.drawable.oh_chart_no_axes_combined, "work queues jobs provider calls rate limits"),
    Scans("Library health and scans", R.drawable.oh_library_big, "scan refresh files スキャン"),
    Releases("Release types", R.drawable.oh_eighth_note, "visibility album single compilation primary secondary"),
    Editions("Edition preferences", R.drawable.oh_disc_3, "release status date country formats deluxe avoid 版 優先")
}

@Composable
internal fun AdminScreen(session: DroppedNeedle.Session, page: AdminPage, expired: () -> Unit, close: () -> Unit) {
    if (page == AdminPage.Releases || page == AdminPage.Editions) {
        ReleasePreferencesScreen(session, page == AdminPage.Editions, expired, close)
        return
    }
    val scans = page == AdminPage.Scans
    var snapshot by remember { mutableStateOf<LibraryScans?>(null) }
    var report by remember { mutableStateOf<ServerDiagnostics?>(null) }
    var ask by remember { mutableStateOf<LibraryScans?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    fun reload() { loading = true; refresh++ }
    LaunchedEffect(refresh) {
        try {
            if (scans) snapshot = session.libraryScans() else report = session.serverDiagnostics()
            failed = false
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) {
            snapshot = null
            report = null
            failed = true
        } finally { loading = false }
    }
    LaunchedEffect(snapshot, ask, sending, loading) {
        if (snapshot?.busy == true && ask == null && !sending && !loading) {
            do { delay(15_000) } while (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            if (ask == null && !sending && !loading) reload()
        }
    }
    fun submit(reviewed: LibraryScans) {
        if (sending || loading || reviewed !== snapshot || ask !== reviewed) return
        ask = null
        notice = null
        sending = true
        scope.launch {
            try { notice = session.startLibraryScan(reviewed).message }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired(); return@launch }
            catch (_: Exception) { notice = "DN didn’t confirm the scan. Check the status before trying again." }
            finally { sending = false }
            reload()
        }
    }

    Dialog(onDismissRequest = { if (!sending) close() }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = ink, contentColor = lettering) {
            Column(Modifier.safeDrawingPadding().padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(close, enabled = !sending) { Text("Close") }
                    TextButton({ notice = null; reload() }, enabled = !loading && !sending) {
                        Text(if (scans) "Refresh scans" else "Refresh statistics")
                    }
                }
                PhoneSettingTitle(page.title)
                Spacer(Modifier.height(12.dp))
                if (loading || sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    notice?.let { Text(it, Modifier.padding(vertical = 10.dp)) }
                    if (failed) Text("Couldn’t load server information. Check your connection and administrator access, then refresh.", color = warning)
                    snapshot?.let { data ->
                        ScanDetails(data, enabled = !sending && !loading) { ask = data }
                    }
                    report?.let { DiagnosticDetails(it) }
                }
            }
        }
    }
    ask?.let { reviewed ->
        AlertDialog(onDismissRequest = { ask = null }, title = { Text("Scan the library?") },
            text = { Text("DN will check all configured library folders for new and changed files. This affects everyone on the server.") },
            confirmButton = { PrimaryButton({ submit(reviewed) }) { Text("Start scan") } },
            dismissButton = { TextButton({ ask = null }) { Text("Cancel") } })
    }
}

@Composable
private fun InformationRow(name: String, value: String) {
    ListItem(headlineContent = { Text(name) }, supportingContent = { Text(value) },
        colors = ListItemDefaults.colors(containerColor = panel, headlineColor = lettering, supportingColor = muted))
}

private fun String.human() = replace('_', ' ').replaceFirstChar { it.uppercaseChar() }

@Composable
private fun ScanDetails(data: LibraryScans, enabled: Boolean, request: () -> Unit) {
    val number = remember { NumberFormat.getIntegerInstance() }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val library = data.stats
    Text(number.format(library.artists) + " artists · " + number.format(library.albums) + " albums · " +
        number.format(library.tracks) + " songs", color = muted)
    Heading("Library scans")
    val active = data.active
    if (active == null) Text("No scan running.")
    else InformationRow("Current scan", active.kind.human() + " · " + active.state.human())
    data.queued?.let { InformationRow("Next scan", it.kind.human() + " · Queued") }
    if (!data.enabled) Text("The library is disabled on this server.", color = muted)
    else if (!data.canScan) Text("DN didn’t provide a library settings revision. Refresh before scanning.", color = muted)
    PrimaryButton(request, modifier = Modifier.padding(vertical = 12.dp), enabled = enabled && data.canScan) {
        Text("Scan for changes")
    }
    Heading("Recent scans")
    if (data.recent.isEmpty()) Text("No recent scans.", color = muted)
    for (run in data.recent) InformationRow(run.kind.human() + " · " + run.state.human(),
        date.format(Date(run.queuedSeconds * 1000)))
}

@Composable
private fun DiagnosticDetails(data: ServerDiagnostics) {
    val number = remember { NumberFormat.getIntegerInstance() }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    Heading("Work queues")
    if (data.queues.isEmpty()) Text("No queued, running or failed jobs.", color = muted)
    for (q in data.queues) InformationRow(q.kind, "${q.queued} queued · ${q.running} running · ${q.failed} failed")
    Heading("Background jobs")
    if (data.jobs.isEmpty()) Text("No background jobs reported.", color = muted)
    for (job in data.jobs) InformationRow(job.name, listOfNotNull(job.state.human(),
        job.heartbeatMs?.let { date.format(Date(it)) }, job.error).joinToString(" · "))
    Heading("Provider calls")
    if (data.calls.isEmpty()) Text("No provider calls recorded.", color = muted)
    for (c in data.calls) InformationRow(c.source, c.priority.human() + " · " + c.outcome.human() +
        "\n" + number.format(c.calls) + " calls · " + number.format(c.lastMinute) + " in the last minute")
    Heading("Rate limits")
    if (data.limiters.isEmpty()) Text("No rate limits reported.", color = muted)
    for (rate in data.limiters) InformationRow(rate.source,
        "${rate.remaining} of ${rate.burst} tokens available · ${rate.perSecond} per second")
}
