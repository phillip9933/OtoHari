import Foundation

public enum LayoutCategory: String, CaseIterable, Sendable {
    case standard = "Standard", cassette = "Cassette", record = "Record", cd = "CD"

    public init(_ grid: PlayerGrid) {
        guard let art = grid.item(.artwork) else { self = .standard; return }
        let media = grid.playerSkin?.media ?? .original
        switch media == .original ? art.artwork.style : media.rawValue {
        case "tape", "cassette": self = .cassette
        case "realistic", "turntable", "record": self = .record
        case "cd": self = .cd
        default: self = .standard
        }
    }
}

public struct LayoutChoice: Identifiable, Sendable {
    public let id, name: String
    public let target: LayoutTarget
    public let grid: PlayerGrid
    public let subtitle: String
    public let removable: Bool
    public var category: LayoutCategory { LayoutCategory(grid) }
    public var featured: PlayerSkin.Preset? { PlayerSkin.Preset.featured.first { "preset:" + $0.rawValue == id } }

    public func label(for target: LayoutTarget) -> String {
        self.target == target ? subtitle : subtitle + " · Scaled from " + self.target.title
    }

    public static func builtIns(_ target: LayoutTarget) -> [Self] {
        var items = [Self]()
        let wide = target.wide
        func preset(_ name: String, _ grid: PlayerGrid) {
            items.append(Self(id: "preset:" + name, name: name, target: target, grid: grid, subtitle: "Built-in", removable: false))
        }
        preset("Starter", .starter(wide: wide))
        for design in PlayerSkin.Preset.featured { preset(design.rawValue, .template(design, wide: wide)) }
        // Retirement from the gallery must not invalidate saved copies or imports.
        for deck in [MediaPreset.recorder, .studio, .clear, .disc] {
            preset(deck.rawValue, .deck(wide: wide, preset: deck))
        }
        preset("Record player", .classicRecord(wide: wide))
        preset("Halo turntable", .deck(wide: wide, preset: .halo))
        preset("Fireplace", .fireplace(wide: wide))
        return items
    }

    public static func local(_ target: LayoutTarget, grids: [LayoutTarget: PlayerGrid], copies: [Self]) -> [Self] {
        var items = [Self]()
        let presets = builtIns(target)
        if let source = target.source(in: grids), let grid = grids[source],
           source != target || !presets.contains(where: { $0.grid == grid }) {
            items.append(Self(id: "active", name: "Saved player", target: source, grid: grid, subtitle: "In use", removable: false))
        }
        items += copies.filter { $0.target == target || $0.target == target.fallback }
        return items + presets
    }

    public static func saved(_ name: String, target: LayoutTarget, grid: PlayerGrid) -> Self? {
        let title = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...80).contains(title.utf16.count), title.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return Self(id: UUID().uuidString, name: title, target: target, grid: grid, subtitle: "My layout", removable: true)
    }
}

/// Each entry has its own format version so we can retain an unreadable copy when saving another.
public struct LayoutShelf {
    private let rows: [String: Any]

    public init?(_ data: Data?) {
        if let data {
            guard let rows = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else { return nil }
            self.rows = rows
        } else { rows = [:] }
    }

    public var copies: [LayoutChoice] {
        rows.compactMap { id, row -> LayoutChoice? in
            guard let entry = row as? [String: Any], entry["version"] as? Int == 1,
                  let name = entry["name"] as? String, let subtitle = entry["subtitle"] as? String,
                  let key = entry["target"] as? String, let target = LayoutTarget(rawValue: key),
                  let payload = entry["payload"] as? String, let grid = DeviceLayout.read(Data(payload.utf8)) else { return nil }
            let credit = id.hasPrefix("gallery:") ? subtitle.replacingOccurrences(
                of: #" · [0-9]+ likes?$"#, with: "", options: .regularExpression) : subtitle
            return LayoutChoice(id: id, name: name, target: target, grid: grid, subtitle: credit, removable: true)
        }.sorted { ($0.name.lowercased(), $0.id) < ($1.name.lowercased(), $1.id) }
    }

    public func adding(_ item: LayoutChoice) -> Data? {
        guard item.removable, rows[item.id] == nil, rows.count < 100, let raw = try? DeviceLayout.encode(item.grid, compact: true) else { return nil }
        let payload = String(decoding: raw, as: UTF8.self)
        guard DeviceLayout.read(raw) == item.grid else { return nil }
        var next = rows
        next[item.id] = ["version": 1, "name": item.name, "subtitle": item.subtitle,
                         "target": item.target.rawValue, "payload": payload] as [String: Any]
        guard let data = try? JSONSerialization.data(withJSONObject: next), data.count <= 262144 else { return nil }
        return data
    }

    public func removing(_ id: String) -> Data? {
        guard copies.contains(where: { $0.id == id }) else { return nil }
        var next = rows
        next.removeValue(forKey: id)
        return try? JSONSerialization.data(withJSONObject: next)
    }
}
