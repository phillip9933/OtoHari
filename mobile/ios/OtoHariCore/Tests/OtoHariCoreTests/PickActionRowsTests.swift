#if canImport(CoreGraphics)
import CoreGraphics
#endif
import XCTest
@testable import OtoHariListening

final class PickActionRowsTests: XCTestCase {
    func testWeeklyCardWrapsWithoutChangingButtonOrder() {
        for width: CGFloat in [280, 320, 375, 430, 672, 834, 1024, 1280, 1700] {
            for scale: CGFloat in [1, 1.2, 1.6, 2, 3] {
                let labels: [CGFloat] = [92, 99, 113, 67, 79, 145, 96, 47, 119]
                let buttons = labels.map { length in
                    CGSize(width: min(width, length * scale), height: 44 * scale * (length * scale > width ? 2 : 1))
                }
                for gap: CGFloat in [12, 28] {
                    let plan = PickActionRows(width: width, spacing: gap, buttons: buttons)
                    XCTAssertEqual(plan.frames.map(\.size), buttons)
                    XCTAssertLessThanOrEqual(plan.size.width, width)
                    for (index, frame) in plan.frames.enumerated() {
                        XCTAssertLessThanOrEqual(frame.maxX, width)
                        XCTAssertLessThanOrEqual(frame.maxY, plan.size.height)
                        for prior in plan.frames.prefix(index) {
                            XCTAssertFalse(prior.intersects(frame))
                            XCTAssertTrue(frame.midY > prior.midY || (frame.midY == prior.midY && frame.minX > prior.maxX))
                        }
                    }
                    if width == 375 && gap == 12 && scale == 1 {
                        XCTAssertEqual(plan.size.height, 3 * 44 + 2 * 12)
                    }
                }
            }
        }
    }

    func testExactFitCentersShorterButtonsAndStartsNextRowBelowTallest() {
        let plan = PickActionRows(width: 212, spacing: 12, buttons: [
            CGSize(width: 100, height: 48), CGSize(width: 100, height: 68), CGSize(width: 42, height: 40)
        ])
        XCTAssertEqual(plan.frames.map(\.minY), [10, 0, 80])
        XCTAssertEqual(plan.size, CGSize(width: 212, height: 120))
        XCTAssertEqual(PickActionRows(width: nil, spacing: 12, buttons: []).size, .zero)
    }
}
