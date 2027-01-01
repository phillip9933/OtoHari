import Foundation
import CoreFoundation

public struct Pin: Codable, Identifiable, Equatable, Sendable {
    public enum Kind: String, Codable, Sendable { case track, album, artist, catalogAlbum, catalogArtist, genre, playlist, smart, localSmart, mix, customMix, similar, radio }
    public let kind: Kind
    public let key, detail: String
    public internal(set) var title: String
    let track: Track?
    package let radioID: String?
    package var artworkGroup: String? { kind == .album ? radioID : catalogAlbum?.group }
    // Optional so existing saved pins continue to decode. Only completed local files can resolve these IDs.
    var lastBatch: [String]?

    func withBatch<S: Sequence>(_ ids: S) -> Pin where S.Element == String {
        guard kind == .radio || kind == .mix else { return self }
        let batch = Array(ids.lazy.filter {
            $0.utf16.count <= 256 && validID($0) && !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
                $0.rangeOfCharacter(from: .controlCharacters) == nil
        }.prefix(100))
        guard !batch.isEmpty else { return self }
        var pin = self
        pin.lastBatch = batch
        return pin
    }

    public func remembering(_ tracks: [Track]) -> Pin { withBatch(tracks.lazy.map(\.id)) }
    public var id: String { kind.rawValue + ":" + key }
    public var label: String { label(.en) }
    public func label(_ language: AppLanguage) -> String {
        switch kind {
        case .smart, .localSmart: return language[.smartList]
        case .mix: return language[.pinDaily]
        case .customMix: return language[.pinCustom]
        case .radio: return language[.pinRadio]
        case .album, .catalogAlbum: return language[.miniAlbum]
        case .artist, .catalogArtist: return language[.miniArtist]
        case .playlist: return language[.pinPlaylist]
        case .genre: return language[.pinGenre]
        case .track: return language[.pinTrack]
        case .similar: return language[.pinSimilar]
        }
    }

    // Translate only known generated details. Saved titles and credits are listener data.
    public func caption(_ language: AppLanguage, includeKind: Bool = false) -> String {
        if kind == .customMix && detail == "Mix · On this device" { return language[.pinDeviceMix] }
        if kind == .radio && detail == "Library radio" { return language[.pinLibraryRadio] }
        if kind == .radio && detail == "Radio by sound" { return language[.pinSoundRadio] }
        if kind == .localSmart && detail == "On this device" {
            return language[includeKind ? .pinDeviceList : .pinDeviceOnly]
        }
        if detail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { return label(language) }
        return includeKind ? label(language) + " · " + detail : detail
    }

    static func station(type: String, seed: String, title: String) -> Pin? {
        guard ["artist", "album", "genre", "track", "playlist"].contains(type),
              !seed.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, seed.utf16.count <= 512,
              seed.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return Pin(.radio, type + ":" + seed, title, "Library radio")
    }

    public var libraryRadio: Pin? {
        // Only album release groups and artists use MusicBrainz seeds.
        switch kind {
        case .artist, .album:
            guard let radioID else { return nil }
            return Self.station(type: kind.rawValue, seed: radioID, title: title)
        case .genre, .track, .playlist:
            return Self.station(type: kind.rawValue, seed: key, title: title)
        default: return nil
        }
    }

    init(_ kind: Kind, _ key: String, _ title: String, _ detail: String = "", track: Track? = nil, radioID: String? = nil) {
        self.kind = kind
        self.key = key
        self.title = title
        self.detail = detail
        self.track = track
        self.radioID = radioID.flatMap { UUID(uuidString: $0)?.uuidString.lowercased() }
    }
}

// A MusicBrainz ID identifies a catalog page, never a DN library record. Rebuild
// preview metadata without carrying any request permissions or held file state.
public extension Pin {
    var catalogOnly: Bool { kind == .catalogAlbum || kind == .catalogArtist }

    internal static func catalog(_ kind: Kind, key: String, title: String, detail: String) -> Pin? {
        guard kind == .catalogAlbum || kind == .catalogArtist,
              let id = UUID(uuidString: key)?.uuidString.lowercased(), id == key.lowercased(),
              title.utf16.count <= 1024, detail.utf16.count <= 1024,
              !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              title.rangeOfCharacter(from: .controlCharacters) == nil,
              detail.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return Pin(kind, id, title, detail)
    }

    var catalogTile: String? {
        guard catalogOnly, Self.catalog(kind, key: key, title: title, detail: detail) == self else { return nil }
        return (kind == .catalogAlbum ? "group:" : "artist:") + key
    }

    var catalogAlbum: CatalogItem? {
        guard kind == .catalogAlbum, catalogTile != nil else { return nil }
        return CatalogItem(kind: .album, title: title, artist: detail, context: "", requested: false, group: key)
    }

    var catalogArtist: CatalogArtist? {
        guard kind == .catalogArtist, catalogTile != nil else { return nil }
        return CatalogArtist(id: key, name: title, detail: detail, local: nil)
    }
}

public extension CatalogItem {
    var homePin: Pin? {
        guard kind == .album, let group else { return nil }
        return Pin.catalog(.catalogAlbum, key: group, title: title, detail: artist)
    }
}

public extension CatalogArtist {
    var homePin: Pin? {
        local ?? Pin.catalog(.catalogArtist, key: id, title: name, detail: detail)
    }
}

public extension Track {
    var pin: Pin { Pin(.track, id, title, artistName, track: self) }
    var soundRadio: Pin? {
        pin.libraryRadio.map { _ in Pin(.radio, "sound:" + id, title, "Radio by sound") }
    }
    var similarPin: Pin { Pin(.similar, id, "More like \(title)", artistName) }
    var albumPin: Pin? { albumId.isEmpty ? nil : Pin(.album, albumId, albumTitle, artistName, radioID: seed?.album) }
}

/// A preview can be a prefix of the loaded shelf. Count playable slots, not IDs or tiles.
public func shelfSong(_ rows: [Pick], at position: Int, loaded: [Pick], next: QueueContinuation?) -> QuickSelection? {
    guard rows.indices.contains(position), let song = rows[position].pin.directTrack else { return nil }
    let shelf = rows[position].shelf
    let index = rows.prefix(position).reduce(0) { count, row in
        count + (row.shelf == shelf && row.pin.directTrack != nil ? 1 : 0)
    }
    let songs = loaded.compactMap { $0.shelf == shelf ? $0.pin.directTrack : nil }
    guard songs.indices.contains(index), songs[index].id == song.id else { return nil }
    return QuickSelection(tracks: songs, index: index, next: next, station: nil, downloaded: false)
}

public extension Array where Element == Track {
    /// Map repeated songs by occurrence. A different queue with no clear match gets no marker.
    func playingRow(in queue: [Track], at index: Int) -> Int? {
        guard queue.indices.contains(index) else { return nil }
        let id = queue[index].id
        guard let first = firstIndex(where: { $0.id == id }) else { return nil }
        if lastIndex(where: { $0.id == id }) == first { return first }
        let matches = indices.filter { self[$0].id == id }
        let queued = queue.indices.filter { queue[$0].id == id }
        guard matches.count == queued.count, let ordinal = queued.firstIndex(of: index) else { return nil }
        return matches[ordinal]
    }
}

public struct Pick: Sendable {
    public let pin: Pin
    public let shelf: String
    public let tracks: [Track]
    public private(set) var art: CollectionArt
    public let mix: DailyMix?
    var anniversary = false
    public internal(set) var serverPlays: Int?
    public internal(set) var playlistTrackCount: Int?
    public internal(set) var genreTrackCount: Int?

    public func replacingArt(_ art: CollectionArt) -> Pick {
        var copy = self
        copy.art = art
        return copy
    }

    // A shelf selection is the mix the listener saw. A saved pin instead
    // resolves its slot against the current Discover response.
    public var dailyMixPage: BrowsePage? {
        guard pin.kind == .mix, let mix else { return nil }
        return BrowsePage(TrackPage(items: mix.tracks, next: nil, dailyMix: pin, mix: mix))
    }

    // Counts belong to the current page, never to the pin saved on Home.
    public var subtitle: String {
        let text = pin.detail.isEmpty ? pin.label : pin.detail
        guard let total = serverPlays else { return text }
        return (total == 1 ? "1 server play" : "\(total) server plays") + " · " + text
    }
    public init(_ pin: Pin, _ shelf: String, _ tracks: [Track] = [], art: CollectionArt? = nil, mix: DailyMix? = nil) {
        self.mix = mix
        self.art = art ?? CollectionArt(tracks)
        self.pin = pin
        self.shelf = shelf
        self.tracks = tracks
    }
}

// Shape-specific lookups keep unknown or disabled Discover shelves independent.
typealias Row = [String: Any]
extension Dictionary where Key == String, Value == Any {
    func text(_ key: String) -> String { self[key] as? String ?? "" }
    func rows(_ key: String) -> [Row] { self[key] as? [Row] ?? [] }
    func row(_ key: String) -> Row { self[key] as? Row ?? [:] }
    func local(_ key: String) -> String? {
        let value = text(key)
        return validID(value) ? value : nil
    }
}

func playlistRows(_ json: Row) -> [Pin] { playlistPicks(json).map { $0.pin } }

/// Playlist positions include unavailable entries. Queue positions never do.
public enum PlaylistSlot: Sendable {
    case playable(Int)
    case missing(MissingPlaylistTrack)
}

public struct MissingPlaylistTrack: Sendable {
    public let mayReview: Bool
    public let waiting: Bool
    public let title, artist, album: String
    public var sample: CatalogItem? {
        guard !waiting, !title.isEmpty, !artist.isEmpty else { return nil }
        return CatalogItem(kind: .track, title: title, artist: artist, context: album, requested: false)
    }
}

func playlistTracks(_ json: Row) -> [Track] {
    json.rows("tracks").compactMap(playlistSong)
}

func playlistPage(_ json: Row) -> TrackPage {
    var songs = [Track]()
    let editable = json["is_redacted"] as? Bool == false && (json["is_owner"] as? Bool == true || json["can_edit"] as? Bool == true)
    var order: [PlaylistSlot]?
    for row in json.rows("tracks") {
        if let track = playlistSong(row) {
            order?.append(.playable(songs.count))
            songs.append(track)
        } else {
            if order == nil { order = songs.indices.map(PlaylistSlot.playable) }
            func name(_ key: String) -> String { row.text(key).trimmingCharacters(in: .whitespacesAndNewlines) }
            let waiting = row.albumPlace == .waiting
            let review = !waiting && editable && row["source_type"] as? String == "" && row.local("id") != nil
            order?.append(.missing(MissingPlaylistTrack(mayReview: review, waiting: waiting, title: name("track_name"),
                                                      artist: name("artist_name"), album: name("album_name"))))
        }
    }
    return TrackPage(items: songs, next: nil, playlistOrder: order)
}

private func playlistSong(_ entry: Row) -> Track? {
    // A local file can still require approval. Shared on_server entries are playable.
    guard entry.albumPlace != .waiting else { return nil }
    let direct = entry.text("source_type") == "local"
    let available = (entry["available_sources"] as? [String])?.contains("local") == true
    guard direct || available, let key = entry.local("library_file_id") ?? (direct ? entry.local("track_source_id") : nil)
    else { return nil }
    return Track(id: key, title: entry.text("track_name"), artistName: entry.text("artist_name"),
                 albumId: entry.local("local_album_id") ?? entry.local("album_id") ?? "", albumTitle: entry.text("album_name"), loudness: Loudness(entry, library: true), seed: RadioSeed(entry), durationSeconds: entry.trackLength,
                 trackNumber: entry.positiveNumber("track_number"), discNumber: entry.positiveNumber("disc_number"),
                 year: entry.releaseYear, format: entry.sourceFormat,
                 coverTile: CollectionArt.trackCover(entry.text("cover_url")), sourceAudio: SourceAudio(entry))
}

extension Dictionary where Key == String, Value == Any {
    var stationPin: Pin? {
        let name = text("title").replacingOccurrences(of: "^Radio: *", with: "", options: [.regularExpression, .caseInsensitive])
        let seed = text("radio_seed_id")
        return Pin.station(type: text("radio_seed_type"), seed: seed, title: name.isEmpty ? seed : name)
    }
}

func discoverRows(_ json: Row, separateStations: Bool = false, owner: UUID? = nil) -> [Pick] {
    var picks = [Pick]()
    var anniversary = false
    func album(_ item: Row, _ shelf: String) {
        guard let id = item.local("local_id"), item["in_library"] as? Bool != false else { return }
        var pick = Pick(Pin(.album, id, item.text("title"), item.text("artist_name"), radioID: item.text("musicbrainz_id")), shelf)
        pick.anniversary = anniversary
        picks.append(pick)
    }
    func chart(_ row: Row) {
        let shelf = row.text("title")
        if let station = row.stationPin {
            picks.append(Pick(station, "Radio stations", art: CollectionArt(station: row)))
            if separateStations { return }
        }
        for item in row.rows("items") {
            switch item.text("kind") {
            case "album": album(item, shelf)
            case "track":
                // TrackRef has no playable local file ID. Open only a known local album.
                if row.text("source") == "local", row.text("type") == "tracks", let id = item.local("local_album_id") {
                    picks.append(Pick(Pin(.album, id, item.text("album_name"), item.text("artist_name")), shelf))
                }
            case "artist":
                if item["in_library"] as? Bool != false, let id = item.local("local_id") { picks.append(Pick(Pin(.artist, id, item.text("name"), radioID: item.text("musicbrainz_id")), shelf)) }
            case "genre": picks.append(Pick(Pin(.genre, item.text("name"), item.text("name")), shelf))
            default: continue
            }
        }
    }
    for section in json.rows("sections") {
        anniversary = section.text("key") == HomeShelf.anniversaries.rawValue
        let content = section.row("content")
        switch content.text("shape") {
        case "mixes":
            for mix in content.rows("mixes") {
                let contents = DailyMix(mix, owner: owner)
                if !contents.entries.isEmpty {
                    picks.append(Pick(Pin(.mix, mix.text("id"), mix.text("name")), "Daily mixes", contents.tracks,
                                      art: CollectionArt(mix: contents), mix: contents))
                }
            }
        case "shelf": chart(content.row("shelf"))
        case "shelves": content.rows("shelves").forEach(chart)
        case "because": content.rows("entries").forEach { chart($0.row("section")) }
        case "own_shelves":
            let own = content.row("own_shelves")
            own.rows("played_a_lot").forEach { album($0.row("album"), "Rediscover") }
            own.rows("never_played").forEach { album($0.row("album"), "Never played") }
        case "new_releases":
            content.row("new_releases").rows("releases").forEach { album($0.row("album"), "New releases") }
        case "picks":
            content.row("picks").rows("items").forEach { album($0.row("album"), "Top picks") }
        default: continue
        }
    }
    var seen = Set<String>()
    return picks.filter {
        !$0.pin.key.isEmpty && !$0.pin.title.isEmpty && seen.insert(($0.anniversary ? "milestone:" : "") + $0.pin.id).inserted
    }
}

public extension DroppedNeedle.LibrarySession {
    func discover() async throws -> [Pick] { discoverRows(try await read("discover"), owner: sessionScope) }
    func playlists() async throws -> [Pin] { playlistRows(try await read("playlists")) }

    internal func planRadio(_ seed: Row) async throws -> [Track] {
        var call = request("discover/radio/plan")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        var plan = seed
        plan["mode"] = "library"
        plan["count"] = seed["count"] as? Int ?? 25
        call.httpBody = try JSONSerialization.data(withJSONObject: plan)
        let reply = try await client.fetch(call, 1_048_576)
        guard reply.status == 200, let json = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let rows = json["tracks"] as? [Row] else { throw DNError.invalidResponse }
        var seen = Set<String>()
        let songs = rows.compactMap { row -> Track? in
            guard let flag = row["in_library"] as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID(),
                  flag.boolValue, let id = row.local("local_file_id"),
                  seen.insert(id).inserted else { return nil }
            let album = row.local("local_album_id")
            let group = UUID(uuidString: row.text("release_group_mbid"))?.uuidString.lowercased()
            return Track(id: id, title: row.text("track_name"), artistName: row.text("artist_name"),
                         albumId: album ?? "", albumTitle: row.text("album_name"), loudness: Loudness(row, library: true),
                         seed: RadioSeed(row), durationSeconds: row.trackLength, year: row.releaseYear, format: row.discoverFormat,
                         coverTile: album == nil ? group.map { "group:" + $0 } : nil, sourceAudio: SourceAudio(row))
        }
        return Array(songs.prefix(25))
    }

    internal func similar(_ id: String, limit: Int, allowMissing: Bool = false, place: AlbumPlace? = nil) async throws -> [Track] {
        try await soundMatches(id, limit: limit, allowMissing: allowMissing, place: place).map { $0.track }
    }

    func soundSeeds(_ text: String) async throws -> [Track] {
        let term = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard term.utf16.count >= 2 else { return [] }
        let page = try await tracks(favorites: false, term: term, limit: 12)
        var seen = Set<String>()
        return Array(page.items.filter { seen.insert($0.id).inserted }.prefix(12))
    }

    func soundMatches(_ id: String, limit: Int = 10, allowMissing: Bool = false, place: AlbumPlace? = nil) async throws -> [SoundMatch] {
        guard validID(id), (1...50).contains(limit) else { throw DNError.invalidResponse }
        // Preserve the 3.5 query for personal seeds and when access is unknown.
        var query = [URLQueryItem(name: "limit", value: String(limit))]
        if place == .server, libraryAccess?.restricted == false {
            query.append(URLQueryItem(name: "view", value: "server"))
        }
        let call = request("library/tracks/" + id + "/similar", query: query)
        let reply = try await client.fetch(call, 1_048_576)
        if reply.status == 404 {
            if allowMissing { return [] }
            throw SoundUnavailable.noData
        }
        if reply.status != 200 && String(decoding: reply.data, as: UTF8.self).contains("SOUND_ANALYSIS_OFF") {
            throw SoundUnavailable.disabled
        }
        guard reply.status == 200, let data = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let rows = data["tracks"] as? [Row] else { throw DNError.invalidResponse }
        var seen: Set<String> = [id]
        return Array(rows.compactMap { row -> SoundMatch? in
            guard let track = benchTrack(row), seen.insert(track.id).inserted else { return nil }
            return SoundMatch(track: track, row: row)
        }.prefix(limit))
    }

    func openRadio(_ pin: Pin, excludeTrackIDs: [String] = []) async throws -> [Track] {
        let cleaned = excludeTrackIDs.filter { !$0.isEmpty }
        if !cleaned.isEmpty {
            let fresh = try await planRadio(pin.radioRequest(excludeTrackIDs: cleaned))
            if !fresh.isEmpty { return fresh }
        }
        return try await planRadio(pin.radioRequest())
    }

    func open(_ pin: Pin, cursor: String? = nil) async throws -> TrackPage {
        switch pin.kind {
        case .radio:
            return TrackPage(items: try await openRadio(pin), next: nil)
        case .similar:
            return TrackPage(items: try await similar(pin.key, limit: 30), next: nil)
        case .smart: return TrackPage(items: try await resolveSmart(id: pin.key), next: nil)
        case .customMix, .localSmart, .catalogAlbum, .catalogArtist: throw DNError.invalidResponse
        case .mix:
            let mix = try await discover().first { $0.pin.id == pin.id }
            return TrackPage(items: mix?.tracks ?? [], next: nil, dailyMix: mix?.pin, mix: mix?.mix)
        case .track:
            return TrackPage(items: pin.track.map { [$0] } ?? [], next: nil)
        case .playlist:
            return try await playablePlaylist(pin.key)
        default:
            return try await tracks(favorites: false, cursor: cursor, source: pin)
        }
    }
}

/// A paged source may supply its total before the end of the queue is loaded.
public struct QueueCount: Sendable {
    private let windowStart: Int
    private let loaded: Int
    public let total: Int
    public let unknown: Bool
    public var label: String { String(total) + (unknown ? "+" : "") }

    public init(windowStart: Int, loaded: Int, next: QueueContinuation?) {
        self.windowStart = windowStart
        self.loaded = loaded
        let remaining = next?.extent?.remaining
        total = windowStart + loaded + (remaining ?? 0)
        unknown = next != nil && remaining == nil
    }

    public func position(index: Int, language: AppLanguage) -> String {
        let loadedOnly = unknown && windowStart == 0
        let format: InterfaceLabel = loadedOnly ? .queuePositionLoaded : .queuePosition
        let position = language[format]
            .replacingOccurrences(of: "{n}", with: String(windowStart + index + 1))
            .replacingOccurrences(of: "{total}", with: loadedOnly ? String(total) : label)
        if loadedOnly || (windowStart == 0 && loaded == total) { return position }
        let retained = language[.sortLoaded].replacingOccurrences(of: "{n}", with: String(loaded))
        let start = windowStart > 0 ? " · " + language[.queueFrom] + String(windowStart + 1) : ""
        return position + " · " + retained + start
    }
}

/// DN's cursor consumes source rows, while a listener can edit the loaded queue
/// and pages may overlap. Count only the rows still ahead of this cursor.
public struct QueueExtent: Codable, Equatable, Sendable {
    private let consumed: Int
    private let total: Int

    init?(consumed: Int, total: Int?) {
        guard let total, (1...1_000_000_000).contains(total), (0..<total).contains(consumed) else { return nil }
        self.consumed = consumed
        self.total = total
    }

    // Synthesized decoding of a saved queue bypasses the initializer above.
    public var remaining: Int? {
        guard (1...1_000_000_000).contains(total), (0..<total).contains(consumed) else { return nil }
        return total - consumed
    }

    public func appending(_ page: QueueExtent?) -> QueueExtent? {
        guard let page, page.total == total, remaining != nil, page.remaining != nil else { return nil }
        return QueueExtent(consumed: consumed + page.consumed, total: total)
    }
}

/// The queue retains this snapshot when the listener browses another screen.
public struct QueueContinuation: Codable, Equatable, Sendable {
    public private(set) var extent: QueueExtent?
    private var ownedAlbumOnly: Bool?
    let cursor: String
    let favorites, recent: Bool
    let source: Pin?
    let term: String
    let shuffle: Bool
    let account: AccountRules?
    let serverOrder: ServerOrder?
    let view: AlbumView?
    let filter: TrackFilter?

    public init(cursor: String, favorites: Bool, recent: Bool, source: Pin?, term: String = "", shuffle: Bool = false, filter: TrackFilter? = nil, account: AccountRules? = nil, serverOrder: ServerOrder? = nil, view: AlbumView = .mine, extent: QueueExtent? = nil) {
        self.extent = extent
        self.view = view == .mine ? nil : view
        self.account = account
        self.serverOrder = serverOrder
        self.cursor = cursor
        self.favorites = favorites
        self.recent = recent
        self.source = source
        self.term = term
        self.shuffle = shuffle
        self.filter = filter
    }

    public init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        // Only the optional count is expendable. A broken cursor or filter must
        // still fail restoration rather than silently widening the query.
        let saved = try? fields.decode(QueueExtent.self, forKey: .extent)
        extent = saved?.remaining == nil ? nil : saved
        cursor = try fields.decode(String.self, forKey: .cursor)
        favorites = try fields.decode(Bool.self, forKey: .favorites)
        recent = try fields.decode(Bool.self, forKey: .recent)
        source = try fields.decodeIfPresent(Pin.self, forKey: .source)
        term = try fields.decode(String.self, forKey: .term)
        shuffle = try fields.decode(Bool.self, forKey: .shuffle)
        filter = try fields.decodeIfPresent(TrackFilter.self, forKey: .filter)
        account = try fields.decodeIfPresent(AccountRules.self, forKey: .account)
        serverOrder = try fields.decodeIfPresent(ServerOrder.self, forKey: .serverOrder)
        view = try fields.decodeIfPresent(AlbumView.self, forKey: .view)
        ownedAlbumOnly = try fields.decodeIfPresent(Bool.self, forKey: .ownedAlbumOnly)
        if ownedAlbumOnly == true && source?.kind != .album { throw DNError.invalidResponse }
    }

    public func forAlbum(partial: Bool) -> Self {
        guard partial else { return self }
        var result = self
        result.ownedAlbumOnly = true
        result.extent = nil
        return result
    }

    public func advanced(to cursor: String, fetched: QueueExtent? = nil) -> Self {
        Self(cursor: cursor, favorites: favorites, recent: recent, source: source, term: term, shuffle: shuffle, filter: filter, account: account, serverOrder: serverOrder, view: view ?? .mine, extent: extent?.appending(fetched))
            .forAlbum(partial: ownedAlbumOnly == true)
    }

    public func load(_ session: DroppedNeedle.LibrarySession, limit: Int = 40) async throws -> TrackPage {
        if ownedAlbumOnly == true && source?.kind != .album { throw DNError.invalidResponse }
        let page = try await session.tracks(favorites: favorites, cursor: cursor, source: source, recent: recent, term: term,
                                            shuffle: shuffle, filter: filter ?? TrackFilter(), limit: limit,
                                            account: account, serverOrder: serverOrder, view: view ?? .mine)
        // Preserve the server cursor even if this page has no owned songs.
        guard ownedAlbumOnly == true else { return page }
        return TrackPage(items: page.items.albumPlayback(partial: true), next: page.next)
    }
}

public struct QueuePage: Sendable {
    public let additions: [Track]
    public let next: QueueContinuation?
    var fetched: QueueExtent? = nil
}

public extension QueueContinuation {
    // Read the current queue after each response so edits made in flight count.
    // Bound automatic work and preserve the next cursor for manual continuation.
    @MainActor func upcomingPage(current: () throws -> [Track],
                                 load: (QueueContinuation) async throws -> TrackPage) async throws -> QueuePage {
        var request = self
        var visited: Set<String> = [cursor]
        var fetched: QueueExtent?
        for attempt in 0..<4 {
            try Task.checkCancellation()
            let page = try await load(request)
            try Task.checkCancellation()
            fetched = attempt == 0 ? page.extent : fetched?.appending(page.extent)
            let additions = try page.additions(to: current())
            let next = try page.next.map { cursor in
                guard visited.insert(cursor).inserted else { throw DNError.invalidResponse }
                return request.advanced(to: cursor, fetched: page.extent)
            }
            guard additions.isEmpty, let following = next else {
                return QueuePage(additions: additions, next: next, fetched: fetched)
            }
            request = following
        }
        return QueuePage(additions: [], next: request, fetched: fetched)
    }
}

public extension TrackPage {
    func additions(to queue: [Track]) -> [Track] {
        var seen = Set(queue.map(\.id))
        return items.filter { seen.insert($0.id).inserted }
    }
}
