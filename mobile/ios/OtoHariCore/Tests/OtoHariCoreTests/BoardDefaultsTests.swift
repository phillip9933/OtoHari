import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

private let modernRegistry = """
{"pages":{"discover":[{"key":"weekly_set","enabled":true},{"key":"sound_bench","enabled":true},
        {"key":"daily_mixes","enabled":true},{"key":"radio_sections","enabled":true,"available":false},
        {"key":"genre_list","enabled":true,"turned_off":true},{"key":"top_picks","enabled":true}]}}
"""
private let olderRegistry = """
{"pages":{"home":[{"key":"recently_added","enabled":false}],"discover":[
        {"key":"top_picks","enabled":true},{"key":"fresh_releases","enabled":false},{"key":"new_from_followed","enabled":true}]}}
"""

final class BoardDefaultsClientTests: ClientFixture {
    func testDiscoverUsesLiveLanguageAndPreservesListenerTitles() {
        let original = DiscoverLayout()
        XCTAssertEqual(original.label(.byEar, .fr), "À l’oreille")
        XCTAssertEqual(original.label(.weekPreview, .fr, editor: true), "Cette semaine (aperçu)")
        for block in DiscoverBlock.allCases where !block.section {
            XCTAssertEqual(original.label(block, .en), block.title)
            XCTAssertNotEqual(original.label(block, .ja), block.title)
            var renamed = original
            renamed.rename(block, "My title")
            XCTAssertEqual(renamed.label(block, .ja, editor: true), "My title")
            XCTAssertEqual(renamed.order, original.order)
        }
    }

    func testRegistryKeepsModernGenerationEvenWhenWeeklyIsDisabled() throws {
        let modern = try XCTUnwrap(BoardDefaults(data: Data(modernRegistry.utf8)))
        XCTAssertEqual(modern.home, [.added, .listens, .week])
        XCTAssertEqual(modern.discover.visible, [.later, .byEar, .taste, .charts, .year, .requests, .settings, .weekPreview, .mixes])
        XCTAssertEqual(BoardDefaults(encoded: modern.encoded)?.encoded, modern.encoded)
        let off = modernRegistry.replacingOccurrences(of: #""weekly_set","enabled":true"#, with: #""weekly_set","enabled":false"#)
        let disabled = try XCTUnwrap(BoardDefaults(data: Data(off.utf8)))
        XCTAssertEqual(disabled.home, [.added, .listens])
        XCTAssertFalse(disabled.discover.visible.contains(.later))
        XCTAssertFalse(disabled.discover.visible.contains(.topPicks))
        XCTAssertNil(BoardDefaults(data: Data(modernRegistry.replacingOccurrences(of: "sound_bench", with: "weekly_set").utf8)))
        XCTAssertNil(BoardDefaults(encoded: "1|recently_added,recently_added|charts"))
        XCTAssertNil(BoardDefaults(encoded: "2|recently_added|charts"))
    }

    @MainActor func testRegistrySeedsEachListenerOnceAndRespectsEmptyEditsAndExistingPins() async throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let session = try await fixture(providers, challenge, token, modernRegistry, olderRegistry)
            .link(name: "TV") { _ in }
        let store = HomeStorage(defaults: defaults, key: "a")
        try await store.prepareBoards(session)
        try await store.prepareBoards(session)
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/me/section-prefs")
        XCTAssertEqual(calls.last?.httpMethod, "GET")
        let first = try store.load()
        XCTAssertEqual(first.shelves, [.added, .listens, .week])
        XCTAssertFalse(first.recent)
        try store.save(HomeLayout(), replacing: first)
        store.saveDiscover(DiscoverLayout(order: "year"), replacing: store.discover())
        let other = HomeStorage(defaults: defaults, key: "b")
        try await other.prepareBoards(session)
        XCTAssertEqual(try other.load().shelves, [.listens, .topPicks])
        XCTAssertEqual(other.discover().sections, [.topPicks, .newFollowed])
        XCTAssertEqual(try store.load(), HomeLayout())
        XCTAssertEqual(store.discover().visible, [.year])
        let existing = HomeStorage(defaults: defaults, key: "p")
        let pinned = HomeLayout(pins: [Pin(.album, "album", "Example")])
        try existing.save(pinned, replacing: HomeLayout())
        XCTAssertFalse(existing.newProfile)
        try await existing.prepareBoards(session)
        XCTAssertEqual(try existing.load(), pinned)
        XCTAssertEqual(calls.count, 5)
    }

    func testRegistryIsOptionalButCannotHideSessionExpiry() async throws {
        let session = try await fixture(providers, challenge, token, "missing", "expired-session")
            .link(name: "TV") { _ in }
        let missing = try await session.boardDefaults()
        XCTAssertNil(missing)
        do { _ = try await session.boardDefaults(); XCTFail("Expired session") }
        catch DNError.signedOut {}
    }

    func testDeckNeedsBothLocalSelectionAndServerSupport() async throws {
        let legacy = #"{"sections":[],"discover_queue_enabled":true}"#
        let modern = #"{"sections":[],"weekly_set_enabled":true,"discover_queue_enabled":true}"#
        let deck = """
            {"queue_id":"set","items":[
            {"title":"Missing","artist_name":"Band","in_library":true,"musicbrainz_id":"wrong"},
            {"title":"Mine","artist_name":"A","in_library":true,"musicbrainz_id":"11111111-1111-4111-8111-111111111111",
             "recommendation_reason":"Like your picks","local_id":"wrong","cover_url":"https://unrelated.example/file"},
            {"title":"Again","artist_name":"A","in_library":true,"musicbrainz_id":"11111111-1111-4111-8111-111111111111"},
            {"title":"New","artist_name":"B","in_library":false,"musicbrainz_id":"22222222-2222-4222-8222-222222222222"}]}
            """
        let session = try await fixture(providers, challenge, token, legacy, modern, legacy, deck, legacy, deck, legacy, "{}")
            .link(name: "TV") { _ in }
        let layout = HomeLayout()
        let source = BrowseSource(.discover)
        let skip = try await source.load(session, layout: layout)
        XCTAssertTrue(skip.guides.isEmpty)
        let unavailable = try await source.load(session, layout: layout, includeDeck: true)
        XCTAssertTrue(unavailable.guides.first?.notice.contains("This week") == true)
        XCTAssertEqual(calls.count, 5)
        let board = try await session.homeBoard([.deck])
        let chart = try XCTUnwrap(board.guides(.deck).first)
        XCTAssertEqual(chart.items.map(\.title), ["Mine", "New"])
        XCTAssertEqual(chart.items.first?.note, "Like your picks")
        XCTAssertNil(chart.items.first?.album?.albumID)
        XCTAssertTrue(DiscoverLayout(order: "suggestions").rows([], [chart]).isEmpty)
        let order = DiscoverLayout(order: "discover_queue")
        let discover = try XCTUnwrap(QuickMusic.shortcuts(layout).first { $0.title == "Discover" }?.folder)
        let menu = try await discover.load(session, layout: layout, discover: order)
        let sections = try await XCTUnwrap(menu.first?.folder).load(session, layout: layout)
        let playable = try await XCTUnwrap(sections.first?.folder).load(session, layout: layout)
        XCTAssertEqual(playable.map(\.title), ["Mine"])
        let failed = try await source.load(session, layout: layout, includeDeck: true)
        XCTAssertTrue(failed.guides.first?.notice.contains("retry") == true)
        XCTAssertEqual(calls.filter { $0.url?.path == "/dn/api/v3/discover/queue" }.count, 3)
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" && $0.url?.host == "music.example" })
    }

    func testLegacyReleaseRowsShareOneRequestAndRespectSelectionOrder() async throws {
        let document = """
{"sections":[
        {"key":"fresh_releases","content":{"shape":"shelf","shelf":{"title":"New","items":[
        {"kind":"album","title":"One","in_library":true,"local_id":"owned","artist_name":"A"}]}}},
        {"key":"new_from_followed","content":{"shape":"shelf","shelf":{"title":"Followed","items":[
        {"kind":"album","title":"Two","in_library":false,"local_id":"stale","artist_name":"B","musicbrainz_id":"11111111-1111-4111-8111-111111111111"}]}}}]}
"""
        let session = try await fixture(providers, challenge, token, document).link(name: "TV") { _ in }
        let order = [HomeShelf.newFollowed, .fresh]
        let board = try await session.homeBoard(order)
        XCTAssertEqual(calls.count, 4)
        XCTAssertEqual(board.visible, order)
        let guides = order.flatMap { board.guides($0) }
        XCTAssertEqual(guides.flatMap(\.items).map(\.title), ["Two", "One"])
        XCTAssertNil(guides.first?.items.first?.local)
        let layout = DiscoverLayout(order: "fresh_releases,new_from_followed,suggestions")
        XCTAssertEqual(layout.rows([], guides).map(\.block), [.fresh, .newFollowed])
    }
}
