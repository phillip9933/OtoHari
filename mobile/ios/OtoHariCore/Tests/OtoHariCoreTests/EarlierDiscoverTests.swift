import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

final class EarlierDiscoverTests: XCTestCase {
    func testMigrationPreservesVisibilityDisplayAndAccount() throws {
        let raw = """
            {"modern":true,"hidden":["discover-genre_list"],"sections":[
            {"id":"discover-top_picks","title":"  Today's picks  ","preview":false,"display":{"layout":"list","listColumns":3,"rows":4,"density":"compact"}},
            {"id":"discover-weekly_set"},{"id":"discover-unexplored_genres"},{"id":"discover-sound_bench","title":"Listen"},
            {"id":"discover-fresh_releases","hidden":true},{"id":"discover-new_from_followed"},
            {"id":"discover-lastfm_weekly_artist_chart"},{"id":"discover-unknown"},{"id":"discover-radio_sections"}]}
            """
        let current = DiscoverLayout(order: "weekly_set,future")
        let review = try XCTUnwrap(EarlierDiscover(raw, current: current))
        let draft = review.layout
        XCTAssertEqual(draft.order, "preview_week,sound_bench,radio_sections,future")
        XCTAssertEqual(review.skipped, 4)
        XCTAssertEqual(draft.rows([], []).first?.title, "Today's picks")
        XCTAssertEqual(draft.titles[.byEar], "Listen")
        XCTAssertEqual(draft.displays[.weekPreview], ShelfDisplay(grid: false, columns: 2, listColumns: 3, rows: 4, density: .compact, preview: false))
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = HomeStorage(defaults: defaults, key: "one")
        store.saveDiscover(draft, replacing: current)
        XCTAssertEqual(store.discover(), draft)
        XCTAssertTrue(HomeStorage(defaults: defaults, key: "two").discover().titles.isEmpty)
        store.saveDiscover(current, replacing: draft)
        XCTAssertEqual(store.discover(), current)
    }

    func testRenamingKeepsFocusIdentityAndOrder() {
        let base = DiscoverLayout(order: "from_your_shelves")
        let album = Pick(Pin(.album, "id", "Album"), "Rediscover")
        var draft = base
        draft.rename(.albums, "  My albums ")
        XCTAssertEqual(draft.rows([album], []).first?.title, "My albums")
        XCTAssertEqual(draft.rows([album], []).first?.id, base.rows([album], []).first?.id)
        draft.rename(.albums, " ")
        XCTAssertEqual(base, draft)
    }

    func testLegacyAndInvalid() {
        let raw = #"{"modern":false,"hidden":[],"sections":[{"id":"discover-top_picks"},{"id":"discover-lastfm_weekly_album_chart"}]}"#
        XCTAssertEqual(EarlierDiscover(raw, current: DiscoverLayout())?.layout.visible, [.topPicks, .weeklyAlbums])
        for invalid in [raw + "x", raw.replacingOccurrences(of: "false", with: "0"),
                        raw.replacingOccurrences(of: "discover-", with: "other-"),
                        raw.replacingOccurrences(of: "\"id\"", with: "\"hidden\":true,\"id\""),
                        raw.replacingOccurrences(of: "\"id\"", with: "\"hidden\":0,\"id\""),
                        String(repeating: " ", count: 65537) + raw] {
            XCTAssertNil(EarlierDiscover(invalid, current: DiscoverLayout()))
        }
    }
}
