import XCTest
@testable import OtoHariCore
@testable import OtoHariListening

final class LandscapePlayerTests: XCTestCase {
    func testEdgeToEdgeDeckUsesCompactHeaderOnlyOnLandscapePhones() throws {
        let grid = PlayerGrid.template(.studio, wide: true)
        XCTAssertEqual(grid.phoneHeader(.phoneLandscape), .corner)
        XCTAssertEqual(grid.phoneHeader(.phoneLandscape, lyrics: true), .separate)
        XCTAssertEqual(grid.phoneHeader(.phonePortrait), .separate)
        XCTAssertEqual(grid.phoneHeader(.tabletLandscape), .separate)
        XCTAssertEqual(grid.phoneHeader(.tv), .separate)
        XCTAssertEqual(grid.selectSurface(.theme).phoneHeader(.phoneLandscape), .separate)
        XCTAssertEqual(try XCTUnwrap(PlayerGrid.decode(grid.encode())).phoneHeader(.phoneLandscape), .corner)
        var art = try XCTUnwrap(grid.item(.artwork))
        art.h -= 1
        XCTAssertEqual(try XCTUnwrap(grid.putting(art)).phoneHeader(.phoneLandscape), .separate)
    }

    func testPortraitCoverAndImmersiveGridsKeepTheirOwnHeaderRules() {
        let cover = PlayerGrid.starter(wide: false)
        XCTAssertEqual(cover.phoneHeader(.phonePortrait), .cover)
        XCTAssertEqual(cover.phoneHeader(.phonePortrait, lyrics: true), .separate)
        XCTAssertEqual(PlayerGrid.fireplace(wide: true).phoneHeader(.phoneLandscape), .separate)
    }
}

final class ListenerRemixTests: XCTestCase {
    func testDefaultsExplicitOptOutAndLocksSurviveImport() throws {
        var grid = PlayerGrid.template(.studio, wide: false)
        XCTAssertTrue(grid.listenerOptions.contains(.arm))
        for option in grid.listenerOptions { grid = grid.exposing(option, enabled: false) }
        XCTAssertEqual(grid.listenerOptions, [])
        XCTAssertEqual(try XCTUnwrap(PlayerGrid.decode(grid.encode())).studio.remix, [])
        grid = grid.exposing(.arm, enabled: true)
        XCTAssertEqual(grid.listenerOptions, [.arm])
        grid.playerSkin?.locks.insert(.media)
        XCTAssertEqual(grid.listenerOptions, [])
        XCTAssertEqual(grid.exposing(.arm, enabled: false), grid)
    }

    func testLegacyPlayersAreOptInAndOnlyExposeRelevantControls() {
        let original = PlayerGrid.starter(wide: false)
        XCTAssertEqual(original.listenerOptions, [])
        let edited = original.exposing(.surface, enabled: true)
        XCTAssertEqual(edited.listenerOptions, [.surface])
        XCTAssertEqual(edited.exposing(.arm, enabled: true), edited)
        XCTAssertFalse(PlayerGrid.template(.tape, wide: false).listenerOptions.contains(.record))
    }
}
