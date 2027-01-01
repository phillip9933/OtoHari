import Foundation

public struct AlbumCopy: Sendable {
    public let pin: Pin
    public let description: String
    public let release: String?
}

public struct AlbumEdition: Sendable, Hashable {
    public let release, description: String
    public let owned, pinned: Bool
    var releaseDate: String? = nil
}

public struct EditionSong: Sendable {
    public let number, title, duration: String
    public let recording: String?
    struct Source: Sendable {
        let owner: UUID
        let release: String
        let group: String?
        let seconds: Int?
    }
    var source: Source? = nil
    var video = false
}

package struct MissingAlbumTrack: Sendable {
    package let song: EditionSong
    package let sample: CatalogItem
}

extension Pin {
    // Never compare a page, a filtered selection or rows from a different copy with an entire edition.
    package func completeAlbumCopy(_ library: [Track], profile: AlbumProfile?) -> Pin? {
        guard kind == .album, !library.isEmpty, library.allSatisfy({ $0.albumId == key }),
              Set(library.map(\.id)).count == library.count,
              (profile?.trackCount ?? library.count) == library.count else { return nil }
        var groups = Set(library.compactMap { $0.seed?.album })
        if let group = profile?.group { groups.insert(group) }
        if let radioID { groups.insert(radioID) }
        guard groups.count <= 1 else { return nil }
        return Pin(.album, key, title, detail, radioID: groups.first)
    }
}

public extension AlbumEdition {
    // A title match is only a fallback when one side has no recording ID.
    func songPreviews(_ songs: [EditionSong], library: [Track], artist: String, album: String,
                      currentCopy: Bool = false) -> [Int: CatalogItem] {
        let artist = artist.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !artist.isEmpty, !owned || !library.isEmpty else { return [:] }
        func key(_ name: String) -> String { name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() }
        var recordings = Set(library.compactMap { $0.seed?.recording })
        var positions = Set<String>()
        if currentCopy {
            for track in library {
                guard let n = track.trackNumber else { continue }
                let disc = track.discNumber ?? 1
                positions.insert(disc > 1 ? "\(disc).\(n)" : String(n))
            }
            // A renamed, untagged file also covers repeats of the same recording.
            for song in songs where !song.video && positions.contains(song.number) {
                if let id = song.recording { recordings.insert(id) }
            }
        }
        let titles = Set(library.map { key($0.title) })
        let untagged = Set(library.filter { $0.seed?.recording == nil }.map { key($0.title) })
        var result = [Int: CatalogItem]()
        for (index, song) in songs.enumerated() where !song.video && !positions.contains(song.number) {
            let title = song.title.trimmingCharacters(in: .whitespacesAndNewlines)
            let matched = song.recording.map { recordings.contains($0) || untagged.contains(key(title)) }
                ?? titles.contains(key(title))
            if !matched && !title.isEmpty {
                let recording = CatalogRecording(song: song, release: release, title: title, artist: artist, album: album)
                result[index] = CatalogItem(kind: .track, title: title, artist: artist, context: album, requested: false,
                                            recording: recording)
            }
        }
        return result
    }
}

extension Dictionary where Key == String, Value == Any {
    fileprivate func clean(_ key: String) -> String { text(key).trimmingCharacters(in: .whitespacesAndNewlines) }
    fileprivate var countLabel: String {
        guard let count = self["track_count"] as? Int, count > 0 else { return "" }
        return count == 1 ? "1 track" : "\(count) tracks"
    }

    var copyLabel: String {
        let year = self["year"] as? Int ?? 0
        let edition = clean("edition_label")
        let label = edition.isEmpty && (1...9999).contains(year) ? String(year) : edition
        return [label, clean("format").uppercased(), countLabel, clean("sample_track_title")]
            .filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

// Keep playable copies separate from catalog metadata, even when the release is marked owned.
public extension DroppedNeedle.LibrarySession {
    func albumCopies(_ pin: Pin) async throws -> [AlbumCopy] {
        guard pin.kind == .album, validID(pin.key) else { throw DNError.invalidResponse }
        let data = try await read("library/albums/" + pin.key + "/copies")
        guard let items = data["items"] as? [Row] else { throw DNError.invalidResponse }
        var seen = Set([pin.key])
        return items.compactMap { row in
            guard let key = row.local("id"), (row["track_count"] as? Int ?? 0) > 0 else { return nil }
            let group = RadioSeed(row)?.album
            if let group, let expected = pin.radioID, group != expected { return nil }
            guard seen.insert(key).inserted else { return nil }
            let title = row.clean("title"), artist = row.clean("artist_name")
            let copy = Pin(.album, key, title.isEmpty ? pin.title : title, artist.isEmpty ? pin.detail : artist, radioID: group)
            return AlbumCopy(pin: copy, description: row.copyLabel,
                             release: UUID(uuidString: row.text("release_mbid"))?.uuidString.lowercased())
        }
    }

    private func albumPath(_ pin: Pin) throws -> String {
        guard pin.kind == .album, validID(pin.key) else { throw DNError.invalidResponse }
        let group = pin.radioID.flatMap { UUID(uuidString: $0)?.uuidString.lowercased() }
        return "albums/" + (group ?? pin.key)
    }

    private func editionsPath(_ pin: Pin) throws -> String {
        try albumPath(pin) + "/editions"
    }

    func albumEditions(_ pin: Pin) async throws -> [AlbumEdition] {
        try await editionsAt(editionsPath(pin))
    }

    private func editionsPath(_ item: CatalogItem) throws -> String {
        guard item.kind == .album, let group = item.group, UUID(uuidString: group) != nil else { throw DNError.invalidResponse }
        return "albums/" + group + "/editions"
    }

    func albumEditions(_ item: CatalogItem) async throws -> [AlbumEdition] {
        try await editionsAt(editionsPath(item))
    }

    private func editionsAt(_ path: String) async throws -> [AlbumEdition] {
        let data = try await read(path)
        return try editions(in: data)
    }

    private func editions(in data: Row) throws -> [AlbumEdition] {
        guard let items = data["items"] as? [Row] else { throw DNError.invalidResponse }
        var seen = Set<String>()
        return items.compactMap { row in
            guard let release = UUID(uuidString: row.text("release_mbid"))?.uuidString.lowercased(),
                  seen.insert(release).inserted else { return nil }
            let name = row.clean("disambiguation"), catalog = row.clean("catalog_number")
            let formats = (row["media_formats"] as? [String] ?? []).joined(separator: " / ")
            let parts = [name.isEmpty ? row.clean("title") : name, row.clean("date"), row.clean("country"),
                         formats, row.clean("label"), catalog.isEmpty ? row.clean("barcode") : catalog, row.countLabel]
            let label = parts.filter { !$0.isEmpty }.joined(separator: " · ")
            return AlbumEdition(release: release, description: label.isEmpty ? release : label,
                                owned: row["is_owned"] as? Bool == true, pinned: row["is_pinned"] as? Bool == true,
                                releaseDate: row.clean("date").isEmpty ? nil : row.clean("date"))
        }
    }

    func editionSongs(_ pin: Pin, edition: AlbumEdition) async throws -> [EditionSong] {
        try await songsAt(editionsPath(pin), edition, group: pin.radioID)
    }

    func editionSongs(_ item: CatalogItem, edition: AlbumEdition) async throws -> [EditionSong] {
        try await songsAt(editionsPath(item), edition, group: item.group)
    }

    // A specific library copy wins over the group's default, even if the release index omits it.
    private func currentEdition(_ pin: Pin, release: String?) async throws -> (AlbumEdition, [EditionSong])? {
        func owned(_ id: String) -> AlbumEdition {
            AlbumEdition(release: id, description: "", owned: true, pinned: false)
        }
        func selection(_ row: Row) throws -> String? {
            guard let raw = row["selected_release_mbid"], !(raw is NSNull) else { return nil }
            guard let id = UUID(uuidString: raw as? String ?? "") else { throw DNError.invalidResponse }
            return id.uuidString.lowercased()
        }
        var selected = release
        if selected == nil {
            let path = try albumPath(pin)
            let response = try await client.fetch(request(path + "/tracks"), 8_388_608)
            switch response.status {
            case 200:
                guard let data = try JSONSerialization.jsonObject(with: response.data) as? Row else { throw DNError.invalidResponse }
                if let id = try selection(data) {
                    return (owned(id), try songs(in: data, release: id, group: pin.radioID))
                }
            case 404, 405, 501: break
            case 401: throw DNError.signedOut
            default: throw DNError.invalidResponse
            }
            try Task.checkCancellation()
            let index = try await read(path + "/editions")
            selected = try selection(index)
            if selected == nil {
                let all = try editions(in: index)
                let local = all.filter(\.owned)
                guard local.count == 1 || all.count == 1 else { return nil }
                selected = (local.first ?? all.first)?.release
            }
        }
        guard let selected else { return nil }
        try Task.checkCancellation()
        let edition = owned(selected)
        return (edition, try await editionSongs(pin, edition: edition))
    }

    package func missingAlbumTracks(_ pin: Pin, profile: AlbumProfile, library: [Track]) async throws -> [MissingAlbumTrack] {
        guard !offlineOnly, let copy = pin.completeAlbumCopy(library, profile: profile) else { return [] }
        guard let (edition, songs) = try await currentEdition(copy, release: profile.release) else { return [] }
        let artist = profile.artist?.title ?? library.first?.albumArtistName
            ?? (pin.detail.isEmpty ? library.first?.artistName ?? "" : pin.detail)
        let samples = edition.songPreviews(songs, library: library, artist: artist, album: pin.title, currentCopy: true)
        let audio = songs.indices.filter { songs[$0].source != nil && !songs[$0].title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        guard !samples.isEmpty, audio.contains(where: { samples[$0] == nil }) else { return [] }
        let positions = Dictionary(grouping: audio, by: { songs[$0].number })
        var recordings = Set<String>()
        return audio.compactMap { index in
            let song = songs[index]
            guard let sample = samples[index], positions[song.number]?.count == 1 else { return nil }
            if let id = song.recording, !recordings.insert(id).inserted { return nil }
            return MissingAlbumTrack(song: song, sample: sample)
        }
    }

    private func songsAt(_ path: String, _ edition: AlbumEdition, group: String?) async throws -> [EditionSong] {
        guard UUID(uuidString: edition.release) != nil else { throw DNError.invalidResponse }
        let data = try await read(path + "/" + edition.release + "/tracks")
        return try songs(in: data, release: edition.release, group: group)
    }

    private func songs(in data: Row, release: String, group: String?) throws -> [EditionSong] {
        if let selected = data["selected_release_mbid"], !(selected is NSNull),
           (selected as? String)?.lowercased() != release { throw DNError.invalidResponse }
        guard let rows = data["tracks"] as? [Row] else { throw DNError.invalidResponse }
        let verified = data.text("selected_release_mbid").lowercased() == release
        let videoDiscs = Set(data.rows("video_discs").compactMap { $0["disc_number"] as? Int })
        let videoFormats: Set<String> = ["dvd", "dvd-video", "blu-ray", "hd-dvd", "hdv", "vhs", "betamax",
                                         "video cd", "video-cd", "vcd", "svcd", "laserdisc"]
        return try rows.map { row in
            guard let disc = row["disc_number"] as? Int, let position = row["position"] as? Int,
                  let title = row["title"] as? String else { throw DNError.invalidResponse }
            let length = row["length"] as? Int ?? 0
            let duration = (1...604800000).contains(length) ? String(format: "%d:%02d", length / 60000, length / 1000 % 60) : ""
            let video = videoDiscs.contains(disc) || videoFormats.contains(row.clean("media_format").lowercased())
            var song = EditionSong(number: disc > 1 ? "\(disc).\(position)" : String(position), title: title, duration: duration,
                                   recording: UUID(uuidString: row.text("recording_id"))?.uuidString.lowercased(), video: video)
            if verified && !video && disc > 0 && position > 0 {
                let seconds = (500...604800000).contains(length) ? (length + 500) / 1000 : nil
                song.source = EditionSong.Source(owner: sessionScope, release: release, group: group, seconds: seconds)
            }
            return song
        }
    }
}
