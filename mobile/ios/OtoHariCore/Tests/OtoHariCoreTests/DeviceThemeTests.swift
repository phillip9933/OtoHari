import XCTest
@testable import OtoHariCore

final class DeviceThemeTests: XCTestCase {
    func testPhoneColorsFollowSystemAndKeepImportedThemesIntact() throws {
        let light = DeviceTheme.preset(.light).phonePalette(dark: true)
        XCTAssertEqual(light, DeviceTheme.preset(.system).phonePalette(dark: false))
        XCTAssertEqual(light.action, 0xb8ef64)
        XCTAssertEqual(light.onAction, 0x191917)
        XCTAssertEqual(light.accent, 0x252523)
        XCTAssertNotEqual(light, ThemePreset.light.resolve(dark: false))
        XCTAssertTrue(DeviceTheme.preset(.system).phonePalette(dark: true).dark)
        for option in ThemePreset.allCases {
            let p = DeviceTheme.preset(option).phonePalette(dark: false)
            XCTAssertTrue(p.readable)
            let a = Palette.light(p.action) + 0.05, b = Palette.light(p.onAction) + 0.05
            XCTAssertGreaterThanOrEqual(max(a, b), 4.5 * min(a, b))
        }
        let custom = try XCTUnwrap(ThemeDraft(.preset(.light), dark: false, phone: true).applied())
        XCTAssertEqual(light.canvas, custom.resolve(dark: false).canvas)
        XCTAssertEqual(custom.resolve(dark: false), custom.phonePalette(dark: false))
    }

    private func copy(_ css: String) -> DeviceTheme? {
        DeviceTheme.importProfile(["theme":"system","custom_css":["enabled":true,"text":css]], dark: true)
    }
    func testPresetsHaveContrastAndFollowSystemChanges() {
        for preset in ThemePreset.allCases {
            XCTAssertEqual(.preset(preset), DeviceTheme.restore(DeviceTheme.preset(preset).key))
            for dark in [true, false] { XCTAssertTrue(preset.resolve(dark: dark).readable) }
        }
        XCTAssertTrue(ThemePreset.system.resolve(dark: true).dark)
        XCTAssertFalse(ThemePreset.system.resolve(dark: false).dark)
        XCTAssertEqual(.preset(.dark), DeviceTheme.restore(String(repeating: "f", count: 30)))
        XCTAssertEqual(.preset(.dark), DeviceTheme.restore("unknown"))
    }

    func testCopyOnlySupportedColorsAndKeepNoAccountData() throws {
        let value = try XCTUnwrap(copy("/* :root{--color-primary:#000} */ [data-theme='dark']{--color-primary:#abc} " +
            "html{--color-primary:#ddd} [data-theme=light]{--color-primary:#111} .ad{--color-primary:#000}"))
        XCTAssertEqual("090e0b121913f3f5efbac9b8aabbcc", value.key)
        XCTAssertEqual(value, DeviceTheme.restore(value.key))
        for invalid in ["#111", "url(https://example.test)", "var(--secret)", "#abcd", "#00000000", "#123456;", "#abc/*"] {
            XCTAssertNil(copy(":root{--color-primary:" + invalid + "}"))
        }
        XCTAssertNil(copy("@media screen { :root {--color-primary:#eee} }"))
        XCTAssertNil(copy(":root{--color-base-200:#fff}"))
        XCTAssertNil(copy(":root{--color-primary:#fff}" + String(repeating: " ", count: 65536)))
    }
}
