import XCTest
@testable import OtoHariCore

final class DiscoverProgressTests: ClientFixture {
    private let cold = #"{"refreshing":true,"sections":[]}"#
    private let ready = #"{"refreshing":false,"sections":[{"key":"daily_mixes","content":{"shape":"mixes","mixes":[{"id":"daily-1","name":"Morning","tracks":[{"local_track_id":"1","title":"First","artist_name":"Band","file_format":"wav","duration_seconds":12}]}]}}]}"#
    private let build = DiscoverProgress(["refreshing": true])

    func testColdBoardSettlesWithoutRebuilding() async throws {
        let session = DroppedNeedle.LibrarySession(client: try fixture(cold, cold, ready), token: "beta", device: "TV")
        let first = try await BrowseSource(.discover).load(session, layout: HomeLayout())
        let progress = try XCTUnwrap(first.progress)
        XCTAssertEqual(progress.notice(DiscoverLayout(), empty: true), "Updating recommendations…")
        let result = try await progress.settled(session, includeDeck: false) { self.delays.append($0) }
        XCTAssertEqual(result?.picks.first?.pin.title, "Morning")
        XCTAssertNil(result?.progress?.notice(DiscoverLayout(), empty: false))
        XCTAssertEqual(delays, [2, 3])
        XCTAssertEqual(calls.count, 3)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" && $0.url?.path == "/dn/api/v3/discover" })
    }

    func testTimeoutAndLegacyBoardStopReading() async throws {
        let session = DroppedNeedle.LibrarySession(client: try fixture(cold, cold, cold, cold, cold), token: "beta", device: "TV")
        let result = try await build.settled(session, includeDeck: false) { _ in }
        XCTAssertNil(result)
        XCTAssertEqual(calls.count, 5)
        for doc: Row in [[:], ["refreshing": 1], ["refreshing": "true"]] {
            let legacy = try await DiscoverProgress(doc).settled(session, includeDeck: false) { _ in XCTFail() }
            XCTAssertNil(legacy)
        }
        XCTAssertEqual(calls.count, 5)
    }

    func testHomeLabelsPreserveCustomHeadingsAndStableGroupingKeys() {
        for shelf in HomeShelf.allCases {
            XCTAssertEqual(shelf.title, shelf.label(.en))
            for language in AppLanguage.allCases { XCTAssertFalse(shelf.label(language).isEmpty) }
        }
        var layout = HomeLayout(shelves: [.favorites])
        XCTAssertEqual(layout.title(.favorites, .ja), "お気に入りの曲")
        layout.rename(.favorites, "Daily mixes")
        XCTAssertEqual(layout.title(.favorites, .ja), "Daily mixes")
        XCTAssertEqual(HomeShelf.popularMonth.titleFor(.week, language: .ja), "人気のアルバム · 今週")
    }

    func testNoticesRespectVisibilityAndTitles() throws {
        var layout = DiscoverLayout()
        layout.rename(.mixes, "Today")
        let state = DiscoverProgress(try XCTUnwrap(JSONSerialization.jsonObject(with: Data(#"{"section_states":[{"key":"daily_mixes","state":"needs_taste"},{"key":"unknown","state":"kept"}],"sections":[]}"#.utf8)) as? Row))
        XCTAssertEqual(state.notice(layout, empty: true), "Play more music to help DN build Today.")
        XCTAssertEqual(state.notice(layout, empty: true, language: .ja), "さらに音楽を聴くと、DN が「Today」を作成できます。")
        XCTAssertNil(state.notice(layout, empty: false))
        layout.toggle(.mixes)
        XCTAssertNil(state.notice(layout, empty: true))
    }

    func testCancellationAndMalformedPageDoNotReturnEmptyRows() async throws {
        let session = DroppedNeedle.LibrarySession(client: try fixture(#"{"refreshing":false}"#), token: "beta", device: "TV")
        do {
            _ = try await build.settled(session, includeDeck: false) { _ in throw CancellationError() }
            XCTFail()
        } catch is CancellationError {}
        XCTAssertTrue(calls.isEmpty)
        do {
            _ = try await build.settled(session, includeDeck: false) { _ in }
            XCTFail()
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 1)
    }
}
