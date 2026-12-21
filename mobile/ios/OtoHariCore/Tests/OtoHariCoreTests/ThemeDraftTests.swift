import XCTest
@testable import OtoHariCore

final class ThemeDraftTests: XCTestCase {
    func testImportedRoleContrastAndRoundTrip() throws {
        var roles = ["--dn-title": "#fff0aa", "--dn-action": "#111111", "--dn-action-content": "#111111",
                     "--dn-edge": "#6789ab", "--dn-action-edge": "#abc123", "--dn-focus": "#998877"]
        for tone in StatusTone.allCases {
            roles["--color-" + tone.rawValue] = "#ffffff"
            roles["--color-" + tone.rawValue + "-content"] = "#ffffff"
        }
        let base = try sample()
        let json = try XCTUnwrap(base.json)
        var object = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        func read(_ roles: [String: String]) throws -> ThemeDraft {
            object["roles"] = roles
            let data = try JSONSerialization.data(withJSONObject: object)
            return try XCTUnwrap(ThemeDraft.read(String(decoding: data, as: UTF8.self)))
        }
        let draft = try read(roles)
        let p = try XCTUnwrap(draft.palette)
        XCTAssertEqual(p.heading, 0xfff0aa)
        XCTAssertEqual(p.action, 0x111111)
        XCTAssertEqual(p.onAction, 0xffffff)
        XCTAssertEqual(p.edge, 0x6789ab)
        XCTAssertEqual(p.actionEdge, 0xabc123)
        XCTAssertEqual(p.focus, 0x998877)
        for tone in StatusTone.allCases {
            XCTAssertEqual(p.statuses[tone], StatusColors(background: 0xffffff, foreground: 0))
        }
        XCTAssertEqual(ThemeDraft.read(try XCTUnwrap(draft.json))?.roles, roles)
        let partial = try XCTUnwrap(read(["--dn-title": try XCTUnwrap(base.colors["bg"])]).palette)
        XCTAssertEqual(partial.heading, partial.accent)
        XCTAssertEqual(partial.edge, partial.line)
        XCTAssertTrue(partial.statuses.isEmpty)
    }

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
