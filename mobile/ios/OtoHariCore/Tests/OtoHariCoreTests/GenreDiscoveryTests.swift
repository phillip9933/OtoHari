import XCTest
@testable import OtoHariCore

final class GenreDiscoveryClientTests: ClientFixture {
    func testGenreOwnershipAndPopularPaging() async throws {
        let response = """
        {"genre":"R&B / Soul","library":{"albums":[{"title":"Local","local_id":"L","in_library":true}],
         "artists":[{"name":"Band","in_library":true,"local_id":"A"}]},
         "popular":{"albums":[{"title":"New","artist_name":"Singer","in_library":false,"local_id":"bad","release_date":"1998"}],
         "artists":[{"name":"Popular artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}],
         "has_more_albums":true,"has_more_artists":false}}
        """
        let next = #"{"genre":"R&B / Soul","library":{"albums":[{"title":"Local"}]},"popular":{"artists":[{"name":"More"}]}}"#
        let session = try await fixture(providers, challenge, token, response, next).link(name: "TV") { _ in }
        let pin = try XCTUnwrap(genreGuide(" R&B / Soul ")?.genre)
        let first = try await session.genrePage(pin)
        XCTAssertEqual(first.items.map(\.title), ["Local", "Band", "New", "Popular artist"])
        XCTAssertEqual(first.heading(at: 0), "In your library")
        XCTAssertEqual(first.heading(at: 2), "Popular")
        XCTAssertNil(first.heading(at: 1))
        XCTAssertEqual(first.items[0].album?.albumID, "L")
        XCTAssertEqual(first.items[1].local?.key, "A")
        XCTAssertEqual(first.items[2].album?.owned, false)
        XCTAssertNil(first.items[2].album?.albumID)
        XCTAssertEqual(first.items[2].note, "1998")
        XCTAssertNotNil(first.items[3].artist)
        XCTAssertEqual(first.next, 24)
        let more = try await session.genrePage(pin, offset: XCTUnwrap(first.next))
        XCTAssertEqual(more.items.map(\.title), ["More"])
        XCTAssertEqual(more.heading(at: 0), "Popular")
        XCTAssertNil(more.next)
        let url = try XCTUnwrap(calls.last?.url)
        let parts = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false))
        XCTAssertEqual(parts.percentEncodedPath.split(separator: "/").count, 6)
        XCTAssertEqual(parts.path, "/dn/api/v3/home/genre/R&B / Soul")
        for key in ["limit", "album_offset", "artist_offset"] {
            XCTAssertEqual(parts.queryItems?.first { $0.name == key }?.value, "24")
        }
    }

    func testRejectInvalidGenreAndWrongResponse() async throws {
        for name in ["", "  ", ".", "..", "../test", "a/../b", String(repeating: "夜", count: 67)] {
            XCTAssertNil(genreGuide(name))
        }
        let session = try await fixture(providers, challenge, token, #"{"genre":"wrong"}"#).link(name: "TV") { _ in }
        let pin = try XCTUnwrap(genreGuide("Jazz")?.genre)
        for offset in [-1, Int.max, 0] {
            do { _ = try await session.genrePage(pin, offset: offset); XCTFail() }
            catch DNError.invalidResponse {}
        }
        XCTAssertEqual(calls.count, 4)
    }
}
