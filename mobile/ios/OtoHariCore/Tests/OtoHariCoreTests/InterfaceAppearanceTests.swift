import XCTest
import OtoHariCore
#if os(iOS)
@testable import OtoHariListening
#endif

final class InterfaceAppearanceTests: XCTestCase {
    private func spacing(_ appearance: InterfaceAppearance, height: CGFloat = 144, keyboard: Bool = false,
                         reduceTransparency: Bool = false) -> PhoneDockSpacing {
        PhoneDockSpacing(appearance: appearance, height: height, inset: 14, keyboardOpen: keyboard,
                         reduceTransparency: reduceTransparency)
    }

    func testFirstPhoneLaunchAndUpgradeDefaults() throws {
        let suite = "dock-tests-" + UUID().uuidString
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let key = InterfaceAppearance.preferenceKey
        for supportsGlass in [true, false] {
            defaults.removeObject(forKey: key)
            InterfaceAppearance.preparePhoneDefaults(in: defaults, restoredAccount: false, systemGlass: supportsGlass)
            let first = InterfaceAppearance(defaults.string(forKey: key))
            XCTAssertTrue(first.floating)
            XCTAssertTrue(first.minimizeOnScroll)
            XCTAssertEqual(first.surface, supportsGlass ? .glass : .solid)
            XCTAssertEqual(first.tabs, InterfaceAppearance.defaultTabs)
            defaults.removeObject(forKey: key)
            InterfaceAppearance.preparePhoneDefaults(in: defaults, restoredAccount: true, systemGlass: supportsGlass)
            InterfaceAppearance.preparePhoneDefaults(in: defaults, restoredAccount: false, systemGlass: supportsGlass)
            XCTAssertEqual(InterfaceAppearance(defaults.string(forKey: key)), InterfaceAppearance())
        }
        for saved in [#"{"bar":"docked","surface":"blur","tabs":["artists","home"]}"#,
                      #"{"bar":"floating","minimizeOnScroll":false,"tabs":[]}"#, "unknown"] {
            defaults.set(saved, forKey: key)
            InterfaceAppearance.preparePhoneDefaults(in: defaults, restoredAccount: false, systemGlass: true)
            XCTAssertEqual(defaults.string(forKey: key), saved)
        }
    }

    func testMinimizeSettingRoundTripsSeparatelyFromPanelStyle() {
        var value = InterfaceAppearance(#"{"bar":"floating","surface":"blur","minimizeOnScroll":false}"#)
        XCTAssertFalse(value.minimizeOnScroll)
        value.resetStyle(surface: .glass)
        XCTAssertFalse(value.minimizeOnScroll)
        XCTAssertEqual(InterfaceAppearance(value.encoded), value)
        value.resetNavigation(floating: true)
        XCTAssertTrue(value.floating)
        XCTAssertTrue(value.minimizeOnScroll)
        XCTAssertEqual(value.surface, .glass)
        XCTAssertTrue(InterfaceAppearance(#"{"minimizeOnScroll":0}"#).minimizeOnScroll)
        XCTAssertTrue(InterfaceAppearance(#"{"bar":"floating"}"#).minimizeOnScroll)
    }

    func testBrowseDragRespondsOnceAndExpandsSoonerThanItMinimizes() {
        let scroll = PhoneDockScroll()
        XCTAssertNil(scroll.update(offset: 300, extent: 600, minimized: false))
        scroll.begin(at: 0, extent: 600)
        for y: CGFloat in [8, 21, 17, 38, 51] {
            XCTAssertNil(scroll.update(offset: y, extent: 600, minimized: false))
        }
        XCTAssertEqual(scroll.update(offset: 52, extent: 600, minimized: false), true)
        // Reflow after the larger dock disappears must not reverse direction.
        XCTAssertNil(scroll.update(offset: 0, extent: 535, minimized: true))
        scroll.begin(at: 250, extent: 535)
        XCTAssertNil(scroll.update(offset: 260, extent: 535, minimized: true))
        XCTAssertNil(scroll.update(offset: 238, extent: 535, minimized: true))
        XCTAssertEqual(scroll.update(offset: 236, extent: 535, minimized: true), false)
        XCTAssertNil(scroll.update(offset: 320, extent: 600, minimized: false))
        scroll.begin(at: 10, extent: 535)
        XCTAssertEqual(scroll.update(offset: -20, extent: 535, minimized: true), false)
    }

    func testBrowseDragIgnoresShortPagesBouncesAndProgrammaticChanges() {
        let scroll = PhoneDockScroll()
        // A request that finishes while pulling on empty content is not a scroll.
        scroll.begin(at: -20, extent: -100)
        XCTAssertNil(scroll.update(offset: 0, extent: 650, minimized: false))
        scroll.begin(at: 0, extent: 110)
        XCTAssertNil(scroll.update(offset: 200, extent: 110, minimized: false))
        scroll.begin(at: -110, extent: 300)
        XCTAssertNil(scroll.update(offset: 0, extent: 300, minimized: false))
        scroll.begin(at: 300, extent: 300)
        XCTAssertNil(scroll.update(offset: 400, extent: 300, minimized: false))
        scroll.begin(at: 399, extent: 300)
        XCTAssertNil(scroll.update(offset: 300, extent: 300, minimized: true))
        scroll.end()
        XCTAssertNil(scroll.update(offset: 0, extent: 300, minimized: true))
        scroll.begin(at: .nan, extent: 300)
        XCTAssertNil(scroll.update(offset: 120, extent: 300, minimized: false))
    }

    func testRoundedPhoneTabsLeaveTheHomeIndicatorAndWholeTapTargetsClear() {
        for floating in [false, true] {
            let rounded = PhoneTabBarMetrics(floating: floating, safeBottom: 34, portraitPhone: true)
            XCTAssertEqual(rounded.lowerEdge, 12)
            for safe: CGFloat in [-4, 0, 16, 20, 21, 24, 29, 32, 34, 40, 59] {
                for phone in [false, true] {
                    let bar = PhoneTabBarMetrics(floating: floating, safeBottom: safe, portraitPhone: phone)
                    if !phone || safe <= 20 { XCTAssertEqual(bar.lowerEdge, 0) }
                    XCTAssertTrue((0...12).contains(bar.lowerEdge))
                    XCTAssertGreaterThanOrEqual(safe - bar.lowerEdge, min(20, safe))
                    XCTAssertGreaterThanOrEqual(bar.minimumButtonHeight - max(0, bar.lowerEdge - bar.verticalPadding), 44)
                    XCTAssertGreaterThanOrEqual(bar.markerInset + bar.verticalPadding, bar.lowerEdge)
                    XCTAssertGreaterThanOrEqual(bar.labelInset(differentiate: false) + bar.verticalPadding, bar.lowerEdge)
                    XCTAssertGreaterThanOrEqual(bar.labelInset(differentiate: true), bar.markerInset + 5)
                    // Five independent controls still fit the 320 pt window with the floating page margins.
                    let outside: CGFloat = floating ? 2 * 14 : 0
                    XCTAssertLessThanOrEqual(5 * 44 + 4 * 2 + 2 * bar.horizontalPadding + outside, 320)
                }
            }
            XCTAssertEqual(PhoneTabBarMetrics(floating: floating, safeBottom: .infinity, portraitPhone: true).lowerEdge, 0)
        }
    }

    func testLowerPhoneTabsStillClearLastRowsWithAndWithoutMiniPlayer() {
        var appearance = InterfaceAppearance()
        for floating in [false, true] {
            appearance.floating = floating
            for surface in PanelSurface.allCases {
                appearance.surface = surface
                for safe: CGFloat in [0, 21, 34] {
                    let bar = PhoneTabBarMetrics(floating: floating, safeBottom: safe, portraitPhone: true)
                    for mini: CGFloat in [0, 52, 80, 112] {
                        let drawn = bar.minimumButtonHeight + 2 * bar.verticalPadding + mini
                        let measured = drawn - bar.lowerEdge
                        let value = spacing(appearance, height: measured)
                        let screen: CGFloat = 850
                        let lastRow = screen - safe - 14 + value.extensionBelowPage - value.outerReserve - value.pageReserve
                        let dockTop = screen - safe + bar.lowerEdge - drawn
                        XCTAssertEqual(dockTop - lastRow, floating ? 8 : 4)
                    }
                }
            }
        }
    }

    func testFloatingPagesFollowChangingPlayerHeight() {
        var style = InterfaceAppearance()
        style.floating = true
        for height: CGFloat in [56, 144, 212] {
            let dock = spacing(style, height: height)
            XCTAssertTrue(dock.overlay)
            XCTAssertEqual(dock.pageReserve, height + 8)
            XCTAssertEqual(dock.outerReserve, 0)
            XCTAssertEqual(dock.extensionBelowPage, 14)
        }
    }

    func testDockedPagesReserveSpaceOnlyOnce() {
        var style = InterfaceAppearance()
        for surface in PanelSurface.allCases {
            style.surface = surface
            let dock = spacing(style)
            XCTAssertEqual(dock.pageReserve, surface == .solid ? 0 : 148)
            XCTAssertEqual(dock.outerReserve, surface == .solid ? 134 : 0)
            let solid = spacing(style, reduceTransparency: true)
            XCTAssertFalse(solid.overlay)
            XCTAssertEqual(solid.extensionBelowPage, 0)
            XCTAssertEqual(solid.outerReserve, 134)
            XCTAssertEqual(solid.pageReserve, 0)
        }
    }

    func testRootPushedAndFixedControlsUseTheSameDockEdge() {
        var style = InterfaceAppearance()
        for surface in PanelSurface.allCases {
            style.surface = surface
            for floating in [false, true] {
                style.floating = floating
                for reduce in [false, true] {
                    for margin: CGFloat in [0, 14, 24] {
                        let dock = PhoneDockSpacing(appearance: style, height: 128, inset: margin,
                                                    keyboardOpen: false, reduceTransparency: reduce)
                        let bottom: CGFloat = 700
                        let stackEdge = bottom - margin + dock.extensionBelowPage - dock.outerReserve
                        let fixedEdge = stackEdge - dock.pageReserve
                        let scrollEdge = fixedEdge + dock.pageReserve
                        XCTAssertEqual(fixedEdge, bottom - 128 - (floating ? 8 : 4))
                        XCTAssertEqual(scrollEdge, dock.overlay ? bottom : fixedEdge)
                        XCTAssertEqual(min(dock.pageReserve, dock.outerReserve), 0)
                    }
                }
            }
        }
    }

    func testKeyboardAndHiddenDockLeaveNoGap() {
        var style = InterfaceAppearance()
        for floating in [false, true] {
            style.floating = floating
            for dock in [spacing(style, keyboard: true), spacing(style, height: 0)] {
                XCTAssertEqual(dock.extensionBelowPage, 0)
                XCTAssertEqual(dock.pageReserve, 0)
                XCTAssertEqual(dock.outerReserve, 0)
            }
        }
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

    #if os(iOS)
    @MainActor func testMinimizedTabMatchesVisibleRootAndRespectsHiddenDestinations() {
        var appearance = InterfaceAppearance()
        func selected(_ tab: Destination?) -> String? {
            PhoneNavigation.activeItem(tab: tab, appearance: appearance, offline: false, downloads: false)?.id
        }
        XCTAssertEqual(selected(.albums), "library")
        XCTAssertEqual(selected(nil), "requests")
        appearance.tabs = ["albums", "artists", "offline"]
        XCTAssertEqual(selected(.albums), "albums")
        XCTAssertNil(selected(.downloads))
        XCTAssertNil(selected(nil))
        XCTAssertNil(selected(.collection))
    }

    func testDockSwipeTabsPreserveCustomOrderAndFilterOfflineTargets() {
        var appearance = InterfaceAppearance()
        appearance.tabs = ["discover", "playlists", "home", "offline", "requests"]
        XCTAssertEqual(
            PhoneNavigation.swipeTabs(for: appearance, offline: false, downloads: true).map(\.id),
            ["discover", "playlists", "home", "offline", "requests"]
        )
        XCTAssertEqual(
            PhoneNavigation.swipeTabs(for: appearance, offline: false, downloads: false).map(\.id),
            ["discover", "playlists", "home", "requests"]
        )
        XCTAssertEqual(
            PhoneNavigation.swipeTabs(for: appearance, offline: true, downloads: true).map(\.id),
            ["playlists", "home", "offline"]
        )
    }
    #endif
}
