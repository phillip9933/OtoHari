import Foundation

public enum ArtistSection: String, CaseIterable, Sendable {
    case songs = "Songs", popularity = "By popularity", albums = "Albums", appearances = "Appears on", favorites = "Favorites", rated = "Rated", related = "Similar artists"

    public var collections: Bool { self == .albums || self == .appearances || self == .related }
    public var personal: Bool { self == .favorites || self == .rated }
    var filter: TrackFilter {
        var value = TrackFilter()
        value.favorites = self == .favorites
        value.rating = self == .rated ? 1 : 0
        return value
    }
}

public struct ArtistLibraryAlbums: Sendable {
    public let page: BrowsePage
    public let years: [String: Int]

    public init(page: BrowsePage, years: [String: Int] = [:]) {
        self.page = page
        self.years = years
    }
}

public struct ArtistProfile: Sendable {
    public let summary: String
    public let tags: [String]
    public let biography: String
    public let radio: Pin?
    public let catalog: CatalogArtist?
    public let portrait: PortraitLink?
    public let albumCount: Int?
    public let trackCount: Int?

    public init(summary: String, tags: [String], biography: String, radio: Pin?,
                catalog: CatalogArtist?, portrait: PortraitLink?,
                albumCount: Int? = nil, trackCount: Int? = nil) {
        self.summary = summary
        self.tags = tags
        self.biography = biography
        self.radio = radio
        self.catalog = catalog
        self.portrait = portrait
        self.albumCount = albumCount
        self.trackCount = trackCount
    }
}

extension DroppedNeedle.LibrarySession {
    // Match the library's recording IDs, retaining unranked songs and different
    // files of the same recording. An incomplete fetch falls back to normal paging.
    func popularArtistSongs(_ pin: Pin) async throws -> TrackPage {
        let first = try await tracks(favorites: false, source: pin, limit: 100)
        guard !first.items.isEmpty else { return first }
        do {
            var id = pin.radioID
            if id == nil { id = RadioSeed(try await artistSummary(pin))?.artist }
            guard let id, let artist = UUID(uuidString: id)?.uuidString.lowercased() else { return first }
            let chart = try await read("artists/" + artist + "/top-songs", query: [
                .init(name: "source", value: "listenbrainz"), .init(name: "count", value: "50")])
            guard chart.text("source") == "listenbrainz", let rows = chart["songs"] as? [Row] else { return first }
            var scores = [String: Int]()
            for row in rows.prefix(50) {
                guard let key = UUID(uuidString: row.text("recording_mbid"))?.uuidString.lowercased(),
                      let count = row["listen_count"] as? Int, count >= 0 else { continue }
                scores[key] = max(scores[key] ?? 0, count)
            }
            guard !scores.isEmpty else { return first }
            var songs = first.items
            var plays = first.serverPlays
            var seen = Set<String>()
            var next = first.next
            while let cursor = next {
                guard seen.count < 19, seen.insert(cursor).inserted else { return first }
                let page = try await tracks(favorites: false, cursor: cursor, source: pin, limit: 100)
                songs += page.items
                plays.merge(page.serverPlays) { _, new in new }
                next = page.next
            }
            func score(_ track: Track) -> Int { scores[track.seed?.recording ?? ""] ?? -1 }
            var result = TrackPage(items: songs.sorted { score($0) > score($1) }, next: nil)
            result.serverPlays = plays
            // These totals describe recordings, not plays on this server.
            for track in songs {
                if let key = track.seed?.recording, let count = scores[key] {
                    result.listenBrainzCounts[track.id] = count
                }
            }
            return result
        } catch DNError.signedOut { throw DNError.signedOut }
        catch { try Task.checkCancellation(); return first }
    }

    private func artistSummary(_ pin: Pin) async throws -> Row {
        guard pin.kind == .artist, validID(pin.key) else { throw DNError.invalidResponse }
        let local = try await read("library/artists/" + pin.key)
        guard local.text("id") == pin.key else { throw DNError.invalidResponse }
        return local
    }

    func optionalInfo(_ path: String) async throws -> Row {
        do { return try await read(path) }
        catch DNError.signedOut { throw DNError.signedOut }
        catch { try Task.checkCancellation(); return [:] }
    }

    public func artistProfile(_ pin: Pin) async throws -> ArtistProfile {
        let local = try await artistSummary(pin)
        let id = RadioSeed(local)?.artist ?? pin.radioID
        let catalog = id.flatMap { CatalogArtist(id: $0, name: pin.title, detail: pin.detail, local: pin) }
        return try await artistDetails(local, catalog)
    }

    public func catalogProfile(_ artist: CatalogArtist) async throws -> ArtistProfile {
        try await artistDetails([:], artist)
    }

    private func artistDetails(_ local: Row, _ catalog: CatalogArtist?) async throws -> ArtistProfile {
        var info = Row()
        var extended = Row()
        if let id = catalog?.id {
            info = try await optionalInfo("artists/" + id)
            extended = try await optionalInfo("artists/" + id + "/extended")
        }
        let identity = info.text("disambiguation")
        let hint = local.text("disambiguation")
        var parts = [identity.isEmpty ? (hint.isEmpty ? catalog?.detail ?? "" : hint) : identity, info.text("type"), info.text("country")]
        let albumCount = (local["album_count"] as? Int).flatMap { $0 >= 0 ? $0 : nil }
        let trackCount = (local["track_count"] as? Int).flatMap { $0 >= 0 ? $0 : nil }
        for (name, count) in [("album", albumCount), ("track", trackCount)] {
            if let count {
                parts.append(String(count) + " " + name + (count == 1 ? "" : "s"))
            }
        }
        var seen = Set<String>()
        let tags = (info["tags"] as? [String] ?? []).map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty && seen.insert($0).inserted }
        return ArtistProfile(summary: parts.filter { !$0.isEmpty }.joined(separator: " · "), tags: tags,
                             biography: extended.text("description").trimmingCharacters(in: .whitespacesAndNewlines),
                             radio: catalog?.radio, catalog: catalog, portrait: PortraitLink(extended.text("image")),
                             albumCount: albumCount, trackCount: trackCount)
    }

    public func artistLibraryAlbums(_ pin: Pin, cursor: String? = nil) async throws -> ArtistLibraryAlbums {
        guard pin.kind == .artist, validID(pin.key) else { throw DNError.invalidResponse }
        var params = [URLQueryItem(name: "limit", value: "40")]
        if let cursor { params.append(.init(name: "after", value: cursor)) }
        let data = try await read("library/artists/" + pin.key + "/albums", query: params)
        let page = try BrowseSource(.albums).collections(data, cursor: cursor)
        var years = [String: Int]()
        for row in data.rows("items") {
            if let id = row.local("id"), let year = row.releaseYear {
                years[id] = year
            }
        }
        return ArtistLibraryAlbums(page: page, years: years)
    }

    func artistCollections(_ pin: Pin, section: ArtistSection, cursor: String?) async throws -> BrowsePage {
        guard pin.kind == .artist, validID(pin.key), section.collections else { throw DNError.invalidResponse }
        if section == .related {
            var artist = pin.radioID
            if artist == nil { artist = RadioSeed(try await artistSummary(pin))?.artist }
            guard let artist, let id = UUID(uuidString: artist) else { return BrowsePage() }
            let data = try await read("artists/" + id.uuidString.lowercased() + "/similar", query: [.init(name: "count", value: "12")])
            guard let rows = data["similar_artists"] as? [Row] else { throw DNError.invalidResponse }
            var seen: Set<String> = [pin.key]
            return BrowsePage(picks: rows.compactMap { row -> Pick? in
                let name = row.text("name").trimmingCharacters(in: .whitespacesAndNewlines)
                guard let key = row.local("local_id"), !name.isEmpty, seen.insert(key).inserted else { return nil }
                return Pick(Pin(.artist, key, name, radioID: row.text("musicbrainz_id")), "Similar artists in your library")
            })
        }
        if section == .albums {
            return try await artistLibraryAlbums(pin, cursor: cursor).page
        }
        var params = [URLQueryItem(name: "limit", value: "6")]
        if let cursor { params.append(.init(name: "after", value: cursor)) }
        let data = try await read("library/artists/" + pin.key + "/appearances", query: params)
        let albums = try BrowseSource(.albums).collections(data, cursor: cursor)
        guard albums.picks.count <= 6 else { throw DNError.invalidResponse }
        var songs = [Track]()
        var seen = Set<String>()
        for album in albums.picks {
            var visited = Set<String>()
            var after: String?
            repeat {
                try Task.checkCancellation()
                let rows = try await tracks(favorites: false, cursor: after, source: album.pin, contributor: pin.key)
                songs += rows.items.filter { $0.albumId == album.pin.key && seen.insert($0.id).inserted }
                after = rows.next
                if let after, visited.count >= 100 || !visited.insert(after).inserted { throw DNError.invalidResponse }
            } while after != nil
        }
        return BrowsePage(TrackPage(items: songs, next: nil), picks: albums.picks, next: albums.next)
    }
}
