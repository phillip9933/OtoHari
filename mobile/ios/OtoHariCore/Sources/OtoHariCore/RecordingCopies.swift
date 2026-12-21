import Foundation

public struct RecordingCopies: Sendable {
    public let recording: UUID
    public let songs: [Track]
    public let ratings: [String: Int]
    public let sharing: Bool
    fileprivate let owner: UUID
}

public struct CopyWarning: Sendable {
    public let indexes: Set<Int>
    public let albums: [String]

    static func parse(_ rows: Row, count: Int, playlist: String, membership: Row = [:]) throws -> Self? {
        var indexes = Set<Int>(), albums = Set<String>()
        for (key, value) in membership {
            guard let index = Int(key), (0..<count).contains(index), String(index) == key,
                  let matches = value as? [String] else { throw DNError.invalidResponse }
            if matches.contains(playlist) { indexes.insert(index) }
        }
        for (key, value) in rows {
            guard let index = Int(key), (0..<count).contains(index), String(index) == key,
                  let copies = value as? [Row] else { throw DNError.invalidResponse }
            for copy in copies where copy.text("playlist_id") == playlist {
                indexes.insert(index)
                if !copy.text("album_title").isEmpty { albums.insert(copy.text("album_title")) }
            }
        }
        return indexes.isEmpty ? nil : Self(indexes: indexes, albums: albums.sorted())
    }
}

public extension DroppedNeedle.LibrarySession {
    func recordingCopies(_ track: Track) async throws -> RecordingCopies? {
        guard validID(track.id) else { throw DNError.invalidResponse }
        let reply = try await client.fetch(request("library/tracks/\(track.id)/copies"), 8_388_608)
        if [403, 404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200, let data = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let rows = data["copies"] as? [Row], rows.count <= 200,
              let sharing = data["sharing"] as? Bool else { throw DNError.invalidResponse }
        guard rows.count > 1, let recording = UUID(uuidString: data.text("recording_mbid")) else { return nil }
        let songs = try rows.enumerated().map { index, row -> Track in
            let item = row.row("track")
            guard row["this_copy"] as? Bool == (index == 0), let id = item.local("id"),
                  let album = item.local("album_id") else { throw DNError.invalidResponse }
            return Track(id: id, title: item.text("title"), artistName: item.text("artist_name"),
                         albumId: album, albumTitle: item.text("album_title"), year: item.releaseYear, format: item.sourceFormat)
        }
        guard songs.first?.id == track.id, Set(songs.map(\.id)).count == songs.count else { throw DNError.invalidResponse }
        return RecordingCopies(recording: recording, songs: songs, ratings: try await ratings(songs),
                               sharing: sharing, owner: sessionScope)
    }

    func rateCopies(_ review: RecordingCopies, stars: Int) async throws {
        guard review.owner == sessionScope, !review.sharing, (0...5).contains(stars),
              let track = review.songs.first, let current = try await recordingCopies(track), !current.sharing,
              review.recording == current.recording, review.ratings == current.ratings else { throw RequestChanged() }
        let reply = try await feedback("ratings", ["rating": stars, "include_recording_copies": true], for: track.id)
        guard let row = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              row.text("kind") == "track", requestCount(row["rating"]) == stars,
              let ids = row["recording_copy_ids"] as? [String], Set(ids) == Set(review.ratings.keys) else { throw RequestChanged() }
    }

    func otherCopies(_ playlist: String, songs: [Track], recording: CatalogRecording?) async throws -> CopyWarning? {
        guard libraryAccess != nil else { return nil }
        if let recording, recording.owner != sessionScope || !songs.isEmpty { throw DNError.denied }
        let inputs = try recording.map { [$0.playlistInput] } ?? songs.map { try $0.playlistInput() }
        var indexes = Set<Int>(), albums = Set<String>()
        for offset in stride(from: 0, to: inputs.count, by: 100) {
            let tracks = inputs[offset...].prefix(100).map { input -> Row in
                var row = input.filter { ["track_name", "artist_name", "album_name", "recording_mbid"].contains($0.key) }
                row["local_track_id"] = input["track_source_id"]
                return row
            }
            let reply = try await feedback("playlists/check-tracks", ["tracks": tracks], limit: 8_388_608)
            guard let row = try JSONSerialization.jsonObject(with: reply.data) as? Row,
                  let membership = row["membership"] as? Row,
                  row["other_copies"] == nil || row["other_copies"] is Row else { throw DNError.invalidResponse }
            if let warning = try CopyWarning.parse(row.row("other_copies"), count: tracks.count,
                                                   playlist: playlist, membership: membership) {
                indexes.formUnion(warning.indexes.map { offset + $0 })
                albums.formUnion(warning.albums)
            }
        }
        return indexes.isEmpty ? nil : CopyWarning(indexes: indexes, albums: albums.sorted())
    }
}

public struct SharingReview: Sendable, Equatable {
    public let enabled: Bool
    public let conflicts: Int
    fileprivate let owner: UUID
}

public extension DroppedNeedle.LibrarySession {
    func reviewSharing() async throws -> SharingReview {
        guard libraryAccess != nil else { throw DNError.denied }
        struct Flag: Decodable { let enabled: Bool }
        let reply = try await client.fetch(request("me/rating-sharing"), 65536)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let enabled = try reply.decode(Flag.self).enabled
        var conflicts = 0
        if !enabled {
            guard let count = requestCount(try await read("me/rating-sharing/conflicts")["conflicts"])
            else { throw DNError.invalidResponse }
            conflicts = count
        }
        return SharingReview(enabled: enabled, conflicts: conflicts, owner: sessionScope)
    }

    func changeSharing(_ before: SharingReview) async throws -> Bool {
        guard before.owner == sessionScope, try await reviewSharing() == before else { throw RequestChanged() }
        var call = request("me/rating-sharing")
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["enabled": !before.enabled])
        let reply = try await client.fetch(call, 65536)
        guard reply.status == 200, try JSONDecoder().decode([String:Bool].self, from: reply.data)["enabled"] == !before.enabled
        else { throw RequestChanged() }
        return !before.enabled
    }
}
