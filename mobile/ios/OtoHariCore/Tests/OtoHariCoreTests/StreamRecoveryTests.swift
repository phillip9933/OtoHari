import XCTest
import Foundation
@testable import OtoHariPlayback

final class StreamRecoveryTests: XCTestCase {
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
