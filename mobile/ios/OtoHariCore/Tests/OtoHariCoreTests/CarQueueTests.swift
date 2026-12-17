import XCTest
@testable import OtoHariCore
import OtoHariPlayback

final class CarQueueTests: XCTestCase {
    private let revision = UUID(), occurrence = UUID()
    private let song = Track(id: "repeat", title: "Again", artistName: "Band", albumId: "", albumTitle: "")
    private func rows(_ index: Int, limit: Int = 500, playing: Bool = true) -> [CarQueueRow] {
        CarQueueRow.rows(Array(repeating: song, count: 100), index: index, playing: playing,
                         revision: revision, occurrence: occurrence, limit: limit)
    }

    func testOnlyCurrentAndUpcomingFitInCar() {
        XCTAssertTrue(rows(-1).isEmpty)
        XCTAssertTrue(rows(100).isEmpty)
        XCTAssertTrue(rows(0, limit: -1).isEmpty)
        XCTAssertEqual(rows(99).count, 1)
        XCTAssertEqual(rows(10).count, 50)
        let list = rows(11, limit: 5)
        XCTAssertEqual(list.count, 5)
        XCTAssertTrue(list[0].playing)
        XCTAssertTrue(list.dropFirst().allSatisfy { !$0.playing })
        XCTAssertFalse(rows(11, playing: false)[0].playing)
        XCTAssertNotEqual(list[1], list[2])
    }

    func testDuplicateSelectionDoesNotSurviveEditsOrSongChange() {
        let list = rows(3)
        let queue = Array(repeating: song, count: 100)
        XCTAssertEqual(list[1].target(in: queue, current: 3, revision: revision, occurrence: occurrence), 4)
        XCTAssertNil(list[1].target(in: queue, current: 3, revision: UUID(), occurrence: occurrence))
        XCTAssertNil(list[1].target(in: queue, current: 3, revision: revision, occurrence: UUID()))
        XCTAssertNil(list[1].target(in: queue, current: 5, revision: revision, occurrence: occurrence))
        XCTAssertNil(list[1].target(in: [], current: 0, revision: revision, occurrence: occurrence))
    }
}
