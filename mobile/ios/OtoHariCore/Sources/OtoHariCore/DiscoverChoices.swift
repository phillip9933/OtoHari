import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

// Special-purpose MusicBrainz identities cannot be Discover seeds.
private let placeholders: Set<String> = [
    "89ad4ac3-39f7-470e-963a-56509c546377", "125ec42a-7229-4250-afc5-e057484327fe",
    "f731ccc4-e22a-43af-a747-64213329e088", "9be7f096-97ec-4615-8957-8d40b5dcbc41",
    "eec63d3c-3b81-4ad4-b1e4-7c147d4d2b61", "33cf029c-63b0-41a0-9855-be2a3665fb3b",
    "314e1c25-dde7-4e4d-b2f4-0a7b9f7c56dc"
]

public extension CatalogArtist {
    var canLove: Bool { !placeholders.contains(id) }
}

public struct LovedArtist: Identifiable, Equatable, Sendable {
    public let id, name: String
    private let statedAt: Int

    fileprivate init(_ row: Row) throws {
        let name = row.text("artist_name").trimmingCharacters(in: .whitespacesAndNewlines)
        guard let artist = UUID(uuidString: row.text("artist_mbid")), !name.isEmpty,
              let stamp = requestCount(row["stated_at"]) else { throw DNError.invalidResponse }
        id = artist.uuidString.lowercased()
        self.name = name
        statedAt = stamp
    }
}

public struct LovedArtists: Sendable {
    public let items: [LovedArtist]
    public let limit: Int
    public var full: Bool { items.count >= limit }
    public subscript(id: String) -> LovedArtist? { items.first { $0.id == id } }
}

public struct DiscoverChoice: Sendable {
    public let key, section, title, subtitle: String
    public let tile: String?
    fileprivate enum Action: Sendable {
        case loved(LovedArtist), answer(DiscoverAnswer), tuning([Tuning])
    }
    fileprivate let change: Action
    public var editable: Bool {
        switch change {
        case .loved: return true
        case .answer(let answer): return answer.label != nil
        case .tuning(let statement):
            guard let row = statement.first else { return false }
            return row.grouped || row.individual || row.source
        }
    }
    public var action: String {
        if case .loved = change { return "Remove" }
        return "Undo"
    }
    public var explanation: String {
        switch change {
        case .loved: return "Remove this artist from Artists you love? Follows and downloads stay unchanged."
        case .tuning(let rows) where rows.first?.grouped == true: return "Undo this preference for all \(rows.count) artists in the group?"
        case .tuning(let rows) where rows.first?.source == true: return "Let this source influence Discover again?"
        default: return "Undo this preference on your DroppedNeedle account?"
        }
    }
}

public struct DiscoverChoices: Sendable {
    public let items: [DiscoverChoice]
    public let loved: LovedArtists?
    public let missing: [String]
    public var note: String { missing.isEmpty ? "" : "Unavailable · " + missing.joined(separator: " · ") }

    public func ordered(first: String?) -> [DiscoverChoice] {
        guard let first, let index = items.firstIndex(where: { $0.key == first }) else { return items }
        var result = items
        let row = result.remove(at: index)
        result.insert(row, at: 0)
        return result
    }
}

public extension DroppedNeedle.LibrarySession {
    func suggestLovedArtists(_ term: String) async throws -> CatalogMatches {
        let query = term.trimmingCharacters(in: .whitespacesAndNewlines)
        guard query.utf16.count >= 2 else { return CatalogMatches(items: [], incomplete: false, artists: []) }
        let data = try await read("search/suggest", query: [
            URLQueryItem(name: "q", value: query), URLQueryItem(name: "limit", value: "10")
        ])
        guard let rows = data["results"] as? [Row] else { throw DNError.invalidResponse }
        var seen = Set<String>()
        let artists = rows.compactMap(CatalogArtist.init(result:)).filter { $0.canLove && seen.insert($0.id).inserted }
        return CatalogMatches(items: [], incomplete: data.text("status") != "ok", artists: Array(artists.prefix(10)))
    }

    func lovedArtists() async throws -> LovedArtists {
        let data = try await read("discover/stated-artists")
        guard let limit = requestCount(data["limit"]), let rows = data["items"] as? [Row] else { throw DNError.invalidResponse }
        let items = try rows.map(LovedArtist.init)
        guard Set(items.map(\.id)).count == items.count else { throw DNError.invalidResponse }
        return LovedArtists(items: items, limit: limit)
    }

    func loveArtist(_ artist: CatalogArtist) async throws {
        guard artist.canLove else { throw DNError.invalidResponse }
        let current = try await lovedArtists()
        guard !current.full, current[artist.id] == nil else { throw AnswerChanged() }
        var call = request("discover/stated-artists/" + artist.id)
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["artist_name": artist.name.trimmingCharacters(in: .whitespacesAndNewlines)])
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              try LovedArtist(row).id == artist.id else { throw DNError.invalidResponse }
    }

    func removeLovedArtist(_ artist: LovedArtist) async throws {
        let current = try await lovedArtists()
        guard current[artist.id] == artist else { throw AnswerChanged() }
        var call = request("discover/stated-artists/" + artist.id)
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        guard try await client.fetch(call, 65536).status == 204 else { throw DNError.invalidResponse }
    }

    func discoverChoices(artistsOnly: Bool = false) async throws -> DiscoverChoices {
        if artistsOnly { return DiscoverChoices(items: [], loved: try await lovedArtists(), missing: []) }
        var missing = [String]()
        func part<T>(_ label: String, _ read: () async throws -> T) async throws -> T? {
            try Task.checkCancellation()
            do { return try await read() }
            catch DNError.signedOut { throw DNError.signedOut }
            catch is CancellationError { throw CancellationError() }
            catch { try Task.checkCancellation(); missing.append(label); return nil }
        }
        let artists = try await part("Artists you love", lovedArtists)
        let answers = try await part("Answers") { try await feedbackLedger(allowLegacy: true).items }
        let changes = try await part("Tuning", tunings)
        guard missing.count < 3 else { throw DNError.invalidResponse }
        var items = [DiscoverChoice]()
        for artist in artists?.items ?? [] {
            items.append(DiscoverChoice(key: "love:" + artist.id, section: "Artists you love", title: artist.name,
                                        subtitle: "", tile: "artist:" + artist.id, change: .loved(artist)))
        }
        for answer in answers ?? [] {
            let artist = answer.target == "artist"
            let id = answer.targetMbid.lowercased()
            let subtitle = [artist ? "" : answer.artistName, answer.label ?? "Managed in DroppedNeedle"]
                .filter { !$0.isEmpty }.joined(separator: " · ")
            let tile = UUID(uuidString: id) == nil ? nil : artist ? "artist:" + id : answer.target == "album" ? "group:" + id : nil
            items.append(DiscoverChoice(key: "answer:" + answer.target + ":" + id, section: "Your answers", title: answer.title,
                                        subtitle: subtitle, tile: tile, change: .answer(answer)))
        }
        for statement in (changes ?? []).statements() {
            guard let row = statement.first else { continue }
            let id = row.anchor ?? row.target
            let label = row.source ? "Excluded from Discover" : row.influence?.label ?? "Managed in DroppedNeedle"
            let subtitle = row.grouped ? "\(label) · Group of \(statement.count)" : label
            items.append(DiscoverChoice(key: "tune:" + id, section: "Your tuning", title: row.groupLabel ?? row.name,
                                        subtitle: subtitle, tile: row.grouped || row.individual ? "artist:" + id : nil,
                                        change: .tuning(statement)))
        }
        return DiscoverChoices(items: items, loved: artists, missing: missing)
    }

    func undoChoice(_ item: DiscoverChoice) async throws {
        guard item.editable else { throw DNError.denied }
        switch item.change {
        case .loved(let artist): try await removeLovedArtist(artist)
        case .answer(let answer): try await undoAnswer(answer)
        case .tuning(let rows): try await undoStatement(rows)
        }
    }
}
