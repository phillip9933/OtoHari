import Foundation
import CoreFoundation

/// A Discover recommendation is not necessarily a playable file, even alongside a library station.
public struct DiscoverGuide: Sendable {
    public let title: String
    public internal(set) var items: [ExploreItem]
    public var station: Pin? = nil
    public var notice = ""
    public var releases: Bool { block == .releases }
    public var hint: String {
        if items.isEmpty { return notice.isEmpty ? "Browse releases" : notice }
        return items.prefix(3).map(\.title).joined(separator: " · ")
    }
    public var block = DiscoverBlock.suggestions
    var localOnly = false
    var deckID: String? = nil
    package var navigationID: String {
        block.rawValue + ":" + (deckID ?? genre?.id ?? station?.id ?? title)
    }
    public internal(set) var genre: Pin? = nil
    // Keep a genre in the browse list, even when it can also seed a station.
    public var playbackStation: Pin? { station ?? genre?.libraryRadio }
    public var canRefreshDeck: Bool { block == .deck && deckID?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty == false }
}

private func summary(_ values: String...) -> String {
    var seen = Set<String>()
    return values.filter { !$0.isEmpty && seen.insert($0).inserted }.joined(separator: " · ")
}

private extension Dictionary where Key == String, Value == Any {
    func field(_ key: String) -> String { text(key).trimmingCharacters(in: .whitespacesAndNewlines) }

    func suggestedAlbum(_ origin: RecommendationOrigin? = nil) -> ExploreItem? {
        let album = row("album")
        let held = rows("held").map { $0.field("title") }.filter { !$0.isEmpty }.prefix(3)
        let context = held.isEmpty ? "" : "You have " + held.joined(separator: ", ")
        let note = summary(album.field("release_date"), field("secondary_kind"), field("reason"), field("line"), context)
        let reasons = origin == .topPicks ? (self["reasons"] as? [String] ?? []).prefix(3).joined(separator: " · ") : ""
        var item = ExploreItem(album, section: .popular, note: summary(note, reasons), origin: origin)
        if origin == .topPicks, let value = self["match_pct"] as? NSNumber,
           CFGetTypeID(value) != CFBooleanGetTypeID(),
           let percent = Int(exactly: value.doubleValue), (0...100).contains(percent) {
            item?.matchPercent = percent
        }
        return item
    }

    func suggestedTrack(source: String = "", localChart: Bool = false, weekly: Bool = false) -> ExploreItem? {
        let title = field("title"), artist = field("artist_name"), album = field("album_name")
        guard !title.isEmpty else { return nil }
        // A recording MBID is not a file ID. Only open an album linked from a local chart.
        let pin = source == "local" && localChart && !album.isEmpty ? local("local_album_id").map { Pin(.album, $0, album, artist) } : nil
        let sample = pin == nil && !artist.isEmpty ?
            CatalogItem(kind: .track, title: title, artist: artist, context: album, requested: false) : nil
        let id = weekly ? "recording_mbid" : "musicbrainz_id"
        func mbid(_ key: String) -> String? { UUID(uuidString: text(key))?.uuidString.lowercased() }
        let recording = mbid(id)
        // A malformed recording ID must not silently enable matching by name.
        let untagged = self[id] == nil || self[id] is NSNull || (self[id] as? String) == ""
        let known = ["", "local", "library", "listenbrainz", "jellyfin", "musicbrainz"].contains(source)
        let song = known && (recording != nil || (untagged && !artist.isEmpty)) ?
            GuideSong(artist: artist, album: album, recording: recording, group: mbid("release_group_mbid"),
                      artistID: mbid(weekly ? "artist_mbid" : "artist_id")) : nil
        var item = ExploreItem(title: title, subtitle: summary(artist, album), local: pin, trackPreview: sample, song: song)
        item.songArt = CollectionArt.trackCover(field("cover_url"))
        return item
    }
}

private func chartItems(_ row: Row) -> [ExploreItem] {
    return row.rows("items").compactMap { item -> ExploreItem? in
        switch item.field("kind") {
        case "album": return ExploreItem(item, section: .popular)
        case "artist": return ExploreItem(item, section: .trending)
        case "track": return item.suggestedTrack(source: row.field("source"), localChart: row.field("type") == "tracks")
        case "genre":
            let name = item.field("name")
            return name.isEmpty ? nil : ExploreItem(title: name, subtitle: "Genre", local: Pin(.genre, name, name))
        default: return nil
        }
    }
}

func discoverGuides(_ document: Row, includeLocal: Bool = false) -> [DiscoverGuide] {
    var result = [DiscoverGuide]()
    var source = DiscoverBlock.suggestions
    func chart(_ row: Row, fallback: String = "") {
        let station = row.stationPin
        let name = row.field("title")
        let title = station?.title ?? (name.isEmpty ? (fallback.isEmpty ? "Recommendations" : fallback) : name)
        let items = chartItems(row)
        let notice = row.field("fallback_message")
        let localOnly = station == nil && notice.isEmpty &&
            !items.contains(where: { $0.canPlay || ($0.local == nil && $0.album?.owned != true) })
        if !localOnly || ((includeLocal || source.recommendation != nil) && !items.isEmpty) {
            result.append(DiscoverGuide(title: title, items: items, station: station, notice: notice,
                                        block: source, localOnly: localOnly))
        }
    }
    func albums(_ title: String, _ rows: [Row], block: DiscoverBlock = .suggestions, origin: RecommendationOrigin? = nil) {
        let releases = block == .releases
        let items = rows.compactMap { $0.suggestedAlbum(origin) }
        if !items.isEmpty || releases { result.append(DiscoverGuide(title: title, items: items, block: block)) }
    }
    for section in document.rows("sections") {
        // A library milestone is never a catalog suggestion, even when its album is unavailable.
        if section.field("key") == HomeShelf.anniversaries.rawValue { continue }
        if let block = DiscoverBlock(rawValue: section.field("key")), block.recommendation != nil {
            source = block
        } else { source = .suggestions }
        let content = section.row("content")
        switch content.field("shape") {
        case "shelf": chart(content.row("shelf"))
        case "shelves": content.rows("shelves").forEach { chart($0) }
        case "because": content.rows("entries").forEach { chart($0.row("section"), fallback: $0.field("seed_artist")) }
        case "new_releases": albums("New from your artists", content.row("new_releases").rows("releases"), block: .releases)
        case "gaps": albums("Gaps in artists you collect", content.rows("gaps"), block: .gaps)
        case "picks":
            let picks = content.row("picks")
            albums(picks.field("title").isEmpty ? "Top picks" : picks.field("title"), picks.rows("items"), block: source,
                   origin: source == .topPicks ? .topPicks : nil)
        case "own_shelves":
            let own = content.row("own_shelves")
            albums("Played a lot, not lately", own.rows("played_a_lot"))
            albums("Asked for and never played", own.rows("never_played"))
        case "weekly":
            let weekly = content.row("weekly")
            let tracks = weekly.rows("tracks").compactMap { $0.suggestedTrack(weekly: true) }
            if !tracks.isEmpty {
                result.append(DiscoverGuide(title: weekly.field("title").isEmpty ? "Weekly exploration" : weekly.field("title"), items: tracks, block: source))
            }
        default: continue
        }
    }
    return result
}

extension DroppedNeedle.LibrarySession {
    // As in 1.8, keep similar listeners first and reserve the first three picks for the headline.
    func withLounge(_ document: Row, _ guides: [DiscoverGuide]) async throws -> [DiscoverGuide] {
        let sections = document.rows("sections")
        let matches = sections.filter { $0.field("key") == DiscoverBlock.topPicks.rawValue }
        guard matches.count == 1, DiscoverProgress.flag(document) != true else { return guides }
        let content = matches[0].row("content"), picks = content.row("picks").rows("items")
        guard content.field("shape") == "picks", picks.count > 3 else { return guides }
        let key = DiscoverBlock.lounge.rawValue
        let index = guides.firstIndex { $0.block == .lounge }
        var merged = [ExploreItem](), groups = Set<String>(), ids = Set<String>()
        func add(_ item: ExploreItem) {
            guard let album = item.album, album.group != nil || album.albumID != nil else { return }
            if let group = album.group, groups.contains(group) { return }
            if let id = album.albumID, ids.contains(id) { return }
            if let group = album.group { groups.insert(group) }
            if let id = album.albumID { ids.insert(id) }
            merged.append(item)
        }
        if let index {
            let prior = guides[index]
            guard prior.station == nil, prior.notice.isEmpty, prior.items.allSatisfy({ $0.album != nil }) else { return guides }
            prior.items.prefix(15).forEach(add)
        } else {
            // A failed/unsupported section is not an invitation to replace it.
            guard !sections.contains(where: { $0.field("key") == key }),
                  !document.rows("section_states").contains(where: { $0.field("key") == key && $0.field("state") != "ready" })
            else { return guides }
        }
        for pick in picks.dropFirst(3) {
            if merged.count == 15 { break }
            if let item = pick.suggestedAlbum() { add(item) }
        }
        guard !merged.isEmpty else { return guides }
        var rows = guides
        if let index { rows[index].items = merged }
        else {
            guard try await boardDefaults()?.loungeEligible == true else { return guides }
            rows.append(DiscoverGuide(title: HomeShelf.lounge.title, items: merged, block: .lounge))
        }
        return rows
    }

    // Older DN has a separate album deck. Keep other sections usable if this read fails.
    func boardGuides(_ document: Row, includeDeck: Bool) async throws -> [DiscoverGuide] {
        let rows = discoverGuides(document)
        guard includeDeck, !rows.contains(where: { $0.block == .deck }) else { return rows }
        let title = HomeShelf.deck.title
        func message(_ text: String) -> [DiscoverGuide] {
            rows + [DiscoverGuide(title: title, items: [], notice: text, block: .deck)]
        }
        guard document["weekly_set_enabled"] == nil, let flag = document["discover_queue_enabled"] as? NSNumber,
              CFGetTypeID(flag) == CFBooleanGetTypeID() else {
            return message("Discover queue isn’t available on this server. Try This week.")
        }
        guard flag.boolValue else { return message("Discover queue is disabled in DroppedNeedle.") }
        do {
            let deck = try await read("discover/queue")
            guard deck["queue_id"] is String else { throw DNError.invalidResponse }
            var seen = Set<UUID>()
            let albums = deck.rows("items").compactMap { row -> ExploreItem? in
                let name = row.field("title"), artist = row.field("artist_name")
                guard let id = UUID(uuidString: row.text("musicbrainz_id")), !name.isEmpty, !artist.isEmpty,
                      let owned = row["in_library"] as? NSNumber, CFGetTypeID(owned) == CFBooleanGetTypeID(),
                      seen.insert(id).inserted else { return nil }
                // Only the group is authoritative. Never take local IDs or arbitrary artwork URLs from a deck.
                let album: Row = ["musicbrainz_id": id.uuidString.lowercased(), "title": name,
                                  "artist_name": artist, "artist_id": row.text("artist_id"), "in_library": owned.boolValue]
                return ExploreItem(album, section: .popular, note: row.field("recommendation_reason"), origin: .deck)
            }
            return rows + [DiscoverGuide(title: title, items: albums, block: .deck, deckID: deck.text("queue_id"))]
        } catch DNError.signedOut { throw DNError.signedOut }
          catch is CancellationError { throw CancellationError() }
          catch {
            try Task.checkCancellation()
            return message("Couldn’t load Discover queue. Refresh to retry.")
        }
    }
}

/// Retain only the preceding page's identities so Back restores the right prefix.
public struct GuideCursor: Hashable, Sendable {
    public let value: String
    fileprivate let previous: Set<String>

    public init(_ value: String) { self.init(value, previous: []) }

    fileprivate init(_ value: String, previous: Set<String>) {
        self.value = value
        self.previous = previous
    }
}

public struct ReleaseList: Sendable {
    public let items: [ExploreItem]
    public let nextPage: GuideCursor?
    public var cursor: String? { nextPage?.value }
    public let total: Int
}

public extension DroppedNeedle.LibrarySession {
    func artistReleases(after: String? = nil) async throws -> ReleaseList {
        guard after != "" else { throw DNError.invalidResponse }
        return try await artistReleases(pages: after.map { [GuideCursor($0)] } ?? [])
    }

    func artistReleases(pages: [GuideCursor]) async throws -> ReleaseList {
        let after = pages.last.flatMap { $0.value.isEmpty ? nil : $0.value }
        var query = [URLQueryItem(name: "limit", value: "50")]
        if let after {
            guard (1...8192).contains(after.utf8.count) else { throw DNError.invalidResponse }
            query.append(URLQueryItem(name: "cursor", value: after))
        }
        let page = try await read("discover/new-releases", query: query)
        guard let rows = page["items"] as? [Row], rows.count <= 50,
              let total = page["total"] as? Int, total >= rows.count else { throw DNError.invalidResponse }
        let next = page["next_cursor"] as? String
        if let next {
            guard (1...8192).contains(next.utf8.count), !pages.contains(where: { $0.value == next }), !rows.isEmpty else { throw DNError.invalidResponse }
        } else if let raw = page["next_cursor"], !(raw is NSNull) { throw DNError.invalidResponse }
        let earlier = pages.reduce(into: Set<String>()) { $0.formUnion($1.previous) }
        var current = Set<String>()
        let items = rows.compactMap { $0.suggestedAlbum() }.filter { item in
            guard let key = item.album?.group.map({ "group:" + $0 })
                ?? item.album?.albumID.map({ "album:" + $0 }) else { return true }
            return !earlier.contains(key) && current.insert(key).inserted
        }
        return ReleaseList(items: items, nextPage: next.map { GuideCursor($0, previous: current) }, total: total)
    }
}

/// Resolve only on demand and bound the number of reads for unusually large guides.
public struct GuideBatch: Sendable {
    private let items: [ExploreItem]
    private let range: String
    public var title: String { label(.en) }
    public func label(_ language: AppLanguage) -> String { language[.guideFind] + range }
    public var count: Int { items.count }

    public static func choices(_ rows: [ExploreItem]) -> [GuideBatch] {
        let songs = rows.filter { $0.canLookUp || $0.canPlay }
        guard songs.count > 1 else { return [] }
        return stride(from: 0, to: songs.count, by: 25).map { start in
            let end = min(start + 25, songs.count)
            let range: String
            if songs.count <= 25 { range = "" }
            else if end == start + 1 { range = " · \(end)" }
            else { range = " · \(start + 1)–\(end)" }
            return GuideBatch(items: Array(songs[start..<end]), range: range)
        }
    }

    public func resolve(_ session: DroppedNeedle.LibrarySession) async throws -> [Track] {
        // One request sequence per title or album, preserving order and repeated songs.
        var result = [Track?](repeating: nil, count: items.count)
        var seen = Set<String>()
        for item in items where seen.insert(item.guideQuery).inserted {
            try Task.checkCancellation()
            let candidates = try await session.guideCandidates(item)
            for index in items.indices where items[index].guideQuery == item.guideQuery {
                result[index] = items[index].match(candidates)
            }
        }
        return result.compactMap { $0 }
    }
}

struct GuideSong: Sendable {
    let artist, album: String
    let recording: String?
    var group, artistID: String?
}

extension ExploreItem {
    fileprivate var guideQuery: String { local.map { "album:" + $0.key } ?? "title:" + title }

    func match(_ candidates: [Track]) -> Track? {
        guard let song else { return nil }
        func unique(_ tracks: [Track]) -> Track? {
            guard let first = tracks.first, tracks.allSatisfy({ $0.id == first.id }) else { return nil }
            return first
        }
        if let recording = song.recording {
            let exact = candidates.filter { $0.seed?.recording == recording }
            if !exact.isEmpty || local != nil { return unique(exact) }
        }
        func normalized(_ value: String) -> String {
            value.trimmingCharacters(in: .whitespacesAndNewlines).precomposedStringWithCanonicalMapping.lowercased()
        }
        let name = normalized(title), artist = normalized(song.artist), album = normalized(song.album)
        guard !artist.isEmpty else { return nil }
        return unique(candidates.filter { track in
            let seed = track.seed
            guard song.recording == nil || seed?.recording == nil,
                  song.group == nil || seed?.album == nil || song.group == seed?.album,
                  song.artistID == nil || seed?.artist == nil || song.artistID == seed?.artist,
                  name == normalized(track.title), album.isEmpty || album == normalized(track.albumTitle) else { return false }
            let credit = normalized(track.artistName)
            return artist == (credit.isEmpty ? normalized(track.albumArtistName ?? "") : credit)
        })
    }
}

public extension DroppedNeedle.LibrarySession {
    func guideTrack(_ item: ExploreItem) async throws -> Track? {
        guard item.canLookUp || item.canPlay else { return nil }
        return item.match(try await guideCandidates(item))
    }

    // A later page can contain a duplicate or a stronger recording match.
    fileprivate func guideCandidates(_ item: ExploreItem) async throws -> [Track] {
        let album = item.local
        var seen = Set<String>()
        var songs = [Track]()
        var after: String?
        for _ in 0..<(album == nil ? 5 : 10) {
            try Task.checkCancellation()
            let page = try await tracks(favorites: false, cursor: after, source: album,
                                        term: album == nil ? item.title : "", limit: 100)
            try Task.checkCancellation()
            songs += page.items.filter { album == nil || $0.albumId == album?.key }
            guard let cursor = page.next else { return songs }
            guard seen.insert(cursor).inserted, !page.items.isEmpty else { return [] }
            after = cursor
        }
        return []
    }
}

/// Only a visible, owned DN playlist can seed a request. Suggestions never edit the playlist.
public struct PlaylistSeed: Identifiable, Sendable {
    public let id, title, category: String
}

public extension DroppedNeedle.LibrarySession {
    func playlistSeeds() async throws -> [PlaylistSeed] {
        let response = try await read("playlists")
        guard response["playlists"] is [Row] else { throw DNError.invalidResponse }
        var seen = Set<String>()
        return playlistPicks(response, ownedOnly: true).compactMap { pick in
            guard seen.insert(pick.pin.key).inserted else { return nil }
            return PlaylistSeed(id: pick.pin.key, title: pick.pin.title, category: pick.shelf)
        }
    }

    func suggestions(for seed: PlaylistSeed) async throws -> DiscoverGuide {
        var call = request("discover/playlist-suggestions")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: ["playlist_id": seed.id, "count": 15] as Row)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        guard reply.status == 200, let response = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              response.text("playlist_id") == seed.id, let chart = response["suggestions"] as? Row,
              chart["items"] is [Row] else { throw DNError.invalidResponse }
        return DiscoverGuide(title: seed.title, items: chartItems(chart), notice: chart.field("fallback_message"), block: .playlist)
    }
}
