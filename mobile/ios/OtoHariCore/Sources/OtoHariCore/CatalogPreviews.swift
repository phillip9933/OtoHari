import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Remote metadata can identify a catalog page but cannot grant library playback.
public enum CatalogKind: String, Sendable, CaseIterable { case album, track }

public struct CatalogItem: Sendable {
    public let kind: CatalogKind
    public let title, artist, context: String
    public let requested: Bool
    public internal(set) var group: String? = nil
    public internal(set) var requestable: Bool = false
    var heldID: Int? = nil
    public internal(set) var recording: CatalogRecording? = nil
    var highlights = false
    var librarySource: LibraryPreviewSource? = nil
    var releaseDate: String? = nil
    public var previewLabel: InterfaceLabel { librarySource == nil ? .previewMusic : .libraryPreview }
}

public extension WeeklyAlbum {
    var detailsItem: CatalogItem? {
        guard let group else { return nil }
        return CatalogItem(kind: .album, title: title, artist: artist, context: "", requested: state == "asked", group: group)
    }

    // Use library audio only from an expanded pick, leaving compact shelves unchanged.
    var expandedSample: CatalogItem? {
        guard playable else { return sampleItem }
        return librarySample(title, artist, local?.key, group)
    }

    var sampleItem: CatalogItem? {
        guard !playable, !artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return CatalogItem(kind: .album, title: title, artist: artist, context: "", requested: false, highlights: true)
    }
}

public extension ExploreItem {
    var libraryPreview: CatalogItem? {
        guard let album, album.owned, recommendation != nil else { return nil }
        return librarySample(title, album.sample.artist, album.albumID, album.group)
    }
}

enum LibraryPreviewSource: Sendable {
    case local(String), group(String), song(Track, owner: UUID)
}

func libraryTrackSample(_ song: Track, owner: UUID) -> CatalogItem {
    CatalogItem(kind: .track, title: song.title, artist: song.artistName, context: song.albumTitle,
                requested: false, librarySource: .song(song, owner: owner))
}

private func librarySample(_ title: String, _ artist: String, _ id: String?, _ group: String?) -> CatalogItem? {
    let source: LibraryPreviewSource
    if let id { source = .local(id) }
    else if let group { source = .group(group) }
    else { return nil }
    return CatalogItem(kind: .album, title: title, artist: artist, context: "", requested: false, librarySource: source)
}

public enum CatalogBucket: String, CaseIterable, Sendable {
    case artists, albums, tracks
}

public struct CatalogPage: Hashable, Sendable {
    fileprivate static let size = 24
    public let bucket: CatalogBucket
    public let offset: Int
    public var number: Int { offset / Self.size + 1 }
    public var previous: Self? { offset == 0 ? nil : Self(bucket, offset: offset - Self.size) }

    public init(_ bucket: CatalogBucket) { self.init(bucket, offset: 0) }
    private init(_ bucket: CatalogBucket, offset: Int) { self.bucket = bucket; self.offset = offset }
    fileprivate func next(_ count: Int) -> Self? {
        guard count >= Self.size, offset <= Int(Int32.max) - Self.size else { return nil }
        return Self(bucket, offset: offset + Self.size)
    }
}

public struct CatalogMatches: Sendable {
    public let items: [CatalogItem]
    public let incomplete: Bool
    public let artists: [CatalogArtist]
    public internal(set) var local: [Track] = []
    public internal(set) var notice: String? = nil
    public internal(set) var collections: [Pin] = []
    public internal(set) var page: CatalogPage? = nil
    public internal(set) var next: CatalogPage? = nil
    public internal(set) var categories: [CatalogBucket] = []
}

private func deliveryURL(_ value: String) -> URL? {
    guard value.utf8.count <= 8192, !value.contains("\\"), value.rangeOfCharacter(from: .controlCharacters) == nil,
          let parts = URLComponents(string: value), parts.scheme?.lowercased() == "https",
          parts.user == nil, parts.password == nil, parts.fragment == nil, parts.port == nil || parts.port == 443,
          let url = parts.url, let host = url.host?.lowercased(), host == parts.host?.lowercased(),
          host.hasSuffix(".dzcdn.net") || host.hasSuffix(".mzstatic.com") || host == "audio-ssl.itunes.apple.com"
    else { return nil }
    return url
}

private let albumSampleLimit = 8

private func previewRole(_ name: String) -> InterfaceLabel? {
    switch name {
    case "opener": return .previewOpener
    case "best_known": return .previewBestKnown
    case "deep_cut": return .previewDeepCut
    default: return nil
    }
}

public struct PreviewClip: Sendable {
    public let title, artist: String
    let address: String
    var heldID: Int? = nil

    var library: (track: Track, owner: UUID)? = nil
    public internal(set) var position: Int? = nil
    public internal(set) var role: InterfaceLabel? = nil

    public func rowTitle(_ index: Int) -> String {
        "\(position ?? (index + 1)) · \(title)"
    }

    /// Only return bounded bytes, never send the provider a library token or give its URL to a media player.
    func load(_ fetch: (URLRequest, Int) async throws -> Reply) async throws -> Data {
        let limit = 2_097_152
        guard let url = deliveryURL(address) else { throw DNError.invalidResponse }
        var call = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData)
        call.httpShouldHandleCookies = false
        call.setValue("audio/*, application/octet-stream", forHTTPHeaderField: "Accept")
        call.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        try Task.checkCancellation()
        let reply = try await fetch(call, limit)
        try Task.checkCancellation()
        let type = reply.type.lowercased().components(separatedBy: ";")[0].trimmingCharacters(in: .whitespaces)
        guard [200, 206].contains(reply.status), (1...limit).contains(reply.data.count),
              type.hasPrefix("audio/") || ["application/octet-stream", "application/ogg", "application/flac"].contains(type)
        else { throw DNError.invalidResponse }
        return reply.data
    }
}

public extension DroppedNeedle.LibrarySession {
    /// Explicit action only. The server may pass this term on to MusicBrainz.
    func catalogSearch(_ term: String, page: CatalogPage? = nil) async throws -> CatalogMatches {
        let query = term.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else { return CatalogMatches(items: [], incomplete: false, artists: []) }
        let link = SongLink.extract(term)
        if link == nil && SongLink.present(term) {
            return CatalogMatches(items: [], incomplete: false, artists: [], notice: "Unsupported song link.")
        }
        var data: Row
        var next: CatalogPage?
        if let page {
            // Count the raw mixed page before filtering local copies and remote previews.
            guard link == nil else { throw DNError.invalidResponse }
            let bucket = page.bucket.rawValue
            let response = try await read("search/" + bucket, query: [
                .init(name: "q", value: query), .init(name: "limit", value: String(CatalogPage.size)),
                .init(name: "offset", value: String(page.offset))
            ])
            guard response.text("bucket") == bucket, response["offset"] as? Int == page.offset,
                  response["limit"] as? Int == CatalogPage.size, let rows = response["results"] as? [Row]
            else { throw DNError.invalidResponse }
            next = page.next(rows.count)
            data = ["artists": [Row](), "albums": [Row](), "tracks": [Row]()]
            data[bucket] = rows
            data[String(bucket.dropLast()) + "_status"] = response.text("status")
        } else {
            data = try await read("search", query: link.map { address in [
                .init(name: "q", value: address), .init(name: "scope", value: "all"),
                .init(name: "buckets", value: "tracks"), .init(name: "limit_tracks", value: "24")
            ] } ?? [
                .init(name: "q", value: query), .init(name: "scope", value: "all"), .init(name: "buckets", value: "artists,albums,tracks"),
                .init(name: "limit_artists", value: "24"),
                .init(name: "limit_albums", value: "40"), .init(name: "limit_tracks", value: "24")
            ])
        }
        if link != nil {
            if let notice = SongLink.notice(data.text("link")) {
                return CatalogMatches(items: [], incomplete: false, artists: [], notice: notice)
            }
            data["artists"] = [Row]()
            data["albums"] = [Row]()
        }
        var items = [CatalogItem]()
        var incomplete = !["", "ok"].contains(data.text("artist_status"))
        for kind in CatalogKind.allCases {
            guard let rows = data[kind.rawValue + "s"] as? [Row] else { throw DNError.invalidResponse }
            if !["", "ok"].contains(data.text(kind.rawValue + "_status")) { incomplete = true }
            let matches = rows.compactMap { row -> CatalogItem? in
                let title = row.text("title").trimmingCharacters(in: .whitespacesAndNewlines)
                let artist = row.text("artist").trimmingCharacters(in: .whitespacesAndNewlines)
                guard row["in_library"] as? Bool == false, row.text("kind") == kind.rawValue,
                      !artist.isEmpty, !title.isEmpty else { return nil }
                let year = (row["year"] as? Int).flatMap { (1...9999).contains($0) ? String($0) : nil }
                let context = kind == .track ? row.row("remote_track").text("album_title") :
                    [row.text("type_info"), year ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
                let group = kind == .album ? UUID(uuidString: row.text("musicbrainz_id"))?.uuidString.lowercased() : nil
                return CatalogItem(kind: kind, title: title, artist: artist, context: context,
                                   requested: row["requested"] as? Bool == true, group: group,
                                   requestable: row["requested"] as? Bool == false,
                                   recording: CatalogRecording(row, owner: sessionScope, title: title, artist: artist),
                                   releaseDate: row.catalogDate)
            }
            items.append(contentsOf: matches.prefix(kind == .album ? 40 : 24))
        }
        var seen = Set<String>()
        let artists = data.rows("artists").compactMap(CatalogArtist.init(result:)).filter { seen.insert($0.id).inserted }
        let profiles = Array(artists.prefix(page == nil ? 24 : CatalogPage.size * 2))
        let linked = Set(profiles.compactMap { $0.local?.id })
        let local = page != nil || link != nil ? try libraryMatches(data) : nil
        let collections = local?.picks.map(\.pin).filter { !linked.contains($0.id) } ?? []
        // A category can have only library hits and no top previews.
        let categories = page == nil && link == nil ? CatalogBucket.allCases.filter { !data.rows($0.rawValue).isEmpty } : []
        return CatalogMatches(items: items, incomplete: incomplete, artists: profiles,
                              local: local?.tracks ?? [], collections: collections, page: page, next: next,
                              categories: categories)
    }

    // Keep the exact library recording, even if a similarly named song exists in the catalog.
    func suggestionPreview(_ song: Track) -> CatalogItem {
        libraryTrackSample(song, owner: sessionScope)
    }

    func previews(_ item: CatalogItem) async throws -> [PreviewClip] {
        if let id = item.heldID { return [PreviewClip(title: item.title, artist: item.artist, address: "", heldID: id)] }
        if let source = item.librarySource {
            // Resolve an older pick without a local ID only on explicit selection.
            let id: String
            switch source {
            case .song(let song, let owner):
                guard owner == sessionScope, !offlineOnly else { throw DNError.invalidResponse }
                return [PreviewClip(title: song.title, artist: song.artistName, address: "", library: (song, owner))]
            case .local(let key): id = key
            case .group(let group): id = try await matchedAlbumID(group)
            }
            let pin = Pin(.album, id, item.title, item.artist)
            let songs = try await tracks(favorites: false, source: pin, limit: albumSampleLimit).items
            guard songs.allSatisfy({ $0.albumId == pin.key }) else { throw DNError.invalidResponse }
            return songs.map { song in
                PreviewClip(title: song.title, artist: song.artistName.isEmpty ? item.artist : song.artistName,
                            address: "", library: (song, sessionScope), position: song.trackNumber)
            }
        }
        guard !item.artist.isEmpty, !item.title.isEmpty else { throw DNError.invalidResponse }
        let key = item.kind.rawValue
        var params = [URLQueryItem(name: "artist", value: item.artist), URLQueryItem(name: key, value: item.title)]
        let album = item.kind == .album
        if album { params.append(.init(name: "count", value: String(albumSampleLimit))) }
        let path = "discover/" + key + "-preview"
        let data: Row
        // DN 3.5 chooses highlights for weekly picks. Older servers may ignore or reject mode.
        if album && item.highlights {
            let query = params + [URLQueryItem(name: "mode", value: "audition")]
            let reply = try await client.fetch(request(path, query: query), 8_388_608)
            switch reply.status {
            case 200:
                guard let json = try JSONSerialization.jsonObject(with: reply.data) as? Row else { throw DNError.invalidResponse }
                data = json
            case 400, 422:
                try Task.checkCancellation()
                data = try await read(path, query: params)
            default: throw DNError.invalidResponse
            }
        } else {
            data = try await read(path, query: params)
        }
        let rows = item.kind == .album ? data.rows("tracks") : [data]
        var seen = Set<String>()
        let clips = rows.compactMap { row -> PreviewClip? in
            let address = row.text("preview_url")
            guard deliveryURL(address) != nil, seen.insert(address).inserted else { return nil }
            let name = row.text("artist_name")
            return PreviewClip(title: row.text("title").isEmpty ? item.title : row.text("title"),
                               artist: name.isEmpty ? item.artist : name, address: address,
                               position: album ? row.positiveNumber("position") : nil,
                               role: album ? previewRole(row.text("role")) : nil)
        }
        return Array(clips.prefix(albumSampleLimit))
    }

    func previewBytes(_ clip: PreviewClip) async throws -> Data {
        var call: URLRequest
        if let library = clip.library {
            guard library.owner == sessionScope, !offlineOnly else { throw DNError.invalidResponse }
            call = try stream(library.track)
        } else if let id = clip.heldID {
            guard id > 0 else { throw DNError.invalidResponse }
            call = request("held/files/\(id)/audio")
        } else {
            return try await clip.load(client.fetch)
        }
        call.setValue("bytes=0-2097151", forHTTPHeaderField: "Range")
        call.setValue("audio/*, application/octet-stream", forHTTPHeaderField: "Accept")
        call.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        call.setValue("no-store", forHTTPHeaderField: "Cache-Control")
        let reply = try await client.fetch(call, 2_097_152)
        let type = reply.type.lowercased().components(separatedBy: ";")[0]
        guard reply.status == 206, (1...2_097_152).contains(reply.data.count),
              type.hasPrefix("audio/") || ["application/octet-stream", "application/flac", "application/ogg"].contains(type)
        else { throw DNError.invalidResponse }
        return reply.data
    }
}
