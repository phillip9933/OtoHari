import Foundation
import CoreFoundation

public enum PanelSurface: String, CaseIterable, Sendable { case solid, glass, blur }
public enum ScreenMotion: String, CaseIterable, Sendable {
    case off, quick, gentle
    public var duration: Double { self == .off ? 0 : self == .quick ? 0.16 : 0.28 }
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
    public var tabs = defaultTabs

    public init() {}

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

    public mutating func resetNavigation() {
        tabs = Self.defaultTabs
        floating = false
    }

    public mutating func resetStyle() {
        let defaults = Self()
        surface = defaults.surface
        blur = defaults.blur
        motion = defaults.motion
    }

    public var encoded: String? {
        guard (0...24).contains(blur), tabs.count <= Self.maxTabs, Set(tabs).count == tabs.count,
              tabs.allSatisfy(Self.destinations.contains) else { return nil }
        let value: [String: Any] = ["surface": surface.rawValue, "blur": blur, "motion": motion.rawValue,
                                    "bar": floating ? "floating" : "docked", "tabs": tabs]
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
        if let values = fields["tabs"] as? [Any] {
            tabs = []
            for case let id as String in values where Self.destinations.contains(id) && !tabs.contains(id) {
                tabs.append(id)
                if tabs.count == Self.maxTabs { break }
            }
        }
    }
}

/// A single bounded read of the device setting and two listener-specific values from 1.8.
public struct EarlierPhoneSettings: Sendable {
    public let appearance: InterfaceAppearance
    public let start: StartScreen
    public let mini: MiniLayout
    public let keepScreenOn: Bool

    public init(style: String, legacy: Bool, start: String, mini: String) {
        appearance = InterfaceAppearance(style, legacy: legacy)
        self.start = StartScreen(rawValue: start) ?? .automatic
        self.mini = MiniLayout(saved: Data(mini.utf8))
        struct Screen: Decodable { let keepScreenOn: Bool }
        keepScreenOn = (try? JSONDecoder().decode(Screen.self, from: Data(style.utf8)))?.keepScreenOn ?? false
    }
}
