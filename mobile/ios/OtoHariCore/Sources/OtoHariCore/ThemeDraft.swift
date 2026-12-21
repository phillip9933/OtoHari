import Foundation

/// The shipping v1 document is also the share format. Keep low-contrast imports editable.
public struct ThemeDraft: Codable, Equatable, Sendable {
    public var name: String
    public var colors: [String: String]
    public var corners: Int
    public var spacing: Int
    public var typeface: String
    public let base: String?
    public let roles: [String: String]?
    private let version: Int

    public static let limit = 4096
    public static let labels = ["bg": "Background", "surface": "Surface", "raised": "Raised",
                                "text": "Text", "muted": "Secondary text", "accent": "Accent",
                                "on-accent": "On accent", "line": "Dividers"]
    public static let keys = ["bg", "surface", "raised", "text", "muted", "accent", "on-accent", "line"]
    public static let fonts = ["sans", "serif", "system"]
    private static let roleKeys: Set<String> = [
        "--dn-title", "--dn-action", "--dn-action-content", "--dn-action-edge", "--dn-focus", "--dn-edge",
        "--color-info", "--color-info-content", "--color-success", "--color-success-content",
        "--color-warning", "--color-warning-content", "--color-error", "--color-error-content"
    ]

    public init(_ theme: DeviceTheme, dark: Bool, phone: Bool = false) {
        if case .custom(let value) = theme { self = value; return }
        let p = phone ? theme.phonePalette(dark: dark) : theme.resolve(dark: dark)
        let preset: ThemePreset?
        if case .preset(let value) = theme { preset = value == .system ? (dark ? .dark : .light) : value }
        else { preset = nil }
        let extra: [Int]
        switch preset {
        case .studio: extra = [0x26373e, 0x11251b, 0x52645f]
        case .paper: extra = [0xeee9dc, 0xfffaee, 0xa89d89]
        case .ocean: extra = [0x1e344b, 0x092333, 0x657f95]
        case .dusk: extra = [0x392b42, 0x341d24, 0x8a728d]
        default: extra = [p.raised, p.onAccent, p.line]
        }
        switch preset {
        case .light: base = "light"
        case .dark: base = "dark"
        case .midnight, .ocean, .dusk: base = "midnight"
        default: base = nil
        }
        version = 1
        name = preset?.rawValue.capitalized ?? theme.title
        corners = preset == .paper ? 6 : 12
        spacing = 16
        typeface = "sans"
        roles = nil
        let values = [p.canvas, p.surface, extra[0], p.text, p.muted, p.accent, extra[1], extra[2]]
        colors = Dictionary(uniqueKeysWithValues: zip(Self.keys, values.map { String(format: "#%06x", $0) }))
    }

    private static func hex(_ input: String) -> Int? {
        guard input.utf8.count == 7, input.first == "#",
              input.dropFirst().allSatisfy({ $0.isASCII && $0.isHexDigit }) else { return nil }
        return Int(input.dropFirst(), radix: 16)
    }
    public func color(_ key: String) -> Int? { colors[key].flatMap(Self.hex) }
    public mutating func setChannel(_ key: String, shift: Int, level: Int) {
        guard let current = color(key), [16, 8, 0].contains(shift) else { return }
        let updated = (current & ~(255 << shift)) | (min(255, max(0, level)) << shift)
        colors[key] = String(format: "#%06x", updated)
    }

    private var trimmed: String { name.trimmingCharacters(in: .whitespacesAndNewlines) }
    private var named: Bool {
        !trimmed.isEmpty && name.utf16.count <= 40 && name.rangeOfCharacter(from: .controlCharacters) == nil
    }
    private var valid: Bool {
        version == 1 && named && (0...24).contains(corners) && (8...24).contains(spacing) &&
        Self.fonts.contains(typeface) && (base.map { ["dark", "light", "midnight"].contains($0) } ?? true) &&
        colors.count == Self.keys.count && Self.keys.allSatisfy { color($0) != nil } &&
        (roles ?? [:]).allSatisfy { Self.roleKeys.contains($0.key) && Self.hex($0.value) != nil }
    }

    private func contrasts(_ a: Int, _ b: Int) -> Bool {
        let x = Palette.light(a) + 0.05, y = Palette.light(b) + 0.05
        return max(x, y) >= 4.5 * min(x, y)
    }

    public var palette: Palette? {
        guard valid else { return nil }
        let bg = color("bg")!, surface = color("surface")!, accent = color("accent")!, ink = color("on-accent")!
        func role(_ key: String) -> Int? { roles?[key].flatMap(Self.hex) }
        // Keep the exact import for sharing. Repair low-contrast overrides only for display.
        func foreground(_ fill: Int, _ requested: Int) -> Int {
            if contrasts(fill, requested) { return requested }
            return contrasts(fill, 0) ? 0 : 0xffffff
        }
        let fill = role("--dn-action") ?? accent
        let heading = role("--dn-title").flatMap { contrasts(bg, $0) && contrasts(surface, $0) ? $0 : nil }
        var statuses = [StatusTone: StatusColors]()
        for tone in StatusTone.allCases {
            let key = "--color-" + tone.rawValue
            guard roles?[key] != nil || roles?[key + "-content"] != nil else { continue }
            let back = role(key) ?? surface
            let text = foreground(back, role(key + "-content") ?? color("text")!)
            statuses[tone] = StatusColors(background: back, foreground: text)
        }
        return Palette(bg, surface, color("text")!, color("muted")!, accent,
                       raised: color("raised")!, onAccent: ink, line: color("line")!,
                       action: fill, onAction: foreground(fill, role("--dn-action-content") ?? ink),
                       heading: heading, edge: role("--dn-edge"), focus: role("--dn-focus"),
                       actionEdge: role("--dn-action-edge"), statuses: statuses)
    }

    public var issue: String? {
        if !named { return "Use a name of 1–40 characters." }
        if let key = Self.keys.first(where: { color($0) == nil }) { return "Enter six hex digits for \(Self.labels[key]!)." }
        guard let p = palette else { return "Check the theme settings." }
        for key in ["text", "muted", "accent"] {
            let value = color(key)!
            if !contrasts(value, p.canvas) || !contrasts(value, p.surface) {
                return "Increase contrast for \(Self.labels[key]!) against Background and Surface."
            }
        }
        return contrasts(p.onAccent, p.accent) ? nil : "Increase contrast between Accent and On accent."
    }

    public func applied() -> DeviceTheme? {
        guard issue == nil else { return nil }
        var copy = self
        copy.name = trimmed
        return .custom(copy)
    }

    public var json: String? {
        var copy = self
        copy.name = trimmed
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        guard valid, let data = try? encoder.encode(copy) else { return nil }
        return String(decoding: data, as: UTF8.self)
    }

    public static func read(_ raw: String) -> Self? {
        guard raw.utf16.count <= limit, let data = raw.data(using: .utf8),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              !(obj["base"] is NSNull), !(obj["roles"] is NSNull),
              var value = try? JSONDecoder().decode(Self.self, from: data), value.valid else { return nil }
        value.name = value.trimmed
        return value
    }
}
