import Foundation
import CoreFoundation

extension DroppedNeedle.LibrarySession {
    /// Keep DN ranking within each bucket. A remote result cannot be played or pinned as a local ID.
    func librarySearch(_ term: String, hints: Bool = false) async throws -> BrowsePage {
        guard !term.isEmpty, !SongLink.present(term) else { return BrowsePage() }
        let result = try await read("search", query: [
            .init(name: "q", value: term), .init(name: "scope", value: "library"),
            .init(name: "buckets", value: "artists,albums,tracks"), .init(name: "limit_artists", value: hints ? "5" : "24"),
            .init(name: "limit_albums", value: hints ? "5" : "40"), .init(name: "limit_tracks", value: hints ? "5" : "24")
        ])
        return try libraryMatches(result)
    }

    func libraryMatches(_ result: Row) throws -> BrowsePage {
        func matches(_ kind: String, limit: Int) throws -> [Row] {
            guard let rows = result[kind + "s"] as? [Row] else { throw DNError.invalidResponse }
            var seen = Set<String>()
            return Array(rows.filter { row in
                guard let local = row["in_library"] as? NSNumber, CFGetTypeID(local) == CFBooleanGetTypeID(), local.boolValue, row.text("kind") == kind,
                      !row.text("title").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                      let id = row.local("id"), !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return false }
                return seen.insert(id).inserted
            }.prefix(limit))
        }
        let artists = try matches("artist", limit: 24).map {
            Pick(Pin(.artist, $0.text("id"), $0.text("title"), $0.text("disambiguation"), radioID: $0.text("musicbrainz_id")), "Artists")
        }
        var albums = try matches("album", limit: 40).map {
            Pick(Pin(.album, $0.local("local_album_id") ?? $0.text("id"), $0.text("title"), $0.libraryDetail($0.text("artist")), radioID: $0.text("musicbrainz_id")), "Albums")
        }
        let songs = try matches("track", limit: 24).compactMap { row -> Track? in
            if row.albumPlace == .waiting || libraryAccess?.direct(row.albumPlace) == false {
                if let id = row.local("local_album_id"), !albums.contains(where: { $0.pin.key == id }) {
                    let name = row.row("track").text("album_title")
                    let pin = Pin(.album, id, name.isEmpty ? row.text("title") : name, row.libraryDetail(row.text("artist")))
                    albums.append(Pick(pin, "Albums"))
                }
                return nil
            }
            guard row["remote_track"] == nil || row["remote_track"] is NSNull else { return nil }
            let info = row.row("track")
            guard let album = info.local("album_id") else { return nil }
            return Track(id: row.text("id"), title: row.text("title"), artistName: row.text("artist"),
                         albumId: album, albumTitle: info.text("album_title"), seed: RadioSeed(info), durationSeconds: info.trackLength,
                         trackNumber: info.positiveNumber("track_number"), discNumber: info.positiveNumber("disc_number"),
                         artistId: info.local("artist_id"), year: row.releaseYear, format: info.sourceFormat, sourceAudio: SourceAudio(info))
        }
        return BrowsePage(TrackPage(items: songs, next: nil), picks: artists + albums)
    }
}
