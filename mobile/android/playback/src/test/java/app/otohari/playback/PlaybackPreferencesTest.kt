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
                "getAll" -> values.toMap()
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

    @Test fun visualShortcutRemembersSignalAndReturnsToLayoutArtwork() {
        val first = reopen("a")
        first.setVisualizer(Visualizer.None)
        first.toggleSignal()
        assertEquals(Visualizer.SilkPhase, first.visualizer.value)
        first.setVisualizer(Visualizer.Kaleidoscope)
        first.toggleSignal()
        assertEquals(Visualizer.None, first.visualizer.value)
        // Previous versions stored a deck both as the active style and as
        // the destination of the shortcut. Neither can override the layout.
        values["visualizer"] = "cd.portable"
        values["visualizerArtwork"] = "vinyl.walnut"
        val second = reopen("a")
        assertEquals(Visualizer.None, second.visualizer.value)
        second.toggleSignal()
        assertFalse(values.containsKey("visualizerArtwork"))
        assertEquals(Visualizer.Kaleidoscope, second.visualizer.value)
        second.setVisualizer(Visualizer.CoronaHalo)
        val third = reopen("a")
        third.toggleSignal()
        assertEquals(Visualizer.None, third.visualizer.value)
        third.rememberSignal(Visualizer.FloatingDiscs3D)
        assertEquals(Visualizer.None, third.visualizer.value)
        assertEquals(Visualizer.FloatingDiscs3D, reopen("a").lastSignal)
        assertEquals(Visualizer.WinampBars, Visualizer.LotusTemple.nextSignal)
    }

    @Test fun playbackStyleOnlyAcceptsAudioAndUpgradesOldSignals() {
        val first = reopen("a")
        for (style in Visualizer.entries) {
            first.setVisualizer(style)
            val expected = if (style.audioReactive) style.upgraded else Visualizer.None
            assertEquals(expected, first.visualizer.value)
            assertEquals(expected, reopen("a").visualizer.value)
        }
    }

    @Test fun cdSpinAndRecordSpeedStayIndependentWhenChangingDecks() {
        val first = reopen("a")
        assertTrue(first.spinCD.value)
        first.setVisualizer(Visualizer.PortableCD)
        first.setSpinCD(false)
        first.setRecordSpeed(RecordSpeed.restore("45"))
        val second = reopen("a")
        assertEquals(Visualizer.None, second.visualizer.value)
        assertFalse(second.spinCD.value)
        second.setVisualizer(Visualizer.Portable)
        val third = reopen("b")
        assertEquals(Visualizer.None, third.visualizer.value)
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

    @Test fun headphoneFilterRestoresPerRouteAndListenerWithoutChangingManualProfile() {
        val a = AudioOutput("a", "Personal device name")
        val b = AudioOutput("b", "Personal device name")
        val manual = app.otohari.core.ParametricEQ.importAPO("Preamp: -2 dB")
        val eq = app.otohari.core.ParametricEQ(-3.0, SoundSettings.bands.mapIndexed { i, hz ->
            app.otohari.core.ParametricEQ.Band(i + 1, true, hz.toDouble(), 1.3, 1.41)
        })
        val correction = app.otohari.core.HeadphoneEQ("Example model", eq)
        val first = reopen("first")
        first.output(a)
        first.profile(manual, true)
        assertTrue(first.setCorrection(a, correction))
        assertEquals(eq, first.effectiveSound().parametric)
        first.output(b)
        assertFalse(first.setCorrection(a, null))
        assertEquals(manual, first.effectiveSound().parametric)
        val second = reopen("second")
        second.output(a)
        assertNull(second.effectiveSound().parametric)
        val back = reopen("first")
        back.output(a)
        assertEquals(eq, back.effectiveSound().parametric)
        assertFalse(values.toString().contains(a.name))
        assertTrue(back.setCorrection(a, null))
        assertEquals(manual, back.effectiveSound().parametric)
    }

    @Test fun offlineProfilesAndSharedEditsStayOnTheirOwnDestinations() {
        val first = reopen("first")
        val jazz = SoundSettings(enabled = true, levels = SoundSettings.presets.getValue("Jazz"))
        val rock = jazz.copy(levels = SoundSettings.presets.getValue("Rock"))
        val a = AudioOutput("abc", "Private product name")
        val b = AudioOutput("def", "Private product name")
        val draft = OutputProfile.create().edited("Evening", jazz, null)
        first.saveOutput(draft)
        assertEquals(listOf("Shared default", "Evening"), reopen("first").outputProfiles().map { it.title })
        assertEquals(1, reopen("second").outputProfiles().size)
        first.output(a)
        first.assign(a.key, true)
        val previous = first.outputProfiles().first { it.id == a.key }
        first.output(b)
        first.saveOutput(first.outputProfiles()[1].edited("Stereo", rock, null))
        first.saveOutput(previous.edited("Train", jazz, null))
        first.saveOutput(first.outputProfiles()[0].edited("", jazz.copy(enabled = false), null))
        assertEquals(rock, first.effectiveSound())
        assertFalse(values.toString().contains(a.name))
        val offline = reopen("first")
        val rows = offline.outputProfiles()
        assertEquals(listOf("Shared default", "Stereo", "Train", "Evening"), rows.map { it.title })
        offline.saveOutput(rows[2].edited("Train", jazz.copy(enabled = false), null))
        offline.output(a)
        assertTrue(offline.equalizer.value.assigned)
        assertFalse(offline.equalizer.value.curve.enabled)
        offline.saveOutput(rows[2].removed())
        assertFalse(offline.equalizer.value.assigned)
        offline.output(b)
        assertEquals(rock, offline.effectiveSound())
        assertEquals(3, reopen("first").outputProfiles().size)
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
