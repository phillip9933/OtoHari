import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

final class LibraryPagesTests: XCTestCase {
    func testPlaylistBrowserMixesSourcesWithoutLosingIdentityOrSourceFilter() {
        let regular = Pick(Pin(.playlist, "same", "Road 10", ""), "Playlists")
        let account = Pick(Pin(.smart, "same", "Road 2", ""), "DN smart playlists")
        let local = Pick(Pin(.localSmart, "same", "Road 1", ""), "Smart playlists on this device")
        let generated = Pick(Pin(.playlist, "auto", "Road 3", ""), "Generated playlists")
        let picks = [regular, account, local, generated]
        let expected = [local, account, generated, regular].map(\.pin.id)
        XCTAssertEqual(picks.orderedPlaylists(shelf: nil, ascending: true).map(\.pin.id), expected)
        XCTAssertEqual(picks.orderedPlaylists(shelf: nil, ascending: false).map(\.pin.id), Array(expected.reversed()))
        for row in picks {
            XCTAssertEqual(picks.orderedPlaylists(shelf: row.shelf, ascending: true).map(\.pin.id), [row.pin.id])
        }
    }

    func testPhoneDirectoryResolvesOnReadAndPersistsOnlyAfterSave() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let first = HomeStorage(defaults: prefs, key: "first")
        let other = HomeStorage(defaults: prefs, key: "other")
        prefs.set("My mixes", forKey: "first.title.library.playlists")
        let old = first.library()
        var links = first.library(phone: true)
        XCTAssertTrue(links.directory)
        XCTAssertEqual(links.order, "playlists,artists,albums,tracks,genres,recently-added,recently-played,favorites")
        XCTAssertEqual(links.toolsIndex, 5)
        XCTAssertEqual(links.label(.playlists, .en), "My mixes")
        XCTAssertFalse(links.visible.contains { links.display($0, tv: false).preview })
        XCTAssertEqual(first.library(phone: true, hasFilters: true), old)
        XCTAssertTrue(old.display(.albums, tv: true).preview)
        XCTAssertNil(prefs.object(forKey: "first.library.links"))
        XCTAssertNil(prefs.object(forKey: "first.library.order"))
        links.move(.artists, by: -1)
        links.toggle(.genres)
        links.toggle(.favorites)
        first.saveLibrary(links, replacing: old)
        let restored = first.library(phone: true)
        XCTAssertEqual(restored, links)
        XCTAssertEqual(restored.order, "artists,playlists,albums,tracks,recently-added,recently-played")
        XCTAssertEqual(restored.toolsIndex, 4)
        XCTAssertEqual(other.library(phone: true).visible, LibraryBlock.phoneOrder)
        links.style(.albums, ShelfDisplay(suggested: LibraryBlock.albums.displayKey))
        XCTAssertFalse(links.directory)
        XCTAssertEqual(links.visible.filter { links.display($0, tv: false).preview }, [.albums])
        links.style(.albums, nil)
        XCTAssertTrue(links.directory)
        links.restoreSections(phone: true)
        XCTAssertEqual(links.visible, LibraryBlock.phoneOrder)
        let raw = #"{"modern":true,"hidden":[],"sections":[{"id":"library-tracks"}]}"#
        let imported = try XCTUnwrap(EarlierLibrary(raw, current: links)).layout
        XCTAssertFalse(imported.linksByDefault)
        XCTAssertTrue(imported.display(.tracks, tv: false).preview)
        prefs.set("tracks,future,artists", forKey: "other.library.order")
        XCTAssertEqual(other.library(phone: true), other.library())
    }

    func testFirstAndLastLibraryFilterKeepPhoneLayoutAfterRestart() throws {
        let suite = UUID().uuidString
        let prefs = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { prefs.removePersistentDomain(forName: suite) }
        let fresh = HomeStorage(defaults: prefs, key: "fresh")
        let earlier = HomeStorage(defaults: prefs, key: "earlier")
        var filter = FilteredSection()
        filter.name = "Repeat"
        filter.library = SectionSlot()
        let links = fresh.library(phone: true)
        XCTAssertThrowsError(try fresh.saveFilters([filter, filter], preserving: links))
        XCTAssertNil(prefs.object(forKey: "fresh.library.order"))
        try fresh.saveFilters([filter], preserving: links)
        XCTAssertEqual(fresh.library(phone: true, hasFilters: true), links)
        try earlier.saveFilters([filter])
        let shelves = earlier.library(phone: true, hasFilters: true)
        XCTAssertFalse(shelves.linksByDefault)
        try earlier.saveFilters([], preserving: shelves)
        XCTAssertEqual(earlier.library(phone: true), shelves)
        XCTAssertEqual(try fresh.filters(), [filter])
    }

    func testDefaultsAndListOnlyGenres() {
        var pages = LibraryPages()
        XCTAssertEqual(LibraryPages.categories.map { pages[$0].columns }, [2, 3, 3, 2, 1, 2])
        XCTAssertEqual(LibraryPages.categories.map { pages[$0].grid }, [true, true, true, false, false, false])
        XCTAssertTrue(LibraryPages.categories.allSatisfy { pages[$0].density == .normal })
        pages[.genres] = pages[.albums]
        pages[.genres].density = .compact
        XCTAssertFalse(pages[.genres].grid)
        XCTAssertEqual(pages[.genres].columns, 1)
        XCTAssertEqual(pages[.genres].density, .compact)
    }

    func testRenameKeepsTheDirectoryUntilDisplayOrOrderChanges() {
        var layout = LibraryLayout()
        layout.rename(.albums, "Records")
        XCTAssertTrue(layout.usesDefaultSections)
        XCTAssertEqual(layout.label(.albums, .ja), "Records")
        layout.style(.albums, ShelfDisplay(suggested: LibraryBlock.albums.displayKey))
        XCTAssertFalse(layout.usesDefaultSections)
        layout.style(.albums, nil)
        XCTAssertTrue(layout.usesDefaultSections)
        layout.move(.albums, by: 1)
        XCTAssertFalse(layout.usesDefaultSections)
        XCTAssertEqual(layout.label(.albums, .en), "Records")
    }

    func testDraftScopeAndReset() throws {
        let suite = UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let first = HomeStorage(defaults: defaults, key: "one")
        let second = HomeStorage(defaults: defaults, key: "two")
        defaults.set("broken", forKey: "one.library.page.artists")
        let original = first.library()
        var draft = original
        draft.pages[.tracks].grid = true
        draft.pages[.tracks].resize(6)
        draft.pages[.tracks].resize(7)
        draft.pages[.tracks].density = .compact
        draft.pages[.favorites].grid = true
        draft.pages[.playlists].grid = false
        draft.pages[.albums].grid = false
        XCTAssertEqual(first.library(), original)
        XCTAssertEqual(original.pages, LibraryPages())
        first.saveLibrary(draft, replacing: original)
        let reopened = first.library()
        XCTAssertEqual(reopened, draft)
        XCTAssertEqual(reopened.pages[.tracks].width, 6)
        XCTAssertEqual(reopened.pages[.favorites].width, 2)
        XCTAssertEqual(reopened.pages[.favorites].density, .normal)
        XCTAssertEqual(reopened.pages[.tracks].density, .compact)
        XCTAssertEqual(reopened.pages[.albums].columns, 3)
        XCTAssertEqual(reopened.pages[.albums].width, 1)
        XCTAssertFalse(reopened.pages[.playlists].grid)
        XCTAssertTrue(reopened.displays.isEmpty)
        XCTAssertTrue(reopened.usesDefaultSections)
        var customized = reopened
        customized.toggle(.genres)
        XCTAssertFalse(customized.usesDefaultSections)
        customized.restoreSections()
        XCTAssertTrue(customized.usesDefaultSections)
        XCTAssertEqual(customized.pages, reopened.pages)
        XCTAssertEqual(second.library(), original)
        first.saveLibrary(LibraryLayout(), replacing: reopened)
        XCTAssertEqual(first.library(), original)
    }
}
