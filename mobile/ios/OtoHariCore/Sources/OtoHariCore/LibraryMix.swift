import Foundation

public enum MixMode: String, CaseIterable, Codable, Sendable { case artists = "Artists", albums = "Albums" }
private let various = "89ad4ac3-39f7-470e-963a-56509c546377"

public struct MixSeed: Identifiable, Equatable, Codable, Sendable {
    public let id, title, artist, artistId: String
    func valid(_ mode: MixMode) -> Bool {
        guard UUID(uuidString: id) != nil, !title.isEmpty else { return false }
        if mode == .artists { return id == artistId && id.lowercased() != various }
        return artistId.isEmpty || UUID(uuidString: artistId) != nil
    }
}

public struct MixResults: Sendable {
    public let seeds: [MixSeed]
    public let next: String?
    public init(seeds: [MixSeed], next: String?) { self.seeds = seeds; self.next = next }
}

public struct LibraryMix: Codable, Identifiable, Sendable, Equatable {
    public let id: UUID
    public let title: String
    public let mode: MixMode
    public let seeds: [MixSeed]
    var lastPlan: [String]?
    public func downloaded(from lookup: (String) -> Track?) -> [Track] {
        (lastPlan ?? []).compactMap(lookup)
    }
    public var pin: Pin { Pin(.customMix, id.uuidString, title, "Mix · On this device") }
    public var valid: Bool {
        (lastPlan?.count ?? 0) <= 25 && Set(lastPlan ?? []).count == (lastPlan?.count ?? 0) &&
            !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && title.utf16.count <= 120 &&
            (1...8).contains(seeds.count) && seeds.allSatisfy { $0.valid(mode) } &&
            Set(seeds.map { $0.id.lowercased() }).count == seeds.count
    }

    public init(id: UUID = UUID(), title: String, mode: MixMode, seeds: [MixSeed]) {
        self.id = id
        self.title = title
        self.mode = mode
        self.seeds = seeds
    }
}

public extension DroppedNeedle.LibrarySession {
    func mixSeeds(_ mode: MixMode, query: String, after: String? = nil) async throws -> MixResults {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty else { throw DNError.invalidResponse }
        var params = [URLQueryItem(name: "q", value: term), URLQueryItem(name: "limit", value: "40")]
        if let after { params.append(URLQueryItem(name: "after", value: after)) }
        let data = try await read(mode == .artists ? "library/artists" : "library/albums", query: params)
        let next = data["next"] as? String
        guard let rows = data["items"] as? [Row], rows.count <= 40,
              next.map({ (1...8192).contains($0.count) && $0 != after }) ?? true else { throw DNError.invalidResponse }
        var seen = Set<String>()
        let seeds = rows.compactMap { row -> MixSeed? in
            let artist = UUID(uuidString: row.text("artist_mbid"))?.uuidString.lowercased() ?? ""
            let id = mode == .artists ? artist : row.text("release_group_mbid").lowercased()
            let title = row.text(mode == .artists ? "name" : "title").trimmingCharacters(in: .whitespacesAndNewlines)
            let seed = MixSeed(id: id, title: title, artist: mode == .artists ? title : row.text("artist_name"), artistId: artist)
            return seed.valid(mode) && seen.insert(id).inserted ? seed : nil
        }
        return MixResults(seeds: seeds, next: next)
    }

    func buildMix(_ mix: LibraryMix) async throws -> [Track] {
        guard mix.valid else { throw DNError.invalidResponse }
        let items = mix.seeds.map { seed -> Row in
            var item: Row = ["artist_mbid": seed.artistId, "artist_name": seed.artist]
            if mix.mode == .albums {
                item["album_mbid"] = seed.id
                item["album_name"] = seed.title
            }
            return item
        }
        return try await planRadio(["seed_type": "items", "items": items])
    }
}
