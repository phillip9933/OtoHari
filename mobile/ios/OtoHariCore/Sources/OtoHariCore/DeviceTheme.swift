import Foundation
import CoreFoundation

public enum StatusTone: String, CaseIterable, Sendable { case info, success, warning, error }

public struct StatusColors: Equatable, Sendable {
    public let background, foreground: Int
}

public struct Palette: Equatable, Sendable {
    public let heading, edge: Int
    public let focus, actionEdge: Int?
    public let statuses: [StatusTone: StatusColors]
    public let canvas, surface, text, muted, accent, raised, onAccent, line, action, onAction: Int
    fileprivate var values: [Int] { [canvas, surface, text, muted, accent] }
    public var dark: Bool { Self.light(canvas) < Self.light(text) }

    init(_ canvas: Int, _ surface: Int, _ text: Int, _ muted: Int, _ accent: Int,
         raised: Int? = nil, onAccent: Int? = nil, line: Int? = nil, action: Int? = nil, onAction: Int? = nil,
         heading: Int? = nil, edge: Int? = nil, focus: Int? = nil, actionEdge: Int? = nil,
         statuses: [StatusTone: StatusColors] = [:]) {
        self.canvas = canvas
        self.surface = surface
        self.text = text
        self.muted = muted
        self.accent = accent
        self.raised = raised ?? surface
        self.onAccent = onAccent ?? canvas
        self.line = line ?? muted
        self.action = action ?? accent
        self.onAction = onAction ?? self.onAccent
        self.heading = heading ?? accent
        self.edge = edge ?? self.line
        self.focus = focus
        self.actionEdge = actionEdge
        self.statuses = statuses
    }

    var readable: Bool {
        [canvas, surface].allSatisfy { bg in
            [text, muted, accent].allSatisfy { fg in
                let a = Self.light(bg) + 0.05, b = Self.light(fg) + 0.05
                return max(a, b) >= 4.5 * min(a, b)
            }
        }
    }

    static func light(_ color: Int) -> Double {
        func channel(_ shift: Int) -> Double {
            let v = Double((color >> shift) & 255) / 255
            return v <= 0.04045 ? v / 12.92 : pow((v + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }
}

public enum ThemePreset: String, CaseIterable, Sendable {
    case dark, light, midnight, system, studio, paper, ocean, dusk
    public func resolve(dark: Bool) -> Palette {
        switch self {
        case .dark: return Palette(0x090e0b, 0x121913, 0xf3f5ef, 0xbac9b8, 0xb8ef64)
        case .light: return Palette(0xf6f3e8, 0xfffdf5, 0x0e2e1d, 0x3f5649, 0x1e6a38)
        case .midnight: return Palette(0x090e0b, 0x0b0f0c, 0xf3f5ef, 0xa9b8a8, 0xb8ef64)
        case .system: return (dark ? ThemePreset.dark : .light).resolve(dark: dark)
        case .studio: return Palette(0x131c20, 0x1b272c, 0xf3f6f1, 0xadbfbd, 0xb5ebc5)
        case .paper: return Palette(0xf8f5ed, 0xfffdf6, 0x201e19, 0x615c51, 0x754020)
        case .ocean: return Palette(0x0c1522, 0x142437, 0xecf7ff, 0xaabbcf, 0x8bdaf9)
        case .dusk: return Palette(0x1c141f, 0x2a2030, 0xfff3f8, 0xc7b4c9, 0xffba9e)
        }
    }
}

public enum DeviceTheme: Equatable, Sendable {
    case preset(ThemePreset)
    case profile(Palette)
    case custom(ThemeDraft)
    public var style: ThemeDraft? {
        if case .custom(let draft) = self { return draft }
        return nil
    }

    public var title: String {
        if case .preset(let option) = self { return option.rawValue.capitalized }
        if case .custom(let value) = self { return value.name }
        return "DN profile"
    }
    public var key: String {
        switch self {
        case .preset(let option): return option.rawValue
        case .custom(let value): return value.json ?? ThemePreset.dark.rawValue
        case .profile(let colors): return colors.values.map { String(format: "%06x", $0) }.joined()
        }
    }
    public func resolve(dark: Bool) -> Palette {
        switch self {
        case .preset(let option): return option.resolve(dark: dark)
        case .profile(let colors): return colors
        case .custom(let value): return value.palette ?? ThemePreset.dark.resolve(dark: dark)
        }
    }

    // Stored keys and imported profiles stay intact. Bright fills and
    // standalone glyphs have different contrast requirements.
    public func phonePalette(dark: Bool) -> Palette {
        let colors = resolve(dark: dark)
        guard case .preset(let value) = self else { return colors }
        let option = value == .system ? (dark ? ThemePreset.dark : .light) : value
        switch option {
        case .light:
            return Palette(0xf8f7f3, 0xfffefa, 0x1b1b19, 0x585854, 0x252523,
                           raised: 0xeae9e4, onAccent: 0xfffefa, line: 0xd6d5cf, action: 0xb8ef64, onAction: 0x191917)
        case .dark, .midnight:
            return Palette(colors.canvas, colors.surface, colors.text, colors.muted, colors.accent,
                           raised: option == .dark ? 0x263128 : 0x2c3a2f, onAccent: 0x121a12, line: 0x4d604d)
        default:
            return ThemeDraft(self, dark: dark).palette ?? colors
        }
    }

    private static func checked(_ values: [Int]) -> Self? {
        let colors = Palette(values[0], values[1], values[2], values[3], values[4])
        return colors.readable ? .profile(colors) : nil
    }
    public static func restore(_ key: String?) -> Self {
        guard let key else { return .preset(.dark) }
        if key.first == "{" { return ThemeDraft.read(key)?.applied() ?? .preset(.dark) }
        if let preset = ThemePreset(rawValue: key) { return .preset(preset) }
        guard key.utf8.count == 30, key.allSatisfy({ "0123456789abcdef".contains($0) }) else { return .preset(.dark) }
        var digits = key[...]
        var values = [Int]()
        while !digits.isEmpty {
            guard let value = Int(digits.prefix(6), radix: 16) else { return .preset(.dark) }
            values.append(value)
            digits = digits.dropFirst(6)
        }
        return checked(values) ?? .preset(.dark)
    }

    // Copy literal colors from flat root rules only. No CSS, URLs or account history are stored.
    private static func flag(_ value: Any?) -> Bool? {
        guard let number = value as? NSNumber, CFGetTypeID(number) == CFBooleanGetTypeID() else { return nil }
        return number.boolValue
    }

    private static func allowsProfileColors(_ row: Row) -> Bool {
        row["site"] == nil || flag((row["site"] as? Row)?["allow_user_css"]) == true
    }

    // A malformed response must not erase the offline palette. Only an explicit
    // reset without a usable personal sheet restores the listener's device choice.
    static func followed(_ row: Row, dark: Bool) throws -> Self? {
        if let theme = importProfile(row, dark: dark) { return theme }
        if row["theme"] is NSNull, flag(row["stored"]) == false
            || flag((row["site"] as? Row)?["allow_user_css"]) == false
            || flag((row["custom_css"] as? Row)?["enabled"]) == false { return nil }
        throw DNError.invalidResponse
    }

    static func importProfile(_ row: Row, dark: Bool) -> Self? {
        let allowed: [ThemePreset] = [.dark, .light, .midnight, .system]
        let preset = allowed.first { $0.rawValue == row.text("theme") }
        let custom = row["custom_css"] as? Row
        guard allowsProfileColors(row), flag(custom?["enabled"]) == true else { return preset.map(Self.preset) }
        guard let css = custom?["text"] as? String, css.utf16.count <= 65536 else { return nil }
        if css.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return preset.map(Self.preset) }

        let base: ThemePreset = preset == .system ? (dark ? .dark : .light) : preset ?? .dark
        let mode = base.rawValue
        let roles = ["--color-base-100", "--color-base-200", "--color-base-content", "--dn-muted", "--color-primary"]
        var values = base.resolve(dark: dark).values
        var ranks = Array(repeating: 0, count: roles.count)
        var clean = ""
        var rest = css[...]
        while let start = rest.range(of: "/*") {
            clean += rest[..<start.lowerBound]
            guard let end = rest[start.upperBound...].range(of: "*/") else { return nil }
            rest = rest[end.upperBound...]
        }
        clean += rest
        var start = clean.startIndex, depth = 0, rank = 0
        for index in clean.indices {
            if clean[index] == "{" {
                depth += 1
                if depth > 1 { rank = 0; continue }
                rank = 0
                for selector in clean[start..<index].split(separator: ",") {
                    switch selector.trimmingCharacters(in: .whitespacesAndNewlines) {
                    case "html": rank = max(rank, 1)
                    case ":root", "[data-theme]", "[data-theme='\(mode)']", "[data-theme=\"\(mode)\"]", "[data-theme=\(mode)]": rank = 10
                    default: break
                    }
                }
                start = clean.index(after: index)
            } else if clean[index] == "}" {
                depth -= 1
                guard depth >= 0 else { return nil }
                if depth > 0 { continue }
                let body = clean[start..<index]
                start = clean.index(after: index)
                if rank == 0 { continue }
                for part in body.split(separator: ";") {
                    let pair = part.split(separator: ":", maxSplits: 1).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
                    guard pair.count == 2, let slot = roles.firstIndex(of: pair[0]), rank >= ranks[slot],
                          let number = ProfileColor.parse(pair[1]) else { continue }
                    values[slot] = number
                    ranks[slot] = rank
                }
            }
        }
        return depth == 0 && ranks.contains(where: { $0 > 0 }) ? checked(values) : nil
    }
}

public extension DeviceTheme {
    static func selected(local: String?, account: String?, follow: Bool) -> Self {
        restore(follow ? account ?? local : local)
    }
}

public extension DroppedNeedle.LibrarySession {
    func followedTheme(dark: Bool) async throws -> DeviceTheme? {
        try DeviceTheme.followed(await read("me/appearance"), dark: dark)
    }

    func profileTheme(dark: Bool) async throws -> DeviceTheme? {
        DeviceTheme.importProfile(try await read("me/appearance"), dark: dark)
    }
}
