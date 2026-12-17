import XCTest
import OtoHariCore

final class QuickTrackFilterTests: XCTestCase {
    func testQuickControlsPreserveRulesAndClearKeepsSort() throws {
        var source = SmartRules(any: true, extras: [.genre: "Soul"])
        source.filter.sort = .added
        source.filter.descending = true
        let next = try XCTUnwrap(source.changingTrackFilter { $0.favorites = true; $0.rating = 4 })
        XCTAssertEqual(next.extras, source.extras)
        XCTAssertTrue(next.any)
        XCTAssertEqual(next.count, 3)
        XCTAssertEqual(source.filter.rating, 0)
        let cleared = next.clearingTrackFilters()
        XCTAssertEqual(cleared.count, 0)
        XCTAssertFalse(cleared.any)
        XCTAssertEqual(cleared.filter.sort, .added)
        XCTAssertTrue(cleared.filter.descending)
    }

    func testRemovingLastRatingAndRejectingInvalidRules() throws {
        var source = SmartRules(any: true)
        source.filter.rating = 3
        source.filter.atMost = true
        let cleared = try XCTUnwrap(source.changingTrackFilter { $0.rating = 0 })
        XCTAssertFalse(cleared.filter.atMost)
        XCTAssertFalse(cleared.any)
        XCTAssertFalse(cleared.active)
        XCTAssertNil(source.changingTrackFilter { $0.rating = 6 })
        let full = SmartRules(groups: Array(repeating: SmartRules(extras: [.genre: "Soul"]), count: 127))
        let last = try XCTUnwrap(full.changingTrackFilter { $0.rating = 2 })
        XCTAssertNil(last.changingTrackFilter { $0.favorites = true })
    }
}
