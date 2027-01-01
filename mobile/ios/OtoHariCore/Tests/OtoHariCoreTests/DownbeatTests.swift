import XCTest
@testable import OtoHariPlayback

final class DownbeatTests: XCTestCase {
    private func pattern(_ start: Int, spacing: Int = 50, phase: Int = 0) -> [Double] {
        var x = [Double](repeating: 0.055, count: 800)
        for (n,i) in stride(from: start, to: x.count, by: spacing).enumerated() {
            x[i] = n % 4 == phase ? 0.76 : 0.38
        }
        return x
    }

    func testOverlapsRespectAccentsAndCap() {
        let a = pattern(17)
        XCTAssertEqual(BarAlignment.overlap(a, pattern(9), cap: 4100), 3920)
        XCTAssertEqual(BarAlignment.overlap(a, pattern(9), cap: 3900), 1920)
        XCTAssertEqual(BarAlignment.overlap(a, pattern(9), cap: 1919), 0)
        XCTAssertEqual(BarAlignment.overlap(a, pattern(9, phase: 1), cap: 4100), 2420)
    }

    func testDriftUnclearMetreDropoutsOrBadSamplesFallBack() {
        var dropout = pattern(9), bad = pattern(9)
        dropout[209] = 0.05
        bad[209] = .nan
        for b in [pattern(9, spacing: 52, phase: 1), pattern(9, phase: -1), dropout, bad,
                  [Double](repeating: 0, count: 800), []] {
            XCTAssertEqual(BarAlignment.overlap(pattern(17), b, cap: 4100), 0)
        }
    }
}
