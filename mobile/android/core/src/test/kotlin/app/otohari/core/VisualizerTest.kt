package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class VisualizerTest {
    @Test fun liveStylesHaveDistinctLabelsInEveryLanguage() {
        val modes = Visualizer.activeSignals
        assertEquals(15, Visualizer.immersive.size)
        assertEquals(10, Visualizer.oldSchool.size)
        assertEquals(25, modes.size)
        assertEquals(listOf(
            "Silk Current", "Prism Palace", "Spiral Arm", "Magnetic Bloom", "Tidal Echo", "Liquid Chrome",
            "Abyssal Drift", "Clockwork Iris", "Molten Veins", "Solar Storm", "Glass Garden", "Midnight Drive",
            "Butterfly Effect", "Polar Lights", "Lotus Temple", "Peak Parade", "Vector Scope", "Twin VU",
            "Mountain Range", "Star Flight", "Plasma Tile", "Neon Tunnel", "Dot Cyclone", "Frequency Ring",
            "Spectral Rain"
        ), modes.map { it.title })
        for ((index, mode) in modes.withIndex()) {
            assertEquals(index, mode.sceneIndex)
            assertEquals(mode, Visualizer.restore(mode.key))
            assertTrue(mode.audioReactive && !mode.legacy && mode.bands)
            assertTrue(mode.canvasStyle.audioReactive)
        }
        assertEquals(-1, Visualizer.None.sceneIndex)
        for (language in AppLanguage.entries) {
            assertEquals(modes.size, modes.map { it.label(language) }.distinct().size)
            for (mode in modes) assertEquals(mode.title, mode.label(language))
            assertNotEquals(language[InterfaceLabel.VisualImmersive], language[InterfaceLabel.VisualOldSchool])
        }
    }

    @Test fun spoolsConserveTapeAndDiscKeepsItsOwnPeriod() {
        for (step in 0..100) {
            val tape = TapeWind(step / 100.0)
            val frame = DeckMotion().advance(0.1, tape)
            assertEquals(115.0 * 115 + 69 * 69, tape.supply * tape.supply + tape.takeup * tape.takeup, 1e-7)
            assertEquals(frame.first * tape.supply, frame.second * tape.takeup, 1e-8)
            assertTrue(tape.supply in 69.0..115.0 && tape.takeup in 69.0..115.0)
            assertEquals(frame, frame.advance(Double.NaN))
            assertEquals(frame, frame.advance(4.0, tape))
        }
        assertEquals(115.0, TapeWind(Double.NaN).supply, 0.0)
        assertEquals(69.0, TapeWind(5.0).supply, 0.0)
        var frame = DeckMotion()
        repeat(11) { frame = frame.advance(0.1) }
        assertEquals(180.0, frame.first, 1e-7)
        assertEquals(0.0, frame.second, 0.0)
        assertEquals(listOf("tape.original", "tape.portable", "tape.deck", "cd.clear", "cd.portable"),
            Visualizer.entries.filter { it.cassette || it.disc }.map { it.key })
    }

    @Test fun platterMotionAndArmFollowTheSameGeometryAsApple() {
        val lp = RecordSpeed.restore("missing")
        assertEquals(44, RecordSpeed.choices.size)
        assertEquals(10.0, lp.advance(350.0, 0.1), 1e-8)
        assertEquals(7.0, RecordSpeed.restore("off").advance(7.0, 1.0), 1e-8)
        assertEquals(108.0, RecordSpeed.restore("ludicrous").advance(0.0, 0.1), 1e-8)
        for (step in 0..100) {
            val progress = step / 100.0
            val angle = Math.toRadians(RecordSpeed.armAngle(progress))
            val x = 452 - 571 * kotlin.math.sin(angle)
            val y = 571 * kotlin.math.cos(angle) - 349
            assertEquals(349 - 169 * progress, kotlin.math.hypot(x, y), 1e-6)
        }
        assertEquals(RecordSpeed.armAngle(0.0), RecordSpeed.armAngle(Double.NaN), 1e-8)
    }

    @Test fun studioNeedleTracksTheActualStylusFromLeadInToRunOut() {
        var last = 0.0
        for (step in 0..100) {
            val position = step / 100.0
            val angle = Math.toRadians(RecordSpeed.studioAngle(position))
            assertTrue(angle > last)
            last = angle
            val x = 452 - 554 * kotlin.math.sin(angle) - 40 * kotlin.math.sin(angle + .21)
            val y = 554 * kotlin.math.cos(angle) + 40 * kotlin.math.cos(angle + .21) - 349
            assertEquals(369 - 195 * position, kotlin.math.hypot(x, y), 1e-6)
        }
        for (unknown in listOf(Double.NaN, Double.POSITIVE_INFINITY, -0.2))
            assertEquals(RecordSpeed.studioAngle(0.0), RecordSpeed.studioAngle(unknown), 1e-8)
        assertEquals(RecordSpeed.studioAngle(1.0), RecordSpeed.studioAngle(1.1), 1e-8)
    }

    @Test fun allDisplaysFollowRealValuesAndStayInsideTheCover() {
        assertEquals(Visualizer.None, Visualizer.restore("future"))
        for (mode in Visualizer.entries) {
            assertEquals(mode.upgraded, Visualizer.restore(mode.key))
            val trace = VisualTrace(mode)
            val count = if (mode.bands) 8 else 2
            assertTrue(trace.paths().isEmpty())
            repeat(50) { trace.sample(DoubleArray(count)) }
            if (mode == Visualizer.None || mode.turntable || mode.cassette || mode.disc) {
                assertEquals(0, trace.size)
                assertTrue(trace.paths().isEmpty())
                continue
            }
            val silent = trace.paths()
            assertEquals(48, trace.size)
            repeat(50) { trace.sample(DoubleArray(count) { 1.0 }) }
            assertNotEquals(silent, trace.paths())
            for (line in trace.paths()) {
                assertTrue(line.alpha in 0.0..1.0 && line.fill in 0.0..1.0 && line.width > 0)
                assertTrue(line.points.size > 1)
                for (point in line.points) assertTrue(point.x in 0.0..1000.0 && point.y in 0.0..1000.0)
            }
            for (bad in listOf(null, doubleArrayOf(), DoubleArray(count) { Double.NaN }, DoubleArray(count) { 1.1 })) {
                trace.sample(DoubleArray(count))
                trace.sample(bad)
                assertTrue(trace.paths().isEmpty())
            }
        }
    }

    @Test fun stereoUsesDecibelsAndBandsKeepTheirOwnScale() {
        val trace = VisualTrace(Visualizer.Stereo)
        trace.sample(doubleArrayOf(0.001, 0.1))
        assertEquals(160.0, trace.paths()[1].points.last().x, 0.001)
        assertEquals(640.0, trace.paths()[3].points.last().x, 0.001)
        trace.sample(doubleArrayOf(1.0, 0.1))
        assertEquals(520.0, trace.paths(0.5)[1].points.last().x, 0.001)
        val bands = VisualTrace(Visualizer.Mirror)
        bands.sample(DoubleArray(8) { if (it == 0) 1.0 else 0.0 })
        assertEquals(111.0, bands.paths()[1].points.last().y, 0.001)
        assertEquals(505.0, bands.paths().last().points.last().y, 0.001)
    }

    @Test fun trailsUseOnlyTheCurrentWindow() {
        val trace = VisualTrace(Visualizer.Aurora)
        repeat(14) { trace.sample(DoubleArray(8) { 0.5 }) }
        assertEquals(11, trace.paths().size)
        trace.sample(null)
        trace.sample(DoubleArray(8))
        assertEquals(1, trace.paths().size)
    }

    @Test fun nextSignalVisitsEveryAudioReactiveModeInSingleCycle() {
        val active = Visualizer.activeSignals.toSet()
        assertEquals(25, active.size)
        assertTrue(active.all { it.audioReactive && !it.legacy })
        assertEquals(41, Visualizer.entries.size)
        assertEquals(Visualizer.entries.size, Visualizer.entries.map { it.key }.distinct().size)
        val visited = mutableListOf<Visualizer>()
        var current = Visualizer.WinampBars
        repeat(active.size) {
            visited.add(current)
            current = current.nextSignal
        }
        assertEquals(Visualizer.WinampBars, current)
        assertEquals(active, visited.toSet())
        assertEquals(Visualizer.WinampBars, Visualizer.LotusTemple.nextSignal)
        assertEquals(Visualizer.SilkPhase, Visualizer.Spectrogram.nextSignal)
        assertEquals(Visualizer.PrismBloom, Visualizer.CoronaHalo.nextSignal)
    }

    @Test fun retiredLegacyModesUpgradeCleanly() {
        val upgrades = mapOf(
            Visualizer.Stereo to Visualizer.SilkPhase,
            Visualizer.Spectrum to Visualizer.WinampBars,
            Visualizer.Mirror to Visualizer.FrequencyPeaks,
            Visualizer.Radial to Visualizer.CoronaHalo,
            Visualizer.History to Visualizer.Spectrogram,
            Visualizer.Aurora to Visualizer.NebulaWarp,
            Visualizer.Prism to Visualizer.Kaleidoscope
        )
        assertEquals(upgrades.keys, Visualizer.entries.filter { it.legacy }.toSet())
        for ((legacy, modern) in upgrades) {
            assertTrue(legacy.legacy)
            assertFalse(modern.legacy)
            assertFalse(legacy in Visualizer.activeSignals)
            assertEquals(modern, legacy.upgraded)
            assertEquals(modern, Visualizer.restore(legacy.key))
            assertEquals(modern, Visualizer.None.signal(legacy))
            assertEquals(modern, legacy.signal(Visualizer.None))
        }
        assertEquals(Visualizer.SilkPhase, Visualizer.None.signal(Visualizer.None))
        assertEquals(Visualizer.EmberFlow, Visualizer.None.signal(Visualizer.EmberFlow))
    }

    @Test fun winampBarsHoldAndDecayPeaksOverQuietFrames() {
        val trace = VisualTrace(Visualizer.WinampBars)
        trace.sample(DoubleArray(8) { 1.0 })
        val loudPaths = trace.paths()
        val loudCapY = loudPaths[2].points.first().y
        trace.sample(DoubleArray(8) { 0.0 })
        val afterOneQuiet = trace.paths()
        val capAfterOne = afterOneQuiet.first { it.light == Light.White }.points.first().y
        assertTrue(capAfterOne < 800.0)
        assertTrue(capAfterOne > loudCapY)
        repeat(30) { trace.sample(DoubleArray(8) { 0.0 }) }
        val settledCapY = trace.paths().first { it.light == Light.White }.points.first().y
        assertTrue(settledCapY > capAfterOne)
    }

    @Test fun phosphorScopePlasmaAndHaloReactToSpectrumEnergy() {
        val scope = VisualTrace(Visualizer.PhosphorScope)
        scope.sample(DoubleArray(8) { 0.3 })
        assertEquals(2, scope.paths().size)
        repeat(4) { scope.sample(DoubleArray(8) { 0.8 }) }
        assertEquals(6, scope.paths().size)

        for (mode in listOf(Visualizer.PlasmaFlow, Visualizer.AmbientHalo)) {
            val trace = VisualTrace(mode)
            trace.sample(DoubleArray(8) { if (it < 2) 0.9 else 0.1 })
            val bassHeavy = trace.paths()
            trace.sample(null)
            trace.sample(DoubleArray(8) { if (it >= 5) 0.9 else 0.1 })
            val trebleHeavy = trace.paths()
            assertNotEquals(bassHeavy, trebleHeavy)
        }
    }

    @Test fun newVibesProduceFinitePathsAndReactToAudioHistory() {
        val vibes = listOf(
            Visualizer.Stargate3D, Visualizer.NebulaWarp, Visualizer.FrequencyPeaks,
            Visualizer.SilkPhase, Visualizer.CoronaHalo, Visualizer.Kaleidoscope,
            Visualizer.GalaxyDrift, Visualizer.Spectrogram, Visualizer.LaserGrid,
            Visualizer.FloatingDiscs3D, Visualizer.EmberFlow, Visualizer.PrismBloom
        )
        assertEquals(12, vibes.size)
        for (mode in vibes) {
            assertTrue(mode.audioReactive)
            assertTrue(mode.bands)
            assertEquals(mode, Visualizer.restore(mode.key))

            val trace = VisualTrace(mode)
            repeat(12) { step ->
                val v = DoubleArray(8) { band -> (0.2 + 0.6 * ((step + band) % 4) / 3.0).coerceIn(0.0, 1.0) }
                trace.sample(v)
            }
            assertEquals(12, trace.size)
            val multiFrame = trace.paths(0.5)
            assertTrue(multiFrame.isNotEmpty())
            for (path in multiFrame) {
                assertTrue(path.points.size > 1)
                assertTrue(path.width > 0.0)
                assertTrue(path.alpha in 0.0..1.0)
                assertTrue(path.fill in 0.0..1.0)
                for (pt in path.points) {
                    assertTrue(pt.x.isFinite() && pt.y.isFinite())
                    assertTrue(pt.x in 0.0..1000.0 && pt.y in 0.0..1000.0)
                }
            }

            trace.sample(null)
            trace.sample(DoubleArray(8) { if (it < 2) 0.95 else 0.05 })
            val bassHeavy = trace.paths()
            trace.sample(null)
            trace.sample(DoubleArray(8) { if (it >= 5) 0.95 else 0.05 })
            val trebleHeavy = trace.paths()
            assertNotEquals(bassHeavy, trebleHeavy)
        }

        val peaks = VisualTrace(Visualizer.FrequencyPeaks)
        repeat(10) { peaks.sample(DoubleArray(8) { 0.4 }) }
        assertEquals(10, peaks.paths().size)

        val waterfall = VisualTrace(Visualizer.Spectrogram)
        repeat(8) { waterfall.sample(DoubleArray(8) { 0.5 }) }
        assertEquals(8, waterfall.paths().size)
    }

    @Test fun visualPaletteAndSpeedRestoreAndExposeExpectedValues() {
        assertEquals(VisualPalette.Auto, VisualPalette.restore(null))
        assertEquals(VisualPalette.Auto, VisualPalette.restore("missing"))
        assertEquals(5, VisualPalette.entries.size)
        assertEquals(VisualPalette.entries.size, VisualPalette.entries.map { it.key }.distinct().size)
        assertNull(VisualPalette.Auto.primaryArgb)
        assertNull(VisualPalette.Auto.secondaryArgb)
        assertNull(VisualPalette.Auto.glowArgb)
        for (palette in VisualPalette.entries) {
            assertEquals(palette, VisualPalette.restore(palette.key))
            if (palette != VisualPalette.Auto) {
                assertNotNull(palette.primaryArgb)
                assertNotNull(palette.secondaryArgb)
                assertNotNull(palette.glowArgb)
            }
        }

        assertEquals(VisualSpeed.Normal, VisualSpeed.restore(null))
        assertEquals(VisualSpeed.Normal, VisualSpeed.restore("missing"))
        assertEquals(3, VisualSpeed.entries.size)
        assertEquals(VisualSpeed.entries.size, VisualSpeed.entries.map { it.key }.distinct().size)
        for (speed in VisualSpeed.entries) {
            assertEquals(speed, VisualSpeed.restore(speed.key))
        }
        assertEquals(0.6f, VisualSpeed.Chill.multiplier, 1e-6f)
        assertEquals(1.0f, VisualSpeed.Normal.multiplier, 1e-6f)
        assertEquals(1.5f, VisualSpeed.Energetic.multiplier, 1e-6f)
    }
}
