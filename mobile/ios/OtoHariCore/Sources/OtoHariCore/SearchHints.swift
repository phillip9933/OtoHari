import Foundation

/// Store only the listener's query and its category. Never store catalog hits or links.
public struct SearchHint: Sendable, Identifiable {
    public let term: String
    public let destination: Destination
    public let scope: ArtistScope
    public var label: String { destination == .artists && scope != .all ? scope.title : destination.rawValue.capitalized }
    public var downloadCategory: LibraryBlock? { DownloadSearch.categories.first { $0.destination == destination } }
    public var id: String { destination.rawValue + "/" + scope.rawValue + "/" + DownloadSearch.fold(term) }

    public init?(_ input: String, _ destination: Destination, scope: ArtistScope = .all) {
        let clean = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard Destination.library.contains(destination), (2...256).contains(clean.utf16.count),
              clean.rangeOfCharacter(from: .controlCharacters) == nil, !SongLink.present(clean),
              !clean.contains("://"), !clean.uppercased().hasPrefix("OTOHARI1:") else { return nil }
        term = clean
        self.destination = destination
        self.scope = destination == .artists ? scope : .all
    }
}

public struct RecentSearches: Sendable {
    public private(set) var rows: [SearchHint] = []

    public mutating func add(_ hint: SearchHint) {
        rows.removeAll { $0.id == hint.id }
        rows.insert(hint, at: 0)
        if rows.count > 12 { rows.removeLast() }
    }

    public func showHints(_ source: BrowseSource, input: String) -> Bool {
        guard source.searchable, source.section == nil, Destination.library.contains(source.destination) else { return false }
        let term = input.trimmingCharacters(in: .whitespacesAndNewlines)
        if term.isEmpty { return source.destination == .all && !rows.isEmpty }
        guard term != source.query, SearchHint(term, source.destination) != nil else { return false }
        return [.all, .artists, .albums, .tracks].contains(source.destination) ||
            !matching(term, destination: source.destination, scope: source.artistScope).isEmpty
    }

    public func matching(_ input: String, destination: Destination, scope: ArtistScope) -> [SearchHint] {
        let term = DownloadSearch.fold(input.trimmingCharacters(in: .whitespacesAndNewlines))
        return rows.filter { (destination == .all || $0.destination == destination) &&
            (destination != .artists || $0.scope == scope) && (term.isEmpty || DownloadSearch.fold($0.term).contains(term)) }
    }

    public var encoded: Data? {
        try? JSONEncoder().encode(rows.map { [$0.term, $0.destination.rawValue, $0.scope.rawValue] })
    }

    public init(_ data: Data? = nil) {
        guard let data, data.count <= 24_000,
              let list = try? JSONSerialization.jsonObject(with: data) as? [Any] else { return }
        var seen = Set<String>()
        for entry in list.prefix(12) {
            guard let row = entry as? [String], row.count == 3, let destination = Destination(rawValue: row[1]),
                  let scope = ArtistScope(rawValue: row[2]), let hint = SearchHint(row[0], destination, scope: scope),
                  seen.insert(hint.id).inserted else { continue }
            rows.append(hint)
        }
    }
}

public extension DroppedNeedle.LibrarySession {
    // DN's suggest endpoint includes external providers. Typing only searches the library.
    func libraryHints(_ draft: SearchHint) async throws -> [SearchHint] {
        guard !offlineOnly, [.all, .artists, .albums, .tracks].contains(draft.destination) else { return [] }
        let page = try await librarySearch(draft.term, hints: true)
        let buckets: [(Destination, [String])] = [
            (.artists, page.picks.filter { $0.pin.kind == .artist }.map { $0.pin.title }),
            (.albums, page.picks.filter { $0.pin.kind == .album }.map { $0.pin.title }),
            (.tracks, page.tracks.map(\.title))
        ]
        var results = [SearchHint](), seen = Set<String>()
        for rank in 0..<5 {
            for (category, titles) in buckets where draft.destination == .all || category == draft.destination {
                guard rank < titles.count, let hint = SearchHint(titles[rank], category, scope: draft.scope),
                      seen.insert(hint.id).inserted else { continue }
                results.append(hint)
                if results.count == 5 { return results }
            }
        }
        return results
    }
}
