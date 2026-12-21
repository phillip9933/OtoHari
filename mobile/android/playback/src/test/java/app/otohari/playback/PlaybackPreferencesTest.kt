package app.otohari.playback

import android.content.SharedPreferences
import app.otohari.core.DeviceTheme
import app.otohari.core.RecordSpeed
import app.otohari.core.Visualizer
import app.otohari.core.ThemePreset
import app.otohari.core.StartScreen
import app.otohari.core.PlayerGrid
import app.otohari.core.LayoutTarget
import app.otohari.core.MiniLayout
import app.otohari.core.MiniButton
import app.otohari.core.ReplayGain
import app.otohari.core.SoundSettings
import app.otohari.core.Track
import app.otohari.core.SongTransition
import app.otohari.core.TrackFades
import app.otohari.core.UpcomingOrder
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class PlaybackPreferencesTest {
    private val values = mutableMapOf<String, Any?>()

    @Test fun wholeSongCellularBufferRespectsEachListenerAndDoesNotChangeQuality() {
        val initial = reopen("listener")
        val profiles = initial.values.value
        assertTrue(initial.bufferOnCellular.value)
        assertFalse(reopen("television", cellularDefault = false).bufferOnCellular.value)
        initial.setBufferOnCellular(false)
        val restored = reopen("listener")
        assertFalse(restored.bufferOnCellular.value)
        assertEquals(profiles, restored.values.value)
        assertFalse(restored.canBufferCurrentSong()) // No active network.
        assertTrue(reopen("other").bufferOnCellular.value)
        restored.setBufferOnCellular(true)
        assertTrue(reopen("listener").bufferOnCellular.value)
    }

    // Only the SharedPreferences subset used by playback. Recreate the reader on every open.
    private fun reopen(owner: String, cellularDefault: Boolean = true): PlaybackPreferences {
        val prefs = Proxy.newProxyInstance(javaClass.classLoader,
            arrayOf(SharedPreferences::class.java, SharedPreferences.Editor::class.java)) { proxy, method, args ->
            val key = args?.firstOrNull() as? String
            when (method.name) {
                "edit" -> proxy
                "contains" -> values.containsKey(key)
                "getString", "getBoolean", "getInt", "getFloat" -> values[key] ?: args!![1]
                "putString", "putBoolean", "putInt" -> proxy.also { values[key!!] = args!![1] }
                "remove" -> proxy.also { values.remove(key) }
                "apply" -> null
                else -> error(method.name)
            }
        } as SharedPreferences
        return PlaybackPreferences(prefs, null, cellularDefault = cellularDefault).also { it.connect(owner) }
    }

    @Test fun customSongTimesAndExplicitOffSurviveListenerScopedRestarts() {
        val first = reopen("listener")
        first.setFades(null, TrackFades(500, 2000))
        first.setFades("no", SongTransition.Off.rule(first.fades.value.defaults))
        first.setFades("silent", SongTransition.Custom.rule(TrackFades()))
        first.setFades("chosen", TrackFades(4000, 8000))
        val saved = reopen("listener")
        val profile = saved.fades.value
        assertEquals(SongTransition.Off, SongTransition.mode(profile.songs["no"]))
        assertFalse(profile.resolve("no").enabled)
        assertEquals(SongTransition.Custom, SongTransition.mode(profile.songs["silent"]))
        assertFalse(profile.resolve("silent").enabled)
        assertEquals(TrackFades(4000, 8000), profile.resolve("chosen"))
        assertTrue(reopen("someone else").fades.value.songs.isEmpty())
        saved.setFades("chosen", SongTransition.Inherit.rule(profile.resolve("chosen")))
        val reset = reopen("listener").fades.value
        assertEquals(SongTransition.Inherit, SongTransition.mode(reset.songs["chosen"]))
        assertEquals(TrackFades(500, 2000), reset.resolve("chosen"))
    }

    @Test fun invalidSongTimesDoNotSuppressSmartFades() {
        values["listener.trackFades"] = """{"bad":[25,0],"flag":[false,0],"valid":[0,500]}"""
        assertEquals(mapOf("valid" to TrackFades(0, 500)), reopen("listener").fades.value.songs)
    }

    @Test fun earlierOutputUsesExactRouteAndPreservesOtherCurvesAndGain() {
        val oldId = EarlierEqualizer.routeId(8, "A", "Headset")
        assertEquals(oldId, java.util.UUID.nameUUIDFromBytes("8:A".toByteArray()).toString())
        assertNotEquals(oldId, EarlierEqualizer.routeId(8, "B", "Headset"))
        val a = AudioOutput("newA", "Headset", earlierId = oldId)
        val b = AudioOutput("newB", "Headset")
        val old = requireNotNull(EarlierCurve.read("""{"62000":-400,"250000":400}""", true, a.key))
        assertTrue(old.estimated)
        assertEquals(listOf(-4, -4, 0, 4, 4, 4, 4, 4, 4, 4), old.settings.levels)
        val prefs = reopen("one")
        prefs.replay(ReplayGain.Album)
        prefs.music("Rock")
        prefs.output(b)
        prefs.restoreCurve(old)
        assertFalse(prefs.equalizer.value.assigned)
        prefs.output(a)
        prefs.restoreCurve(old)
        assertTrue(prefs.equalizer.value.assigned)
        prefs.restoreCurve(requireNotNull(EarlierCurve.read("""{"31000":200}""", false, null)))
        val again = reopen("one")
        again.output(a)
        assertEquals(old.settings.copy(gain = ReplayGain.Album), again.equalizer.value.curve)
        assertEquals("Rock", again.equalizer.value.music)
        again.output(b)
        assertFalse(again.equalizer.value.assigned)
        assertEquals(SoundSettings(ReplayGain.Album, false, List(10) { 2 }), again.equalizer.value.curve)
    }

    @Test fun earlierEqRejectsUnknownPresetsAndKeepsHardwareChangesBounded() {
        val bands = SoundSettings.presets.getValue("Rock").map { it * 100 }
        val row = """{"preset":"Rock","levels":$bands}"""
        assertEquals("Rock", EarlierEqualizer.preset(row))
        assertNull(EarlierEqualizer.preset(row.replace("Rock", "Fake")))
        assertNull(EarlierEqualizer.preset(row.replace("500", "501")))
        val raw = org.json.JSONObject(SoundSettings.bands.map { (it * 1000).toString() }.zip(bands).toMap())
        val curve = requireNotNull(EarlierCurve.read(raw.toString(), true, null))
        assertFalse(curve.estimated)
        assertEquals(SoundSettings.presets["Rock"], curve.settings.levels)
        for (bad in listOf("{}", "not JSON", """{"0":100}""", """{"3000":"0"}""",
            """{"31000":true}""", """{"31000":2147483648}""")) {
            assertNull(EarlierCurve.read(bad, true, null))
        }
        val capped = requireNotNull(EarlierCurve.read("""{"62000":1500,"250000":-1500}""", true, null))
        assertEquals(12, capped.settings.levels.first())
        assertEquals(-12, capped.settings.levels.last())
        assertFalse(requireNotNull(EarlierCurve.read("{}", false, "A")).settings.enabled)
    }

    @Test fun savedLayoutsAreIndependentOfDraftsAndOtherListeners() {
        val target = LayoutTarget.PhoneLandscape
        val prefs = reopen("first")
        val saved = PlayerGrid.dials(true)
        val draft = PlayerGrid.record(true, false)
        prefs.saveGrid(target, saved)
        prefs.keepDraft(target, draft)
        val copy = requireNotNull(app.otohari.core.LayoutChoice.saved("Night", target, draft))
        assertTrue(prefs.saveCopy(copy))
        assertTrue(reopen("other").layoutCopies().isEmpty())
        assertFalse(reopen("other").removeCopy(copy.id))
        val reader = reopen("first")
        assertEquals(draft.tiles, reader.layoutCopies().single().grid.tiles)
        assertTrue(reader.removeCopy(copy.id))
        assertTrue(reopen("first").layoutCopies().isEmpty())
        assertEquals(saved.tiles, reader.grids.value.getValue(target).tiles)
        assertEquals(draft.tiles, reader.draft(target)?.tiles)
    }

    @Test fun visualShortcutRemembersSignalAndRestoresPreviousArtwork() {
        val first = reopen("a")
        first.setVisualizer(Visualizer.None)
        first.toggleSignal()
        assertEquals(Visualizer.Spectrum, first.visualizer.value)
        first.setVisualizer(Visualizer.Prism)
        first.toggleSignal()
        assertEquals(Visualizer.None, first.visualizer.value)
        first.setVisualizer(Visualizer.PortableCD)
        val second = reopen("a")
        second.toggleSignal()
        assertEquals(Visualizer.Prism, second.visualizer.value)
        second.setVisualizer(Visualizer.Radial)
        val third = reopen("a")
        third.toggleSignal()
        assertEquals(Visualizer.PortableCD, third.visualizer.value)
        third.rememberSignal(Visualizer.Stereo)
        assertEquals(Visualizer.PortableCD, third.visualizer.value)
        assertEquals(Visualizer.Stereo, reopen("a").lastSignal)
        assertEquals(Visualizer.Stereo, Visualizer.Prism.nextSignal)
    }

    @Test fun cdSpinAndRecordSpeedStayIndependentWhenChangingDecks() {
        val first = reopen("a")
        assertTrue(first.spinCD.value)
        first.setVisualizer(Visualizer.PortableCD)
        first.setSpinCD(false)
        first.setRecordSpeed(RecordSpeed.restore("45"))
        val second = reopen("a")
        assertEquals(Visualizer.PortableCD, second.visualizer.value)
        assertFalse(second.spinCD.value)
        second.setVisualizer(Visualizer.Portable)
        val third = reopen("b")
        assertEquals(Visualizer.Portable, third.visualizer.value)
        assertFalse(third.spinCD.value)
        assertEquals("45", third.recordSpeed.value.key)
        assertEquals(100, third.volume.value)
    }

    @Test fun volumeSurvivesReopenAndPreservesMute() {
        val first = reopen("a")
        assertEquals(100, first.volume.value)
        first.updateVolume(0)
        assertEquals(0, reopen("a").volume.value)
        first.updateVolume(33)
        first.updateVolume(120)
        assertEquals(33, reopen("b").volume.value)
    }

    @Test fun volumeChangesKeepFadeRatioAndSurviveHandoff() {
        val level = PlayerLevel(100)
        val edge = SmartFadePlan.Edge(60_000L, FloatArray(20) { .02f }, FloatArray(20) { 1f }, 0.0, 1.0)
        val plan = SmartFadePlan(edge, edge, 2000).begin()
        level.mix = plan.blend(0, 0, 0, true, true, 1.0, 1.0)
        level.adjust(40)
        assertEquals(0f, level.head, 0f)
        assertEquals(.4f, level.tail, 0f)
        level.mix = plan.blend(1000, 1000, 1000, true, true, 1.0, 1.0)
        assertEquals(.4f, level.head, .001f)
        assertEquals(.4f, level.tail, .001f)
        level.adjust(100)
        assertEquals(1f, level.head + level.tail, .001f)
        level.adjust(0)
        assertEquals(0f, level.head + level.tail, 0f)
        level.adjust(70)
        level.adjust(101)
        assertEquals(.5f, level.tail, .001f)
        assertEquals(.5f, level.head, .001f)
        level.mix = SmartFadePlan.Levels.INCOMING_ONLY
        assertEquals(.7f, level.head, 0f)
        assertEquals(0f, level.tail, 0f)
    }

    @Test fun stayAwakeIsOptInAndLocalToTheDevice() {
        val first = reopen("a")
        assertFalse(first.keepScreenOn.value)
        first.setKeepScreenOn(true)
        assertTrue(first.keepScreenOn.value)
        val second = reopen("b")
        assertTrue(second.keepScreenOn.value)
        second.setKeepScreenOn(false)
        assertFalse(reopen("a").keepScreenOn.value)
    }

    @Test fun draftRecoveryAndCancelDoNotReplaceEitherLiveLayout() {
        val wide = PlayerGrid.starter(true)
        val portrait = PlayerGrid.starter(false)
        val draft = PlayerGrid.starter(true, focus = true)
        val original = reopen("a")
        original.saveGrid(LayoutTarget.PhoneLandscape, wide)
        original.saveGrid(LayoutTarget.PhonePortrait, portrait)
        original.keepDraft(LayoutTarget.PhoneLandscape, draft)
        assertNull(reopen("b").draft(LayoutTarget.PhoneLandscape))
        assertTrue(reopen("b").grids.value.isEmpty())
        val after = reopen("a")
        assertEquals(draft.tiles, after.draft(LayoutTarget.PhoneLandscape)?.tiles)
        assertEquals(wide.tiles, after.grids.value[LayoutTarget.PhoneLandscape]?.tiles)
        assertNull(after.draft(LayoutTarget.PhonePortrait))
        after.keepDraft(LayoutTarget.PhoneLandscape, null)
        assertNull(reopen("a").draft(LayoutTarget.PhoneLandscape))
        assertEquals(wide.tiles, reopen("a").grids.value[LayoutTarget.PhoneLandscape]?.tiles)
        after.keepDraft(LayoutTarget.PhoneLandscape, draft)
        after.saveGrid(LayoutTarget.PhoneLandscape, draft)
        assertNull(reopen("a").draft(LayoutTarget.PhoneLandscape))
        assertEquals(draft.tiles, reopen("a").grids.value[LayoutTarget.PhoneLandscape]?.tiles)
        after.saveGrid(LayoutTarget.PhoneLandscape, null)
        assertNull(reopen("a").grids.value[LayoutTarget.PhoneLandscape])
        assertEquals(portrait.tiles, reopen("a").grids.value[LayoutTarget.PhonePortrait]?.tiles)
    }

    @Test fun legacyLayoutsStaySeparateWhenTabletAndTvUseFallbacksAndOverrides() {
        val legacy = PlayerGrid.starter(true)
        val edited = PlayerGrid.starter(true, focus = true)
        val tv = LayoutTarget.TV
        val tablet = LayoutTarget.TabletLandscape
        values["a.player-wide"] = legacy.encode()
        values["a.player.draft"] = PlayerGrid.starter(false).encode()
        val first = reopen("a")
        assertEquals(legacy.tiles, tv.resolve(first.grids.value)?.tiles)
        first.keepDraft(tablet, legacy)
        first.saveGrid(tv, edited)
        first.setLayoutOverride(tv)
        assertNull(reopen("b").layoutOverride.value)
        val next = reopen("a")
        assertEquals(tv, next.layoutOverride.value)
        assertEquals(legacy.tiles, next.draft(tablet)?.tiles)
        assertNotNull(next.draft(LayoutTarget.PhonePortrait))
        assertEquals(edited.tiles, tv.resolve(next.grids.value)?.tiles)
        assertEquals(legacy.tiles, tablet.resolve(next.grids.value)?.tiles)
        next.saveGrid(tv, null)
        next.setLayoutOverride(null)
        assertEquals(legacy.tiles, tv.resolve(reopen("a").grids.value)?.tiles)
        assertNull(reopen("a").layoutOverride.value)
        assertEquals(legacy.encode(), values["a.player-wide"])
    }

    @Test fun followAccountIsOptInAndNeverOverwritesTheLocalTheme() {
        val local = DeviceTheme(ThemePreset.Ocean)
        val remote = DeviceTheme(ThemePreset.Light)
        val p = reopen("one")
        p.setTheme(local)
        p.followTheme(true)
        p.applyAccountTheme(remote)
        assertEquals(remote, reopen("one").theme.value)
        assertEquals(DeviceTheme(), reopen("two").theme.value)
        p.followTheme(false)
        assertEquals(local, p.theme.value)
        p.followTheme(true)
        p.selectTheme(local)
        p.applyAccountTheme(remote)
        assertEquals(local, reopen("one").theme.value)
        assertEquals(false, reopen("one").followsTheme.value)
    }

    @Test fun profileColorsStayWithTheirListenerAndSurviveSwitchingPresets() {
        val imported = DeviceTheme.restore("090e0b121913f3f5efbac9b8aabbcc")
        val ocean = DeviceTheme(ThemePreset.Ocean)
        reopen("server1.first").setTheme(imported)
        assertEquals(imported, reopen("server1.first").theme.value)
        reopen("server1.first").setTheme(ocean)
        assertEquals(ocean, reopen("server1.first").theme.value)
        assertEquals(imported, reopen("server1.first").profileTheme.value)
        for (owner in listOf("server2.first", "server1.second")) {
            assertEquals(DeviceTheme(), reopen(owner).theme.value)
            assertNull(reopen(owner).profileTheme.value)
        }
        values["server1.first.profileTheme"] = "not a palette"
        assertNull(reopen("server1.first").profileTheme.value)
        assertEquals(ocean, reopen("server1.first").theme.value)
    }

    @Test fun upgradeImportsMissingControlsWithoutChangingNewerSelectionsOrAnotherListener() {
        val one = reopen("one")
        val old = MiniLayout(progress = true)
        val style = app.otohari.core.InterfaceAppearance(floating = true)
        assertTrue(one.needsPhoneSettings("one"))
        one.restorePhoneSettings("two", style, StartScreen.Player, old, true)
        assertFalse(one.interfaceAppearance.value.floating)
        assertEquals(MiniLayout(), one.mini.value)
        one.setStartScreen(StartScreen.Discover)
        one.restorePhoneSettings("one", style, StartScreen.Library, old, true)
        val fresh = reopen("one")
        assertEquals(StartScreen.Discover, fresh.startScreen.value)
        assertEquals(old, fresh.mini.value)
        assertFalse(fresh.needsPhoneSettings("one"))
        val two = reopen("two")
        two.setMini(MiniLayout())
        two.restorePhoneSettings("two", style.resetStyle().copy(floating = false), StartScreen.Library, old, false)
        assertTrue(two.keepScreenOn.value)
        assertEquals(style, two.interfaceAppearance.value)
        assertEquals(StartScreen.Library, two.startScreen.value)
        assertEquals(MiniLayout(), two.mini.value)
    }

    @Test fun openingPageIsLocalToTheListener() {
        reopen("one").setStartScreen(StartScreen.Discover)
        assertEquals(StartScreen.Discover, reopen("one").startScreen.value)
        assertEquals(StartScreen.Automatic, reopen("two").startScreen.value)
        values["one.startScreen"] = "unknown"
        assertEquals(StartScreen.Automatic, reopen("one").startScreen.value)
    }

    @Test fun seekStyleFollowsServerAndListener() {
        val style = app.otohari.core.TimelineOptions(app.otohari.core.SeekStyle.Waveform, showDuration = false)
        reopen("server1.first").setTimeline(style)
        assertEquals(style, reopen("server1.first").timeline.value)
        assertEquals(app.otohari.core.TimelineOptions(), reopen("server2.first").timeline.value)
        assertEquals(app.otohari.core.TimelineOptions(), reopen("server1.second").timeline.value)
    }

    @Test fun miniPlayerFollowsServerAndListener() {
        val style = MiniLayout(artwork = false, progress = true, before = MiniButton.Queue)
        reopen("server1.first").setMini(style)
        assertEquals(MiniLayout(), reopen("server1.second").mini.value)
        assertEquals(MiniLayout(), reopen("server2.first").mini.value)
        assertEquals(style, reopen("server1.first").mini.value)
    }

    @Test fun reopeningKeepsHardwareCalibrationAndSeparatesMusicPresets() {
        val headphones = AudioOutput("a", "Headphones")
        val receiver = AudioOutput("b", "Headphones")
        val original = SoundSettings(ReplayGain.Track, true, SoundSettings.presets.getValue("Rock"))
        val custom = original.copy(levels = SoundSettings.presets.getValue("Jazz"))
        values["eq"] = true
        values["gain"] = original.gain.name
        original.levels.forEachIndexed { i, v -> values["level.$i"] = v }
        val first = reopen("first")
        assertEquals(original, first.equalizer.value.curve)
        first.output(headphones)
        first.assign("a", true)
        first.edit(first.equalizer.value, custom)
        first.music("Bass Boost")
        val second = reopen("second")
        assertNull(second.equalizer.value.music)
        second.output(headphones)
        assertEquals(custom, second.equalizer.value.effective)
        second.output(receiver)
        assertEquals(original, second.equalizer.value.effective)
        second.output(headphones)
        second.assign("a", false)
        val again = reopen("first")
        again.output(headphones)
        assertFalse(again.equalizer.value.assigned)
        assertEquals(original, again.equalizer.value.curve)
        assertEquals("Bass Boost", again.equalizer.value.music)
    }

    @Test fun lastAudibleOrderSurvivesReopenAndIsAccountScoped() {
        fun song(id: String) = Track(id, "", "", "", "")
        val songs = listOf(song("x"), song("y"))
        assertEquals(listOf(0, 1), reopen("a").shuffle.draw(songs, server = true))
        assertEquals(listOf(0, 1), reopen("b").shuffle.draw(songs, server = true))
        assertEquals(listOf(1, 0), reopen("a").shuffle.draw(songs))
        assertEquals(listOf(1, 0), reopen("a").shuffle.draw(songs.reversed(), server = true))
        val history = reopen("a").shuffle
        val duplicates = songs + songs.first()
        var previous = emptyList<String>()
        repeat(20) {
            val plan = history.draw(duplicates)
            assertEquals(listOf(0, 1, 2), plan.sorted())
            val audible = plan.map { duplicates[it].id }
            assertNotEquals(previous, audible)
            previous = audible
        }
        assertEquals(listOf(0, 1), history.draw(List(2) { songs.first() }).sorted())
        repeat(140) { history.draw(listOf(song(it.toString()), songs.first())) }
        assertEquals(128, (values["a.shuffle"] as String).split(" ").size)
    }

    @Test fun shuffleKeepsPickedPositionsAndChangesAudibleOrder() {
        val tracks = listOf("x", "c", "d", "e").map { Track(it, "", "", "", "") }
        val history = reopen("a").shuffle
        val order = UpcomingOrder(3).inserted(1, 1, true)
        val (next, plan) = order.toggle(0) { history.draw(tracks, it, upcoming = true) }!!
        assertEquals(listOf(0, 1, 3, 2), plan)
        assertEquals(plan, next.toggle(0)!!.second)
        assertThrows(IllegalArgumentException::class.java) { order.toggle(0) { listOf(2, 2) } }
    }
}
