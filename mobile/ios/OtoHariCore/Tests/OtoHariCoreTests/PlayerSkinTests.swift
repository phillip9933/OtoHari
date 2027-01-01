import XCTest
#if canImport(CoreGraphics)
import CoreGraphics
#endif
@testable import OtoHariCore

final class PlayerSkinTests: XCTestCase {
    func testAllDesignsAndOverridesSurviveSharing() throws {
        XCTAssertEqual(PlayerSkin.Preset.allCases.count, 9)
        for wide in [false, true] {
            for preset in PlayerSkin.Preset.allCases {
                var grid = PlayerGrid.template(preset, wide: wide)
                XCTAssertEqual(grid.playerSkin, preset.style)
                XCTAssertTrue(grid.tiles.allSatisfy(grid.accepts))
                XCTAssertEqual(grid.item(.favorite)?.x, 25)
                XCTAssertEqual(grid.item(.toggle)?.w, wide ? 3 : 8)
                XCTAssertEqual(grid.item(.previous)?.padding, 5)
                XCTAssertEqual(grid.item(.next)?.padding, 5)
                XCTAssertEqual(grid.item(.artwork)?.artwork.style, "cover")
                grid.playerSkin?.center = .gold
                grid.playerSkin?.zoom = 165
                grid.playerSkin?.depth = 5
                grid.playerSkin?.spin = false
                grid.playerSkin?.lamp = false
                grid.playerSkin?.locks = [.controls, .media]
                grid.backdropDim = 0.22
                grid.backdropBlur = 0.35
                let raw = try grid.encode()
                let json = try XCTUnwrap(JSONSerialization.jsonObject(with: raw) as? [String: Any])
                XCTAssertEqual(json["version"] as? Int, 5)
                XCTAssertEqual(json["backdropDim"] as? Int, 22)
                XCTAssertEqual(json["backdropBlur"] as? Int, 35)
                XCTAssertEqual(PlayerGrid.decode(raw), grid)
                XCTAssertEqual(DeviceLayout.read(try DeviceLayout.encode(grid)), grid)
                XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))), grid)
            }
        }
    }

    func testPictureDiscRetainsItsCropWhenChangingCoverageAndSharing() throws {
        for wide in [false, true] {
            var grid = PlayerGrid.template(.studio, wide: wide)
            grid.playerSkin?.zoom = 155
            grid.playerSkin?.cropX = 0
            grid.playerSkin?.cropY = 100
            let aperture = try XCTUnwrap(grid.playerSkin).coverWindow()
            for full in [true, false] {
                var tile = try XCTUnwrap(grid.item(.artwork))
                tile.artwork.recordCoverage = full ? "full" : "label"
                grid = try XCTUnwrap(grid.putting(tile))
                let restored = try XCTUnwrap(PlayerGrid.decode(try grid.encode()))
                XCTAssertEqual(restored.item(.artwork)?.artwork.fullRecord, full)
                XCTAssertEqual(restored.playerSkin?.media, .realistic)
                XCTAssertEqual(restored.playerSkin?.coverWindow(), aperture)
                XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))), grid)
            }
        }
    }

    func testSkinTilePercentagesAndLayerOrderRoundTrip() throws {
        var grid = PlayerGrid.template(.tape, wide: false)
        var tile = try XCTUnwrap(grid.item(.title))
        for (percent, layer) in [(0, -50), (1, -21), (35, 21), (100, 50)] {
            tile.backgroundOpacity = Double(percent) / 100
            tile.setZIndex(layer, inSkin: true)
            grid = try XCTUnwrap(grid.putting(tile))
            let data = try grid.encode()
            let root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
            let rows = try XCTUnwrap(root["sections"] as? [[String: Any]])
            let entry = try XCTUnwrap(rows.first { $0["id"] as? String == tile.id })
            XCTAssertEqual(entry["backgroundOpacity"] as? Int, percent)
            XCTAssertEqual(entry["zIndex"] as? Int, layer)
            XCTAssertEqual(PlayerGrid.decode(data), grid)
            XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))), grid)
        }
        tile.setZIndex(51, inSkin: true)
        XCTAssertEqual(tile.zIndex, 50)
        tile.setZIndex(-51, inSkin: true)
        XCTAssertEqual(tile.zIndex, -50)
    }

    func testLegacyTileUnitsAndLayerOrderSurviveEditingAndRestyling() throws {
        for legacy in [PlayerGrid.tabletLandscape(), PlayerGrid.fireplace(wide: false)] {
            var tile = try XCTUnwrap(legacy.item(.title))
            tile.backgroundOpacity = 0.35
            tile.setZIndex(50, inSkin: false)
            XCTAssertEqual(tile.zIndex, 20)
            let edited = try XCTUnwrap(legacy.putting(tile))
            let data = try edited.encode()
            let root = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
            let rows = try XCTUnwrap(root["sections"] as? [[String: Any]])
            let entry = try XCTUnwrap(rows.first { $0["id"] as? String == tile.id })
            XCTAssertEqual(entry["backgroundOpacity"] as? Double, 0.35)
            XCTAssertEqual(PlayerGrid.decode(data), edited)
            let skinned = edited.restyled(.tape)
            XCTAssertEqual(PlayerGrid.decode(try skinned.encode())?.tiles, edited.tiles)
            XCTAssertEqual(try edited.encode(), data)
        }
    }

    func testRejectsInvalidSkinTileValues() throws {
        let data = try PlayerGrid.template(.tape, wide: false).encode()
        var json = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        let rows = try XCTUnwrap(json["sections"] as? [[String: Any]])
        let malformed: [(String, Any)] = [
            ("backgroundOpacity", -1), ("backgroundOpacity", 0.35), ("backgroundOpacity", 101),
            ("zIndex", -51), ("zIndex", 51), ("zIndex", 0.5)
        ]
        for (key, value) in malformed {
            var invalid = rows
            invalid[0][key] = value
            json["sections"] = invalid
            XCTAssertNil(PlayerGrid.decode(try JSONSerialization.data(withJSONObject: json)), key)
        }
    }

    func testKeepMyLayoutPreservesLegacyMediaAndGeometry() throws {
        var legacy = PlayerGrid.studio(wide: false)
        legacy.backdropDim = 0.22
        let raw = try legacy.encode()
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: raw) as? [String: Any])
        XCTAssertEqual(json["version"] as? Int, 3)
        XCTAssertEqual(json["backdropDim"] as? Double, 0.22)
        XCTAssertNil(json["skin"])
        XCTAssertEqual(PlayerGrid.decode(raw), legacy)
        var copy = legacy.restyled(.tape)
        XCTAssertEqual(copy.tiles, legacy.tiles)
        XCTAssertEqual(copy.playerSkin, PlayerSkin(.petrol, .original, .none, .piano))
        copy.playerSkin?.media = .cd
        copy.playerSkin?.card = .paper
        copy.playerSkin?.center = .ivory
        copy.playerSkin?.locks = [.background]
        let next = copy.restyled(.studio)
        XCTAssertEqual(next.playerSkin?.media, .cd)
        XCTAssertEqual(next.playerSkin?.card, .paper)
        XCTAssertEqual(next.playerSkin?.center, .ivory)
        XCTAssertEqual(next.playerSkin?.surface, .petrol)
        XCTAssertEqual(next.playerSkin?.keys, .silver)
        XCTAssertEqual(next.tiles, legacy.tiles)
        XCTAssertEqual(next.skin(text: .engraved).playerSkin, next.playerSkin)
    }

    func testLocksAndAtomicLayerMovement() throws {
        var grid = PlayerGrid.template(.tape, wide: false)
        let art = try XCTUnwrap(grid.item(.artwork))
        let play = try XCTUnwrap(grid.item(.toggle))
        XCTAssertNil(grid.moving(.controls, dx: 0, dy: -1))
        grid = try XCTUnwrap(grid.removing(.shuffle)?.removing(.repeatMode))
        let shifted = try XCTUnwrap(grid.moving(.controls, dx: 1, dy: 0))
        XCTAssertEqual(shifted.item(.toggle)?.x, play.x + 1)
        XCTAssertEqual(shifted.item(.artwork), art)
        XCTAssertEqual(shifted.playerSkin, grid.playerSkin)
        grid.playerSkin?.locks = [.controls, .media]
        XCTAssertNil(grid.moving(.controls, dx: 1, dy: 0))
        XCTAssertNil(grid.removing(.artwork))
        XCTAssertNil(grid.placing(play))
        XCTAssertFalse(grid.canAdd(.pause))
        XCTAssertEqual(PlayerField.seek.skinLayer, .card)
    }

    func testExistingSkinStartsWithItsOwnArtworkAndLocks() {
        var saved = PlayerGrid.template(.tape, wide: true)
        saved.playerSkin?.center = .silver
        saved.playerSkin?.locks = [.controls]
        var draft = PlayerSkinDraft(saved, wide: true, keepLayout: true)
        draft.selected = .studio
        XCTAssertFalse(draft.full)
        XCTAssertEqual(draft.grid.tiles, saved.tiles)
        XCTAssertEqual(draft.grid.playerSkin?.media, .tape)
        XCTAssertEqual(draft.grid.playerSkin?.surface, .walnut)
        XCTAssertEqual(draft.grid.playerSkin?.keys, .piano)
        XCTAssertEqual(draft.grid.playerSkin?.center, .silver)
        draft.selected = nil
        XCTAssertEqual(draft.grid, saved)
    }

    func testIndependentSkinDraftsAndUndo() throws {
        let original = PlayerGrid.studio(wide: false)
        var draft = PlayerSkinDraft(original, wide: false)
        XCTAssertEqual(draft.grid, original)
        draft.selected = .tape
        var custom = draft.grid
        custom.playerSkin?.center = .gold
        draft.edit(custom)
        draft.selected = .disc
        XCTAssertEqual(draft.grid.playerSkin?.media, .cd)
        draft.selected = .tape
        XCTAssertEqual(draft.grid, custom)
        draft.full = false
        XCTAssertEqual(draft.grid, original.restyled(.tape))
        XCTAssertFalse(draft.canUndo)
        draft.full = true
        draft.undo()
        XCTAssertEqual(draft.grid, .template(.tape, wide: false))
        draft.redo()
        XCTAssertEqual(draft.grid, custom)
        draft.selected = nil
        XCTAssertEqual(draft.grid, original)
    }

    func testRejectsInvalidSkinAndPercentageData() throws {
        let grid = PlayerGrid.template(.tape, wide: false)
        var json = try XCTUnwrap(JSONSerialization.jsonObject(with: grid.encode()) as? [String: Any])
        func decoded() throws -> PlayerGrid? {
            PlayerGrid.decode(try JSONSerialization.data(withJSONObject: json))
        }
        for bad in [0.22, -1, 101] {
            json["backdropDim"] = bad
            XCTAssertNil(try decoded())
        }
        json["backdropDim"] = 1
        XCTAssertEqual(try decoded()?.backdropDim, 0.01)
        json["version"] = 3
        XCTAssertNil(try decoded())
        json["version"] = 5
        let payload = try XCTUnwrap(grid.playerSkin?.payload)
        let badFields: [(String, Any)] = [
            ("depth", true), ("zoom", 201), ("lamp", 1), ("center", NSNull()),
            ("locks", ["media", "media"]), ("locks", ["unknown"]), ("keys", "unknown"),
            ("surface", "file"), ("media", "download"), ("card", 0), ("extra", false)
        ]
        for (key, value) in badFields {
            var malformed = payload
            malformed[key] = value
            json["skin"] = malformed
            XCTAssertNil(try decoded(), key)
        }
        json["skin"] = nil
        XCTAssertNil(try decoded())
    }
}
