import Foundation
import CoreFoundation

/// Store local identifiers only. Never forward a URL or query from playlist metadata.
public struct CollectionArt: Equatable, Codable, Sendable {
    public let parts: [String]

    public init(_ songs: [Track] = []) {
        var result = [String]()
        for song in songs {
            guard let key = song.coverTile ?? Self.trackTile("album:" + song.albumId) else { continue }
            if !result.contains(key) { result.append(key) }
            if result.count == 4 { break }
        }
        parts = result
    }

    private static func safe(_ id: String) -> Bool {
        (1...160).contains(id.utf8.count) && id.utf8.allSatisfy {
            (48...57).contains($0) || (65...90).contains($0) || (97...122).contains($0) || $0 == 45 || $0 == 95
        }
    }

    public init(mix: DailyMix) {
        var result = [String]()
        for entry in mix.entries {
            guard let tile = entry.tile, !result.contains(tile) else { continue }
            result.append(tile)
            if result.count == 4 { break }
        }
        parts = result
    }

    init(station: Row) {
        var result = [String]()
        for row in station.rows("items") where row.text("kind") == "album" {
            let group = UUID(uuidString: row.text("musicbrainz_id")).map { "group:" + $0.uuidString.lowercased() }
            let local = row["in_library"] as? Bool == true ? row.local("local_id").map { "album:" + $0 } : nil
            guard let tile = group ?? local, Self.path(tile) != nil, !result.contains(tile) else { continue }
            result.append(tile)
            if result.count == 4 { break }
        }
        parts = result
    }

    init(playlist: Row, id: String) {
        if !playlist.text("custom_cover_url").isEmpty && Self.safe(id) {
            parts = ["playlist:" + id]
            return
        }
        var result = [String]()
        for case let url as String in playlist["cover_urls"] as? [Any] ?? [] {
            if let key = Self.trackCover(url), !result.contains(key) { result.append(key) }
            if result.count == 4 { break }
        }
        parts = result
    }

    static func trackCover(_ url: String) -> String? {
        let path = url.prefix { $0 != "?" }
        let album = "/api/v3/library/albums/"
        if path.hasPrefix(album), path.hasSuffix("/artwork") {
            return trackTile("album:" + path.dropFirst(album.count).dropLast("/artwork".count))
        }
        for (prefix, kind) in [("/api/v3/covers/album/", "album:"), ("/api/v3/covers/release-group/", "group:"),
                               ("/api/v3/covers/release/", "release:")] where path.hasPrefix(prefix) {
            return trackTile(kind + path.dropFirst(prefix.count))
        }
        return nil
    }

    static func trackTile(_ key: String) -> String? {
        guard key.hasPrefix("album:") || key.hasPrefix("release:") || key.hasPrefix("group:"),
              path(key) != nil else { return nil }
        return key
    }

    static func path(_ key: String) -> String? {
        guard let colon = key.firstIndex(of: ":") else { return nil }
        let id = String(key[key.index(after: colon)...])
        guard safe(id) else { return nil }
        switch key[..<colon] {
        case "artist": return UUID(uuidString: id) == nil ? nil : "covers/artist/" + id
        case "album": return "covers/album/" + id
        case "group": return "covers/release-group/" + id
        case "release": return "covers/release/" + id
        case "playlist": return "playlists/" + id + "/cover"
        default: return nil
        }
    }
}

public extension Pin {
    var isCollection: Bool { [.playlist, .smart, .localSmart, .mix, .customMix, .radio].contains(kind) }
}

extension Array where Element == Pick {
    /// Shelf is a source filter only. Use this order for opening, swiping and multi-selection.
    package func orderedPlaylists(shelf: String?, ascending: Bool) -> [Pick] {
        let rows = shelf.map { name in filter { $0.shelf == name } } ?? self
        return rows.sorted {
            let order = $0.pin.title.localizedStandardCompare($1.pin.title)
            if order == .orderedSame { return $0.pin.id < $1.pin.id }
            return order == (ascending ? .orderedAscending : .orderedDescending)
        }
    }
}

func playlistPicks(_ json: Row, ownedOnly: Bool = false) -> [Pick] {
    json.rows("playlists").compactMap { row in
        if ownedOnly {
            guard let owner = row["is_owner"] as? NSNumber, CFGetTypeID(owner) == CFBooleanGetTypeID(), owner.boolValue else { return nil }
        }
        guard row["is_redacted"] as? Bool != true, let id = row.local("id"),
              !row.text("name").isEmpty else { return nil }
        let pin = Pin(.playlist, id, row.text("name"), row.text("owner_name"))
        let generated = row["rotation"] is Row || ["rotation", "weekly_mix", "discover"].contains(row.text("kind"))
            || ["personal-mix:", "discover-list:", "otohari-year:"].contains { row.text("source_ref").hasPrefix($0) }
        var pick = Pick(pin, generated ? "Generated playlists" : "Playlists", art: CollectionArt(playlist: row, id: id))
        if let count = ruleInteger(row["track_count"]), (0...Int(Int32.max)).contains(count) {
            pick.playlistTrackCount = count
        }
        return pick
    }
}

public extension DroppedNeedle.LibrarySession {
    func artwork(_ key: String) async throws -> Data? {
        guard let path = CollectionArt.path(key) else { return nil }
        // Playlist edits compare live bytes because a new cover can reuse the same URL.
        let reply: Reply
        if key.hasPrefix("playlist:") { reply = try await client.fetch(request(path), PlaylistArtwork.maxBytes) }
        else { reply = try await coverImage(path) }
        return reply.status == 200 ? reply.data : nil
    }

    func playlistCards() async throws -> [Pick] { playlistPicks(try await read("playlists")) }
}

/// Fetch only missing playlist summaries. Heading-only shortcuts have no data.
public struct PinnedCovers: Equatable, Sendable {
    public let shelves: [HomeShelf]
    public let keys: Set<String>

    public init?(_ layout: HomeLayout, headings: Set<HomeShelf>) {
        var needed = [HomeShelf]()
        var keys = Set<String>()
        for pin in layout.pins {
            let shelf: HomeShelf
            switch pin.kind {
            case .playlist: shelf = .playlists
            case .smart: shelf = .smart
            default: continue
            }
            if layout.shelves.contains(shelf), !headings.contains(shelf) { continue }
            keys.insert(pin.id)
            if !needed.contains(shelf) { needed.append(shelf) }
        }
        guard !keys.isEmpty else { return nil }
        self.shelves = needed
        self.keys = keys
    }

    public func load(_ session: DroppedNeedle.LibrarySession) async throws -> [Pick] {
        guard !session.offlineOnly else { return [] }
        let result = try await session.homeBoard(shelves)
        return result.picks.filter { keys.contains($0.pin.id) }
    }
}

/// Draw pinned collections from recent results without resolving every playlist.
public struct CollectionGallery: Codable, Equatable, Sendable {
    private struct Entry: Codable, Equatable, Sendable {
        let id: String
        let art: CollectionArt
    }
    private var rows = [Entry]()
    public init() {}
    public func art(_ id: String) -> CollectionArt { rows.first { $0.id == id }?.art ?? CollectionArt() }

    public mutating func remember(_ picks: [Pick], detail: Pin? = nil, songs: [Track] = [], mix: DailyMix? = nil,
                                  pinned: Set<String> = []) {
        // Beyond the gallery limit only pins can displace another cover.
        var updates = [Entry]()
        for item in picks where item.pin.isCollection {
            let id = item.pin.id
            if updates.count >= 64, !pinned.contains(id) { continue }
            // A fresh summary can remove a shared cover without replacement.
            if !item.art.parts.isEmpty || (item.pin.kind == .playlist && art(id).parts.first?.hasPrefix("playlist:") == true) {
                updates.append(Entry(id: id, art: item.art))
                if updates.count == 64, pinned.isEmpty { break }
            }
        }
        if let detail, detail.isCollection, !art(detail.id).parts.contains(where: { $0.hasPrefix("playlist:") }) {
            let cover = mix.map { CollectionArt(mix: $0) } ?? CollectionArt(songs)
            updates.insert(Entry(id: detail.id, art: cover), at: 0)
        }
        guard !updates.isEmpty else { return }
        var seen = Set<String>()
        let candidates = (updates + rows).filter { seen.insert($0.id).inserted && !$0.art.parts.isEmpty }
        let pins = candidates.filter { pinned.contains($0.id) }
        rows = Array((pins + candidates.filter { !pinned.contains($0.id) }).prefix(64))
    }
}
