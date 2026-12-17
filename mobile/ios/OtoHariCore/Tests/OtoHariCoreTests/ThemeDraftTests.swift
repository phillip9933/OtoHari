import XCTest
@testable import OtoHariCore

final class ThemeDraftTests: XCTestCase {
    private func sample() throws -> ThemeDraft {
        var draft = ThemeDraft(.preset(.studio), dark: true)
        draft.name = "紙"
        draft.typeface = "serif"
        draft.spacing = 24
        draft.corners = 0
        let json = try XCTUnwrap(draft.json)
        return try XCTUnwrap(ThemeDraft.read("{\"roles\":{\"--dn-focus\":\"#ffAAbb\"}," + json.dropFirst()))
    }

    func testPresetsAndCustomThemesSurviveSharingAndListenerRestore() throws {
        for preset in ThemePreset.allCases {
            for dark in [true, false] {
                let draft = ThemeDraft(.preset(preset), dark: dark)
                XCTAssertNil(draft.issue, preset.rawValue)
                XCTAssertEqual(draft, ThemeDraft.read(try XCTUnwrap(draft.json)))
                XCTAssertEqual(draft, DeviceTheme.restore(draft.applied()?.key).style)
            }
        }
        let draft = try sample()
        XCTAssertEqual(draft, ThemeDraft.read(try XCTUnwrap(draft.json)))
        XCTAssertEqual(draft, DeviceTheme.restore(draft.applied()?.key).style)
    }

    func testLowContrastCanBeEditedButNotActivated() throws {
        for key in ["text", "muted", "accent", "on-accent"] {
            var draft = try sample()
            draft.colors[key] = draft.colors[key == "on-accent" ? "accent" : "bg"]
            XCTAssertEqual(draft, ThemeDraft.read(try XCTUnwrap(draft.json)))
            XCTAssertNotNil(draft.issue)
            XCTAssertNil(draft.applied())
            XCTAssertEqual(.preset(.dark), DeviceTheme.restore(draft.json))
        }
    }

    func testRemoteChannelStepsPreserveNeighborsAndClamp() throws {
        var edited = try sample()
        edited.setChannel("accent", shift: 0, level: 257)
        edited.setChannel("accent", shift: 16, level: -1)
        edited.setChannel("accent", shift: 7, level: 0)
        XCTAssertEqual(edited.colors["accent"], "#00ebff")
    }

    func testBrokenThemeDoesNotReplaceDraft() throws {
        let json = try XCTUnwrap(sample().json)
        XCTAssertNil(ThemeDraft.read(json + "x"))
        XCTAssertNil(ThemeDraft.read(String(repeating: json, count: 20)))
        for (key, value) in [("--dn-focus", "unknown"), ("#ffAAbb", "url(x)"), ("serif", "custom"), ("紙", " "),
                             ("\"version\":1", "\"version\":2"), ("\"spacing\":24", "\"spacing\":25")] {
            XCTAssertNil(ThemeDraft.read(json.replacingOccurrences(of: key, with: value)))
        }
    }
}
