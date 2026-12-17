import Foundation

/// A local edit snapshot. A shared code only includes display choices for visible sections.
public struct HomeSetup: Equatable, Sendable {
    public let order: HomeArrangement
    public let displays: [String: ShelfDisplay]
    public static let limit = 384
    public static let qrPrefix = "OTOHARIHOME1:"

    // Saved queries stay in the draft, never in the text or QR code.
    public let titles: [HomeShelf: String]
    public let filters: [FilteredSection]?
    public var summary: String {
        var labels = order.shelves.map { titles[$0] ?? $0.title }
        let slots = Dictionary(grouping: (filters ?? []).onBoard(true)) {
            min($0.home?.after ?? 0, order.shelves.count)
        }
        for index in slots.keys.sorted(by: >) {
            labels.insert(contentsOf: (slots[index] ?? []).map(\.name), at: index)
        }
        if order.recent { labels.append("Recently added tracks") }
        return labels.isEmpty ? "Pins only" : labels.joined(separator: " · ")
    }

    public init(order: HomeArrangement, displays: [String: ShelfDisplay], filters: [FilteredSection]? = [],
                titles: [HomeShelf: String] = [:]) {
        self.titles = titles
        self.filters = filters
        self.order = order
        self.displays = displays
    }

    private var keys: [String] {
        [ShelfDisplay.pins] + order.shelves.filter { $0.shortcut == nil }.map(\.rawValue)
            + (order.recent ? [ShelfDisplay.recent] : [])
    }

    private var orderDigits: [Int] {
        order.code.compactMap { HomeArrangement.alphabet.firstIndex(of: $0) }
    }

    public var code: String {
        var digits = [1]
        for key in keys {
            if let style = displays[key] {
                let n = Self.pack(style)
                digits += [1 + n / 961, n / 31 % 31, n % 31]
            } else {
                digits.append(0)
            }
        }
        digits.append(HomeArrangement.checkDigit(orderDigits + digits))
        var result = order.code + "."
        for (index, digit) in digits.enumerated() {
            if index > 0 && index % 4 == 0 { result.append("-") }
            result.append(HomeArrangement.alphabet[digit])
        }
        return result
    }

    /// An order-only code retains all display choices. Styled codes replace only the visible settings.
    public func preview(_ input: String) -> HomeSetup? {
        guard input.utf8.count <= Self.limit, input.utf8.allSatisfy({ $0 < 128 }) else { return nil }
        let parts = input.components(separatedBy: ".")
        guard parts.count <= 2, let next = HomeArrangement(code: parts[0]) else { return nil }
        let proposed = HomeSetup(order: next, displays: displays, filters: filters, titles: titles)
        guard parts.count > 1 else { return proposed }
        let values = parts[1].uppercased().filter { $0 != "-" && $0 != " " }
            .map { HomeArrangement.alphabet.firstIndex(of: $0) ?? -1 }
        guard values.count >= 3, values.first == 1, !values.contains(-1),
              HomeArrangement.checkDigit(proposed.orderDigits + values.dropLast()) == values.last else { return nil }
        var payload = values.dropFirst().dropLast().makeIterator()
        var updated = displays
        for key in proposed.keys {
            guard let tag = payload.next() else { return nil }
            if tag == 0 { updated[key] = nil }
            else {
                guard let a = payload.next(), let b = payload.next(),
                      let style = Self.unpack((tag - 1) * 961 + a * 31 + b) else { return nil }
                updated[key] = style
            }
        }
        guard payload.next() == nil else { return nil }
        return HomeSetup(order: next, displays: updated, filters: filters, titles: titles)
    }

    // Fixed wire order shared with Kotlin. Three base-31 digits hold all 10,368 combinations.
    private static let densities: [ShelfDisplay.Density] = [.compact, .normal, .spacious]
    private static let periods: [ChartPeriod] = [.week, .month, .year, .all]
    static func pack(_ style: ShelfDisplay) -> Int {
        let size = (style.columns - 1) * 36 + (style.listColumns - 1) * 6 + style.rows - 1
        let options = (style.grid ? 2 : 0) + (style.preview ? 1 : 0)
        let base = size * 3 + densities.firstIndex(of: style.density)!
        return (base * 4 + options) * 4 + periods.firstIndex(of: style.period)!
    }
    static func unpack(_ n: Int) -> ShelfDisplay? {
        guard (0..<10368).contains(n) else { return nil }
        let size = n / 48
        return ShelfDisplay(grid: n & 8 != 0, columns: size / 36 + 1, listColumns: size / 6 % 6 + 1,
                            rows: size % 6 + 1, density: densities[n / 16 % 3], preview: n & 4 != 0, period: periods[n % 4])
    }
}
