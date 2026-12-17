import XCTest
@testable import OtoHariCore

final class MiniLayoutTests: XCTestCase {
    func testDefaultAndPartialRecovery() {
        XCTAssertEqual(MiniLayout(), MiniLayout(saved: Data("bad data".utf8)))
        let raw = #"{"artwork":false,"secondary":"artist-album","progress":"true","before":"queue","after":"queue"}"#
        let value = MiniLayout(saved: Data(raw.utf8))
        XCTAssertFalse(value.artwork)
        XCTAssertFalse(value.progress)
        XCTAssertEqual(value.before, .queue)
        XCTAssertEqual(value.after, .none)
        XCTAssertEqual(value.secondary.display(artist: "Artist", album: "Album"), "Artist · Album")
        XCTAssertEqual(value.secondary.display(artist: "", album: "Album"), "Album")
        XCTAssertEqual(MiniText.hidden.display(artist: "Artist", album: "Album"), "")
    }

    func testEitherSideCanTakeTheOtherShortcut() throws {
        var start = MiniLayout()
        start.progress = true
        start.place(left: true, button: .queue)
        var swap = start
        swap.place(left: false, button: .queue)
        XCTAssertEqual(swap.before, .next)
        swap.place(left: true, button: .queue)
        XCTAssertEqual(start, swap)
        for left in MiniButton.allCases {
            for right in MiniButton.allCases {
                var options = start
                options.place(left: true, button: left)
                options.place(left: false, button: right)
                XCTAssertEqual(right, options.after)
                XCTAssertTrue(options.before == .none || options.before != right)
                XCTAssertEqual(options, MiniLayout(saved: try options.encode()))
            }
        }
    }
}
