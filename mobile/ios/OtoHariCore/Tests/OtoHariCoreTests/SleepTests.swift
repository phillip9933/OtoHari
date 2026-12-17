import XCTest
@testable import OtoHariPlayback

final class SleepTests: XCTestCase {
    func testDraftRetainsEachModeAndBoundsInput() {
        var draft = SleepDraft()
        XCTAssertEqual(draft.count, 15)
        draft.count = 500
        draft.finish = true
        draft.minutes = false
        XCTAssertEqual(draft.count, 1)
        draft.count = 110
        XCTAssertEqual(draft.count, 99)
        draft.minutes = true
        XCTAssertTrue(draft.finish)
        XCTAssertEqual(draft.count, 240)
        draft.minutes = false
        XCTAssertEqual(draft.count, 99)
        draft.count = -1
        XCTAssertEqual(draft.count, 1)
    }

    func testAlarmRespectsCancellation() async throws {
        try await SleepTimer.waitForCheck(until: .now)
        let task = Task { try await SleepTimer.waitForCheck(until: .now.advanced(by: .seconds(60))) }
        task.cancel()
        do { try await task.value; XCTFail() } catch is CancellationError {}
    }

    func testDeadlineAndCancel() {
        let now = ContinuousClock.now
        var timer = SleepTimer()
        timer.start(2, minutes: true, finish: true, now: now)
        XCTAssertEqual(timer.label(now: now.advanced(by: .seconds(60))), "1 min + finish track")
        XCTAssertFalse(timer.check(playing: true, now: now.advanced(by: .seconds(119))))
        XCTAssertFalse(timer.check(playing: true, now: now.advanced(by: .seconds(120))))
        XCTAssertEqual(timer.label(), "End of track")
        XCTAssertTrue(timer.transition(automatic: true))
        XCTAssertFalse(timer.transition(automatic: true))
        timer.start(1, minutes: true, finish: true, now: now)
        XCTAssertTrue(timer.check(playing: false, now: now.advanced(by: .seconds(60))))
        XCTAssertNil(timer.label())
    }

    func testRepeatsManualSkipAndReplacement() {
        let now = ContinuousClock.now
        var timer = SleepTimer()
        timer.start(1, minutes: true, finish: false, now: now)
        timer.start(3, minutes: false, finish: false)
        XCTAssertFalse(timer.check(playing: true, now: now.advanced(by: .seconds(70))))
        XCTAssertFalse(timer.transition(automatic: true))
        XCTAssertEqual(timer.tracks, 2)
        XCTAssertFalse(timer.transition(automatic: false))
        XCTAssertNil(timer.label())
        timer.start(100, minutes: false, finish: false)
        XCTAssertNil(timer.label())
        timer.start(240, minutes: true, finish: false, now: now)
        XCTAssertTrue(timer.check(playing: true, now: now.advanced(by: .seconds(14400))))
    }
}
