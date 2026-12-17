import XCTest
import Foundation
@testable import OtoHariCore

final class TrackLinkClientTests: ClientFixture {
    func testTrackLinksRespectGuestArtistsAndUnknownIDs() {
        var song = Track(id: "file", title: "Song", artistName: "Guest", albumId: "album", albumTitle: "Record")
        song.artistId = "singer"
        song.albumArtistId = "band"
        song.albumArtistName = "Band"
        XCTAssertEqual(TrackLink.artist.target(song)?.key, "singer")
        XCTAssertEqual(TrackLink.album.target(song)?.key, "album")
        song.artistId = nil
        XCTAssertNil(TrackLink.artist.target(song))
        song.albumArtistName = "Guest"
        XCTAssertEqual(TrackLink.artist.target(song)?.key, "band")
        song.artistId = "../artist"
        XCTAssertNil(TrackLink.artist.target(song))
    }

    func testSparseTrackLinksUseOnlyExactFileAndAlbumAndOnlyOnDemand() async throws {
        let match = """
        {"id":"file","title":"Song","artist_name":"Guest","artist_id":"singer","album_title":"Record",
        "album_id":"album","artist_mbid":"11111111-1111-4111-8111-111111111111"}
        """
        func page(_ value: String) -> String { "{\"items\":[" + value + "]}" }
        let session = try await fixture(providers, challenge, token, page(match.replacingOccurrences(of: "file", with: "other")),
            page(match + "," + match), page(match.replacingOccurrences(of: "\"album\"", with: "\"other\"")),
            page(match), page(match)).link(name: "TV") { _ in }
        var song = Track(id: "file", title: "Song", artistName: "Guest", albumId: "album", albumTitle: "Record")
        song.artistId = "singer"
        let local = try await session.resolveLink(song, link: .artist)
        XCTAssertEqual(local?.key, "singer")
        XCTAssertEqual(calls.count, 3)
        song.artistId = nil
        for _ in 0..<3 {
            let absent = try await session.resolveLink(song, link: .artist)
            XCTAssertNil(absent)
        }
        let artist = try await session.resolveLink(song, link: .artist)
        XCTAssertEqual(artist?.key, "singer")
        XCTAssertEqual(artist?.libraryRadio?.key, "artist:11111111-1111-4111-8111-111111111111")
        let partial = Track(id: "file", title: "Song", artistName: "Guest", albumId: "", albumTitle: "Record")
        let album = try await session.resolveLink(partial, link: .album)
        XCTAssertEqual(album?.key, "album")
    }
}
