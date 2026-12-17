import Foundation

/// A missing setting keeps the existing list or TV carousel on this device.
public struct ShelfDisplay: Equatable, Sendable {
    public enum Density: String, CaseIterable, Sendable { case compact, normal, spacious }
    public var grid: Bool
    public private(set) var columns = 2
    public private(set) var listColumns = 1
    public private(set) var rows: Int
    public var density = Density.normal
    public var preview = true
    public var period = ChartPeriod.month

    public static func supportsPeriod(_ key: String) -> Bool {
        HomeShelf.allCases.contains {
            $0.explore?.chart == true && (key == $0.rawValue || key == "discover." + $0.rawValue)
        }
    }
    public var width: Int { grid ? columns : listColumns }
    public var capacity: Int { preview ? width * rows : 0 }
    public var label: String {
        guard preview else { return "Heading only" }
        return (grid ? "Grid" : "List") + " · \(width) × \(rows) · " + density.rawValue.capitalized
    }

    public static let pins = "pins", recent = "recent_tracks", standard = 10
    public static let keys = HomeShelf.allCases.map(\.rawValue) + [pins, recent]

    init(grid: Bool, columns: Int, listColumns: Int, rows: Int, density: Density, preview: Bool, period: ChartPeriod = .month) {
        precondition((1...6).contains(columns) && (1...6).contains(listColumns) && (1...6).contains(rows))
        self.grid = grid
        self.columns = columns
        self.listColumns = listColumns
        self.rows = rows
        self.density = density
        self.preview = preview
        self.period = period
    }

    public init(suggested key: String) {
        let covers: [HomeShelf] = [.added, .played, .libraryAlbums, .rediscover, .neverPlayed,
                                    .latest, .newReleases, .anniversaries, .popular, .top]
        grid = ["library.albums", "library.recently-added", Self.pins].contains(key) || covers.contains { $0.rawValue == key }
            || HomeShelf.allCases.contains { ($0.discovery || $0.guidePreview) && $0.rawValue == key }
            || DiscoverBlock.allCases.contains { ($0.preview != nil || $0.recommendation != nil) && $0.displayKey == key }
        rows = grid ? 2 : 3
    }

    public mutating func resize(_ count: Int) {
        guard (1...6).contains(count) else { return }
        if grid { columns = count } else { listColumns = count }
    }

    public mutating func setRows(_ count: Int) {
        if (1...6).contains(count) { rows = count }
    }

    public var encoded: String {
        let base = [grid ? "grid" : "list", String(columns), String(listColumns), String(rows), density.rawValue,
         preview ? "show" : "hide"].joined(separator: "/")
        return period == .month ? base : base + "/" + period.value
    }

    public init?(_ value: String) {
        guard value.utf8.count <= 48 else { return nil }
        let parts = value.components(separatedBy: "/")
        guard (6...7).contains(parts.count), ["list","grid"].contains(parts[0]), ["show","hide"].contains(parts[5]),
              let x = Int(parts[1]), let y = Int(parts[2]), let r = Int(parts[3]),
              (1...6).contains(x), (1...6).contains(y), (1...6).contains(r),
              let density = Density(rawValue: parts[4]) else { return nil }
        if parts.count == 7 {
            guard let saved = ChartPeriod.allCases.first(where: { $0.value == parts[6] }) else { return nil }
            period = saved
        }
        grid = parts[0] == "grid"
        columns = x
        listColumns = y
        rows = r
        self.density = density
        preview = parts[5] == "show"
    }
}

public extension Array where Element == HomeShelf {
    /// Retain unrecognized sections at their previous offsets for a newer client.
    func preservingUnknown(_ previous: [String]) -> [String] {
        var next = map(\.rawValue)
        for (index, key) in previous.enumerated() where !key.isEmpty && HomeShelf(rawValue: key) == nil {
            next.insert(key, at: Swift.min(index, next.count))
        }
        return next
    }
}

public extension HomeShelf {
    /// The standard smart shelf has separate allowances for device and DN lists.
    func standardPreview(_ rows: [Pick]) -> [Pick] {
        guard self == .smart else { return Array(rows.prefix(ShelfDisplay.standard)) }
        let local = rows.filter { $0.pin.kind == .localSmart }.prefix(ShelfDisplay.standard)
        let account = rows.filter { $0.pin.kind == .smart }.prefix(ShelfDisplay.standard)
        return Array(local) + Array(account)
    }
}
