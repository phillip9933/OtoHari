#if os(iOS)
import UIKit
import XCTest
import OtoHariCore
@testable import OtoHariListening

final class ThemeMenuTests: XCTestCase {
    @MainActor func testMenuImagesKeepOriginalColorsAndTrackSystemAppearance() throws {
        let system = DeviceTheme.preset(.system)
        let light = themeSwatch(system.phonePalette(dark: false))
        let dark = themeSwatch(system.phonePalette(dark: true))
        XCTAssertEqual(light.renderingMode, .alwaysOriginal)
        XCTAssertEqual(light.size, CGSize(width: 24, height: 24))
        XCTAssertNotEqual(try XCTUnwrap(light.pngData()), try XCTUnwrap(dark.pngData()))
        let explicitLight = themeSwatch(DeviceTheme.preset(.light).phonePalette(dark: true))
        XCTAssertEqual(try XCTUnwrap(light.pngData()), try XCTUnwrap(explicitLight.pngData()))
    }
}
#endif
