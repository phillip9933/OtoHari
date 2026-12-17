import XCTest
@testable import OtoHariCore

final class TrackSelectionTests: XCTestCase {
    func testFrozenLoadedOrderPreservesRepeatedOccurrences() {
        var album = ["a", "b", "a", "c"].map { Track(id: $0, title: $0, artistName: "", albumId: "", albumTitle: "") }
        var selection = TrackSelection(album, start: 2)
        album.removeAll()
        var changed = selection
        for index in [0, 3, 2, 1, -1, 4] { changed.toggle(index) }
        XCTAssertEqual(changed.selected().map(\.id), ["a", "b", "c"])
        XCTAssertEqual(selection.count, 1)
        XCTAssertTrue(selection.contains(2))
        selection.toggle(0)
        XCTAssertEqual(selection.selected().map(\.id), ["a", "a"])
        changed.all()
        XCTAssertEqual(changed.count, 4)
        changed.clear()
        XCTAssertTrue(changed.selected().isEmpty)
        XCTAssertEqual(TrackSelection([], start: 0).count, 0)
    }
}
