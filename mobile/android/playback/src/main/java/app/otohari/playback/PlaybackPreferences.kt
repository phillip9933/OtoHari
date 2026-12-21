package app.otohari.playback

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import app.otohari.core.SoundSettings
import app.otohari.core.FadeProfile
import app.otohari.core.TrackFades
import org.json.JSONObject
import app.otohari.core.ReplayGain
import app.otohari.core.StreamProfiles
import app.otohari.core.StreamQuality
import app.otohari.core.DownloadPolicy
import app.otohari.core.AheadProfile
import app.otohari.core.Visualizer
import app.otohari.core.RecordSpeed
import app.otohari.core.MiniLayout
import app.otohari.core.StartScreen
import app.otohari.core.PlayerGrid
import app.otohari.core.DeviceLayout
import app.otohari.core.LayoutTarget
import app.otohari.core.LayoutChoice
import app.otohari.core.LayoutShelf
import app.otohari.core.DeviceTheme
import app.otohari.core.ThemeCopy
import app.otohari.core.ThemeShelf
import app.otohari.core.InterfaceAppearance
import app.otohari.core.ArtworkScope
import app.otohari.core.CarLayout
import app.otohari.core.TimelineOptions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class PlaybackPreferences internal constructor(
    private val prefs: SharedPreferences,
    private val network: ConnectivityManager?,
    private val earlier: EarlierPlayback? = null,
    private val cellularDefault: Boolean = true
) {
    constructor(context: Context) : this(context.getSharedPreferences("playback", Context.MODE_PRIVATE),
        context.getSystemService(ConnectivityManager::class.java), EarlierPlayback(context.applicationContext),
        !context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_LEANBACK))

    init { earlier?.device(prefs) }

    private val interfaceKey = "interface.appearance"
    private val appearanceSettings = MutableStateFlow(InterfaceAppearance.restore(prefs.getString(interfaceKey, null)))
    val interfaceAppearance = appearanceSettings.asStateFlow()
    val needsInterfaceImport get() = !prefs.contains(interfaceKey)
    fun setInterface(value: InterfaceAppearance) {
        prefs.edit().putString(interfaceKey, value.encode()).apply()
        appearanceSettings.value = value
    }

    private val screen = MutableStateFlow(prefs.getBoolean("keepScreenOn", false))
    val keepScreenOn = screen.asStateFlow()

    fun setKeepScreenOn(enabled: Boolean) {
        screen.value = enabled
        prefs.edit().putBoolean("keepScreenOn", enabled).apply()
    }

    private val discMotion = MutableStateFlow(prefs.getBoolean("spinCD", true))
    val spinCD = discMotion.asStateFlow()

    fun setSpinCD(enabled: Boolean) {
        discMotion.value = enabled
        prefs.edit().putBoolean("spinCD", enabled).apply()
    }

    private val spin = MutableStateFlow(RecordSpeed.restore(prefs.getString("recordSpeed", null)))
    val recordSpeed = spin.asStateFlow()

    fun setRecordSpeed(value: RecordSpeed) {
        spin.value = value
        prefs.edit().putString("recordSpeed", value.key).apply()
    }

    private val visual = MutableStateFlow(Visualizer.restore(prefs.getString("visualizer", null)))
    val visualizer = visual.asStateFlow()

    val lastSignal get() = Visualizer.restore(prefs.getString("visualizerSignal", null))

    fun rememberSignal(style: Visualizer) {
        if (style.audioReactive) prefs.edit().putString("visualizerSignal", style.key).apply()
    }

    fun toggleSignal() {
        val current = visual.value
        val previous = Visualizer.restore(prefs.getString("visualizerArtwork", null))
        setVisualizer(if (current.audioReactive) previous.takeUnless { it.audioReactive } ?: Visualizer.None
            else current.signal(lastSignal))
    }

    fun setVisualizer(style: Visualizer) {
        val old = visual.value
        if (style.audioReactive && !old.audioReactive)
            prefs.edit().putString("visualizerArtwork", old.key).apply()
        rememberSignal(if (style.audioReactive) style else old)
        visual.value = style
        prefs.edit().putString("visualizer", style.key).apply()
    }

    private val level = MutableStateFlow(prefs.getInt("volumePercent", 100).coerceIn(0, 100))
    val volume = level.asStateFlow()

    internal fun updateVolume(value: Int) {
        if (value !in 0..100 || value == level.value) return
        level.value = value
        prefs.edit().putInt("volumePercent", value).apply()
    }

    internal companion object { val allowedSpeeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f) }
    val speeds = allowedSpeeds
    private val currentSpeed = MutableStateFlow(prefs.getFloat("speed", 1f).takeIf { it in speeds } ?: 1f)
    val speed = currentSpeed.asStateFlow()

    // A media controller can supply intermediate rates. Display them until
    // changed, but restore only rates supported by the picker on cold start.
    internal fun updateSpeed(value: Float) {
        if (currentSpeed.value == value) return
        currentSpeed.value = value
        if (value !in speeds) return
        prefs.edit().putFloat("speed", value).apply()
    }

    private val smart = MutableStateFlow(prefs.getInt("smartFadeMs", 0).takeIf { it in 2000..12000 }
        ?.let { SmartFadePlan.limit(it) } ?: 0)
    val smartFade = smart.asStateFlow()
    val preferredSmartFade get() = smart.value.takeIf { it > 0 }
        ?: SmartFadePlan.limit(prefs.all["smartFadeLimitMs"] as? Int ?: SmartFadePlan.DEFAULT_LIMIT_MS)

    internal fun setSmartFade(ms: Int) {
        require(ms == 0 || ms == SmartFadePlan.limit(ms))
        val previous = smart.value
        prefs.edit().putInt("smartFadeMs", ms).also {
            if (ms == 0 && previous > 0) it.putInt("smartFadeLimitMs", previous)
        }.apply()
        smart.value = ms
    }

    private val fadeState = MutableStateFlow(FadeProfile(TrackFades.restore(
        prefs.getInt("fadeIn", 0), prefs.getInt("fadeOut", 0))))
    val fades = fadeState.asStateFlow()

    internal fun setFades(id: String?, pair: TrackFades?) {
        if (id != null && (owner == null || id.isBlank() || id.length > 256)) return
        val next = fadeState.value.changing(id, pair)
        fadeState.value = next
        if (id == null) {
            prefs.edit().putInt("fadeIn", next.defaults.input).putInt("fadeOut", next.defaults.output).apply()
        } else {
            val key = owner ?: return
            val songs = JSONObject()
            next.songs.forEach { (song, value) ->
                val row = org.json.JSONArray()
                if (value.custom) row.put(value.input).put(value.output) else row.put(-1)
                songs.put(song, row)
            }
            prefs.edit().putString("$key.trackFades", songs.toString()).apply()
        }
    }

    private fun loadCurve(prefix: String) = SoundSettings(
        ReplayGain.entries.firstOrNull { it.name == prefs.getString("gain", null) } ?: ReplayGain.Off,
        prefs.getBoolean(prefix + "eq", false), List(10) { prefs.getInt(prefix + "level.$it", 0).coerceIn(-12, 12) })

    private val soundState = MutableStateFlow(Equalization(loadCurve("")))
    val equalizer = soundState.asStateFlow()

    internal fun output(device: AudioOutput) {
        val previous = soundState.value
        if (previous.output == device) return
        val prefix = "output.${device.key}."
        val curve = if (prefs.contains(prefix + "eq")) loadCurve(prefix) else null
        soundState.value = previous.route(device, curve)
    }

    private var earlierOwner: app.otohari.core.EarlierPlaybackOwner? = null
    fun earlierEqualizer() = earlier?.equalizer(earlierOwner, soundState.value.output)

    internal fun restoreCurve(curve: EarlierCurve) {
        val previous = soundState.value
        val next = previous.restore(curve)
        if (next == previous) return
        storeCurve(curve.outputKey?.let { "output.$it." }.orEmpty(), curve.settings)
        soundState.value = next
    }

    internal fun music(preset: String?) {
        val key = owner ?: return
        val next = soundState.value.listener(preset)
        prefs.edit().putString("$key.musicPreset", next.music).apply()
        soundState.value = next
    }

    internal fun replay(mode: ReplayGain) {
        prefs.edit().putString("gain", mode.name).apply()
        soundState.value = soundState.value.replay(mode)
    }

    internal fun assign(expected: String, enable: Boolean) {
        val next = soundState.value.assign(expected, enable)
        if (next == soundState.value) return
        storeCurve("output.$expected.", next.calibration)
        soundState.value = next
    }

    internal fun edit(expected: Equalization, settings: SoundSettings) {
        val next = soundState.value.edit(expected, settings)
        if (next == soundState.value) return
        storeCurve(if (next.assigned) "output.${next.output!!.key}." else "", next.curve)
        soundState.value = next
    }

    private fun storeCurve(prefix: String, value: SoundSettings?) {
        val edit = prefs.edit()
        if (value == null) {
            edit.remove(prefix + "eq")
            repeat(10) { edit.remove(prefix + "level.$it") }
        } else {
            edit.putBoolean(prefix + "eq", value.enabled)
            value.levels.forEachIndexed { i, level -> edit.putInt(prefix + "level.$i", level) }
        }
        edit.apply()
    }

    private val mobileBuffer = MutableStateFlow(false)
    val bufferOnCellular = mobileBuffer.asStateFlow()

    fun setBufferOnCellular(enabled: Boolean) {
        mobileBuffer.value = enabled
        val key = owner ?: return
        prefs.edit().putBoolean("$key.bufferOnCellular", enabled).apply()
    }

    // This affects only the playing stream. Upcoming tracks and downloads
    // have independent limits. A metered hotspot is not a cellular route.
    internal fun canBufferCurrentSong(): Boolean {
        val manager = network ?: return false
        if (forced.value) return false
        val path = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
        if (!path.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return path.unmetered
        return mobileBuffer.value &&
            manager.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_DISABLED
    }

    // Download policy must never inherit the current-song exception.
    private val NetworkCapabilities.unmetered get() =
        hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) && !hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)

    internal val unmetered get() = network?.let { it.getNetworkCapabilities(it.activeNetwork)?.unmetered } == true

    private val forced = MutableStateFlow(false)
    val offlineOnly = forced.asStateFlow()
    internal val online get() = !forced.value && network?.activeNetwork != null

    internal fun restoreMode(session: app.otohari.core.DroppedNeedle.Session) {
        session.offlineOnly = prefs.getBoolean("offline." + session.offlineScope, false)
        forced.value = session.offlineOnly
    }

    internal fun downloadPause(scope: String) = prefs.getLong("downloadPause.$scope", 0L)
    internal fun pauseDownloads(scope: String, until: Long) {
        val edit = prefs.edit()
        if (until > 0) edit.putLong("downloadPause.$scope", until) else edit.remove("downloadPause.$scope")
        edit.apply()
    }

    internal fun forgetMode(session: app.otohari.core.DroppedNeedle.Session) {
        prefs.edit().remove("offline." + session.offlineScope).apply()
    }

    internal fun setMode(session: app.otohari.core.DroppedNeedle.Session, offline: Boolean) {
        session.offlineOnly = offline
        val key = "offline." + session.offlineScope
        prefs.edit().apply { if (offline) putBoolean(key, true) else remove(key) }.apply()
        forced.value = offline
    }

    internal val shuffle = ShuffleHistory()
    private var owner: String? = null
    val hasListener get() = owner != null
    private val appearance = MutableStateFlow(DeviceTheme())
    val theme = appearance.asStateFlow()
    private val following = MutableStateFlow(false)
    val followsTheme = following.asStateFlow()

    // A profile refresh never writes the local selection, including custom drafts.
    fun followTheme(enabled: Boolean) {
        val key = owner ?: return
        if (following.value == enabled) return
        prefs.edit().putBoolean("$key.followTheme", enabled).apply()
        following.value = enabled
        appearance.value = resolvedTheme(key)
    }

    private fun resolvedTheme(key: String): DeviceTheme {
        val cached = if (following.value) prefs.getString("$key.accountTheme", null) else null
        return DeviceTheme.restore(cached ?: prefs.getString("$key.theme", null))
    }

    fun applyAccountTheme(value: DeviceTheme?) {
        val key = owner ?: return
        if (!following.value) return
        prefs.edit().putString("$key.accountTheme", value?.key).apply()
        appearance.value = value ?: resolvedTheme(key)
    }
    private val imported = MutableStateFlow<DeviceTheme?>(null)
    val profileTheme = imported.asStateFlow()
    private val custom = MutableStateFlow<DeviceTheme?>(null)
    val customTheme = custom.asStateFlow()

    private val artScope = MutableStateFlow(ArtworkScope.Off)
    val artworkScope = artScope.asStateFlow()
    fun setArtworkScope(value: ArtworkScope) {
        val key = owner ?: return
        prefs.edit().putString("$key.artworkColors", value.key).apply()
        artScope.value = value
    }

    private fun themeShelf() = owner?.let { ThemeShelf.read(prefs.getString("$it.themeShelf", null)) }
    fun themeCopies() = themeShelf()?.copies.orEmpty()
    fun saveThemeCopy(copy: ThemeCopy) = writeThemes(themeShelf()?.adding(copy))
    fun removeThemeCopy(id: String) = writeThemes(themeShelf()?.removing(id))

    private fun writeThemes(value: String?): Boolean {
        val key = owner ?: return false
        if (value == null) return false
        prefs.edit().putString("$key.themeShelf", value).apply()
        return true
    }

    // Choosing a downloaded revision or undoing it must not replace the last local edit.
    fun selectTheme(value: DeviceTheme) {
        val key = owner ?: return
        following.value = false
        prefs.edit().putBoolean("$key.followTheme", false).putString("$key.theme", value.key).apply()
        appearance.value = value
    }

    fun setTheme(value: DeviceTheme) {
        val key = owner ?: return
        following.value = false
        val editor = prefs.edit().putBoolean("$key.followTheme", false).putString("$key.theme", value.key)
        if (value.custom != null) {
            editor.putString("$key.customTheme", value.key)
            custom.value = value
        }
        if (value.profile != null) {
            editor.putString("$key.profileTheme", value.key)
            imported.value = value
        }
        editor.apply()
        appearance.value = value
    }

    private val bar = MutableStateFlow(TimelineOptions())
    val timeline = bar.asStateFlow()

    fun setTimeline(value: TimelineOptions) {
        val key = owner ?: return
        bar.value = value
        prefs.edit().putString("$key.timeline", value.key).apply()
    }

    private val layouts = MutableStateFlow<Map<LayoutTarget, PlayerGrid>>(emptyMap())
    val grids = layouts.asStateFlow()

    private val forcedLayout = MutableStateFlow<LayoutTarget?>(null)
    val layoutOverride = forcedLayout.asStateFlow()

    fun setLayoutOverride(target: LayoutTarget?) {
        val key = owner ?: return
        prefs.edit().putString("$key.layoutOverride", target?.id).apply()
        forcedLayout.value = target
    }

    private fun shelf() = owner?.let { LayoutShelf.read(prefs.getString(it + ".layoutShelf", null)) }
    fun layoutCopies() = shelf()?.copies.orEmpty()

    fun saveCopy(item: LayoutChoice): Boolean = updateShelf(shelf()?.adding(item))
    fun removeCopy(id: String): Boolean = updateShelf(shelf()?.removing(id))

    private fun updateShelf(value: String?): Boolean {
        val key = owner ?: return false
        if (value == null) return false
        prefs.edit().putString(key + ".layoutShelf", value).apply()
        return true
    }

    fun draft(target: LayoutTarget): PlayerGrid? = owner?.let {
        DeviceLayout.read(prefs.getString(it + target.suffix + ".draft", null))
    }

    fun keepDraft(target: LayoutTarget, grid: PlayerGrid?) {
        val id = (owner ?: return) + target.suffix
        prefs.edit().putString("$id.draft", grid?.let { DeviceLayout.encode(it) }).apply()
    }

    fun saveGrid(target: LayoutTarget, grid: PlayerGrid?) {
        val id = (owner ?: return) + target.suffix
        prefs.edit().putString(id, grid?.let { DeviceLayout.encode(it) }).remove("$id.draft").apply()
        layouts.value = if (grid == null) layouts.value - target else layouts.value + (target to grid)
    }

    fun needsPhoneSettings(key: String) = owner == key && (needsInterfaceImport || !prefs.contains("keepScreenOn") ||
        !prefs.contains("$key.startScreen") || !prefs.contains("$key.mini"))

    fun restorePhoneSettings(key: String, style: InterfaceAppearance, start: StartScreen, layout: MiniLayout, awake: Boolean) {
        if (key != owner) return
        // A listener can change individual preferences while the legacy store is opening.
        if (needsInterfaceImport) setInterface(style)
        if (!prefs.contains("keepScreenOn")) setKeepScreenOn(awake)
        if (!prefs.contains("$key.startScreen")) setStartScreen(start)
        if (!prefs.contains("$key.mini")) setMini(layout)
    }

    private val opening = MutableStateFlow(StartScreen.Automatic)
    val startScreen = opening.asStateFlow()

    fun setStartScreen(screen: StartScreen) {
        val key = owner ?: return
        prefs.edit().putString("$key.startScreen", screen.key).apply()
        opening.value = screen
    }

    private val compact = MutableStateFlow(MiniLayout())
    val mini = compact.asStateFlow()

    fun setMini(layout: MiniLayout) {
        val key = owner ?: return
        prefs.edit().putString("$key.mini", layout.encode()).apply()
        compact.value = layout
    }

    private val vehicle = MutableStateFlow(CarLayout())
    val carLayout = vehicle.asStateFlow()

    fun setCarLayout(layout: CarLayout) {
        val key = owner ?: return
        prefs.edit().putString("$key.carLayout", layout.encode()).apply()
        vehicle.value = layout
    }

    private val auto = MutableStateFlow(false)
    val autoplay = auto.asStateFlow()
    internal fun setAutoplay(enabled: Boolean) {
        auto.value = enabled
        val key = owner ?: return
        prefs.edit().putBoolean("$key.autoplay", enabled).apply()
    }

    private val profiles = MutableStateFlow(StreamProfiles())
    val values = profiles.asStateFlow()

    internal fun connect(key: String, previous: app.otohari.core.EarlierPlaybackOwner? = null) {
        if (owner != null) return
        if (previous?.key == key) {
            earlierOwner = previous
            earlier?.listener(prefs, previous)
        }
        owner = key
        artScope.value = ArtworkScope.restore(prefs.getString("$key.artworkColors", null))
        following.value = prefs.getBoolean("$key.followTheme", false)
        appearance.value = resolvedTheme(key)
        custom.value = DeviceTheme.restore(prefs.getString("$key.customTheme", null)).takeIf { it.custom != null }
        imported.value = DeviceTheme.restore(prefs.getString("$key.profileTheme", null)).takeIf { it.profile != null }
        bar.value = TimelineOptions.restore(prefs.getString("$key.timeline", null))
        forcedLayout.value = LayoutTarget.restore(prefs.getString("$key.layoutOverride", null))
        layouts.value = buildMap {
            for (target in LayoutTarget.entries) {
                DeviceLayout.read(prefs.getString(key + target.suffix, null))?.let { put(target, it) }
            }
        }
        opening.value = StartScreen.restore(prefs.getString("$key.startScreen", null))
        compact.value = MiniLayout.restore(prefs.getString("$key.mini", null))
        vehicle.value = CarLayout.restore(prefs.getString("$key.carLayout", null))
        shuffle.connect(prefs, key)
        soundState.value = soundState.value.listener(prefs.getString("$key.musicPreset", null))
        val rules = runCatching { JSONObject(prefs.getString("$key.trackFades", null) ?: "{}") }.getOrNull()
        if (rules != null) fadeState.value = fadeState.value.copy(songs = buildMap {
            for (id in rules.keys()) {
                val pair = rules.optJSONArray(id) ?: continue
                if (pair.length() == 1 && pair.opt(0) == -1) put(id, TrackFades())
                if (pair.length() != 2) continue
                val input = pair.opt(0) as? Int ?: continue
                val output = pair.opt(1) as? Int ?: continue
                if (input in TrackFades.durations && output in TrackFades.durations)
                    put(id, TrackFades(input, output, custom = true))
            }
        })
        auto.value = prefs.getBoolean("$key.autoplay", false)
        mobileBuffer.value = prefs.getBoolean("$key.bufferOnCellular", cellularDefault)
        profiles.value = StreamProfiles(StreamQuality.parse(prefs.getString("$key.wifi", null)),
            StreamQuality.parse(prefs.getString("$key.cellular", null)))
    }

    fun set(cellular: Boolean, quality: StreamQuality) {
        val old = profiles.value
        profiles.value = if (cellular) old.copy(cellular = quality) else old.copy(wifi = quality)
        val key = owner ?: return
        prefs.edit().putString(if (cellular) "$key.cellular" else "$key.wifi", quality.key).apply()
    }

    internal fun aheadProfile(policy: DownloadPolicy): AheadProfile? {
        if (!policy.readsAhead || forced.value) return null
        val path = network?.getNetworkCapabilities(network.activeNetwork) ?: return null
        val mobile = path.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        if (!mobile && !path.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            !path.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return null
        val settings = policy.ahead(mobile)
        if (settings.count == 0) return null
        return AheadProfile(mobile, if (mobile) profiles.value.cellular else profiles.value.wifi, settings)
    }

    internal fun streamRoute(): StreamRoute? {
        val active = network?.activeNetwork ?: return null
        val path = network.getNetworkCapabilities(active) ?: return null
        val wifi = !path.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            (path.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || path.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        return StreamRoute(active, wifi)
    }

    internal fun selected(): StreamQuality = selected(streamRoute())

    internal fun selected(route: StreamRoute?): StreamQuality {
        return if (route?.wifi == true) profiles.value.wifi else profiles.value.cellular
    }
}
