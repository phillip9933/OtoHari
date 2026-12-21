import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class AlbumContinuityTests: XCTestCase {
    private func song(_ id: String, _ number: Int?, _ disc: Int? = nil, album: String = "a", artist: String = "Band") -> Track {
        Track(id: id, title: "Song", artistName: artist, albumId: album, albumTitle: "Live",
              trackNumber: number, discNumber: disc)
    }

    func testDifferentReleaseGroupsOverrideTitleFallbackOnly() throws {
        let group = try XCTUnwrap(RadioSeed(["release_group_mbid": "11111111-1111-4111-8111-111111111111"]))
        let other = try XCTUnwrap(RadioSeed(["release_group_mbid": "22222222-2222-4222-8222-222222222222"]))
        func entry(_ index: Int, _ album: String, _ seed: RadioSeed?) -> Track {
            var track = song(String(index), index, album: album)
            track.seed = seed
            return track
        }
        let first = entry(1, "", group)
        let next = entry(2, "id", other)
        XCTAssertFalse(first.continuesAlbum(next, shuffled: false))
        XCTAssertFalse(first.continuesAlbum(entry(2, "", other), shuffled: false))
        XCTAssertTrue(first.continuesAlbum(entry(2, "id", group), shuffled: false))
        XCTAssertTrue(first.continuesAlbum(entry(2, "id", nil), shuffled: false))
        XCTAssertTrue(entry(1, "id", group).continuesAlbum(next, shuffled: false))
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

    func testFallbackUsesAlbumArtistBeforeGuestCredit() {
        var a = song("1", 1, album: "", artist: "Guest")
        var b = song("2", 2, artist: "Other")
        a.albumArtistName = "Band"
        b.albumArtistName = "BAND"
        XCTAssertTrue(a.continuesAlbum(b, shuffled: false))
        XCTAssertFalse(a.continuesAlbum(b, shuffled: true))
        b.albumArtistName = "Another band"
        XCTAssertFalse(a.continuesAlbum(b, shuffled: false))
        b.albumArtistName = "Band"
        a = song("1", 1, album: "different")
        XCTAssertFalse(a.continuesAlbum(b, shuffled: false))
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
