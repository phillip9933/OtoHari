import Foundation

/// Read each saved album once. Title search only finds candidates for older files.
public struct LibraryDetails: Sendable {
    public let tracks: [Track]
    private enum Query: Hashable { case album(String), title(String) }
    private let query: Query

    public static func batches(_ tracks: [Track]) -> [Self] {
        var seen = Set<String>()
        var order = [Query]()
        var groups = [Query: [Track]]()
        for song in tracks where seen.insert(song.id).inserted {
            let query: Query = song.albumId.isEmpty
                ? .title(String(song.title.trimmingCharacters(in: .whitespacesAndNewlines).prefix(96)))
                : .album(song.albumId)
            if groups[query] == nil { order.append(query) }
            groups[query, default: []].append(song)
        }
        return order.map { Self(tracks: groups[$0] ?? [], query: $0) }
    }

    public func resolve(_ session: DroppedNeedle.LibrarySession) async throws -> [String: Track] {
        try await resolve(session, history: false).tracks
    }

    public func played(_ session: DroppedNeedle.LibrarySession) async throws -> [String: Double] {
        let result = try await resolve(session, history: true)
        return result.times.filter { result.tracks[$0.key] != nil }
    }

    private func resolve(_ session: DroppedNeedle.LibrarySession, history: Bool) async throws
        -> (tracks: [String: Track], times: [String: Double]) {
        var times = [String: Double]()
        var source: Pin?
        var term = ""
        switch query {
        case .album(let id):
            guard validID(id) else { return ([:], [:]) }
            source = Pin(.album, id, "")
        case .title(let text):
            guard !text.isEmpty else { return ([:], [:]) }
            term = text
        }
        let saved = Dictionary(uniqueKeysWithValues: tracks.map { ($0.id, $0) })
        var matched = [String: Track]()
        var seen = Set<String>(), cursors = Set<String>()
        var cursor: String?
        for _ in 0..<(source == nil ? 5 : 100) {
            try Task.checkCancellation()
            let page = try await session.tracks(favorites: false, cursor: cursor, source: source, term: term, limit: 100,
                                                includePlayStats: history)
            if history && page.playStats == nil { throw HistoryUnavailable() }
            for row in page.items {
                guard let old = saved[row.id] else { continue }
                if !seen.insert(row.id).inserted || (!old.albumId.isEmpty && old.albumId != row.albumId) {
                    matched.removeValue(forKey: row.id)
                } else {
                    matched[row.id] = row.withFallback(old)
                    if history {
                        guard let stat = page.playStats?[row.id] else { throw HistoryUnavailable() }
                        if stat.playCount == 0, stat.lastPlayed == nil { continue }
                        guard stat.playCount > 0, let last = stat.lastPlayed, last.isFinite, last > 0
                        else { throw HistoryUnavailable() }
                        times[row.id] = last
                    }
                }
            }
            guard let next = page.next else { return (matched, times) }
            guard cursors.insert(next).inserted else { break }
            cursor = next
        }
        // A truncated result cannot establish uniqueness.
        if history { throw HistoryUnavailable() }
        return ([:], [:])
    }
}

public struct HistoryUnavailable: Error {}

private extension Track {
    func withFallback(_ old: Track) -> Track {
        let sameArtist = (artistName.isEmpty || artistName == old.artistName) &&
            (artistId == nil || old.artistId == nil || artistId == old.artistId)
        let sameCredit = (albumArtistName == nil || old.albumArtistName == nil || albumArtistName == old.albumArtistName) &&
            (albumArtistId == nil || old.albumArtistId == nil || albumArtistId == old.albumArtistId)
        var song = Track(id: id, title: title.isEmpty ? old.title : title,
                         artistName: artistName.isEmpty ? old.artistName : artistName, albumId: albumId,
                         albumTitle: albumTitle.isEmpty ? old.albumTitle : albumTitle)
        song.durationSeconds = durationSeconds ?? old.durationSeconds
        song.loudness = loudness.filling(old.loudness)
        song.trackNumber = trackNumber ?? old.trackNumber
        song.discNumber = discNumber ?? old.discNumber
        song.artistId = artistId ?? (sameArtist ? old.artistId : nil)
        song.dateAdded = dateAdded ?? old.dateAdded
        song.year = year ?? old.year
        song.format = format ?? old.format
        song.sourceAudio = sourceAudio ?? (format == nil || format == old.format ? old.sourceAudio : nil)
        song.coverTile = coverTile ?? old.coverTile
        song.albumArtistId = albumArtistId ?? (sameCredit ? old.albumArtistId : nil)
        song.albumArtistName = albumArtistName ?? (sameCredit ? old.albumArtistName : nil)
        var tags = Row()
        tags["artist_mbid"] = seed?.artist ?? (sameArtist ? old.seed?.artist : nil)
        tags["release_group_mbid"] = seed?.album ?? old.seed?.album
        tags["recording_mbid"] = seed?.recording ?? old.seed?.recording
        tags["genre"] = seed?.genre ?? old.seed?.genre
        song.seed = RadioSeed(tags)
        return song
    }
}
