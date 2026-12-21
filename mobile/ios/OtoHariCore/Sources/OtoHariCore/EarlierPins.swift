import Foundation

/// Read-only review. Match local keys before appending anything to a Home draft.
public struct EarlierPins: Sendable {
    public private(set) var pins = [Pin]()
    public private(set) var mixes = [LibraryMix]()
    public private(set) var smart = [DeviceList]()
    public private(set) var skipped = 0
    public private(set) var existing = 0

    public func adding(to draft: HomeLayout) -> HomeLayout {
        var known = Set(draft.mixes.map(\.id))
        var lists = Set(draft.smart.map(\.id))
        return HomeLayout(pins: draft.pins + pins, recent: draft.recent, shelves: draft.shelves,
                          mixes: draft.mixes + mixes.filter { known.insert($0.id).inserted },
                          smart: draft.smart + smart.filter { lists.insert($0.id).inserted }, titles: draft.titles)
    }

    public var playlistPins: [Pin] {
        pins.filter { $0.kind == .playlist || $0.kind == .smart || $0.kind == .localSmart }
    }

    // Manual recovery can select just one pin without resetting the startup migration.
    public func addingPlaylists(to draft: HomeLayout, only: Pin? = nil) -> HomeLayout {
        let additions = playlistPins.filter { only == nil || $0.id == only?.id }
        let local = Set(additions.filter { $0.kind == .localSmart }.map(\.id))
        var known = Set(draft.smart.map(\.id))
        let definitions = smart.filter { local.contains($0.pin.id) && known.insert($0.id).inserted }
        return HomeLayout(pins: draft.pins + additions, recent: draft.recent, shelves: draft.shelves,
                          mixes: draft.mixes, smart: draft.smart + definitions, titles: draft.titles)
    }

    private typealias Row = [String: Any]
    private static func field(_ row: Row, _ key: String) -> String? {
        guard let text = row[key] as? String, text.utf16.count <= 1024,
              !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              text.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return text
    }

    // Never infer a library ID from a display name, a different artist credit or an ambiguous edition.
    private struct LibraryIDs {
        private var matches = [String: String]()

        mutating func add(_ track: Track) {
            add("album", track.seed?.album, track.albumId)
            add("artist", track.seed?.artist, track.artistId)
        }

        private mutating func add(_ kind: String, _ mbid: String?, _ id: String?) {
            guard let mbid, let id, validID(id), id.utf16.count <= 1024,
                  !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  id.rangeOfCharacter(from: .controlCharacters) == nil else { return }
            let key = kind + ":" + mbid.lowercased()
            if let previous = matches[key], previous != id { matches[key] = "" }
            else { matches[key] = id }
        }

        func resolve(_ kind: String, _ id: String, _ catalog: String?) -> String? {
            guard let catalog, let uuid = UUID(uuidString: catalog),
                  uuid.uuidString.lowercased() == catalog.lowercased(), id.lowercased() == catalog.lowercased(),
                  let match = matches[kind + ":" + catalog.lowercased()], !match.isEmpty else { return nil }
            return match
        }
    }

    public init(raw: String, draft: HomeLayout, allowSmart: Bool = true, downloads: [Track] = []) throws {
        guard raw.utf16.count <= 2_097_152,
              let source = try JSONSerialization.jsonObject(with: Data(raw.utf8)) as? Row,
              let rows = source["pins"] as? [Any], let definitions = source["mixes"] as? [Any]
        else { throw DNError.invalidResponse }
        let plans = source["lastTracks"] as? Row ?? [:]
        var known = Dictionary(draft.mixes.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var lists = Dictionary(draft.smart.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        var seen = Set(draft.pins.map(\.id))
        // A restored pin must refer to the matching local definition, including any newer edits.
        for value in source["smartLists"] as? [Any] ?? [] {
            guard allowSmart, let row = value as? Row, let list = EarlierSmart.read(row) else { skipped += 1; continue }
            guard lists[list.id] == nil else { existing += 1; continue }
            lists[list.id] = list
            smart.append(list)
        }
        for value in definitions {
            guard let row = value as? Row, let mix = Self.mix(row, plans) else { skipped += 1; continue }
            guard known[mix.id] == nil else { existing += 1; continue }
            known[mix.id] = mix
            mixes.append(mix)
        }
        lazy var library: LibraryIDs = {
            var index = LibraryIDs()
            for track in downloads { index.add(track) }
            for pin in draft.pins where pin.kind == .track {
                if let track = pin.track { index.add(track) }
            }
            // Match only songs accepted by this review, even when the catalog pin
            // precedes the song. Native edits and the first valid occurrence win.
            var tracks = Set(draft.pins.map(\.id))
            for value in rows {
                guard let row = value as? Row, row["kind"] as? String == "track",
                      let pin = Self.trackPin(row), tracks.insert(pin.id).inserted,
                      let song = pin.track else { continue }
                index.add(song)
            }
            return index
        }()
        for value in rows {
            guard let row = value as? Row, let pin = Self.pin(row, known, lists, plans, { library }) else { skipped += 1; continue }
            guard seen.insert(pin.id).inserted else { existing += 1; continue }
            pins.append(pin)
        }
    }

    private static func mix(_ row: Row, _ plans: Row) -> LibraryMix? {
        guard let key = field(row, "id"), let id = UUID(uuidString: key), let title = field(row, "title"),
              let items = row["seeds"] as? [Row], (1...8).contains(items.count) else { return nil }
        let mode: MixMode
        switch field(row, "mode") {
        case "artists": mode = .artists
        case "albums": mode = .albums
        default: return nil
        }
        var seeds = [MixSeed]()
        for item in items {
            guard let seed = field(item, "id"), let name = field(item, "title"),
                  let artist = item["artist"] as? String, let artistID = item["artistMbid"] as? String else { return nil }
            seeds.append(MixSeed(id: seed.lowercased(), title: name, artist: artist, artistId: artistID.lowercased()))
        }
        var mix = LibraryMix(id: id, title: title, mode: mode, seeds: seeds)
        var seen = Set<String>()
        if let tracks = plans["[\"mix\",\"\",\"\(key)\"]"] as? [Any] {
            var plan = [String]()
            for value in tracks {
                guard let track = value as? Row, let file = field(track, "id"),
                      validID(file), seen.insert(file).inserted else { continue }
                plan.append(file)
                if plan.count == 25 { break }
            }
            mix.lastPlan = plan
        }
        return mix.valid ? mix : nil
    }

    private static func trackPin(_ row: Row) -> Pin? {
        guard let id = field(row, "id"), validID(id), let title = field(row, "title"),
              var track = (row["track"] ?? Row()) as? Row,
              track["id"] == nil || field(track, "id") == id else { return nil }
        track["id"] = id
        track["title"] = title
        for (key, target) in [("artist","artist"), ("album","album"), ("localId","albumId"), ("mbid","releaseGroupMbid")] {
            if let text = field(row, key) { track[target] = text }
        }
        return try? Track.earlierDownload(track).pin
    }

    private static func pin(_ row: Row, _ mixes: [UUID: LibraryMix], _ lists: [UUID: DeviceList], _ plans: Row,
                            _ library: () -> LibraryIDs) -> Pin? {
        guard let id = field(row, "id"), let title = field(row, "title"), let kind = field(row, "kind") else { return nil }
        switch kind {
        case "artist", "album":
            let catalog = field(row, "mbid")
            let missing = row["localId"] == nil || row["localId"] is NSNull
            let local = missing ? library().resolve(kind, id, catalog) : field(row, "localId")
            if missing, local == nil, let catalog, id.lowercased() == catalog.lowercased() {
                return Pin.catalog(kind == "artist" ? .catalogArtist : .catalogAlbum, key: catalog,
                                   title: title, detail: field(row, "artist") ?? "")
            }
            guard let local, validID(local) else { return nil }
            return Pin(kind == "artist" ? .artist : .album, local, title, field(row, "artist") ?? "",
                       radioID: catalog)
        case "track": return trackPin(row)
        case "genre": return Pin(.genre, id, title)
        case "playlist", "dn-smart":
            guard validID(id) else { return nil }
            return Pin(kind == "playlist" ? .playlist : .smart, id, title)
        case "smart":
            let key = id.hasPrefix("smart-") ? String(id.dropFirst(6)) : id
            return UUID(uuidString: key).flatMap { lists[$0]?.pin }
        case "mix": return UUID(uuidString: id).flatMap { mixes[$0]?.pin }
        case "station":
            guard let seed = field(row, "stationType"), let station = Pin.station(type: seed, seed: id, title: title)
            else { return nil }
            let encoder = JSONEncoder()
            encoder.outputFormatting = .withoutEscapingSlashes
            guard let data = try? encoder.encode(["station", seed, id]),
                  let batch = plans[String(decoding: data, as: UTF8.self)] as? [Any] else { return station }
            return station.withBatch(batch.lazy.compactMap { ($0 as? Row).flatMap { field($0, "id") } })
        default: return nil
        }
    }
}
