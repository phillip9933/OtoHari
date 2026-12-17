import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct PickReason: Sendable {
    public let text: String
    public let seeds: [TasteArtist]
}

public struct TasteArtist: Sendable {
    public let id, name: String
    public let plays, imported: Int64?

    public var listeningSummary: String {
        var parts = [String]()
        if let plays, plays >= 0 { parts.append(plays == 1 ? "1 play" : "\(plays) plays") }
        if let imported, imported > 0 { parts.append("\(imported) imported") }
        return parts.joined(separator: " · ")
    }

    init?(_ row: Row) {
        let name = row.text("name").trimmingCharacters(in: .whitespacesAndNewlines)
        guard let uuid = UUID(uuidString: row.text("artist_mbid")), !name.isEmpty else { return nil }
        self.id = uuid.uuidString.lowercased()
        self.name = name
        self.plays = row["plays"] as? Int64
        self.imported = row["imported_listens"] as? Int64
    }
}

public struct TasteGroup: Sendable {
    public let name: String
    public let share: Double
    public var shareLabel: String { String(Int((share * 100).rounded())) + "% of picks" }
    public let artists: [TasteArtist]
    fileprivate let number: Int?
    let anchor: String?
    fileprivate var members: Set<String> { Set(artists.map { $0.id }) }

    public func eligible(_ rows: [Tuning]) -> Set<String> {
        let ids = members
        guard let anchor, number != nil, ids.contains(anchor),
              !rows.contains(where: { $0.anchor == anchor || (ids.contains($0.target.lowercased()) && !$0.individual) })
        else { return [] }
        return ids.subtracting(rows.map { $0.target.lowercased() })
    }
}

public struct DiscoverTaste: Sendable {
    public let groups: [TasteGroup]
    public let updating: Bool

    public func ordered(first: String?) -> [TasteGroup] {
        guard let first, let index = groups.firstIndex(where: { ($0.anchor ?? $0.artists.first?.id) == first }),
              index > 0 else { return groups }
        var result = groups
        let selected = result.remove(at: index)
        result.insert(selected, at: 0)
        return result
    }
}

public enum Influence: String, CaseIterable, Sendable {
    case more = "more_from_seed", less = "less_from_seed", phase
    public var label: String {
        switch self {
        case .more: return "More like this"
        case .less: return "Less like this"
        case .phase: return "It was a phase"
        }
    }
}

public struct Tuning: Decodable, Equatable, Sendable {
    public let target, name: String
    public let groupLabel: String?
    private let kind: String
    private let createdAt: Int64
    private let groupAnchorMbid: String?
    public var influence: Influence? { Influence(rawValue: kind) }
    var anchor: String? { groupAnchorMbid?.lowercased() }
    public var grouped: Bool {
        guard let anchor else { return false }
        return UUID(uuidString: anchor) != nil && UUID(uuidString: target) != nil && influence != nil
    }
    public var source: Bool {
        groupAnchorMbid == nil && groupLabel == nil && target == "listenbrainz" && kind == "not_this_source"
    }
    public var individual: Bool {
        groupLabel == nil && groupAnchorMbid == nil && UUID(uuidString: target) != nil && influence != nil
    }
}

private struct TuningList: Decodable { let items: [Tuning] }

public extension DroppedNeedle.LibrarySession {
    func discoverTaste() async throws -> DiscoverTaste {
        let data = try await read("discover/taste")
        guard let rows = data["groups"] as? [Row], let updating = data["updating"] as? Bool else { throw DNError.invalidResponse }
        let groups = try rows.map { row -> TasteGroup in
            guard let share = row["share"] as? Double, (0...1).contains(share),
                  let artists = row["artists"] as? [Row], let name = row["anchor_name"] as? String else { throw DNError.invalidResponse }
            var seen = Set<String>()
            let members = artists.compactMap(TasteArtist.init).filter { seen.insert($0.id).inserted }
            let number = (row["group_no"] as? Int).flatMap { $0 >= 0 && artists.count == members.count ? $0 : nil }
            let anchor = UUID(uuidString: row.text("anchor_artist_mbid"))?.uuidString.lowercased()
            return TasteGroup(name: name, share: share, artists: members, number: number, anchor: anchor)
        }
        return DiscoverTaste(groups: groups, updating: updating)
    }

    func tunings() async throws -> [Tuning] {
        let reply = try await client.fetch(request("discover/tunings"), 8_388_608)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        return try reply.decode(TuningList.self).items
    }

    func tune(_ artist: TasteArtist, influence: Influence) async throws {
        guard UUID(uuidString: artist.id) != nil else { throw DNError.invalidResponse }
        if try await tunings().contains(where: { $0.target.lowercased() == artist.id }) { throw AnswerChanged() }
        var call = request("discover/tunings")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["kind": influence.rawValue, "target": artist.id])
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let saved: Tuning
        if let rows = try? reply.decode(TuningList.self).items {
            guard rows.count == 1 else { throw DNError.invalidResponse }
            saved = rows[0]
        } else { saved = try reply.decode(Tuning.self) }
        guard saved.individual, saved.target.lowercased() == artist.id, saved.influence == influence else { throw DNError.invalidResponse }
    }

    func undoTuning(_ row: Tuning) async throws {
        guard row.individual, let influence = row.influence else { throw DNError.invalidResponse }
        let matches = try await tunings().filter { $0.target.lowercased() == row.target.lowercased() }
        guard matches == [row] else { throw AnswerChanged() }
        var call = request("discover/tunings/" + influence.rawValue + "/" + row.target)
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        guard try await client.fetch(call, 65536).status == 204 else { throw DNError.invalidResponse }
    }
}

public extension Array where Element == Tuning {
    func statements() -> [[Tuning]] {
        func key(_ row: Tuning) -> String { (row.anchor ?? "") + ":" + (row.influence?.rawValue ?? "") }
        let groups = Dictionary(grouping: filter { $0.grouped }, by: key)
        var seen = Set<String>()
        return compactMap { row -> [Tuning]? in
            if !row.grouped { return [row] }
            guard seen.insert(key(row)).inserted else { return nil }
            return groups[key(row)]?.sorted { $0.target < $1.target }
        }
    }
}

public extension DroppedNeedle.LibrarySession {
    func tune(_ group: TasteGroup, influence: Influence, before: [Tuning]) async throws {
        let eligible = group.eligible(before)
        guard !eligible.isEmpty, let number = group.number else { throw DNError.invalidResponse }
        let snapshot = try await discoverTaste()
        let latest = snapshot.groups.filter { $0.number == number }
        guard !snapshot.updating, latest.count == 1, let current = latest.first,
              current.anchor == group.anchor, current.members == group.members,
              current.eligible(try await tunings()) == eligible else { throw AnswerChanged() }
        try Task.checkCancellation()
        let reply = try await feedback("discover/tunings", ["kind": influence.rawValue, "group_no": number], limit: 8_388_608)
        let saved = try reply.decode(TuningList.self).items
        guard saved.count == eligible.count, Set(saved.map { $0.target.lowercased() }) == eligible,
              saved.allSatisfy({ $0.influence == influence && $0.anchor == group.anchor }) else { throw DNError.invalidResponse }
    }

    func undoStatement(_ statement: [Tuning]) async throws {
        guard let row = statement.first else { throw DNError.invalidResponse }
        if row.individual && statement.count == 1 { return try await undoTuning(row) }
        guard row.grouped || row.source else { throw DNError.invalidResponse }
        let matches = try await tunings().statements().filter { $0.contains { $0.target == row.target } }
        guard matches == [statement] else { throw AnswerChanged() }
        let kind = row.influence?.rawValue ?? "not_this_source"
        let query: [URLQueryItem] = row.grouped ? [.init(name: "group", value: "true")] : []
        var call = request("discover/tunings/" + kind + "/" + row.target, query: query)
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        guard try await client.fetch(call, 65536).status == 204 else { throw DNError.invalidResponse }
    }

    func excludeListenBrainz() async throws {
        guard try await !tunings().contains(where: { $0.target == "listenbrainz" }) else { throw AnswerChanged() }
        try Task.checkCancellation()
        let reply = try await feedback("discover/tunings", ["kind": "not_this_source", "target": "listenbrainz"])
        if let rows = try? reply.decode(TuningList.self).items {
            guard rows.count == 1, rows[0].source else { throw DNError.invalidResponse }
        } else if try !reply.decode(Tuning.self).source { throw DNError.invalidResponse }
    }
}
