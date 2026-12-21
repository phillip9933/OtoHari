import Foundation

public enum SectionKind: String, CaseIterable, Codable, Sendable {
    case songs = "Songs", albums = "Albums", artists = "Artists"
}

public enum SectionOrder: String, CaseIterable, Codable, Sendable {
    case name, added = "date_added", artist, year, albums = "album_count"
    public var label: String {
        switch self {
        case .added: return "Date added"
        case .albums: return "Album count"
        case .year: return "Release year"
        default: return rawValue.capitalized
        }
    }
    public func supports(_ kind: SectionKind) -> Bool {
        switch kind {
        case .artists: return self == .name || self == .added || self == .albums
        case .albums: return self != .albums
        case .songs: return self == .name // Songs use the sort in TrackFilter.
        }
    }
}

// A slot counts preceding built-in sections. Hiding one screen never changes the other.
public struct SectionSlot: Equatable, Codable, Sendable {
    public var after = 0
    var boardIndex: Int?
    private var encoded: String?
    public init() {}
    public var display: ShelfDisplay? {
        get { encoded.flatMap(ShelfDisplay.init) }
        set { encoded = newValue?.encoded }
    }
    var valid: Bool { (0...128).contains(after) && (0...191).contains(boardIndex ?? 0) && (encoded == nil || display != nil) }
    public func style(_ kind: SectionKind, tv: Bool) -> ShelfDisplay {
        if let display { return display }
        var value = ShelfDisplay(suggested: kind == .songs ? "library.tracks" : "library.albums")
        if tv { value.grid = true; value.resize(5); value.setRows(1) }
        return value
    }
}

// Tied placements can have independent order on each board. Existing unranked rows keep their order.
public extension Array where Element == FilteredSection {
    /// Include filters sharing a position in their saved order.
    func sectionKeys(_ builtins: [String], home: Bool) -> [String] {
        var keys = builtins
        for row in onBoard(home).reversed() {
            if let slot = row.slot(home) {
                keys.insert(row.key, at: Swift.min(slot.after, builtins.count))
            }
        }
        return keys
    }

    /// Encode the edited list back into slots. Never reorder the shared
    /// definitions or change a placement or display on the other board.
    func inBoardOrder(_ keys: [String], home: Bool) -> [FilteredSection] {
        let active = onBoard(home)
        guard !active.isEmpty else { return self }
        var slots = [String: SectionSlot]()
        for row in active { slots[row.key] = row.slot(home) }
        var positions = [String: SectionSlot]()
        var after = 0
        for (index, key) in keys.enumerated() {
            guard var slot = slots[key] else { after += 1; continue }
            slot.after = after
            slot.boardIndex = index
            positions[key] = slot
        }
        return map { row in
            var result = row
            result.place(home, positions[row.key])
            return result
        }
    }

    func onBoard(_ home: Bool) -> [FilteredSection] {
        filter { $0.slot(home) != nil }.sorted { first, second in
            guard let a = first.slot(home), let b = second.slot(home) else { return false }
            return a.after == b.after ? (a.boardIndex ?? -1) < (b.boardIndex ?? -1) : a.after < b.after
        }
    }
}

public struct FilteredSection: Identifiable, Equatable, Codable, Sendable {
    public let id: UUID
    public var name = ""
    public var kind = SectionKind.songs
    public var query = ""
    public var rules = SmartRules()
    public var favoritesOnly = false
    public var scope = ArtistScope.albums
    public var order = SectionOrder.name
    public var home: SectionSlot?
    public var library: SectionSlot? = SectionSlot()
    public var key: String { "filtered." + id.uuidString }
    public init() { id = UUID() }
    init(id: UUID) { self.id = id }
    public init?(fromSource source: BrowseSource) {
        self.init()
        guard source.canSaveSection else { return nil }
        switch source.destination {
        case .artists: kind = .artists
        case .albums: kind = .albums
        case .favorites, .tracks: kind = .songs
        default: return nil
        }
        query = source.query.trimmingCharacters(in: .whitespacesAndNewlines)
        rules = source.rules
        if let sort = source.collectionSort, let selected = SectionOrder(rawValue: sort.field.key) {
            order = selected
            rules.filter.descending = sort.descending
        }
        scope = source.artistScope
        favoritesOnly = source.destination == .favorites
    }
    public var valid: Bool {
        guard !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, name.utf16.count <= 100,
              name.rangeOfCharacter(from: .controlCharacters) == nil, query.utf16.count <= 150,
              query.rangeOfCharacter(from: .controlCharacters) == nil, order.supports(kind),
              home?.valid != false, library?.valid != false, rules.scope == nil, rules.limit == nil,
              rules.extras[.query] == nil, (0...5).contains(rules.filter.rating), rules.count == 0 || rules.valid else { return false }
        if kind == .songs { return !favoritesOnly || !rules.filter.favorites }
        guard !favoritesOnly, !rules.any, rules.groups.isEmpty, rules.filter.sort == .standard else { return false }
        if kind == .artists { return rules.extras.isEmpty && rules.filter.encoding == .any }
        return rules.extras.keys.allSatisfy { $0 == .formats || $0 == .without } &&
            (rules.extras.isEmpty || rules.filter.encoding == .any)
    }
    public func slot(_ onHome: Bool) -> SectionSlot? { onHome ? home : library }
    public mutating func place(_ onHome: Bool, _ slot: SectionSlot?) {
        if onHome { home = slot } else { library = slot }
    }
    public var destination: Destination {
        switch kind {
        case .artists: return .artists
        case .albums: return .albums
        case .songs: return favoritesOnly ? .favorites : .tracks
        }
    }
    public func source(onHome: Bool) -> BrowseSource {
        BrowseSource(destination, query: query, artistScope: scope, filter: rules.filter,
                     matchAny: rules.any, conditions: rules.extras, groups: rules.groups, section: self, returnHome: onHome)
    }

    func collectionParams(_ cursor: String?) throws -> [URLQueryItem] {
        guard valid, kind != .songs else { throw DNError.invalidResponse }
        var params = ["limit": "40", "sort": order.rawValue, "order": rules.filter.descending ? "desc" : "asc"]
        params["after"] = cursor
        let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !text.isEmpty { params["q"] = text }
        if kind == .artists { params["scope"] = scope.rawValue }
        if rules.filter.favorites { params["favorites"] = "true" }
        for pair in try rules.filter.parameters(ordered: false) { params[pair.name] = pair.value }
        for (key, value) in rules.extras {
            params["formats"] = value
            params["format_mode"] = key == .without ? "without" : "with"
        }
        return params.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
    }

    private struct Archive: Codable {
        let version: Int
        let sections: [FilteredSection]
        func checked() throws -> [FilteredSection] {
            guard version == 1, sections.count <= 64, Set(sections.map(\.id)).count == sections.count,
                  sections.allSatisfy(\.valid) else { throw DNError.invalidResponse }
            return sections
        }
    }
    public static func encode(_ list: [FilteredSection]) throws -> Data {
        let archive = Archive(version: 1, sections: list)
        _ = try archive.checked()
        return try JSONEncoder().encode(archive)
    }
    public static func decode(_ data: Data?) throws -> [FilteredSection] {
        guard let data else { return [] }
        return try JSONDecoder().decode(Archive.self, from: data).checked()
    }
}

// Keep grouped previews bounded. On selection, resolve the normal queue and
// recheck the ID before playback so a changed sort cannot play another song.
public struct FilterSample: Sendable {
    public let picks: [Pick]
    fileprivate let page: BrowsePage
    fileprivate let source: BrowseSource
    fileprivate let truncated: Bool

    public func playback(_ session: DroppedNeedle.LibrarySession, index: Int) async throws -> ([Track], Int, QueueContinuation?) {
        guard page.tracks.indices.contains(index) else { throw DNError.invalidResponse }
        let id = page.tracks[index].id
        let full = truncated ? try await session.resolveSmart(rules: source.playlistRules) : page.tracks
        guard let start = full.firstIndex(where: { $0.id == id }) else { throw PlaylistChanged() }
        return (full, start, source.continuation(page.next, extent: page.extent))
    }
}

public extension DroppedNeedle.LibrarySession {
    func filterSample(_ section: FilteredSection, onHome: Bool, tv: Bool) async throws -> FilterSample? {
        guard section.valid else { throw DNError.invalidResponse }
        guard let capacity = section.slot(onHome)?.style(section.kind, tv: tv).capacity, capacity > 0 else { return nil }
        let source = section.source(onHome: onHome)
        let advanced = source.filterable && source.rules.advanced
        let page: BrowsePage
        if advanced {
            var sample = source.playlistRules
            sample.limit = capacity + 1
            page = BrowsePage(TrackPage(items: try await resolveSmart(rules: sample), next: nil))
        } else { page = try await source.load(self, layout: HomeLayout()) }
        let rows = page.tracks.isEmpty ? Array(page.picks.prefix(capacity)) :
            page.tracks.prefix(capacity).map { Pick($0.pin, section.name) }
        return FilterSample(picks: rows, page: page, source: source, truncated: advanced && page.tracks.count > capacity)
    }
}
