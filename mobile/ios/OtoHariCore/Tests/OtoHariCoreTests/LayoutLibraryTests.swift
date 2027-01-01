import XCTest
@testable import OtoHariCore

final class LayoutLibraryTests: XCTestCase {
    func testShortcutChangesKeepGeometryAndRespectLockedParts() throws {
        let grid = PlayerGrid.template(.studio, wide: false)
        let slot = try XCTUnwrap(grid.item(.lyrics))
        let swap = try XCTUnwrap(grid.changingShortcut(from: .lyrics, to: .queue))
        XCTAssertEqual(slot.x, swap.item(.queue)?.x)
        XCTAssertEqual(grid, swap.changingShortcut(from: .queue, to: .lyrics))
        let changed = try XCTUnwrap(grid.changingShortcut(from: .lyrics, to: .download))
        XCTAssertNil(changed.item(.lyrics))
        XCTAssertEqual(slot.w, changed.item(.download)?.w)
        XCTAssertEqual(grid.playerSkin, changed.playerSkin)
        XCTAssertNil(grid.changingShortcut(from: .toggle, to: .sleep))
        XCTAssertNil(grid.changingShortcut(from: .lyrics, to: .more))
        var locked = grid
        locked.playerSkin?.locks.insert(.shortcuts)
        XCTAssertNil(locked.changingShortcut(from: .lyrics, to: .favorite))
        XCTAssertEqual(try PlayerGrid.decode(changed.encode()), changed)
    }

    func testHeadingsSurviveEditingAndCodeSharing() throws {
        let title = String(repeating: "🎵", count: 32)
        let raw = """
        {"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-up-next","title":"\(title)","preview":true,"grid":{"x":0,"y":0,"w":25,"h":12}},
            {"id":"player-toggle","title":"Music","showLabel":true,"labelName":" Listen ","preview":true,"grid":{"x":10,"y":15,"w":10,"h":6}}]}
        """
        let grid = try XCTUnwrap(PlayerGrid.decode(Data(raw.utf8)))
        let next = try XCTUnwrap(grid.item(.upNext))
        XCTAssertEqual(next.displayTitle, title)
        XCTAssertNil(next.heading)
        var toggle = try XCTUnwrap(grid.item(.toggle))
        XCTAssertEqual(toggle.heading, "Music")
        XCTAssertEqual(toggle.buttonLabel, "Listen")
        toggle.appearance.labelName = " "
        XCTAssertEqual(toggle.buttonLabel, "Music")
        XCTAssertNil(toggle.heading)
        let edited = try XCTUnwrap(grid.putting(toggle))
        XCTAssertEqual(edited, PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(edited))))
        XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: title, with: title + "x").utf8)))
        XCTAssertNil(PlayerGrid.decode(Data(raw.replacingOccurrences(of: "\"Music\"", with: "false").utf8)))
    }

    func testSeasonalWidgetsAndClockSettingsRoundTrip() throws {
        for month in 1...12 {
            XCTAssertEqual(Decorations.december.visible(month: month), month == 12)
            XCTAssertTrue(Decorations.always.visible(month: month))
            XCTAssertFalse(Decorations.off.visible(month: month))
        }
        for wide in [true, false] {
            let original = PlayerGrid.starter(wide: wide)
            XCTAssertTrue(String(decoding: try original.encode(), as: UTF8.self).contains("\"version\":3"))
            var backdrop = try XCTUnwrap(original.free(.fireplace))
            XCTAssertEqual(backdrop, PlayerTile(.fireplace, 0, 0, 30, 40))
            backdrop.hands = .sword
            XCTAssertFalse(backdrop.valid)
            backdrop.hands = nil
            backdrop.decorations = .always
            backdrop.crackle = true
            backdrop.still = false
            let grid = PlayerGrid.fireplace(wide: wide)
            XCTAssertFalse(grid.needsToggle)
            XCTAssertTrue(grid.immersive)
            var partial = backdrop
            partial.h = 20
            XCTAssertFalse(try XCTUnwrap(grid.putting(partial)).immersive)
            var clock = try XCTUnwrap(grid.item(.clock))
            XCTAssertFalse(clock.field.button)
            clock.crackle = true
            XCTAssertFalse(clock.valid)
            clock.crackle = nil
            let text = String(decoding: try grid.encode(), as: UTF8.self)
            XCTAssertNil(PlayerGrid.decode(Data(text.replacingOccurrences(of: "\"version\":4", with: "\"version\":3").utf8)))
            for face in ClockFace.allCases {
                clock.clockFace = face
                clock.seconds = true
                clock.clockFormat = .twentyFour
                clock.hands = .sword
                let saved = try XCTUnwrap(grid.putting(clock)?.putting(backdrop))
                XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(saved))), saved)
                let json = String(decoding: try saved.encode(), as: UTF8.self)
                XCTAssertNil(PlayerGrid.decode(Data(json.replacingOccurrences(of: "\"always\"", with: "\"sometimes\"").utf8)))
            }
        }
    }

    func testFullFireplaceNeedsNoControlTilesAndRespectsManualSizing() throws {
        for wide in [true, false] {
            let preset = PlayerGrid.fireplace(wide: wide)
            let custom = try XCTUnwrap(preset.removing(.close)?.removing(.more)?.removing(.transport)?.removing(.output))
            XCTAssertTrue(custom.immersive)
            XCTAssertFalse(custom.needsToggle)
            XCTAssertEqual(custom.displayTiles.map(\.field), [.fireplace, .clock, .title, .artist])
            let bare = try XCTUnwrap(custom.removing(.clock)?.removing(.title)?.removing(.artist))
            let restored = try XCTUnwrap(PlayerGrid.decode(try bare.encode()))
            XCTAssertTrue(restored.immersive)
            XCTAssertFalse(restored.needsToggle)
            XCTAssertEqual(restored.tiles.map(\.field), [.fireplace])
            var tile = try XCTUnwrap(restored.item(.fireplace))
            tile.padding = 4
            let padded = try XCTUnwrap(restored.putting(tile))
            XCTAssertFalse(padded.immersive)
            XCTAssertTrue(padded.needsToggle)
            tile.padding = 0
            tile.w = 29
            XCTAssertFalse(try XCTUnwrap(restored.putting(tile)).immersive)
        }
    }

    func testCrackleFollowsOnlyLocalMusicAtTheChosenVolume() throws {
        var fire = try XCTUnwrap(PlayerGrid.fireplace(wide: true).item(.fireplace))
        XCTAssertEqual(fire.fireplaceVolume(rendering: true, localVolume: 100), 0)
        fire.crackle = true
        XCTAssertEqual(fire.fireplaceVolume(rendering: true, localVolume: 100), 0.22, accuracy: 0.0001)
        XCTAssertEqual(fire.fireplaceVolume(rendering: true, localVolume: 25), 0.055, accuracy: 0.0001)
        XCTAssertEqual(fire.fireplaceVolume(rendering: false, localVolume: 100), 0)
        for level in [nil, -1, 0, 101] {
            XCTAssertEqual(fire.fireplaceVolume(rendering: true, localVolume: level), 0)
        }
        fire.still = true
        XCTAssertEqual(fire.fireplaceVolume(rendering: true, localVolume: 100), 0)
    }

    func testEveryTargetCanBrowseAndSaveAllPresetTypesOffline() throws {
        for target in LayoutTarget.allCases {
            let presets = LayoutChoice.builtIns(target)
            XCTAssertEqual(Set(presets.map(\.id)).count, 10)
            XCTAssertEqual(LayoutCategory.allCases.map { k in presets.filter { $0.category == k }.count }, [2, 2, 3, 3])
            XCTAssertEqual(presets.compactMap(\.featured), [.studio, .tape])
            XCTAssertTrue(presets.contains { $0.name == "Portable CD player" })
            XCTAssertFalse(presets.contains { $0.name == "Discman" })
            var shelf = try XCTUnwrap(LayoutShelf(nil))
            for item in presets {
                let saved = try XCTUnwrap(LayoutChoice.saved(item.name, target: target, grid: item.grid))
                let data = try XCTUnwrap(shelf.adding(saved), item.name)
                shelf = try XCTUnwrap(LayoutShelf(data))
                XCTAssertEqual(shelf.copies.first { $0.id == saved.id }?.grid, item.grid)
                XCTAssertNil(shelf.adding(saved))
            }
            XCTAssertEqual(shelf.copies.count, presets.count)
        }
    }

    func testOnlyIdenticalPresetsAreDeduplicated() throws {
        let target = LayoutTarget.phonePortrait
        let grid = PlayerGrid.template(.studio, wide: false)
        let copy = try XCTUnwrap(LayoutChoice.saved("My studio", target: target, grid: grid))
        let library = LayoutChoice.local(target, grids: [target: grid], copies: [copy])
        XCTAssertFalse(library.contains { $0.id == "active" })
        XCTAssertTrue(library.contains { $0.id == copy.id })
        let retired = PlayerGrid.template(.sleeve, wide: false)
        let preserved = LayoutChoice.local(target, grids: [target: retired], copies: [])
        XCTAssertEqual(preserved.first?.id, "active")
        XCTAssertEqual(preserved.first?.grid, retired)
    }

    func testScaledPreviewAndUndoLeaveTheActiveLayoutAlone() throws {
        let grid = PlayerGrid.dials(wide: true)
        let active = [LayoutTarget.phoneLandscape: grid]
        let copy = try XCTUnwrap(LayoutChoice.saved(" Deck ", target: .phoneLandscape, grid: .record(wide: true, halo: true)))
        let local = LayoutChoice.local(.tv, grids: active, copies: [copy])
        XCTAssertEqual(local[1].name, "Deck")
        XCTAssertTrue(local[1].label(for: .tv).contains("Scaled from Phone landscape"))
        var draft = GridHistory(grid)
        draft.edit(local[1].grid)
        draft.undo()
        XCTAssertEqual(draft.grid, grid)
        XCTAssertEqual(active[.phoneLandscape], grid)
        XCTAssertFalse(LayoutChoice.local(.tabletPortrait, grids: active, copies: [copy]).contains { $0.removable })
    }

    func testFutureEntriesSurviveSaveAndDelete() throws {
        let shelf = try XCTUnwrap(LayoutShelf(Data(#"{"future":{"version":9,"data":"keep"}}"#.utf8)))
        let grid = PlayerGrid.starter(wide: false)
        XCTAssertNil(LayoutChoice.saved(" ", target: .phonePortrait, grid: grid))
        XCTAssertNil(LayoutShelf(Data("invalid".utf8)))
        let item = try XCTUnwrap(LayoutChoice.saved("Morning", target: .phonePortrait, grid: grid))
        let data = try XCTUnwrap(shelf.adding(item))
        let next = try XCTUnwrap(LayoutShelf(data))
        XCTAssertNil(next.removing("future"))
        let after = try XCTUnwrap(next.removing(item.id))
        XCTAssertTrue(String(decoding: after, as: UTF8.self).contains("keep"))
    }
}
