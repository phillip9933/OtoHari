import Foundation
import CoreFoundation

/// Import only exact matches for the shipping filter vocabulary. Never drop a predicate
/// and silently widen the results. Library placement requires explicit selection.
struct SavedHomeFilters {
    private let definitions: [String: [Row]]
    private(set) var result: [FilteredSection]?
    private(set) var names = [String]()

    init(_ raw: [Any], current: [FilteredSection]?) {
        definitions = Dictionary(grouping: raw.compactMap { $0 as? Row }) { $0.text("id") }
        result = current
    }

    mutating func place(_ key: String, after: Int, boardIndex: Int, library: Bool = false, display: (SectionKind) -> ShelfDisplay) -> Bool {
        guard var list = result, let candidates = definitions[key], candidates.count == 1,
              var filter = Self.decode(key, candidates[0]) else { return false }
        var slot = SectionSlot()
        slot.after = after
        slot.boardIndex = boardIndex
        slot.display = display(filter.kind)
        if let index = list.firstIndex(where: { $0.id == filter.id }) {
            var existing = list[index]
            let prior = library ? existing.library : existing.home
            guard prior == nil || prior == slot else { return false }
            existing.home = nil
            existing.library = nil
            guard existing == filter else { return false }
            if library { list[index].library = slot } else { list[index].home = slot }
        } else {
            guard list.count < 64 else { return false }
            if library { filter.library = slot } else { filter.home = slot }
            list.append(filter)
        }
        result = list
        names.append(filter.name)
        return true
    }

    static func decode(_ key: String, _ row: Row) -> FilteredSection? {
        let allowed: Set<String> = ["kind", "id", "name", "query", "favorites", "sort", "rating",
                                    "ratingMode", "formats", "formatMode", "artistScope"]
        guard let id = UUID(uuidString: String(key.dropFirst("library-filter-".count))),
              allowed.isSuperset(of: row.keys),
              let kind = SectionKind.allCases.first(where: { $0.rawValue.lowercased() == row.text("kind") }) else { return nil }
        for field in ["query", "sort", "ratingMode", "formatMode", "artistScope"] where row[field] != nil {
            guard row[field] is String else { return nil }
        }
        let artists = kind == .artists
        let songs = kind == .songs
        let sort = row["sort"] as? String ?? (songs ? "title" : "name")
        let ratingMode = row["ratingMode"] as? String ?? "at_least"
        let formatMode = row["formatMode"] as? String ?? "with"
        guard ["at_least", "at_most"].contains(ratingMode), ["with", "without"].contains(formatMode),
              artists || row["artistScope"] == nil else { return nil }
        var filter = FilteredSection(id: id)
        filter.library = nil
        filter.name = row.text("name").trimmingCharacters(in: .whitespacesAndNewlines)
        filter.query = row.text("query").trimmingCharacters(in: .whitespacesAndNewlines)
        filter.kind = kind
        if artists {
            guard let scope = ArtistScope(rawValue: row["artistScope"] as? String ?? "all") else { return nil }
            filter.scope = scope
        }
        var base = TrackFilter()
        if let value = row["favorites"] {
            guard let n = value as? NSNumber, CFGetTypeID(n) == CFBooleanGetTypeID() else { return nil }
            base.favorites = n.boolValue
        }
        if let value = row["rating"] {
            guard let n = value as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
                  let rating = n as? Int, !artists || rating == 0 else { return nil }
            base.rating = rating
        }
        base.atMost = ratingMode == "at_most"
        base.descending = ["date_added", "year", "album_count"].contains(sort)
        if songs {
            guard let order = TrackSort(rawValue: sort), order != .standard, order != .plays else { return nil }
            base.sort = order
        } else {
            guard let order = SectionOrder(rawValue: sort) else { return nil }
            filter.order = order
        }
        filter.rules = SmartRules(filter: base)
        if let value = row["formats"] {
            guard let raw = value as? [String], !artists || raw.isEmpty else { return nil }
            var seen = Set<String>()
            for item in raw {
                guard !item.contains(","), !item.contains(where: \.isNewline),
                      SmartCondition.formats.valid(item) else { return nil }
            }
            let formats = raw.map { $0.lowercased() }.filter { seen.insert($0).inserted }
            if !formats.isEmpty {
                filter.rules.extras[formatMode == "without" ? .without : .formats] = formats.joined(separator: ",")
            }
        }
        return filter.valid ? filter : nil
    }
}
