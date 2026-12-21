import Foundation

public struct RadioSeed: Codable, Equatable, Sendable {
    let artist, recording, genre: String?
    package let album: String?

    init?(_ row: Row, mixAlbum: Row? = nil) {
        func mbid(_ key: String, in source: Row? = nil) -> String? {
            let value = (source ?? row).text(key).lowercased()
            guard value.count == 36, UUID(uuidString: value)?.uuidString.lowercased() == value else { return nil }
            return value
        }
        artist = mbid("artist_mbid")
        album = mbid("release_group_mbid") ?? mbid("album_mbid")
            ?? mixAlbum.flatMap { mbid("musicbrainz_id", in: $0) }
        recording = mbid("recording_mbid")
        let value = row.text("genre").trimmingCharacters(in: .whitespacesAndNewlines)
        genre = (1...512).contains(value.utf16.count) && value.rangeOfCharacter(from: .controlCharacters) == nil ? value : nil
        if artist == nil && album == nil && recording == nil && genre == nil { return nil }
    }
}

func radioPlan(_ queue: [Track]) -> Row? {
    let items = queue.suffix(25).reversed().compactMap { song -> Row? in
        guard let artist = song.seed?.artist else { return nil }
        var item: Row = ["artist_mbid": artist, "artist_name": song.artistName, "album_name": song.albumTitle]
        item["album_mbid"] = song.seed?.album
        return item
    }
    if !items.isEmpty { return ["seed_type": "items", "items": items] }
    if let album = queue.last?.seed?.album { return ["seed_type": "album", "seed_id": album] }
    if let genre = queue.last?.seed?.genre { return ["seed_type": "genre", "seed_id": genre] }
    return nil
}

/// v3.0 reads recording IDs. Later planners use ordered station rows. Both ignore unknown fields.
func radioHistory(_ plan: Row, queue: [Track]) -> Row {
    var request = plan
    var seen = Set<String>()
    let recent = queue.suffix(500)
    request["station_tracks"] = recent.map { song -> Row in
        var row: Row = ["local_track_id": song.id, "track_name": song.title, "artist_name": song.artistName]
        row["artist_mbid"] = song.seed?.artist
        row["recording_mbid"] = song.seed?.recording
        return row
    }
    let recordings = recent.compactMap { $0.seed?.recording }.filter { seen.insert($0).inserted }
    if !recordings.isEmpty { request["exclude_recording_mbids"] = recordings }
    return request
}

/// Recheck both file and recording IDs as pages arrive or earlier suggestions are added.
public struct QueueSuggestions: Sendable {
    public let tracks: [Track]
    public init(_ tracks: [Track]) { self.tracks = tracks }
    public func available(in queue: [Track]) -> [Track] {
        // A cleared queue must not be repopulated by a late autoplay response.
        guard !queue.isEmpty else { return [] }
        return newSongs(in: queue)
    }

    func newSongs(in queue: [Track]) -> [Track] {
        var ids = Set(queue.map(\.id))
        var recordings = Set(queue.compactMap { $0.seed?.recording })
        return Array(tracks.filter { song in
            guard ids.insert(song.id).inserted else { return false }
            if let recording = song.seed?.recording { return recordings.insert(recording).inserted }
            return true
        }.prefix(25))
    }
}

extension DroppedNeedle.LibrarySession {
    public func autoplay(_ queue: [Track]) async throws -> [Track] {
        guard let last = queue.last else { return [] }
        var recent = Array(queue.suffix(25))
        if radioPlan(recent) == nil {
            let source = last.albumId.isEmpty ? last.artistId.map { Pin(.artist, $0, last.artistName) }
                : Pin(.album, last.albumId, last.albumTitle)
            let matches = try await tracks(favorites: false, source: source, term: last.title, limit: 100)
            guard let match = matches.items.first(where: { $0.id == last.id }) else { return [] }
            recent[recent.count - 1] = match
        }
        guard let plan = radioPlan(recent) else { return [] }
        try Task.checkCancellation()
        let history = Array(queue.suffix(500).dropLast()) + recent.suffix(1)
        let songs = try await planRadio(radioHistory(plan, queue: history))
        return QueueSuggestions(songs).available(in: queue + recent.suffix(1))
    }
}
