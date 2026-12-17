import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore
@testable import OtoHariHome

final class SearchHintTests: XCTestCase {
    func testHistoryIsBoundedScopedAndClearable() throws {
        let name = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: name))
        defer { defaults.removePersistentDomain(forName: name) }
        let first = HomeStorage(defaults: defaults, key: "one"), second = HomeStorage(defaults: defaults, key: "two")
        var rows = first.searches
        for index in 0..<15 { rows.add(try XCTUnwrap(SearchHint("Track \(index)", .tracks))) }
        rows.add(try XCTUnwrap(SearchHint("Café", .artists, scope: .contributors)))
        rows.add(try XCTUnwrap(SearchHint("CAFE", .albums)))
        rows.add(try XCTUnwrap(SearchHint("Cafe", .artists, scope: .albums)))
        rows.add(try XCTUnwrap(SearchHint("  café  ", .artists, scope: .contributors)))
        first.saveSearches(rows)
        let saved = first.searches
        XCTAssertEqual(saved.rows.count, 12)
        XCTAssertEqual(saved.rows.first?.term, "café")
        XCTAssertEqual(saved.matching("Cafe", destination: .all, scope: .albums).count, 3)
        XCTAssertEqual(saved.matching("ca", destination: .artists, scope: .contributors).map(\.term), ["café"])
        XCTAssertEqual(saved.rows.first?.downloadCategory, .artists)
        XCTAssertEqual(saved.rows.last?.term, "Track 6")
        XCTAssertTrue(second.searches.rows.isEmpty)
        second.saveSearches(rows)
        first.saveSearches(RecentSearches())
        XCTAssertTrue(first.searches.rows.isEmpty)
        XCTAssertEqual(second.searches.rows.count, 12)
    }

    func testLinksUnsupportedScopesAndMalformedHistoryAreIgnored() throws {
        for input in ["x","  ","art\nist","listen https://music.apple.com/us/song/1?share=private",
                      "spotify:track:private","OTOHARI1:secret",String(repeating: "x", count: 257)] {
            XCTAssertNil(SearchHint(input, .all))
        }
        let data = Data(#"[["https://private","all","all"],["Band","home","all"],["OK","albums","all"],{},[0]]"#.utf8)
        let store = RecentSearches(data)
        XCTAssertEqual(store.rows.map(\.term), ["OK"])
        XCTAssertFalse(store.showHints(BrowseSource(.all, query: "Same"), input: "Same"))
        XCTAssertFalse(store.showHints(BrowseSource(.downloads), input: "Band"))
        XCTAssertTrue(store.showHints(BrowseSource(.all), input: ""))
        XCTAssertTrue(RecentSearches(Data([1])).rows.isEmpty)
    }
}

final class SearchHintClientTests: ClientFixture {
    func testSuggestionsStayInLibraryAndKeepLiteralPlus() async throws {
        let hits = """
        {"artists":[{"id":"a","kind":"artist","in_library":true,"title":"A + B"},
        {"id":"b","kind":"artist","in_library":true,"title":"a + b"},
        {"id":"c","kind":"artist","in_library":false,"title":"Outside"}],
        "albums":[{"id":"d","kind":"album","in_library":true,"title":"Record"}],
        "tracks":[{"id":"s","kind":"track","in_library":true,"title":"Song","track":{"album_id":"d"}}]}
        """
        let session = try await fixture(providers, challenge, token, hits, hits).link(name: "TV") { _ in }
        let first = try await session.libraryHints(XCTUnwrap(SearchHint("A +", .all)))
        XCTAssertEqual(first.map(\.term), ["A + B","Record","Song"])
        let url = try XCTUnwrap(calls.last?.url)
        XCTAssertEqual(url.path, "/dn/api/v3/search")
        let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        XCTAssertTrue(query.contains(.init(name: "scope", value: "library")))
        XCTAssertTrue(query.contains(.init(name: "limit_tracks", value: "5")))
        XCTAssertTrue(url.absoluteString.contains("%2B"))
        let scoped = try await session.libraryHints(XCTUnwrap(SearchHint("A +", .artists, scope: .contributors)))
        XCTAssertEqual(scoped.map(\.scope), [.contributors])
        let skipped = try await session.libraryHints(XCTUnwrap(SearchHint("Band", .playlists)))
        XCTAssertTrue(skipped.isEmpty)
        XCTAssertEqual(calls.count, 5)
    }
}
