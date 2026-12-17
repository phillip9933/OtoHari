import Foundation

public enum LibraryRelease: String, CaseIterable, Sendable {
    case all = "All releases", albums = "Albums", eps = "EPs", singles = "Singles"
    case compilations = "Compilations", other = "Other", unknown = "Unknown"
}

/// Keep one snapshot of the artist's metadata while walking the local album cursor.
public struct OwnedReleases: Sendable {
    let artist: String
    public let partial: Bool
    private let types: [UUID: LibraryRelease]

    init(artist: String, data: Row) {
        self.artist = artist
        let rows = data["items"] as? [Row]
        partial = data["complete"] as? Bool != true || rows == nil
        var types = [UUID: LibraryRelease]()
        for row in rows ?? [] {
            guard let id = UUID(uuidString: row.text("id")) else { continue }
            let tags = (row["secondary_types"] as? [String] ?? []).map {
                $0.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            }.filter { !$0.isEmpty }
            if tags.contains("compilation") { types[id] = .compilations }
            else if !tags.isEmpty { types[id] = .other }
            else {
                switch row.text("primary_type").trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
                case "": types[id] = .unknown
                case "album": types[id] = .albums
                case "ep": types[id] = .eps
                case "single": types[id] = .singles
                default: types[id] = .other
                }
            }
        }
        self.types = types
    }

    func type(_ row: Row) -> LibraryRelease {
        if row["is_compilation"] as? Bool == true { return .compilations }
        return UUID(uuidString: row.text("release_group_mbid")).flatMap { types[$0] } ?? .unknown
    }
}

extension DroppedNeedle.LibrarySession {
    func filteredAlbums(_ pin: Pin, type: LibraryRelease, cursor: String?, previous: OwnedReleases?) async throws -> BrowsePage {
        guard validID(pin.key) else { throw DNError.invalidResponse }
        let path = "library/artists/" + pin.key + "/albums"
        let metadata: OwnedReleases
        if let previous, cursor != nil, previous.artist == pin.key { metadata = previous }
        else {
            var artist = pin.radioID.flatMap { UUID(uuidString: $0) }
            if artist == nil {
                let summary = try await optionalInfo("library/artists/" + pin.key)
                if summary.text("id") == pin.key { artist = UUID(uuidString: summary.text("artist_mbid")) }
            }
            var data: Row = [:]
            if let artist { data = try await optionalInfo("artists/" + artist.uuidString.lowercased() + "/owned-releases") }
            metadata = OwnedReleases(artist: pin.key, data: data)
        }
        var seen = Set<String>()
        if let cursor { seen.insert(cursor) }
        var after = cursor
        // Skip sparse pages without launching an unbounded scan on a TV.
        for index in 0..<10 {
            try Task.checkCancellation()
            var query = [URLQueryItem(name: "limit", value: "40")]
            if let after { query.append(.init(name: "after", value: after)) }
            let data = try await read(path, query: query)
            let page = try BrowseSource(.albums).collections(data, cursor: after)
            guard let rows = data["items"] as? [Row], rows.count == page.picks.count else { throw DNError.invalidResponse }
            var ids = Set<String>()
            let matches = zip(page.picks, rows).compactMap { pick, row in
                metadata.type(row) == type && ids.insert(pick.pin.id).inserted ? pick : nil
            }
            if let next = page.next, !seen.insert(next).inserted { throw DNError.invalidResponse }
            if !matches.isEmpty || page.next == nil || index == 9 {
                return BrowsePage(picks: matches, next: page.next, owned: metadata)
            }
            after = page.next
        }
        throw DNError.invalidResponse
    }
}
