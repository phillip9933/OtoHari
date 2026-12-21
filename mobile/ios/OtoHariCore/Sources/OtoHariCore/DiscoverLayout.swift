import Foundation

public enum DiscoverBlock: String, CaseIterable, Sendable {
    case week = "weekly_set", further, later, past = "past_weeks", byEar = "sound_bench", taste
    case charts, year, requests, settings = "weekly_settings"
    case playlist = "playlist_discovery"
    case suggestions, releases = "new_from_your_artists", gaps = "gaps_in_your_artists"
    case albums = "from_your_shelves", mixes = "daily_mixes", stations = "radio_sections", genres = "genre_list"

    case anniversaries
    case told, groups = "taste_groups"
    case nextPick = "discover_preview"
    case weekPreview = "preview_week", furtherPreview = "preview_further"
    case laterPreview = "preview_later", pastPreview = "preview_past", keptPreview = "preview_kept"
    case following, followedReleases = "releases", concerts

    case popularMonth = "popular_month", trendingMonth = "trending_month", topMonth = "top_month"

    case exploration = "weekly_exploration"
    case deck = "discover_queue"
    case fresh = "fresh_releases", newFollowed = "new_from_followed"
    case topPicks = "top_picks"
    case lounge = "listeners_like_you"
    case because = "because_you_listen_to"
    case moreArtists = "artists_you_might_like"
    case genrePicks = "popular_in_your_genres"
    case essentials = "missing_essentials"
    case unexplored = "unexplored_genres"
    case worldwide = "globally_trending"
    case scrobbles = "lastfm_recent_scrobbles"
    case weeklyArtists = "lastfm_weekly_artist_chart"
    case weeklyAlbums = "lastfm_weekly_album_chart"

    public var recommendation: HomeShelf? {
        guard let shelf = HomeShelf(rawValue: rawValue), ShelfCategory.recommendations.shelves.contains(shelf) else { return nil }
        return shelf
    }

    public var preview: HomeShelf? {
        switch self {
        case .told: return .told
        case .groups: return .groups
        case .nextPick: return .nextPick
        case .weekPreview: return .week
        case .furtherPreview: return .further
        case .laterPreview: return .later
        case .pastPreview: return .past
        case .keptPreview: return .kept
        case .following: return .following
        case .followedReleases: return .followedReleases
        case .concerts: return .concerts
        case .popularMonth: return .popularMonth
        case .trendingMonth: return .trendingMonth
        case .topMonth: return .topMonth
        default: return nil
        }
    }

    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .week, .weekPreview: return language[.thisWeek]
        case .further, .furtherPreview: return language[.digFurther]
        case .later, .laterPreview: return language[.later]
        case .past, .pastPreview: return language[.pastWeeks]
        case .keptPreview: return language[.keptPicks]
        case .byEar: return language[.discoverByEar]
        case .taste: return language[.discoverTaste]
        case .charts: return language[.discoverCharts]
        case .year: return language[.discoverYear]
        case .requests: return language[.requests]
        case .settings: return language[.discoverSettings]
        case .playlist: return language[.discoverPlaylist]
        case .mixes: return language[.discoverDaily]
        case .stations: return language[.discoverRadio]
        case .genres: return language[.navGenres]
        case .following: return language[.discoverFollowing]
        case .followedReleases: return language[.discoverReleases]
        case .concerts: return language[.discoverConcerts]
        case .suggestions: return language[.discoverSuggestions]
        case .gaps: return language[.discoverGaps]
        case .albums: return language[.discoverFromLibrary]
        case .anniversaries: return language[.discoverAnniversaries]
        case .releases: return language[.newFromArtists]
        default: return (preview ?? recommendation)?.label(language) ?? title
        }
    }

    public var title: String {
        switch self {
        case .told, .groups, .nextPick, .weekPreview, .furtherPreview, .laterPreview, .pastPreview, .keptPreview, .following, .followedReleases, .concerts,
             .popularMonth, .trendingMonth, .topMonth:
            return preview?.title ?? ""
        case .week: return "This week"
        case .further: return "Dig further"
        case .later: return "Later"
        case .past: return "Past weeks"
        case .byEar: return "By ear"
        case .taste: return "Your taste"
        case .charts: return "Charts & following"
        case .year: return "Your Year"
        case .requests: return "Requests"
        case .settings: return "Weekly settings"
        case .playlist: return "For a playlist"
        case .exploration, .deck, .fresh, .newFollowed, .topPicks, .lounge, .because, .moreArtists,
             .genrePicks, .essentials, .unexplored, .worldwide, .scrobbles,
             .weeklyArtists, .weeklyAlbums:
            return recommendation?.title ?? "Recommendations"
        case .suggestions: return "Recommendations"
        case .releases: return "New from your artists"
        case .gaps: return "Gaps in artists you collect"
        case .albums: return "From your library"
        case .mixes: return "Daily mixes"
        case .stations: return "Radio stations"
        case .genres: return "Genres"
        case .anniversaries: return "Milestone anniversaries"
        }
    }

    public var section: Bool {
        if preview != nil || recommendation != nil { return true }
        switch self {
        case .suggestions, .releases, .gaps, .albums, .mixes, .stations, .genres, .anniversaries: return true
        default: return false
        }
    }
    public var displayKey: String { "discover." + rawValue }
    static let defaults = allCases.filter { $0.preview == nil && ($0 == .gaps || $0.recommendation == nil) && $0 != .further && $0 != .past && $0 != .playlist && $0 != .anniversaries }
    public static func forPick(_ pick: Pick) -> DiscoverBlock {
        switch pick.pin.kind {
        case .mix: return .mixes
        case .radio: return .stations
        case .genre: return .genres
        default: return pick.anniversary ? .anniversaries : .albums
        }
    }
}

public struct DiscoverRow: Identifiable, Sendable {
    public let block: DiscoverBlock
    public let title: String
    public var rows = [Pick]()
    public var guides = [DiscoverGuide]()
    var groupKey: String?
    public var id: String { block.displayKey + (block == .albums ? ":" + (groupKey ?? title) : "") }
}

/// Device-only section choices. Preserve unknown keys across edits on older clients.
public struct DiscoverLayout: Equatable, Sendable {
    private var keys: [String]
    public private(set) var displays = [DiscoverBlock: ShelfDisplay]()
    public private(set) var titles = [DiscoverBlock: String]()
    public func label(_ block: DiscoverBlock, _ language: AppLanguage, editor: Bool = false) -> String {
        if let saved = titles[block] { return saved }
        let base = block.label(language)
        return editor && block.preview?.weekly != nil ? base + " " + language[.discoverPreview] : base
    }

    public mutating func rename(_ block: DiscoverBlock, _ name: String?) {
        titles[block] = HomeLayout.cleanTitle(name)
    }

    mutating func replaceVisible(_ blocks: [DiscoverBlock]) -> Bool {
        let next = blocks.map(\.rawValue) + keys.filter { DiscoverBlock(rawValue: $0) == nil }
        guard !blocks.isEmpty, next.count <= 128 else { return false }
        keys = next
        return true
    }

    public var visible: [DiscoverBlock] { keys.compactMap(DiscoverBlock.init(rawValue:)) }
    public var shortcuts: [DiscoverBlock] { visible.filter { !$0.section } }
    public var sections: [DiscoverBlock] { visible.filter(\.section) }
    public var order: String { keys.joined(separator: ",") }

    public init(order: String? = nil, style: (DiscoverBlock) -> String? = { _ in nil }) {
        var seen = Set<String>()
        let ids = (order ?? "").components(separatedBy: ",").filter { key in
            (1...64).contains(key.utf8.count) && key.utf8.allSatisfy {
                (97...122).contains($0) || (48...57).contains($0) || $0 == 45 || $0 == 95
            } && seen.insert(key).inserted
        }
        keys = ids.count <= 128 && ids.contains(where: { DiscoverBlock(rawValue: $0) != nil })
            ? ids : DiscoverBlock.defaults.map(\.rawValue)
        for block in DiscoverBlock.allCases where block.section {
            if let raw = style(block) { displays[block] = ShelfDisplay(raw) }
        }
    }

    public mutating func toggle(_ block: DiscoverBlock) {
        if visible.contains(block) { keys.removeAll { $0 == block.rawValue } }
        else { keys.append(block.rawValue) }
    }

    public mutating func move(_ block: DiscoverBlock, by: Int) {
        let choices = block.section ? sections : shortcuts
        guard by == -1 || by == 1, let index = choices.firstIndex(of: block), choices.indices.contains(index + by),
              let first = keys.firstIndex(of: block.rawValue),
              let second = keys.firstIndex(of: choices[index + by].rawValue) else { return }
        keys.swapAt(first, second)
    }

    public mutating func style(_ block: DiscoverBlock, _ value: ShelfDisplay?) {
        if block.section { displays[block] = value }
    }

    // DN 3.1 returns the shelf in Discover. Newer servers return it on Home.
    public func needsAnniversaries(_ picks: [Pick]) -> Bool {
        sections.contains(.anniversaries) && !picks.contains(where: \.anniversary)
    }

    public func rows(_ picks: [Pick], _ guides: [DiscoverGuide], extras: HomePicks = HomePicks(),
                     onDemand: Bool = false, phone: Bool = false) -> [DiscoverRow] {
        // A legacy server can supply Top picks without a registry. Keep custom layouts as saved.
        let order = phone && self == DiscoverLayout() && guides.contains(where: { $0.block == .topPicks })
            ? [DiscoverBlock.topPicks] + sections : sections
        let enabled = Set(order)
        // A chosen chart already links to its owned entries. Keep unrelated library shortcuts.
        let covered = Set(guides.filter {
            $0.station == nil && enabled.contains($0.block) && $0.block.recommendation != nil
        }.flatMap { $0.items }.compactMap { item in
            item.local?.id ?? item.album?.albumID.map { Pin(.album, $0, "").id }
        })
        let local = Dictionary(grouping: picks.filter { $0.anniversary || !covered.contains($0.pin.id) }, by: DiscoverBlock.forPick)
        let eligible = guides.filter {
            $0.station == nil && ($0.block != .deck || enabled.contains(.deck)) && (!$0.localOnly || enabled.contains($0.block))
        }
        let suggestions = Dictionary(grouping: eligible) { guide -> DiscoverBlock in
            let block = guide.block
            if block.recommendation != nil, block != .gaps, !enabled.contains(block) { return .suggestions }
            return block
        }
        var result = [DiscoverRow]()
        for block in order {
            if block == .anniversaries {
                let albums = local[block] ?? extras.anniversaries
                if onDemand || !albums.isEmpty {
                    result.append(DiscoverRow(block: block, title: titles[block] ?? block.title, rows: albums))
                }
                continue
            }
            let items = local[block] ?? [], cards = suggestions[block] ?? []
            if block == .albums {
                func title(_ pick: Pick) -> String { pick.shelf.isEmpty ? block.title : pick.shelf }
                let groups = Dictionary(grouping: items, by: title)
                var seen = Set<String>()
                for name in items.map(title) where seen.insert(name).inserted {
                    let label = titles[block].map { groups.count == 1 ? $0 : $0 + " · " + name }
                    result.append(DiscoverRow(block: block, title: label ?? name, rows: groups[name] ?? [], groupKey: name))
                }
            } else if block.preview != nil || !items.isEmpty || !cards.isEmpty {
                result.append(DiscoverRow(block: block, title: titles[block] ?? block.title, rows: items, guides: cards))
            }
        }
        return result
    }
}
