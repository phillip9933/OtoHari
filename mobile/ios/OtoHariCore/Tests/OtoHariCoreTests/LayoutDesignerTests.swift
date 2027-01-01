import Foundation
#if canImport(CoreGraphics)
import CoreGraphics
#endif
import XCTest
@testable import OtoHariCore

final class LayoutDesignerTests: XCTestCase {
    func testRecordAndTapeCropShareTheSourceWindow() throws {
        var skin = PlayerSkin.Preset.studio.style
        XCTAssertEqual(skin.coverWindow(), CGRect(x: 0, y: 0, width: 1, height: 1))
        skin.zoom = 200
        skin.cropX = 100
        skin.cropY = 0
        XCTAssertEqual(skin.coverWindow(), CGRect(x: 0.5, y: 0, width: 0.5, height: 0.5))
        var tape = PlayerSkin.Preset.tape.style
        XCTAssertEqual(tape.coverWindow().height, 12 / 74.6, accuracy: 0.0001)
        XCTAssertEqual(tape.coverWindow().minY, (1 - 12 / 74.6) * 0.39, accuracy: 0.0001)
        tape.cropY = 100
        XCTAssertEqual(tape.coverWindow().maxY, 1, accuracy: 0.0001)
        tape.cropY = 0
        XCTAssertEqual(tape.coverWindow().minY, 0)
        for (field, value) in [("cropX", -1), ("cropY", 101)] {
            var bad = tape.payload
            bad[field] = value
            XCTAssertNil(PlayerSkin(payload: bad))
        }
    }

    func testSleeveAndMeterExposeTheVisibleAxisEvenAtFullSize() {
        let landscape = CGSize(width: 320, height: 160)
        let portrait = CGSize(width: 140, height: 280)
        for media in [PlayerSkin.Media.sleeve, .meters] {
            XCTAssertTrue(media.canPositionCover)
            let skin = PlayerSkin(.paper, media)
            let bottom = skin.movingCover(by: CGSize(width: 80, height: 40), side: 160, in: landscape)
            XCTAssertNil(bottom.cropX)
            XCTAssertEqual(bottom.cropY, 100)
            XCTAssertEqual(bottom.coverWindow(in: landscape), CGRect(x: 0, y: 0.5, width: 1, height: 0.5))
            XCTAssertEqual(bottom.coverImageFrame(in: landscape), CGRect(x: 0, y: -160, width: 320, height: 320))
            let left = skin.movingCover(by: CGSize(width: -40, height: -80), side: 160, in: portrait)
            XCTAssertEqual(left.cropX, 0)
            XCTAssertNil(left.cropY)
            XCTAssertEqual(left.coverWindow(in: portrait), CGRect(x: 0, y: 0, width: 0.5, height: 1))
            XCTAssertEqual(left.coverImageFrame(in: portrait), CGRect(x: 0, y: 0, width: 280, height: 280))
            XCTAssertEqual(left.movingCover(by: CGSize(width: -800, height: 10), side: 160, in: portrait), left)
            XCTAssertEqual(skin.movingCover(by: .zero, side: 160, in: portrait), skin)
            XCTAssertEqual(skin.coverWindow(in: .zero), CGRect(x: 0, y: 0, width: 1, height: 1))
        }
    }

    func testPrintedCoverMatchesMaskAtEveryZoomAndEdge() {
        for media in [PlayerSkin.Media.sleeve, .meters, .realistic, .cd, .tape] {
            XCTAssertTrue(media.canPositionCover)
            let openings: [CGSize]
            switch media {
            case .tape: openings = [CGSize(width: 223.8, height: 36)]
            case .realistic, .cd: openings = [CGSize(width: 240, height: 240)]
            default: openings = [CGSize(width: 227, height: 106), CGSize(width: 103, height: 270)]
            }
            for opening in openings {
                for zoom in stride(from: 100, through: 200, by: 5) {
                    var skin = PlayerSkin(.theme, media)
                    skin.zoom = zoom
                    for x in [0, 50, 100] {
                        for y in [0, 39, 100] {
                            skin.cropX = x
                            skin.cropY = y
                            let image = skin.coverImageFrame(in: opening)
                            let mask = skin.coverWindow(in: opening)
                            let side = max(opening.width, opening.height) * CGFloat(zoom) / 100
                            XCTAssertEqual(image.width, side, accuracy: 0.0001)
                            XCTAssertEqual(image.height, side, accuracy: 0.0001)
                            XCTAssertEqual(image.minX, (opening.width - side) * CGFloat(x) / 100, accuracy: 0.0001)
                            XCTAssertEqual(image.minY, (opening.height - side) * CGFloat(y) / 100, accuracy: 0.0001)
                            XCTAssertEqual(image.minX + mask.minX * side, 0, accuracy: 0.0001)
                            XCTAssertEqual(image.minY + mask.minY * side, 0, accuracy: 0.0001)
                            XCTAssertEqual(image.minX + mask.maxX * side, opening.width, accuracy: 0.0001)
                            XCTAssertEqual(image.minY + mask.maxY * side, opening.height, accuracy: 0.0001)
                        }
                    }
                }
            }
        }
    }

    func testCropRetainsImplicitFocusAndRoundTripsInDraft() throws {
        let opening = CGSize(width: 320, height: 160)
        for media in [PlayerSkin.Media.realistic, .cd] {
            let disc = PlayerSkin(.theme, media)
            XCTAssertEqual(disc.coverWindow(in: opening), CGRect(x: 0, y: 0, width: 1, height: 1))
            XCTAssertEqual(disc.movingCover(by: CGSize(width: 80, height: -80), side: 160, in: opening), disc)
        }
        let tape = PlayerSkin.Preset.tape.style
        XCTAssertEqual(tape.coverWindow(in: opening).height, 12 / 74.6, accuracy: 0.0001)
        XCTAssertEqual(tape.movingCover(by: CGSize(width: 10, height: 0), side: 160, in: opening), tape)
        let saved = PlayerGrid.template(.sleeve, wide: true)
        var draft = PlayerSkinDraft(saved, wide: true)
        var edited = draft.grid
        let original = try XCTUnwrap(edited.playerSkin)
        edited.playerSkin = original.movingCover(by: CGSize(width: 20, height: 20), side: 160, in: opening)
        XCTAssertEqual(edited.playerSkin?.cropY, 75)
        XCTAssertNil(edited.playerSkin?.cropX)
        draft.edit(edited)
        draft.undo()
        XCTAssertEqual(draft.grid, saved)
        draft.redo()
        XCTAssertEqual(draft.grid, edited)
        XCTAssertEqual(PlayerGrid.decode(try edited.encode()), edited)
        XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(edited))), edited)
    }

    func testLibraryCardsPreserveOldLayoutsAndRoundTripPositions() throws {
        for preset in PlayerSkin.Preset.allCases {
            let original = PlayerGrid.template(preset, wide: false)
            XCTAssertNil(original.playerSkin?.payload["cropX"])
            XCTAssertNil(original.playerSkin?.payload["cropY"])
            XCTAssertEqual(PlayerGrid.decode(try original.encode()), original)
        }
        for wide in [false, true] {
            for card in PlayerSkin.Card.allCases where card.display != nil {
                var grid = PlayerGrid.template(.studio, wide: wide)
                grid.playerSkin?.card = card
                grid.playerSkin?.zoom = 170
                grid.playerSkin?.cropX = 12
                grid.playerSkin?.cropY = 93
                grid.playerSkin?.locks = [.media]
                let before = try grid.encode()
                let display = try XCTUnwrap(TrackDisplay(grid.displayTiles, skin: grid.playerSkin))
                let title = try XCTUnwrap(grid.item(.title))
                let heart = try XCTUnwrap(grid.item(.favorite))
                XCTAssertTrue(display.contains(heart))
                XCTAssertFalse(display.contains(try XCTUnwrap(grid.item(.toggle))))
                XCTAssertEqual(display.face(title).lcd, card.display)
                var override = title
                override.appearance.lcdPanel = .silver
                XCTAssertEqual(display.face(override).lcd, .silver)
                XCTAssertEqual(display.face(try XCTUnwrap(grid.item(.timeline))).timeline.style, .lcd)
                XCTAssertEqual(try grid.encode(), before)
                XCTAssertEqual(PlayerGrid.decode(before), grid)
                XCTAssertEqual(DeviceLayout.read(try DeviceLayout.encode(grid)), grid)
                XCTAssertEqual(PlayerLayoutCode.read(try XCTUnwrap(PlayerLayoutCode.encode(grid))), grid)
            }
        }
    }
}
