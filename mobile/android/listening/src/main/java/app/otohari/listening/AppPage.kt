package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import app.otohari.core.DroppedNeedle
import app.otohari.core.LibraryStatistics
import app.otohari.core.libraryStatistics
import app.otohari.core.webToolGroups
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.rotate
import kotlinx.coroutines.CancellationException

internal enum class AppPage(val title: String, @field:DrawableRes val icon: Int, val keywords: String) {
    Statistics("Library statistics", R.drawable.oh_chart_no_axes_combined, "totals tracks artists albums storage formats lossless favorites plays stats 統計"),
    Diagnostics("Troubleshooting", R.drawable.oh_list_checks, "device diagnostic report save share connection cache activity 診断"),
    About("About", R.drawable.oh_info, "OtoHari DN version build connected server migration"),
    Web("Open in DN web app", R.drawable.oh_external_link, "browser profile linked accounts services libraries")
}

@Composable
internal fun AppPageDialog(page: AppPage, session: DroppedNeedle.Session, offline: Boolean, admin: Boolean, close: () -> Unit) {
    if (page == AppPage.Web && !offline) {
        WebToolsDialog(session, admin, close)
        return
    }
    AlertDialog(onDismissRequest = close, title = { Text(page.title) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (page == AppPage.About) AboutApp(session, offline)
            else if (offline) Text("Go online to connect to DN.")
            else if (page == AppPage.Statistics) LibraryTotals(session)
        }
    }, confirmButton = { TextButton(close) { Text("Close") } })
}

@Composable
private fun WebToolsDialog(session: DroppedNeedle.Session, admin: Boolean, close: () -> Unit) {
    var filter by remember { mutableStateOf("") }
    val play = LocalPlayPolicy.current != null
    val groups = remember(session, admin, play) { session.webToolGroups(admin, play) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.safeDrawingPadding().imePadding().padding(12.dp)
            .widthIn(max = 560.dp).heightIn(max = 720.dp).fillMaxSize(),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(AppPage.Web.title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(close) { Text("Close") }
                }
                SettingsSearchBox(filter, { filter = it }, { filter = "" }, "Find a web tool")
                val search = filter.trim()
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(key(search) { rememberScrollState() })) {
                    Text("Your browser may ask you to sign in.", Modifier.padding(vertical = 8.dp), color = muted)
                    WebToolLinks(groups, search)
                }
            }
        }
    }
}

@Composable
private fun WebToolLinks(groups: List<app.otohari.core.WebToolGroup>, search: String) {
    var found = false
    for (group in groups) key(group.title) {
        val links = group.links.filter { (label, _) ->
            (group.title + " " + label).contains(search, ignoreCase = true)
        }
        var expanded by remember { mutableStateOf(group == groups.first()) }
        var collapsed by remember(search) { mutableStateOf(false) }
        if (links.isNotEmpty()) {
            found = true
            val open = if (search.isEmpty()) expanded else !collapsed
            TextButton({
                if (search.isEmpty()) expanded = !expanded else collapsed = !collapsed
            }, modifier = Modifier.fillMaxWidth()) {
                Text(group.title, Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                Icon(painterResource(R.drawable.oh_chevron_down), if (open) "Collapse" else "Expand",
                    Modifier.size(18.dp).rotate(if (open) 180f else 0f))
            }
            if (open) for ((label, url) in links) WebDetail(url, label)
        }
    }
    if (!found) Text("No matching tools.", color = muted)
}

@Composable
private fun AboutApp(session: DroppedNeedle.Session, offline: Boolean) {
    val context = LocalContext.current
    val app = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    var retry by remember { mutableIntStateOf(0) }
    var version by remember(offline, retry) { mutableStateOf<String?>(null) }
    LaunchedEffect(session, offline, retry) {
        if (!offline) version = try { session.serverVersion() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { "" }
    }
    Text("OtoHari is an unofficial music player for DroppedNeedle.")
    @Composable fun fact(name: String, value: String) {
        Text(name, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.labelLarge, color = lime)
        Text(value)
    }
    PlayPrivacyLinks()
    fact("OtoHari version", "${app.versionName ?: "Unknown"} (${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(app)})")
    fact("Connected server", session.connectedAddress)
    fact("DN version", when {
        offline -> "Offline"
        version == null -> "Checking…"
        else -> version.orEmpty().ifBlank { "Unavailable" }
    })
    if (version == "") TextButton({ retry++ }) { Text("Retry") }
    context.earlierStorage?.let { fact("Earlier app data", it.description) }
}

@Composable
private fun LibraryTotals(session: DroppedNeedle.Session) {
    var retry by remember { mutableIntStateOf(0) }
    var totals by remember(session, retry) { mutableStateOf<LibraryStatistics?>(null) }
    var failed by remember(session, retry) { mutableStateOf(false) }
    LaunchedEffect(session, retry) {
        try { totals = session.libraryStatistics() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    if (failed) {
        Text("Couldn’t load library statistics from DN.")
        TextButton({ retry++ }) { Text("Retry") }
        return
    }
    val data = totals
    if (data == null) { Text("Checking library…"); return }
    val numbers = remember { java.text.NumberFormat.getIntegerInstance() }
    @Composable fun line(label: String, value: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(1f), color = muted)
            Text(value)
        }
    }
    @Composable fun count(label: String, value: Long) = line(label, numbers.format(value))
    Heading("Music library")
    count("Artists", data.artists)
    count("Albums", data.albums)
    count("Playable tracks", data.tracks)
    data.lossless?.let { count("Lossless tracks", it) }
    line("Audio files", storageSize(data.bytes))
    Heading("Your activity")
    data.plays?.let { count("Plays", it) }
    count("Favorite artists", data.favoriteArtists)
    count("Favorite albums", data.favoriteAlbums)
    count("Favorite tracks", data.favoriteTracks)
    if (data.formats.isNotEmpty()) {
        Heading("Tracks by format")
        for ((label, amount) in data.formats.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })) {
            count(label.ifBlank { "Unknown" }, amount)
        }
    }
}
