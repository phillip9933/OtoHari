import Foundation
import XCTest
@testable import OtoHariCore

private let portraitID = "aabbaabb-1111-2222-3333-444455556666"
private let portraitURL = "https://upload.wikimedia.org/wikipedia/commons/a/b/Example.jpg"

final class ArtistPortraitClientTests: ClientFixture {
    func testPortraitPreviewOnlyFetchesOnRequestWithoutCredentials() async throws {
        let api = try fixture(providers, challenge, token, "{}", "{\"image\":\"\(portraitURL)\"}", "photo")
        let session = try await api.link(name: "TV") { _ in }
        let artist = try XCTUnwrap(CatalogArtist(id: portraitID, name: "Same", detail: "", local: nil))
        let profile = try await session.catalogProfile(artist)
        XCTAssertEqual(calls.count, 5)
        let data = try await session.linkedPortrait(XCTUnwrap(profile.portrait))
        XCTAssertEqual(data, Data("photo".utf8))
        let request = try XCTUnwrap(calls.last)
        XCTAssertEqual(request.url?.absoluteString, portraitURL)
        XCTAssertEqual(request.httpMethod, "GET")
        XCTAssertTrue((request.allHTTPHeaderFields ?? [:]).isEmpty)
    }
}

final class ArtistPortraitTests: XCTestCase {
    func testRejectOtherDestinationsAndExcessiveImages() {
        for raw in [portraitURL.replacingOccurrences(of: "https:", with: "http:"), portraitURL + "#x",
                    portraitURL + "\\x", portraitURL + "\n", "https://upload.wikimedia.org.example.org/x",
                    "https://upload.wikimedia.org@evil.example/x", "https://upload.wikimedia.org:8080/x",
                    portraitURL + String(repeating: "a", count: 4096)] {
            XCTAssertNil(PortraitLink(raw))
        }
        XCTAssertTrue(ArtistPortrait.valid(width: 5000, height: 4000))
        XCTAssertFalse(ArtistPortrait.valid(width: 5001, height: 4000))
        XCTAssertFalse(ArtistPortrait.valid(width: 8193, height: 1))
        XCTAssertFalse(ArtistPortrait.valid(width: 0, height: 0))
        XCTAssertFalse(ArtistPortrait.valid(width: .max, height: .max))
    }

    func testPortraitsOnlyShareStableIDsForOneListener() throws {
        let artist = Pin(.artist, "local", "Same")
        let key = try XCTUnwrap(ArtistPortrait.identity(owner: "one", artist: artist, tile: nil))
        XCTAssertNotEqual(key, ArtistPortrait.identity(owner: "two", artist: artist, tile: nil))
        XCTAssertNotEqual(key, ArtistPortrait.identity(owner: "one", artist: Pin(.artist, "other", "Same"), tile: nil))
        XCTAssertNil(ArtistPortrait.identity(owner: nil, artist: artist, tile: nil))
        XCTAssertNil(ArtistPortrait.identity(owner: "one", artist: Pin(.album, "local", "Same"), tile: "group:" + portraitID))
        XCTAssertNil(Pick(Pin(.artist, "name:same", "Same"), "").savedArtist)
        var song = Track(id: "1", title: "Song", artistName: "Guest", albumId: "a", albumTitle: "Album")
        song.artistId = "guest"
        song.seed = RadioSeed(["artist_mbid": portraitID])
        let group = Pin(.artist, "id:local", "Same")
        XCTAssertEqual(key, ArtistPortrait.identity(owner: "one", artist: Pick(group, "", [song]).savedArtist, tile: nil))
        song.artistId = "local"
        let linked = try XCTUnwrap(ArtistPortrait.identity(owner: "one", artist: nil, tile: "artist:" + portraitID.uppercased()))
        XCTAssertEqual(linked, ArtistPortrait.identity(owner: "one", artist: Pick(group, "", [song]).savedArtist, tile: nil))
        XCTAssertEqual(linked, ArtistPortrait.identity(owner: "one", artist: Pin(.artist, "local", "Same", radioID: portraitID), tile: nil))
    }
}
