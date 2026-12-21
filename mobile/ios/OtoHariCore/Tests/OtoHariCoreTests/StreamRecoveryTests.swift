import XCTest
import Foundation
@testable import OtoHariPlayback

final class StreamRecoveryTests: XCTestCase {
    func testScrubBeyondBufferRecoversOnlyTheLatestUnansweredSeek() throws {
        let start = ContinuousClock.now
        var plan = StreamRecovery()
        var seek = PlaybackSeek()
        seek.set(120)
        XCTAssertNil(seek.waitingFor)
        let request = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertFalse(plan.seekStalled(seek.waitingFor, buffered: 120, now: start))
        XCTAssertFalse(plan.seekStalled(seek.waitingFor, buffered: 122, now: start + .seconds(7)))
        XCTAssertFalse(plan.seekStalled(seek.waitingFor, buffered: 122, now: start + .seconds(9)))
        seek.set(60)
        XCTAssertFalse(plan.seekStalled(seek.waitingFor, buffered: 60, now: start + .seconds(15)))
        XCTAssertTrue(plan.seekStalled(seek.waitingFor, buffered: 60, now: start + .seconds(23)))
        XCTAssertEqual(seek.position(clock: 120, previous: 5), 60)
        seek = PlaybackSeek()
        XCTAssertEqual(seek.complete(request.id, finished: true, playing: true), .ignore)
    }

    func testPausedOrCompletedSeekDoesNotCarryItsWaitIntoResume() throws {
        let start = ContinuousClock.now
        var plan = StreamRecovery()
        var seek = PlaybackSeek()
        seek.set(88)
        let request = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertFalse(plan.seekStalled(seek.waitingFor, buffered: 88, now: start))
        XCTAssertFalse(plan.seekStalled(nil, buffered: 88, now: start + .seconds(7)))
        XCTAssertFalse(plan.seekStalled(seek.waitingFor, buffered: 88, now: start + .seconds(90)))
        XCTAssertEqual(seek.complete(request.id, finished: true, playing: true), .resume)
        XCTAssertFalse(plan.seekStalled(seek.waitingFor, buffered: 88, now: start + .seconds(110)))
    }

    func testCompletedSeekWaitsForMediaNotJustTheRunningTimebase() throws {
        var seek = PlaybackSeek()
        seek.set(78)
        let request = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(seek.complete(request.id, finished: true, playing: true, landed: 78), .resume)
        XCTAssertFalse(seek.pending)
        seek.checkMedia(stream: true, empty: true, likely: false, bufferedAhead: 0)
        XCTAssertTrue(seek.awaitingMedia)
        for (stream, empty, likely, ahead) in [(false, true, false, 0.0), (true, false, false, 0.0),
                                               (true, true, false, 0.5)] {
            var sample = seek
            sample.checkMedia(stream: stream, empty: empty, likely: likely, bufferedAhead: ahead)
            XCTAssertFalse(sample.awaitingMedia)
        }
        seek.set(12)
        XCTAssertFalse(seek.awaitingMedia)
    }

    func testEmptySeekWithOptimisticForecastStillReopensAtRequestedOffset() throws {
        var seek = PlaybackSeek()
        var plan = StreamRecovery()
        let start = ContinuousClock.now
        seek.set(78)
        let entry = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(seek.complete(entry.id, finished: true, playing: true, landed: 78), .resume)
        // AVPlayer reports a running clock and expects to keep up, but has
        // no audio at the seek point. A moving clock must not reset recovery.
        for second in 0...6 {
            seek.checkMedia(stream: true, empty: true, likely: true, bufferedAhead: 0)
            let position = seek.awaitingMedia ? 78.0 : 78.0 + Double(second)
            plan.observed(position: position, rendering: !seek.awaitingMedia)
            XCTAssertEqual(plan.stalled(waiting: seek.awaitingMedia, changedRoute: false,
                                        buffered: position, now: start + .seconds(second)), second == 6)
        }
        XCTAssertTrue(seek.awaitingMedia)
        XCTAssertTrue(plan.begin(now: start + .seconds(6)))
        XCTAssertEqual(plan.step(online: true, position: 78, now: start + .seconds(7)), .reopen)
    }

    func testSeekAcceptsRefillOrCompletedFileWithoutWaitingForAnotherForecast() throws {
        var seek = PlaybackSeek()
        seek.set(20)
        let entry = try XCTUnwrap(seek.begin(ready: true))
        XCTAssertEqual(seek.complete(entry.id, finished: true, playing: false, landed: 20), .stayPaused)
        seek.checkMedia(stream: true, empty: true, likely: true, bufferedAhead: 0.01)
        XCTAssertTrue(seek.awaitingMedia)
        var complete = seek
        complete.checkMedia(stream: true, empty: true, likely: true, bufferedAhead: 0, availableLocally: true)
        XCTAssertFalse(complete.awaitingMedia)
        seek.checkMedia(stream: true, empty: true, likely: false, bufferedAhead: 0.2)
        XCTAssertFalse(seek.awaitingMedia)
    }

    func testFrozenClockWithFullBufferAndNoProgressResetsOnReopen() {
        var plan = StreamRecovery()
        let t = ContinuousClock.now
        XCTAssertFalse(plan.clockStalled(monitor: true, position: 25, buffered: 180, now: t))
        plan.observed(position: 25, rendering: true)
        XCTAssertTrue(plan.clockStalled(monitor: true, position: 25, buffered: 180, now: t + .seconds(8)))
        XCTAssertTrue(plan.begin(now: t + .seconds(8)))
        XCTAssertEqual(plan.step(online: true, position: 25, now: t + .seconds(9)), .reopen)
        XCTAssertFalse(plan.clockStalled(monitor: true, position: 25, buffered: 180, now: t + .seconds(10)))
    }

    func testProgressSlowBufferNewSeekAndPauseDoNotTriggerClockRecovery() {
        var plan = StreamRecovery()
        let t = ContinuousClock.now
        func sample(_ time: Int, _ position: Double, _ buffer: Double, enabled: Bool = true) -> Bool {
            plan.clockStalled(monitor: enabled, position: position, buffered: buffer, now: t + .seconds(time))
        }
        XCTAssertFalse(sample(0, 3, 10))
        XCTAssertFalse(sample(7, 3, 11))
        XCTAssertFalse(sample(9, 3, 11))
        XCTAssertFalse(sample(14, 3.1, 11))
        XCTAssertFalse(sample(18, 3.1, 11))
        plan.resetProgress()
        XCTAssertFalse(sample(30, 3.1, 11))
        XCTAssertFalse(sample(39, 3.1, 11, enabled: false))
        XCTAssertFalse(sample(120, 3.1, 11))
        XCTAssertTrue(sample(128, 3.1, 11))
    }

    func testAttemptsBackOffAndExpireEvenDuringSleep() {
        let start = ContinuousClock.now
        var plan = StreamRecovery()
        XCTAssertTrue(plan.begin(now: start))
        XCTAssertFalse(plan.begin(now: start))
        XCTAssertEqual(plan.step(online: true, position: 9, now: start), .wait)
        XCTAssertEqual(plan.step(online: false, position: 9, now: start + .seconds(12)), .wait)
        XCTAssertEqual(plan.step(online: true, position: 9, now: start + .seconds(13)), .reopen)
        XCTAssertTrue(plan.begin(now: start + .seconds(14)))
        XCTAssertEqual(plan.step(online: true, position: 9, now: start + .seconds(15)), .wait)
        XCTAssertEqual(plan.step(online: true, position: 9, now: start + .seconds(16)), .reopen)
        XCTAssertTrue(plan.begin(now: start + .seconds(17)))
        XCTAssertEqual(plan.step(online: true, position: 9, now: start + .seconds(120)), .stop)
        XCTAssertEqual(plan.step(online: true, position: 9, now: start + .seconds(121)), .stop)
    }

    func testHealthyMusicAfterFlappingEarnsAnotherRetry() {
        var plan = StreamRecovery()
        let now = ContinuousClock.now
        for (attempt, delay) in [1,2,4].enumerated() {
            let start = now + .seconds(10 * attempt)
            XCTAssertTrue(plan.begin(now: start))
            XCTAssertEqual(plan.step(online: true, position: 20, now: start + .seconds(delay - 1)), .wait)
            XCTAssertEqual(plan.step(online: true, position: 20, now: start + .seconds(delay)), .reopen)
        }
        plan.observed(position: 29, rendering: true)
        XCTAssertFalse(plan.begin(now: now + .seconds(26)))
        plan.observed(position: 31, rendering: false)
        XCTAssertFalse(plan.begin(now: now + .seconds(27)))
        plan.observed(position: 31, rendering: true)
        XCTAssertTrue(plan.begin(now: now + .seconds(28)))
    }

    func testBriefWifiLossIsRememberedAcrossClockTicksAndGaplessPromotion() {
        var path = StreamRecovery.PathHistory<String>()
        path.observe(.wifi, gateways: ["a"])
        let prepared = path.revision
        path.observe(nil, gateways: [])
        path.observe(.wifi, gateways: ["a"])
        var plan = StreamRecovery()
        let start = ContinuousClock.now
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: prepared != path.revision, now: start))
        XCTAssertTrue(plan.stalled(waiting: true, changedRoute: prepared != path.revision, now: start + .seconds(3)))
        XCTAssertFalse(plan.stalled(waiting: false, changedRoute: prepared != path.revision, now: start + .seconds(4)))
        let reopened = path.revision
        path.observe(.wifi, gateways: ["a"])
        XCTAssertEqual(reopened, path.revision)
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: reopened != path.revision, now: start + .seconds(9)))
    }

    func testDifferentGatewayOnSameInterfaceInvalidatesOldDeckOnly() {
        var path = StreamRecovery.PathHistory<Int>()
        path.observe(.ethernet, gateways: [1])
        let opened = path.revision
        path.observe(.ethernet, gateways: [2])
        XCTAssertNotEqual(opened, path.revision)
        let replacement = path.revision
        path.observe(.ethernet, gateways: [2])
        XCTAssertEqual(replacement, path.revision)
        path.observe(.wifi, gateways: [2])
        XCTAssertNotEqual(replacement, path.revision)
    }

    func testRouteChangeLeavesPlayingOrBrieflyBufferingStreamAlone() {
        var plan = StreamRecovery()
        let start = ContinuousClock.now
        XCTAssertFalse(plan.stalled(waiting: false, changedRoute: true, now: start))
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: true, now: start + .seconds(8)))
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: false, now: start + .seconds(10)))
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: true, now: start + .seconds(11)))
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: true, now: start + .seconds(13)))
        XCTAssertTrue(plan.stalled(waiting: true, changedRoute: true, now: start + .seconds(14)))
    }

    func testFrozenBufferRecoversOnSameRouteWhileGrowingBufferWaits() {
        var plan = StreamRecovery()
        let start = ContinuousClock.now
        // Growing buffer on the same route (slow network) never triggers recovery.
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: false, buffered: 76.0, now: start))
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: false, buffered: 76.0, now: start + .seconds(5)))
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: false, buffered: 78.0, now: start + .seconds(6)))
        XCTAssertFalse(plan.stalled(waiting: true, changedRoute: false, buffered: 78.0, now: start + .seconds(11)))
        // Once the buffer stops growing completely for 6 seconds, recover even on the same Wi-Fi route.
        XCTAssertTrue(plan.stalled(waiting: true, changedRoute: false, buffered: 78.0, now: start + .seconds(12)))

        // An explicit AVPlayerItemPlaybackStalled notification shortens the frozen-buffer threshold to 4 seconds.
        var notified = StreamRecovery()
        notified.notePlaybackStalled(now: start)
        XCTAssertFalse(notified.stalled(waiting: true, changedRoute: false, buffered: 76.0, now: start + .seconds(3)))
        XCTAssertTrue(notified.stalled(waiting: true, changedRoute: false, buffered: 76.0, now: start + .seconds(4)))
    }

    func testAuthenticationCertificateOrInvalidAudioStopsConcurrentRetries() {
        for code in [URLError.Code.badServerResponse, .serverCertificateUntrusted, .userAuthenticationRequired, .cannotDecodeContentData] {
            let failure = StreamFailure()
            failure.record(URLError(.cancelled))
            XCTAssertNil(failure.retryable)
            failure.record(NSError(domain: "wrapped", code: 0, userInfo: [NSUnderlyingErrorKey: URLError(.timedOut)]))
            XCTAssertEqual(failure.retryable, true)
            failure.record(URLError(code))
            failure.record(URLError(.networkConnectionLost))
            XCTAssertEqual(failure.retryable, false)
        }
    }
}
