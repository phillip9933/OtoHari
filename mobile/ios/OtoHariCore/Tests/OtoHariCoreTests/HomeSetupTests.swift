import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

final class HomeSetupTests: XCTestCase {
    private let local = ShelfDisplay("grid/4/1/2/normal/show")!
    private var initial: HomeSetup {
        HomeSetup(order: HomeArrangement(HomeLayout()), displays: [
            ShelfDisplay.pins: local, HomeShelf.artists.rawValue: local, ShelfDisplay.recent: local])
    }

    func testAndroidCodesKeepHiddenStylesAndPreserveLocalContent() throws {
        let code = "H9C9-D9VU.BAN3-QBAA-AW"
        let next = try XCTUnwrap(initial.preview(code.lowercased()))
        XCTAssertEqual(next.code, code)
        XCTAssertEqual(next.order.shelves, [.popularMonth, .trendingMonth, .byEar])
        XCTAssertEqual(next.displays["popular_month"], ShelfDisplay("grid/6/6/6/spacious/show/all_time"))
        XCTAssertEqual(next.displays["trending_month"], ShelfDisplay("list/1/1/1/compact/hide/this_week"))
        XCTAssertEqual(next.displays[HomeShelf.artists.rawValue], local)
        XCTAssertNil(next.displays[ShelfDisplay.pins])
        XCTAssertNil(next.displays[ShelfDisplay.recent])
        XCTAssertEqual(initial.preview(next.order.code)?.displays, initial.displays)
        for bad in [String(code.dropLast()), code + "X", code.replacingOccurrences(of: "Q", with: "M"),
                    code.replacingOccurrences(of: ".", with: "/"), "AA.BAN3-QBAA-AW", "AA..", "ＡＡ",
                    String(repeating: "x", count: 385)] { XCTAssertNil(initial.preview(bad), bad) }
    }

    func testEveryDisplayAndLongestLayout() throws {
        for n in 0..<10368 { XCTAssertEqual(HomeSetup.pack(try XCTUnwrap(HomeSetup.unpack(n))), n) }
        XCTAssertNil(HomeSetup.unpack(10368))
        let all = HomeSetup(order: HomeArrangement(HomeLayout(shelves: HomeArrangement.slots)),
                            displays: Dictionary(uniqueKeysWithValues: ShelfDisplay.keys.map { ($0, local) }))
        XCTAssertLessThanOrEqual(all.code.count, HomeSetup.limit)
        XCTAssertEqual(initial.preview(all.code)?.code, all.code)
    }

    func testExplicitEmptyHomeRestoresPinsOnlyAndKeepsTheMixRecipe() throws {
        let id = "ab000000-0000-0000-0000-000000000001"
        let raw = """
        {"pins":[{"kind":"mix","id":"\(id)","title":"Road"}],
         "mixes":[{"id":"\(id)","title":"Road","mode":"artists",
         "seeds":[{"id":"\(id)","title":"Band","artist":"Band","artistMbid":"\(id)"}]}]}
        """
        let before = HomeLayout(shelves: [.added])
        let pinned = try EarlierPins(raw: raw, draft: before).adding(to: before)
        let current = HomeSetup(order: HomeArrangement(pinned), displays: initial.displays, titles: [.added: "New"])
        let board = #"{"layouts":{"home":[]},"filters":[],"initialHidden":{"home":[]}}"#
        let setup = try XCTUnwrap(SavedHome(board, current: current)).setup
        let next = setup.order.applying(to: pinned, titles: setup.titles)
        XCTAssertEqual(setup.summary, "Pins only")
        XCTAssertFalse(next.recent)
        XCTAssertTrue(next.shelves.isEmpty)
        XCTAssertEqual(next.mixes.map { $0.id.uuidString.lowercased() }, [id])
        XCTAssertEqual(next.pins, next.mixes.map(\.pin))
        XCTAssertEqual(current.displays, setup.displays)
        XCTAssertEqual(current.titles, setup.titles)
        XCTAssertNil(SavedHome(#"{"layouts":{},"filters":[]}"#, current: current))
        XCTAssertNil(SavedHome(#"{"layouts":{"home":[{"id":"future"}]},"filters":[]}"#, current: current))
    }

    func testEarlierDefaultHeadingReplacesOnlyTheVisibleHeading() throws {
        let before = HomeSetup(order: initial.order, displays: initial.displays, titles: [.added: "New", .listens: "History"])
        let raw = """
        {"modern":true,"layouts":{"home":[{"id":"library-recently-added","title":""},
        {"id":"library-recently-played","title":""},{"id":"discover-weekly_set","title":""}]},
        "initialHidden":{"home":["library-recently-played"]},"filters":[]}
        """
        let draft = try XCTUnwrap(SavedHome(raw, current: before)).setup
        XCTAssertEqual(draft.order.shelves, [.added, .week])
        XCTAssertEqual(draft.titles, [.listens: "History"])
        XCTAssertEqual(before.titles[.added], "New")
    }

    func testSavedHomeRoundTripLeavesOtherProfilesAndUnknownSectionsAlone() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let owner = HomeStorage(defaults: prefs, key: "alice")
        let other = HomeStorage(defaults: prefs, key: "bob")
        let pin = Pin(.album, "album-id", "Local album")
        let first = HomeLayout(pins: [pin], shelves: [.stations])
        try owner.save(first, replacing: HomeLayout())
        prefs.set(["radio_sections", "future"], forKey: "alice.shelves")
        prefs.set("opaque", forKey: "alice.display.future")
        prefs.set("later,radio_sections", forKey: "alice.discover.order")
        let otherBefore = try other.load()
        let snapshot = HomeSetup(order: HomeArrangement(first), displays: owner.displays())
        let json = #"[{"id":"library-albums","title":"My albums","display":{"columns":4}},{"id":"library-tracks","preview":false}]"#
        let proposal = try XCTUnwrap(SavedHome(json, current: snapshot)).setup
        XCTAssertEqual(try owner.load(), first)
        XCTAssertTrue(owner.displays().isEmpty)
        let changed = proposal.order.applying(to: first, titles: proposal.titles)
        try owner.save(changed, replacing: first)
        owner.saveDisplays(proposal.displays, replacing: snapshot.displays)
        let reopened = HomeStorage(defaults: prefs, key: "alice")
        XCTAssertEqual(try reopened.load().shelves, [.libraryAlbums, .tracks])
        XCTAssertEqual(try reopened.load().title(.libraryAlbums), "My albums")
        XCTAssertFalse(try reopened.load().recent)
        XCTAssertEqual(try reopened.load().pins, [pin])
        XCTAssertEqual(reopened.displays()["library_albums"]?.columns, 4)
        XCTAssertEqual(reopened.displays()["library_tracks"]?.preview, false)
        XCTAssertEqual(reopened.discover().order, "later,radio_sections")
        XCTAssertEqual(prefs.stringArray(forKey: "alice.shelves"), ["library_albums", "future", "library_tracks"])
        XCTAssertEqual(prefs.string(forKey: "alice.display.future"), "opaque")
        XCTAssertEqual(try other.load(), otherBefore)
        XCTAssertTrue(other.displays().isEmpty)
    }

    func testEarlierHomeUsesTheSavedServerRegistryBeforeVisibilityAndDeduplication() throws {
        let raw = """
            {"modern":true,"layouts":{"home":[
            {"id":"discover-top_picks","title":"Old slot","preview":false},
            {"id":"discover-weekly_set","title":"Second slot"},
            {"id":"discover-fresh_releases"},{"id":"discover-lastfm_recent_scrobbles"},
            {"id":"library-albums"}]},"initialHidden":{"home":["discover-new_from_your_artists"]},"filters":[]}
            """
        let home = try XCTUnwrap(SavedHome(raw, current: initial))
        XCTAssertEqual(home.setup.order.shelves, [.week, .libraryAlbums])
        XCTAssertEqual(home.setup.titles[.week], "Old slot")
        XCTAssertEqual(home.setup.displays[HomeShelf.week.rawValue]?.preview, false)
        XCTAssertEqual(home.skipped, 1)
        let old = try XCTUnwrap(SavedHome(raw.replacingOccurrences(of: "true", with: "false"), current: initial))
        XCTAssertEqual(old.setup.order.shelves.first, .topPicks)
        XCTAssertTrue(old.setup.order.shelves.contains(.scrobbles))
    }

    func testSavedHomeIsAnExplicitLocalPreview() throws {
        let source = """
{"layouts":{"home":[{"id":"library-recently-played","title":"History","display":{"layout":"grid","columns":5,"listColumns":3,"rows":1,"density":"compact"}},
{"id":"library-albums","hidden":true},{"id":"library-recently-added"},{"id":"discover-weekly_set","preview":false},
{"id":"library-genres"},{"id":"discover-genre_list"},{"id":"discover-top_picks"},{"id":"library-recently-added"},
{"id":"discover-popular_albums"},{"id":"discover-from_your_shelves"},{"id":"filter-private"},{"id":"discover-sound_bench"}],
"library":[{"id":"library-artists"}]},"filters":[{"id":"filter-private","name":"Private"}],"initialHidden":{"home":["discover-top_picks"]}}
"""
        let saved = try XCTUnwrap(SavedHome(source, current: initial))
        XCTAssertEqual(saved.skipped, 1)
        XCTAssertEqual(saved.customTitles, 1)
        let next = saved.setup
        XCTAssertFalse(next.order.recent)
        XCTAssertEqual(next.order.shelves, [.listens, .added, .week, .libraryGenres, .genres,
                                           .popularMonth, .rediscover, .neverPlayed, .byEar])
        XCTAssertEqual(next.displays["recent_listens"]?.encoded, "grid/5/3/1/compact/show")
        XCTAssertEqual(next.displays["weekly_set"]?.encoded, "grid/2/1/2/normal/hide")
        XCTAssertEqual(next.displays[ShelfDisplay.pins], local)
        XCTAssertEqual(next.displays[ShelfDisplay.recent], local)
        XCTAssertNil(next.displays[HomeShelf.byEar.rawValue])
        XCTAssertEqual(next.titles[.listens], "History")
        XCTAssertTrue(next.summary.hasPrefix("History · "))
        XCTAssertEqual(initial.preview(next.code), HomeSetup(order: next.order, displays: next.displays, filters: next.filters))
        XCTAssertEqual(next.preview(next.code), next)
        let legacy = SavedHome(#"[{"id":"library-tracks","display":{"rows":99,"columns":0}}]"#, current: initial)
        XCTAssertEqual(legacy?.setup.displays["library_tracks"]?.encoded, "list/2/1/3/normal/show")
        for bad in ["[]", #"[{"id":"future"}]"#, #"[{"id":"library-albums","hidden":1}]"#,
                    #"{"layouts":{"library":[]},"filters":[]}"#, source + "{}", String(repeating: "[", count: 600),
                    String(repeating: " ", count: 65536) + source] {
            XCTAssertNil(SavedHome(bad, current: initial))
        }
    }
}
