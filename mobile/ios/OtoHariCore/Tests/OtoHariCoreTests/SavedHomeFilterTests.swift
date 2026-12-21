import XCTest
import Foundation
@testable import OtoHariCore
@testable import OtoHariHome

private let savedBoard = """
{"layouts":{"home":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","display":{"rows":4,"density":"compact"}},
{"id":"library-playlists"},
{"id":"library-filter-ccc00002-a312-4fec-91c3-234560000000","preview":false},
{"id":"library-filter-ccc00003-a312-4fec-91c3-234560000000"},
{"id":"library-filter-ccc00004-a312-4fec-91c3-234560000000"},
{"id":"library-filter-ccc00005-a312-4fec-91c3-234560000000","hidden":true}],"library":[{"id":"library-filter-ccc00005-a312-4fec-91c3-234560000000"}]},"filters":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","name":"Low stars","kind":"songs","query":"Band","favorites":true,"sort":"date_added","rating":3,"ratingMode":"at_most","formats":["FLAC","mp3","flac"],"formatMode":"without"},
{"id":"library-filter-ccc00002-a312-4fec-91c3-234560000000","name":"Guest artists","kind":"artists","artistScope":"contributors","sort":"album_count","favorites":true},
{"id":"library-filter-ccc00003-a312-4fec-91c3-234560000000","name":"On CD","kind":"albums","rating":4,"sort":"year","formats":["flac"]},
{"id":"library-filter-ccc00004-a312-4fec-91c3-234560000000","name":"All credits","kind":"artists"},
{"id":"library-filter-ccc00005-a312-4fec-91c3-234560000000","name":"Library only","kind":"songs"}]}
"""
private let oneFilter = #"{"layouts":{"home":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000"}]},"filters":[{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","name":"Low stars","kind":"songs","query":"Band","favorites":true,"sort":"date_added","rating":3,"ratingMode":"at_most","formats":["FLAC","mp3","flac"],"formatMode":"without"}]}"#
private let initialHome = HomeSetup(order: HomeArrangement(HomeLayout()), displays: [:])

final class SavedHomeFilterClientTests: ClientFixture {
    func testEditAdjacentFiltersAndBuiltinWithoutMovingTheOtherBoard() throws {
        var first = FilteredSection()
        first.name = "First"
        first.home = SectionSlot()
        first.home?.display = ShelfDisplay(suggested: "library.tracks")
        var second = FilteredSection()
        second.name = "Second"
        second.home = SectionSlot()
        let rows = [first, second]
        let builtins = ["albums", "artists"]
        let ordered = rows.sectionKeys(builtins, home: true)
        XCTAssertEqual(ordered, [first.key, second.key, "albums", "artists"])
        let swapped = rows.inBoardOrder([second.key, first.key, "albums", "artists"], home: true)
        let moved = swapped.inBoardOrder([second.key, "albums", first.key, "artists"], home: true)
        let restored = try FilteredSection.decode(FilteredSection.encode(moved))
        XCTAssertEqual(restored.sectionKeys(builtins, home: true), [second.key, "albums", first.key, "artists"])
        XCTAssertEqual(restored.first?.home?.display, first.home?.display)
        XCTAssertEqual(restored.map(\.library), rows.map(\.library))
        let removed = restored.inBoardOrder([second.key, first.key, "artists"], home: true)
        XCTAssertEqual(removed.sectionKeys(["artists"], home: true), [second.key, first.key, "artists"])
        let hidden = removed.inBoardOrder([first.key, "artists"], home: true)
        XCTAssertNil(hidden.last?.home)
        XCTAssertEqual(hidden.sectionKeys([], home: false), [first.key, second.key])
    }

    func testSharedFiltersRetainSeparateOrderAfterReload() throws {
        let extra = #"{"id":"library-filter-ccc00003-a312-4fec-91c3-234560000000"},{"id":"library-filter-ccc00002-a312-4fec-91c3-234560000000"},"#
        let raw = savedBoard.replacingOccurrences(of: "\"library\":[", with: "\"library\":[" + extra)
        let combined = try XCTUnwrap(SavedHome(raw, current: initialHome)?.withLibrary)
        let rows = try FilteredSection.decode(FilteredSection.encode(XCTUnwrap(combined.filters)))
        XCTAssertEqual(rows.onBoard(true).map(\.name), ["Low stars", "Guest artists", "On CD", "All credits"])
        XCTAssertEqual(rows.onBoard(false).map(\.name), ["On CD", "Guest artists", "Library only"])
        XCTAssertEqual(combined, SavedHome(raw, current: combined)?.withLibrary)
    }

    func testRemoteBrowserPreservesFiltersFromShippingBoard() async throws {
        let saved = try XCTUnwrap(SavedHome(savedBoard, current: initialHome))
        let next = saved.setup
        let filters = try XCTUnwrap(next.filters)
        XCTAssertEqual(saved.filterCount, 4)
        XCTAssertEqual(saved.skipped, 0)
        XCTAssertEqual(try FilteredSection.decode(FilteredSection.encode(filters)), filters)
        XCTAssertTrue(filters.allSatisfy { $0.library == nil })
        XCTAssertEqual(filters.compactMap { $0.home?.after }, [0, 1, 1, 1])
        XCTAssertEqual(filters.first?.home?.display?.encoded, "list/2/1/4/compact/show")
        XCTAssertEqual(filters[1].home?.display?.preview, false)
        XCTAssertEqual(filters[2].home?.display?.grid, true)
        let titles = ["Low stars", "Playlists", "Guest artists", "On CD", "All credits"]
        XCTAssertEqual(next.summary, titles.joined(separator: " · "))
        let layout = next.order.applying(to: HomeLayout())
        let choices = QuickMusic.shortcuts(layout, filters: filters)
        XCTAssertEqual(choices.prefix(5).map(\.title), titles)
        let page = #"{"items":[]}"#
        let api = try await fixture(providers, challenge, token, page, page, page, page).link(name: "TV") { _ in }
        for i in [0, 2, 3, 4] {
            _ = try await XCTUnwrap(choices[i].folder).load(api, layout: layout)
        }
        XCTAssertEqual(calls.count, 7)
        func checkQuery(_ index: Int, _ expected: [String: String]) throws {
            let url = try XCTUnwrap(calls.dropFirst(3 + index).first?.url)
            let query = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
            for (name, value) in expected { XCTAssertEqual(query.first { $0.name == name }?.value, value, name) }
        }
        try checkQuery(0, ["q":"Band", "favorites":"true", "rating":"3", "rating_mode":"at_most",
                           "formats":"flac,mp3", "format_mode":"without", "sort":"date_added", "order":"desc"])
        try checkQuery(1, ["scope":"contributors", "favorites":"true", "sort":"album_count", "order":"desc"])
        try checkQuery(2, ["rating":"4", "rating_mode":"at_least", "formats":"flac", "format_mode":"with",
                           "sort":"year", "order":"desc"])
        try checkQuery(3, ["scope":"all", "sort":"name", "order":"asc"])
    }
}

final class SavedHomeFilterTests: XCTestCase {
    func testLibraryFiltersNeedOptInAndPreserveBothSlots() throws {
        let extra = #"{"id":"library-artists"},{"id":"library-filter-ccc00001-a312-4fec-91c3-234560000000","preview":false},"#
        let raw = savedBoard.replacingOccurrences(of: "\"library\":[", with: "\"library\":[" + extra)
        let blocks: [LibraryBlock] = [.tracks, .artists]
        let preview = try XCTUnwrap(SavedHome(raw, current: initialHome, blocks: blocks))
        XCTAssertTrue(try XCTUnwrap(preview.setup.filters).allSatisfy { $0.library == nil })
        XCTAssertEqual(preview.libraryNames, ["Low stars", "Library only"])
        let combined = try XCTUnwrap(preview.withLibrary)
        let entries = try XCTUnwrap(combined.filters)
        XCTAssertEqual(entries.count, 5)
        XCTAssertEqual(entries.first?.library?.after, 2)
        XCTAssertEqual(entries.first?.library?.display?.preview, false)
        XCTAssertEqual(entries.first?.home?.after, 0)
        XCTAssertEqual(entries.first?.home?.display?.preview, true)
        XCTAssertNil(entries.last?.home)
        XCTAssertEqual(SavedHome(raw, current: combined, blocks: blocks)?.withLibrary, combined)
        let conflict = try XCTUnwrap(SavedHome(raw, current: combined, blocks: blocks.reversed()))
        XCTAssertEqual(conflict.librarySkipped, 2)
        XCTAssertNil(conflict.withLibrary)
        XCTAssertEqual(conflict.setup, combined)
        XCTAssertEqual(preview.setup.code, combined.code)
    }

    func testInvalidLibraryListCannotSilentlyDropFilters() {
        func board(_ library: String) -> SavedHome? {
            let raw = #"{"layouts":{"home":[{"id":"library-albums"}],"library":\#(library)},"filters":[]}"#
            return SavedHome(raw, current: initialHome)
        }
        let row = #"{"id":"library-artists"}"#
        let limit = Array(repeating: row, count: 192).joined(separator: ",")
        XCTAssertNotNil(board("[\(limit)]"))
        XCTAssertNil(board("[\(limit),\(row)]"))
        XCTAssertNil(board("{}"))
    }

    func testLibraryOnlyBoardLeavesCurrentHomeUntouched() throws {
        let raw = oneFilter.replacingOccurrences(of: "\"home\"", with: "\"library\"")
        let preview = try XCTUnwrap(SavedHome(raw, current: initialHome))
        XCTAssertEqual(preview.setup, initialHome)
        XCTAssertEqual(preview.withLibrary?.order, initialHome.order)
        XCTAssertNil(preview.withLibrary?.filters?.first?.home)
        XCTAssertNil(SavedHome(raw.replacingOccurrences(of: "\"id\":", with: "\"hidden\":true,\"id\":"), current: initialHome))
        XCTAssertNil(SavedHome(raw.replacingOccurrences(of: "\"query\":", with: "\"unsupported\":1,\"query\":"), current: initialHome))
    }

    func testCustomHeadingHasAStableRouteAfterReordering() {
        var layout = HomeLayout(shelves: [.playlists, .listens])
        layout.rename(.playlists, "  Road trips  ")
        layout.move(.playlists, by: 1)
        layout.move(.playlists, by: -1)
        XCTAssertEqual(QuickMusic.shortcuts(layout).first?.title, "Road trips")
        layout.rename(.playlists, "")
        XCTAssertEqual(layout.title(.playlists), "Playlists")
        XCTAssertNil(HomeLayout.cleanTitle("Bad\nheading"))
        XCTAssertEqual(HomeLayout.cleanTitle(String(repeating: "a", count: 63) + "🎶"), String(repeating: "a", count: 63))
    }

    private func start(_ filters: [FilteredSection]?) -> HomeSetup {
        HomeSetup(order: initialHome.order, displays: [:], filters: filters)
    }

    func testMergesOnlyCompatibleRowsAndKeepsFiltersOutOfCodes() throws {
        let imported = try XCTUnwrap(SavedHome(oneFilter, current: initialHome)?.setup)
        var item = try XCTUnwrap(imported.filters?.first)
        item.library = SectionSlot()
        item.library?.after = 3
        var existing = item
        existing.home = nil
        let before = start([existing])
        let merged = try XCTUnwrap(SavedHome(oneFilter, current: before)?.setup)
        XCTAssertEqual(merged.filters, [item])
        XCTAssertEqual(SavedHome(oneFilter, current: merged)?.setup, merged)
        XCTAssertEqual(merged.code, HomeSetup(order: merged.order, displays: [:]).code)
        XCTAssertEqual(before.preview(merged.code)?.filters, before.filters)
        XCTAssertEqual(merged.preview("AAWB-XY3")?.filters, merged.filters)
        var renamed = existing
        renamed.query = "Changed"
        var moved = item
        moved.home?.after = 6
        for conflict in [renamed, moved] {
            XCTAssertNil(SavedHome(oneFilter, current: start([conflict])))
            let other = try XCTUnwrap(SavedHome(savedBoard, current: start([conflict])))
            XCTAssertEqual(other.skipped, 1)
            XCTAssertEqual(other.setup.filters?.first, conflict)
        }
        XCTAssertNil(SavedHome(oneFilter, current: start(nil)))
        let full = (0..<64).map { _ -> FilteredSection in
            var local = FilteredSection()
            local.name = "Local"
            return local
        }
        XCTAssertNil(SavedHome(oneFilter, current: start(full)))
    }

    func testInvalidOrAmbiguousRulesCannotBroadenResults() throws {
        let row = String(try XCTUnwrap(oneFilter.components(separatedBy: "\"filters\":[").last).dropLast(2))
        for (old, new) in [("at_most","future"), ("date_added","unknown"), ("true","1"), ("FLAC","flac,aac"),
                           ("3,","6,"), ("\"rating\":","\"extra\":true,\"rating\":"), (row, row + "," + row)] {
            XCTAssertNil(SavedHome(oneFilter.replacingOccurrences(of: old, with: new), current: initialHome), old)
        }
    }
}
