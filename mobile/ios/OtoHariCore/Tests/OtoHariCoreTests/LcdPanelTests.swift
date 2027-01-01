import XCTest
@testable import OtoHariCore

final class LcdPanelTests: XCTestCase {
    func testOuterBevelKeepsStepsAndHoles() {
        let top = PlayerTile(.title, 0, 0, 4, 2)
        let edges = lcdEdges([top, PlayerTile(.artist, 1, 2, 2, 1)])
        XCTAssertEqual(edges.count, 14)
        XCTAssertFalse(edges.contains { $0.y == 2 && $0.bottom == 2 && (1...2).contains($0.x) })
        XCTAssertTrue(edges.contains { $0.y == 2 && $0.bottom == 2 && $0.x == 3 })
        let ring = [top, PlayerTile(.text, 0, 2, 1, 1), PlayerTile(.album, 3, 2, 1, 1), PlayerTile(.artist, 0, 3, 4, 2)]
        XCTAssertEqual(lcdEdges(ring).count, 24)
    }
    func testFacesAreOptInAndReversible() throws {
        for wide in [false, true] {
            let original = PlayerGrid.studio(wide: wide)
            XCTAssertFalse(String(decoding: try original.encode(), as: UTF8.self).contains("lcdPanel"))
            for tint in LcdPanel.allCases {
                let next = original.withLcd(tint)
                XCTAssertEqual(next.item(.title)?.lcd, tint)
                XCTAssertEqual(next, PlayerGrid.decode(try next.encode()))
                XCTAssertEqual(original, next.withLcd(nil))
                var history = GridHistory(original)
                history.edit(next)
                history.undo()
                XCTAssertEqual(original, history.grid)
                let bad = String(decoding: try next.encode(), as: UTF8.self).replacingOccurrences(of: tint.rawValue, with: "bogus")
                XCTAssertNil(PlayerGrid.decode(Data(bad.utf8)))
                XCTAssertTrue(next.tiles.filter { $0.field.progress }.allSatisfy { $0.lcdFace.timeline.style == .lcd })
                var invalid = TileAppearance()
                invalid.lcdPanel = tint
                XCTAssertFalse(invalid.valid(.artwork))
            }
            var locked = original
            var skin = PlayerSkin()
            skin.locks = [.card]
            locked.playerSkin = skin
            XCTAssertEqual(locked.item(.title), locked.withLcd(.amber).item(.title))
        }
    }
}
