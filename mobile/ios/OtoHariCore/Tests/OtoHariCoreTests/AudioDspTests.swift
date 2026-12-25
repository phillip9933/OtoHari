import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class AudioDspTests: XCTestCase {
    func testSoundSettingsClampingAndMutation() {
        var settings = SoundSettings(
            levels: [20, -20, 0, 1, 2, 3, 4, 5, 6, 7],
            crossfeed: .natural,
            monoDownmix: false,
            balance: 2.5,
            replayGainPreampDB: 18.0,
            untaggedPreampDB: -18.0,
            preventClipping: true,
            skipSilence: true,
            silenceThresholdDB: -10.0,
            silenceMinMs: 50
        )
        XCTAssertEqual(settings.levels.first, 12)
        XCTAssertEqual(settings.levels[1], -12)
        XCTAssertEqual(settings.balance, 1.0)
        XCTAssertEqual(settings.replayGainPreampDB, 12.0)
        XCTAssertEqual(settings.untaggedPreampDB, -12.0)
        XCTAssertEqual(settings.silenceThresholdDB, -30.0)
        XCTAssertEqual(settings.silenceMinMs, 150)

        settings.balance = -3.0
        settings.replayGainPreampDB = .nan
        settings.untaggedPreampDB = .infinity
        settings.silenceThresholdDB = -90.0
        settings.silenceMinMs = 2000

        XCTAssertEqual(settings.balance, -1.0)
        XCTAssertEqual(settings.replayGainPreampDB, 0.0)
        XCTAssertEqual(settings.untaggedPreampDB, 0.0)
        XCTAssertEqual(settings.silenceThresholdDB, -60.0)
        XCTAssertEqual(settings.silenceMinMs, 1000)

        let nanBalance = SoundSettings(balance: .nan, silenceThresholdDB: .nan)
        XCTAssertEqual(nanBalance.balance, 0.0)
        XCTAssertEqual(nanBalance.silenceThresholdDB, -46.0)
    }

    func testSoundSettingsJSONRoundTripAndLegacyDefaults() throws {
        let original = SoundSettings(
            gain: .album,
            enabled: true,
            levels: [3, 2, 1, 0, -1, -2, 0, 1, 2, 3],
            crossfeed: .strong,
            monoDownmix: false,
            balance: -0.35,
            replayGainPreampDB: 4.5,
            untaggedPreampDB: -3.5,
            preventClipping: false,
            skipSilence: true,
            silenceThresholdDB: -52.0,
            silenceMinMs: 450
        )
        let data = try JSONEncoder().encode(original)
        let decoded = try JSONDecoder().decode(SoundSettings.self, from: data)
        XCTAssertEqual(decoded, original)

        let legacyData = Data(#"{"gain":"Track","enabled":true}"#.utf8)
        let legacy = try JSONDecoder().decode(SoundSettings.self, from: legacyData)
        XCTAssertEqual(legacy.gain, .track)
        XCTAssertTrue(legacy.enabled)
        XCTAssertEqual(legacy.crossfeed, .off)
        XCTAssertFalse(legacy.monoDownmix)
        XCTAssertEqual(legacy.balance, 0.0)
        XCTAssertEqual(legacy.replayGainPreampDB, 0.0)
        XCTAssertEqual(legacy.untaggedPreampDB, 0.0)
        XCTAssertTrue(legacy.preventClipping)
        XCTAssertFalse(legacy.skipSilence)
        XCTAssertEqual(legacy.silenceThresholdDB, -46.0)
        XCTAssertEqual(legacy.silenceMinMs, 300)

        let outOfRangeData = Data(#"{"balance":4.0,"replayGainPreampDB":-20.0,"silenceThresholdDB":-12.0,"silenceMinMs":5000}"#.utf8)
        let clamped = try JSONDecoder().decode(SoundSettings.self, from: outOfRangeData)
        XCTAssertEqual(clamped.balance, 1.0)
        XCTAssertEqual(clamped.replayGainPreampDB, -12.0)
        XCTAssertEqual(clamped.silenceThresholdDB, -30.0)
        XCTAssertEqual(clamped.silenceMinMs, 1000)
    }

    func testReplayGainTaggedUntaggedPreampAndPeakHeadroomMath() {
        let tagged = Loudness(trackGain: -6.0206, trackPeak: 0.8, albumGain: -3.0, albumPeak: 0.5)
        XCTAssertEqual(tagged.factor(.off, replayGainPreampDB: 6, untaggedPreampDB: -6, preventClipping: true), 1.0)

        // -6.0206 dB + 6.0206 dB preamp = 0 dB -> scale 1.0 (below 1 / 0.8 = 1.25 peak limit)
        XCTAssertEqual(tagged.factor(.track, replayGainPreampDB: 6.0206, untaggedPreampDB: 0, preventClipping: true),
                       1.0, accuracy: 0.0001)

        // -6.0206 dB + 12 dB preamp = +5.9794 dB (~1.99 scale), capped at 1 / 0.8 = 1.25 when preventClipping is on
        XCTAssertEqual(tagged.factor(.track, replayGainPreampDB: 12, untaggedPreampDB: 0, preventClipping: true),
                       1.25, accuracy: 0.0001)

        // With preventClipping disabled, positive preamp ignores peak headroom cap
        XCTAssertEqual(tagged.factor(.track, replayGainPreampDB: 12, untaggedPreampDB: 0, preventClipping: false),
                       pow(10, (-6.0206 + 12.0) / 20.0), accuracy: 0.0001)

        // Album mode uses album gain & album peak
        XCTAssertEqual(tagged.factor(.album, replayGainPreampDB: 12, untaggedPreampDB: 0, preventClipping: true),
                       2.0, accuracy: 0.0001)

        // Untagged track uses untaggedPreampDB when ReplayGain is Track or Album
        let untagged = Loudness()
        XCTAssertEqual(untagged.factor(.track, replayGainPreampDB: 6, untaggedPreampDB: -6.0206, preventClipping: true),
                       0.5, accuracy: 0.0001)
        XCTAssertEqual(untagged.factor(.album, replayGainPreampDB: 6, untaggedPreampDB: 6.0206, preventClipping: true),
                       2.0, accuracy: 0.0001)

        let settings = SoundSettings(gain: .track, replayGainPreampDB: 12, untaggedPreampDB: -6.0206, preventClipping: true)
        XCTAssertEqual(settings.gainFactor(for: tagged), 1.25, accuracy: 0.0001)
        XCTAssertEqual(settings.gainFactor(for: untagged), 0.5, accuracy: 0.0001)
    }

    func testCrossfeedMonoAndBalanceParameterResolution() {
        let off = SoundSettings(crossfeed: .off).crossfeedParameters
        XCTAssertFalse(off.isActive)
        XCTAssertEqual(off.directLevel, 1.0)
        XCTAssertEqual(off.feedLevel, 0.0)

        let subtle = SoundSettings(crossfeed: .subtle).crossfeedParameters
        let natural = SoundSettings(crossfeed: .natural).crossfeedParameters
        let strong = SoundSettings(crossfeed: .strong).crossfeedParameters
        XCTAssertTrue(subtle.isActive && natural.isActive && strong.isActive)
        XCTAssertLessThan(subtle.feedLevel, natural.feedLevel)
        XCTAssertLessThan(natural.feedLevel, strong.feedLevel)
        XCTAssertEqual(subtle.directLevel + subtle.feedLevel, 1.0, accuracy: 1e-9)
        XCTAssertEqual(natural.directLevel + natural.feedLevel, 1.0, accuracy: 1e-9)
        XCTAssertEqual(strong.directLevel + strong.feedLevel, 1.0, accuracy: 1e-9)

        // Mono downmix automatically bypasses crossfeed
        let monoCrossfeed = SoundSettings(crossfeed: .strong, monoDownmix: true).crossfeedParameters
        XCTAssertFalse(monoCrossfeed.isActive)
        XCTAssertEqual(monoCrossfeed.feedLevel, 0.0)
        XCTAssertEqual(monoCrossfeed.directLevel, 1.0)

        let center = SoundSettings(balance: 0).balanceParameters
        XCTAssertFalse(center.isActive)
        XCTAssertEqual(center.leftGain, 1.0)
        XCTAssertEqual(center.rightGain, 1.0)

        let left = SoundSettings(balance: -0.5).balanceParameters
        XCTAssertTrue(left.isActive)
        XCTAssertEqual(left.leftGain, 1.0, accuracy: 1e-9)
        XCTAssertEqual(left.rightGain, 0.5, accuracy: 1e-9)

        let right = SoundSettings(balance: 0.75).balanceParameters
        XCTAssertTrue(right.isActive)
        XCTAssertEqual(right.leftGain, 0.25, accuracy: 1e-9)
        XCTAssertEqual(right.rightGain, 1.0, accuracy: 1e-9)
    }

    func testSilenceScannerAndSkipAction() {
        var scanner = SilenceScanner(thresholdDB: -46, minMs: 300, windowSeconds: 0.05)
        let rate = 1000.0
        func appendFrames(seconds: Double, amplitude: Float) {
            let count = Int((seconds * rate).rounded()) * 2
            let buffer = [Float](repeating: amplitude, count: count)
            buffer.withUnsafeBufferPointer { ptr in
                scanner.addSamples(ptr, rate: rate, channels: 2)
            }
        }
        appendFrames(seconds: 1.0, amplitude: 0.4)
        appendFrames(seconds: 0.6, amplitude: 0.001)  // -60 dBFS, exceeds 300 ms
        appendFrames(seconds: 1.0, amplitude: 0.4)
        appendFrames(seconds: 0.15, amplitude: 0.001) // below 300 ms min duration
        appendFrames(seconds: 1.0, amplitude: 0.4)
        appendFrames(seconds: 0.5, amplitude: 0.0005) // trailing silence

        let spans = scanner.finish()
        XCTAssertEqual(spans.count, 2)
        XCTAssertEqual(spans[0].start, 1.0, accuracy: 0.06)
        XCTAssertEqual(spans[0].end, 1.6, accuracy: 0.06)
        XCTAssertEqual(spans[1].start, 3.75, accuracy: 0.06)
        XCTAssertEqual(spans[1].end, 4.25, accuracy: 0.06)

        let mid = SilenceScanner.skipAction(at: 1.1, duration: 4.25, spans: spans, minMs: 300, lastSkippedEnd: nil)
        if case .seek(let target)? = mid {
            XCTAssertEqual(target, 1.56, accuracy: 0.06)
        } else {
            XCTFail("Expected seek past mid-track silence, got \(String(describing: mid))")
        }

        XCTAssertNil(SilenceScanner.skipAction(at: 1.55, duration: 4.25, spans: spans, minMs: 300, lastSkippedEnd: 1.6))

        let trailing = SilenceScanner.skipAction(at: 3.8, duration: 4.25, spans: spans, minMs: 300, lastSkippedEnd: 1.6)
        if case .advanceToEnd(let endTarget)? = trailing {
            XCTAssertGreaterThan(endTarget, 4.1)
        } else {
            XCTFail("Expected advanceToEnd for trailing silence, got \(String(describing: trailing))")
        }
    }

    func testSignalPathDSPSummaryReporting() {
        let bypassed = SoundSettings().signalPathSummary(speed: 1.0)
        XCTAssertFalse(bypassed.active)
        XCTAssertTrue(bypassed.activeStages.isEmpty)
        XCTAssertEqual(bypassed.headline, "Bit-untouched bypass")

        let crossfeedOnly = SoundSettings(crossfeed: .natural).signalPathSummary(speed: 1.0)
        XCTAssertTrue(crossfeedOnly.active)
        XCTAssertEqual(crossfeedOnly.activeStages.map(\.id), ["crossfeed", "limiter"])

        let monoWithCrossfeed = SoundSettings(crossfeed: .strong, monoDownmix: true).signalPathSummary(speed: 1.0)
        XCTAssertTrue(monoWithCrossfeed.active)
        XCTAssertFalse(monoWithCrossfeed.activeStages.contains { $0.id == "crossfeed" })
        XCTAssertEqual(monoWithCrossfeed.stages.first(where: { $0.id == "crossfeed" })?.value, "Bypassed (Mono)")
        XCTAssertTrue(monoWithCrossfeed.activeStages.contains { $0.id == "mono" })

        let full = SoundSettings(
            gain: .track,
            enabled: true,
            levels: SoundSettings.presets[1].levels,
            crossfeed: .subtle,
            monoDownmix: false,
            balance: -0.25,
            replayGainPreampDB: 3.0,
            untaggedPreampDB: -2.0,
            preventClipping: true,
            skipSilence: true,
            silenceThresholdDB: -48,
            silenceMinMs: 350
        ).signalPathSummary(speed: 1.25)
        XCTAssertTrue(full.active)
        let activeIDs = Set(full.activeStages.map(\.id))
        XCTAssertEqual(activeIDs, ["speed", "crossfeed", "balance", "equalizer", "gain", "preamp", "limiter", "silence"])
    }

    #if canImport(Network) && canImport(Combine)
    @MainActor func testPlaybackPreferencesPersistsAudioDspSettings() throws {
        let suite = "dsp-prefs-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }

        let prefs = PlaybackPreferences(defaults: defaults)
        prefs.setCrossfeed(.natural)
        prefs.setMonoDownmix(true)
        prefs.setBalance(0.4)
        prefs.setReplayGainPreamp(3.5)
        prefs.setUntaggedPreamp(-4.0)
        prefs.setPreventClipping(false)
        prefs.setSkipSilence(true)
        prefs.setSilenceThreshold(-50)
        prefs.setSilenceMinMs(400)

        let restored = PlaybackPreferences(defaults: defaults)
        XCTAssertEqual(restored.sound.crossfeed, .natural)
        XCTAssertTrue(restored.sound.monoDownmix)
        XCTAssertEqual(restored.sound.balance, 0.4, accuracy: 1e-9)
        XCTAssertEqual(restored.sound.replayGainPreampDB, 3.5, accuracy: 1e-9)
        XCTAssertEqual(restored.sound.untaggedPreampDB, -4.0, accuracy: 1e-9)
        XCTAssertFalse(restored.sound.preventClipping)
        XCTAssertTrue(restored.sound.skipSilence)
        XCTAssertEqual(restored.sound.silenceThresholdDB, -50, accuracy: 1e-9)
        XCTAssertEqual(restored.sound.silenceMinMs, 400)

        restored.resetDsp()
        let afterReset = PlaybackPreferences(defaults: defaults)
        XCTAssertEqual(afterReset.sound, SoundSettings())
    }
    #endif
}
