package app.otohari.listening

import android.graphics.Bitmap
import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import app.otohari.core.AccountProfile
import app.otohari.core.Codec
import app.otohari.core.DroppedNeedle
import app.otohari.core.ReplayGain
import app.otohari.core.SessionExpired
import app.otohari.core.StreamQuality
import app.otohari.core.accountProfile
import app.otohari.core.isServerAdmin
import app.otohari.core.profilePhoto
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.AppLanguage
import app.otohari.core.Destination
import app.otohari.core.InterfaceLabel
import app.otohari.core.ServerRouteKind
import app.otohari.core.SettingsTopic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class SettingsTab { Audio, Appearance, Storage, General }

internal enum class SettingsCategory { Audio, Appearance, Storage, Account, App, Server }

internal data class SettingsLabels(
    val navigation: String, val appearance: String, val playback: String,
    val storage: String, val account: String, val app: String,
    val home: String, val library: String, val discover: String, val downloads: String
)

internal fun AppLanguage.settingsLabels() = when (this) {
    AppLanguage.en -> SettingsLabels("Navigation", "Appearance & layout", "Playback", "Downloads & storage", "Account", "App",
        this[InterfaceLabel.BoardHome], this[InterfaceLabel.BoardLibrary], this[InterfaceLabel.BoardDiscover], "Download preferences")
    AppLanguage.fr -> SettingsLabels("Navigation", "Apparence et disposition", "Lecture", "Téléchargements et stockage", "Compte", "Application",
        this[InterfaceLabel.BoardHome], this[InterfaceLabel.BoardLibrary], this[InterfaceLabel.BoardDiscover], "Préférences de téléchargement")
    AppLanguage.es -> SettingsLabels("Navegación", "Aspecto y diseño", "Reproducción", "Descargas y almacenamiento", "Cuenta", "Aplicación",
        this[InterfaceLabel.BoardHome], this[InterfaceLabel.BoardLibrary], this[InterfaceLabel.BoardDiscover], "Preferencias de descarga")
    AppLanguage.de -> SettingsLabels("Navigation", "Aussehen und Layout", "Wiedergabe", "Downloads und Speicher", "Konto", "App",
        this[InterfaceLabel.BoardHome], this[InterfaceLabel.BoardLibrary], this[InterfaceLabel.BoardDiscover], "Download-Einstellungen")
    AppLanguage.it -> SettingsLabels("Navigazione", "Aspetto e layout", "Riproduzione", "Download e spazio", "Account", "App",
        this[InterfaceLabel.BoardHome], this[InterfaceLabel.BoardLibrary], this[InterfaceLabel.BoardDiscover], "Preferenze di download")
    AppLanguage.ja -> SettingsLabels("ナビゲーション", "外観とレイアウト", "再生", "ダウンロードとストレージ", "アカウント", "アプリ",
        this[InterfaceLabel.BoardHome], this[InterfaceLabel.BoardLibrary], this[InterfaceLabel.BoardDiscover], "ダウンロード設定")
}

// Forward the host capability through modal contexts even when there is no update to advertise.
internal val LocalPhoneUpdates = androidx.compose.runtime.staticCompositionLocalOf<PhoneUpdateSettings?> { null }

/** Implemented by the direct phone activity only. Other distributions have no update entry. */
interface PhoneUpdateSettings {
    @Composable fun availableVersion(): String?
    @Composable fun UpdatePage(close: () -> Unit)
}

private class SettingRow(
    val title: String,
    @field:DrawableRes val icon: Int,
    val value: String? = null,
    val highlight: Boolean = false,
    val open: () -> Unit
)

@Composable
private fun ServerPermissionStatus(label: InterfaceLabel, lang: AppLanguage, retry: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (label == InterfaceLabel.ServerPermissionChecking) {
                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = lime)
            }
            Text(lang[label], color = muted)
        }
        if (label == InterfaceLabel.ServerPermissionFailed || label == InterfaceLabel.ServerPermissionRestricted) {
            TextButton(onClick = retry) { Text(lang[InterfaceLabel.ServerPermissionRetry]) }
        }
    }
}

private class CategoryTile(
    val category: SettingsCategory,
    val title: String,
    val summary: String,
    @field:DrawableRes val icon: Int
)

internal fun profileInitials(name: String?): String? {
    val parts = name?.trim()?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty()
    if (parts.isEmpty()) return null
    val letters = parts.take(2).mapNotNull { part -> part.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar() }
    return letters.takeIf { it.isNotEmpty() }?.joinToString("")
}

@Composable
internal fun SettingsProfileAvatar(
    label: String,
    name: String?,
    photo: Bitmap?,
    onClick: () -> Unit
) {
    val initials = remember(name) { profileInitials(name) }
    Surface(
        onClick = onClick,
        modifier = Modifier.size(48.dp).semantics {
            role = Role.Button
            contentDescription = label
        },
        shape = CircleShape,
        color = Color.Transparent
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(40.dp)
                    .phonePanel(phoneRaised, CircleShape)
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = .55f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                when {
                    photo != null -> Image(
                        photo.asImageBitmap(),
                        null,
                        Modifier.fillMaxSize().clip(CircleShape),
                        contentScale = ContentScale.Crop
                    )
                    initials != null -> Text(initials, color = lime, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    else -> Icon(painterResource(R.drawable.oh_user_round), null, Modifier.size(20.dp), tint = lime)
                }
            }
        }
    }
}

@Composable
internal fun SettingsHeader(label: String, back: () -> Unit) = SettingsHeader(label, null, back)

@Composable
internal fun SettingsHeader(
    label: String,
    profileAction: (@Composable () -> Unit)?,
    back: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(R.drawable.oh_symbol), "OtoHari", Modifier.size(54.dp, 34.dp), tint = lime)
        Spacer(Modifier.weight(1f))
        profileAction?.invoke()
    }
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
        val minimum = 60.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = ((maxWidth + 6.dp) / (minimum + 6.dp)).toInt().coerceIn(1, destinations.size)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (line in destinations.chunked(columns)) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (item in line) {
                        Surface(onClick = { navigate(item.route) }, modifier = Modifier.weight(1f).fillMaxHeight()
                            .phonePanel(phoneRaised, RoundedCornerShape(12.dp)),
                            shape = RoundedCornerShape(12.dp), color = Color.Transparent) {
                            Column(Modifier.heightIn(min = 56.dp).padding(vertical = 6.dp, horizontal = 2.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
                                Icon(painterResource(item.icon), null, Modifier.size(18.dp), tint = lime)
                                Text(language[item.label], color = lettering, fontSize = 11.5.sp, lineHeight = 14.sp,
                                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            modifier = Modifier.weight(1f).ownHorizontalDrag().semantics { contentDescription = hint },
            singleLine = true, textStyle = MaterialTheme.typography.bodyLarge.copy(color = lettering),
            cursorBrush = SolidColor(lime), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            decorationBox = { input ->
                Box(Modifier.fillMaxWidth().heightIn(min = 46.dp).phonePanel(panel, shape)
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
    val shape = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 14).dp)
    val line = MaterialTheme.colorScheme.outlineVariant
    Spacer(Modifier.height(18.dp))
    Text(
        title,
        Modifier.padding(start = 4.dp).semantics { heading() },
        fontSize = 13.5.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Bold,
        color = lime
    )
    Spacer(Modifier.height(8.dp))
    Surface(Modifier.phonePanel(panel, shape), shape = shape, color = Color.Transparent) {
        Column {
            for ((index, row) in rows.withIndex()) {
                if (index > 0) HorizontalDivider(color = line.copy(alpha = .5f))
                Box(Modifier.padding(horizontal = 12.dp)) {
                    DirectoryLink(row.title, row.icon, value = row.value, highlightValue = row.highlight, click = row.open)
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryGrid(categories: List<CategoryTile>, select: (SettingsCategory) -> Unit) {
    val shape = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 14).dp)
    val line = MaterialTheme.colorScheme.outlineVariant
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (pair in categories.chunked(2)) {
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (tile in pair) {
                    Surface(
                        onClick = { select(tile.category) },
                        modifier = Modifier.weight(1f).fillMaxHeight().phonePanel(panel, shape),
                        shape = shape,
                        color = Color.Transparent,
                        border = BorderStroke(1.dp, line.copy(alpha = .45f))
                    ) {
                        Column(
                            Modifier.fillMaxWidth().heightIn(min = 98.dp).padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    Modifier.size(38.dp).phonePanel(phoneRaised, RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(painterResource(tile.icon), null, Modifier.size(20.dp), tint = lime)
                                }
                                Spacer(Modifier.weight(1f))
                                Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(16.dp), tint = muted)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    tile.title,
                                    color = lettering,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    tile.summary,
                                    color = muted,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

private fun formatQuality(q: StreamQuality): String = when (q.codec) {
    Codec.Original -> "Original"
    Codec.Opus -> "Opus ${q.kbps}k"
    Codec.MP3 -> "MP3 ${q.kbps}k"
}

private fun formatBytesCompact(bytes: Long): String = when {
    bytes >= 1_000_000_000L -> String.format("%.1f GB", bytes / 1_000_000_000.0)
    bytes >= 1_000_000L -> "${bytes / 1_000_000L} MB"
    bytes > 0L -> "${bytes / 1024L} KB"
    else -> "0 MB"
}

@Composable
internal fun PhoneSettingsDirectory(
    session: DroppedNeedle.Session, player: app.otohari.playback.LibraryPlayer, scroll: ScrollState, offline: Boolean, matches: Set<SettingsTopic>, query: String, change: (String) -> Unit,
    clear: () -> Unit, back: () -> Unit, navigate: (Destination?) -> Unit,
    layoutEditor: ((Destination) -> Unit)?, downloadOptions: (() -> Unit)?,
    expired: () -> Unit, signOut: () -> Unit, preview: Boolean = false,
    activeTab: SettingsTab = SettingsTab.Audio, onTabChange: (SettingsTab) -> Unit = {},
    selectedCategory: SettingsCategory? = null, onCategoryChange: (SettingsCategory?) -> Unit = {},
    profileRevision: Int = 0,
    openServerConnection: () -> Unit = {},
    openAudioDsp: () -> Unit = {},
    select: (SettingsTopic) -> Unit
) {
    val context = LocalContext.current
    val routeState by session.routeStateFlow.collectAsState()
    DisposableEffect(context, session) {
        session.updateRouteNetwork(currentRouteNetwork(context))
        val manager = runCatching { context.getSystemService(android.net.ConnectivityManager::class.java) }.getOrNull()
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                session.updateRouteNetwork(currentRouteNetwork(context))
            }
            override fun onCapabilitiesChanged(network: android.net.Network, capabilities: android.net.NetworkCapabilities) {
                session.updateRouteNetwork(currentRouteNetwork(context))
            }
            override fun onLost(network: android.net.Network) {
                session.updateRouteNetwork(currentRouteNetwork(context))
            }
        }
        val registered = runCatching { manager?.registerDefaultNetworkCallback(callback) }.isSuccess
        onDispose { if (registered) runCatching { manager?.unregisterNetworkCallback(callback) } }
    }
    val lang = LocalLanguage.current.active
    val labels = lang.settingsLabels()
    val prefs = player.preferences
    val profiles by prefs.values.collectAsState()
    val smartFade by prefs.smartFade.collectAsState()
    val fades by prefs.fades.collectAsState()
    val speed by prefs.speed.collectAsState()
    val eq by prefs.equalizer.collectAsState()
    val dsp by prefs.dsp.collectAsState()
    val usbDac by player.usbDacState.collectAsState()
    val volume by prefs.volume.collectAsState()
    val theme by prefs.theme.collectAsState()
    val uiStyle by prefs.interfaceAppearance.collectAsState()
    val downloadState = player.downloads?.status?.collectAsState()?.value
    val historyState = player.offlineHistory?.status?.collectAsState()?.value

    var headerProfile by remember(session, offline, preview, profileRevision) { mutableStateOf<AccountProfile?>(null) }
    var headerPhoto by remember(session, offline, preview, profileRevision) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(session, offline, preview, profileRevision) {
        headerProfile = null
        headerPhoto = null
        if (!offline && !preview) {
            try {
                val loaded = session.accountProfile()
                headerProfile = loaded
                if (loaded.hasPhoto) {
                    headerPhoto = withContext(Dispatchers.Default) {
                        session.profilePhoto(loaded)?.let { portraitBitmap(it, square = true) }
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
              catch (_: Exception) { /* Keep fallback icon if profile metadata is unavailable. */ }
        }
    }

    val qualityValue = if (profiles.wifi == profiles.cellular) formatQuality(profiles.wifi)
        else "${formatQuality(profiles.wifi)} · ${formatQuality(profiles.cellular)}"
    val qualityHighlight = profiles.wifi.codec == Codec.Original
    val fadeValue = when {
        smartFade > 0 -> "Smart ${smartFade / 1000}s"
        fades.defaults.input > 0 || fades.defaults.output > 0 -> "Manual"
        else -> "Off"
    }
    val speedValue = if (speed == 1f) "1×" else "${speed}×"
    val parametric by prefs.parametric.collectAsState()
    val eqActive = eq.effective.enabled || parametric.second || eq.headphone != null
    val eqValue = if (eqActive) "On" else "Off"
    val gainValue = when (eq.effective.gain) {
        ReplayGain.Off -> "Off"
        ReplayGain.Track -> "Track"
        ReplayGain.Album -> "Album"
    }
    val dockValue = if (uiStyle.floating) lang[InterfaceLabel.Floating] else lang[InterfaceLabel.Docked]
    val savedCountValue = downloadState?.takeIf { it.ready }?.let {
        if (it.songs.isEmpty()) "0 saved" else "${it.songs.size} saved"
    }
    val storageSizeValue = downloadState?.takeIf { it.ready }?.let {
        formatBytesCompact(it.songs.sumOf { s -> s.bytes })
    }
    val historyValue = historyState?.let { if (it.enabled) "On" else "Off" }

    val words = query.trim().split(' ').filter { it.isNotBlank() }
    val searching = query.isNotBlank()
    fun MutableList<SettingRow>.shortcut(label: String, @DrawableRes icon: Int, value: String? = null, highlight: Boolean = false, action: () -> Unit) {
        val search = if (label == labels.downloads) "$label playback cache upcoming songs tracks ahead 先読み save artwork lyrics covers prepare waveforms notification notifications automatic downloads quality unmetered playlists 歌詞 波形" else label
        if (words.all { search.contains(it, ignoreCase = true) }) add(SettingRow(label, icon, value, highlight, action))
    }
    fun MutableList<SettingRow>.topic(item: SettingsTopic, label: InterfaceLabel, @DrawableRes icon: Int, value: String? = null, highlight: Boolean = false) {
        val title = if (lang != AppLanguage.en) lang[label] else when (item) {
            SettingsTopic.Volume -> "Volume and audio output"
            SettingsTopic.Cache -> "Device storage"
            else -> lang[label]
        }
        if (item in matches) add(SettingRow(title, icon, value, highlight) { select(item) })
    }

    // Audio tab groups
    val audioCore = buildList<SettingRow> {
        topic(SettingsTopic.Quality, InterfaceLabel.Quality, R.drawable.oh_wifi, qualityValue, qualityHighlight)
        topic(SettingsTopic.Fades, InterfaceLabel.Fades, R.drawable.oh_blend, fadeValue, smartFade > 0)
        if (matches.any { it in phonePlaybackTopics }) {
            add(SettingRow(lang[InterfaceLabel.PlaybackOptions], R.drawable.oh_gauge, speedValue) {
                select(SettingsTopic.Speed)
            })
        }
    }
    val audioProcessing = buildList<SettingRow> {
        topic(SettingsTopic.Equalizer, InterfaceLabel.SignalEqualizer, R.drawable.oh_sliders_horizontal, eqValue, eqActive)
        val dspTerms = "audio dsp output crossfeed mono downmix balance left right preamp replaygain headroom limiter clipping silence skip usb dac bit-perfect exclusive"
        if (!searching || SettingsTopic.Gain in matches || words.all { dspTerms.contains(it, ignoreCase = true) }) {
            add(SettingRow(
                title = "Audio processing (DSP)",
                icon = R.drawable.oh_audio_lines,
                value = if (!usbDac.bitPerfectActive && eq.effective.gain != ReplayGain.Off) "ReplayGain · $gainValue"
                        else audioDspSummaryValue(dsp, usbDac),
                highlight = usbDac.bitPerfectActive || dsp.hasAnyDsp || eq.effective.gain != ReplayGain.Off
            ) { openAudioDsp() })
        }
        topic(SettingsTopic.Volume, InterfaceLabel.Volume, R.drawable.oh_volume_2, "$volume%")
    }

    // Appearance tab groups
    val appearanceTheme = buildList<SettingRow> {
        topic(SettingsTopic.Theme, InterfaceLabel.Theme, R.drawable.oh_palette, theme.title, true)
        if (searching && !offline && words.all { "popular track flames album standouts listenbrainz".contains(it, ignoreCase = true) }) {
            add(SettingRow("Popular track flames", R.drawable.oh_palette) { select(SettingsTopic.Theme) })
        }
        topic(SettingsTopic.ButtonStyle, InterfaceLabel.ButtonStyle, R.drawable.oh_sliders_horizontal)
        topic(SettingsTopic.Start, InterfaceLabel.NavigationStart, R.drawable.oh_panel_bottom, dockValue)
    }
    val appearanceLayouts = buildList<SettingRow> {
        if (layoutEditor != null) {
            shortcut(labels.home, R.drawable.oh_house) { layoutEditor(Destination.Home) }
            shortcut(labels.library, R.drawable.oh_library_big) { layoutEditor(Destination.Library) }
            if (!offline) shortcut(labels.discover, R.drawable.oh_compass) { layoutEditor(Destination.Discover) }
        }
        topic(SettingsTopic.Layout, InterfaceLabel.Layout, R.drawable.oh_disc_3)
        topic(SettingsTopic.Mini, InterfaceLabel.Mini, R.drawable.oh_eighth_note)
        if (SettingsTopic.Car in matches) add(SettingRow("Android Auto", R.drawable.oh_sliders_horizontal) { select(SettingsTopic.Car) })
    }

    // Storage tab group
    val storage = buildList<SettingRow> {
        if (downloadOptions != null) shortcut(labels.downloads, R.drawable.oh_sliders_horizontal, savedCountValue, action = downloadOptions)
        topic(SettingsTopic.Cache, InterfaceLabel.Cache, R.drawable.oh_hard_drive, storageSizeValue)
        topic(SettingsTopic.History, InterfaceLabel.History, R.drawable.oh_clock_arrow_left, historyValue, historyState?.enabled == true)
    }

    // General tab groups (Account, App, Server admin)
    var permissions by remember(session, offline) { mutableIntStateOf(0) }
    // Keep the category usable during a role recheck without exposing stale tools.
    var permissionStatus by remember(session, offline, preview, profileRevision, permissions) {
        mutableStateOf<InterfaceLabel?>(when {
            offline -> InterfaceLabel.ServerPermissionOffline
            preview -> InterfaceLabel.ServerPermissionRestricted
            else -> InterfaceLabel.ServerPermissionChecking
        })
    }
    val admin = permissionStatus == null
    var tool by remember(session, offline, profileRevision) { mutableStateOf<AdminPage?>(null) }
    LaunchedEffect(session, offline, preview, profileRevision, permissions) {
        if (!offline && !preview) {
            permissionStatus = try {
                if (session.isServerAdmin()) null else InterfaceLabel.ServerPermissionRestricted
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                InterfaceLabel.ServerPermissionFailed
            }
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
    var qrAddress by remember(session) { mutableStateOf<String?>(null) }
    qrAddress?.let { address ->
        AlertDialog(
            onDismissRequest = { qrAddress = null },
            title = { Text("Server address") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    remember(address) { linkQR(address) }?.let {
                        Image(it, "Server address QR code", Modifier.fillMaxWidth().aspectRatio(1f))
                    }
                    Text(address)
                    Text("Only the address is shared. Sign in on the other device.")
                }
            },
            confirmButton = { TextButton(onClick = { qrAddress = null }) { Text("Close") } }
        )
    }
    val account = buildList<SettingRow> {
        if (searching && SettingsTopic.Profile in matches &&
            words.any { !"popular track flames album standouts".contains(it, ignoreCase = true) }) {
            topic(SettingsTopic.Profile, InterfaceLabel.Profile, R.drawable.oh_user_round)
        }
        topic(SettingsTopic.Devices, InterfaceLabel.Devices, R.drawable.oh_smartphone)
        val routeTerms = "server connection lan wan local remote url switch proxy cloudflare access wifi ssid auto"
        if (!searching || words.all { routeTerms.contains(it, ignoreCase = true) }) {
            add(SettingRow(
                title = "Server connection",
                icon = R.drawable.oh_wifi,
                value = routeState.badgeTitle,
                highlight = routeState.activeRoute == ServerRouteKind.LAN
            ) { openServerConnection() })
        }
        if (!offline) session.serverQrAddress?.let { address ->
            if (!searching || words.all { "show server qr code server address connect device".contains(it, ignoreCase = true) }) {
                add(SettingRow("Show server QR code", R.drawable.oh_smartphone) { qrAddress = address })
            }
        }
        topic(SettingsTopic.Listening, InterfaceLabel.Listening, R.drawable.oh_headphones)
        if (searching && !offline && session.libraryAccess != null &&
            words.all { "one rating for every copy share ratings copies".contains(it, ignoreCase = true) }) {
            add(SettingRow("One rating for every copy", R.drawable.oh_star) { select(SettingsTopic.Listening) })
        }
        topic(SettingsTopic.Discover, InterfaceLabel.DiscoverHistory, R.drawable.oh_compass)
        if (policy != null) shortcut(PrivacyPage.Deletion.title, R.drawable.oh_user_round) { privacy = PrivacyPage.Deletion }
        shortcut(lang[InterfaceLabel.SignOut], R.drawable.oh_log_out, action = signOut)
    }
    var page by remember(session, player) { mutableStateOf<AppPage?>(null) }
    val updates = LocalPhoneUpdates.current
    var viewingUpdates by remember(updates) { mutableStateOf(false) }
    val offered = updates?.availableVersion()
    if (updates != null && viewingUpdates) updates.UpdatePage { viewingUpdates = false }
    val app = buildList<SettingRow> {
        val updateLabel = lang[InterfaceLabel.AppUpdates]
        if (updates != null && words.all {
                "$updateLabel App updates GitHub download install APK beta stable release notes".contains(it, ignoreCase = true)
            }) {
            add(SettingRow(updateLabel, R.drawable.oh_download, offered, offered != null) { viewingUpdates = true })
        }
        topic(SettingsTopic.Language, InterfaceLabel.Language, R.drawable.oh_languages, lang.title)
        if (policy != null) shortcut(PrivacyPage.Policy.title, R.drawable.oh_info) { privacy = PrivacyPage.Policy }
        for (item in AppPage.entries) {
            if (offline && (item == AppPage.Web || item == AppPage.Statistics)) continue
            val label = item.label(lang)
            if (words.all { (label + " " + item.title + " " + item.keywords).contains(it, ignoreCase = true) })
                add(SettingRow(label, item.icon) { page = item })
        }
    }
    page?.let {
        if (it == AppPage.Diagnostics) key(player) { DeviceDiagnostics(player, offline) { page = null } }
        else AppPageDialog(it, session, offline, admin) { page = null }
    }

    val profileAction: (@Composable () -> Unit)? = if (offline) null else ({
        SettingsProfileAvatar(lang[InterfaceLabel.Profile], headerProfile?.name, headerPhoto) {
            select(SettingsTopic.Profile)
        }
    })
    val categories = buildList {
        add(CategoryTile(
            SettingsCategory.Audio,
            lang[InterfaceLabel.SettingsTabAudio],
            "$qualityValue · $speedValue · EQ $eqValue",
            R.drawable.oh_audio_lines
        ))
        add(CategoryTile(
            SettingsCategory.Appearance,
            lang[InterfaceLabel.SettingsTabAppearance],
            "${theme.title} · $dockValue",
            R.drawable.oh_palette
        ))
        add(CategoryTile(
            SettingsCategory.Storage,
            lang[InterfaceLabel.SettingsTabStorage],
            if (offline) listOfNotNull(lang[InterfaceLabel.Offline], savedCountValue).joinToString(" · ")
            else listOfNotNull(savedCountValue, storageSizeValue).joinToString(" · ").ifEmpty { labels.storage },
            R.drawable.oh_hard_drive
        ))
        add(CategoryTile(
            SettingsCategory.Account,
            labels.account,
            when {
                offline -> lang[InterfaceLabel.SignOut]
                routeState.lanURL != null -> "Devices, ${routeState.badgeTitle}"
                else -> "Devices & listening"
            },
            R.drawable.oh_headphones
        ))
        add(CategoryTile(
            SettingsCategory.App,
            labels.app,
            when {
                offered != null -> "${lang[InterfaceLabel.AppUpdates]} · $offered"
                updates != null -> "${lang.title} · ${lang[InterfaceLabel.AppUpdates]}"
                else -> "${lang.title} · About & tools"
            },
            R.drawable.oh_sliders_horizontal
        ))
        if (admin) add(CategoryTile(
            SettingsCategory.Server,
            "Server",
            "Scans, diagnostics & rules",
            R.drawable.oh_list_checks
        ))
    }

    Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 24.dp + LocalDockInset.current)) {
        val headerLabel = if (!searching && selectedCategory != null) lang[InterfaceLabel.Settings] else lang[InterfaceLabel.Back]
        val headerBack: () -> Unit = if (!searching && selectedCategory != null) ({ onCategoryChange(null) }) else back
        SettingsHeader(headerLabel, profileAction = profileAction, back = headerBack)
        if (!searching && selectedCategory == null) {
            Text(
                labels.navigation,
                Modifier.padding(start = 2.dp, bottom = 8.dp).semantics { heading() },
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = muted
            )
            SettingsDestinations(offline, navigate)
            Spacer(Modifier.height(18.dp))
        }
        if (searching || selectedCategory == null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    lang[InterfaceLabel.Settings],
                    Modifier.weight(1f).semantics { heading() },
                    color = lime,
                    fontWeight = FontWeight.Bold,
                    fontSize = 26.sp,
                    lineHeight = 32.sp,
                    letterSpacing = (-.7).sp
                )
                Surface(
                    onClick = { if (player.downloads != null) onCategoryChange(SettingsCategory.Storage) },
                    color = phoneRaised,
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, if (offline) muted.copy(alpha = .35f) else lime.copy(alpha = .4f))
                ) {
                    Row(
                        Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(Modifier.size(7.dp).clip(CircleShape).background(if (offline) muted else lime))
                        Text(
                            if (offline) lang[InterfaceLabel.Offline] else "Online",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = lettering
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            SettingsSearchBox(query, change, clear)
        }

        if (searching) {
            val allGroups = listOf(
                labels.playback to (audioCore + audioProcessing),
                labels.appearance to (appearanceTheme + appearanceLayouts),
                labels.storage to storage,
                labels.account to account,
                labels.app to app,
                "Server administration" to server
            )
            if (allGroups.all { it.second.isEmpty() }) {
                Text(lang[InterfaceLabel.Empty], Modifier.padding(top = 16.dp), color = muted)
            }
            for ((title, rows) in allGroups) SettingsGroup(title, rows)
        } else if (selectedCategory == null) {
            Spacer(Modifier.height(16.dp))
            SettingsCategoryGrid(categories) { category ->
                onCategoryChange(category)
                when (category) {
                    SettingsCategory.Audio -> onTabChange(SettingsTab.Audio)
                    SettingsCategory.Appearance -> onTabChange(SettingsTab.Appearance)
                    SettingsCategory.Storage -> onTabChange(SettingsTab.Storage)
                    SettingsCategory.Account, SettingsCategory.App, SettingsCategory.Server -> onTabChange(SettingsTab.General)
                }
            }
            permissionStatus?.let { status ->
                if (status == InterfaceLabel.ServerPermissionFailed ||
                    (permissions > 0 && status == InterfaceLabel.ServerPermissionChecking)) {
                    ServerPermissionStatus(status, lang) { permissions++ }
                }
            }
        } else {
            val categoryTitle = categories.firstOrNull { it.category == selectedCategory }?.title
                ?: if (selectedCategory == SettingsCategory.Server) "Server" else lang[InterfaceLabel.Settings]
            PhoneSettingTitle(categoryTitle)
            when (selectedCategory) {
                SettingsCategory.Audio -> {
                    SettingsGroup(labels.playback, audioCore)
                    SettingsGroup(lang[InterfaceLabel.SignalProcessing], audioProcessing)
                }
                SettingsCategory.Appearance -> {
                    SettingsGroup(labels.appearance, appearanceTheme)
                    SettingsGroup("Layouts", appearanceLayouts)
                }
                SettingsCategory.Storage -> {
                    if (player.downloads != null) {
                        Spacer(Modifier.height(6.dp))
                        val shape = RoundedCornerShape((LocalDeviceStyle.current?.corners ?: 14).dp)
                        Surface(Modifier.phonePanel(panel, shape), shape = shape, color = Color.Transparent) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(lang[InterfaceLabel.Offline], fontWeight = FontWeight.SemiBold, color = lettering)
                                    Text("Play only music saved on this device.", style = MaterialTheme.typography.bodySmall, color = muted)
                                }
                                ListeningSwitch(offline, { player.setOfflineOnly(it) },
                                    Modifier.semantics { contentDescription = lang[InterfaceLabel.Offline] })
                            }
                        }
                    }
                    SettingsGroup(labels.storage, storage)
                }
                SettingsCategory.Account -> {
                    SettingsGroup(labels.account, account)
                }
                SettingsCategory.App -> {
                    SettingsGroup(labels.app, app)
                }
                SettingsCategory.Server -> {
                    SettingsGroup("Server administration", server)
                    permissionStatus?.let { status ->
                        ServerPermissionStatus(status, lang) { permissions++ }
                    }
                }
            }
        }
    }
}

