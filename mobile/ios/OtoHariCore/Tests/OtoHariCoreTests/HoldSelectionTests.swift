import XCTest
@testable import OtoHariCore

final class HoldSelectionTests: XCTestCase {
    func testMixedSearchDoesNotIncludeUnsupportedOrRepeatedCardsInCount() {
        let album = Pin(.album, "a", "A")
        let artist = Pin(.artist, "a", "Artist")
        let song = Pin(.track, "t", "Track")
        let playlist = Pin(.playlist, "p", "P")
        var selection = HoldSelection()
        selection.useCollections([album, song, artist, album, playlist].map { Pick($0, "") })
        selection.begin(4)
        selection.extend(to: 0)
        XCTAssertEqual(selection.order, [4, 2, 0])
        selection.extend(to: 2)
        XCTAssertEqual(selection.order, [4, 2])
        selection.selectLoaded(5)
        XCTAssertEqual(selection.order, [4, 2, 0])
        selection.begin(0)
        selection.extend(to: 4)
        XCTAssertEqual(selection.order, [])
    }

    func testDirectionChangesRestorePriorPicksAndOrder() {
        var selection = HoldSelection()
        selection.begin(4)
        selection.end()
        selection.begin(3)
        selection.extend(to: 6)
        XCTAssertEqual(selection.order, [4, 3, 5, 6])
        selection.extend(to: 1)
        XCTAssertEqual(selection.order, [4, 3, 2, 1])
        selection.end()
        selection.extend(to: 0)
        XCTAssertEqual(selection.order, [4, 3, 2, 1])
        selection.selectLoaded(5)
        XCTAssertEqual(selection.order, [4, 3, 2, 1, 0])
    }

    func testHoldingSelectedRowRemovesAnAdjustableRange() {
        var selection = HoldSelection()
        selection.selectLoaded(6)
        selection.begin(2)
        selection.extend(to: 5)
        XCTAssertEqual(selection.order, [0, 1])
        selection.extend(to: 1)
        XCTAssertEqual(selection.order, [0, 3, 4, 5])
        XCTAssertTrue(selection.contains(5))
        XCTAssertFalse(selection.contains(1))
    }
}
