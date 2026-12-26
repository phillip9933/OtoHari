import XCTest
@testable import OtoHariCore

final class VisualizerTests: XCTestCase {
    func testLiveStylesHaveDistinctLabelsInEveryLanguage() {
        let modes = Visualizer.activeSignals
        XCTAssertEqual(modes.count, 16)
        for language in AppLanguage.allCases {
            XCTAssertEqual(Set(modes.map { $0.label(language) }).count, modes.count)
            for mode in modes { XCTAssertEqual(language == .en, mode.title == mode.label(language)) }
        }
    }

    func testLayoutButtonRestoresArtworkAndCyclesOnlyLiveStyles() {
        XCTAssertEqual(Visualizer.none.signal(last: .portableCD), .winampBars)
        XCTAssertEqual(Visualizer.deck.toggled(last: .radial, artwork: .none), .coronaHalo)
        XCTAssertEqual(Visualizer.stereo.toggled(last: .history, artwork: .portableCD), .none)
        XCTAssertEqual(Visualizer.aurora.toggled(last: .mirror, artwork: .prism), .none)
        XCTAssertEqual(Visualizer.history.signal(last: .mirror), .spectrogram)
        let signals = Visualizer.activeSignals
        XCTAssertEqual(signals.count, 16)
        XCTAssertEqual(Visualizer.allCases.count, 32)
        XCTAssertEqual(Set(Visualizer.allCases.map(\.rawValue)).count, Visualizer.allCases.count)
        XCTAssertEqual(signals.map(\.nextSignal), Array(signals.dropFirst()) + [.winampBars])
        XCTAssertEqual(Visualizer.none.nextSignal, .winampBars)
        XCTAssertEqual(Visualizer.spectrum.nextSignal, .phosphorScope)
    }

    func testOnlySignalsCanOverrideLayoutArtwork() {
        let playbackStyles = Set(Visualizer.activeSignals)
        XCTAssertEqual(Visualizer.activeSignals.count, playbackStyles.count)
        for mode in Visualizer.allCases {
            let resolved = mode.playbackMode
            XCTAssertTrue(resolved == .none || playbackStyles.contains(resolved))
            if mode.audioReactive {
                XCTAssertEqual(resolved, mode.upgraded)
                XCTAssertEqual(mode.toggled(last: .phosphorScope), .none)
            } else {
                XCTAssertEqual(resolved, .none)
                XCTAssertFalse(playbackStyles.contains(mode))
                XCTAssertEqual(mode.toggled(last: .phosphorScope), .phosphorScope)
            }
        }
        // Older global artwork selections never replace the tile, even after a toggle.
        var artwork = GridArtwork()
        artwork.style = "cassette"
        artwork.cassette = "deck"
        for deck in Visualizer.PickerGroup.artwork.styles {
            XCTAssertEqual(Visualizer.restore(deck.rawValue).playbackMode, .none)
            XCTAssertEqual(Visualizer.winampBars.toggled(last: .winampBars, artwork: deck), .none)
        }
        XCTAssertEqual(artwork.mode(nil), .deck)
        XCTAssertTrue(playbackStyles.contains(.floatingDiscs3D))
    }

    func testLegacyVisualizersUpgradeAndRestoreCleanly() {
        let legacyExpected: [(Visualizer, Visualizer)] = [
            (.stereo, .silkPhase),
            (.spectrum, .winampBars),
            (.mirror, .frequencyPeaks),
            (.radial, .coronaHalo),
            (.history, .spectrogram),
            (.aurora, .nebulaWarp),
            (.prism, .kaleidoscope)
        ]
        XCTAssertEqual(Visualizer.allCases.filter(\.isLegacy), legacyExpected.map(\.0))
        for (legacy, target) in legacyExpected {
            XCTAssertTrue(legacy.isLegacy)
            XCTAssertFalse(target.isLegacy)
            XCTAssertEqual(legacy.upgraded, target)
            XCTAssertEqual(Visualizer.restore(legacy.rawValue), target)
        }
        for mode in Visualizer.allCases where !mode.isLegacy {
            XCTAssertEqual(mode.upgraded, mode)
            XCTAssertEqual(Visualizer.restore(mode.rawValue), mode)
        }
        XCTAssertEqual(Visualizer.restore(nil), .none)
        XCTAssertEqual(Visualizer.restore("missing.visualizer"), .none)
        let visibleStyles = Visualizer.PickerGroup.allCases.flatMap(\.styles)
        XCTAssertTrue(visibleStyles.allSatisfy { !$0.isLegacy })
        // Picker groups and the cross-platform playback cycle have different orders.
        let reactive = visibleStyles.filter(\.audioReactive)
        XCTAssertEqual(reactive.count, 16)
        XCTAssertEqual(Set(reactive), Set(Visualizer.activeSignals))
        XCTAssertEqual(Visualizer.activeSignals.count, reactive.count)
        XCTAssertEqual(visibleStyles.count, 25)
    }

    func testSpoolsConserveTapeAndDiscKeepsItsOwnPeriod() {
        for step in 0...100 {
            let tape = TapeWind(Double(step) / 100)
            let frame = DeckMotion().advance(0.1, tape: tape)
            XCTAssertEqual(tape.supply * tape.supply + tape.takeup * tape.takeup, 115 * 115 + 69 * 69, accuracy: 1e-7)
            XCTAssertEqual(frame.first * tape.supply, frame.second * tape.takeup, accuracy: 1e-8)
            XCTAssertTrue((69...115).contains(tape.supply) && (69...115).contains(tape.takeup))
            XCTAssertEqual(frame.advance(.nan), frame)
            XCTAssertEqual(frame.advance(4, tape: tape), frame)
        }
        XCTAssertEqual(TapeWind(.nan).supply, 115)
        XCTAssertEqual(TapeWind(5).supply, 69)
        var frame = DeckMotion()
        for _ in 0..<11 { frame = frame.advance(0.1) }
        XCTAssertEqual(frame.first, 180, accuracy: 1e-7)
        XCTAssertEqual(frame.second, 0)
        XCTAssertEqual(Visualizer.allCases.filter { $0.cassette || $0.disc }.map { $0.rawValue },
                       ["tape.original", "tape.portable", "tape.deck", "cd.clear", "cd.portable"])
    }

    func testPlatterMotionAndArmFollowTheSameGeometryAsAndroid() {
        XCTAssertEqual(RecordSpeed.choices.count, 44)
        XCTAssertEqual(RecordSpeed.restore("missing").advance(350, seconds: 0.1), 10, accuracy: 1e-8)
        XCTAssertEqual(RecordSpeed.restore("off").advance(7, seconds: 1), 7, accuracy: 1e-8)
        XCTAssertEqual(RecordSpeed.restore("ludicrous").advance(0, seconds: 0.1), 108, accuracy: 1e-8)
        for step in 0...100 {
            let progress = Double(step) / 100
            let angle = RecordSpeed.armAngle(progress) * .pi / 180
            let x = 452 - 571 * sin(angle)
            let y = 571 * cos(angle) - 349
            XCTAssertEqual(hypot(x, y), 349 - 169 * progress, accuracy: 1e-6)
        }
        XCTAssertEqual(RecordSpeed.armAngle(0), RecordSpeed.armAngle(.nan))
    }

    func testAllDisplaysFollowRealValuesAndStayInsideTheCover() {
        for mode in Visualizer.allCases {
            var trace = VisualTrace(mode)
            let count = mode.bands ? 8 : 2
            XCTAssertTrue(trace.paths().isEmpty)
            for _ in 0..<50 { trace.sample(Array(repeating: 0, count: count)) }
            if mode == .none || mode.turntable || mode.cassette || mode.disc {
                XCTAssertEqual(trace.size, 0)
                XCTAssertTrue(trace.paths().isEmpty)
                continue
            }
            let silent = trace.paths().map(\.points)
            XCTAssertEqual(trace.size, 48)
            for _ in 0..<50 { trace.sample(Array(repeating: 1, count: count)) }
            XCTAssertNotEqual(silent, trace.paths().map(\.points))
            for line in trace.paths() {
                XCTAssertTrue((0...1).contains(line.alpha) && (0...1).contains(line.fill) && line.width > 0)
                XCTAssertGreaterThan(line.points.count, 1)
                for p in line.points {
                    XCTAssertTrue((0...1000).contains(p.x) && (0...1000).contains(p.y))
                }
            }
            let invalid: [[Double]?] = [nil, [], Array(repeating: .nan, count: count), Array(repeating: 1.1, count: count)]
            for bad in invalid {
                trace.sample(Array(repeating: 0, count: count))
                trace.sample(bad)
                XCTAssertTrue(trace.paths().isEmpty)
            }
        }
    }

    func testStereoUsesDecibelsAndBandsKeepTheirOwnScale() throws {
        var trace = VisualTrace(.stereo)
        trace.sample([0.001, 0.1])
        XCTAssertEqual(try XCTUnwrap(trace.paths()[1].points.last).x, 160, accuracy: 0.001)
        XCTAssertEqual(try XCTUnwrap(trace.paths()[3].points.last).x, 640, accuracy: 0.001)
        trace.sample([1.0, 0.1])
        XCTAssertEqual(try XCTUnwrap(trace.paths(blend: 0.5)[1].points.last).x, 520, accuracy: 0.001)
        var bands = VisualTrace(.mirror)
        bands.sample([1,0,0,0,0,0,0,0])
        XCTAssertEqual(try XCTUnwrap(bands.paths()[1].points.last).y, 111, accuracy: 0.001)
        XCTAssertEqual(try XCTUnwrap(bands.paths().last?.points.last).y, 505, accuracy: 0.001)
    }

    func testTrailsUseOnlyTheCurrentWindow() {
        var trace = VisualTrace(.aurora)
        for _ in 0..<14 { trace.sample(Array(repeating: 0.5, count: 8)) }
        XCTAssertEqual(trace.paths().count, 11)
        trace.sample(nil)
        trace.sample(Array(repeating: 0, count: 8))
        XCTAssertEqual(trace.paths().count, 1)
    }

    func testExistingRawValuesAndPickerGroupsRemainCompatible() {
        let legacyRawValues: [(Visualizer, String)] = [
            (.none, "none"), (.walnut, "vinyl.walnut"), (.studio, "vinyl.studio"), (.ivory, "vinyl.ivory"),
            (.tape, "tape.original"), (.portable, "tape.portable"), (.deck, "tape.deck"),
            (.clearCD, "cd.clear"), (.portableCD, "cd.portable"),
            (.stereo, "stereo"), (.spectrum, "spectrum"), (.mirror, "mirror"),
            (.radial, "radial"), (.history, "history"), (.aurora, "aurora"), (.prism, "prism")
        ]
        for (mode, raw) in legacyRawValues {
            XCTAssertEqual(mode.rawValue, raw)
            XCTAssertEqual(Visualizer(rawValue: raw), mode)
        }
        let added: [Visualizer] = [.winampBars, .phosphorScope, .plasmaFlow, .ambientHalo]
        for mode in added {
            XCTAssertTrue(mode.audioReactive)
            XCTAssertTrue(mode.bands)
            XCTAssertFalse(mode.tagline.isEmpty)
        }
        let vibes: [Visualizer] = [
            .stargate3D, .nebulaWarp, .frequencyPeaks, .silkPhase, .coronaHalo,
            .kaleidoscope, .galaxyDrift, .spectrogram, .laserGrid,
            .floatingDiscs3D, .emberFlow, .prismBloom
        ]
        let expectedVibeRaw: [(Visualizer, String)] = [
            (.stargate3D, "stargate.3d"), (.nebulaWarp, "nebula.warp"), (.frequencyPeaks, "frequency.peaks"),
            (.silkPhase, "silk.phase"), (.coronaHalo, "corona.halo"), (.kaleidoscope, "kaleidoscope"),
            (.galaxyDrift, "galaxy.drift"), (.spectrogram, "spectrogram"), (.laserGrid, "laser.grid"),
            (.floatingDiscs3D, "discs.3d"), (.emberFlow, "ember.flow"), (.prismBloom, "prism.bloom")
        ]
        for (mode, raw) in expectedVibeRaw {
            XCTAssertEqual(mode.rawValue, raw)
            XCTAssertEqual(Visualizer(rawValue: raw), mode)
            XCTAssertTrue(mode.audioReactive)
            XCTAssertTrue(mode.bands)
            XCTAssertEqual(mode.pickerGroup, .vibes)
            XCTAssertFalse(mode.tagline.isEmpty)
        }
        XCTAssertEqual(Visualizer.PickerGroup.allCases, [.artwork, .vibes, .retro, .modern])
        XCTAssertEqual(Visualizer.allCases.filter { $0.pickerGroup == .vibes }, vibes)
        XCTAssertEqual(Visualizer.PickerGroup.vibes.styles, vibes)
        XCTAssertEqual(Visualizer.PickerGroup.retro.styles, [.winampBars, .phosphorScope])
        XCTAssertEqual(Visualizer.PickerGroup.modern.styles, [.plasmaFlow, .ambientHalo])
        XCTAssertEqual(Visualizer.winampBars.pickerGroup, .retro)
        XCTAssertEqual(Visualizer.phosphorScope.pickerGroup, .retro)
        XCTAssertEqual(Visualizer.plasmaFlow.pickerGroup, .modern)
        XCTAssertEqual(Visualizer.ambientHalo.pickerGroup, .modern)
        for mode in Visualizer.allCases {
            XCTAssertFalse(mode.tagline.isEmpty)
            if mode.pickerGroup != .artwork {
                XCTAssertTrue(mode.audioReactive)
            }
        }
    }

    func testAudioEnergySplitsBassMidTrebleSafely() {
        let bassHeavy = AudioEnergy(bands: [1, 1, 0, 0, 0, 0, 0, 0])
        XCTAssertEqual(bassHeavy.bass, 1, accuracy: 1e-6)
        XCTAssertEqual(bassHeavy.mid, 0, accuracy: 1e-6)
        XCTAssertEqual(bassHeavy.treble, 0, accuracy: 1e-6)
        XCTAssertEqual(bassHeavy.overall, 0.25, accuracy: 1e-6)

        let trebleHeavy = AudioEnergy(bands: [0, 0, 0, 0, 0, 1, 1, 1])
        XCTAssertEqual(trebleHeavy.bass, 0, accuracy: 1e-6)
        XCTAssertEqual(trebleHeavy.treble, 1, accuracy: 1e-6)

        let clamped = AudioEnergy(bands: [.nan, 2.5, -1, 0.5, 0.5, 0.5, 0.5, 0.5])
        XCTAssertTrue((0...1).contains(clamped.bass))
        XCTAssertTrue((0...1).contains(clamped.overall))
        XCTAssertEqual(AudioEnergy(bands: []), AudioEnergy(bands: Array(repeating: 0, count: 8)))
    }

    func testPeakHoldMeterHoldsAndFallsWithGravity() {
        var meter = PeakHoldMeter(count: 16)
        for _ in 0..<10 {
            meter.update(bands: Array(repeating: 1.0, count: 8), dt: 0.05)
        }
        XCTAssertGreaterThan(meter.peaks[0], 0.9)

        // Immediately after dropping to silence, peaks remain held near the top.
        meter.update(bands: Array(repeating: 0.0, count: 8), dt: 0.05)
        let heldPeak = meter.peaks[0]
        XCTAssertGreaterThan(heldPeak, meter.bars[0])

        // After the hold window expires, gravity accelerates the peak downward.
        for _ in 0..<25 {
            meter.update(bands: Array(repeating: 0.0, count: 8), dt: 0.05)
        }
        XCTAssertLessThan(meter.peaks[0], heldPeak)
        XCTAssertGreaterThanOrEqual(meter.peaks[0], meter.bars[0])

        // Reduce motion snaps bars and peaks directly with no lingering hold.
        var reduced = PeakHoldMeter(count: 16)
        reduced.update(bands: Array(repeating: 0.8, count: 8), dt: 0.016, reducedMotion: true)
        XCTAssertEqual(reduced.peaks[0], reduced.bars[0], accuracy: 1e-6)
        reduced.update(bands: Array(repeating: 0.2, count: 8), dt: 0.016, reducedMotion: true)
        XCTAssertEqual(reduced.peaks[0], reduced.bars[0], accuracy: 1e-6)
    }

    func testNewVisualizersRespondToDynamicSpectrumShapes() {
        let bass = [1.0, 0.9, 0.2, 0.1, 0.0, 0.0, 0.0, 0.0]
        let treble = [0.0, 0.0, 0.0, 0.1, 0.2, 0.8, 0.95, 1.0]
        let modes = Visualizer.activeSignals
        XCTAssertEqual(modes.count, 16)
        for mode in modes {
            var bassTrace = VisualTrace(mode)
            var trebleTrace = VisualTrace(mode)
            for _ in 0..<12 {
                bassTrace.sample(bass)
                trebleTrace.sample(treble)
            }
            let bassPaths = bassTrace.paths()
            let treblePaths = trebleTrace.paths()
            XCTAssertFalse(bassPaths.isEmpty)
            XCTAssertFalse(treblePaths.isEmpty)
            XCTAssertNotEqual(bassPaths.map(\.points), treblePaths.map(\.points))
            for path in bassPaths + treblePaths {
                XCTAssertGreaterThan(path.points.count, 1)
                for pt in path.points {
                    XCTAssertTrue(pt.x.isFinite && pt.y.isFinite)
                    XCTAssertTrue((0...1000).contains(pt.x) && (0...1000).contains(pt.y))
                }
            }
        }
    }

    func testVisualPaletteAndSpeedPreferencesAndHelpers() {
        XCTAssertEqual(VisualPalette.preference, "otohari.player.visualizer-palette")
        XCTAssertEqual(VisualPalette.allCases, [.auto, .lime, .neon, .amber, .cyan])
        XCTAssertEqual(Set(VisualPalette.allCases.map(\.rawValue)).count, VisualPalette.allCases.count)
        XCTAssertEqual(Set(VisualPalette.allCases.map(\.title)).count, VisualPalette.allCases.count)

        let fallbackPrimary = (0.1, 0.2, 0.3)
        let fallbackSecondary = (0.4, 0.5, 0.6)
        XCTAssertNil(VisualPalette.auto.primaryRGB)
        XCTAssertNil(VisualPalette.auto.secondaryRGB)
        XCTAssertNil(VisualPalette.auto.lightColors)
        XCTAssertEqual(VisualPalette.auto.resolvedPrimaryRGB(fallback: fallbackPrimary).0, 0.1, accuracy: 1e-9)
        XCTAssertEqual(VisualPalette.auto.resolvedSecondaryRGB(fallback: fallbackSecondary).2, 0.6, accuracy: 1e-9)

        for palette in VisualPalette.allCases where palette != .auto {
            let primary = try? XCTUnwrap(palette.primaryRGB)
            let secondary = try? XCTUnwrap(palette.secondaryRGB)
            XCTAssertNotNil(primary)
            XCTAssertNotNil(secondary)
            if let primary, let secondary {
                for channel in [primary.0, primary.1, primary.2, secondary.0, secondary.1, secondary.2] {
                    XCTAssertTrue((0...1).contains(channel))
                }
            }
            XCTAssertFalse(palette.lightColors?.isEmpty ?? true)
            XCTAssertNotEqual(palette.resolvedPrimaryRGB(fallback: fallbackPrimary).0, -1)
        }
        for palette in VisualPalette.allCases {
            XCTAssertFalse(palette.title.isEmpty)
            let hl = palette.highlightRGB
            XCTAssertTrue((0...1).contains(hl.0) && (0...1).contains(hl.1) && (0...1).contains(hl.2))
        }

        XCTAssertEqual(VisualSpeed.preference, "otohari.player.visualizer-speed")
        XCTAssertEqual(VisualSpeed.allCases, [.chill, .normal, .energetic])
        XCTAssertEqual(Set(VisualSpeed.allCases.map(\.rawValue)).count, VisualSpeed.allCases.count)
        XCTAssertEqual(Set(VisualSpeed.allCases.map(\.title)).count, VisualSpeed.allCases.count)
        XCTAssertEqual(VisualSpeed.chill.multiplier, 0.6, accuracy: 1e-9)
        XCTAssertEqual(VisualSpeed.normal.multiplier, 1.0, accuracy: 1e-9)
        XCTAssertEqual(VisualSpeed.energetic.multiplier, 1.5, accuracy: 1e-9)
    }
}
