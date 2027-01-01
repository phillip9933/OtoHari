import Foundation
import CoreFoundation

public enum PanelSurface: String, CaseIterable, Sendable { case solid, glass, blur }
public enum ScreenMotion: String, CaseIterable, Sendable {
    case off, quick, gentle
    public var duration: Double { self == .off ? 0 : self == .quick ? 0.16 : 0.28 }
}

/// Visual placement for the phone tab bar. Keep a complete 44 pt button inside
/// the safe area. Only the lower part of the rounded fill can borrow space from
/// the home-indicator margin. No device model or private corner radius is needed.
package struct PhoneTabBarMetrics: Equatable, Sendable {
    package let lowerEdge: CGFloat
    package let verticalPadding: CGFloat
    package let horizontalPadding: CGFloat
    package let minimumButtonHeight: CGFloat
    package var floatingRadius: CGFloat { minimumButtonHeight / 2 + verticalPadding }

    // Only the fill extends beneath the safe edge, including when a translated
    // caption wraps or Differentiate Without Color adds a selection marker.
    package var markerInset: CGFloat { max(3, lowerEdge - verticalPadding) }
    package func labelInset(differentiate: Bool) -> CGFloat {
        differentiate ? markerInset + 5 : max(4, lowerEdge - verticalPadding)
    }

    package init(floating: Bool, safeBottom: CGFloat, portraitPhone: Bool) {
        let extra = portraitPhone && safeBottom.isFinite ? min(12, max(0, safeBottom - 20)) : 0
        lowerEdge = extra
        verticalPadding = floating ? 5 : 2
        horizontalPadding = floating ? 5 : 10
        minimumButtonHeight = max(floating ? 50 : 44, 44 + extra - verticalPadding)
    }
}

/// Solid docks shorten the stack outside its page margins. Floating and transparent
/// docks extend the stack to the bottom and leave each page its full measured inset.
package struct PhoneDockSpacing: Equatable, Sendable {
    package let overlay: Bool
    package let extensionBelowPage: CGFloat
    package let outerReserve: CGFloat
    package let pageReserve: CGFloat

    package init(appearance: InterfaceAppearance, height: CGFloat, inset: CGFloat,
                 keyboardOpen: Bool, reduceTransparency: Bool) {
        let overlays = appearance.floating || (!reduceTransparency && appearance.surface != .solid)
        let visible = !keyboardOpen && height > 0
        let extent = visible ? height + (appearance.floating ? 8 : 4) : 0
        overlay = overlays
        extensionBelowPage = visible && overlays ? inset : 0
        pageReserve = overlays ? extent : 0
        outerReserve = overlays ? 0 : max(0, extent - inset)
    }
}

/// A vertical drag can change the bar once. Ignore programmatic scrolling,
/// pull-to-refresh, rubber banding and the inset change caused by the bar itself.
/// This per-view reference holds gesture samples without invalidating SwiftUI
/// on every frame. Only an actual change to the minimized binding redraws the bar.
package final class PhoneDockScroll {
    private var origin: CGFloat?

    package init() {}

    package func begin(at offset: CGFloat, extent: CGFloat) {
        origin = offset.isFinite && extent.isFinite && extent > 0 ? min(extent, max(0, offset)) : nil
    }

    package func end() { origin = nil }

    package func update(offset: CGFloat, extent: CGFloat, minimized: Bool) -> Bool? {
        guard let start = origin, offset.isFinite, extent.isFinite else { return nil }
        let y = max(0, min(offset, extent))
        if minimized {
            if y <= 4 || start - y >= 24 {
                end()
                return false
            }
            origin = max(start, y)
        } else {
            // Keep short lists stable when a smaller dock would remove scrolling.
            if extent >= 144 && y - start >= 52 {
                end()
                return true
            }
            origin = min(start, y)
        }
        return nil
    }
}

/// Device preferences, independent of the listener's theme and player layout.
public struct InterfaceAppearance: Equatable, Sendable {
    public static let maxTabs = 5
    public static let defaultTabs = ["home", "library", "search", "discover", "requests"]
    public static let destinations = defaultTabs + ["playlists", "artists", "albums", "tracks", "genres", "offline", "settings"]
    public var surface: PanelSurface = .solid
    public var blur = 14
    public var motion: ScreenMotion = .quick
    public var floating = false
    public var minimizeOnScroll = true
    public var tabs = defaultTabs

    public init() {}

    package static let preferenceKey = "interface.appearance"

    /// Decide once, after the vault is readable and before the player is constructed.
    /// A returning listener may still be using the old implicit docked defaults.
    package static func preparePhoneDefaults(in defaults: UserDefaults, restoredAccount: Bool, systemGlass: Bool) {
        guard defaults.object(forKey: preferenceKey) == nil else { return }
        var initial = Self()
        if !restoredAccount {
            initial.floating = true
            if systemGlass { initial.surface = .glass }
        }
        if let encoded = initial.encoded { defaults.set(encoded, forKey: preferenceKey) }
    }

    /// Connectivity changes what each tab can open, never the listener's tab order.
    public func visibleTabs(offlineOnly _: Bool, downloads: Bool) -> [String] {
        tabs.filter { downloads || $0 != "offline" }
    }

    public mutating func pinTab(_ id: String, enabled: Bool) {
        if enabled {
            guard tabs.count < Self.maxTabs, !tabs.contains(id), Self.destinations.contains(id) else { return }
            tabs.append(id)
        } else {
            tabs.removeAll { $0 == id }
        }
    }

    public mutating func moveTab(_ id: String, step: Int) {
        guard step == 1 || step == -1, let index = tabs.firstIndex(of: id),
              tabs.indices.contains(index + step) else { return }
        tabs.swapAt(index, index + step)
    }

    public mutating func resetNavigation(floating: Bool = false) {
        tabs = Self.defaultTabs
        self.floating = floating
        minimizeOnScroll = true
    }

    public mutating func resetStyle(surface: PanelSurface = .solid) {
        let defaults = Self()
        self.surface = surface
        blur = defaults.blur
        motion = defaults.motion
    }

    public var encoded: String? {
        guard (0...24).contains(blur), tabs.count <= Self.maxTabs, Set(tabs).count == tabs.count,
              tabs.allSatisfy(Self.destinations.contains) else { return nil }
        let value: [String: Any] = ["surface": surface.rawValue, "blur": blur, "motion": motion.rawValue,
                                    "bar": floating ? "floating" : "docked", "tabs": tabs,
                                    "minimizeOnScroll": minimizeOnScroll]
        return (try? JSONSerialization.data(withJSONObject: value)).flatMap { String(data: $0, encoding: .utf8) }
    }

    public init(_ json: String?, legacy: Bool = false) {
        guard let json, json.utf16.count <= 4096,
              let fields = try? JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any] else { return }
        if let name = fields["surface"] as? String {
            surface = legacy ? (name == "glass" ? .blur : .solid) : (PanelSurface(rawValue: name) ?? .solid)
        }
        if let number = fields["blur"] as? NSNumber, CFGetTypeID(number) != CFBooleanGetTypeID(),
           number.doubleValue.rounded() == number.doubleValue {
            blur = Int(min(24.0, max(0.0, number.doubleValue)))
        }
        if let value = fields["motion"] as? String { motion = ScreenMotion(rawValue: value) ?? .quick }
        floating = fields["bar"] as? String == "floating"
        if let value = fields["minimizeOnScroll"] as? NSNumber, CFGetTypeID(value) == CFBooleanGetTypeID() {
            minimizeOnScroll = value.boolValue
        }
        if let values = fields["tabs"] as? [Any] {
            tabs = []
            for case let id as String in values where Self.destinations.contains(id) && !tabs.contains(id) {
                tabs.append(id)
                if tabs.count == Self.maxTabs { break }
            }
        }
    }
}
