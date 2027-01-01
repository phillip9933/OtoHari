import XCTest
@testable import OtoHariCore

final class PrintedPaletteTests: XCTestCase {
    func testTrackPaperPreservesModeAndReadableTextForEveryPhonePreset() {
        for option in ThemePreset.allCases {
            for dark in [true, false] {
                let theme = DeviceTheme.preset(option).phonePalette(dark: dark)
                let paper = theme.printedPaper
                let rows = Palette(paper, paper, theme.text, theme.muted, theme.accent)
                XCTAssertEqual(rows.dark, theme.dark, option.rawValue)
                XCTAssertTrue(rows.readable, option.rawValue)
            }
        }
    }

    func testDarkTintDoesNotWashOutQuietCustomInk() {
        let custom = Palette(0, 0, 0xffffff, 0x757575, 0x757575)
        XCTAssertTrue(custom.readable)
        XCTAssertEqual(custom.printedPaper, custom.surface)
        let normal = DeviceTheme.preset(.dark).phonePalette(dark: true)
        XCTAssertNotEqual(normal.printedPaper, normal.surface)
    }
}
