package app.otohari.listening

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.roundToInt
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.Equalization
import java.util.Collections
import java.util.WeakHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val rememberedCategories = Collections.synchronizedMap(WeakHashMap<MutableState<SettingsTab>, SettingsCategory?>())

internal val phonePlaybackTopics = linkedSetOf(
    SettingsTopic.Speed, SettingsTopic.PlayQueue, SettingsTopic.Screen, SettingsTopic.Offline
)

@Composable
internal fun PlaybackSettings(session: DroppedNeedle.Session, library: LibraryPlayer, television: Boolean,
                              settingsTopic: MutableState<SettingsTopic?>,
                              settingsTab: MutableState<SettingsTab>,
                              back: () -> Unit, expired: () -> Unit, editGrid: (LayoutTarget) -> Unit, history: () -> Unit,
                              navigate: (Destination?) -> Unit, layoutEditor: ((Destination) -> Unit)?,
                              downloadOptions: (() -> Unit)?, signOut: () -> Unit) {
    var query by remember(session) { mutableStateOf("") }
    var selection by settingsTopic
    var activeTab by settingsTab
    var selectedCategory by remember(session, settingsTab) {
        mutableStateOf(rememberedCategories[settingsTab])
    }
    fun selectCategory(category: SettingsCategory?) {
        selectedCategory = category
        rememberedCategories[settingsTab] = category
    }
    var profileRevision by remember(session) { mutableIntStateOf(0) }
    val directoryScroll = rememberScrollState()
    var profile by remember(session) { mutableStateOf(false) }
    if (profile) {
        PhoneEdgeBack(SettingsTopic.Profile)
        AccountProfileScreen(session, television, expired) {
            profile = false
            profileRevision++
        }
        return
    }
    var access by remember { mutableStateOf(false) }
    if (access) {
        PhoneEdgeBack(SettingsTopic.Devices)
        AccountAccess(session, television, expired) { access = false }
        return
    }
    var listening by remember { mutableStateOf(false) }
    if (listening) {
        PhoneEdgeBack(SettingsTopic.Listening)
        ListeningSettings(session, television, expired) { listening = false }
        return
    }
    val prefs = library.preferences
    val offline by prefs.offlineOnly.collectAsState()
    var serverConnection by remember(session) { mutableStateOf(false) }
    if (serverConnection) {
        PhoneEdgeBack("server-connection")
        ServerConnectionSettings(session, offline || session.offlineOnly, television) {
            serverConnection = false
        }
        return
    }
    var audioDsp by remember(session) { mutableStateOf(false) }
    val directDsp = !television && selection == SettingsTopic.Gain
    if (audioDsp || directDsp) {
        PhoneEdgeBack("audio-dsp")
        AudioDspSettingsScreen(library, television) {
            audioDsp = false
            if (directDsp) selection = null
        }
        return
    }
    val languages = LocalLanguage.current
    val language = languages.active
    var editing by remember(session) { mutableStateOf<ThemeDraft?>(null) }
    editing?.let { draft ->
        ThemeEditor(draft, television, { prefs.setTheme(it); editing = null }, { editing = null })
        return
    }
    val profiles by prefs.values.collectAsState()
    val layoutOverride by prefs.layoutOverride.collectAsState()
    val layoutTarget = layoutOverride ?: windowTarget(television)
    val speed by prefs.speed.collectAsState()
    val field = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    fun clearSearch() {
        query = ""
        if (television) field.requestFocus() else focus.clearFocus()
    }
    fun topics(search: String) = SettingsTopic.matching(search, downloads = library.downloads != null,
        online = !offline && !session.offlineOnly, cache = session.viewedMedia != null,
        listener = prefs.hasListener, history = library.offlineHistory != null, speakerPicker = !television)
        .let { if (television) it - SettingsTopic.ButtonStyle - SettingsTopic.Car else it }
    val detail = selection?.takeIf { it in topics("") }
    PhoneRouteMotion(detail)
    LaunchedEffect(detail, selection) { if (detail == null) selection = null }
    BackHandler(detail != null || query.isNotEmpty() || selectedCategory != null) {
        when {
            detail != null -> selection = null
            query.isNotEmpty() -> clearSearch()
            selectedCategory != null -> selectCategory(null)
        }
    }
    if (!television) {
        val destination = when {
            detail != null -> SwipeTarget.Settings(query, directoryScroll.value)
            query.isNotEmpty() || selectedCategory != null -> SwipeTarget.Settings()
            else -> SwipeTarget.Browse
        }
        PhoneEdgeBack(Triple(detail != null, query.isNotEmpty(), selectedCategory != null), preview = destination)
    }
    if (!television && detail == null) {
        val pinned = PhoneTab.Settings.key in LocalInterface.current.tabs
        LaunchedEffect(selectedCategory) {
            if (selectedCategory != null) directoryScroll.scrollTo(0)
        }
        Column(Modifier.fillMaxSize()) {
            BrowseDock(pinned && LocalInterface.current.floating, controls = {
                if (pinned) PhoneNavigation(null, offline || session.offlineOnly, requests = { navigate(null) },
                    downloads = library.downloads != null, inSettings = true, go = navigate)
            }) {
                PhoneSettingsDirectory(session, library, directoryScroll, offline || session.offlineOnly, topics(query), query, { query = it },
                    ::clearSearch, back, navigate, layoutEditor, downloadOptions, expired, signOut,
                    activeTab = activeTab, onTabChange = { activeTab = it },
                    selectedCategory = selectedCategory, onCategoryChange = ::selectCategory,
                    profileRevision = profileRevision,
                    openServerConnection = { focus.clearFocus(); serverConnection = true },
                    openAudioDsp = { focus.clearFocus(); audioDsp = true }) { topic ->
                    focus.clearFocus()
                    when (topic) {
                        SettingsTopic.Profile -> profile = true
                        SettingsTopic.Devices -> access = true
                        SettingsTopic.Listening -> listening = true
                        SettingsTopic.Discover -> history()
                        SettingsTopic.Layout -> editGrid(layoutTarget)
                        else -> selection = topic
                    }
                }
            }
        }
        return
    }
    val matches = when (detail) {
        null -> topics(query)
        SettingsTopic.Speed -> phonePlaybackTopics.intersect(topics(""))
        else -> setOf(detail)
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!television) {
            SettingsHeader(language[InterfaceLabel.Settings]) { selection = null }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Key(language[InterfaceLabel.Back], click = back)
                Spacer(Modifier.weight(1f))
                Key(language[InterfaceLabel.SignOut], click = signOut)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { if (it.length <= 160) query = it },
                    Modifier.weight(1f).focusRequester(field).remoteSearchNavigation(television), singleLine = true,
                    label = { Text(language[InterfaceLabel.SearchSettings]) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
                if (query.isNotEmpty()) LabeledKey(language[InterfaceLabel.Clear], language[InterfaceLabel.ClearSearch], click = ::clearSearch)
            }
        }
        val layouts = if (television && layoutEditor != null) {
            val labels = language.settingsLabels()
            val words = query.trim().split(' ').filter { it.isNotBlank() }
            listOf(labels.home to Destination.Home, labels.library to Destination.Library,
                labels.discover to Destination.Discover).filter { (title, destination) ->
                (destination != Destination.Discover || !(offline || session.offlineOnly)) &&
                    words.all { title.contains(it, ignoreCase = true) }
            }
        } else emptyList()
        for ((title, destination) in layouts) key(destination) {
            Key(title) { layoutEditor?.invoke(destination) }
        }
        val routeState by session.routeStateFlow.collectAsState()
        val tvRouteSearchMatch = television && SettingsTopic.Devices !in matches && query.isNotBlank() &&
            query.trim().split(' ').filter { it.isNotBlank() }.all {
                "server connection lan wan local remote url switch proxy cloudflare wifi ssid auto".contains(it, ignoreCase = true)
            }
        if (tvRouteSearchMatch) {
            Key("Server connection · ${routeState.badgeTitle}") { serverConnection = true }
        }
        val tvDspSearchMatch = television && query.isNotBlank() &&
            query.trim().split(' ').filter { it.isNotBlank() }.all {
                "audio dsp output crossfeed mono downmix balance preamp replaygain headroom limiter clipping silence skip usb dac bit-perfect exclusive".contains(it, ignoreCase = true)
            }
        val codecBadgeSearchMatch = query.isNotBlank() && SettingsTopic.Theme !in matches &&
            (television || SettingsTopic.ButtonStyle !in matches) &&
            query.trim().split(' ').filter { it.isNotBlank() }.all {
                "show codec badges in grids flac alac 24-bit hi-res library display".contains(it, ignoreCase = true)
            }
        if (codecBadgeSearchMatch) {
            CodecBadgeSetting(television)
        }
        if (matches.isEmpty() && layouts.isEmpty() && !tvRouteSearchMatch && !tvDspSearchMatch && !codecBadgeSearchMatch) Text(language[InterfaceLabel.Empty], color = muted)
        for (topic in matches) key(topic) {
            when (topic) {
                SettingsTopic.Language -> if (!television) {
                    PhoneSettingTitle(language[InterfaceLabel.Language])
                    Text(language[InterfaceLabel.Language], color = lettering)
                    PhoneChoice(language[InterfaceLabel.Language], listOf(null) + AppLanguage.entries, languages.choice,
                        { it?.title ?: language[InterfaceLabel.DeviceLanguage] }, languages.choose)
                } else {
                    Heading(language[InterfaceLabel.Language])
                    Choices(listOf(null) + AppLanguage.entries, languages.choice,
                        { it?.title ?: language[InterfaceLabel.System] }, languages.choose)
                }
                SettingsTopic.Offline -> if (!television) {
                    StoragePanel {
                        DownloadToggle(language[InterfaceLabel.Offline], offline) { library.setOfflineOnly(it) }
                        Text("Only play music saved on this device. Turning this on pauses playback and transfers.", color = muted)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { Heading(language[InterfaceLabel.Offline]) }
                        ListeningSwitch(offline, library::setOfflineOnly, Modifier.semantics { contentDescription = language[InterfaceLabel.Offline] })
                    }
                    Text("Play only downloaded songs. Turning this on pauses playback and stops current transfers. Pending listens and song edits wait until you go online.", color = muted)
                }
                SettingsTopic.Volume -> {
                    if (!television) {
                        PhoneSettingTitle(if (language == AppLanguage.en) "Volume and audio output" else language[InterfaceLabel.Volume])
                        PhoneOutputSettings(library)
                        HorizontalDivider(color = muted.copy(alpha = .25f))
                        OutputProfiles(library)
                    } else {
                        SpeakerButton(library)
                        PlayerVolume(library, television)
                    }
                }
                SettingsTopic.Profile -> Key(language[InterfaceLabel.Profile] + " · DN") { profile = true }
                SettingsTopic.Devices -> {
                    Key(language[InterfaceLabel.Devices] + " · DN") { access = true }
                    if (television) Key("Server connection · ${routeState.badgeTitle}") { serverConnection = true }
                }
                SettingsTopic.Listening -> Key(language[InterfaceLabel.Listening] + " · DN") { listening = true }
                SettingsTopic.Discover -> Key(language[InterfaceLabel.DiscoverHistory] + " · DN", click = history)
                SettingsTopic.Screen -> if (television) ScreenSetting(prefs, true)
                    else StoragePanel { ScreenSetting(prefs, false) }
                SettingsTopic.Cache -> {
                    session.viewedMedia?.let { cache ->
                        var expanded by remember(cache) { mutableStateOf(false) }
                        if (television) Key(if (expanded) language[InterfaceLabel.Close] + " · " + language[InterfaceLabel.Cache] else language[InterfaceLabel.Cache]) { expanded = !expanded }
                        else {
                            PhoneSettingTitle(if (language == AppLanguage.en) "Device storage" else language[InterfaceLabel.Cache])
                            library.downloads?.let { DeviceStorage(it) { navigate(Destination.Downloads) } }
                        }
                        if (!television || expanded) {
                            if (television) Text("Keep recently viewed artwork and lyrics on this device. Clearing them leaves downloads intact.", color = muted)
                            for (kind in ViewedKind.entries) MediaLimit(session, cache, kind, television, expired)
                        }
                    }
                }
                SettingsTopic.Theme -> {
                    ThemeSettings(session, prefs, expired, standalone = !television) { editing = it }
                    CodecBadgeSetting(television)
                }
                SettingsTopic.Start -> if (!television) PhoneNavigationSettings(prefs, library.downloads != null) else {
                    val start by prefs.startScreen.collectAsState()
                    Heading(language[InterfaceLabel.Start])
                    Choices(StartScreen.entries, start, { it.title }, prefs::setStartScreen)
                    if (start == StartScreen.Automatic) Text("Open Home.", color = muted)
                    if (start == StartScreen.Player) Text("Open the saved queue paused, or Library when empty.", color = muted)
                }
                SettingsTopic.Layout -> {
                    Heading(language[InterfaceLabel.Layout])
                    Key("Edit " + layoutTarget.title) { editGrid(layoutTarget) }
                    CodecBadgeSetting(television)
                }
                SettingsTopic.Mini -> if (!television) {
                    PhoneSettingTitle(language[InterfaceLabel.Mini])
                    PhoneMiniSettings(prefs)
                } else {
                    var open by remember { mutableStateOf(false) }
                    Key(if (open) language[InterfaceLabel.Close] + " · " + language[InterfaceLabel.Mini] else language[InterfaceLabel.Mini], open) { open = !open }
                    if (open) {
                        val layout by prefs.mini.collectAsState()
                        Text("For this listener on this device", color = muted)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Cover art", Modifier.weight(1f))
                            ListeningSwitch(layout.artwork, { prefs.setMini(layout.copy(artwork = it)) },
                                Modifier.semantics { contentDescription = "Cover art" })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Track progress", Modifier.weight(1f))
                            ListeningSwitch(layout.progress, { prefs.setMini(layout.copy(progress = it)) },
                                Modifier.semantics { contentDescription = "Track progress" })
                        }
                        Text("Second line")
                        Choices(MiniText.entries, layout.secondary, { it.title }) { prefs.setMini(layout.copy(secondary = it)) }
                        Text("Before Play/Pause")
                        Choices(MiniButton.entries, layout.before, { it.title }) { prefs.setMini(layout.placing(true, it)) }
                        Text("After Play/Pause")
                        Choices(MiniButton.entries, layout.after, { it.title }) { prefs.setMini(layout.placing(false, it)) }
                        Key("Reset mini-player") { prefs.setMini(MiniLayout()) }
                    }
                }
                SettingsTopic.Speed -> {
                    if (television) {
                        Heading(language[InterfaceLabel.Speed])
                        Choices(prefs.speeds, speed, ::speedLabel, library::setSpeed)
                    } else {
                        PhoneSettingTitle(language[InterfaceLabel.PlaybackOptions])
                        StoragePanel {
                            Text(language[InterfaceLabel.Speed])
                            PhoneChoice(language[InterfaceLabel.Speed], prefs.speeds, speed, ::speedLabel, library::setSpeed)
                        }
                    }
                }
                SettingsTopic.ButtonStyle -> {
                    PhoneSettingTitle(language[InterfaceLabel.ButtonStyle])
                    PhoneInterfaceSettings(prefs)
                    CodecBadgeSetting(false)
                }
                SettingsTopic.Car -> if (!television) {
                    PhoneCarSettings(prefs, library.downloads != null)
                }
                SettingsTopic.PlayQueue -> {
                    val hint = language[InterfaceLabel.AutoplayExplanation]
                    if (television) Heading(language[InterfaceLabel.PlayQueue])
                    AutoplaySetting(library, hint)
                }
                SettingsTopic.Fades -> FadeControls(library, standalone = !television)
                SettingsTopic.Gain -> GainControls(library, television) { audioDsp = true }
                SettingsTopic.Equalizer -> EqualizerControls(library, television) { audioDsp = true }
                SettingsTopic.History -> library.offlineHistory?.let { HistorySettings(it) }
                SettingsTopic.Quality -> {
                    if (television) Heading(language[InterfaceLabel.Quality]) else PhoneSettingTitle(language[InterfaceLabel.Quality])
                    Text("Direct play keeps the original file. Turn on transcoding to reduce data use for new streams.", color = muted)
                    QualityProfile(language[InterfaceLabel.Wifi], profiles.wifi, television) { prefs.set(false, it) }
                    QualityProfile(if (television) language[InterfaceLabel.Networks] else language[InterfaceLabel.Mobile],
                        profiles.cellular, television, extra = {
                            val enabled by prefs.bufferOnCellular.collectAsState()
                            HorizontalDivider(color = muted.copy(alpha = 0.25f))
                            DownloadToggle(language[InterfaceLabel.CellularBuffer], enabled, change = prefs::setBufferOnCellular)
                            Text(language[InterfaceLabel.CellularBufferHint], style = MaterialTheme.typography.bodySmall, color = muted)
                        }) { prefs.set(true, it) }
                    StreamingStatus(session, offline || session.offlineOnly, television, expired)
                    Text("Download quality is set separately.", color = muted)
                }
            }
        }
        if (tvDspSearchMatch) {
            val dsp by prefs.dsp.collectAsState()
            val usb by library.usbDacState.collectAsState()
            Key("Audio DSP & Output · ${audioDspSummaryValue(dsp, usb)}") { audioDsp = true }
        }
    }
}

@Composable
private fun <T> SettingChoice(television: Boolean, title: String, options: List<T>, current: T, label: (T) -> String, apply: (T) -> Unit) {
    if (television) Choices(options, current, label, apply)
    else PhoneChoice(title, options, current, label, apply)
}

@Composable
internal fun QualityProfile(title: String, quality: StreamQuality, television: Boolean,
                            extra: (@Composable () -> Unit)? = null, apply: (StreamQuality) -> Unit) {
    if (!television) {
        val language = LocalLanguage.current.active
        var previous by remember(title) { mutableStateOf(Codec.MP3) }
        val transcode = quality.codec != Codec.Original
        StoragePanel {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .semantics { contentDescription = language[InterfaceLabel.TranscodeAudio] + " " + title }
                .toggleable(transcode, role = Role.Switch) { enabled ->
                    if (!enabled) previous = quality.codec
                    apply(quality.copy(codec = if (enabled) previous else Codec.Original))
                }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(title, color = lettering, style = androidx.compose.material3.MaterialTheme.typography.titleMedium)
                    Text(language[if (transcode) InterfaceLabel.TranscodeAudio else InterfaceLabel.DirectPlayback], color = muted)
                }
                ListeningSwitch(transcode, onCheckedChange = null)
            }
            if (transcode) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(language[InterfaceLabel.AudioFormat], color = muted)
                    PhoneChoice(title + " · " + language[InterfaceLabel.AudioFormat], listOf(Codec.MP3, Codec.Opus), quality.codec, { it.name }) {
                        apply(quality.copy(codec = it))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(language[InterfaceLabel.AudioBitrate], color = muted)
                    PhoneChoice(title + " · " + language[InterfaceLabel.AudioBitrate], StreamQuality.rates, quality.kbps, { "$it kbps" }) {
                        apply(quality.copy(kbps = it))
                    }
                }
            }
            extra?.invoke()
        }
        return
    }
    Text(title)
    SettingChoice(television, title, Codec.entries, quality.codec, { it.name }) { apply(quality.copy(codec = it)) }
    if (quality.codec != Codec.Original) {
        Text("Bitrate · ${quality.kbps} kbps", color = muted)
        SettingChoice(television, "$title bitrate", StreamQuality.rates, quality.kbps, { it.toString() }) { apply(quality.copy(kbps = it)) }
    }
}

@Composable
private fun MediaLimit(session: DroppedNeedle.Session, cache: ViewedMedia, kind: ViewedKind, television: Boolean, expired: () -> Unit) {
    val scope = rememberCoroutineScope()
    var current by remember(cache, kind) { mutableStateOf<ViewedUsage?>(null) }
    var confirm by remember(cache, kind) { mutableStateOf<Int?>(null) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(cache, kind) { current = cache.usage(kind) }
    val usage = current
    if (usage == null) {
        Text(kind.name + "…", color = muted)
        return
    }
    fun apply(limit: Int, clear: Boolean) {
        if (busy) return
        busy = true
        confirm = null
        scope.launch {
            failed = false
            try { cache.configure(kind, limit, clear) }
            catch (_: java.io.IOException) { failed = true }
            current = cache.usage(kind)
            busy = false
        }
    }
    if (!television) {
        val art = kind == ViewedKind.Artwork
        val label = kind.name + " cache limit"
        Heading(if (art) "Cover artwork" else kind.name)
        StoragePanel {
            Text(label, color = lettering)
            if (busy) Text("Updating…", color = muted)
            else PhoneChoice(label, kind.limits, usage.limitMiB, { if (it == 0) "Off" else "$it MiB" }) {
                if (it < usage.limitMiB && usage.bytes > it * 1048576L) confirm = it else apply(it, false)
            }
            Text(usage.count.toString() + (if (art) " covers" else " lyrics") + " · " + storageSize(usage.bytes) +
                (if (art) ". Covers you’ve viewed are available offline." else ""), color = muted)
            if (art && !busy && confirm == null && usage.limitMiB > 0 && !session.offlineOnly) {
                ArtistArtworkSync(session, cache, expired) { scope.launch { current = cache.usage(kind) } }
            }
            androidx.compose.material3.TextButton(enabled = !busy && (usage.count > 0 || failed),
                onClick = { confirm = usage.limitMiB }) { Text("Clear " + kind.name.lowercase() + " cache") }
            if (failed) Text("Couldn’t update the cache. Try again.")
        }
        confirm?.let { limit ->
            val clear = limit == 0 || limit == usage.limitMiB
            AlertDialog(onDismissRequest = { confirm = null },
                title = { Text(when {
                    limit == 0 -> "Turn off caching and clear cached " + kind.name.lowercase() + "?"
                    clear -> "Clear cached " + kind.name.lowercase() + "?"
                    else -> "Reduce the cache to $limit MiB?"
                }) },
                text = { Text("Cached files may be removed. Downloads stay on this device.") },
                confirmButton = { Key(if (clear) "Clear" else "Reduce") { apply(limit, clear) } },
                dismissButton = { Key("Cancel") { confirm = null } })
        }
        return
    }
    Heading(kind.name)
    Text("${usage.count} cached · " + android.text.format.Formatter.formatFileSize(
        androidx.compose.ui.platform.LocalContext.current, usage.bytes), color = muted)
    SettingChoice(television, kind.name, kind.limits, usage.limitMiB, { if (it == 0) "Off" else "$it MB" }) {
        if (it == 0 && usage.count > 0) confirm = 0 else apply(it, false)
    }
    val pending = confirm
    if (pending != null) {
        Text(if (pending == 0) "Turn off caching and clear cached ${kind.name.lowercase()}?" else "Clear cached ${kind.name.lowercase()}?")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key(LocalLanguage.current.active[InterfaceLabel.Cancel]) { confirm = null }
            Key(LocalLanguage.current.active[InterfaceLabel.Clear]) { apply(pending, true) }
        }
    } else if (usage.count > 0 || failed) {
        Key("Clear cached ${kind.name.lowercase()}") { confirm = usage.limitMiB }
    }
    if (failed) Text("Couldn’t clear every file. Try again.")
}

@Composable
private fun <T> Choices(options: List<T>, value: T, label: (T) -> String, apply: (T) -> Unit) {
    Row(Modifier.ownHorizontalDrag().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (option in options) Key(label(option), option == value) { apply(option) }
    }
}

internal fun speedLabel(rate: Float) = rate.toString().removeSuffix(".0") + "×"

@Composable
internal fun PlaybackSpeed(library: LibraryPlayer, phoneMenu: Boolean = false) {
    // Network receivers play at their own speed. Leave local preferences in Settings.
    if (library.speakers?.state?.collectAsState()?.value?.destination != null) return
    val speed by library.preferences.speed.collectAsState()
    var open by remember(library) { mutableStateOf(false) }
    MenuAction(!phoneMenu, R.drawable.oh_gauge, LocalLanguage.current.active[InterfaceLabel.Speed] + " · " + speedLabel(speed), speed != 1f) { open = true }
    if (!open) return
    val initial = remember { speed.takeIf { it in library.preferences.speeds } ?: 1f }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = { open = false },
        title = { Text(LocalLanguage.current.active[InterfaceLabel.Speed]) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).selectableGroup(),
                horizontalAlignment = Alignment.CenterHorizontally) {
                for (rate in library.preferences.speeds) {
                    val label = speedLabel(rate) + if (rate == 1f) " · Normal" else ""
                    val target = if (rate == initial) Modifier.focusRequester(focus) else Modifier
                    fun choose() {
                        library.setSpeed(rate)
                        open = false
                    }
                    if (phoneMenu) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(rate == speed, role = Role.RadioButton, onClick = ::choose),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f), color = lettering)
                            RadioButton(selected = rate == speed, onClick = null)
                        }
                    } else Box(target) {
                        Key((if (rate == speed) "✓  " else "") + label, rate == speed, click = ::choose)
                    }
                }
            }
            if (!phoneMenu) LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
        },
        confirmButton = {
            val cancel = LocalLanguage.current.active[InterfaceLabel.Cancel]
            if (phoneMenu) TextButton({ open = false }) { Text(cancel) }
            else Key(cancel) { open = false }
        }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SleepPanel(library: LibraryPlayer, television: Boolean, close: () -> Unit) {
    if (!television) {
        val language = LocalLanguage.current.active
        ModalBottomSheet(
            onDismissRequest = close,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = panel,
            contentColor = lettering,
            dragHandle = {
                BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = muted)
            }
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp).padding(bottom = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Heading(language[InterfaceLabel.Timer]) }
                    AlbumIcon(language[InterfaceLabel.Close], R.drawable.oh_x, raised = false, click = close)
                }
                val status by library.sleep.label.collectAsState()
                PhoneTimerControls(status, cancel = { library.sleep.cancel(); close() }) { duration ->
                    library.sleep.start(duration.count, duration.minutes, duration.minutes && duration.finish)
                    close()
                }
            }
        }
        return
    }
    BackHandler(onBack = close)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.widthIn(max = 540.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Key(LocalLanguage.current.active[InterfaceLabel.Back], click = close)
            TelevisionTimerControls(library, close)
        }
    }
}

@Composable
internal fun PhoneTimerControls(status: String?, cancel: () -> Unit, start: (SleepDraft) -> Unit) {
    val language = LocalLanguage.current.active
    var draft by remember { mutableStateOf(SleepDraft()) }
    fun duration(n: Int) = language[when {
        draft.minutes -> InterfaceLabel.TimerLength
        n == 1 -> InterfaceLabel.QueueOneTrack
        else -> InterfaceLabel.QueueManyTracks
    }].replace("{n}", n.toString())

    if (status != null) {
        Row(Modifier.fillMaxWidth().phonePanel(phoneRaised, RoundedCornerShape(12.dp)).padding(start = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.oh_timer), null, Modifier.size(20.dp), tint = lime)
            Text(status, Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
            TextButton(cancel, Modifier.widthIn(max = 148.dp)) { Text(language[InterfaceLabel.TimerCancel]) }
        }
    }
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf(true, false).forEachIndexed { index, minutes ->
            SegmentedButton(
                selected = minutes == draft.minutes,
                onClick = { draft = draft.copy(minutes = minutes) },
                modifier = Modifier.heightIn(min = 48.dp),
                shape = SegmentedButtonDefaults.itemShape(index, 2), colors = phoneSegmentColors(),
                label = { Text(language[if (minutes) InterfaceLabel.TimerMinutes else InterfaceLabel.NavTracks]) }
            )
        }
    }
    val count = draft.count
    val readout = duration(count)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ draft = draft.selecting(count - 1) }, enabled = count > 1) {
                Icon(painterResource(R.drawable.oh_minus), language[InterfaceLabel.TimerDecrease])
            }
            Text(readout, Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            IconButton({ draft = draft.selecting(count + 1) }, enabled = count < draft.limit) {
                Icon(painterResource(R.drawable.oh_plus), language[InterfaceLabel.TimerIncrease])
            }
        }
        Slider(
            value = count.toFloat(), onValueChange = { draft = draft.selecting(it.roundToInt()) },
            valueRange = 1f..draft.limit.toFloat(),
            modifier = Modifier.ownHorizontalDrag().semantics {
                contentDescription = language[InterfaceLabel.Timer]
                stateDescription = readout
            }
        )
        // Equal columns keep every shortcut visible, even at the narrowest phone width.
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            val options = if (draft.minutes) listOf(15, 30, 45, 60, 90) else listOf(1, 2, 3, 5, 10)
            for (value in options) {
                val selected = value == count
                Box(Modifier.weight(1f).heightIn(min = 48.dp)
                    .selectable(selected, role = Role.RadioButton) { draft = draft.selecting(value) },
                    contentAlignment = Alignment.Center) {
                    Text(value.toString(), Modifier.clearAndSetSemantics { contentDescription = duration(value) },
                        color = if (selected) lime else muted, style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                    if (selected) HorizontalDivider(Modifier.align(Alignment.BottomCenter).width(24.dp),
                        color = lime, thickness = 3.dp)
                }
            }
        }
    }
    if (draft.minutes) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(draft.finish, role = Role.Checkbox) { draft = draft.copy(finish = it) },
            verticalAlignment = Alignment.CenterVertically) {
            Text(language[InterfaceLabel.TimerFinish], Modifier.weight(1f), color = lettering)
            DraftCheck(draft.finish, null)
        }
    }
    PrimaryButton({ start(draft) }, Modifier.fillMaxWidth()) {
        Text(language[if (status == null) InterfaceLabel.TimerStart else InterfaceLabel.TimerReplace])
    }
}

@Composable
private fun TelevisionTimerControls(library: LibraryPlayer, applied: () -> Unit) {
    val sleep = library.sleep
    val status by sleep.label.collectAsState()
    var draft by remember { mutableStateOf(SleepDraft()) }
    val minutes = draft.minutes
    val count = draft.count
    val unit = if (minutes) "min" else if (count == 1) "track" else "tracks"
    Heading(LocalLanguage.current.active[InterfaceLabel.Timer])
    status?.let {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(it, Modifier.weight(1f), color = lime)
            Key("Cancel timer") { sleep.cancel(); applied() }
        }
    }
    Choices(listOf(true, false), minutes, { if (it) "Minutes" else "Tracks" }) {
        draft = draft.copy(minutes = it)
    }
    Choices(if (minutes) listOf(15, 30, 45, 60, 90) else listOf(1, 2, 3, 5, 10),
        count, { it.toString() }) { draft = draft.selecting(it) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Key("−") { draft = draft.selecting(count - 1) }
        Text("$count $unit", color = lime)
        Key("+") { draft = draft.selecting(count + 1) }
    }
    if (minutes) Key("Finish last track · " + if (draft.finish) "On" else "Off", draft.finish) {
        draft = draft.copy(finish = !draft.finish)
    }
    Key(if (status == null) "Start timer" else "Replace timer") { sleep.start(count, minutes, minutes && draft.finish); applied() }
}

@Composable
internal fun SongFadeControls(library: LibraryPlayer, id: String, television: Boolean) {
    if (!library.preferences.hasListener || id.isBlank() || id.length > 256) return
    val language = LocalLanguage.current.active
    val profile by library.preferences.fades.collectAsState()
    val mode = SongTransition.mode(profile.songs[id])
    val pair = profile.resolve(id)
    val title = language[InterfaceLabel.SongFades]
    fun name(value: SongTransition) = language[when (value) {
        SongTransition.Inherit -> InterfaceLabel.UsePlaybackSettings
        SongTransition.Off -> InterfaceLabel.NoFades
        SongTransition.Custom -> InterfaceLabel.ChooseFadeTimes
    }]
    if (television) {
        var expanded by remember(id) { mutableStateOf(false) }
        Key("$title · ${name(mode)}", expanded) { expanded = !expanded }
        if (!expanded) return
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!television) Text(title, color = lettering)
        SettingChoice(television, title, SongTransition.entries, mode, ::name) {
            if (it != mode) library.setFades(id, it.rule(pair))
        }
        if (mode != SongTransition.Inherit) Text(language[InterfaceLabel.SongFadeHint], color = muted)
        if (mode == SongTransition.Custom) {
            val input = language[InterfaceLabel.FadeIn]
            val output = language[InterfaceLabel.FadeOut]
            Text(input)
            SettingChoice(television, input, TrackFades.durations, pair.input, language::fadeDuration) {
                library.setFades(id, pair.copy(input = it))
            }
            Text(output)
            SettingChoice(television, output, TrackFades.durations, pair.output, language::fadeDuration) {
                library.setFades(id, pair.copy(output = it))
            }
        }
    }
}

private fun AppLanguage.fadeDuration(ms: Int) = when (ms) {
    0 -> this[InterfaceLabel.MotionOff]
    500 -> "0.5 s"
    else -> "${ms / 1000} s"
}

@Composable
internal fun FadeControls(library: LibraryPlayer, standalone: Boolean) {
    val language = LocalLanguage.current.active
    val profile by library.preferences.fades.collectAsState()
    val smart by library.preferences.smartFade.collectAsState()
    val pair = profile.defaults
    var expanded by remember { mutableStateOf(false) }
    fun duration(ms: Int) = language.fadeDuration(ms)
    val title = language[InterfaceLabel.Fades]
    val summary = if (smart > 0) language[InterfaceLabel.SmartFades] + " · " + duration(smart) else if (!pair.enabled) duration(0)
        else "${language[InterfaceLabel.FadeIn]} ${duration(pair.input)} · ${language[InterfaceLabel.FadeOut]} ${duration(pair.output)}"
    if (standalone) {
        PhoneSettingTitle(title)
        val shape = androidx.compose.foundation.shape.RoundedCornerShape(14.dp)
        Column(Modifier.fillMaxWidth().phonePanel(panel, shape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(language[InterfaceLabel.SmartFades], Modifier.weight(1f))
                ListeningSwitch(smart > 0, { library.setSmartFade(if (it) library.preferences.preferredSmartFade else 0) },
                    Modifier.semantics { contentDescription = language[InterfaceLabel.SmartFades] })
            }
            Text(language[InterfaceLabel.SmartFadeGuide], color = muted)
            if (smart > 0) {
                Text(language[InterfaceLabel.SmartFadeMaximum])
                PhoneChoice(language[InterfaceLabel.SmartFadeMaximum], listOf(2000, 4000, 6000, 8000, 10000, 12000), smart,
                    ::duration, library::setSmartFade)
                Text(language[InterfaceLabel.FadeDataHint], color = muted)
            }
            androidx.compose.material3.HorizontalDivider(color = muted.copy(alpha = .4f))
            Text(if (smart > 0) language[InterfaceLabel.FadeFallback] else language[InterfaceLabel.FadeManual], color = lime)
            Text(language[InterfaceLabel.FadeManualGuide], color = muted)
            Text(language[InterfaceLabel.FadeIn])
            PhoneChoice(language[InterfaceLabel.FadeIn], TrackFades.durations, pair.input, ::duration) { library.setFades(null, TrackFades(it, pair.output)) }
            Text(language[InterfaceLabel.FadeOut])
            PhoneChoice(language[InterfaceLabel.FadeOut], TrackFades.durations, pair.output, ::duration) { library.setFades(null, TrackFades(pair.input, it)) }
        }
        return
    }
    Key(if (expanded) language[InterfaceLabel.FadeClose] else "$title · $summary", expanded) { expanded = !expanded }
    if (!expanded) return
    Text(language[InterfaceLabel.FadeLimitTV])
    Choices(listOf(0, 2000, 4000, 6000, 8000, 10000, 12000), smart, ::duration, library::setSmartFade)
    Text(language[InterfaceLabel.SmartFadeGuide], color = muted)
    if (smart > 0) Text(language[InterfaceLabel.FadeDataHint], color = muted)
    Text(language[InterfaceLabel.FadeManualGuide], color = muted)
    Text(language[InterfaceLabel.FadeIn])
    Choices(TrackFades.durations, pair.input, ::duration) { library.setFades(null, TrackFades(it, pair.output)) }
    Text(language[InterfaceLabel.FadeOut])
    Choices(TrackFades.durations, pair.output, ::duration) { library.setFades(null, TrackFades(pair.input, it)) }
}

@Composable
private fun GainControls(library: LibraryPlayer, television: Boolean, openAudioDsp: () -> Unit) {
    val eq by library.preferences.equalizer.collectAsState()
    val dsp by library.preferences.dsp.collectAsState()
    val usb by library.usbDacState.collectAsState()
    val sound = eq.curve
    val title = LocalLanguage.current.active[InterfaceLabel.Gain]
    if (television) Heading(title) else PhoneSettingTitle(title)
    Text("Balance track volume or preserve differences within an album.", color = muted)
    SettingChoice(television, title, ReplayGain.entries, sound.gain, { it.name }, library::setReplayGain)
    if (!television && sound.gain == ReplayGain.Track) {
        val measure by library.preferences.measureMissing.collectAsState()
        val label = LocalLanguage.current.active[InterfaceLabel.MeasureMissingLoudness]
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(label, color = lettering)
                Text(LocalLanguage.current.active[InterfaceLabel.MeasureMissingLoudnessHint], color = muted,
                    style = MaterialTheme.typography.bodySmall)
            }
            ListeningSwitch(measure, library::setMeasureMissing, Modifier.semantics { contentDescription = label })
        }
    }
    if (television) {
        Key("Audio DSP & Output · ${audioDspSummaryValue(dsp, usb)}") { openAudioDsp() }
    } else {
        Spacer(Modifier.height(6.dp))
        SecondaryButton(onClick = openAudioDsp, modifier = Modifier.fillMaxWidth()) {
            Text("Audio DSP & Output · ${audioDspSummaryValue(dsp, usb)}")
        }
    }
}

@Composable
internal fun EqualizerControls(library: LibraryPlayer, television: Boolean, openAudioDsp: () -> Unit = {}) {
    val eq by library.preferences.equalizer.collectAsState()
    val dsp by library.preferences.dsp.collectAsState()
    val usb by library.usbDacState.collectAsState()
    val language = LocalLanguage.current.active
    if (!television) {
        PhoneSettingTitle(language[InterfaceLabel.SignalEqualizer])
    }
    val sound = eq.curve
    val presets = SoundSettings.presets
    if (library.preferences.hasListener) {
        Heading(if (television) language[InterfaceLabel.Preset] else "Music preset")
        Text("Start here for a quick change to the sound. This preset follows you across outputs.", color = muted,
            style = MaterialTheme.typography.bodySmall)
        SettingChoice(television, language[InterfaceLabel.Preset], listOf("Off") + presets.keys, eq.music ?: "Off", { it }) {
            library.setMusicPreset(it.takeUnless { value -> value == "Off" })
        }
    }
    if (!television) {
        HorizontalDivider(color = muted.copy(alpha = .25f))
        OutputProfiles(library)
        if (usb.bitPerfectActive) Text("USB bit-perfect playback bypasses local EQ and audio effects.", color = muted)
        HorizontalDivider(color = muted.copy(alpha = .25f))
        if (library.preferences.hasListener) {
            if (eq.headphone == null) PeakProfile(library)
            else Text("This correction replaces your manual parametric profile only on this output. Remove it to restore the manual profile.",
                style = MaterialTheme.typography.bodySmall, color = muted)
        }
        return
    }
    Heading(language[InterfaceLabel.SignalEqualizer])
    val device = eq.output
    if (device != null) {
        Text("Last detected · " + device.name, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        if (device.format.isNotEmpty()) Text(device.format, color = muted)
        Key(if (eq.assigned) "Separate EQ on" else "Use separate EQ", eq.assigned) {
            library.setOutputProfile(device.key, !eq.assigned)
        }
    }
    Text(if (eq.assigned) "Changes apply to this output." else "Editing the default for outputs without their own EQ.", color = muted)
    Key(if (sound.enabled) "Output EQ on" else "Output EQ off", sound.enabled) {
        library.setOutputCurve(eq, sound.copy(enabled = !sound.enabled))
    }
    if (!sound.enabled) {
        Key("Audio DSP & Output · " + audioDspSummaryValue(dsp, usb)) { openAudioDsp() }
        return
    }
    if (eq.music != null) Text("Both curves are combined with headroom for boosts.", color = muted)
    val selected = presets.entries.firstOrNull { it.value == sound.levels }?.key ?: "Custom"
    Text(selected, color = lime)
    SettingChoice(television, "Output preset", presets.keys.toList(), selected, { it }) {
        library.setOutputCurve(eq, sound.copy(levels = presets.getValue(it)))
    }
    var editing by remember { mutableStateOf(false) }
    Key(if (editing) "Hide bands" else "Adjust bands", editing) { editing = !editing }
    if (editing) SoundSettings.bands.forEachIndexed { index, hz ->
        val level = sound.levels[index]
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("$hz Hz", Modifier.weight(1f))
            Key("−") { library.setOutputCurve(eq, sound.adjust(index, -1)) }
            Text("$level dB", color = lime, modifier = Modifier.width(64.dp))
            Key("+") { library.setOutputCurve(eq, sound.adjust(index, 1)) }
        }
    }
}

private fun routeNetworkLabel(network: ServerRouteNetwork): String = when (network.transport) {
    ServerRouteNetwork.Transport.Wifi -> network.ssid?.let { "Wi-Fi · $it" } ?: "Wi-Fi"
    ServerRouteNetwork.Transport.Ethernet -> "Ethernet"
    ServerRouteNetwork.Transport.Cellular -> "Cellular"
    ServerRouteNetwork.Transport.Offline -> "Offline"
    ServerRouteNetwork.Transport.Other -> "Other network"
    ServerRouteNetwork.Transport.Unknown -> "Unknown"
}

@Composable
private fun RouteFactRow(label: String, value: String, highlight: Boolean = false, monospace: Boolean = false) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label, color = muted)
        Text(
            value,
            Modifier.weight(1f),
            color = if (highlight) lime else lettering,
            fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            style = if (monospace) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End
        )
    }
}

@Composable
private fun RouteSectionPanel(television: Boolean, content: @Composable ColumnScope.() -> Unit) {
    if (!television) {
        StoragePanel(content = content)
    } else {
        Column(
            Modifier.fillMaxWidth().phonePanel(panel, RoundedCornerShape(14.dp))
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content
        )
    }
}

@Composable
internal fun ServerConnectionSettings(
    session: DroppedNeedle.Session,
    offline: Boolean,
    television: Boolean,
    close: () -> Unit
) {
    val context = LocalContext.current
    val vault = remember(context) { DeviceVault(context.applicationContext) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val language = LocalLanguage.current.active

    val routeState by session.routeStateFlow.collectAsState()
    val initialConfig = remember(session) { session.routeConfig }
    var lanDraft by remember(session) { mutableStateOf(initialConfig.lanURL.orEmpty()) }
    var allowLocalHTTP by remember(session) { mutableStateOf(initialConfig.allowLocalHTTP) }
    var ssidsDraft by remember(session) { mutableStateOf(initialConfig.lanSSIDs.joinToString(", ")) }
    var mode by remember(session) { mutableStateOf(initialConfig.mode) }
    var bypassProxyOnLAN by remember(session) { mutableStateOf(initialConfig.bypassProxyOnLAN) }
    var attachProxyOnWAN by remember(session) { mutableStateOf(initialConfig.attachProxyOnWAN) }

    var testing by remember(session) { mutableStateOf(false) }
    var saving by remember(session) { mutableStateOf(false) }
    var probeResult by remember(session) { mutableStateOf<ServerRouteProbeResult?>(null) }
    var errorMessage by remember(session) { mutableStateOf<String?>(null) }
    var savedNote by remember(session) { mutableStateOf<String?>(null) }
    var confirmClear by remember(session) { mutableStateOf(false) }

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

    fun runProbe() {
        if (testing || offline) return
        testing = true
        scope.launch {
            try {
                probeResult = session.testRouteConnection()
            } catch (e: CancellationException) {
                throw e
            } finally {
                testing = false
            }
        }
    }

    fun applyImmediatePolicy() {
        val next = session.routeConfig.copy(
            mode = mode,
            bypassProxyOnLAN = bypassProxyOnLAN,
            attachProxyOnWAN = attachProxyOnWAN
        )
        scope.launch {
            try {
                withContext(Dispatchers.IO) { vault.saveRoute(next, session) }
                errorMessage = null
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorMessage = "Couldn’t save connection preferences."
            }
        }
    }

    fun saveDraft() {
        if (saving) return
        focus.clearFocus()
        errorMessage = null
        savedNote = null
        probeResult = null
        val trimmed = lanDraft.trim()
        val effectiveAllowHttp = session.allowsLocalHttp && allowLocalHTTP
        val savedNames = session.routeConfig.lanSSIDs
        // Preserve names containing commas when editing an unrelated LAN setting.
        val names = if (ssidsDraft == savedNames.joinToString(", ")) savedNames else ServerRouteConfig.parseSSIDs(ssidsDraft)
        if (ssidsDraft.isNotBlank() && names.isEmpty()) {
            errorMessage = "Enter a valid Wi-Fi name or clear the field to allow any network."
            return
        }
        val candidate = ServerRouteConfig(
            lanURL = trimmed.takeIf { it.isNotEmpty() },
            allowLocalHTTP = effectiveAllowHttp,
            mode = mode,
            lanSSIDs = names,
            bypassProxyOnLAN = bypassProxyOnLAN,
            attachProxyOnWAN = attachProxyOnWAN
        )
        val validated = try {
            candidate.validated()
        } catch (_: IllegalArgumentException) {
            errorMessage = if (!session.allowsLocalHttp) {
                "Enter an HTTPS address."
            } else if (allowLocalHTTP) {
                "Enter an HTTPS address, or an HTTP private IPv4 (10.x, 172.16–31.x, 192.168.x) or .local address."
            } else {
                "Enter an HTTPS address, or allow unencrypted HTTP on LAN for a local address."
            }
            return
        }
        saving = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { vault.saveRoute(validated, session) }
                val saved = session.routeConfig
                lanDraft = saved.lanURL.orEmpty()
                ssidsDraft = saved.lanSSIDs.joinToString(", ")
                savedNote = if (saved.lanURL == null) {
                    "LAN URL cleared."
                } else {
                    "Saved LAN settings. Offline library and queues stay unchanged."
                }
                if (saved.lanURL != null && !offline) {
                    runProbe()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorMessage = "Couldn’t save LAN settings."
            } finally {
                saving = false
            }
        }
    }

    fun clearLANURL() {
        confirmClear = false
        lanDraft = ""
        allowLocalHTTP = false
        ssidsDraft = ""
        mode = ServerRouteMode.Auto
        probeResult = null
        errorMessage = null
        val next = ServerRouteConfig(
            lanURL = null,
            allowLocalHTTP = false,
            mode = ServerRouteMode.Auto,
            lanSSIDs = emptyList(),
            bypassProxyOnLAN = bypassProxyOnLAN,
            attachProxyOnWAN = attachProxyOnWAN
        )
        scope.launch {
            try {
                withContext(Dispatchers.IO) { vault.saveRoute(next, session) }
                savedNote = "LAN URL removed."
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                errorMessage = "Couldn’t remove LAN URL."
            }
        }
    }

    BackHandler(enabled = !confirmClear) { close() }

    Column(
        Modifier.fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp + LocalDockInset.current),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        if (!television) {
            SettingsHeader(language[InterfaceLabel.Settings], close)
            PhoneSettingTitle("Server connection")
        } else {
            Key(language[InterfaceLabel.Back], click = close)
            Heading("Server connection")
        }

        RouteSectionPanel(television) {
            Text("Active route", color = lime, style = MaterialTheme.typography.titleMedium)
            RouteFactRow(
                label = "Status",
                value = routeState.badgeTitle,
                highlight = routeState.activeRoute == ServerRouteKind.LAN
            )
            RouteFactRow("Active URL", routeState.activeAddress, monospace = true)
            RouteFactRow("Primary (WAN)", routeState.remoteAddress, monospace = true)
            RouteFactRow("Network", if (offline) "Offline mode" else routeNetworkLabel(routeState.network))
            if (session.hasProxyCredentials) {
                RouteFactRow(
                    "Proxy headers",
                    if (routeState.usingProxyHeaders) "Attached" else "Bypassed"
                )
            }
            if (routeState.fallbackActive) {
                Text(
                    "Local (LAN) URL was unreachable; using Remote (WAN) URL.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }
            val currentProbe = probeResult
            if (currentProbe != null) {
                val prefix = if (currentProbe.reachable) "Verified" else "Unreachable"
                val code = currentProbe.statusCode?.let { " (HTTP $it)" }.orEmpty()
                val detail = currentProbe.errorMessage?.let { " · $it" }.orEmpty()
                Text(
                    "$prefix ${currentProbe.route.label}$code$detail",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (currentProbe.reachable) lime else warning
                )
            } else if (!routeState.lastError.isNullOrBlank()) {
                Text(
                    routeState.lastError.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }
            if (television) {
                Key(if (testing) "Testing…" else "Test connection") {
                    if (!testing && !offline) runProbe()
                }
            } else {
                SecondaryButton(
                    onClick = ::runProbe,
                    enabled = !testing && !offline
                ) {
                    Text(if (testing) "Testing…" else "Test connection")
                }
            }
        }

        RouteSectionPanel(television) {
            Text("Switching & proxy", color = lime, style = MaterialTheme.typography.titleMedium)
            Text("Route mode", color = lettering)
            if (!television) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    ServerRouteMode.entries.forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = mode == option,
                            onClick = {
                                if (mode != option) {
                                    mode = option
                                    applyImmediatePolicy()
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index, ServerRouteMode.entries.size),
                            colors = phoneSegmentColors(),
                            icon = {},
                            label = { Text(option.label) }
                        )
                    }
                }
            } else {
                Choices(ServerRouteMode.entries, mode, { it.label }) { option ->
                    if (mode != option) {
                        mode = option
                        applyImmediatePolicy()
                    }
                }
            }
            Text(
                "Use Local (LAN) on Wi-Fi or wired networks when reachable, and fall back immediately to Remote (WAN) on cellular or timeout.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            HorizontalDivider(color = muted.copy(alpha = .35f))

            if (!television) {
                DownloadToggle("Bypass proxy headers on LAN", bypassProxyOnLAN) {
                    bypassProxyOnLAN = it
                    applyImmediatePolicy()
                }
            } else {
                Key("Bypass proxy headers on LAN · " + if (bypassProxyOnLAN) "On" else "Off", bypassProxyOnLAN) {
                    bypassProxyOnLAN = !bypassProxyOnLAN
                    applyImmediatePolicy()
                }
            }
            Text(
                "Skip Cloudflare Access service headers when routing over LAN.",
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )

            if (!television) {
                DownloadToggle("Attach proxy headers on WAN", attachProxyOnWAN) {
                    attachProxyOnWAN = it
                    applyImmediatePolicy()
                }
            } else {
                Key("Attach proxy headers on WAN · " + if (attachProxyOnWAN) "On" else "Off", attachProxyOnWAN) {
                    attachProxyOnWAN = !attachProxyOnWAN
                    applyImmediatePolicy()
                }
            }
            Text(
                if (session.hasProxyCredentials) {
                    "Send configured Cloudflare Access service headers on Remote (WAN) requests."
                } else {
                    "Applies when Cloudflare Access proxy credentials are configured at sign-in."
                },
                style = MaterialTheme.typography.bodySmall,
                color = muted
            )
        }

        RouteSectionPanel(television) {
            Text("Local (LAN) URL", color = lime, style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = lanDraft,
                onValueChange = {
                    lanDraft = it
                    errorMessage = null
                    savedNote = null
                },
                modifier = Modifier.fillMaxWidth().ownHorizontalDrag(),
                singleLine = true,
                label = { Text("Local (LAN) URL") },
                placeholder = { Text("https://music.local or http://192.168.1.50:8688") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                trailingIcon = if (lanDraft.isNotEmpty()) {
                    {
                        IconButton(onClick = { lanDraft = ""; errorMessage = null }) {
                            Icon(painterResource(R.drawable.oh_x), "Clear LAN URL")
                        }
                    }
                } else null
            )

            if (session.allowsLocalHttp) {
                if (!television) {
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(allowLocalHTTP, role = androidx.compose.ui.semantics.Role.Checkbox) {
                                allowLocalHTTP = it
                                errorMessage = null
                            },
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Allow unencrypted HTTP on LAN", Modifier.weight(1f), color = lettering)
                        DraftCheck(allowLocalHTTP, null)
                    }
                } else {
                    Key("Allow unencrypted HTTP on LAN · " + if (allowLocalHTTP) "On" else "Off", allowLocalHTTP) {
                        allowLocalHTTP = !allowLocalHTTP
                        errorMessage = null
                    }
                }
                Text(
                    "Use a private IPv4 address (10.x, 172.16–31.x, 192.168.x) or .local name. Proxy tokens are never sent over HTTP.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            } else {
                Text(
                    "HTTPS only in this distribution.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }

            if (routeState.network.ssid != null) {
                OutlinedTextField(
                    value = ssidsDraft,
                    onValueChange = {
                        ssidsDraft = it
                        errorMessage = null
                        savedNote = null
                    },
                    modifier = Modifier.fillMaxWidth().ownHorizontalDrag(),
                    singleLine = true,
                    label = { Text("LAN Wi-Fi names (optional)") },
                    placeholder = { Text("HomeWiFi, StudioWiFi") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
                )
                Text(
                    "Separate names with commas. Leave blank to check LAN on any Wi-Fi network.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            } else if (ssidsDraft.isNotBlank()) {
                Text("Restricted Wi-Fi networks", style = MaterialTheme.typography.titleSmall, color = lettering)
                Text(ssidsDraft, color = lettering)
                Text(
                    "Wi-Fi names are unavailable. Auto uses your remote server on Wi-Fi until a saved name can be matched.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
                val clearNames = {
                    ssidsDraft = ""
                    errorMessage = null
                    savedNote = null
                }
                if (television) Key("Allow any Wi-Fi network", click = clearNames)
                else SecondaryButton(onClick = clearNames, enabled = !saving) { Text("Allow any Wi-Fi network") }
            } else if (session.routeConfig.lanSSIDs.isNotEmpty()) {
                Text(
                    "Save LAN settings to allow automatic LAN checks on any Wi-Fi network.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }

            errorMessage?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = warning)
            } ?: savedNote?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = lime)
            }

            if (television) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Key(if (saving) "Saving…" else "Save LAN settings", true) { saveDraft() }
                    if (routeState.lanURL != null) {
                        Key("Remove LAN URL") { confirmClear = true }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryButton(
                        onClick = ::saveDraft,
                        enabled = !saving,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (saving) "Saving…" else "Save LAN settings")
                    }
                    if (routeState.lanURL != null) {
                        SecondaryButton(
                            onClick = { confirmClear = true },
                            enabled = !saving
                        ) {
                            Text("Remove LAN URL", color = warning)
                        }
                    }
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Remove Local (LAN) URL?") },
            text = { Text("The app will connect using only your primary Remote (WAN) URL. Downloads and queues stay intact.") },
            confirmButton = {
                TextButton(onClick = ::clearLANURL) { Text("Remove LAN URL", color = warning) }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
internal fun CodecBadgeSetting(television: Boolean) {
    val context = LocalContext.current
    val enabled by rememberShowCodecBadges()
    if (television) {
        Key("Show codec badges in grids · " + if (enabled) "On" else "Off", enabled) {
            setShowGridCodecBadges(context, !enabled)
        }
        return
    }
    StoragePanel {
        DownloadToggle("Show codec badges in grids", enabled) {
            setShowGridCodecBadges(context, it)
        }
        Text(
            "Display crisp audio format pills (such as FLAC, ALAC, or 24-bit) on album cards and detail headers.",
            style = MaterialTheme.typography.bodySmall,
            color = muted
        )
    }
}
