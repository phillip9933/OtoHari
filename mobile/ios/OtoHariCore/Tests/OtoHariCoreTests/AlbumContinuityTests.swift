import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class AlbumContinuityTests: XCTestCase {
    private func song(_ id: String, _ number: Int?, _ disc: Int? = nil, album: String = "a", artist: String = "Band") -> Track {
        Track(id: id, title: "Song", artistName: artist, albumId: album, albumTitle: "Live",
              trackNumber: number, discNumber: disc)
    }

    func testOnlyConsecutiveTracksFromTheSameReleaseJoin() throws {
        let a = song("a", 1)
        let b = song("b", 2, 1, artist: "Guest")
        XCTAssertTrue(a.continuesAlbum(b, shuffled: false))
        XCTAssertTrue(b.continuesAlbum(song("c", 1, 2), shuffled: false))
        XCTAssertFalse(a.continuesAlbum(b, shuffled: true))
        XCTAssertFalse(a.continuesAlbum(song("a", 2), shuffled: false))
        XCTAssertFalse(a.continuesAlbum(song("b", 2, album: "edition"), shuffled: false))
        XCTAssertFalse(a.continuesAlbum(song("b", 3), shuffled: false))
        XCTAssertFalse(a.continuesAlbum(song("b", nil), shuffled: false))
        XCTAssertFalse(a.continuesAlbum(song("b", 2, album: "", artist: "Guest"), shuffled: false))
        XCTAssertTrue(a.continuesAlbum(song("b", 2, album: "", artist: "BAND"), shuffled: false))
        let data = try JSONEncoder().encode([a, b])
        XCTAssertEqual(try JSONDecoder().decode([Track].self, from: data), [a, b])
    }

    func testOnlyOuterRampsSurvive() {
        let pair = TrackFades(500, 2000)
        let first = FadeWindow(pair, duration: 10, keepTail: true)
        XCTAssertEqual(first.introEnd, 500_000)
        XCTAssertEqual(first.tailStart, first.end)
        let middle = FadeWindow(pair, duration: 10, keepIntro: true, keepTail: true)
        XCTAssertFalse(middle.enabled)
        let last = FadeWindow(pair, duration: 10, keepIntro: true)
        XCTAssertEqual(last.introEnd, 0)
        XCTAssertEqual(last.tailStart, 8_000_000)
    }
}
