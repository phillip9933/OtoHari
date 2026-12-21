import Foundation

public struct AlbumProfile: Sendable {
    public let artist: Pin?
    public let stats: String
    public let group: String?
    public let radio: Pin?
    public let copyLabel: String
    public let release: String?
    public internal(set) var trackCount: Int? = nil
}

public struct AlbumNotes: Sendable {
    public let summary: String
    public let tags: [String]
}

public enum Flame: Sendable { case standout, widelyPlayed }

public extension Track {
    var genre: String? { seed?.genre }
}

public extension DroppedNeedle.LibrarySession {
    func albumProfile(_ pin: Pin) async throws -> AlbumProfile {
        guard pin.kind == .album, validID(pin.key) else { throw DNError.invalidResponse }
        let row = try await read("library/albums/" + pin.key)
        guard row.text("id") == pin.key else { throw DNError.invalidResponse }
        let seed = RadioSeed(row)
        var artist: Pin?
        let name = row.text("artist_name").trimmingCharacters(in: .whitespacesAndNewlines)
        if let id = row.local("artist_id"), !name.isEmpty { artist = Pin(.artist, id, name, radioID: seed?.artist) }
        var stats = [String]()
        if let year = row["year"] as? Int, (1...9999).contains(year) { stats.append(String(year)) }
        if let count = row["track_count"] as? Int, count > 0 { stats.append(count == 1 ? "1 track" : "\(count) tracks") }
        if let seconds = row["total_duration_seconds"] as? Double, (60...604800).contains(seconds) {
            stats.append("\(Int(seconds / 60)) min")
        }
        let label = row.text("edition_label")
        if !label.isEmpty { stats.append(label) }
        let radio = Pin(.album, pin.key, pin.title, radioID: seed?.album).libraryRadio
        return AlbumProfile(artist: artist, stats: stats.joined(separator: " · "), group: seed?.album, radio: radio,
                            copyLabel: row.copyLabel, release: UUID(uuidString: row.text("release_mbid"))?.uuidString.lowercased(),
                            trackCount: row["track_count"] as? Int)
    }

    func albumNotes(_ group: String) async throws -> AlbumNotes {
        guard UUID(uuidString: group) != nil else { throw DNError.invalidResponse }
        var reply = try await client.fetch(request("albums/" + group + "/about"), 1_048_576)
        if reply.status == 404 {
            reply = try await client.fetch(request("albums/" + group + "/lastfm"), 1_048_576)
        }
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row else {
            throw DNError.invalidResponse
        }
        var seen = Set<String>()
        let tags = (row["tags"] as? [Any] ?? []).compactMap { item -> String? in
            let text = (item as? String ?? (item as? Row)?.text("name") ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return !text.isEmpty && seen.insert(text.lowercased()).inserted ? text : nil
        }
        return AlbumNotes(summary: row.text("summary").trimmingCharacters(in: .whitespacesAndNewlines), tags: tags)
    }

    func albumFlames(_ tracks: [Track]) async throws -> [String: Flame] {
        let tiers = try await recordingFlames(tracks.compactMap { $0.seed?.recording })
        var result = [String: Flame]()
        for track in tracks {
            if let id = track.seed?.recording { result[track.id] = tiers[id] }
        }
        return result
    }

    func editionFlames(_ songs: [EditionSong]) async throws -> [String: Flame] {
        try await recordingFlames(songs.compactMap(\.recording))
    }

    private func recordingFlames(_ recordings: [String]) async throws -> [String: Flame] {
        let ids = Set(recordings).sorted()
        guard (2...1000).contains(ids.count) else { return [:] }
        let mode = try await read("me/appearance").text("track_popularity_flames")
        guard mode == "all" || mode == "standouts" else { return [:] }
        let reply = try await feedback("albums/track-popularity", ["recording_mbids": ids], limit: 1_048_576)
        guard let data = try JSONSerialization.jsonObject(with: reply.data) as? Row else { throw DNError.invalidResponse }
        return popularity(ids, counts: data.row("recordings"), mode: mode)
    }
}

private struct Counts {
    let id: String
    let plays, listeners: Int
}

func popularity(_ ids: [String], counts: Row, mode: String) -> [String: Flame] {
    guard ids.count > 1, mode == "all" || mode == "standouts" else { return [:] }
    func count(_ value: Any?) -> Int? {
        guard let number = value as? NSNumber, String(cString: number.objCType) != "c",
              let result = number as? Int, (0...9007199254740991).contains(result) else { return nil }
        return result
    }
    let known = ids.compactMap { id -> Counts? in
        let row = counts.row(id)
        guard let plays = count(row["listens"]), let listeners = count(row["listeners"]) else { return nil }
        return Counts(id: id, plays: plays, listeners: listeners)
    }
    var result = [String: Flame]()
    let ranked = known.filter { $0.plays > 0 && $0.listeners >= 10 }.sorted {
        if $0.plays != $1.plays { return $0.plays > $1.plays }
        if $0.listeners != $1.listeners { return $0.listeners > $1.listeners }
        return $0.id < $1.id
    }
    for row in ranked.prefix(min(3, (ids.count + 3) / 4)) { result[row.id] = .standout }
    let values = known.map(\.listeners).filter { $0 > 0 }.sorted()
    if mode == "all" && values.count >= 3 {
        let threshold = max(10000, values[values.count / 2] + values[(values.count - 1) / 2])
        for row in known where row.listeners >= threshold { result[row.id] = .widelyPlayed }
    }
    return result
}
