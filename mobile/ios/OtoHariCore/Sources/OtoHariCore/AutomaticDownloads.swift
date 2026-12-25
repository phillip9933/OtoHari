import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct DownloadCollection: Codable, Sendable, Identifiable, Equatable {
    public enum Kind: String, Codable, Sendable {
        case recent, favorites, album, artist, playlist, smart, device, filter
        public var label: String {
            switch self {
            case .recent: return "Recently added"
            case .favorites: return "Favorites"
            case .smart: return "DN smart playlist"
            case .device: return "Device smart playlist"
            case .filter: return "Filtered section"
            default: return rawValue.capitalized
            }
        }
    }
    public let kind: Kind
    public let key, name: String
    public private(set) var importedFilter: FilteredSection?
    public var id: String { kind.rawValue + ":" + key }
    public var top: Bool { kind == .recent || kind == .favorites }
    public var valid: Bool {
        if let importedFilter, kind != .filter || !importedFilter.valid || importedFilter.id.uuidString != key { return false }
        return (top ? key.isEmpty : validID(key)) && !name.isEmpty && name.utf16.count <= 4096
    }
    public static let recent = DownloadCollection(.recent)
    public static let favorites = DownloadCollection(.favorites)
    private init(_ kind: Kind) {
        self.kind = kind
        key = ""
        name = kind.label
    }

    public init?(_ section: FilteredSection, snapshot: Bool = false) {
        guard section.valid else { return nil }
        kind = .filter
        if snapshot { importedFilter = section }
        key = section.id.uuidString
        name = section.name
    }

    public init?(_ pin: Pin) {
        switch pin.kind {
        case .album: kind = .album
        case .artist: kind = .artist
        case .playlist: kind = .playlist
        case .smart: kind = .smart
        case .localSmart: kind = .device
        default: return nil
        }
        key = pin.key
        name = pin.title
        guard valid else { return nil }
    }
}

public struct DownloadPolicy: Codable, Equatable, Sendable {
    public static let limits = [128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768]
    public var sources = [DownloadCollection]()
    public var limitMiB = 512
    public var unmetered = true
    // Missing on existing phones. Keep the original policy decodable and opt in explicitly.
    private var wifiWindow: ReadAhead?
    private var cellularWindow: ReadAhead?
    public var aheadWifi: ReadAhead {
        get { wifiWindow ?? ReadAhead() }
        set { wifiWindow = newValue == ReadAhead() ? nil : newValue }
    }
    public var aheadCellular: ReadAhead {
        get { cellularWindow ?? ReadAhead() }
        set { cellularWindow = newValue == ReadAhead() ? nil : newValue }
    }
    public var readsAhead: Bool { aheadWifi.count > 0 || aheadCellular.count > 0 }
    private var cachePlayed: Bool?
    private var playbackLimit: Int?
    public var cachePlayback: Bool {
        get { cachePlayed == true }
        set { cachePlayed = newValue ? true : nil }
    }
    public var cacheMiB: Int {
        get { playbackLimit ?? 512 }
        set { playbackLimit = newValue == 512 ? nil : newValue }
    }
    public var cacheBytes: Int64 { Self.limits.contains(cacheMiB) ? Int64(cacheMiB) * 1048576 : 0 }
    private var backgroundUpdates: Bool?
    public var background: Bool {
        get { backgroundUpdates == true }
        set { backgroundUpdates = newValue ? true : nil }
    }
    private var downloadQuality: String?
    public var quality: StreamQuality {
        get { StreamQuality(key: downloadQuality) }
        set { downloadQuality = newValue == StreamQuality() ? nil : newValue.key }
    }
    public var scheduled: Bool { background && !sources.isEmpty && valid }
    // Older indexes saved artwork and lyrics by default. Retain the waveform choice when disabled.
    private var includeExtras: Bool?
    public var completeDownloads: Bool {
        get { includeExtras != false }
        set { includeExtras = newValue ? nil : false }
    }
    private var prepareWaveforms: Bool?
    public var waveforms: Bool {
        get { prepareWaveforms == true }
        set { prepareWaveforms = newValue ? true : nil }
    }
    public var bytes: Int64 { Int64(limitMiB) * 1048576 }
    public var valid: Bool {
        (downloadQuality == nil || downloadQuality == quality.key)
            && aheadWifi.valid && aheadCellular.valid
            && Self.limits.contains(limitMiB) && Self.limits.contains(cacheMiB) && sources.count <= 32 && sources.allSatisfy(\.valid)
            && Set(sources.map(\.id)).count == sources.count
    }
    public init() {}

    /// Recommended playback cache defaults for brand-new installs with no saved index on disk.
    public static var freshInstallDefault: DownloadPolicy {
        var policy = DownloadPolicy()
        policy.cachePlayback = true
        policy.cacheMiB = 2048
        return policy
    }
}

// A contributor can share a song with another parent. Positions reference the unique list for this filter.
struct DownloadGroup: Codable, Equatable, Sendable {
    let parent: DownloadCollection
    let positions: [Int]
}

public struct DownloadIndex: Codable, Equatable, Sendable {
    private var version = 1
    public var policy = DownloadPolicy()
    public var excluded = Set<String>()
    public var members = [String: [String]]()
    var groups: [String: [DownloadGroup]]?
    // A device list can be edited in place. Only replay membership for the synced rules.
    var deviceRules: [String: SmartRules]?
    public var refreshed: TimeInterval = 0
    public init() {}
    public var valid: Bool {
        let keys = Set(policy.sources.map(\.id))
        return version == 1 && policy.valid && excluded.allSatisfy(validID)
            && members.allSatisfy { keys.contains($0.key) && $0.value.allSatisfy(validID) }
    }
    public func encodedForStorage(limit: Int = 8_388_608) throws -> Data {
        guard valid else { throw DNError.invalidResponse }
        let data = try JSONEncoder().encode(self)
        if data.count <= limit { return data }
        // Retain the original membership even when the optional grouping exceeds the file size limit.
        guard groups != nil else { throw DNError.invalidResponse }
        var flat = self
        flat.groups = nil
        return try flat.encodedForStorage(limit: limit)
    }

    public static let refreshInterval: TimeInterval = 6 * 60 * 60
    public func due(now: TimeInterval, pauseUntil: TimeInterval) -> Bool {
        now >= pauseUntil && (refreshed <= 0 || refreshed > now || now - refreshed >= Self.refreshInterval)
    }
    public func backgroundDue(now: TimeInterval, pauseUntil: TimeInterval, online: Bool, unmetered: Bool) -> Bool {
        policy.scheduled && online && (!policy.unmetered || unmetered) && due(now: now, pauseUntil: pauseUntil)
    }
    public func editing(_ next: DownloadPolicy) -> Self {
        var latest = self
        latest.policy = next
        latest.refreshed = 0
        let keys = Set(next.sources.map(\.id))
        latest.deviceRules = deviceRules?.filter { keys.contains($0.key) }
        latest.groups = groups?.filter { keys.contains($0.key) }
        latest.members = members.filter { keys.contains($0.key) }
        return latest
    }
}

public struct DownloadPlan: Sendable {
    public let index: DownloadIndex
    public let wanted: [Track]
    public let incomplete: Bool
}

public extension DroppedNeedle.LibrarySession {
    func downloadPlan(_ index: DownloadIndex, lists: [DeviceList], filters: [FilteredSection] = []) async throws -> DownloadPlan {
        guard index.valid else { throw DNError.invalidResponse }
        var latest = index
        var groups = index.groups ?? [:]
        latest.refreshed = 0
        var wanted = [Track](), seen = index.excluded
        var count = 0, incomplete = false
        for (position, source) in index.policy.sources.enumerated() {
            try Task.checkCancellation()
            let songs: [Track]
            switch source.kind {
            case .playlist:
                let result = try await playablePlaylist(source.key, automatic: true)
                songs = result.items
                if result.playlistOrder != nil { incomplete = true }
            case .smart: songs = try await resolveSmart(id: source.key, automatic: true)
            case .filter:
                guard let section = source.importedFilter ?? filters.first(where: { $0.id.uuidString == source.key }) else {
                    // Keep previous membership if this device no longer has the definition.
                    incomplete = true
                    continue
                }
                guard let updated = DownloadCollection(section) else { throw DNError.invalidResponse }
                if source.importedFilter == nil { latest.policy.sources[position] = updated }
                let result = try await filterTracks(section, updated)
                songs = result.songs
                groups[source.id] = result.groups.isEmpty ? nil : result.groups
            case .device:
                guard let list = lists.first(where: { $0.id.uuidString == source.key }), list.valid else {
                    // A missing definition cannot authorize pruning or block unrelated sources.
                    incomplete = true
                    continue
                }
                songs = try await resolveSmart(rules: list.rules, automatic: true)
                if latest.deviceRules == nil { latest.deviceRules = [:] }
                latest.deviceRules?[source.id] = list.rules
            default: songs = try await collectionTracks(source)
            }
            count += songs.count
            if count > 50000 { throw SmartLimit() }
            latest.members[source.id] = songs.map(\.id)
            wanted.append(contentsOf: songs.filter { seen.insert($0.id).inserted })
        }
        latest.groups = groups.isEmpty ? nil : groups
        return DownloadPlan(index: latest, wanted: wanted, incomplete: incomplete)
    }

    func favoriteIDs() async throws -> Set<String> {
        Set(try await collectionTracks(.favorites, allFavorites: true).map { $0.id })
    }

    // Resolve all parents before expanding albums or artists. A partial snapshot
    // cannot authorize deleting any previously downloaded audio.
    private func filterTracks(_ section: FilteredSection, _ collection: DownloadCollection) async throws
        -> (songs: [Track], groups: [DownloadGroup]) {
        let source = section.source(onHome: false)
        if section.kind == .songs {
            let rules = source.playlistRules
            if rules.count > 0 { return (try await resolveSmart(rules: rules, automatic: true), []) }
            return (try await collectionTracks(collection, order: rules.filter), [])
        }
        var parents = [DownloadCollection](), seen = Set<String>(), cursors = Set<String>()
        var cursor: String?, total: Int?
        repeat {
            try Task.checkCancellation()
            let json = try await read("library/" + source.destination.rawValue, query: section.collectionParams(cursor))
            guard let size = json["total"] as? Int, total == nil || total == size else { throw PlaylistChanged() }
            if size > 100 { throw SmartLimit() }
            total = size
            let page = try source.collections(json, cursor: cursor)
            for pick in page.picks {
                guard let parent = DownloadCollection(pick.pin), seen.insert(parent.id).inserted else { throw PlaylistChanged() }
                parents.append(parent)
            }
            cursor = page.next
            if let cursor {
                guard !page.picks.isEmpty, parents.count < size, cursors.insert(cursor).inserted else { throw PlaylistChanged() }
            }
        } while cursor != nil
        guard parents.count == total else { throw PlaylistChanged() }
        var songs = [Track](), offsets = [String: Int](), groups = [DownloadGroup]()
        var count = 0
        for parent in parents {
            let tracks = try await collectionTracks(parent)
            let positions = try tracks.map { track -> Int in
                if let offset = offsets[track.id] { return offset }
                guard songs.count < 10000 else { throw SmartLimit() }
                offsets[track.id] = songs.count
                songs.append(track)
                return songs.count - 1
            }
            count += positions.count
            if count <= 10000 && !positions.isEmpty {
                groups.append(DownloadGroup(parent: parent, positions: positions))
            }
        }
        // Preserve the full flat list even when the number of overlapping credits exceeds the cache budget.
        let characters = groups.reduce(0) { $0 + $1.parent.name.utf16.count }
        return (songs, count <= 10000 && characters <= 16384 ? groups : [])
    }

    /// Resolve every page before queuing any audio. A stale or different edition cannot authorize a partial save.
    func albumDownloadTracks(_ album: Pin, loaded: [Track]) async throws -> [Track] {
        guard album.kind == .album, !loaded.isEmpty, let collection = DownloadCollection(album) else {
            throw DNError.invalidResponse
        }
        let songs = try await collectionTracks(collection)
        let ids = Set(songs.map(\.id))
        guard loaded.allSatisfy({ $0.albumId == album.key && ids.contains($0.id) }) else { throw PlaylistChanged() }
        return songs
    }

    private func collectionTracks(_ source: DownloadCollection, allFavorites: Bool = false,
                                  order: TrackFilter? = nil) async throws -> [Track] {
        let latest = source.top && !allFavorites
        struct Page: Decodable {
            let total: Int
            let items: [Track]
            let next: String?
        }
        let limit = latest ? 25 : 100
        var params = ["limit": String(limit), "sort": latest ? "date_added" : "album",
                      "order": latest ? "desc" : "asc"]
        switch source.kind {
        case .favorites: params["favorites"] = "true"
        case .recent: break
        case .filter:
            guard let order else { throw DNError.invalidResponse }
            params = ["limit": String(limit)]
            for pair in try order.parameters(ordered: true) { params[pair.name] = pair.value }
        case .artist: params["artist_id"] = source.key
        case .album: params["album_id"] = source.key
        default: throw DNError.invalidResponse
        }
        var songs = [Track]()
        var ids = Set<String>(), cursors = Set<String>()
        var total: Int?
        while true {
            try Task.checkCancellation()
            let query = params.sorted { $0.key < $1.key }.map { URLQueryItem(name: $0.key, value: $0.value) }
            let reply = try await client.fetch(request("library/tracks", query: query), 8_388_608)
            guard reply.status == 200 else { throw DNError.invalidResponse }
            let page = try reply.decode(Page.self)
            guard page.items.count <= limit, total == nil || page.total == total else { throw PlaylistChanged() }
            total = page.total
            for track in page.items {
                guard validID(track.id), validID(track.albumId), ids.insert(track.id).inserted,
                      source.kind != .album || source.key == track.albumId else { throw PlaylistChanged() }
                songs.append(track)
            }
            if songs.count > 10000 { throw SmartLimit() }
            guard let after = page.next else {
                guard songs.count == page.total else { throw PlaylistChanged() }
                break
            }
            guard !page.items.isEmpty, songs.count < page.total, (1...8192).contains(after.count),
                  cursors.insert(after).inserted else { throw PlaylistChanged() }
            if latest {
                guard songs.count == 25 else { throw PlaylistChanged() }
                break
            }
            params["after"] = after
        }
        return songs
    }
}
