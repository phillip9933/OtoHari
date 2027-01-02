import XCTest
@testable import OtoHariCore

final class GenreDiscoveryClientTests: ClientFixture {
    func testDiscoverShowsFourServerChoicesAndSearchesTheWholeDirectory() {
        func genre(_ name: String) -> Pick { Pick(Pin(.genre, name, name), "Genres") }
        var rows = [Pick(Pin(.artist, "a", "Artist"), "Artists")]
        rows += ["Rock", "rock", "../bad", "Acid Jazz", "Soul", "Folk", "Café", "Jazz"].map(genre)
        rows += (1...500).map { genre("Genre \($0)") }
        rows.append(genre("Nu Jazz"))
        XCTAssertEqual(GenreDirectory.preview(rows), ["Rock", "Acid Jazz", "Soul", "Folk"])
        let directory = GenreDirectory(rows)
        XCTAssertEqual(directory.search("").names.count, 507)
        XCTAssertEqual(directory.search("  ").names.first, "Acid Jazz")
        XCTAssertEqual(directory.search(" jaZZ ").names, ["Jazz", "Acid Jazz", "Nu Jazz"])
        XCTAssertEqual(directory.search(" jaZZ ").exact, "Jazz")
        XCTAssertNil(directory.search("jaz").exact)
        XCTAssertEqual(directory.search("cafe").exact, "Café")
        XCTAssertTrue(directory.search("Ambient").names.isEmpty)
        XCTAssertEqual(genreGuide(" Ambient ")?.genre?.key, "Ambient")
    }

    func testGenreSearchOffersOnlySafeUnmatchedOnlineTerms() throws {
        let source = BrowseSource(.genres, query: "  R&B / Soul  ")
        let related = Pick(Pin(.genre, "R&B / Soul mix", "R&B / Soul mix"), "Genres")
        let exact = Pick(Pin(.genre, "r&b / SOUL", "r&b / SOUL"), "Genres")
        let target = try XCTUnwrap(source.genreSearchGuide([related], libraryOnly: false, offline: false))
        XCTAssertEqual(target.genre?.key, "R&B / Soul")
        XCTAssertEqual(AppLanguage.en[.genreSearchAction].replacingOccurrences(of: "{term}", with: target.title),
                       "Browse “R&B / Soul” as a genre")
        XCTAssertNil(source.genreSearchGuide([related, exact], libraryOnly: false, offline: false))
        XCTAssertNil(source.genreSearchGuide([], libraryOnly: true, offline: false))
        XCTAssertNil(source.genreSearchGuide([], libraryOnly: false, offline: true))
        XCTAssertNil(BrowseSource(.playlists, query: "Jazz").genreSearchGuide([], libraryOnly: false, offline: false))
        XCTAssertNil(BrowseSource(.genres, detail: exact.pin, query: "Jazz").genreSearchGuide([], libraryOnly: false, offline: false))
        for term in ["  ", "../bad", "https://music.example/test", String(repeating: "猫", count: 67)] {
            XCTAssertNil(BrowseSource(.genres, query: term).genreSearchGuide([], libraryOnly: false, offline: false))
        }
    }

    func testGenreRadioPlaysLocalSongsAndKeepsItsOwnHomePin() async throws {
        let plan = #"{"tracks":[{"in_library":true,"local_file_id":"1","track_name":"North","duration_s":12},{"in_library":false,"local_file_id":"external"},{"in_library":true,"local_file_id":"2","track_name":"South","duration_s":12}]}"#
        let session = try await fixture(providers, challenge, token, plan).link(name: "TV") { _ in }
        let guide = try XCTUnwrap(genreGuide(" R&B / Soul "))
        let genre = try XCTUnwrap(guide.genre)
        let station = try XCTUnwrap(guide.playbackStation)
        XCTAssertNil(guide.station)
        XCTAssertEqual(station.key, "genre:R&B / Soul")
        var home = HomeLayout()
        home.toggle(genre)
        home.toggle(station)
        XCTAssertEqual(calls.count, 3)
        let page = try await session.open(station)
        XCTAssertEqual(page.items.map(\.id), ["1", "2"])
        let request = try XCTUnwrap(calls.last)
        XCTAssertEqual(request.url?.path, "/dn/api/v3/discover/radio/plan")
        let body = try XCTUnwrap(try JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? [String: Any])
        XCTAssertEqual(body["seed_type"] as? String, "genre")
        XCTAssertEqual(body["seed_id"] as? String, "R&B / Soul")
        XCTAssertEqual(body["mode"] as? String, "library")
        home.rememberBatch(station, songs: page.items)
        home.toggle(genre)
        XCTAssertFalse(home.contains(genre))
        XCTAssertTrue(home.contains(station))
        XCTAssertEqual(home.savedBatch(station), ["1", "2"])
    }

    func testLocalizedChartAndGenreLabelsKeepCustomNames() {
        for section in ExploreSection.allCases { XCTAssertEqual(section.label(.en), section.rawValue) }
        for period in ChartPeriod.allCases { XCTAssertEqual(period.label(.en), period.rawValue) }
        XCTAssertEqual(ChartPeriod.month.label(.ja), "今月")
        let original = DiscoverLayout()
        var custom = original
        custom.rename(.mixes, "Daily mixes")
        XCTAssertEqual(original.label(.mixes, .ja), "デイリーミックス")
        XCTAssertEqual(custom.label(.mixes, .ja), "Daily mixes")
        XCTAssertEqual(original.sections, custom.sections)
    }

    func testGenreOwnershipAndPopularPaging() async throws {
        let response = """
        {"genre":"R&B / Soul","genre_artwork":{"albums":[{"album_id":"L"},{"album_id":"L"},{"album_id":"https://invalid/unsafe"},{"album_id":"two"},{"album_id":"three"},{"album_id":"four"},{"album_id":"five"}]},"library":{"albums":[{"title":"Local","local_id":"L","in_library":true}],
         "artists":[{"name":"Band","in_library":true,"local_id":"A"}]},
         "popular":{"albums":[{"title":"New","artist_name":"Singer","in_library":false,"local_id":"bad","release_date":"1998"}],
         "artists":[{"name":"Popular artist","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}],
         "has_more_albums":true,"has_more_artists":false}}
        """
        let next = #"{"genre":"R&B / Soul","library":{"albums":[{"title":"Local"}]},"popular":{"artists":[{"name":"More"}]}}"#
        let session = try await fixture(providers, challenge, token, response, next).link(name: "TV") { _ in }
        let pin = try XCTUnwrap(genreGuide(" R&B / Soul ")?.genre)
        let first = try await session.genrePage(pin)
        XCTAssertEqual(first.genreCovers, ["album:L", "album:two", "album:three", "album:four"])
        XCTAssertEqual(first.items.map(\.title), ["Local", "Band", "New", "Popular artist"])
        XCTAssertEqual(first.heading(at: 0), "In your library")
        XCTAssertEqual(first.heading(at: 2), "Popular")
        XCTAssertEqual(first.heading(at: 0, language: .ja), "ライブラリ内")
        XCTAssertEqual(first.heading(at: 2, language: .ja), "人気")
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
