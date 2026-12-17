import XCTest
@testable import OtoHariCore

final class PlayerIdleTimerTests: XCTestCase {
    func testOnlyForegroundOptInAndTVRequiresActualPlayback() {
        for tv in [true, false] {
            XCTAssertFalse(PlayerIdleTimer.shouldHold(enabled: false, active: true, television: tv, rendering: true))
            XCTAssertFalse(PlayerIdleTimer.shouldHold(enabled: true, active: false, television: tv, rendering: true))
            XCTAssertEqual(PlayerIdleTimer.shouldHold(enabled: true, active: true, television: tv, rendering: false), !tv)
            XCTAssertTrue(PlayerIdleTimer.shouldHold(enabled: true, active: true, television: tv, rendering: true))
        }
    }

    func testArtworkCoverCanArriveBeforePlayerLeaves() {
        var timer = PlayerIdleTimer()
        let player = UUID(), artwork = UUID()
        XCTAssertEqual(timer.update(id: player, hold: true, current: false), true)
        XCTAssertNil(timer.update(id: player, hold: true, current: true))
        XCTAssertNil(timer.update(id: artwork, hold: true, current: true))
        XCTAssertNil(timer.update(id: player, hold: false, current: true))
        XCTAssertNil(timer.update(id: player, hold: false, current: true))
        XCTAssertEqual(timer.update(id: artwork, hold: false, current: true), false)
        XCTAssertNil(timer.update(id: player, hold: true, current: true))
        XCTAssertNil(timer.update(id: player, hold: false, current: true))
    }
}
