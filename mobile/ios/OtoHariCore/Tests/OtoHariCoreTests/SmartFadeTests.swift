import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class SmartFadeTests: XCTestCase {
    func testPrerollOnlyWarmsAnEmptyPausedStandbyOnceBeforeItsCue() {
        var request = SmartFade.Preroll()
        func start(_ ms: Int, speed: Float = 1, rate: Float = 0, ready: Bool = true, empty: Bool = true) -> Bool {
            request.startIfDue(untilCueMs: ms, speed: speed, rate: rate, ready: ready, buffer: empty ? .empty : .primed)
        }
        XCTAssertFalse(start(5001))
        XCTAssertFalse(start(0))
        XCTAssertFalse(start(-20))
        XCTAssertFalse(start(3000, speed: 0.5))
        XCTAssertFalse(start(3000, speed: .nan))
        XCTAssertFalse(start(3000, speed: 0))
        XCTAssertFalse(start(3000, rate: 1))
        XCTAssertFalse(start(3000, ready: false))
        XCTAssertFalse(start(3000, empty: false))
        XCTAssertFalse(request.requested)
        XCTAssertTrue(start(2500, speed: 0.5))
        XCTAssertTrue(request.requested)
        XCTAssertFalse(start(1000))
        request = SmartFade.Preroll()
        XCTAssertTrue(start(7500, speed: 1.5))
    }

    func testOutgoingClockRequiresFreshTimeAndKeepsTheOriginalDeadline() throws {
        var clock = SmartFade.OutgoingClock()
        XCTAssertEqual(clock.read(duration: 32, position: .nan, mixing: false, now: 1), .wait)
        XCTAssertEqual(clock.read(duration: .nan, position: 20, mixing: false, now: 1.12), .wait)
        XCTAssertEqual(clock.read(duration: 32, position: 21, mixing: false, now: 1.2), .remaining(11))
        XCTAssertEqual(clock.read(duration: 32, position: .nan, mixing: false, now: 5), .wait)
        XCTAssertEqual(clock.read(duration: 32, position: .nan, mixing: false, now: 5.25), .stop)
        XCTAssertEqual(clock.read(duration: 32, position: 32, mixing: false, now: 6), .stop)
        XCTAssertEqual(clock.read(duration: 32, position: -1, mixing: false, now: 6), .stop)
        XCTAssertEqual(clock.read(duration: 32, position: .nan, mixing: true, now: 6), .stop)

        // The outage allowance is longer than the 80 ms splice tolerance.
        // Recovering the clock does not extend that tolerance.
        let plan = try XCTUnwrap(SmartFade(tail: edge(0, silent: 6), head: edge(0), maximum: 2000))
        func recover(after delay: Double) -> SmartFade.Handoff {
            var clock = SmartFade.OutgoingClock()
            XCTAssertEqual(clock.read(duration: 90, position: .nan, mixing: false, now: 1), .wait)
            let position = 90 - Double(plan.startBeforeEnd) / 1000 + delay
            guard case .remaining(let left) = clock.read(duration: 90, position: position, mixing: false, now: 1 + delay)
            else { XCTFail("Clock should be readable"); return .skip }
            return plan.handoff(duration: 90, remaining: left, elapsed: plan.startBeforeEnd - Int(left * 1000),
                                speed: 1, gain: 1, manual: 0, armed: true, ready: true, buffer: .primed)
        }
        XCTAssertEqual(recover(after: 0.04), .start)
        XCTAssertEqual(recover(after: 0.12), .skip)
    }

    @MainActor func testIntroSeekWaitsForTheStandbyClockButNeverAcceptsAnUnconfirmedCue() async {
        var readings: [Double] = [.nan, 0, 1.98, 2.0]
        let landed = await SmartFade.confirmIntro(2) { readings.removeFirst() }
        XCTAssertTrue(landed)
        XCTAssertTrue(readings.isEmpty)
        var attempts = 0
        let stuck = await SmartFade.confirmIntro(2) { attempts += 1; return 0 }
        XCTAssertFalse(stuck)
        XCTAssertEqual(attempts, 13)
        let removed = await SmartFade.confirmIntro(2) { nil }
        XCTAssertFalse(removed)
        let cancelled = Task { @MainActor in
            await SmartFade.confirmIntro(2) { 2 }
        }
        cancelled.cancel()
        let completed = await cancelled.value
        XCTAssertFalse(completed)
    }

    func testRhythmicBoundaryMatches18WithoutFadingUnrelatedTracks() throws {
        func pulses(_ period: Int, _ phase: Int, length: Int = 60, reversed: Bool = false) -> SmartFade.Edge {
            var levels = (0..<length).map { $0 % period == phase ? 0.4 : 0.12 }
            if reversed { levels.reverse() }
            return SmartFade.Edge(levels: levels, peaks: levels, duration: 12)
        }
        // 1.8 used a 60-bin fixture, with the outgoing bins stored from EOF.
        let tail = pulses(5, 1, reversed: true)
        let head = pulses(5, 2)
        let plan = try XCTUnwrap(SmartFade(tail: tail, head: head, maximum: 4000))
        XCTAssertEqual(plan.overlap, 2100)
        XCTAssertEqual(plan.headStart, 0)
        let middle = plan.envelope(played: 1050, anchor: 0)
        XCTAssertEqual(middle.tail, 0.7071, accuracy: 0.001)
        XCTAssertEqual(middle.head, 0.7071, accuracy: 0.001)
        XCTAssertEqual(SmartFade(tail: tail, head: head, maximum: 2000)?.overlap, 1600)
        XCTAssertNil(SmartFade(tail: tail, head: pulses(7, 2), maximum: 4000))
        XCTAssertNil(SmartFade(tail: tail, head: pulses(5, 2, length: 20), maximum: 4000))
        // A measured gap takes precedence even if the rest of both edges pulses regularly.
        var gap = head.levels
        gap[0...2] = [0, 0, 0]
        let padded = SmartFade.Edge(levels: gap, peaks: gap, duration: 12)
        let splice = try XCTUnwrap(SmartFade(tail: tail, head: padded, maximum: 4000))
        XCTAssertEqual(splice.headStart, 300)
        XCTAssertEqual(splice.overlap, 20)
        var irregular = head.levels
        irregular[12] = 0.12
        XCTAssertNil(SmartFade(tail: tail, head: .init(levels: irregular, peaks: irregular, duration: 12), maximum: 4000))
        XCTAssertNil(SmartFade(tail: tail, head: edge(0), maximum: 4000))
    }

    func testScanUsesPlayerTimelineWithinBoundedEstimateError() {
        XCTAssertEqual(SmartFade.scanDuration(estimate: 177.3, playback: 177), 177)
        XCTAssertEqual(SmartFade.scanDuration(estimate: 176.7, playback: 177), 177)
        XCTAssertEqual(SmartFade.scanDuration(estimate: 177.3, playback: nil), 177.3)
        XCTAssertNil(SmartFade.scanDuration(estimate: 177.6, playback: 177))
        XCTAssertNil(SmartFade.scanDuration(estimate: 10.2, playback: 10))
        XCTAssertNil(SmartFade.scanDuration(estimate: .nan, playback: 177))
        XCTAssertNil(SmartFade.scanDuration(estimate: 177, playback: .infinity))
    }

    func testIntroCanUseReadyQueuedDurationWithoutGuessingTheTail() {
        XCTAssertEqual(SmartFade.introDuration(estimate: .nan, queued: 32), 32)
        XCTAssertEqual(SmartFade.introDuration(estimate: 0, queued: 32), 32)
        XCTAssertEqual(SmartFade.introDuration(estimate: 31.8, queued: 32), 31.8)
        XCTAssertNil(SmartFade.introDuration(estimate: .nan, queued: nil))
        for invalid in [Double.nan, .infinity, -1, 0.5, 3601] {
            XCTAssertNil(SmartFade.introDuration(estimate: .nan, queued: invalid))
        }
        for invalid in [Double.infinity, -1, 0.5, 3601] {
            XCTAssertNil(SmartFade.introDuration(estimate: invalid, queued: 32))
        }
        XCTAssertNil(SmartFade.scanDuration(estimate: .nan, playback: 32))
    }

    func testSeekingReusesOnlyTheSameMeasuredPairAndTimeline() throws {
        let active = NSObject()
        let incoming = NSObject()
        let measured = SmartFade.Measurement<NSObject>(active: active, next: incoming, limit: 2000,
                                                      tail: edge(0, silent: 30), head: edge(0))
        let next = incoming
        let (a, b) = try XCTUnwrap(measured.reuse(active, next, limit: 2000, duration: 90))
        let plan = try XCTUnwrap(SmartFade(tail: a, head: b, maximum: 2000))
        XCTAssertEqual(plan.tailSilence, 3000)
        XCTAssertTrue(plan.inTime(duration: 90, remaining: 8, manual: 0))
        XCTAssertFalse(plan.inTime(duration: 90, remaining: 3, manual: 0))
        XCTAssertNil(measured.reuse(NSObject(), next, limit: 2000, duration: 90))
        XCTAssertNil(measured.reuse(active, NSObject(), limit: 2000, duration: 90))
        XCTAssertNil(measured.reuse(active, next, limit: 4000, duration: 90))
        XCTAssertNil(measured.reuse(active, next, limit: 2000, duration: 89.95))
        XCTAssertNil(measured.reuse(active, next, limit: 2000, duration: .nan))
    }

    func testMeasurementsDoNotKeepPlaybackItemsAlive() {
        var outgoing: NSObject? = NSObject()
        var incoming: NSObject? = NSObject()
        let measured = SmartFade.Measurement<NSObject>(active: outgoing, next: incoming, limit: 2000,
                                                      tail: edge(0), head: edge(0))
        outgoing = nil
        incoming = nil
        XCTAssertNil(measured.active)
        XCTAssertNil(measured.next)
    }

    func testRetryOnlyOnceAfterFailedReadWithPreparationTime() {
        var retry = SmartFade.ScanRetry()
        XCTAssertFalse(retry.startIfDue(now: 0, remaining: 45, speed: 1, limit: 2000))
        XCTAssertFalse(retry.retried)
        retry.readFailed(now: 1)
        XCTAssertFalse(retry.retried)
        XCTAssertFalse(retry.startIfDue(now: 2, remaining: 43, speed: 1, limit: 2000))
        XCTAssertFalse(retry.startIfDue(now: 3, remaining: 7, speed: 1, limit: 2000))
        XCTAssertFalse(retry.startIfDue(now: 3, remaining: 20, speed: 2, limit: 12000))
        XCTAssertTrue(retry.startIfDue(now: 3, remaining: 42, speed: 1, limit: 2000))
        XCTAssertTrue(retry.retried)
        retry.readFailed(now: 4)
        XCTAssertFalse(retry.startIfDue(now: 6, remaining: 39, speed: 1, limit: 2000))
    }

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

    func testLoopbackTonesMixBeforeThreeSecondsOfTrailingSilence() throws {
        // Mirror the simulator fixture through the PCM accumulator, including
        // decoder packets that straddle the 100 ms analysis bins.
        let rate = 44100
        func scan(_ tail: Bool) throws -> SmartFade.Edge {
            let bins = SmartFade.analysisWindow(2000) / 100
            var samples = EdgeSamples(bins: bins)
            let frames = rate * bins / 10
            let pitch = (tail ? 330.0 : 440.0) * 2 * Double.pi / Double(rate)
            for start in stride(from: 0, to: frames, by: 1024) {
                var pcm = [Int16]()
                for frame in start..<min(start + 1024, frames) {
                    let amplitude = tail ? (frame >= frames - 3 * rate ? 0.0 : 32.0) : 256.0
                    pcm.append(Int16((amplitude * sin(pitch * Double(frame))).rounded()))
                }
                XCTAssertTrue(samples.add(pcm, rate: Double(rate), channels: 1,
                                          offset: Double(start) / Double(rate)))
            }
            return try XCTUnwrap(samples.finish(tail: tail, duration: tail ? 20 : 12))
        }

        let outgoing = try scan(true)
        let incoming = try scan(false)
        var fade = try XCTUnwrap(SmartFade(tail: outgoing, head: incoming, maximum: 2000))
        XCTAssertEqual(fade.tailSilence, 3000)
        XCTAssertEqual(fade.startBeforeEnd, 5000)
        XCTAssertEqual(fade.headStart, 0)
        for tick in stride(from: 0, through: 2000, by: 10) {
            let mix = fade.blend(elapsed: tick, headElapsed: tick, uptimeMs: tick,
                                 available: true, playing: true, outgoingGain: 1, incomingGain: 1)
            let tailRMS = outgoing.levels[(fade.startBeforeEnd - tick) / 100] * Double(mix.tail)
            let headRMS = incoming.levels[tick / 100] * Double(mix.head)
            XCTAssertGreaterThan(max(tailRMS, headRMS) * Double(mix.ceiling), 0.0005)
            if tick >= 200 { XCTAssertGreaterThan(headRMS, 0.003) }
        }
    }

    func testWholeSilentWindowLeavesRoomForSpliceWithinMeasuredAudio() throws {
        let zeros = Array(repeating: 0.0, count: 60)
        let blank = SmartFade.Edge(levels: zeros, peaks: zeros, duration: 180)
        let tail = try XCTUnwrap(SmartFade(tail: blank, head: edge(0), maximum: 2000))
        XCTAssertEqual(tail.startBeforeEnd, 5920)
        XCTAssertEqual(tail.overlap, 20)
        let head = try XCTUnwrap(SmartFade(tail: edge(0), head: blank, maximum: 2000))
        XCTAssertEqual(head.headStart, 5900)
        XCTAssertEqual(head.overlap, 20)
        XCTAssertNil(SmartFade(tail: blank, head: blank, maximum: 2000))
        let missing = SmartFade.Edge(levels: [], peaks: [], duration: 180)
        XCTAssertNil(SmartFade(tail: missing, head: edge(0), maximum: 2000))
    }

    func testUntaggedDitherNeedsEveryPeakBelowTheFloorBeforeAndAfterGain() throws {
        let levels = Array(repeating: 1.0 / 32768, count: 60)
        var peaks = Array(repeating: 2.0 / 32768, count: 60)
        func window() -> SmartFade.Edge { .init(levels: levels, peaks: peaks, duration: 28) }
        let splice = try XCTUnwrap(SmartFade(tail: window(), head: edge(0), maximum: 2000))
        XCTAssertEqual(splice.startBeforeEnd, 5920)
        XCTAssertEqual(splice.overlap, 20)
        XCTAssertEqual(SmartFade(tail: edge(0), head: window(), maximum: 2000)?.headStart, 5900)
        XCTAssertNil(SmartFade(tail: window(), head: window(), maximum: 2000))
        XCTAssertEqual(window().cue(.init(gain: 2)).silence, 0)
        peaks[10] = 3.0 / 32768
        XCTAssertEqual(window().cue(.init()).silence, 0)
        XCTAssertEqual(window().cue(.init(gain: 0.5)).silence, 0)
    }

    func testCompressedSilenceDoesNotConsumeSpliceWhenReplayGainIsPresent() throws {
        // Residue measured after decoding a 44.1 kHz tone padded with silence.
        let tag = SmartFade.Reference(trackGainDB: -6)
        let levels = Array(repeating: 0.00032, count: 60)
        var peaks = Array(repeating: 48.0 / 32768, count: 60)
        func window() -> SmartFade.Edge { .init(levels: levels, peaks: peaks, duration: 28) }
        let tail = try XCTUnwrap(SmartFade(tail: window(), head: edge(0), maximum: 2000, outgoing: tag))
        XCTAssertEqual(tail.startBeforeEnd, 5920)
        XCTAssertEqual(tail.overlap, 20)
        let head = try XCTUnwrap(SmartFade(tail: edge(0), head: window(), maximum: 2000, incoming: tag))
        XCTAssertEqual(head.headStart, 5900)
        XCTAssertNil(SmartFade(tail: window(), head: window(), maximum: 2000, outgoing: tag, incoming: tag))
        XCTAssertNil(SmartFade(tail: window(), head: edge(0), maximum: 2000,
                               outgoing: .init(gain: 2, trackGainDB: -6)))
        peaks[17] = 0.03
        XCTAssertNil(SmartFade(tail: window(), head: edge(0), maximum: 2000, outgoing: tag))
    }

    func testSilentTailLongerThanOverlapStillFindsTheMusic() throws {
        XCTAssertEqual(SmartFade.analysisWindow(0), 0)
        XCTAssertEqual(SmartFade.analysisWindow(2000), 6000)
        XCTAssertEqual(SmartFade.analysisWindow(12000), 12000)
        let bins = SmartFade.analysisWindow(2000) / 100
        let levels = [Double](repeating: 0, count: 30) + [Double](repeating: 0.2, count: bins - 30)
        let a = SmartFade.Edge(levels: levels, peaks: levels, duration: 90)
        let plan = try XCTUnwrap(SmartFade(tail: a, head: edge(0), maximum: 2000))
        XCTAssertEqual(plan.tailSilence, 3000)
        XCTAssertEqual(plan.overlap, 20)
        XCTAssertTrue(plan.canStart(elapsed: 45, speed: 1))
        XCTAssertFalse(plan.canStart(elapsed: 81, speed: 1))
        XCTAssertFalse(plan.canStart(elapsed: -1, speed: 1))
        let headOnly = try XCTUnwrap(SmartFade(tail: edge(0), head: a, maximum: 2000))
        XCTAssertFalse(headOnly.canStart(elapsed: 45, speed: 1))
        XCTAssertEqual(headOnly.headStart, 3000)
    }

    func testShortGapCanRecoverOnlyWithinOriginalCueTolerance() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(0, silent: 6), head: edge(0), maximum: 2000))
        XCTAssertEqual(plan.startBeforeEnd, 620)
        func tick(_ ms: Int, _ buffer: SmartFade.CueBuffer, ready: Bool = true,
                  armed: Bool = true, speed: Float = 1) -> SmartFade.Handoff {
            plan.handoff(duration: 90, remaining: Double(plan.startBeforeEnd - ms) / 1000,
                         elapsed: ms, speed: speed, gain: 1, manual: 0, armed: armed, ready: ready, buffer: buffer)
        }
        XCTAssertEqual(tick(2, .empty), .wait)
        XCTAssertEqual(tick(2, .primed, ready: false), .wait)
        XCTAssertEqual(tick(45, .primed), .start)
        XCTAssertEqual(tick(2, .empty, armed: false), .skip)
        XCTAssertEqual(tick(81, .empty), .skip)
        XCTAssertEqual(tick(81, .primed), .skip)
        XCTAssertEqual(tick(81, .empty, speed: 2), .wait)
        XCTAssertEqual(tick(101, .primed, speed: 2), .skip)
    }

    func testStandbyWarmsOnlyForAnActualGapAtTheIntroCut() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(0), head: edge(0, silent: 15), maximum: 2000))
        var request = SmartFade.Preroll()
        var reads = 0
        func buffer(_ ranges: [(start: Double, end: Double)]) -> SmartFade.CueBuffer {
            reads += 1
            return plan.cueBuffer(empty: false, ranges: ranges, speed: 1, position: 1.5)
        }
        func prime(_ ms: Int, _ ranges: [(start: Double, end: Double)]) -> Bool {
            request.startIfDue(untilCueMs: ms, speed: 1, rate: 0, ready: true, buffer: buffer(ranges))
        }
        XCTAssertFalse(prime(5100, [(0, 1)]))
        XCTAssertEqual(reads, 0)
        XCTAssertFalse(prime(4500, []))
        XCTAssertFalse(prime(4000, [(1.5, 4)]))
        XCTAssertTrue(prime(3000, [(0, 1), (2, 4)]))
        XCTAssertFalse(prime(2000, [(0, 1)]))
        XCTAssertEqual(reads, 3)
        // Requesting samples is not evidence of a refill.
        XCTAssertEqual(buffer([(0, 1)]), .empty)
        XCTAssertEqual(buffer([(1.5, 4)]), .primed)
    }

    func testIncomingBufferDistinguishesUnknownFromMissingCue() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(0), head: edge(0, silent: 15), maximum: 2000))
        func check(_ ranges: [(start: Double, end: Double)], empty: Bool = false) -> SmartFade.CueBuffer {
            plan.cueBuffer(empty: empty, ranges: ranges, speed: 1, position: 1.5)
        }
        XCTAssertEqual(check([]), .unconfirmed)
        XCTAssertEqual(check([(0, 1.5), (1.51, 4)]), .empty)
        XCTAssertEqual(check([(1.5, 1.7)]), .partial)
        XCTAssertEqual(check([(0, 1), (1.5, 2.5)]), .primed)
        XCTAssertEqual(check([(0, 4)], empty: true), .empty)
    }

    func testUntrimmedIntroChecksTheFirstPlayableSampleWithoutBridgingGaps() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(0, silent: 30), head: edge(0), maximum: 2000))
        XCTAssertEqual(plan.headStart, 0)
        func check(_ position: Double, start: Double = 0.005, end: Double = 2) -> SmartFade.CueBuffer {
            plan.cueBuffer(empty: false, ranges: [(start: start, end: end)], speed: 1, position: position)
        }
        XCTAssertEqual(check(0.005), .primed)
        XCTAssertEqual(check(0.005, end: 1), .partial)
        XCTAssertEqual(check(0.004), .empty)
        XCTAssertEqual(check(0), .empty)
        XCTAssertEqual(check(0.02), .empty)
        XCTAssertEqual(check(.infinity), .empty)
        XCTAssertEqual(check(.nan), .empty)
        XCTAssertEqual(check(.nan, start: 0), .primed)
    }

    func testIntroSeekChecksBufferedAudioAtConfirmedPositionOnly() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(0), head: edge(0, silent: 15), maximum: 2000))
        func check(_ position: Double, start: Double = 1.501, end: Double = 3) -> SmartFade.CueBuffer {
            plan.cueBuffer(empty: false, ranges: [(start: start, end: end)], speed: 1, position: position)
        }
        XCTAssertEqual(check(1.501), .primed)
        XCTAssertEqual(check(1.5), .empty)
        XCTAssertEqual(check(1.499, start: 1.5), .empty)
        XCTAssertEqual(check(1.501, end: 2.5), .partial)
        XCTAssertEqual(check(1.502, start: 0, end: 1.501), .empty)
        XCTAssertEqual(check(1.53), .empty)
        XCTAssertEqual(check(.nan), .empty)
        XCTAssertEqual(check(.infinity), .empty)
    }

    func testLateRefillNeedsRecoverableSilenceAndSharesTheScheduledPrerollBudget() throws {
        let levels = Array(repeating: 0.0, count: 30) + Array(repeating: 0.2, count: 30)
        let tail = SmartFade.Edge(levels: levels, peaks: levels, duration: 90)
        let plan = try XCTUnwrap(SmartFade(tail: tail, head: edge(0), maximum: 2000))
        var request = SmartFade.Preroll()
        func recover(_ remaining: Double = 2, manual: Int = 0, ready: Bool = true, rate: Float = 0,
                     buffer: SmartFade.CueBuffer = .empty) -> Bool {
            request.recover(plan, duration: 90, remaining: remaining, manual: manual, speed: 1,
                            gain: 1, rate: rate, ready: ready, buffer: buffer)
        }
        XCTAssertFalse(recover(1))
        XCTAssertFalse(recover(manual: 500))
        XCTAssertFalse(recover(ready: false))
        XCTAssertFalse(recover(rate: 1))
        XCTAssertFalse(recover(buffer: .unconfirmed))
        XCTAssertFalse(recover(buffer: .primed))
        XCTAssertTrue(recover(buffer: .partial))
        XCTAssertFalse(recover())
        request = SmartFade.Preroll()
        XCTAssertTrue(recover())
        XCTAssertFalse(recover())
        request = SmartFade.Preroll()
        XCTAssertTrue(request.startIfDue(untilCueMs: 300, speed: 1, rate: 0, ready: true, buffer: .empty))
        XCTAssertFalse(recover())
    }

    func testMixRefreshAtCueCanOnlyRecoverIntoBufferedSilence() throws {
        let levels = Array(repeating: 0.0, count: 30) + Array(repeating: 0.2, count: 30)
        let tail = SmartFade.Edge(levels: levels, peaks: levels, duration: 90)
        let plan = try XCTUnwrap(SmartFade(tail: tail, head: edge(0), maximum: 2000))
        func decision(_ elapsed: Int, ready: Bool, buffer: SmartFade.CueBuffer = .primed, manual: Int = 0,
                      duration: Double = 90) -> SmartFade.Handoff {
            plan.handoff(duration: duration, remaining: Double(plan.startBeforeEnd - elapsed) / 1000,
                         elapsed: elapsed, speed: 1, gain: 1, manual: manual, armed: true,
                         ready: ready, buffer: buffer)
        }
        XCTAssertEqual(decision(2, ready: true), .start)
        XCTAssertEqual(decision(2, ready: true, buffer: .unconfirmed), .start)
        XCTAssertEqual(decision(2, ready: true, buffer: .empty), .wait)
        XCTAssertEqual(decision(2, ready: true, buffer: .empty, manual: 1000), .skip)
        XCTAssertEqual(decision(620, ready: true, buffer: .empty), .wait)
        XCTAssertEqual(decision(2220, ready: true, buffer: .empty), .skip)
        XCTAssertEqual(decision(2, ready: false), .wait)
        XCTAssertEqual(decision(2, ready: false, manual: 1000), .skip)
        XCTAssertEqual(decision(2, ready: true, duration: 89), .skip)
        XCTAssertEqual(decision(620, ready: true, buffer: .unconfirmed), .wait)
        XCTAssertEqual(decision(620, ready: true, buffer: .partial), .wait)
        XCTAssertEqual(decision(620, ready: true), .start)
        XCTAssertEqual(decision(2220, ready: true), .skip)
    }

    func testLateSpliceRequiresSilentPeaksAndTimeToHandOff() throws {
        var levels = [Double](repeating: 1.0 / 32768, count: 30)
        levels += [Double](repeating: 0.2, count: 30)
        var peaks = levels
        func splice() throws -> SmartFade {
            let a = SmartFade.Edge(levels: levels, peaks: peaks, duration: 90)
            return try XCTUnwrap(SmartFade(tail: a, head: edge(0), maximum: 2000))
        }
        let plan = try splice()
        XCTAssertFalse(plan.canStart(elapsed: 260, speed: 1))
        XCTAssertTrue(plan.canRecoverSplice(elapsed: 260, speed: 1, duration: 90, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 260, speed: 1, duration: 91, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 260, speed: 1, duration: 90, gain: 3))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 19, speed: 1, duration: 90, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 2020, speed: 1, duration: 90, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 1020, speed: 2, duration: 90, gain: 1))
        // Encoder ringing immediately after the music must play first.
        // At exactly 2.8 s left the 100 ms timeline guard still covers it.
        peaks[29] = 48.0 / 32768
        XCTAssertFalse(try splice().canRecoverSplice(elapsed: 220, speed: 1, duration: 90, gain: 1))
        XCTAssertTrue(try splice().canRecoverSplice(elapsed: 500, speed: 1, duration: 90, gain: 1))
        peaks[26] = 0.001
        XCTAssertFalse(try splice().canRecoverSplice(elapsed: 500, speed: 1, duration: 90, gain: 1))
        peaks[26] = levels[26]
        peaks[2] = 0.001
        XCTAssertFalse(try splice().canRecoverSplice(elapsed: 260, speed: 1, duration: 90, gain: 1))
        let decay = try XCTUnwrap(SmartFade(tail: edge(10, silent: 30), head: edge(0), maximum: 2000))
        XCTAssertFalse(decay.canRecoverSplice(elapsed: 1500, speed: 1, duration: 90, gain: 1))
    }

    func testMissedNaturalDecayOnlyHandsOffAfterMusicAndTimelineGuard() throws {
        // Reversed tail bins. One second of soft music leads into three seconds of silence.
        let levels = [Double](repeating: 0, count: 30) + [Double](repeating: 0.01, count: 10)
            + [Double](repeating: 0.2, count: 20)
        let tail = SmartFade.Edge(levels: levels, peaks: levels, duration: 90)
        var plan = try XCTUnwrap(SmartFade(tail: tail, head: edge(0), maximum: 2000))
        XCTAssertEqual(plan.overlap, 1000)
        XCTAssertTrue(plan.canWaitForSilence(duration: 90, remaining: 3.5, manual: 0, speed: 1, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 900, speed: 1, duration: 90, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 1099, speed: 1, duration: 90, gain: 1))
        XCTAssertTrue(plan.canRecoverSplice(elapsed: 1100, speed: 1, duration: 90, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 1500, speed: 1, duration: 90, gain: 1, manual: 500))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 2000, speed: 2, duration: 90, gain: 1))
        XCTAssertEqual(plan.blend(elapsed: 1500, headElapsed: 0, uptimeMs: 1200, available: true,
                                  playing: true, outgoingGain: 1, incomingGain: 1), .incoming)
    }

    func testLateStandbyWaitsForCodecResidualToPlayBeforeCommitting() throws {
        let levels = Array(repeating: 0.0, count: 30) + Array(repeating: 0.15, count: 30)
        var peaks = levels
        peaks[29] = 48.0 / 32768
        func splice() throws -> SmartFade {
            let tail = SmartFade.Edge(levels: levels, peaks: peaks, duration: 90)
            return try XCTUnwrap(SmartFade(tail: tail, head: edge(0), maximum: 2000))
        }
        let plan = try splice()
        func canWait(_ plan: SmartFade, _ speed: Float) -> Bool {
            plan.canWaitForSilence(duration: 90, remaining: 3.3, manual: 0, speed: speed, gain: 1)
        }
        XCTAssertTrue(canWait(plan, 1))
        XCTAssertTrue(canWait(plan, 2))
        XCTAssertFalse(canWait(plan, .greatestFiniteMagnitude))
        XCTAssertFalse(canWait(plan, .nan))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 160, speed: 1, duration: 90, gain: 1))
        XCTAssertTrue(plan.canRecoverSplice(elapsed: 520, speed: 1, duration: 90, gain: 1))
        peaks[16] = 0.001
        XCTAssertTrue(canWait(try splice(), 1))
        XCTAssertFalse(canWait(try splice(), 2))
        peaks[8] = 0.001
        XCTAssertFalse(canWait(try splice(), 1))
    }

    func testShortSetupPrimesOnceAndWaitsForConfirmedIntroCoverage() {
        for buffer in [SmartFade.CueBuffer.empty, .partial] {
            var request = SmartFade.Preroll()
            XCTAssertEqual(request.bufferedCue(untilCueMs: 880, speed: 2, buffer: .unconfirmed), .wait)
            XCTAssertEqual(request.bufferedCue(untilCueMs: 860, speed: 2, buffer: buffer), .prime)
            XCTAssertEqual(request.bufferedCue(untilCueMs: 800, speed: 2, buffer: .partial), .wait)
            XCTAssertFalse(request.startIfDue(untilCueMs: 780, speed: 2, rate: 0, ready: true, buffer: .empty))
            XCTAssertEqual(request.bufferedCue(untilCueMs: 650, speed: 2, buffer: .primed), .arm)
        }
    }

    func testBufferedStandbyCanStillMakeTheOriginalCueButNeverSkipResidualAudio() throws {
        let levels = Array(repeating: 0.00012, count: 30) + Array(repeating: 0.2, count: 30)
        let tail = SmartFade.Edge(levels: levels, peaks: levels, duration: 90)
        let plan = try XCTUnwrap(SmartFade(tail: tail, head: edge(0), maximum: 2000))
        XCTAssertEqual(plan.startBeforeEnd, 3020)
        func allowed(_ remaining: Double, speed: Float = 1, duration: Double = 90,
                     defaults: TrackFades = TrackFades()) -> Bool {
            plan.canPrepareBufferedCue(duration: duration, remaining: remaining, speed: speed, defaults: defaults)
        }
        XCTAssertFalse(plan.inTime(duration: 90, remaining: 3.72, manual: 0))
        XCTAssertTrue(allowed(3.72))
        XCTAssertTrue(allowed(3.72, speed: 2))
        XCTAssertFalse(allowed(3.51, speed: 2))
        XCTAssertFalse(allowed(3.26))
        XCTAssertFalse(allowed(3.02))
        XCTAssertFalse(allowed(2.5))
        XCTAssertFalse(allowed(3.72, defaults: TrackFades(500, 0)))
        XCTAssertFalse(allowed(3.72, defaults: TrackFades(0, 500)))
        XCTAssertFalse(allowed(3.72, duration: 89))
        XCTAssertFalse(allowed(3.72, speed: .nan))
        XCTAssertFalse(allowed(.infinity))
        XCTAssertFalse(plan.canWaitForSilence(duration: 90, remaining: 3.72, manual: 0, speed: 1, gain: 1))
        XCTAssertFalse(plan.canRecoverSplice(elapsed: 300, speed: 1, duration: 90, gain: 1))
        let brief = try XCTUnwrap(SmartFade(tail: edge(0, silent: 8), head: edge(0), maximum: 2000))
        XCTAssertFalse(brief.canPrepareBufferedCue(duration: 90, remaining: 1.5, speed: 1, defaults: TrackFades()))
    }

    func testLateAnalysisCanWaitOnlyForProvenSilenceOutsideManualFades() throws {
        let levels = Array(repeating: 0.0, count: 30) + Array(repeating: 0.15, count: 30)
        let tail = SmartFade.Edge(levels: levels, peaks: levels, duration: 90)
        let plan = try XCTUnwrap(SmartFade(tail: tail, head: edge(0), maximum: 2000))
        func canWait(_ remaining: Double, manual: Int = 0, speed: Float = 1) -> Bool {
            plan.canWaitForSilence(duration: 90, remaining: remaining, manual: manual, speed: speed, gain: 1)
        }
        XCTAssertFalse(plan.inTime(duration: 90, remaining: 3.5, manual: 0))
        XCTAssertTrue(canWait(3.5))
        XCTAssertTrue(canWait(2.7))
        XCTAssertFalse(canWait(2.7, manual: 500))
        XCTAssertFalse(canWait(2, speed: 2))
        XCTAssertFalse(canWait(1))
        XCTAssertFalse(canWait(.infinity))
        XCTAssertFalse(canWait(.nan))
        let intro = try XCTUnwrap(SmartFade(tail: edge(0), head: edge(0, silent: 30), maximum: 2000))
        XCTAssertFalse(intro.canWaitForSilence(duration: 90, remaining: 3, manual: 0, speed: 1, gain: 1))
    }

    func testMissingPlaylistDurationsRelyOnMeasuredAudioAndRespectOverrides() throws {
        let a = Track(id: "a", title: "A", artistName: "", albumId: "", albumTitle: "")
        let b = Track(id: "b", title: "B", artistName: "", albumId: "", albumTitle: "")
        var profile = FadeProfile()
        XCTAssertTrue(SmartFade.eligible(a, b, shuffled: false, profile: profile))
        let plan = try XCTUnwrap(SmartFade(tail: edge(6), head: edge(6, seconds: 4), maximum: 2000))
        XCTAssertTrue(plan.fits(profile.defaults))
        XCTAssertFalse(plan.fits(TrackFades(4000, 0)))
        profile.set(TrackFades(), for: a.id)
        XCTAssertFalse(SmartFade.eligible(a, b, shuffled: false, profile: profile))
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

    func testImmediateStartRequiresContinuousAudioAtTheIncomingCue() throws {
        let fade = try XCTUnwrap(SmartFade(tail: edge(10), head: edge(0, silent: 15), maximum: 2000))
        XCTAssertEqual(fade.headStart, 1500)
        XCTAssertTrue(fade.bufferedAtCue(start: 1.5, end: 2.5, speed: 1))
        XCTAssertTrue(fade.bufferedAtCue(start: 0, end: 3.5, speed: 2))
        XCTAssertFalse(fade.bufferedAtCue(start: 0, end: 1.5, speed: 1))
        XCTAssertFalse(fade.bufferedAtCue(start: 1.51, end: 5, speed: 1))
        XCTAssertFalse(fade.bufferedAtCue(start: 0, end: 3.49, speed: 2))
        XCTAssertFalse(fade.bufferedAtCue(start: 0, end: .infinity, speed: 1))
        XCTAssertFalse(fade.bufferedAtCue(start: 0, end: 4, speed: 0))
        XCTAssertFalse(fade.bufferedAtCue(start: .nan, end: 4, speed: 1))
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
        XCTAssertEqual(SmartFade.exclusion(a, b, shuffled: false, profile: profile), .fadeOrdered)
        XCTAssertNil(SmartFade.exclusion(a, b, shuffled: true, profile: profile))
        XCTAssertTrue(SmartFade.eligible(a, b, shuffled: true, profile: profile))
        profile.set(TrackFades(), for: b.id)
        XCTAssertFalse(SmartFade.eligible(a, b, shuffled: true, profile: profile))
        XCTAssertEqual(SmartFade.exclusion(a, b, shuffled: true, profile: profile), .fadeOverride)
        XCTAssertEqual(SmartFade.exclusion(a, a, shuffled: true, profile: profile), .fadeUnsupported)
    }
}

extension SmartFadeTests {
    func testBorrowedEdgeMatchesScalarMeasurementsAcrossBufferBoundaries() throws {
        for (rate, channels) in [(44100, 2), (48000, 1), (192000, 8)] {
            var samples = EdgeSamples(bins: 3)
            var squares = [Double](repeating: 0, count: 3)
            var peaks = squares
            var counts = [Int](repeating: 0, count: 3)
            let hz = Double(rate)
            let pcm = (0..<(4093 * channels)).map { Int16(truncatingIfNeeded: $0 * 113 - 32768) }
            for start in stride(from: -157, to: rate * 3 / 10, by: 4093) {
                let offset = Double(start) / hz
                let accepted = pcm.withUnsafeBufferPointer {
                    samples.add($0, rate: hz, channels: channels, offset: offset)
                }
                XCTAssertTrue(accepted)
                for frame in 0..<4093 {
                    let t = (offset + Double(frame) / hz) * 10
                    guard t >= 0, t < 3 else { continue }
                    let bin = Int(t)
                    for channel in 0..<channels {
                        let value = Double(pcm[frame * channels + channel]) / 32768
                        squares[bin] += value * value
                        peaks[bin] = max(peaks[bin], abs(value))
                        counts[bin] += 1
                    }
                }
            }
            let result = try XCTUnwrap(samples.finish(tail: false, duration: 60))
            XCTAssertEqual(result.levels, zip(squares, counts).map { sqrt($0.0 / Double($0.1)) })
            XCTAssertEqual(result.peaks, peaks)
        }
    }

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

    func testFullWindowToleratesShortContainerEofWithoutAdmittingInteriorGaps() throws {
        var tail = EdgeSamples(bins: 12)
        let body = [Int16](repeating: 12000, count: 8400) // 1.05 s at 8 kHz mono (final 150 ms short)
        XCTAssertTrue(tail.add(body, rate: 8000, channels: 1, offset: 0))
        let finished = try XCTUnwrap(tail.finish(tail: true, duration: 60))
        XCTAssertEqual(finished.levels[0], 0, accuracy: 0.0001)
        XCTAssertGreaterThan(finished.levels[1], 0)
        XCTAssertGreaterThan(finished.levels[2], 0.3)

        var gapped = EdgeSamples(bins: 12)
        let part = [Int16](repeating: 12000, count: 4000)
        XCTAssertTrue(gapped.add(part, rate: 8000, channels: 1, offset: 0))
        XCTAssertTrue(gapped.add(part, rate: 8000, channels: 1, offset: 0.7))
        XCTAssertNil(gapped.finish(tail: true, duration: 60))
    }

    func testEofToleranceRejectsResumedAudioAndRepeatedShortPackets() {
        var resumed = EdgeSamples(bins: 12)
        XCTAssertTrue(resumed.add([Int16](repeating: 500, count: 8000), rate: 8000, channels: 1, offset: 0))
        XCTAssertTrue(resumed.add([Int16](repeating: 500, count: 800), rate: 8000, channels: 1, offset: 1.1))
        XCTAssertNil(resumed.finish(tail: true, duration: 60))

        var duplicate = EdgeSamples(bins: 12)
        let packet = [Int16](repeating: 500, count: 160)
        for n in 0..<60 {
            XCTAssertTrue(duplicate.add(packet, rate: 8000, channels: 1, offset: Double(n) / 50))
        }
        XCTAssertNotNil(duplicate.finish(tail: false, duration: 60))
        XCTAssertTrue(duplicate.add(packet, rate: 8000, channels: 1, offset: 1.18))
        XCTAssertNil(duplicate.finish(tail: false, duration: 60))
    }

    func testSummaryReflectsPlannedOverlapAndWaveforms() throws {
        let plan = try XCTUnwrap(SmartFade(tail: edge(20, silent: 10), head: edge(20, silent: 5), maximum: 8000))
        let from = Track(id: "a", title: "Sunset", artistName: "Artist A", albumId: "1", albumTitle: "One", trackNumber: 1)
        let to = Track(id: "b", title: "Sunrise", artistName: "Artist B", albumId: "2", albumTitle: "Two", trackNumber: 1)
        let summary = plan.makeSummary(from: from, to: to, limit: 8000)
        XCTAssertEqual(summary.kind, .smoothOverlap)
        XCTAssertTrue(summary.hasPlan)
        XCTAssertEqual(summary.overlapMs, 4000)
        XCTAssertEqual(summary.tailSilenceMs, 1000)
        XCTAssertEqual(summary.headSilenceMs, 500)
        XCTAssertEqual(summary.tailBins.count, 80)
        XCTAssertEqual(summary.headBins.count, 80)
        XCTAssertTrue(summary.headline.contains("4s overlap"))
        XCTAssertEqual(summary.transitionLabel, "Smooth overlap crossfade")
        XCTAssertNotNil(summary.criteria)
        XCTAssertTrue(summary.decisionDetail.contains("4000 ms overlap"))
    }

    func testSummaryIncludesDecisionCriteriaAcrossTransitionKinds() throws {
        let from = Track(id: "a", title: "Sunset", artistName: "Artist A", albumId: "1", albumTitle: "One", trackNumber: 1)
        let to = Track(id: "b", title: "Sunrise", artistName: "Artist B", albumId: "2", albumTitle: "Two", trackNumber: 1)

        let splicePlan = try XCTUnwrap(SmartFade(tail: edge(0, silent: 6), head: edge(0, silent: 4), maximum: 8000))
        let spliceSummary = splicePlan.makeSummary(from: from, to: to, limit: 8000)
        XCTAssertEqual(spliceSummary.kind, .silenceTrim)
        XCTAssertEqual(spliceSummary.overlapMs, 20)
        XCTAssertEqual(spliceSummary.tailSilenceMs, 600)
        XCTAssertEqual(spliceSummary.headSilenceMs, 400)
        XCTAssertTrue(spliceSummary.decisionDetail.contains("1000 ms"))
        XCTAssertTrue(spliceSummary.decisionDetail.contains("20 ms micro-splice"))

        let noMatch = SmartFade.noMatchSummary(
            from: from, to: to, limit: 8000,
            tail: edge(0), head: edge(0),
            outgoing: .init(), incoming: .init()
        )
        XCTAssertEqual(noMatch.kind, .noMatch)
        XCTAssertEqual(noMatch.overlapMs, 0)
        XCTAssertEqual(noMatch.transitionLabel, "Gapless clean cut")
        XCTAssertTrue(noMatch.decisionDetail.contains("gapless cut"))

        func pulses(_ period: Int, _ phase: Int, length: Int = 60, reversed: Bool = false) -> SmartFade.Edge {
            var levels = (0..<length).map { $0 % period == phase ? 0.4 : 0.12 }
            if reversed { levels.reverse() }
            return SmartFade.Edge(levels: levels, peaks: levels, duration: 12)
        }
        let beatPlan = try XCTUnwrap(SmartFade(tail: pulses(5, 1, reversed: true), head: pulses(5, 2), maximum: 4000))
        let beatSummary = beatPlan.makeSummary(from: from, to: to, limit: 4000)
        XCTAssertEqual(beatSummary.kind, .beatMatch)
        XCTAssertEqual(beatSummary.transitionLabel, "Beat-matched crossfade")
        XCTAssertTrue(beatSummary.decisionDetail.contains("beat-matched"))
    }

    func testDelayedMetadataAndRetryReadHelpers() throws {
        XCTAssertNil(SmartFade.validDuration(nil))
        XCTAssertNil(SmartFade.validDuration(.nan))
        XCTAssertNil(SmartFade.validDuration(.infinity))
        XCTAssertNil(SmartFade.validDuration(0))
        XCTAssertNil(SmartFade.validDuration(0.5))
        XCTAssertNil(SmartFade.validDuration(3601))
        XCTAssertEqual(SmartFade.validDuration(0.8), 0.8)
        XCTAssertEqual(SmartFade.validDuration(180), 180)
        XCTAssertEqual(SmartFade.validDuration(3600), 3600)

        let exact = try XCTUnwrap(SmartFade.remainingTime(
            itemDuration: 200, catalogDuration: 195, playbackSeconds: .nan, fallbackPosition: 10
        ))
        XCTAssertTrue(exact.exact)
        XCTAssertEqual(exact.duration, 200)
        XCTAssertEqual(exact.remaining, 190)

        let fallback = try XCTUnwrap(SmartFade.remainingTime(
            itemDuration: .nan, catalogDuration: 195, playbackSeconds: .nan, fallbackPosition: 15
        ))
        XCTAssertFalse(fallback.exact)
        XCTAssertEqual(fallback.duration, 195)
        XCTAssertEqual(fallback.remaining, 180)

        XCTAssertNil(SmartFade.remainingTime(
            itemDuration: .nan, catalogDuration: nil, playbackSeconds: 0, fallbackPosition: 0
        ))

        XCTAssertTrue(SmartFade.canRetryRead(remaining: 40, speed: 1, limit: 8000))
        XCTAssertFalse(SmartFade.canRetryRead(remaining: 10, speed: 1, limit: 8000))
        XCTAssertFalse(SmartFade.canRetryRead(remaining: 20, speed: 2, limit: 8000))
        XCTAssertFalse(SmartFade.canRetryRead(remaining: nil, speed: 1, limit: 8000))
    }
}
