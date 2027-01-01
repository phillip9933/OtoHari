import XCTest
@testable import OtoHariCore
@testable import OtoHariListening
#if os(iOS) || os(tvOS)
import SwiftUI
#endif

final class StereoVuTests: XCTestCase {
    func testOptionalMeterPlacementAndLocks() throws {
        let field = PlayerField.vu
        XCTAssertEqual(field.rawValue, "player-vu")
        XCTAssertFalse(field.button || field.ambient || field.adjustable || field.metadata)
        XCTAssertEqual(field.skinLayer, .shortcuts)
        let standard = PlayerGrid.starter(wide: false)
        XCTAssertNil(standard.item(field))
        var bare = standard
        for item in standard.tiles.dropFirst() { bare = try XCTUnwrap(bare.removing(id: item.id)) }
        let tile = try XCTUnwrap(bare.suggestedItem(field))
        XCTAssertEqual(tile.w, 18)
        XCTAssertEqual(tile.h, 6)
        XCTAssertFalse(try XCTUnwrap(bare.adding(tile)).canAdd(field))
        bare.playerSkin = PlayerSkin()
        bare.playerSkin?.locks = [.shortcuts]
        XCTAssertFalse(bare.canAdd(field))
        let legacy = #"{"format":"droppedneedle-player-layout","version":2,"sections":[{"id":"player-vu","title":"","preview":true,"grid":{"x":0,"y":0,"w":9,"h":3}}]}"#
        XCTAssertNil(PlayerGrid.decode(Data(legacy.utf8)))
    }

    func testSharingMeterRetainsVersionsAndOtherTiles() throws {
        let base = PlayerGrid.fireplace(wide: false)
        let grid = try XCTUnwrap(base.removing(.fireplace)?.removing(.clock))
        var skin = grid
        skin.playerSkin = PlayerSkin(.theme, .spectrum)
        for (version, before) in [(3, grid), (4, base), (5, skin)] {
            let item = try XCTUnwrap(before.suggestedItem(.vu))
            let after = try XCTUnwrap(before.adding(item))
            let raw = try after.encode()
            let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: raw) as? [String: Any])
            XCTAssertEqual(parsed["version"] as? Int, version)
            let saved = try XCTUnwrap(PlayerGrid.decode(raw))
            XCTAssertEqual(saved.item(.vu), item)
            XCTAssertEqual(saved.removing(.vu), before)
        }
    }

    func testNeedlesSlewIndependentlyAndParkWithoutPCM() {
        let pcm = [0.2, 0.05]
        var value = vuFrame(previous: [], input: pcm)
        XCTAssertTrue((0.3...0.4).contains(value[0]))
        for _ in 0..<10 { value = vuFrame(previous: value, input: pcm) }
        XCTAssertEqual(value[0], 0.8, accuracy: 0.01)
        XCTAssertEqual(value[1], 0.2, accuracy: 0.01)
        XCTAssertTrue((0.6...0.7).contains(vuFrame(previous: value, input: [0, 0])[0]))
        XCTAssertEqual(vuFrame(previous: value, input: [.nan, 0.1]), [])
        XCTAssertEqual(vuFrame(previous: value, input: nil), [])
        XCTAssertEqual(vuFrame(previous: value, input: Array(repeating: 0, count: 8)), [])
    }

    #if os(iOS) || os(tvOS)
    @MainActor func testEditorMeterCentersBothDials() throws {
        let image = try XCTUnwrap(ImageRenderer(content: StereoVu().frame(width: 360, height: 240)).cgImage)
        var pixels = [UInt8](repeating: 0, count: 360 * 240 * 4)
        try pixels.withUnsafeMutableBytes { bytes in
            let context = try XCTUnwrap(CGContext(data: bytes.baseAddress, width: 360, height: 240, bitsPerComponent: 8,
                bytesPerRow: 360 * 4, space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: CGImageAlphaInfo.premultipliedLast.rawValue))
            context.draw(image, in: CGRect(x: 0, y: 0, width: 360, height: 240))
        }
        for x in [96, 264] {
            XCTAssertEqual(pixels[(360 * 42 + x) * 4 + 3], 0)
            XCTAssertEqual(pixels[(360 * 110 + x) * 4 + 3], 255)
            XCTAssertEqual(pixels[(360 * 198 + x) * 4 + 3], 0)
        }
    }
    #endif
}
