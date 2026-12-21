import XCTest
@testable import OtoHariCore

final class ProfileColorTests: XCTestCase {
    func testOpaqueColorsResolveToSrgb() {
        let colors = [
            "#aCf": 0xaaccff,
            "#acfF": 0xaaccff,
            "#AaCCFF": 0xaaccff,
            "#AaCCffFF": 0xaaccff,
            "RGB(255, 0, 128)": 0xff0080,
            "rgba(100%,50%,0%,1.0)": 0xff8000,
            "rgb(100% 127.5 0% / 100%)": 0xff8000,
            "hsl(-120deg 100% 50%)": 0x0000ff,
            "hsl(.5turn 100% 50%)": 0x00ffff,
            "hsla(200grad, 100%, 50%, 1)": 0x00ffff,
            "hsl(3.141592653589793rad 100% 50%)": 0x00ffff,
            "hsl(390 100% 50% / 1.0)": 0xff8000,
            "hsla(0 0% 80% / 100%)": 0xcccccc,
        ]
        for (text, value) in colors { XCTAssertEqual(ProfileColor.parse(text), value, text) }
    }

    func testRejectTransparentOrUnsupportedColors() {
        let invalid = [
            "#abc0",
            "#abce",
            "#abcdefee",
            "#abcdef00",
            "#abcff",
            "#xyz",
            "rgba(0,255,0,0.999999999999999999)",
            "rgb(100% 0% 0%/50%)",
            "rgb(1, 2%, 3)",
            "rgb(1,2,3 / 1)",
            "rgb(0 1 2 1)",
            "rgb(0 1 2/)",
            "rgb(0 0 0 / 1/1)",
            "rgb(256 0 0)",
            "rgb(1 2 NaN)",
            "rgb(1 2 3) red",
            "hsl(1, 2, 3)",
            "hsl(1 120% 0%)",
            "hsla(0, 50%, 60%,)",
            "hsl(30foo 80% 50%)",
            "var(--accent)",
            "rgb(calc(255) 1 2)",
            "url(https://example.test)",
            "rgb(" + String(repeating: "0", count: 128) + " 0 0)",
        ]
        for text in invalid { XCTAssertNil(ProfileColor.parse(text), text) }
    }

    func testImportStillRespectsPrecedenceContrastAndSitePolicy() throws {
        let css = ":root{--color-primary:rgb(255 204 170 / 100%);--dn-muted:hsl(0 0% 80%);--color-primary:#fff0}html{--color-primary:#fff}"
        var row: Row = ["theme": "system", "custom_css": ["enabled": true, "text": css]]
        let theme = try XCTUnwrap(DeviceTheme.importProfile(row, dark: true))
        XCTAssertEqual(theme.key, "090e0b121913f3f5efccccccffccaa")
        XCTAssertEqual(theme, DeviceTheme.restore(theme.key))
        row["custom_css"] = ["enabled": true, "text": ":root{--color-primary:hsl(0 0% 5%)}"]
        XCTAssertNil(DeviceTheme.importProfile(row, dark: true))
        XCTAssertThrowsError(try DeviceTheme.followed(row, dark: true))
        row["site"] = ["allow_user_css": false]
        XCTAssertEqual(DeviceTheme.importProfile(row, dark: true), .preset(.system))
    }
}
