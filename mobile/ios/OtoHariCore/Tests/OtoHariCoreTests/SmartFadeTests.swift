import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class SmartFadeTests: XCTestCase {
    func testCountdownLeavesHeadroomAtFastPlayback() {
        for (speed, expected) in [(Float(0.5), UInt64(300)), (1, 300), (1.5, 200), (2, 150)] {
            XCTAssertEqual(SmartFade.countdownDelay(remainingMs: 600, speed: speed), expected)
        }
        XCTAssertEqual(SmartFade.countdownDelay(remainingMs: 1, speed: 2), 5)
        XCTAssertEqual(SmartFade.countdownDelay(remainingMs: 9000, speed: 2), 500)
    }

    private func edge(_ soft: Int, _ peak: Double = 0.2, seconds: Double = 90, silent: Int = 0,
                      silence: Double = 0, level: Double = 0.02, body: Double = 0.15) -> SmartFade.Edge {
        let intro = Array(repeating: silence, count: silent) + Array(repeating: level, count: soft)
        let levels = intro + Array(repeating: body, count: max(0, 80 - intro.count))
        return SmartFade.Edge(levels: levels, peaks: Array(repeating: peak, count: levels.count), duration: seconds)
    }

    func testOnlyRealQuietEdgesQualify() {
        XCTAssertNil(SmartFade(tail: edge(0), head: edge(0), maximum: 8000))
        XCTAssertNil(SmartFade(tail: edge(1), head: edge(3), maximum: 8000))
        XCTAssertNil(SmartFade(tail: edge(6), head: edge(6), maximum: 0))
        XCTAssertEqual(SmartFade(tail: edge(4), head: edge(3), maximum: 8000)?.overlap, 700)
        XCTAssertEqual(SmartFade(tail: edge(8, seconds: 1), head: edge(4), maximum: 8000)?.overlap, 500)
        XCTAssertEqual(SmartFade(tail: edge(30), head: edge(30), maximum: 2000)?.overlap, 2000)
        XCTAssertEqual(edge(80, level: 0.06).cue(.init()).soft, 0)
        XCTAssertNil(SmartFade(tail: edge(2), head: edge(3), maximum: 8000, incoming: .init(gain: .nan)))
        XCTAssertNil(SmartFade(tail: edge(5, .nan), head: edge(5), maximum: 8000))
        XCTAssertNil(SmartFade(tail: edge(5, seconds: 0), head: edge(5), maximum: 8000))
    }

    func testServerBodyAndPlaybackGainIdentifyAudibleEdges() {
        let boosted = edge(80, level: 0.05).cue(.init(gain: 2, trackGainDB: 6))
        XCTAssertEqual(boosted.silence, 0)
        XCTAssertEqual(boosted.soft, 0)
        let loud = edge(30, level: 0.08, body: 0.4).cue(.init(gain: 0.316, trackGainDB: -10))
        XCTAssertEqual(loud.silence, 0)
        XCTAssertEqual(loud.soft, 3000)
        let ambient = edge(80, level: 0.03)
        XCTAssertEqual(ambient.cue(.init(gain: 0.5, trackGainDB: -6)).soft, 8000)
        XCTAssertEqual(ambient.cue(.init(gain: 1, trackGainDB: -6)).soft, 8000)
        XCTAssertEqual(ambient.cue(.init(gain: 1, trackGainDB: .nan)).soft, 0)
        XCTAssertEqual(edge(0, silent: 1, silence: 0.001).cue(.init(gain: 2)).silence, 0)
    }

    func testOnlyDeadAirIsSkippedAndSafetyLimitsIncludeTrims() throws {
        let a = edge(20, silent: 12, silence: 0.0005)
        let b = edge(20, silent: 15, silence: 0.0002)
        XCTAssertEqual(a.cue(.init()).soft, 2000)
        XCTAssertEqual(b.cue(.init()).soft, 2000)
        let plan = try XCTUnwrap(SmartFade(tail: a, head: b, maximum: 8000))
        XCTAssertEqual(plan.tailSilence, 1200)
        XCTAssertEqual(plan.headStart, 1500)
        XCTAssertEqual(plan.overlap, 4000)
        XCTAssertEqual(plan.startBeforeEnd, 5200)
        XCTAssertFalse(plan.inTime(duration: 90, remaining: 6, manual: 0))
        XCTAssertTrue(plan.inTime(duration: 90, remaining: 6.3, manual: 0))
        let trimmed = try XCTUnwrap(SmartFade(tail: edge(0, silent: 6), head: edge(0, silent: 4), maximum: 8000))
        XCTAssertEqual(trimmed.headStart, 400)
        XCTAssertEqual(trimmed.startBeforeEnd, 620)
        XCTAssertEqual(trimmed.overlap, 20)
        XCTAssertEqual(trimmed.mixDelay(elapsed: 0, speed: 2), 3)
        XCTAssertEqual(trimmed.mixDelay(elapsed: 0, speed: 1), 5)
        XCTAssertNil(SmartFade(tail: edge(0, silent: 1), head: edge(0), maximum: 8000))
        XCTAssertEqual(edge(0, seconds: 4, silent: 12).cue(.init()).silence, 900)
        let window = try XCTUnwrap(SmartFade(tail: edge(45, silent: 15), head: edge(30), maximum: 8000))
        XCTAssertEqual(window.overlap, 6500)
    }

    func testSoftToSoftPreservesFullIntroAndOutro() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(40), head: edge(30), maximum: 8000))
        XCTAssertEqual(plan.overlap, 7000)
        for time in [200, 5500] {
            XCTAssertEqual(plan.envelope(played: time, anchor: 0), .init(tail: 1, head: 1, ceiling: 1))
        }
        let middle = plan.envelope(played: 6250, anchor: 0)
        XCTAssertEqual(middle.tail, 0.7071, accuracy: 0.001)
        XCTAssertEqual(middle.head, 1)
        XCTAssertEqual(plan.envelope(played: 7000, anchor: 0), .incoming)
    }

    func testSoftToPunchyProtectsOpeningTransient() throws {
        let levels = Array(repeating: 0.01, count: 25) + Array(repeating: 0.028, count: 15) + Array(repeating: 0.15, count: 40)
        let tail = SmartFade.Edge(levels: levels, peaks: levels, duration: 90)
        let plan = try XCTUnwrap(SmartFade(tail: tail, head: edge(0), maximum: 8000))
        XCTAssertEqual(plan.overlap, 2500)
        let early = plan.envelope(played: 50, anchor: 0)
        XCTAssertEqual(early.head, 1)
        XCTAssertGreaterThan(early.tail, 0.99)
        XCTAssertEqual(plan.envelope(played: 1250, anchor: 0).tail, 0.7071, accuracy: 0.001)
        XCTAssertEqual(plan.envelope(played: 2500, anchor: 0), .incoming)
    }

    func testHardEndingAgainstSoftIntroOnlyTapersAtEnd() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(0), head: edge(40), maximum: 8000))
        XCTAssertEqual(plan.overlap, 3500)
        XCTAssertEqual(plan.envelope(played: 200, anchor: 0), .init(tail: 1, head: 1, ceiling: 1))
        XCTAssertEqual(plan.envelope(played: 3200, anchor: 0).tail, 1)
        XCTAssertEqual(plan.envelope(played: 3375, anchor: 0).tail, 0.7071, accuracy: 0.001)
        XCTAssertEqual(plan.envelope(played: 3500, anchor: 0), .incoming)
    }

    func testPeakCeilingReadsOnlyLocalBinsAndReleasesGradually() throws {
        let peaks = Array(repeating: 0.10, count: 30) + Array(repeating: 0.98, count: 50)
        let a = SmartFade.Edge(levels: edge(20).levels, peaks: peaks, duration: 90)
        var plan = try XCTUnwrap(SmartFade(tail: a, head: edge(20, 0.1), maximum: 8000))
        let quiet = plan.blend(elapsed: 1500, headElapsed: 1500, uptimeMs: 1500, available: true,
                               playing: true, outgoingGain: 1, incomingGain: 1)
        XCTAssertEqual(quiet.ceiling, 1)
        XCTAssertEqual(a.peak(at: 2900, gain: 1), 0.98)
        XCTAssertEqual(a.peak(at: 2800, gain: 1), 0.10)
        var limiter = SmartFade.Limiter()
        for time in [15, 30, 45] {
            XCTAssertEqual(limiter.ceiling(peak: 2 * 0.95 * 0.707, uptimeMs: time), 0.744, accuracy: 0.001)
        }
        let first = limiter.ceiling(peak: 0.2, uptimeMs: 60)
        XCTAssertGreaterThan(first, 0.744)
        XCTAssertLessThan(first, 0.8)
        XCTAssertEqual(limiter.ceiling(peak: 0.2, uptimeMs: 495), 0.988, accuracy: 0.002)
    }

    func testSpeedDeadlineAndNonPositiveAnchoredLength() throws {
        for (speed, expected) in [(Float(0.5), UInt64(50)), (1, 50), (1.5, 33), (2, 25)] {
            XCTAssertEqual(SmartFade.countdownDelay(remainingMs: 100, speed: speed), expected)
        }
        XCTAssertEqual(SmartFade.overshoot(speed: 1), 80)
        XCTAssertEqual(SmartFade.overshoot(speed: 1.75), 88)
        XCTAssertEqual(SmartFade.overshoot(speed: 2), 100)
        let plan = try XCTUnwrap(SmartFade(tail: edge(2), head: edge(2), maximum: 8000))
        for anchor in [400, 401] { XCTAssertEqual(plan.envelope(played: -10, anchor: anchor), .incoming) }
    }

    func testKeepManualRampsUntilStandbyAndProcessingAreReady() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(5), head: edge(5), maximum: 2000))
        func prepare(_ remaining: Double, decoder: Bool = true, mix: Bool = true) -> SmartFade.Preparation {
            plan.preparation(duration: 90, remaining: remaining, manual: 4000, decoderReady: decoder, mixReady: mix)
        }
        XCTAssertEqual(prepare(8, decoder: false), .wait)
        XCTAssertEqual(prepare(7, mix: false), .wait)
        XCTAssertEqual(prepare(6), .arm)
        XCTAssertEqual(prepare(5), .skip)
        XCTAssertEqual(prepare(3, mix: false), .skip)
        XCTAssertEqual(prepare(.nan), .skip)
    }

    func testProtectedManualRampsNeverStackWithSmartFadeIncludingSilence() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(30, silent: 10), head: edge(30, silent: 20), maximum: 8000))
        let pair = TrackFades(8000, 8000)
        let a = FadeWindow(pair, duration: 16, keepTail: true)
        let b = FadeWindow(pair, duration: 16, keepIntro: true)
        XCTAssertEqual(a.end, a.tailStart)
        XCTAssertEqual(b.introEnd, 0)
        XCTAssertGreaterThanOrEqual(a.end - Int64(plan.startBeforeEnd * 1000), a.introEnd)
        XCTAssertLessThanOrEqual(Int64((plan.headStart + plan.overlap) * 1000), b.tailStart)
    }

    func testTimingJitterStallsAndUnavailableTail() throws {
        var plan = try XCTUnwrap(SmartFade(tail: edge(5), head: edge(5), maximum: 8000))
        XCTAssertTrue(plan.inTime(duration: 90, remaining: 15, manual: 8000))
        XCTAssertFalse(plan.inTime(duration: 90, remaining: 8.5, manual: 8000))
        XCTAssertFalse(plan.inTime(duration: 85, remaining: 15, manual: 8000))
        func read(_ time: Int, _ playing: Bool, available: Bool = true) -> SmartFade.Levels {
            plan.blend(elapsed: time, headElapsed: max(0, time - 400), uptimeMs: time, available: available, playing: playing, outgoingGain: 1, incomingGain: 1)
        }
        XCTAssertEqual(read(300, false), .outgoing)
        XCTAssertEqual(read(400, true), .outgoing)
        let middle = read(700, true)
        XCTAssertEqual(middle.head, 1)
        XCTAssertEqual(read(670, true), middle)
        XCTAssertEqual(read(720, false), middle)
        XCTAssertEqual(read(740, false, available: false), .incoming)
        XCTAssertEqual(read(1000, true), .incoming)
    }

    func testPlayingWithoutMediaTimeDoesNotFadeOutTheOnlyMovingDeck() throws {
        var plan = try XCTUnwrap(SmartFade(tail: edge(5), head: edge(5), maximum: 2000))
        func read(_ time: Int, _ head: Int) -> SmartFade.Levels {
            plan.blend(elapsed: time, headElapsed: head, uptimeMs: time, available: true, playing: true,
                       outgoingGain: 1, incomingGain: 1)
        }
        _ = read(0, 0)
        XCTAssertEqual(read(650, 0), .outgoing)
        let middle = read(825, 175)
        XCTAssertEqual(middle.head, 1)
        XCTAssertEqual(middle.tail, 0.83046, accuracy: 0.001)
        XCTAssertEqual(read(950, 175), middle)
        XCTAssertEqual(read(1000, 175), .incoming)
    }

    func testSilentDecoderStallBeforeTheTaperPreservesTheElapsedIntro() throws {
        var plan = try XCTUnwrap(SmartFade(tail: edge(20), head: edge(20), maximum: 4000))
        func read(_ time: Int, _ head: Int) -> SmartFade.Levels {
            plan.blend(elapsed: time, headElapsed: head, uptimeMs: time, available: true, playing: true,
                       outgoingGain: 1, incomingGain: 1)
        }
        _ = read(0, 0)
        _ = read(1000, 1000)
        XCTAssertEqual(read(2000, 1000), .init(tail: 1, head: 1, ceiling: 1))
        XCTAssertEqual(read(2500, 1500).head, 1)
    }

    func testPreFadeStallKeepsThePartOfTheIntroAlreadyPlayed() throws {
        var plan = try XCTUnwrap(SmartFade(tail: edge(20), head: edge(20), maximum: 4000))
        func read(_ time: Int, _ head: Int, playing: Bool = true) -> SmartFade.Levels {
            plan.blend(elapsed: time, headElapsed: head, uptimeMs: time, available: true, playing: playing,
                       outgoingGain: 1, incomingGain: 1)
        }
        _ = read(0, 0)
        _ = read(1000, 1000)
        _ = read(1300, 1000, playing: false)
        _ = read(1400, 1000)
        let midpoint = read(2200, 1800)
        XCTAssertEqual(midpoint.head, 1)
        XCTAssertEqual(midpoint.tail, 1)
    }

    func testFrozenTailCannotHoldTheIncomingSongMutedOrReturnLater() throws {
        let fresh = try XCTUnwrap(SmartFade(tail: edge(20), head: edge(20), maximum: 4000))
        var plan = fresh
        func read(_ time: Int, _ head: Int, _ uptime: Int, playing: Bool = true) -> SmartFade.Levels {
            plan.blend(elapsed: time, headElapsed: head, uptimeMs: uptime, available: true, playing: playing,
                       outgoingGain: 1, incomingGain: 1)
        }
        _ = read(0, 0, 0)
        XCTAssertEqual(read(0, 80, 80), .outgoing)
        XCTAssertEqual(read(0, 120, 120), .incoming)
        XCTAssertEqual(read(250, 250, 250), .incoming)
        plan = fresh
        _ = read(0, 0, 200, playing: false)
        XCTAssertEqual(read(0, 0, 600, playing: false), .outgoing)
        XCTAssertEqual(read(0, 0, 700, playing: false), .incoming)
    }

    func testJitterCannotRestartFadeOrKeepFrozenTailAlive() throws {
        var plan = try XCTUnwrap(SmartFade(tail: edge(20), head: edge(0), maximum: 2000))
        func read(_ tail: Int, _ head: Int, _ wall: Int) -> SmartFade.Levels {
            plan.blend(elapsed: tail, headElapsed: head, uptimeMs: wall, available: true, playing: true,
                       outgoingGain: 1, incomingGain: 1)
        }
        let mid = read(1000, 1000, 1000)
        XCTAssertEqual(mid.tail, 0.7071, accuracy: 0.001)
        XCTAssertEqual(mid, read(850, 880, 1020))
        XCTAssertEqual(mid, read(950, 950, 1499))
        XCTAssertEqual(read(1000, 1000, 1500), .incoming)
        XCTAssertEqual(read(1400, 1400, 1600), .incoming)
    }

    func testSpeedDoesNotChangeTheTaperOrExceedThePeakCeiling() throws {
        for speed in [0.5, 1, 2] {
            var plan = try XCTUnwrap(SmartFade(tail: edge(10, 0.9), head: edge(10, 0.85), maximum: 2000))
            for time in stride(from: 0, through: 2000, by: 10) {
                let mix = plan.blend(elapsed: time, headElapsed: time, uptimeMs: Int(Double(time) / speed),
                                     available: true, playing: true, outgoingGain: 1, incomingGain: 1)
                if time == 1000 { XCTAssertEqual(mix.head, 1) }
                XCTAssertLessThanOrEqual((mix.tail * 0.9 + mix.head * 0.85) * mix.ceiling, 1.000001)
            }
        }
    }

    func testHeadroomUsesActualGain() throws {
        var plan = try XCTUnwrap(SmartFade(tail: edge(5, 0.5), head: edge(5, 0.5), maximum: 8000))
        _ = plan.blend(elapsed: 0, headElapsed: 0, uptimeMs: 0, available: true, playing: true, outgoingGain: 2, incomingGain: 2)
        let loud = plan.blend(elapsed: 500, headElapsed: 500, uptimeMs: 500, available: true, playing: true, outgoingGain: 2, incomingGain: 2)
        XCTAssertEqual((loud.head + loud.tail) * loud.ceiling, 1, accuracy: 0.001)
        let soft = plan.blend(elapsed: 500, headElapsed: 500, uptimeMs: 500, available: true, playing: true, outgoingGain: 1, incomingGain: 1)
        XCTAssertEqual(soft.ceiling, loud.ceiling)
        XCTAssertEqual(soft.head, 1)
        XCTAssertEqual(soft.tail, 1)
    }

    func testSongOverridesAndNaturalAlbumOrder() {
        var a = Track(id: "a", title: "First", artistName: "Artist", albumId: "one", albumTitle: "One", trackNumber: 1)
        var b = Track(id: "b", title: "Second", artistName: "Artist", albumId: "one", albumTitle: "One", trackNumber: 2)
        a.durationSeconds = 60
        b.durationSeconds = 60
        var profile = FadeProfile()
        XCTAssertFalse(SmartFade.eligible(a, b, shuffled: false, profile: profile))
        XCTAssertTrue(SmartFade.eligible(a, b, shuffled: true, profile: profile))
        profile.set(TrackFades(), for: b.id)
        XCTAssertFalse(SmartFade.eligible(a, b, shuffled: true, profile: profile))
    }
}

extension SmartFadeTests {
    func testStereoEdgeUsesTheCutAndRejectsIncompleteOrDuplicatedBuffers() throws {
        var samples = EdgeSamples(bins: 5)
        let tone = Array(repeating: [Int16(16384), Int16(-16384)], count: 2400).flatMap { $0 }
        let silence = [Int16](repeating: 0, count: 3200)
        XCTAssertTrue(samples.add(tone, rate: 8000, channels: 2, offset: 0))
        XCTAssertNil(samples.finish(tail: true, duration: 60))
        XCTAssertFalse(samples.add(silence, rate: 16000, channels: 2, offset: 0.3))
        XCTAssertTrue(samples.add(silence, rate: 8000, channels: 2, offset: 0.3))
        let tail = try XCTUnwrap(samples.finish(tail: true, duration: 60))
        XCTAssertEqual(tail.cue(.init()).silence, 200)
        XCTAssertEqual(tail.levels.last, 0.5)
        XCTAssertEqual(tail.peaks.last, 0.5)
        XCTAssertEqual(samples.finish(tail: false, duration: 60)?.cue(.init()).silence, 0)
        XCTAssertTrue(samples.add(silence, rate: 8000, channels: 2, offset: 0.3))
        XCTAssertNil(samples.finish(tail: true, duration: 60))
    }
}
