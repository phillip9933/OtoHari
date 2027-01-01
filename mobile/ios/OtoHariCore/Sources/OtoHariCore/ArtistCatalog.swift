import Foundation
import CoreFoundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

private extension Dictionary where Key == String, Value == Any {
    func label(_ key: String) -> String { text(key).trimmingCharacters(in: .whitespacesAndNewlines) }
    func catalogID(_ key: String) -> String? { UUID(uuidString: text(key))?.uuidString.lowercased() }
}

public struct CatalogArtist: Sendable, Identifiable {
    public let id, name, detail: String
    public let local: Pin?
    public var radio: Pin { Pin(.radio, "artist:" + id, name, "Library radio") }

    public init?(id: String, name: String, detail: String, local: Pin?) {
        guard let uuid = UUID(uuidString: id), !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        self.id = uuid.uuidString.lowercased()
        self.name = name
        self.detail = detail
        self.local = local
    }

    init?(result: Row) {
        guard let id = result.catalogID("musicbrainz_id"), result.label("kind") == "artist" else { return nil }
        let name = result.label("title")
        let detail = [result.label("disambiguation"), result.label("type_info")].filter { !$0.isEmpty }.joined(separator: " · ")
        let local = result["in_library"] as? Bool == true ? result.local("id").map {
            Pin(.artist, $0, name, detail, radioID: id)
        } : nil
        self.init(id: id, name: name, detail: detail, local: local)
    }
}

public enum Discography: String, CaseIterable, Sendable {
    case all = "All releases", albums = "Albums", eps = "EPs", singles = "Singles", topAlbums = "Top albums", topSongs = "Top songs"

    public var label: InterfaceLabel {
        switch self {
        case .all: return .artistAllReleases
        case .albums: return .navAlbums
        case .eps: return .artistEPs
        case .singles: return .artistSingles
        case .topAlbums: return .artistTopAlbums
        case .topSongs: return .artistTopSongs
        }
    }
}

public struct ArtistEntry: Sendable {
    public let sample: CatalogItem
    public let group: String?
    public let owned: Bool
    public let albumID: String?
    public let song: Track?
    public internal(set) var place: AlbumPlace? = nil
    public internal(set) var year: String? = nil
    public internal(set) var listenBrainzCount: Int? = nil

    public func withRequested(_ requested: Bool = true) -> ArtistEntry {
        let updated = CatalogItem(kind: sample.kind, title: sample.title, artist: sample.artist,
                                  context: sample.context, requested: requested, group: sample.group,
                                  requestable: !requested && !owned, releaseDate: sample.releaseDate)
        return ArtistEntry(sample: updated, group: group, owned: owned, albumID: albumID,
                           song: song, place: place, year: year, listenBrainzCount: listenBrainzCount)
    }

    fileprivate static func album(_ row: Row, artist: CatalogArtist, chart: Bool) -> ArtistEntry? {
        let title = row.label("title")
        guard !title.isEmpty else { return nil }
        let group = row.catalogID(chart ? "musicbrainz_id" : "id")
        let local = row["in_library"] as? Bool == true
        let album = row.local("local_album_id") ?? (chart && local ? row.local("local_id") : nil)
        let year = (row["year"] as? Int).flatMap { (1...9999).contains($0) ? String($0) : nil }
        let context = [row.label(chart ? "release_type" : "type"), year ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
        let credit = row.label("artist_name")
        let sample = CatalogItem(kind: .album, title: title, artist: credit.isEmpty ? artist.name : credit,
                                 context: context, requested: row["requested"] as? Bool == true, group: group,
                                 requestable: row["in_library"] as? Bool == false && row["requested"] as? Bool == false,
                                 releaseDate: row.catalogDate)
        return ArtistEntry(sample: sample, group: group, owned: local && (group != nil || album != nil),
                           albumID: album, song: nil, place: row.albumPlace, year: year)
    }
}

public enum DiscographyBucket: String, CaseIterable, Sendable {
    case albums = "Albums"
    case eps = "EPs"
    case singles = "Singles"

    public var label: InterfaceLabel {
        switch self {
        case .albums: return .navAlbums
        case .eps: return .artistEPs
        case .singles: return .artistSingles
        }
    }

    var jsonKey: String { rawValue.lowercased() }
}

public struct ArtistDiscography: Sendable {
    public let albums: [ArtistEntry]
    public let eps: [ArtistEntry]
    public let singles: [ArtistEntry]
    public let nextOffset: Int?
    public let warming: Bool

    public init(albums: [ArtistEntry], eps: [ArtistEntry], singles: [ArtistEntry],
                nextOffset: Int? = nil, warming: Bool = false) {
        self.albums = albums
        self.eps = eps
        self.singles = singles
        self.nextOffset = nextOffset
        self.warming = warming
    }

    public func entries(for bucket: DiscographyBucket) -> [ArtistEntry] {
        switch bucket {
        case .albums: return albums
        case .eps: return eps
        case .singles: return singles
        }
    }

    public var isEmpty: Bool { albums.isEmpty && eps.isEmpty && singles.isEmpty }

    public func merging(_ next: ArtistDiscography) -> ArtistDiscography {
        func merge(_ first: [ArtistEntry], _ second: [ArtistEntry]) -> [ArtistEntry] {
            var seen = Set<String>()
            var combined = [ArtistEntry]()
            for entry in first + second {
                let key = entry.group ?? "title:\(entry.sample.title.lowercased()):\(entry.year ?? "")"
                if seen.insert(key).inserted { combined.append(entry) }
            }
            return combined
        }
        return ArtistDiscography(albums: merge(albums, next.albums),
                                 eps: merge(eps, next.eps),
                                 singles: merge(singles, next.singles),
                                 nextOffset: next.nextOffset,
                                 warming: warming || next.warming)
    }

    public func markingRequested(_ group: String) -> ArtistDiscography {
        let target = UUID(uuidString: group)?.uuidString.lowercased() ?? group.lowercased()
        func update(_ list: [ArtistEntry]) -> [ArtistEntry] {
            list.map { entry in
                guard let id = entry.group?.lowercased(), id == target else { return entry }
                return entry.withRequested(true)
            }
        }
        return ArtistDiscography(albums: update(albums), eps: update(eps), singles: update(singles),
                                 nextOffset: nextOffset, warming: warming)
    }

    public static func decode(data: Data, artist: CatalogArtist, expectedOffset: Int = 0) throws -> ArtistDiscography {
        guard let row = try JSONSerialization.jsonObject(with: data) as? Row else { throw DNError.invalidResponse }
        return try decode(row: row, artist: artist, expectedOffset: expectedOffset)
    }

    fileprivate static func decode(row: Row, artist: CatalogArtist, expectedOffset: Int) throws -> ArtistDiscography {
        guard (row["offset"] as? Int ?? expectedOffset) == expectedOffset else { throw DNError.invalidResponse }
        func parse(_ key: String) throws -> [ArtistEntry] {
            guard let rows = row[key] as? [Row] else { throw DNError.invalidResponse }
            var seen = Set<String>()
            return rows.compactMap { ArtistEntry.album($0, artist: artist, chart: false) }.filter { entry in
                guard let group = entry.group else { return true }
                return seen.insert(group).inserted
            }
        }
        var next: Int?
        if row["has_more"] as? Bool == true {
            guard let cursor = row["next_offset"] as? Int, cursor > expectedOffset else { throw DNError.invalidResponse }
            next = cursor
        }
        return ArtistDiscography(albums: try parse("albums"), eps: try parse("eps"), singles: try parse("singles"),
                                 nextOffset: next, warming: row["warming"] as? Bool == true)
    }
}

/// Caches the initial page of each artist's discography JSON per account and artist ID.
public actor ArtistDiscographyCache {
    public static let shared = ArtistDiscographyCache()
    private let root: URL?
    private let maxBytes = 8_388_608

    public init(directory: URL? = nil) {
        if let directory {
            self.root = directory
        } else {
            self.root = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first?
                .appendingPathComponent("artist-discography-v1", isDirectory: true)
        }
    }

    private func fileURL(account: String, artistID: String, createDirectory: Bool) -> URL? {
        guard let root,
              !account.isEmpty, account.count <= 128,
              account.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") }),
              let artist = UUID(uuidString: artistID)?.uuidString.lowercased() else { return nil }
        var folder = root.appendingPathComponent(account, isDirectory: true)
        if createDirectory {
            try? FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
            #if os(iOS)
            var values = URLResourceValues()
            values.isExcludedFromBackup = true
            try? folder.setResourceValues(values)
            #endif
        }
        return folder.appendingPathComponent(artist + ".json", isDirectory: false)
    }

    public func load(account: String, artistID: String) -> Data? {
        guard let url = fileURL(account: account, artistID: artistID, createDirectory: false),
              let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey]),
              values.isRegularFile == true,
              let size = values.fileSize, (1...maxBytes).contains(size),
              let data = try? Data(contentsOf: url),
              data.count == size else { return nil }
        return data
    }

    public func save(data: Data, account: String, artistID: String) {
        guard !data.isEmpty, data.count <= maxBytes,
              let url = fileURL(account: account, artistID: artistID, createDirectory: true) else { return }
        try? data.write(to: url, options: .atomic)
    }

    public func markRequested(group: String, account: String, artistID: String) {
        guard let target = UUID(uuidString: group)?.uuidString.lowercased(),
              let data = load(account: account, artistID: artistID),
              var json = try? JSONSerialization.jsonObject(with: data) as? Row else { return }
        var changed = false
        for bucket in DiscographyBucket.allCases.map(\.jsonKey) {
            guard var rows = json[bucket] as? [Row] else { continue }
            var bucketChanged = false
            for index in rows.indices {
                if rows[index].catalogID("id") == target, rows[index]["requested"] as? Bool != true {
                    rows[index]["requested"] = true
                    bucketChanged = true
                    changed = true
                }
            }
            if bucketChanged { json[bucket] = rows }
        }
        guard changed, let updated = try? JSONSerialization.data(withJSONObject: json) else { return }
        save(data: updated, account: account, artistID: artistID)
    }
}

public struct ArtistPage: Sendable {
    public let entries: [ArtistEntry]
    public let next: Int?
    public let message: InterfaceLabel?
    public var notice: String { message.map { AppLanguage.en[$0] } ?? "" }
}

private struct Position: Hashable {
    let group: String
    let disc, track: Int

    init?(_ row: Row) {
        guard let group = row.catalogID("release_group_mbid"), let track = row.positiveNumber("track_number") else { return nil }
        let missing = row["disc_number"] == nil || row["disc_number"] is NSNull
        guard let disc = missing ? 1 : row.positiveNumber("disc_number") else { return nil }
        self.group = group
        self.disc = disc
        self.track = track
    }
    var fields: Row { ["release_group_mbid": group, "disc_number": disc, "track_number": track] }
}

public struct FollowState: Equatable, Sendable {
    public let artist: String
    public let followed, autoDownload: Bool

    // Include approval in equality to invalidate stale unfollow confirmations.
    private let approval: String?
    public var pendingDownload: Bool { autoDownload && approval == "pending" }

    fileprivate init(_ row: Row, for artist: CatalogArtist) throws {
        guard row.catalogID("artist_mbid") == artist.id,
              let followed = row["followed"] as? NSNumber, CFGetTypeID(followed) == CFBooleanGetTypeID(),
              let automatic = row["auto_download"] as? NSNumber, CFGetTypeID(automatic) == CFBooleanGetTypeID()
        else { throw DNError.invalidResponse }
        if let value = row["auto_download_state"], !(value is NSNull) {
            guard let state = value as? String else { throw DNError.invalidResponse }
            approval = state
        } else { approval = nil }
        self.artist = artist.id
        self.followed = followed.boolValue
        autoDownload = automatic.boolValue
    }
}

public extension DroppedNeedle.LibrarySession {
    func libraryAlbum(_ entry: ArtistEntry) async throws -> Pin {
        guard entry.owned, entry.sample.kind == .album else { throw DNError.invalidResponse }
        let id: String
        if let album = entry.albumID { id = album }
        else {
            guard let group = entry.group else { throw DNError.invalidResponse }
            id = try await matchedAlbumID(group)
        }
        return Pin(.album, id, entry.sample.title, entry.sample.artist, radioID: entry.group)
    }

    internal func matchedAlbumID(_ group: String) async throws -> String {
        guard UUID(uuidString: group) != nil else { throw DNError.invalidResponse }
        let data = try await read("library/albums/match/" + group, query: [
            .init(name: "limit", value: "1"), .init(name: "offset", value: "0")
        ])
        guard let file = data.rows("items").first, let album = file.local("album_id"),
              file["release_group_mbid"] == nil || file["release_group_mbid"] is NSNull || file.catalogID("release_group_mbid") == group
        else { throw DNError.invalidResponse }
        return album
    }

    internal var discographyAccountKey: String {
        #if canImport(CryptoKit)
        return offlineScope
        #else
        return sessionScope.uuidString.lowercased()
        #endif
    }

    func cachedDiscography(_ artist: CatalogArtist, cache: ArtistDiscographyCache = .shared) async -> ArtistDiscography? {
        guard let data = await cache.load(account: discographyAccountKey, artistID: artist.id) else { return nil }
        return try? ArtistDiscography.decode(data: data, artist: artist, expectedOffset: 0)
    }

    func fetchDiscography(_ artist: CatalogArtist, offset: Int = 0, cache: ArtistDiscographyCache = .shared) async throws -> ArtistDiscography {
        guard offset >= 0 else { throw DNError.invalidResponse }
        try Task.checkCancellation()
        let reply = try await client.fetch(request("artists/" + artist.id + "/releases", query: [
            .init(name: "offset", value: String(offset)), .init(name: "limit", value: "100")
        ]), 8_388_608)
        if reply.status == 401 { throw DNError.signedOut }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let discography = try ArtistDiscography.decode(data: reply.data, artist: artist, expectedOffset: offset)
        if offset == 0 {
            await cache.save(data: reply.data, account: discographyAccountKey, artistID: artist.id)
        }
        return discography
    }

    func markDiscographyRequested(artist: CatalogArtist, group: String, cache: ArtistDiscographyCache = .shared) async {
        await cache.markRequested(group: group, account: discographyAccountKey, artistID: artist.id)
    }

    func artistPage(_ artist: CatalogArtist, section: Discography, offset: Int = 0) async throws -> ArtistPage {
        guard offset >= 0 else { throw DNError.invalidResponse }
        if section == .topAlbums || section == .topSongs {
            guard offset == 0 else { throw DNError.invalidResponse }
            return try await artistChart(artist, songs: section == .topSongs)
        }
        let buckets = section == .all ? ["albums", "eps", "singles"] : [section.rawValue.lowercased()]
        var start = offset
        // DN pages all three types together. Bound the work for sparse EP or single results.
        for page in 0..<5 {
            try Task.checkCancellation()
            let data = try await read("artists/" + artist.id + "/releases", query: [
                .init(name: "offset", value: String(start)), .init(name: "limit", value: section == .all ? "24" : "100")
            ])
            guard (data["offset"] as? Int ?? start) == start else { throw DNError.invalidResponse }
            let entries = try buckets.flatMap { bucket -> [ArtistEntry] in
                guard let rows = data[bucket] as? [Row] else { throw DNError.invalidResponse }
                return rows.compactMap { ArtistEntry.album($0, artist: artist, chart: false) }
            }
            var next: Int?
            if data["has_more"] as? Bool == true {
                guard let cursor = data["next_offset"] as? Int, cursor > start else { throw DNError.invalidResponse }
                next = cursor
            }
            let warming = data["warming"] as? Bool == true
            guard let next, entries.isEmpty, page < 4, !warming else {
                return ArtistPage(entries: entries, next: next, message: warming ? .artistWarming : nil)
            }
            start = next
        }
        throw DNError.invalidResponse
    }

    /// Keep the provider’s order. Unlinked titles are still available in the full chart.
    func artistHighlights(_ artist: CatalogArtist) async throws -> [ArtistEntry] {
        let page = try await artistChart(artist, songs: false, count: 3)
        var seen = Set<String>()
        return page.entries.filter { entry in
            if let group = entry.group { return seen.insert("group:" + group).inserted }
            if let album = entry.albumID { return seen.insert("album:" + album).inserted }
            return false
        }
    }

    private func artistChart(_ artist: CatalogArtist, songs: Bool, count: Int = 20) async throws -> ArtistPage {
        let key = songs ? "songs" : "albums"
        let data = try await read("artists/" + artist.id + "/top-" + key, query: [.init(name: "count", value: String(count))])
        var notice: InterfaceLabel?
        if !(data["needs_account"] as? [Any] ?? []).isEmpty { notice = .artistLinkAccount }
        else if data["configured"] as? Bool == false { notice = .artistNoService }
        else if !(data["unavailable_sources"] as? [Any] ?? []).isEmpty { notice = .artistSomeUnavailable }
        guard let records = data[key] as? [Row] else { throw DNError.invalidResponse }
        let rows = records.prefix(count)
        if !songs {
            return ArtistPage(entries: rows.compactMap { ArtistEntry.album($0, artist: artist, chart: true) }, next: nil, message: notice)
        }
        var seen = Set<Position>()
        let positions = rows.compactMap(Position.init).filter { seen.insert($0).inserted }
        var files = [Row]()
        if !positions.isEmpty {
            do {
                let result = try await sendCatalog("POST", "library/resolve-tracks", ["items": positions.map(\.fields)])
                guard let matches = result["items"] as? [Row] else { throw DNError.invalidResponse }
                files = matches.filter { $0.label("source") == "local" }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch { try Task.checkCancellation(); notice = .artistPreviewOnly }
        }
        let entries = rows.compactMap { row -> ArtistEntry? in
            let title = row.label("title")
            guard !title.isEmpty else { return nil }
            let credit = row.label("artist_name")
            let name = credit.isEmpty ? artist.name : credit
            let album = row.label("release_name")
            let track = Position(row).flatMap { position -> Track? in
                // DN resolves one local file per position. Ambiguous answers keep the preview.
                let matches = files.filter { Position($0) == position }
                guard matches.count == 1, let file = matches.first, let id = file.local("track_source_id") else { return nil }
                return Track(id: id, title: title, artistName: name, albumId: "", albumTitle: album,
                             seed: RadioSeed(row), durationSeconds: file.trackLength,
                             trackNumber: position.track, discNumber: position.disc, format: file.sourceFormat,
                             coverTile: "group:" + position.group)
            }
            let sample = CatalogItem(kind: .track, title: title, artist: name, context: album, requested: false)
            let listens: Int?
            if data.label("source") == "listenbrainz", let number = row["listen_count"] as? NSNumber,
               CFGetTypeID(number) != CFBooleanGetTypeID(), let count = number as? Int, count >= 0 {
                listens = count
            } else { listens = nil }
            return ArtistEntry(sample: sample, group: row.catalogID("release_group_mbid"), owned: track != nil,
                               albumID: nil, song: track, listenBrainzCount: listens)
        }
        return ArtistPage(entries: entries, next: nil, message: notice)
    }

    private func sendCatalog(_ method: String, _ path: String, _ fields: Row) async throws -> Row {
        var call = request(path)
        call.httpMethod = method
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: fields)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row else { throw DNError.invalidResponse }
        return row
    }

    func availableFollowStatus(_ artist: CatalogArtist) async throws -> FollowState? {
        let reply = try await client.fetch(request("artists/" + artist.id + "/follow-status"), 8_388_608)
        if [403, 404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200, let row = try JSONSerialization.jsonObject(with: reply.data) as? Row
        else { throw DNError.invalidResponse }
        return try FollowState(row, for: artist)
    }

    func followStatus(_ artist: CatalogArtist) async throws -> FollowState {
        guard let status = try await availableFollowStatus(artist) else { throw DNError.invalidResponse }
        return status
    }

    func toggleFollow(_ artist: CatalogArtist, previous: FollowState) async throws -> FollowState {
        guard try await followStatus(artist) == previous else { throw DNError.invalidResponse }
        var body: Row = ["followed": !previous.followed]
        if !previous.followed { body["artist_name"] = artist.name.trimmingCharacters(in: .whitespacesAndNewlines) }
        let result = try await sendCatalog("PUT", "artists/" + artist.id + "/follow", body)
        let updated = try FollowState(result, for: artist)
        guard updated.followed != previous.followed else { throw DNError.invalidResponse }
        return updated
    }
}
