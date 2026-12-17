/// Distinct from Library shelf previews. A page has no row limit or heading-only mode.
public struct LibraryPages: Equatable, Sendable {
    public static let categories: [LibraryBlock] = [.playlists, .artists, .albums, .tracks, .genres, .favorites]
    private var values = [LibraryBlock: ShelfDisplay]()

    public init() {}

    /// Use a readable fallback without changing saved Library or Search preferences.
    public func searchDisplay(for destination: Destination, saved: ShelfDisplay?, largeText: Bool) -> ShelfDisplay {
        if let saved { return saved }
        guard let page = Self.categories.first(where: { $0.destination == destination }) else {
            return ShelfDisplay(suggested: "search")
        }
        var inherited = self[page]
        if largeText {
            inherited.grid = false
            inherited.density = .normal
        }
        return inherited
    }

    public subscript(_ page: LibraryBlock) -> ShelfDisplay {
        get { values[page] ?? Self.normalized(page, nil) }
        set {
            guard Self.categories.contains(page) else { return }
            let value = Self.normalized(page, newValue)
            values[page] = value == Self.normalized(page, nil) ? nil : value
        }
    }

    private static func normalized(_ page: LibraryBlock, _ saved: ShelfDisplay?) -> ShelfDisplay {
        var result = ShelfDisplay(suggested: page.displayKey)
        result.grid = true
        let defaultColumns = page == .albums || page == .artists ? 3 : 2
        result.resize(page == .genres ? 1 : saved?.columns ?? defaultColumns)
        result.grid = page != .genres && (saved?.grid ?? (page != .tracks && page != .favorites))
        result.density = saved?.density == .compact ? .compact : .normal
        return result
    }
}
