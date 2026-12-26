import XCTest
@testable import OtoHariCore
@testable import OtoHariListening

final class VisualizerTests: XCTestCase {
    func testLiveStylesHaveDistinctLabelsInEveryLanguage() {
        let modes = Visualizer.activeSignals
        XCTAssertEqual(modes.count, 25)
        for language in AppLanguage.allCases {
            XCTAssertEqual(Set(modes.map { $0.label(language) }).count, modes.count)
            XCTAssertNotEqual(Visualizer.PickerGroup.modern.label(language), Visualizer.PickerGroup.retro.label(language))
            for mode in modes { XCTAssertEqual(mode.title, mode.label(language)) }
        }
    }

    func testLayoutButtonRestoresArtworkAndCyclesOnlyLiveStyles() {
        XCTAssertEqual(Visualizer.none.signal(last: .portableCD), .silkPhase)
        XCTAssertEqual(Visualizer.deck.toggled(last: .radial, artwork: .none), .coronaHalo)
        XCTAssertEqual(Visualizer.stereo.toggled(last: .history, artwork: .portableCD), .none)
        XCTAssertEqual(Visualizer.aurora.toggled(last: .mirror, artwork: .prism), .none)
        XCTAssertEqual(Visualizer.history.signal(last: .mirror), .spectrogram)
        let signals = Visualizer.activeSignals
        XCTAssertEqual(signals.count, 25)
        XCTAssertEqual(Visualizer.allCases.count, 41)
        XCTAssertEqual(Set(Visualizer.allCases.map(\.rawValue)).count, Visualizer.allCases.count)
        XCTAssertEqual(signals.map(\.nextSignal), Array(signals.dropFirst()) + [.silkPhase])
        XCTAssertEqual(Visualizer.none.nextSignal, .silkPhase)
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
        let reactive = visibleStyles.filter(\.audioReactive)
        XCTAssertEqual(reactive.count, 25)
        XCTAssertEqual(Set(reactive), Set(Visualizer.activeSignals))
        XCTAssertEqual(Visualizer.activeSignals.count, reactive.count)
        XCTAssertEqual(visibleStyles.count, 34)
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
        let expected = [
            "silk.phase", "kaleidoscope", "galaxy.drift", "ambientHalo", "tidal.echo", "discs.3d", "nebula.warp",
            "clockwork.iris", "ember.flow", "corona.halo", "prism.bloom", "laser.grid", "butterfly.effect",
            "polar.lights", "lotus.temple", "winampBars", "phosphorScope", "twin.vu", "frequency.peaks",
            "star.flight", "plasmaFlow", "stargate.3d", "dot.cyclone", "frequency.ring", "spectrogram"
        ]
        let immersive = Visualizer.PickerGroup.modern.styles
        let retro = Visualizer.PickerGroup.retro.styles
        XCTAssertEqual(immersive.count, 15)
        XCTAssertEqual(retro.count, 10)
        XCTAssertEqual(immersive + retro, Visualizer.activeSignals)
        XCTAssertEqual(Visualizer.activeSignals.map(\.rawValue), expected)
        XCTAssertEqual(Visualizer.activeSignals.map(\.sceneIndex), (0..<25).map { Optional($0) })
        for (index, key) in expected.enumerated() {
            let mode = Visualizer.restore(key)
            XCTAssertTrue(mode.audioReactive && mode.bands)
            XCTAssertEqual(mode.sceneIndex, index)
            XCTAssertTrue(mode.canvasFallback.audioReactive && mode.canvasFallback.bands)
        }
        XCTAssertTrue(Visualizer.PickerGroup.artwork.styles.allSatisfy { $0.sceneIndex == nil })
    }

    func testSceneResourcesMatchEveryStyle() throws {
        let source = try XCTUnwrap(Bundle.module.url(forResource: "scenes", withExtension: "msl", subdirectory: "VisualScenes"))
        let shader = try String(contentsOf: source, encoding: .utf8)
        for name in ["sceneVertex", "sceneFragment", "scenePresent"] {
            XCTAssertTrue(shader.contains(name))
        }
        var frames = Set<Data>()
        for scene in Visualizer.activeSignals.indices {
            let url = try XCTUnwrap(Bundle.module.url(forResource: "\(scene)", withExtension: "png", subdirectory: "VisualScenes"))
            let frame = try Data(contentsOf: url)
            XCTAssertTrue(frame.starts(with: [0x89, 0x50, 0x4e, 0x47]))
            XCTAssertTrue(frames.insert(frame).inserted, "Duplicate preview for scene \(scene)")
        }
    }

    #if canImport(MetalKit)
    func testAllScenePipelinesCompileOnMetal() throws {
        guard ScenePipelines.device != nil else { throw XCTSkip("No Metal device on this host") }
        for index in Visualizer.activeSignals.indices {
            XCTAssertNotNil(ScenePipelines(scene: index), Visualizer.activeSignals[index].title)
        }
    }
    #endif

    func testScenePulseAndMotionFollowSignalAndRespectReduceMotion() {
        var frame = VisualSceneFrame()
        let lows = [1.0, 1, 0, 0, 0, 0, 0, 0]
        let highs = [0.0, 0, 0, 0, 0, 0, 1, 1]
        func next(_ bands: [Double], reduced: Bool = false, palette: VisualPalette = .auto) {
            frame.step(width: 720, height: 480, dt: 0.1, samples: bands,
                       palette: palette, accent: SIMD3(0.25, 0.75, 1),
                       speed: .normal, reduced: reduced, hasPrevious: true)
        }
        next(lows)
        XCTAssertEqual(frame.uniforms.count * MemoryLayout<SIMD4<Float>>.stride, 160)
        XCTAssertEqual(frame.uniforms[0].w, 0.08)
        let attack = 1 - pow(Float(0.52), 4)
        XCTAssertEqual(frame.uniforms[1], SIMD4(attack, 0, 0, 0.45 * attack))
        XCTAssertEqual(frame.uniforms[2].x, 1)
        XCTAssertLessThan(frame.uniforms[2].y, 0.1)
        XCTAssertEqual(frame.uniforms[2].z, 0)
        XCTAssertEqual(frame.uniforms[2].w, 1)
        XCTAssertEqual(frame.uniforms[5], SIMD4(0.25, 0.75, 1, 0))
        for _ in 0..<8 { next(highs, palette: .lime) }
        XCTAssertEqual(frame.uniforms[1].z, 2.0 / 3.0, accuracy: 0.001)
        XCTAssertGreaterThan(frame.uniforms[2].y, 0.9)
        XCTAssertLessThan(frame.uniforms[2].x, 1)
        XCTAssertEqual(frame.uniforms[2].z, 1)
        let elapsed = frame.uniforms[0].z
        XCTAssertGreaterThan(elapsed, 0)
        next(lows, reduced: true)
        XCTAssertEqual(frame.uniforms[0].z, elapsed)
        XCTAssertEqual(frame.uniforms[2].w, 0)
        XCTAssertEqual(frame.uniforms[5].w, 1)
        next(Array(repeating: .nan, count: 8), reduced: true)
        XCTAssertEqual(frame.uniforms[2].y, 0.5)
        XCTAssertEqual(frame.uniforms[1], .zero)
    }

    func testPeakParadeCapsHoldThenDecayAcrossAllEightBands() {
        var frame = VisualSceneFrame()
        func advance(_ sample: Double, reduced: Bool = false) {
            frame.step(width: 500, height: 500, dt: 0.05,
                       samples: Array(repeating: sample, count: 8), palette: .auto, accent: .zero,
                       speed: .energetic, reduced: reduced, hasPrevious: true)
        }
        advance(1)
        let peak = 1 - pow(Float(0.52), 3)
        for _ in 0..<3 { advance(0) }
        XCTAssertEqual(frame.uniforms[8], SIMD4(repeating: peak))
        XCTAssertEqual(frame.uniforms[9], SIMD4(repeating: peak))
        advance(0)
        XCTAssertEqual(frame.uniforms[8].x, peak - 0.62 * 0.02, accuracy: 0.0001)
        for _ in 0..<2 { advance(0) }
        XCTAssertEqual(frame.uniforms[9].w, peak - 0.62 * 0.12, accuracy: 0.0001)
        advance(1)
        XCTAssertEqual(frame.uniforms[9], frame.uniforms[4])
        advance(0.2, reduced: true)
        XCTAssertEqual(frame.uniforms[8], frame.uniforms[3])
        XCTAssertEqual(frame.uniforms[9], frame.uniforms[4])
    }

    func testSceneWorkSizeKeepsAspectAndRespectsBudget() {
        let wide = VisualSceneFrame.size(width: 2560, height: 1440, limit: 768)
        XCTAssertEqual(wide.width, 768)
        XCTAssertEqual(wide.height, 432)
        let tall = VisualSceneFrame.size(width: 900, height: 1800, limit: 256)
        XCTAssertEqual(tall.width, 128)
        XCTAssertEqual(tall.height, 256)
        XCTAssertEqual(VisualSceneFrame.size(width: 0, height: 0, limit: 256).width, 1)
        XCTAssertEqual(VisualSceneFrame.size(width: 42, height: 42, limit: 256).width, 42)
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
        XCTAssertEqual(modes.count, 25)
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
