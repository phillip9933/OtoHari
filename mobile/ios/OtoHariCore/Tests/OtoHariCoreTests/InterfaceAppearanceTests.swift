import XCTest
import OtoHariCore

final class InterfaceAppearanceTests: XCTestCase {
    func testEarlierPhoneSettingsDecodeIndependently() {
        let old = EarlierPhoneSettings(style: #"{"surface":"glass","keepScreenOn":true}"#, legacy: true,
                                       start: "library", mini: #"{"before":"queue","progress":true}"#)
        XCTAssertEqual(old.appearance.surface, .blur)
        XCTAssertTrue(old.keepScreenOn)
        XCTAssertEqual(old.start, .library)
        XCTAssertEqual(old.mini.before, .queue)
        XCTAssertTrue(old.mini.progress)
        let unknown = EarlierPhoneSettings(style: #"{"keepScreenOn":1}"#, legacy: false, start: "", mini: "")
        XCTAssertFalse(unknown.keepScreenOn)
        XCTAssertEqual(unknown.mini, MiniLayout())
    }

    func testPhoneNavigationReorderingAndOfflineVisibility() {
        var style = InterfaceAppearance()
        XCTAssertEqual(style.visibleTabs(offlineOnly: true, downloads: true), InterfaceAppearance.defaultTabs)
        style.pinTab("settings", enabled: true)
        XCTAssertEqual(style.tabs, InterfaceAppearance.defaultTabs)
        style.pinTab("library", enabled: false)
        style.pinTab("settings", enabled: true)
        style.moveTab("settings", step: -1)
        style.moveTab("home", step: -1)
        XCTAssertEqual(style.tabs, ["home", "search", "discover", "settings", "requests"])
        XCTAssertEqual(style.visibleTabs(offlineOnly: true, downloads: true), style.tabs)
        XCTAssertEqual(InterfaceAppearance(style.encoded).tabs, style.tabs)
        for id in style.tabs { style.pinTab(id, enabled: false) }
        XCTAssertEqual(style.visibleTabs(offlineOnly: true, downloads: true), [])
        style.pinTab("offline", enabled: true)
        XCTAssertEqual(style.visibleTabs(offlineOnly: false, downloads: false), [])
        style.surface = .glass
        style.floating = true
        style.resetNavigation()
        XCTAssertFalse(style.floating)
        XCTAssertEqual(style.surface, .glass)
        XCTAssertEqual(style.tabs, InterfaceAppearance.defaultTabs)
    }

    func testSurfaceChangesKeepSwipeTimingAndBlurLevel() {
        for (motion, seconds) in [(ScreenMotion.off, 0.0), (.quick, 0.16), (.gentle, 0.28)] {
            var style = InterfaceAppearance()
            style.floating = true
            style.motion = motion
            style.blur = 19
            for surface in PanelSurface.allCases {
                style.surface = surface
                let restored = InterfaceAppearance(style.encoded)
                XCTAssertEqual(restored.surface, surface)
                XCTAssertEqual(restored.blur, 19)
                XCTAssertEqual(restored.motion.duration, seconds)
                XCTAssertTrue(restored.floating)
            }
        }
    }

    func testMaterialUpgradeAndStyleResetKeepNavigation() {
        let raw = #"{"surface":"glass","blur":25,"bar":"floating","motion":"off","tabs":["artists","other","artists","library","albums","requests","settings","search"]}"#
        var style = InterfaceAppearance(raw)
        XCTAssertEqual(style.surface, .glass)
        XCTAssertEqual(InterfaceAppearance(raw, legacy: true).surface, .blur)
        XCTAssertEqual(style.blur, 24)
        XCTAssertEqual(style.motion, .off)
        XCTAssertEqual(style.tabs, ["artists","library","albums","requests","settings"])
        XCTAssertEqual(InterfaceAppearance(style.encoded), style)
        style.resetStyle()
        XCTAssertTrue(style.floating)
        XCTAssertEqual(style.tabs, InterfaceAppearance(raw).tabs)
        XCTAssertEqual(style.surface, .solid)
        XCTAssertEqual(style.motion, .quick)
        XCTAssertEqual(InterfaceAppearance(#"{"blur":true,"motion":false}"#), InterfaceAppearance())
        XCTAssertEqual(InterfaceAppearance(#"{"blur":2.5}"#).blur, 14)
        XCTAssertEqual(InterfaceAppearance(#"{"tabs":[]}"#).tabs, [])
    }
}
