import XCTest
@testable import OtoHariCore

final class ListeningLoungeTests: ClientFixture {
    private func board(_ extra: String = "") -> String {
        let picks = (1...22).map { i in
            #"{"album":{"title":"Album \#(i)","artist_name":"Band","in_library":true,"local_id":"release-\#(i)"}}"#
        }.joined(separator: ",")
        return #"{"sections":[\#(extra){"key":"top_picks","content":{"shape":"picks","picks":{"items":[\#(picks)]}}}]}"#
    }

    func testFillsOnlyTheRequestedAndEnabledLounge() async throws {
        let prefs = #"{"pages":{"discover":[{"key":"top_picks","enabled":true},{"key":"listeners_like_you","enabled":true}]}}"#
        let off = prefs.replacingOccurrences(of: "true}]", with: "false}]")
        let session = try await fixture(providers, challenge, token, board(), board(), prefs, board(), off)
            .link(name: "TV") { _ in }
        let source = BrowseSource(.discover)
        let hidden = try await source.load(session, layout: HomeLayout())
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(hidden.guides.map(\.block), [.topPicks])
        let page = try await source.load(session, layout: HomeLayout(), includeLounge: true)
        XCTAssertEqual(page.guides.first { $0.block == .topPicks }?.items.count, 22)
        let lounge = try XCTUnwrap(page.guides.first { $0.block == .lounge })
        XCTAssertEqual(lounge.items.map(\.title), (4...18).map { "Album \($0)" })
        let home = try await session.homePicks([.lounge])
        XCTAssertTrue(home.guides(.lounge).isEmpty)
        XCTAssertEqual(calls.count, 8)
    }

    func testHomeKeepsSimilarListenersFirstWithoutDuplicatesOrAnotherRead() async throws {
        let shelf = """
        {"key":"listeners_like_you","content":{"shape":"shelf","shelf":{"title":"Similar","items":[
            {"kind":"album","title":"Preferred","artist_name":"Band","in_library":true,"local_id":"release-6"}]}}},
        """
        let session = try await fixture(providers, challenge, token, board(shelf)).link(name: "TV") { _ in }
        let home = try await session.homePicks([.lounge])
        let row = try XCTUnwrap(home.guides(.lounge).first)
        XCTAssertEqual(row.title, "Similar")
        XCTAssertEqual(row.items.prefix(4).map(\.title), ["Preferred", "Album 4", "Album 5", "Album 7"])
        XCTAssertEqual(row.items.count, 15)
        XCTAssertEqual(calls.count, 4)
    }
}
