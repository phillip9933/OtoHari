import Foundation
import CoreFoundation

/// Read Home and optional Library filter placements from dn.mobile.boards.v2 or the older dn.mobile.layout.v1 Home list.
/// Keep only supported, visible sections. The original document and account identifiers stay out of the preview.
public struct SavedHome: Sendable {
    public static let limit = 65536
    public let setup: HomeSetup
    public let skipped: Int
    public let customTitles: Int
    public let filterCount: Int
    public let withLibrary: HomeSetup?
    public let libraryNames: [String]
    public let librarySkipped: Int

    private static let library: [String: HomeShelf] = [
        "library-albums": .libraryAlbums, "library-artists": .libraryArtists,
        "library-tracks": .tracks, "library-playlists": .playlists,
        "library-genres": .libraryGenres, "library-recently-added": .added, "library-recently-played": .listens
    ]
    private static let discover: [String: HomeShelf] = {
        let direct: [HomeShelf] = [.week, .past, .later, .taste, .told, .mixes, .stations, .genres, .anniversaries,
                                   .following, .followedReleases, .concerts, .forPlaylist, .byEar, .newReleases]
        var result: [String: HomeShelf] = ["discover-popular_albums": .popularMonth,
            "discover-trending_artists": .trendingMonth, "discover-your_top_albums": .topMonth]
        for shelf in ShelfCategory.recommendations.shelves + direct { result["discover-" + shelf.rawValue] = shelf }
        return result
    }()

    private static let modernDiscoverIDs = [
        "discover_queue": "weekly_set",
        "top_picks": "weekly_set",
        "listeners_like_you": "weekly_set",
        "artists_you_might_like": "weekly_set",
        "because_you_listen_to": "taste",
        "popular_in_your_genres": "popular_albums",
        "fresh_releases": "new_from_your_artists",
        "new_from_followed": "new_from_your_artists",
        "missing_essentials": "gaps_in_your_artists",
        "rediscover": "from_your_shelves",
        "unexplored_genres": "genre_list",
        "globally_trending": "trending_artists"
    ]
    private static let retiredDiscoverIDs = [
        "lastfm_recent_scrobbles", "lastfm_weekly_artist_chart", "lastfm_weekly_album_chart"
    ]

    private static func migratedDiscoverKey(_ key: String) -> String? {
        retiredDiscoverIDs.contains(key) ? nil : (modernDiscoverIDs[key] ?? key)
    }

    private static func shelves(_ id: String) -> [HomeShelf] {
        if id == "discover-from_your_shelves" || id == "discover-rediscover" { return [.rediscover, .neverPlayed] }
        if let shelf = library[id] ?? discover[id] { return [shelf] }
        return []
    }

    static func display(_ row: Row, _ id: String) -> ShelfDisplay {
        let item = row["display"] as? Row ?? [:]
        let art = ["albums", "recently-added", "weekly_set", "past_weeks", "from_your_shelves",
                   "gaps_in_your_artists", "new_from_your_artists", "top_picks", "discover_queue",
                   "releases", "rediscover", "anniversaries", "essentials", "because_you_listen_to"]
            .contains { id.contains($0) }
        func size(_ key: String, _ fallback: Int) -> Int {
            guard let n = item[key] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(),
                  let number = n as? Int, (1...6).contains(number) else { return fallback }
            return number
        }
        let grid: Bool
        switch item.text("layout") {
        case "list": grid = false
        case "grid": grid = true
        default: grid = art
        }
        return ShelfDisplay(grid: grid, columns: size("columns", 2), listColumns: size("listColumns", 1),
                            rows: size("rows", art ? 2 : 3), density: ShelfDisplay.Density(rawValue: item.text("density")) ?? .normal,
                            preview: row["preview"] as? Bool ?? true)
    }

    public init?(_ raw: String, current: HomeSetup, blocks: [LibraryBlock] = LibraryLayout().visible) {
        guard raw.utf8.count <= Self.limit, !raw.utf8.contains(0),
              raw.utf8.filter({ $0 == 123 || $0 == 91 }).count <= 512,
              let value = try? JSONSerialization.jsonObject(with: Data(raw.utf8)) else { return nil }
        let modern = (value as? Row)?["modern"] as? Bool == true
        var hidden = Set<String>()
        var definitions: [Any] = []
        var libraryRows = [Any]()
        var libraryHidden = Set<String>()
        let rows: [Row]
        var pinsOnly = false
        if let legacy = value as? [Row] {
            rows = legacy
        } else {
            guard let boards = value as? Row, let saved = boards["filters"] as? [Any],
                  let layouts = boards["layouts"] as? Row else { return nil }
            definitions = saved
            if let home = layouts["home"] {
                guard let list = home as? [Row] else { return nil }
                // Only a saved empty Home explicitly asks for pins alone. A missing
                // Home or a list of unsupported shelves must not clear the board.
                pinsOnly = list.isEmpty
                rows = list
            } else { rows = [] }
            if let library = layouts["library"] {
                guard let list = library as? [Any] else { return nil }
                libraryRows = list
            }
            if let initial = boards["initialHidden"] {
                guard let board = initial as? Row else { return nil }
                if let values = board["library"] {
                    guard let ids = values as? [String] else { return nil }
                    libraryHidden = Set(ids)
                }
                if let values = board["home"] {
                    guard let ids = values as? [String] else { return nil }
                    hidden = Set(ids)
                }
            }
        }
        guard rows.count <= 192, libraryRows.count <= 192 else { return nil }
        var filters = SavedHomeFilters(definitions, current: current.filters)
        var order = [HomeShelf](), seen = Set<String>()
        var styles = current.displays
        var names = current.titles
        var ignored = 0, titles = 0
        for (i, row) in rows.enumerated() {
            guard var id = row["id"] as? String else { return nil }
            if modern && id.hasPrefix("discover-") {
                guard let key = Self.migratedDiscoverKey(String(id.dropFirst("discover-".count))) else {
                    ignored += 1
                    continue
                }
                id = "discover-" + key
            }
            for key in ["hidden", "preview"] where row[key] != nil {
                guard let flag = row[key] as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID() else { return nil }
            }
            guard seen.insert(id).inserted, !hidden.contains(id), row["hidden"] as? Bool != true else { continue }
            if id.hasPrefix("library-filter-") {
                let supported = filters.place(id, after: order.count, boardIndex: i) { kind in
                    Self.display(row, kind == .albums ? "library-albums" : id)
                }
                if !supported { ignored += 1 }
                continue
            }
            let targets = Self.shelves(id).filter { !order.contains($0) }
            guard !targets.isEmpty else { ignored += 1; continue }
            if let raw = row["title"] as? String, raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                names.removeValue(forKey: targets[0])
            }
            if let title = HomeLayout.cleanTitle(row["title"] as? String) {
                names[targets[0]] = title
                titles += 1
            }
            order += targets
            for shelf in targets where shelf.shortcut == nil { styles[shelf.rawValue] = Self.display(row, id) }
        }
        filterCount = filters.names.count
        let hasHome = pinsOnly || !order.isEmpty || filterCount > 0
        setup = !hasHome ? current : HomeSetup(
            order: HomeArrangement(HomeLayout(recent: false, shelves: order)), displays: styles, filters: filters.result, titles: names)

        var position = 0, omitted = 0
        seen.removeAll()
        for (i, item) in libraryRows.enumerated() {
            guard let row = item as? Row else { continue }
            guard let id = row["id"] as? String, !libraryHidden.contains(id) else { continue }
            if let hidden = row["hidden"] {
                guard let flag = hidden as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID(), !flag.boolValue else { continue }
            }
            guard seen.insert(id).inserted else { continue }
            if id.hasPrefix("library-filter-") {
                if let preview = row["preview"] {
                    guard let flag = preview as? NSNumber, CFGetTypeID(flag) == CFBooleanGetTypeID() else { omitted += 1; continue }
                }
                let placed = filters.place(id, after: position, boardIndex: i, library: true) { kind in
                    Self.display(row, kind == .albums ? "library-albums" : id)
                }
                if !placed { omitted += 1 }
            } else if let index = blocks.firstIndex(where: { id == "library-" + $0.rawValue }) {
                position = index + 1
            }
        }
        librarySkipped = omitted
        libraryNames = Array(filters.names.dropFirst(filterCount))
        guard hasHome || !libraryNames.isEmpty else { return nil }
        withLibrary = libraryNames.isEmpty ? nil : HomeSetup(order: setup.order, displays: setup.displays,
                                                              filters: filters.result, titles: setup.titles)
        skipped = ignored
        customTitles = titles
    }
}
