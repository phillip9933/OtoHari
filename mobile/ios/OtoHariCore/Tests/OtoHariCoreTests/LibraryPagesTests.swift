import XCTest
@testable import OtoHariCore
@testable import OtoHariHome

final class LibraryPagesTests: XCTestCase {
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
