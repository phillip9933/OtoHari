import XCTest
@testable import OtoHariCore

final class GridStudioTests: XCTestCase {
    private let player = PlayerGrid.template(.studio, wide: false)
    private let title = PlayerField.title.rawValue
    private let favorite = PlayerField.favorite.rawValue

    private func studio() throws -> PlayerGrid {
        let grouped = try XCTUnwrap(player.saveGroup(name: "  Front  ", ids: [title, favorite]))
        return grouped.styleItems(ids: [title]) {
            $0.typeArt = "poster"
            $0.rim = "above"
        }.styleItems(ids: [favorite]) { $0.keyArt = "chrome" }
    }

    private func payload(_ grid: PlayerGrid) throws -> [String: Any] {
        try XCTUnwrap(JSONSerialization.jsonObject(with: grid.encode()) as? [String: Any])
    }

    func testStudioSurvivesFileQRDeviceStorageAndHistory() throws {
        var saved = try studio()
        saved.studio.remix = ["record", "arm"]
        saved.studio.followArm = false
        XCTAssertEqual(saved.studio.groups.first?.name, "Front")
        XCTAssertEqual(try payload(saved)["version"] as? Int, 6)
        XCTAssertEqual(try payload(player)["version"] as? Int, 5)
        XCTAssertEqual(PlayerGrid.decode(try saved.encode()), saved)
        XCTAssertEqual(PlayerLayoutCode.readScan(try XCTUnwrap(PlayerLayoutCode.encode(saved))), saved)
        XCTAssertEqual(DeviceLayout.read(try DeviceLayout.encode(saved, compact: true)), saved)
        var history = GridHistory(player)
        history.edit(saved)
        history.undo()
        XCTAssertEqual(history.grid, player)
        history.redo()
        XCTAssertEqual(history.grid, saved)

        let normal = PlayerGrid.starter(wide: false)
        var plain = normal
        plain.studio.remix = []
        plain.backdropDim = 0.22
        XCTAssertEqual(try payload(plain)["backdropDim"] as? Int, 22)
        XCTAssertEqual(PlayerGrid.decode(try plain.encode()), plain)
        plain.studio = LayoutStudio()
        plain.backdropDim = nil
        XCTAssertEqual(try plain.encode(), try normal.encode())
    }

    func testStudioRejectsMismatchedVersionsUnknownFieldsAndInvalidReferences() throws {
        let source = try payload(studio())
        func rejected(_ changed: [String: Any], file: StaticString = #filePath, line: UInt = #line) throws {
            let data = try JSONSerialization.data(withJSONObject: changed)
            XCTAssertNil(PlayerGrid.decode(data), file: file, line: line)
            XCTAssertNil(PlayerLayoutCode.read(String(decoding: data, as: UTF8.self)), file: file, line: line)
        }
        var changed = source
        changed["version"] = 5
        try rejected(changed)
        changed = try payload(player)
        changed["version"] = 6
        try rejected(changed)
        let invalid: [[String: Any]] = [
            ["url": "invalid"], ["followArm": 0], ["remix": ["card", "card"]], ["remix": ["missing"]],
            ["groups": [["name": "Bad", "items": [title, "missing"]]]],
            ["groups": [["name": "Bad", "items": [favorite, favorite]]]],
            ["groups": [["name": "Bad", "items": [title], "url": "invalid"]]]
        ]
        for data in invalid {
            changed = source
            changed["studio"] = data
            try rejected(changed)
        }
        var rows = try XCTUnwrap(source["sections"] as? [[String: Any]])
        rows.reverse()
        changed = source
        changed["sections"] = rows
        XCTAssertNotNil(PlayerGrid.decode(try JSONSerialization.data(withJSONObject: changed)))
        rows[0]["keyArt"] = "unknown"
        changed["sections"] = rows
        try rejected(changed)
    }

    func testGroupReferencesFollowSlotsAndNeverDangle() throws {
        let original = try studio()
        let swapped = try XCTUnwrap(original.changingShortcut(from: .favorite, to: .sleep))
        XCTAssertTrue(swapped.studio.groups[0].items.contains(PlayerField.sleep.rawValue))
        let withoutArt = try XCTUnwrap(swapped.removing(.artwork))
        XCTAssertNil(withoutArt.item(.title)?.rim)
        let remaining = try XCTUnwrap(withoutArt.removing(.sleep))
        XCTAssertEqual(remaining.studio.groups[0].items, [title])
        XCTAssertEqual(remaining, PlayerGrid.decode(try remaining.encode()))
        XCTAssertTrue(try XCTUnwrap(remaining.removing(.title)).studio.groups.isEmpty)
        var artist = try XCTUnwrap(original.item(.artist))
        artist.rim = "above"
        XCTAssertNil(original.putting(artist))
        XCTAssertNil(original.saveGroup(name: "", ids: [title]))
        XCTAssertNil(original.saveGroup(name: "Bad", ids: ["missing"]))
    }

    func testStackAndSelectionMovesAreAtomicUnderLocks() throws {
        let original = try studio()
        let rows = original.stackRows()
        XCTAssertGreaterThanOrEqual(rows.count, 3)
        for index in rows.indices.dropLast() {
            let swapped = try XCTUnwrap(original.moveStack(index: index, direction: 1))
            XCTAssertEqual(swapped.stackRows()[index + 1], rows[index])
            XCTAssertEqual(swapped.moveStack(index: index + 1, direction: -1), original)
            XCTAssertEqual(swapped, PlayerGrid.decode(try swapped.encode()))
        }
        XCTAssertNil(original.moveStack(index: 0, direction: -1))
        XCTAssertNil(original.moveStack(index: 0, direction: 2))
        var locked = original
        locked.playerSkin?.locks = [.card]
        XCTAssertNil(locked.moveStack(index: try XCTUnwrap(rows.firstIndex { $0.contains(title) }), direction: -1))
        XCTAssertNil(locked.saveGroup(name: "Edit", ids: [title]))
        XCTAssertNil(locked.removing(.artwork))
        XCTAssertNil(locked.moveItems(ids: [title, PlayerField.toggle.rawValue], dx: 0, dy: 1))
        let styled = locked.styleItems(ids: Set(locked.tiles.map(\.id))) { $0.cornerRadius = 9 }
        XCTAssertEqual(styled.item(.title), locked.item(.title))
        XCTAssertEqual(styled.item(.toggle)?.cornerRadius, 9)
        XCTAssertEqual(original.styleItems(ids: [title]) { $0.x += 1 }, original)
    }

    func testLCDStylesWholeOwnedCardsButNeverUnselectedButtonsOrRimCaptions() throws {
        for wide in [false, true] {
            let original = PlayerGrid.template(.studio, wide: wide).styleItems(ids: [favorite]) {
                $0.keyArt = "chrome"
                $0.buttonFinish = .silver
            }
            let ids = Set(original.tiles.map(\.id))
            let text = ids.subtracting([favorite])
            XCTAssertNil(original.selectedCard(text))
            let partial = original.styleDisplay(ids: text, tint: .amber)
            XCTAssertEqual(partial.playerSkin, original.playerSkin)
            XCTAssertEqual(partial.styleDisplay(ids: text, tint: nil), original)
            let full = partial.styleDisplay(ids: ids, tint: .green)
            XCTAssertEqual(full.playerSkin?.card.display, .green)
            XCTAssertFalse(full.tiles.contains { $0.lcd != nil })
            let display = try XCTUnwrap(TrackDisplay(full.tiles, skin: full.playerSkin))
            let heart = try XCTUnwrap(full.item(.favorite))
            XCTAssertTrue(display.contains(heart))
            XCTAssertNil(display.face(heart).keyArt)
            XCTAssertNil(display.face(heart).buttonFinish)
            XCTAssertEqual(heart.keyArt, "chrome")
            XCTAssertEqual(heart.buttonFinish, .silver)
            let background = PlayerGrid.deck(wide: false, preset: .halo).item(.artwork)?.artwork
            XCTAssertEqual(heart.keyStyle(background), .push)
            XCTAssertEqual(PlayerGrid.decode(try full.encode()), full)
            var locked = original
            locked.playerSkin?.locks = [.card]
            XCTAssertEqual(locked.styleDisplay(ids: ids, tint: .green), locked)
            let rim = original.styleItems(ids: [title]) { $0.rim = "above" }.withLcd(.green)
            XCTAssertNil(rim.item(.title)?.lcd)
        }
    }

    func testLegacyCommunityOptionsUpgradeOnlyUponExplicitImport() throws {
        let raw = """
        {"format":"droppedneedle-player-layout","version":3,"sections":[
        {"id":"player-title","title":"","preview":true,"grid":{"x":0,"y":0,"w":8,"h":8},
        "showLabel":true,"labelName":"Now","labelPosition":"above","contentWidth":72,"padding":1.25,"icon":"heart"}]}
        """
        XCTAssertNil(PlayerGrid.decode(Data(raw.utf8)))
        let imported = try XCTUnwrap(PlayerLayoutCode.read(raw))
        let tile = try XCTUnwrap(imported.item(.title))
        XCTAssertEqual(tile.contentPadding, 1.25)
        XCTAssertEqual(tile.buttonLabel, "Now")
        XCTAssertEqual(tile.appearance.glyph, "heart")
        XCTAssertEqual(tile.appearance.contentWidth, 72)
        XCTAssertEqual(try payload(imported)["version"] as? Int, 6)
        XCTAssertEqual(PlayerGrid.decode(try imported.encode()), imported)
        XCTAssertEqual(PlayerLayoutCode.readScan(try XCTUnwrap(PlayerLayoutCode.encode(imported))), imported)
        let bad = [("72", "19"), ("72", "100.1"), ("1.25", "32.5"), ("1.25", "\"0.5\""),
                   ("heart", "invalid"), ("player-title", "player-artwork"), ("\"icon\"", "\"customKey\":true,\"icon\"")]
        for (old, replacement) in bad {
            XCTAssertNil(PlayerLayoutCode.read(raw.replacingOccurrences(of: old, with: replacement)))
        }
        for name in TileAppearance.glyphs {
            let file = try XCTUnwrap(PlayerLayoutCode.read(raw.replacingOccurrences(of: "heart", with: name)))
            XCTAssertEqual(file.item(.title)?.appearance.glyph, name)
            XCTAssertEqual(file, PlayerGrid.decode(try file.encode()))
        }
    }

    func testMetadataGroupRendersItsCaptionOnce() throws {
        var tile = PlayerTile(.trackInfo, 0, 0, 20, 6)
        tile.appearance.showLabel = true
        tile.appearance.labelName = "Playing"
        tile.appearance.labelPosition = "above"
        XCTAssertEqual(tile.displayTiles.compactMap(\.buttonLabel), ["Playing"])
        XCTAssertEqual(tile.displayTiles.filter { $0.appearance.hasCaption }.count, 1)
    }

    func testClassicRecordFinishAndIndependentControlOverrides() throws {
        let classic = PlayerGrid.classicRecord(wide: false)
        XCTAssertEqual(classic.tiles.count, 16)
        XCTAssertEqual(classic.item(.artwork)?.artwork.fullRecord, true)
        XCTAssertEqual(classic.item(.artwork)?.artwork.classicWalnut, true)
        XCTAssertEqual(classic.item(.rating)?.iconSize, 20)
        XCTAssertNil(classic.item(.close))
        XCTAssertEqual(PlayerGrid.decode(try classic.encode()), classic)
        XCTAssertNil(PlayerGrid.deck(wide: false, preset: .turntable).item(.artwork)?.artwork.recordCoverage)
        let original = player.styleItems(ids: [PlayerField.toggle.rawValue]) { $0.appearance.customKey = true }
        let applied = original.applyingFinish(classic)
        XCTAssertEqual(applied.item(.toggle), original.item(.toggle))
        XCTAssertEqual(applied.item(.artwork)?.artwork, original.item(.artwork)?.artwork)
        XCTAssertEqual(applied.playerSkin?.media, original.playerSkin?.media)
        XCTAssertEqual(applied.item(.artwork)?.playerFinish, .walnut)
        XCTAssertEqual(applied.item(.previous)?.buttonStyle, .push)
        XCTAssertEqual(applied, PlayerGrid.decode(try applied.encode()))
        XCTAssertNil(applied.selectSurface(.theme).item(.artwork)?.playerFinish)
        var locked = original
        locked.playerSkin?.locks = [.controls, .background]
        XCTAssertEqual(locked, locked.applyingFinish(classic))
    }

    func testRimAndStylusTrackTheSpindleInBothFramings() throws {
        let wide = PlayerGrid.template(.studio, wide: true)
        var caption = try XCTUnwrap(wide.item(.title))
        caption.rim = "above"
        let close = try XCTUnwrap(wide.rimFrame(caption, width: 750, height: 400))
        let fitted = try XCTUnwrap(wide.rimFrame(caption, width: 750, height: 400, framing: .fullDeck))
        XCTAssertEqual(close.cx, 200 - 400 * 0.17758, accuracy: 0.01)
        XCTAssertEqual(close.cy, 200 - 400 * 0.02215, accuracy: 0.01)
        XCTAssertEqual(fitted.cx, 210 - 416 * 0.082, accuracy: 0.01)
        XCTAssertEqual(fitted.cy, 200 + 416 * 0.015, accuracy: 0.01)
        XCTAssertEqual(fitted.size, close.size * 1.04 / 1.19, accuracy: 0.01)
        XCTAssertTrue(fitted.contains(x: fitted.cx, y: fitted.cy - fitted.size * 0.42))
        XCTAssertFalse(fitted.contains(x: fitted.cx, y: fitted.cy + fitted.size * 0.42))
        var last = 0.0
        for step in 0...100 {
            let position = Double(step) / 100
            let angle = RecordSpeed.studioAngle(progress: position) * .pi / 180
            XCTAssertGreaterThan(angle, last)
            last = angle
            let x = 452 - 554 * sin(angle) - 40 * sin(angle + 0.21)
            let y = 554 * cos(angle) + 40 * cos(angle + 0.21) - 349
            XCTAssertEqual(hypot(x, y), 369 - 195 * position, accuracy: 1e-6)
        }
        XCTAssertEqual(RecordSpeed.studioAngle(progress: .nan), RecordSpeed.studioAngle(progress: 0))
    }
}
