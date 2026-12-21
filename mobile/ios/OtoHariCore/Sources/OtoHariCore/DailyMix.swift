import Foundation

/// Keep DN's display order separate from the queue of library files, including repeated tracks.
public struct DailyMix: Sendable {
    public struct Entry: Sendable {
        public let title, artist, album: String
        public let queueIndex: Int?
        public let localAlbum: Pin?
        public let details: CatalogItem?
        public let tile: String?
        public let request: CatalogRecording?
        public let sample: CatalogItem?
        public let reason: String?
        public var subtitle: String { subtitle(.en) }
        public func subtitle(_ language: AppLanguage) -> String {
            [queueIndex == nil ? language[.mixNew] : "", artist, album].filter { !$0.isEmpty }.joined(separator: " · ")
        }
    }

    public let entries: [Entry]
    public let tracks: [Track]
    public var summary: String { summary(.en) }
    public func summary(_ language: AppLanguage) -> String {
        language[.mixCounts].replacingOccurrences(of: "{owned}", with: String(tracks.count))
            .replacingOccurrences(of: "{new}", with: String(entries.count - tracks.count))
    }

    init(_ mix: Row, owner: UUID?) {
        var songs = [Track]()
        let rows = mix.rows("tracks")
        // An already playable occurrence anywhere in the mix rules out a request.
        let owned = Set(rows.compactMap { row -> UUID? in
            guard let local = row["local_track_id"], !(local is NSNull) else { return nil }
            return UUID(uuidString: row.text("recording_mbid"))
        })
        entries = rows.compactMap { row -> Entry? in
            let id = row.local("local_track_id").flatMap { $0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? nil : $0 }
            let title = row.text("title").trimmingCharacters(in: .whitespacesAndNewlines)
            guard !title.isEmpty || id != nil else { return nil }
            let artist = row.text("artist_name").trimmingCharacters(in: .whitespacesAndNewlines)
            let album = row.row("album")
            let record = album.text("title").trimmingCharacters(in: .whitespacesAndNewlines)
            let credit = album.text("artist_name").isEmpty ? artist : album.text("artist_name")
            let group = UUID(uuidString: album.text("musicbrainz_id"))?.uuidString.lowercased()
            let held = album["in_library"] as? Bool == false ? nil : album.local("local_id")
            let index = id.map { key in
                let position = songs.count
                songs.append(Track(id: key, title: title, artistName: artist, albumId: held ?? "", albumTitle: record,
                                   loudness: Loudness(row, library: true), seed: RadioSeed(row, mixAlbum: album),
                                   durationSeconds: row.trackLength, year: row.releaseYear ?? album.releaseYear,
                                   format: row.discoverFormat, coverTile: held == nil ? group.map { "group:" + $0 } : nil,
                                   sourceAudio: SourceAudio(row)))
                return position
            }
            let local = record.isEmpty ? nil : held.map { Pin(.album, $0, record, credit, radioID: group) }
            let details = record.isEmpty || local != nil ? nil : group.map {
                CatalogItem(kind: .album, title: record, artist: credit, context: "",
                            requested: album["requested"] as? Bool == true, group: $0)
            }
            let tile = held.map { "album:" + $0 } ?? group.map { "group:" + $0 }
            let request: CatalogRecording?
            if let owner, row.text("kind") == "new", row["local_track_id"] == nil || row["local_track_id"] is NSNull,
               let recording = UUID(uuidString: row.text("recording_mbid")), !owned.contains(recording),
               !title.isEmpty, !artist.isEmpty, album["requested"] as? Bool != true {
                request = CatalogRecording(mixOwner: owner, recording: recording, title: title, artist: artist,
                                           album: record, group: group, credit: UUID(uuidString: row.text("artist_mbid")))
            } else { request = nil }
            // Bind to the displayed recording, even if the mix rotates before the listener taps Preview.
            let sample: CatalogItem?
            if let index {
                sample = owner.map { libraryTrackSample(songs[index], owner: $0) }
            } else if !title.isEmpty && !artist.isEmpty {
                sample = CatalogItem(kind: .track, title: title, artist: artist, context: record, requested: false)
            } else { sample = nil }
            let reason = row.row("reason").text("line").trimmingCharacters(in: .whitespacesAndNewlines)
            return Entry(title: title, artist: artist, album: record, queueIndex: index, localAlbum: local,
                         details: details, tile: tile.flatMap { CollectionArt.path($0) == nil ? nil : $0 }, request: request,
                         sample: sample, reason: index == nil && !reason.isEmpty ? reason : nil)
        }
        tracks = songs
    }
}
