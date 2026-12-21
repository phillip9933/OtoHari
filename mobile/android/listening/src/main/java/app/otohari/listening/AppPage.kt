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
import app.otohari.core.AppLanguage
import app.otohari.core.InterfaceLabel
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
    Web("Open in DN web app", R.drawable.oh_external_link, "browser profile linked accounts services libraries");

    fun label(language: AppLanguage) = language[when (this) {
        Statistics -> InterfaceLabel.AppStats
        Diagnostics -> InterfaceLabel.AppTrouble
        About -> InterfaceLabel.AppAbout
        Web -> InterfaceLabel.AppWeb
    }]
}

@Composable
internal fun AppPageDialog(page: AppPage, session: DroppedNeedle.Session, offline: Boolean, admin: Boolean, close: () -> Unit) {
    val language = LocalLanguage.current.active
    if (page == AppPage.Web && !offline) {
        WebToolsDialog(session, admin, close)
        return
    }
    AlertDialog(onDismissRequest = close, title = { Text(page.label(language)) }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            if (page == AppPage.About) AboutApp(session, offline)
            else if (offline) Text(language[InterfaceLabel.AppOnline])
            else if (page == AppPage.Statistics) LibraryTotals(session)
        }
    }, confirmButton = { TextButton(close) { Text(language[InterfaceLabel.Close]) } })
}

@Composable
private fun WebToolsDialog(session: DroppedNeedle.Session, admin: Boolean, close: () -> Unit) {
    val language = LocalLanguage.current.active
    var filter by remember { mutableStateOf("") }
    val play = LocalPlayPolicy.current != null
    val groups = remember(session, admin, play) { session.webToolGroups(admin, play) }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.safeDrawingPadding().imePadding().padding(12.dp)
            .widthIn(max = 560.dp).heightIn(max = 720.dp).fillMaxSize(),
            shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.padding(horizontal = 20.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(AppPage.Web.label(language), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(close) { Text(language[InterfaceLabel.Close]) }
                }
                SettingsSearchBox(filter, { filter = it }, { filter = "" }, language[InterfaceLabel.AppWebFind])
                val search = filter.trim()
                Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(key(search) { rememberScrollState() })) {
                    Text(language[InterfaceLabel.AppWebSign], Modifier.padding(vertical = 8.dp), color = muted)
                    WebToolLinks(groups, search)
                }
            }
        }
    }
}

@Composable
private fun WebToolLinks(groups: List<app.otohari.core.WebToolGroup>, search: String) {
    val language = LocalLanguage.current.active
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
                Icon(painterResource(R.drawable.oh_chevron_down), if (open) language[InterfaceLabel.AppCollapse] else language[InterfaceLabel.AppExpand],
                    Modifier.size(18.dp).rotate(if (open) 180f else 0f))
            }
            if (open) for ((label, url) in links) WebDetail(url, label)
        }
    }
    if (!found) Text(language[InterfaceLabel.AppWebEmpty], color = muted)
}

@Composable
private fun AboutApp(session: DroppedNeedle.Session, offline: Boolean) {
    val language = LocalLanguage.current.active
    val context = LocalContext.current
    val app = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0) }
    var retry by remember { mutableIntStateOf(0) }
    var version by remember(session, offline, retry) { mutableStateOf<String?>(null) }
    LaunchedEffect(session, offline, retry) {
        if (!offline) version = try { session.serverVersion() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { "" }
    }
    Text(language[InterfaceLabel.ConnectInfo])
    @Composable fun fact(name: String, value: String) {
        Text(name, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.labelLarge, color = lime)
        Text(value)
    }
    PlayPrivacyLinks()
    fact(language[InterfaceLabel.AppVersion], "${app.versionName ?: language[InterfaceLabel.AppUnknown]} (${androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(app)})")
    fact(language[InterfaceLabel.AppServer], session.connectedAddress)
    fact(language[InterfaceLabel.AppDNVersion], when {
        offline -> language[InterfaceLabel.AppOffline]
        version == null -> language[InterfaceLabel.AppChecking]
        else -> version.orEmpty().ifBlank { language[InterfaceLabel.AppUnavailable] }
    })
    if (version == "") TextButton({ retry++ }) { Text(language[InterfaceLabel.Retry]) }
    context.earlierStorage?.let { fact(language[InterfaceLabel.AppEarlier], it.description) }
}

@Composable
private fun LibraryTotals(session: DroppedNeedle.Session) {
    val language = LocalLanguage.current.active
    var retry by remember { mutableIntStateOf(0) }
    var totals by remember(session, retry) { mutableStateOf<LibraryStatistics?>(null) }
    var failed by remember(session, retry) { mutableStateOf(false) }
    LaunchedEffect(session, retry) {
        try { totals = session.libraryStatistics() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    if (failed) {
        Text(language[InterfaceLabel.AppStatsFailed])
        TextButton({ retry++ }) { Text(language[InterfaceLabel.Retry]) }
        return
    }
    val data = totals
    if (data == null) { Text(language[InterfaceLabel.AppStatsLoading]); return }
    val numbers = remember { java.text.NumberFormat.getIntegerInstance() }
    @Composable fun line(label: String, value: String) {
        Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(1f), color = muted)
            Text(value)
        }
    }
    @Composable fun count(label: String, value: Long) = line(label, numbers.format(value))
    Heading(language[InterfaceLabel.AppLibrary])
    count(language[InterfaceLabel.NavArtists], data.artists)
    count(language[InterfaceLabel.NavAlbums], data.albums)
    count(language[InterfaceLabel.AppPlayable], data.tracks)
    data.lossless?.let { count(language[InterfaceLabel.AppLossless], it) }
    line(language[InterfaceLabel.AppFiles], storageSize(data.bytes))
    Heading(language[InterfaceLabel.AppActivity])
    data.plays?.let { count(language[InterfaceLabel.AppPlays], it) }
    count(language[InterfaceLabel.AppArtists], data.favoriteArtists)
    count(language[InterfaceLabel.AppAlbums], data.favoriteAlbums)
    count(language[InterfaceLabel.AppTracks], data.favoriteTracks)
    if (data.formats.isNotEmpty()) {
        Heading(language[InterfaceLabel.AppFormats])
        for ((label, amount) in data.formats.entries.sortedWith(compareByDescending<Map.Entry<String, Long>> { it.value }.thenBy { it.key })) {
            count(label.ifBlank { language[InterfaceLabel.AppUnknown] }, amount)
        }
    }
}
