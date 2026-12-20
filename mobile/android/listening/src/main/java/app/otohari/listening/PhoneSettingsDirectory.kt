package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import app.otohari.core.DroppedNeedle
import app.otohari.core.isServerAdmin
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.AppLanguage
import app.otohari.core.Destination
import app.otohari.core.InterfaceLabel
import app.otohari.core.SettingsTopic

internal data class SettingsLabels(
    val navigation: String, val appearance: String, val playback: String,
    val storage: String, val account: String, val app: String,
    val home: String, val library: String, val discover: String, val downloads: String
)

internal fun AppLanguage.settingsLabels() = when (this) {
    AppLanguage.en -> SettingsLabels("Navigation", "Appearance & layout", "Playback", "Downloads & storage", "Account", "App",
        "Home layout", "Library layout", "Discover layout", "Download preferences")
    AppLanguage.fr -> SettingsLabels("Navigation", "Apparence et disposition", "Lecture", "Téléchargements et stockage", "Compte", "Application",
        "Disposition de l’accueil", "Disposition de la bibliothèque", "Disposition de Découvrir", "Préférences de téléchargement")
    AppLanguage.es -> SettingsLabels("Navegación", "Aspecto y diseño", "Reproducción", "Descargas y almacenamiento", "Cuenta", "Aplicación",
        "Diseño de Inicio", "Diseño de Biblioteca", "Diseño de Descubrir", "Preferencias de descarga")
    AppLanguage.de -> SettingsLabels("Navigation", "Aussehen und Layout", "Wiedergabe", "Downloads und Speicher", "Konto", "App",
        "Startseitenlayout", "Mediathek-Layout", "Entdecken-Layout", "Download-Einstellungen")
    AppLanguage.it -> SettingsLabels("Navigazione", "Aspetto e layout", "Riproduzione", "Download e spazio", "Account", "App",
        "Layout Home", "Layout Libreria", "Layout Scopri", "Preferenze di download")
    AppLanguage.ja -> SettingsLabels("ナビゲーション", "外観とレイアウト", "再生", "ダウンロードとストレージ", "アカウント", "アプリ",
        "ホームのレイアウト", "ライブラリのレイアウト", "見つけるのレイアウト", "ダウンロード設定")
}

/** Implemented by the direct phone activity only. Other distributions have no update entry. */
interface PhoneUpdateSettings {
    @Composable fun availableVersion(): String?
    @Composable fun UpdatePage(close: () -> Unit)
}

private class SettingRow(val title: String, @field:DrawableRes val icon: Int, val open: () -> Unit)

@Composable
internal fun SettingsHeader(label: String, back: () -> Unit) {
    Icon(painterResource(R.drawable.oh_symbol), "OtoHari", Modifier.size(54.dp, 34.dp), tint = lime)
    Spacer(Modifier.height(16.dp))
    Surface(onClick = back, color = Color.Transparent) {
        Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(painterResource(R.drawable.oh_chevron_left), null, Modifier.size(16.dp), tint = lime)
            Text(label, color = lime, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun SettingsDestinations(offline: Boolean, navigate: (Destination?) -> Unit) {
    val language = LocalLanguage.current.active
    val showRequests = serverRequestsAllowed
    val destinations = if (offline) offlineTabs else onlineTabs.filter { showRequests || it != PhoneTab.Requests }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val minimum = 65.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = ((maxWidth + 6.dp) / (minimum + 6.dp)).toInt().coerceIn(1, destinations.size)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (line in destinations.chunked(columns)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (item in line) {
                        Surface(onClick = { navigate(item.route) }, modifier = Modifier.weight(1f).fillMaxHeight()
                            .phonePanel(phoneRaised, RoundedCornerShape(12.dp)),
                            shape = RoundedCornerShape(12.dp), color = Color.Transparent) {
                            Column(Modifier.heightIn(min = 68.dp).padding(vertical = 6.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)) {
                                Icon(painterResource(item.icon), null, Modifier.size(20.dp), tint = lime)
                                Text(language[item.label], color = lettering, fontSize = 13.sp, lineHeight = 16.sp,
                                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SettingsSearchBox(query: String, change: (String) -> Unit, clear: () -> Unit, placeholder: String? = null) {
    val focus = LocalFocusManager.current
    val language = LocalLanguage.current.active
    val hint = placeholder ?: language[InterfaceLabel.SearchSettings]
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        BasicTextField(query, { if (it.length <= 160) change(it) },
            modifier = Modifier.weight(1f).semantics { contentDescription = hint },
            singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = lettering),
            cursorBrush = SolidColor(lime), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            decorationBox = { input ->
                Box(Modifier.fillMaxWidth().heightIn(min = 50.dp).phonePanel(panel, shape)
                    .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text(hint, color = muted)
                    input()
                }
            })
        if (query.isNotEmpty()) LabeledKey(language[InterfaceLabel.Clear], language[InterfaceLabel.ClearSearch], click = clear)
    }
}

@Composable
private fun SettingsGroup(title: String, rows: List<SettingRow>) {
    if (rows.isEmpty()) return
    val shape = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 12).dp)
    val line = MaterialTheme.colorScheme.outlineVariant
    Spacer(Modifier.height(30.dp))
    Text(title, Modifier.semantics { heading() }, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, color = lime)
    Spacer(Modifier.height(8.dp))
    Surface(Modifier.phonePanel(panel, shape), shape = shape, color = Color.Transparent) {
        Column {
            for ((index, row) in rows.withIndex()) {
                if (index > 0) HorizontalDivider(color = line)
                Box(Modifier.padding(horizontal = 12.dp)) { DirectoryLink(row.title, row.icon, click = row.open) }
            }
        }
    }
}

@Composable
internal fun PhoneSettingsDirectory(
    session: DroppedNeedle.Session, player: app.otohari.playback.LibraryPlayer, scroll: ScrollState, offline: Boolean, matches: Set<SettingsTopic>, query: String, change: (String) -> Unit,
    clear: () -> Unit, back: () -> Unit, navigate: (Destination?) -> Unit,
    layoutEditor: ((Destination) -> Unit)?, downloadOptions: (() -> Unit)?,
    expired: () -> Unit, signOut: () -> Unit, select: (SettingsTopic) -> Unit
) {
    val lang = LocalLanguage.current.active
    val labels = lang.settingsLabels()
    val words = query.trim().split(' ').filter { it.isNotBlank() }
    fun MutableList<SettingRow>.shortcut(label: String, @DrawableRes icon: Int, action: () -> Unit) {
        val search = if (label == labels.downloads) "$label playback cache upcoming songs tracks ahead 先読み save artwork lyrics covers prepare waveforms notification notifications automatic downloads quality unmetered playlists 歌詞 波形" else label
        if (words.all { search.contains(it, ignoreCase = true) }) add(SettingRow(label, icon, action))
    }
    fun MutableList<SettingRow>.topic(item: SettingsTopic, label: InterfaceLabel, @DrawableRes icon: Int) {
        val title = if (lang != AppLanguage.en) lang[label] else when (item) {
            SettingsTopic.Volume -> "Volume and audio output"
            SettingsTopic.Cache -> "Device storage"
            else -> lang[label]
        }
        if (item in matches) add(SettingRow(title, icon) { select(item) })
    }
    val appearance = buildList<SettingRow> {
        if (layoutEditor != null) {
            shortcut(labels.home, R.drawable.oh_house) { layoutEditor(Destination.Home) }
            shortcut(labels.library, R.drawable.oh_library_big) { layoutEditor(Destination.Library) }
            if (!offline) shortcut(labels.discover, R.drawable.oh_compass) { layoutEditor(Destination.Discover) }
        }
        topic(SettingsTopic.Layout, InterfaceLabel.Layout, R.drawable.oh_disc_3)
        topic(SettingsTopic.Mini, InterfaceLabel.Mini, R.drawable.oh_eighth_note)
        topic(SettingsTopic.Theme, InterfaceLabel.Theme, R.drawable.oh_palette)
        if (SettingsTopic.AppIcon in matches) add(SettingRow("App icon", R.drawable.oh_grid_2x2) { select(SettingsTopic.AppIcon) })
        topic(SettingsTopic.ButtonStyle, InterfaceLabel.ButtonStyle, R.drawable.oh_sliders_horizontal)
        topic(SettingsTopic.Start, InterfaceLabel.NavigationStart, R.drawable.oh_panel_bottom)
        if (SettingsTopic.Car in matches) add(SettingRow("Android Auto", R.drawable.oh_sliders_horizontal) { select(SettingsTopic.Car) })
    }
    val playback = buildList<SettingRow> {
        topic(SettingsTopic.Quality, InterfaceLabel.Quality, R.drawable.oh_wifi)
        topic(SettingsTopic.Fades, InterfaceLabel.Fades, R.drawable.oh_blend)
        if (matches.any { it in phonePlaybackTopics }) {
            add(SettingRow(lang[InterfaceLabel.PlaybackOptions], R.drawable.oh_gauge) {
                select(SettingsTopic.Speed)
            })
        }
        topic(SettingsTopic.Gain, InterfaceLabel.Gain, R.drawable.oh_audio_lines)
        topic(SettingsTopic.Equalizer, InterfaceLabel.Equalizer, R.drawable.oh_sliders_horizontal)
        topic(SettingsTopic.Volume, InterfaceLabel.Volume, R.drawable.oh_volume_2)
    }
    val storage = buildList<SettingRow> {
        if (downloadOptions != null) shortcut(labels.downloads, R.drawable.oh_sliders_horizontal, downloadOptions)
        topic(SettingsTopic.Cache, InterfaceLabel.Cache, R.drawable.oh_hard_drive)
        topic(SettingsTopic.History, InterfaceLabel.History, R.drawable.oh_clock_arrow_left)
    }
    var permissions by remember(session, offline) { mutableIntStateOf(0) }
    var admin by remember(session, offline) { mutableStateOf(false) }
    var roleFailed by remember(session, offline) { mutableStateOf(false) }
    var tool by remember(session, offline) { mutableStateOf<AdminPage?>(null) }
    LaunchedEffect(session, offline, permissions) {
        admin = false
        roleFailed = false
        if (!offline) {
            try { admin = session.isServerAdmin() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { roleFailed = true }
        }
    }
    val server = buildList<SettingRow> {
        if (admin) for (item in AdminPage.entries) {
            val terms = "Server administration " + item.title + " " + item.keywords
            if (words.all { terms.contains(it, ignoreCase = true) })
                add(SettingRow(item.title, item.icon) { tool = item })
        }
    }
    if (admin) tool?.let { item ->
        key(session, item) { AdminScreen(session, item, expired) { tool = null; permissions++ } }
    }
    val policy = LocalPlayPolicy.current
    var privacy by remember(session) { mutableStateOf<PrivacyPage?>(null) }
    if (policy != null) privacy?.let { PrivacyDialog(policy, it) { privacy = null } }
    val account = buildList<SettingRow> {
        topic(SettingsTopic.Profile, InterfaceLabel.Profile, R.drawable.oh_user_round)
        topic(SettingsTopic.Devices, InterfaceLabel.Devices, R.drawable.oh_smartphone)
        topic(SettingsTopic.Listening, InterfaceLabel.Listening, R.drawable.oh_headphones)
        topic(SettingsTopic.Discover, InterfaceLabel.DiscoverHistory, R.drawable.oh_compass)
        if (policy != null) shortcut(PrivacyPage.Deletion.title, R.drawable.oh_user_round) { privacy = PrivacyPage.Deletion }
        shortcut(lang[InterfaceLabel.SignOut], R.drawable.oh_log_out, signOut)
    }
    var page by remember(session, player) { mutableStateOf<AppPage?>(null) }
    val updates = androidx.activity.compose.LocalActivity.current as? PhoneUpdateSettings
    var viewingUpdates by remember(updates) { mutableStateOf(false) }
    val offered = updates?.availableVersion()
    if (updates != null && viewingUpdates) updates.UpdatePage { viewingUpdates = false }
    val app = buildList<SettingRow> {
        topic(SettingsTopic.Language, InterfaceLabel.Language, R.drawable.oh_languages)
        if (policy != null) shortcut(PrivacyPage.Policy.title, R.drawable.oh_info) { privacy = PrivacyPage.Policy }
        if (updates != null && words.all { "App updates GitHub download install APK beta stable release notes".contains(it, ignoreCase = true) }) {
            val label = if (offered == null) "App updates" else "App updates · $offered available"
            add(SettingRow(label, R.drawable.oh_download) { viewingUpdates = true })
        }
        for (item in AppPage.entries) {
            if (offline && (item == AppPage.Web || item == AppPage.Statistics)) continue
            if (words.all { (item.title + " " + item.keywords).contains(it, ignoreCase = true) })
                add(SettingRow(item.title, item.icon) { page = item })
        }
    }
    page?.let {
        if (it == AppPage.Diagnostics) key(player) { DeviceDiagnostics(player, offline) { page = null } }
        else AppPageDialog(it, session, offline, admin) { page = null }
    }
    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 24.dp + LocalDockInset.current)) {
        SettingsHeader(lang[InterfaceLabel.Back], back)
        if (query.isBlank()) {
            PageTitle(false, labels.navigation)
            Spacer(Modifier.height(16.dp))
            SettingsDestinations(offline, navigate)
            Spacer(Modifier.height(26.dp))
        }
        Text(lang[InterfaceLabel.Settings], Modifier.semantics { heading() },
            color = lime, fontWeight = FontWeight.Bold, fontSize = 26.sp, lineHeight = 32.sp, letterSpacing = (-.7).sp)
        Spacer(Modifier.height(10.dp))
        SettingsSearchBox(query, change, clear)
        if (listOf(appearance, playback, storage, account, app, server).all { it.isEmpty() })
            Text(lang[InterfaceLabel.Empty], Modifier.padding(top = 16.dp), color = muted)
        SettingsGroup(labels.appearance, appearance)
        SettingsGroup(labels.playback, playback)
        SettingsGroup(labels.storage, storage)
        SettingsGroup(labels.account, account)
        SettingsGroup(labels.app, app)
        SettingsGroup("Server administration", server)
        if (roleFailed && query.isBlank()) {
            Text("Couldn’t check server permissions.", color = muted)
            TextButton({ permissions++ }) { Text("Reload permissions") }
        }
    }
}

