import XCTest
@testable import OtoHariCore

final class AlphabetJumpTests: XCTestCase {
    func testSortEligibilityScrubPositionsAndAccentFolding() {
        let artist = LibrarySort(.artistName)
        XCTAssertFalse(AlphabetJump.enabled(artist, count: 30))
        XCTAssertTrue(AlphabetJump.enabled(artist.reversed, count: 31))
        XCTAssertFalse(AlphabetJump.enabled(LibrarySort(.plays), count: 50))
        XCTAssertEqual(AlphabetJump.initial("  Élodie"), "E")
        XCTAssertEqual(AlphabetJump.initial("東京"), "#")
        XCTAssertEqual(AlphabetJump.initial("123"), "#")
        XCTAssertEqual(AlphabetJump.letters[AlphabetJump.index(-1)], "#")
        XCTAssertEqual(AlphabetJump.letters[AlphabetJump.index(1.5)], "Z")
        XCTAssertEqual(AlphabetJump.letters[AlphabetJump.index(1.5 / 27)], "A")
    }

    func testHardwareShortcutsUseDisplayedOrderAndIgnoreNonLetters() {
        for (i, letter) in AlphabetJump.letters.enumerated() {
            XCTAssertEqual(AlphabetJump.shortcut(String(letter).lowercased(), descending: false), i)
            XCTAssertEqual(AlphabetJump.shortcut(String(letter), descending: true), 26 - i)
        }
        for other in ["", "0", " ", "\t", "\u{1b}", "ß", "ab", "あ"] {
            XCTAssertNil(AlphabetJump.shortcut(other, descending: false))
        }
    }

    func testScansOnlyAppendedRowsAndStopsOnRepeatedCursorOrStalledPage() {
        var search = AlphabetJump("Z")
        XCTAssertEqual(search.advance(count: 40, next: "a") { _ in "A" }, .more)
        XCTAssertEqual(search.advance(count: 41, next: nil) { XCTAssertEqual($0, 40); return "Zulu" }, .found(40))
        var absent = AlphabetJump("B")
        XCTAssertEqual(absent.advance(count: 40, next: "a") { _ in "A" }, .more)
        XCTAssertEqual(absent.advance(count: 41, next: "a") { _ in "A" }, .stopped)
        var empty = AlphabetJump("A")
        XCTAssertEqual(empty.advance(count: 0, next: "b") { _ in "x" }, .stopped)
        XCTAssertEqual(empty.advance(count: 1, next: nil) { _ in "Zulu" }, .missing)
    }
}
