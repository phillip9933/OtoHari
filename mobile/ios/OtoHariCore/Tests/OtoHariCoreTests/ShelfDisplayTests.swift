import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

final class ShelfDisplayTests: XCTestCase {
    func testSearchLargeTextAdaptsOnlyTheInheritedDisplay() {
        var pages = LibraryPages()
        var original = pages[.albums]
        original.density = .compact
        original.resize(4)
        pages[.albums] = original
        let large = pages.searchDisplay(for: .albums, saved: nil, largeText: true)
        XCTAssertFalse(large.grid)
        XCTAssertEqual(large.density, .normal)
        XCTAssertEqual(large.columns, 4)
        XCTAssertEqual(pages[.albums], original)
        XCTAssertEqual(pages.searchDisplay(for: .albums, saved: nil, largeText: false), original)
        XCTAssertEqual(pages.searchDisplay(for: .albums, saved: original, largeText: true), original)
    }

    func testDiscoverDisplayAndOrderStayScopedAndKeepUnknownKeys() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = HomeStorage(defaults: defaults, key: "first")
        let other = HomeStorage(defaults: defaults, key: "second")
        defaults.set("weekly_set,future,radio_sections,later,genre_list,later", forKey: "first.discover.order")
        let current = store.discover()
        var draft = current
        draft.move(.later, by: -1)
        draft.move(.genres, by: -1)
        draft.style(.genres, ShelfDisplay(suggested: ShelfDisplay.pins))
        draft.toggle(.past)
        XCTAssertEqual(draft.order, "later,future,genre_list,weekly_set,radio_sections,past_weeks")
        XCTAssertEqual(store.discover().shortcuts, [.week, .later])
        store.saveDiscover(draft, replacing: current)
        XCTAssertEqual(store.discover(), draft)
        XCTAssertTrue(store.displays().isEmpty)
        XCTAssertEqual(other.discover(), DiscoverLayout())
        XCTAssertEqual(DiscoverLayout(order: "garbage,,"), DiscoverLayout())
        let collision = [Pick(Pin(.genre, "g", "Genre"), "Radio stations"),
                         Pick(Pin(.radio, "r", "Station"), "Radio stations"),
                         Pick(Pin(.album, "a", "Album"), "Radio stations")]
        let rows = DiscoverLayout().rows(collision, [])
        XCTAssertEqual(Set(rows.map(\.id)).count, 3)
        XCTAssertEqual(rows.flatMap(\.rows).count, 3)
        XCTAssertTrue(DiscoverLayout(order: "later").rows(collision, []).isEmpty)
    }

    func testStandardPreviewKeepsBothTypesOfSmartPlaylist() {
        let shelf = HomeShelf.smart
        let local = (1...14).map { Pick(Pin(.localSmart, String($0), "Local"), shelf.title) }
        let remote = (1...12).map { Pick(Pin(.smart, String($0), "Account"), shelf.title) }
        let expected = Array(local.prefix(10)) + Array(remote.prefix(10))
        XCTAssertEqual(shelf.standardPreview(local + remote).map { $0.pin }, expected.map { $0.pin })
        XCTAssertEqual(HomeShelf.favorites.standardPreview(local + remote).count, 10)
    }

    func testListAndGridDimensionsSurvivePreviewChanges() {
        var trial = ShelfDisplay(suggested: HomeShelf.added.rawValue)
        XCTAssertEqual(trial.capacity, 4)
        trial.resize(6)
        trial.grid = false
        trial.setRows(6)
        trial.density = .compact
        trial.resize(3)
        trial.resize(7)
        trial.setRows(0)
        XCTAssertEqual(trial.capacity, 18)
        XCTAssertEqual(trial.encoded, "list/6/3/6/compact/show")
        XCTAssertEqual(ShelfDisplay(trial.encoded), trial)
        trial.grid = true
        XCTAssertEqual(trial.capacity, 36)
        trial.preview = false
        XCTAssertEqual(trial.capacity, 0)
        XCTAssertEqual(ShelfDisplay(suggested: ShelfDisplay.recent).capacity, 3)
        XCTAssertEqual(ShelfDisplay.keys.count, Set(ShelfDisplay.keys).count)
    }

    func testScopedDraftSaveCancelAndOpaqueFutureSettings() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let first = HomeStorage(defaults: defaults, key: "a")
        let second = HomeStorage(defaults: defaults, key: "b")
        defaults.set(["daily_mixes", "future", "radio_sections", "future2"], forKey: "a.shelves")
        defaults.set("grid/0/2/2/normal/show", forKey: "a.display.pins")
        defaults.set("future-setting", forKey: "a.display.future")
        let old = try first.load()
        var draft = old
        draft.move(.stations, by: -1)
        draft.toggleRecent()
        XCTAssertEqual(try first.load(), old)
        XCTAssertTrue(first.displays().isEmpty)
        try first.save(draft, replacing: old)
        let new = [ShelfDisplay.pins: ShelfDisplay(suggested: ShelfDisplay.pins)]
        first.saveDisplays(new, replacing: [:])
        XCTAssertEqual(defaults.stringArray(forKey: "a.shelves"), ["radio_sections", "future", "daily_mixes", "future2"])
        XCTAssertEqual(first.displays(), new)
        XCTAssertTrue(second.displays().isEmpty)
        XCTAssertTrue(try second.load().recent)
        first.saveDisplays([:], replacing: new)
        XCTAssertTrue(first.displays().isEmpty)
        XCTAssertEqual(defaults.string(forKey: "a.display.future"), "future-setting")
        for raw in ["", "list/6/3/6/future/show", "grid/0/1/2/normal/show", "list/1/1/7/normal/show",
                    "list/2/99999/2/normal/hide", "grid/2/1/3/normal/unknown"] { XCTAssertNil(ShelfDisplay(raw)) }
    }
}

final class ShelfDisplayClientTests: ClientFixture {
    func testPlaybackContinuesAfterShelfPreviewWithOriginalFiltersAndNoStaleRows() async throws {
        let rows = (1...40).map { #"{"id":"s\#($0)","title":"Song","album_id":"a","artist_name":"Band","album_title":"Album"}"# }
        let first = #"{"items":[\#(rows.joined(separator: ","))],"total":500,"next":"advance"}"#
        let another = rows[0].replacingOccurrences(of: "s1", with: "s41")
        let second = #"{"items":[\#(rows[39]),\#(another)],"total":500,"next":"more"}"#
        let api = try await fixture(providers, challenge, token, first, first, first, second, second, second).link(name: "TV") { _ in }
        let shelves: [HomeShelf] = [.favorites, .rated, .shuffle]
        let home = try await api.homePicks(shelves)
        XCTAssertEqual(home.picks.count, 120)
        for shelf in shelves {
            let next = try XCTUnwrap(home.continuation(shelf))
            XCTAssertEqual(next.extent?.remaining, 460)
            let page = try await next.load(api)
            let url = try XCTUnwrap(calls.last?.url)
            let query = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems)
            XCTAssertEqual(url.path, "/dn/api/v3/library/tracks")
            XCTAssertTrue(query.contains(.init(name: "after", value: "advance")))
            if shelf == .favorites { XCTAssertTrue(query.contains(.init(name: "favorites", value: "true"))) }
            if shelf == .rated {
                XCTAssertTrue(query.contains(.init(name: "rating", value: "4")))
                XCTAssertTrue(query.contains(.init(name: "sort", value: "date_added")))
            }
            if shelf == .shuffle { XCTAssertTrue(query.contains(.init(name: "sort", value: "random"))) }
            let extended = home.appending(shelf, expected: next, page: page)
            XCTAssertEqual(extended.picks.count, 121)
            XCTAssertEqual(extended.picks.last(where: { $0.shelf == shelf.title })?.pin.key, "s41")
            let more = try XCTUnwrap(extended.continuation(shelf))
            XCTAssertEqual(more.cursor, "more")
            let visible = extended.picks.filter { $0.shelf == shelf.title }
            let selection = try XCTUnwrap(shelfSong(visible, at: 40, loaded: extended.picks, next: more))
            XCTAssertEqual(selection.next?.extent?.remaining, 458)
            let count = QueueCount(windowStart: 0, loaded: selection.tracks.count, next: selection.next)
            XCTAssertEqual(count.position(index: selection.index, language: .en), "41 of 499 · 41 loaded")
            XCTAssertEqual(extended.appending(shelf, expected: next, page: page).continuation(shelf), more)
            let overlap = extended.appending(shelf, expected: more, page: page)
            XCTAssertNil(overlap.continuation(shelf))
            XCTAssertEqual(overlap.picks.count, 121)
            XCTAssertEqual(overlap.focusAfterPaging(shelf, previousCount: 41), "track:s41")
        }
    }

    @MainActor func testRatedShelfSkipsOverlappingPagesButKeepsLoadMoreAfterFour() async throws {
        func row(_ cursor: Int) -> String {
            #"{"items":[{"id":"a","title":"Song","artist_name":"Band","album_id":"x","album_title":"Album"}],"total":7,"next":"\#(cursor)"}"#
        }
        let last = #"{"items":[{"id":"b","title":"Song","artist_name":"Band","album_id":"x","album_title":"Album"}]}"#
        let api = try await fixture(providers, challenge, token, row(1), row(2), row(3), row(4), row(5), row(6), last)
            .link(name: "TV") { _ in }
        let home = try await api.homePicks([.rated])
        let first = try XCTUnwrap(home.continuation(.rated))
        let page = try await first.loadShelfPage(api, visible: home.songs(.rated))
        let paused = home.appending(.rated, expected: first, page: page)
        XCTAssertEqual(paused.songs(.rated).map(\.id), ["a"])
        let next = try XCTUnwrap(paused.continuation(.rated))
        XCTAssertEqual(next.cursor, "5")
        XCTAssertEqual(next.extent?.remaining, 2)
        XCTAssertNil(paused.focusAfterPaging(.rated, previousCount: 1))
        let more = try await next.loadShelfPage(api, visible: paused.songs(.rated))
        let complete = paused.appending(.rated, expected: next, page: more)
        XCTAssertEqual(complete.songs(.rated).map(\.id), ["a", "b"])
        XCTAssertNil(complete.continuation(.rated))
        XCTAssertEqual(complete.focusAfterPaging(.rated, previousCount: 1), "track:b")
        for (index, call) in calls.suffix(7).enumerated() {
            let query = try XCTUnwrap(URLComponents(url: XCTUnwrap(call.url), resolvingAgainstBaseURL: false)?.queryItems)
            XCTAssertTrue(query.contains(.init(name: "rating", value: "4")))
            XCTAssertEqual(query.first { $0.name == "after" }?.value, index == 0 ? nil : String(index))
        }
    }

    func testEmptyShelfRefreshDropsOnlyItsOwnCursor() async throws {
        let full = #"{"items":[{"id":"s","title":"Song","album_id":"a","artist_name":"Band","album_title":"Album"}],"next":"next"}"#
        let api = try await fixture(providers, challenge, token, full, full, #"{"items":[]}"#).link(name: "TV") { _ in }
        let home = try await api.homePicks([.favorites, .shuffle])
        let changed = home.replacing(try await api.homePicks([.favorites]))
        XCTAssertNil(changed.continuation(.favorites))
        XCTAssertEqual(changed.continuation(.shuffle), home.continuation(.shuffle))
        XCTAssertEqual(changed.visible, [.shuffle])
    }
}

extension ShelfDisplayTests {
    func testFiltersKeepBothLayoutsAndRejectIncompatibleEdits() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let store = HomeStorage(defaults: defaults, key: "first")
        let other = HomeStorage(defaults: defaults, key: "second")
        var section = FilteredSection()
        section.name = "On repeat"
        section.home = SectionSlot()
        section.home?.after = 2
        section.home?.display = ShelfDisplay(suggested: "library.albums")
        section.library?.after = 5
        section.library?.display = ShelfDisplay(suggested: "library.tracks")
        section.library?.display?.preview = false
        try store.saveFilters([section])
        XCTAssertEqual(try store.filters(), [section])
        XCTAssertEqual(try other.filters(), [])
        XCTAssertEqual(SectionSlot().style(.songs, tv: true).capacity, 5)
        XCTAssertThrowsError(try store.saveFilters([section, section]))
        section.kind = .artists
        section.order = .year
        XCTAssertThrowsError(try store.saveFilters([section]))
        section.order = .name
        section.rules = SmartRules(limit: 1)
        XCTAssertFalse(section.valid)
        XCTAssertEqual(try store.filters().first?.home?.after, 2)
        defaults.set("unknown", forKey: "first.filters")
        XCTAssertThrowsError(try store.filters())
        defaults.set(Data(#"{"version":2,"sections":[]}"#.utf8), forKey: "first.filters")
        XCTAssertThrowsError(try store.filters())
    }
}
