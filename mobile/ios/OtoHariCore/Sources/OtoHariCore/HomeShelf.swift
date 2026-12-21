import Foundation

/// Persist stable keys only. Load the current content from the signed-in profile.
public enum HomeShelf: String, CaseIterable, Sendable {
    case mixes = "daily_mixes", stations = "radio_sections", playlists
    case smart = "smart_playlists", savedMixes = "saved_mixes"
    case top = "your_top_albums", popular = "popular_albums", trending = "trending_artists"
    case artists = "favorite_artists", loved = "stated_artists", genres = "genre_list", libraryGenres = "library_genres"

    case rated = "rated_tracks", shuffle = "shuffle_tracks"
    case favorites = "favorite_tracks", played = "recently_played", added = "recently_added"
    case libraryArtists = "library_artists", libraryAlbums = "library_albums"
    case latest = "latest_releases", anniversaries
    case newReleases = "new_from_your_artists", rediscover = "played_a_lot", neverPlayed = "never_played"
    case highlights = "discover_highlights"
    case nextPick = "discover_preview"
    case week = "weekly_set", further, later, past = "past_weeks", kept = "kept_picks", following, followedReleases = "releases", concerts

    case tracks = "library_tracks", listens = "recent_listens"
    case popularMonth = "popular_month", trendingMonth = "trending_month", topMonth = "top_month"

    case exploration = "weekly_exploration"
    case gaps = "gaps_in_your_artists"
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
    case told, groups = "taste_groups"
    case byEar = "sound_bench", taste, forPlaylist = "playlist_discovery", requests

    public var isHistory: Bool { self == .listens || self == .played }
    public var canDeferPreview: Bool { discovery || libraryDestination != nil || isHistory }

    public func headingSource(_ scope: ArtistScope, preview: Bool) -> BrowseSource? {
        if isHistory && !preview { return BrowseSource(.home, returnHome: true, historyShelf: self) }
        return librarySource(scope, preview: preview)
    }

    // Collection previews are bounded by DN. Opening the heading uses the paged library.
    public var libraryDestination: Destination? {
        switch self {
        case .tracks, .rated: return .tracks
        case .favorites: return .favorites
        case .libraryAlbums: return .albums
        case .added: return .added
        case .libraryArtists: return .artists
        case .playlists: return .playlists
        case .genres, .libraryGenres: return .genres
        default: return nil
        }
    }
    public var anchor: String { "browse:" + rawValue }
    public func librarySource(_ scope: ArtistScope = .albums, preview: Bool = false) -> BrowseSource? {
        guard let destination = libraryDestination else { return nil }
        // Keep Play, Shuffle and paging inline when the song preview is visible.
        if preview && (destination == .tracks || destination == .favorites) { return nil }
        var filter = TrackFilter()
        if self == .tracks { filter.sort = .title }
        if self == .rated {
            filter.rating = 4
            filter.sort = .added
            filter.descending = true
        }
        return BrowseSource(destination, artistScope: scope, filter: filter, returnHome: true)
    }

    public var shortcut: DiscoverBlock? {
        switch self {
        case .byEar: return .byEar
        case .taste: return .taste
        case .forPlaylist: return .playlist
        case .requests: return .requests
        default: return nil
        }
    }

    public var weekly: WeeklyTab? {
        switch self {
        case .week, .nextPick: return .week
        case .further: return .further
        case .later: return .later
        case .past: return .past
        case .kept: return .kept
        default: return nil
        }
    }
    public var explore: ExploreSection? {
        switch self {
        case .popularMonth: return .popular
        case .trendingMonth: return .trending
        case .topMonth: return .top
        case .following: return .following
        case .followedReleases: return .releases
        case .concerts: return .concerts
        default: return nil
        }
    }
    fileprivate var catalog: Bool { [.popular, .trending, .top, .artists, .newReleases].contains(self) }
    public var guidePreview: Bool { catalog || self == .loved || ShelfCategory.recommendations.shelves.contains(self) }
    public var personal: Bool { self == .told || self == .groups }
    public var discovery: Bool { weekly != nil || explore != nil || personal }

    fileprivate func matches(_ key: String) -> Bool {
        switch self {
        case .rediscover, .neverPlayed: return key == "from_your_shelves" || key == "rediscover"
        case .newReleases: return key == rawValue || key == "fresh_releases" || key == "new_from_followed"
        default: return key == rawValue
        }
    }

    // Keep title as the stable grouping key for returned rows and focus.
    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .mixes: return language[.discoverDaily]
        case .stations: return language[.discoverRadio]
        case .playlists: return language[.navPlaylists]
        case .smart: return language[.homeSmart]
        case .savedMixes: return language[.homeMixes]
        case .top: return language[.exploreTop]
        case .popular: return language[.homePopular]
        case .trending: return language[.exploreTrending]
        case .artists: return language[.homeArtists]
        case .loved: return language[.homeLoved]
        case .genres: return language[.navGenres]
        case .libraryGenres: return language[.homeLibraryGenres]
        case .favorites: return language[.homeFavorites]
        case .rated: return language[.homeRated]
        case .shuffle: return language[.homeShuffle]
        case .played: return language[.homePlayed]
        case .added: return language[.homeAdded]
        case .libraryArtists: return language[.homeLibraryArtists]
        case .libraryAlbums: return language[.homeLibraryAlbums]
        case .latest: return language[.homeLatest]
        case .anniversaries: return language[.homeAnniversaries]
        case .newReleases: return language[.newFromArtists]
        case .rediscover: return language[.homeRediscover]
        case .neverPlayed: return language[.homeNeverPlayed]
        case .highlights: return language[.homeHighlights]
        case .nextPick: return language[.homeNextPick]
        case .week: return language[.thisWeek]
        case .further: return language[.digFurther]
        case .later: return language[.later]
        case .past: return language[.pastWeeks]
        case .kept: return language[.keptPicks]
        case .following: return language[.discoverFollowing]
        case .followedReleases: return language[.discoverReleases]
        case .concerts: return language[.discoverConcerts]
        case .tracks: return language[.exploreGenreTracks]
        case .listens: return language[.homeListens]
        case .popularMonth: return language[.homePopularMonth]
        case .trendingMonth: return language[.homeTrendingMonth]
        case .topMonth: return language[.homeTopMonth]
        case .exploration: return language[.homeExploration]
        case .gaps: return language[.discoverGaps]
        case .deck: return language[.homeDeck]
        case .fresh: return language[.homeFresh]
        case .newFollowed: return language[.homeNewFollowed]
        case .topPicks: return language[.homeTopPicks]
        case .lounge: return language[.homeLounge]
        case .because: return language[.homeBecause]
        case .moreArtists: return language[.homeMoreArtists]
        case .genrePicks: return language[.homeGenrePicks]
        case .essentials: return language[.homeEssentials]
        case .unexplored: return language[.homeUnexplored]
        case .worldwide: return language[.homeWorldwide]
        case .scrobbles: return language[.homeScrobbles]
        case .weeklyArtists: return language[.homeWeeklyArtists]
        case .weeklyAlbums: return language[.homeWeeklyAlbums]
        case .byEar: return language[.discoverByEar]
        case .taste: return language[.discoverTaste]
        case .forPlaylist: return language[.discoverPlaylist]
        case .requests: return language[.requests]
        case .told: return language[.homeTold]
        case .groups: return language[.homeGroups]
        }
    }

    public func titleFor(_ period: ChartPeriod, language: AppLanguage = .en) -> String {
        guard let explore, explore.chart else { return label(language) }
        let heading = explore == .popular ? language[.homePopular] : explore.label(language)
        return heading + " · " + period.label(language)
    }

    public var title: String {
        switch self {
        case .nextPick: return "Next Discover pick"
        case .week: return "This week"
        case .further: return "Dig further"
        case .later: return "Later"
        case .past: return "Past weeks"
        case .kept: return "Kept picks"
        case .following: return "Followed artists"
        case .followedReleases: return "Releases from followed artists"
        case .concerts: return "Upcoming concerts"
        case .highlights: return "Discover highlights"
        case .exploration: return "Weekly exploration"
        case .gaps: return "Gaps in artists you collect"
        case .deck: return "Discover queue"
        case .fresh: return "Fresh releases"
        case .newFollowed: return "New from artists you follow"
        case .topPicks: return "Top picks for you"
        case .lounge: return "Listening lounge"
        case .because: return "Because you listened"
        case .moreArtists: return "Artists you might like"
        case .genrePicks: return "Popular in your genres"
        case .essentials: return "Missing essentials"
        case .unexplored: return "Unexplored genres"
        case .worldwide: return "Globally trending"
        case .scrobbles: return "Recent scrobbles"
        case .weeklyArtists: return "Last.fm weekly artists"
        case .weeklyAlbums: return "Last.fm weekly albums"
        case .byEar: return DiscoverBlock.byEar.title
        case .taste: return DiscoverBlock.taste.title
        case .told: return "What you told Discover"
        case .groups: return "Listening groups"
        case .forPlaylist: return DiscoverBlock.playlist.title
        case .requests: return DiscoverBlock.requests.title
        case .mixes: return "Daily mixes"
        case .stations: return "Radio stations"
        case .playlists: return "Playlists"
        case .smart: return "Smart playlists"
        case .savedMixes: return "Saved mixes"
        case .top: return "Your top albums"
        case .popular: return "Popular albums"
        case .trending: return "Trending artists"
        // DN's historical favorite_artists key carries loved tracks on current servers.
        case .artists: return "Your favorites"
        case .loved: return "Artists you love"
        case .genres: return "Genres"
        case .libraryGenres: return "Library genres"
        case .rated: return "Four stars and up"
        case .shuffle: return "Library shuffle"
        case .favorites: return "Favorite songs"
        case .played: return "Recently played albums"
        case .tracks: return "Library tracks"
        case .listens: return "Recently played tracks"
        case .popularMonth: return "Popular albums by period"
        case .trendingMonth: return "Trending artists by period"
        case .topMonth: return "Your top albums by period"
        case .added: return "Recently added albums"
        case .libraryArtists: return "Library artists"
        case .libraryAlbums: return "Library albums"
        case .latest: return "Latest releases"
        case .anniversaries: return "Anniversaries"
        case .newReleases: return "New from your artists"
        case .rediscover: return "Rediscover"
        case .neverPlayed: return "Never played"
        }
    }

    // Local Home rows are already current even while DN builds the provider charts.
    fileprivate var background: Bool {
        endpoint == "discover" || [.popular, .trending, .top, .artists, .genres].contains(self)
    }

    fileprivate var endpoint: String {
        if shortcut != nil { return "shortcut" }
        if self == .nextPick { return "home" }
        if discovery { return rawValue }
        if ShelfCategory.recommendations.shelves.contains(self) { return "discover" }
        switch self {
        case .highlights, .mixes, .stations, .rediscover, .neverPlayed, .newReleases: return "discover"
        case .libraryGenres: return "library/genres"
        case .loved: return "stated"
        case .smart: return "smart"
        case .savedMixes: return "saved"
        case .tracks: return "tracks"
        case .rated: return "rated"
        case .shuffle: return "shuffle"
        case .favorites: return "favorites"
        case .playlists: return "playlists"
        default: return "home"
        }
    }
}

/// Editor grouping does not affect the stored order or layout codes.
public enum ShelfCategory: String, CaseIterable, Sendable {
    case library = "Library"
    case collections = "Playlists & mixes"
    case picks = "Your music"
    case discover = "Discover"
    case recommendations = "Recommendations"
    case following = "Following"
    case charts = "Charts"

    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .library: return language[.library]
        case .collections: return language[.boardCollections]
        case .picks: return language[.boardPicks]
        case .discover: return language[.discover]
        case .recommendations: return language[.discoverSuggestions]
        case .following: return language[.exploreFollowing]
        case .charts: return language[.boardCharts]
        }
    }

    public var shelves: [HomeShelf] {
        switch self {
        case .library: return [.tracks, .libraryAlbums, .libraryArtists, .libraryGenres, .added, .played, .listens]
        case .collections: return [.playlists, .smart, .savedMixes, .mixes, .stations]
        case .picks: return [.favorites, .rated, .artists, .loved, .shuffle, .rediscover, .neverPlayed]
        case .discover: return [.genres, .highlights, .nextPick, .week, .further, .later, .past, .kept, .newReleases, .latest, .anniversaries,
                                .byEar, .taste, .groups, .told, .forPlaylist, .requests]
        case .recommendations: return [
            .exploration, .gaps, .topPicks, .lounge, .because,
            .moreArtists, .genrePicks, .essentials, .unexplored, .worldwide,
            .scrobbles, .weeklyArtists, .weeklyAlbums, .fresh, .newFollowed, .deck]
        case .following: return [.following, .followedReleases, .concerts]
        case .charts: return [.popular, .trending, .top, .popularMonth, .trendingMonth, .topMonth]
        }
    }
}

public extension QueueContinuation {
    /// A reordered shelf may repeat a page. Apply the same bounded skip as playback.
    @MainActor func loadShelfPage(_ session: DroppedNeedle.LibrarySession, visible: [Track]) async throws -> TrackPage {
        var counts = [String: Int]()
        let result = try await upcomingPage(current: { visible }) { request in
            let fetched = try await request.load(session)
            counts = fetched.serverPlays
            return fetched
        }
        var page = TrackPage(items: result.additions, next: result.next?.cursor, extent: result.fetched)
        let ids = Set(result.additions.map(\.id))
        page.serverPlays = counts.filter { ids.contains($0.key) }
        return page
    }
}

/// One pending server page, regardless of the number of visible shelves it supplies.
public struct ShelfBuild: Equatable, Sendable {
    private let shelves: [HomeShelf]
    fileprivate init?(_ rows: [HomeShelf], path: String) {
        shelves = rows.filter { $0.endpoint == path }
        if shelves.isEmpty { return nil }
    }

    public func settled(_ session: DroppedNeedle.LibrarySession,
                        wait: (UInt64) async throws -> Void = { try await Task.sleep(nanoseconds: $0 * 1_000_000_000) }) async throws -> HomePicks {
        do {
            if let document = try await session.awaitBoard(shelves[0].endpoint, historyOnly: shelves.allSatisfy(\.isHistory), wait: wait) {
                return try await session.loadHomePicks(shelves, layout: HomeLayout(), headings: [], periods: [:], completed: document)
            }
        } catch DNError.signedOut { throw DNError.signedOut }
        catch is CancellationError { throw CancellationError() }
        catch { try Task.checkCancellation() }
        return HomePicks(order: shelves, groups: [:], unavailable: shelves)
    }
}

public struct HomePicks: Sendable {
    private let building: [HomeShelf]
    public var homeBuild: ShelfBuild? { ShelfBuild(building, path: "home") }
    public var discoverBuild: ShelfBuild? { ShelfBuild(building, path: "discover") }
    var anniversaries: [Pick] { groups[.anniversaries] ?? [] }
    public let picks: [Pick]
    private let guidesByShelf: [HomeShelf: [DiscoverGuide]]
    public let highlights: [DiscoverGuide]
    public func guides(_ shelf: HomeShelf) -> [DiscoverGuide] {
        shelf == .highlights ? highlights : guidesByShelf[shelf] ?? []
    }
    public let stations: [DiscoverGuide]
    public let previews: [HomeShelf: DiscoveryPreview]
    public let history: LibraryContents?
    public let albumHistory: LibraryContents?
    public var visible: [HomeShelf] {
        order.filter {
            if $0.shortcut != nil || previews[$0] != nil { return true }
            switch $0 {
            case .highlights: return !highlights.isEmpty
            case .listens: return history != nil
            case .played: return albumHistory != nil || groups[$0]?.isEmpty == false
            default: return !guides($0).isEmpty || groups[$0]?.isEmpty == false
            }
        }
    }
    // A saved navigation link outlives the preview, including on a failed
    // refresh. Keep visible limited to content for merging pending reads.
    public func sections(_ requested: [HomeShelf]) -> [HomeShelf] {
        let populated = requested == order ? Set(visible) : []
        return requested.filter { $0.canDeferPreview || $0.shortcut != nil || populated.contains($0) }
    }

    public func historyFor(_ shelf: HomeShelf) -> LibraryContents? {
        switch shelf {
        case .listens: return history
        case .played: return albumHistory
        default: return nil
        }
    }

    public func emptyPreview(_ shelf: HomeShelf) -> Bool {
        order.contains(shelf) && (!visible.contains(shelf) || historyFor(shelf)?.count == 0)
            && !unavailable.contains(shelf) && !building.contains(shelf)
    }

    public let unavailable: [HomeShelf]
    private let order: [HomeShelf]
    private let groups: [HomeShelf: [Pick]]
    private let cursors: [HomeShelf: QueueContinuation]

    public init() { self.init(order: [], groups: [:], unavailable: []) }

    fileprivate init(order: [HomeShelf], groups: [HomeShelf: [Pick]], unavailable: [HomeShelf],
                     guidesByShelf: [HomeShelf: [DiscoverGuide]] = [:], stations: [DiscoverGuide] = [],
                     cursors: [HomeShelf: QueueContinuation] = [:], previews: [HomeShelf: DiscoveryPreview] = [:],
                     history: LibraryContents? = nil, albumHistory: LibraryContents? = nil, building: [HomeShelf] = []) {
        self.building = building
        self.albumHistory = albumHistory
        self.history = history
        self.previews = previews
        self.cursors = cursors
        self.guidesByShelf = guidesByShelf
        highlights = (guidesByShelf[.highlights] ?? []).filter { guide in
            if guide.releases && guidesByShelf[.newReleases] != nil { return false }
            guard let shelf = guide.block.recommendation else { return true }
            return !order.contains(shelf)
        }
        self.stations = stations
        self.order = order
        self.groups = groups
        picks = order.flatMap { groups[$0] ?? [] }
        self.unavailable = unavailable
    }

    /// Exclude mixed collections and unresolved history events from batch actions.
    public func songs(_ shelf: HomeShelf) -> [Track] {
        guard let rows = groups[shelf], rows.first?.pin.kind == .track else { return [] }
        let songs = rows.compactMap { $0.pin.directTrack }
        return songs.count == rows.count ? songs : []
    }

    public func continuation(_ shelf: HomeShelf) -> QueueContinuation? { cursors[shelf] }

    /// Reuse the filter, never the ordered cursor, for a fresh server shuffle.
    public func shuffleSource(_ shelf: HomeShelf) -> BrowseSource? {
        guard let next = cursors[shelf], next.source == nil,
              [.tracks, .favorites, .rated, .shuffle].contains(shelf) else { return nil }
        return BrowseSource(next.favorites ? .favorites : .tracks, query: next.term, filter: next.filter ?? TrackFilter())
    }

    public func appending(_ shelf: HomeShelf, expected: QueueContinuation, page: TrackPage) -> HomePicks {
        guard expected == cursors[shelf] else { return self }
        var rows = groups, more = cursors
        var ids = Set(groups[shelf, default: []].map { $0.pin.key })
        let fresh = page.items.filter { ids.insert($0.id).inserted }
        rows[shelf, default: []] += fresh.map { Pick($0.pin, shelf.title) }
        more[shelf] = nil
        if let next = page.next, next != expected.cursor { more[shelf] = expected.advanced(to: next, fetched: page.extent) }
        return HomePicks(order: order, groups: rows, unavailable: unavailable,
                         guidesByShelf: guidesByShelf, stations: stations, cursors: more, previews: previews, history: history, albumHistory: albumHistory, building: building)
    }

    /// TV cards use Pin.id, including the kind prefix. Keep the pager focused on a page
    /// of duplicates unless this was the final page and the button has disappeared.
    public func focusAfterPaging(_ shelf: HomeShelf, previousCount: Int) -> String? {
        guard let rows = groups[shelf], previousCount >= 0, previousCount <= rows.count else { return nil }
        if previousCount < rows.count { return rows[previousCount].pin.id }
        return cursors[shelf] == nil ? rows.last?.pin.id : nil
    }

    /// A manual refresh or a layout change invalidates only its own pending preview.
    public func replacingWeek(_ build: WeeklyRefresh, with page: WeeklyPage) -> HomePicks {
        guard previews[.week]?.weeklyRefresh === build, !page.updating else { return self }
        return replacing(HomePicks(order: [.week], groups: [:], unavailable: [], previews: [.week: page.shelfPreview(.week)]))
    }

    /// Replace whole shelves by stable key, even if the last favorite just disappeared.
    public func replacing(_ update: HomePicks, keepUnavailable: Bool = false) -> HomePicks {
        var rows = groups, more = cursors, cards = previews, guides = guidesByShelf
        var refreshed = Set(update.order)
        if keepUnavailable {
            refreshed.subtract(update.unavailable)
            refreshed.subtract(Set(update.building).intersection(visible))
        }
        let pending = order.filter { update.order.contains($0) ? update.building.contains($0) : building.contains($0) }
        for shelf in order where refreshed.contains(shelf) {
            rows[shelf] = update.groups[shelf] ?? []
            more[shelf] = update.cursors[shelf]
            cards[shelf] = update.previews[shelf]
            guides[shelf] = update.guidesByShelf[shelf]
        }
        let failed = order.filter { update.order.contains($0) ? update.unavailable.contains($0) : unavailable.contains($0) }
        return HomePicks(order: order, groups: rows, unavailable: failed,
                         guidesByShelf: guides,
                         stations: refreshed.contains(.stations) ? update.stations : stations, cursors: more, previews: cards,
                         history: refreshed.contains(.listens) ? update.history : history,
                         albumHistory: refreshed.contains(.played) ? update.albumHistory : albumHistory, building: pending)
    }
}

public extension DroppedNeedle.LibrarySession {
    /// Bound independent reads and merge by the listener's order, never by response timing.
    func homeBoard(_ shelves: [HomeShelf], layout: HomeLayout = HomeLayout(),
                   headings: Set<HomeShelf> = [], periods: [HomeShelf: ChartPeriod] = [:]) async throws -> HomePicks {
        var seen = Set<HomeShelf>()
        let order = shelves.filter { seen.insert($0).inserted }
        var sources = Set<String>()
        let paths = order.map(\.endpoint).filter { sources.insert($0).inserted }
        guard paths.count > 1 else { return try await homePicks(order, layout: layout, headings: headings, periods: periods) }
        return try await withThrowingTaskGroup(of: HomePicks.self) { group in
            var board = HomePicks(order: order, groups: [:], unavailable: [])
            for (index, path) in paths.enumerated() {
                if index >= 3, let part = try await group.next() { board = board.replacing(part) }
                try Task.checkCancellation()
                let rows = order.filter { $0.endpoint == path }
                group.addTask { try await homePicks(rows, layout: layout, headings: headings, periods: periods) }
            }
            for try await part in group { board = board.replacing(part) }
            return board
        }
    }

    func homePicks(_ shelves: [HomeShelf], layout: HomeLayout = HomeLayout(),
                   headings: Set<HomeShelf> = [], periods: [HomeShelf: ChartPeriod] = [:]) async throws -> HomePicks {
        try await loadHomePicks(shelves, layout: layout, headings: headings, periods: periods, completed: nil)
    }

    fileprivate func loadHomePicks(_ shelves: [HomeShelf], layout: HomeLayout, headings: Set<HomeShelf>,
                                   periods: [HomeShelf: ChartPeriod], completed: Row?) async throws -> HomePicks {
        var building = [HomeShelf]()
        var groups = [HomeShelf: [Pick]]()
        var cursors = [HomeShelf: QueueContinuation]()
        var previews = [HomeShelf: DiscoveryPreview]()
        var failed = [HomeShelf]()
        var history: LibraryContents?
        var albumHistory: LibraryContents?
        var guidesByShelf = [HomeShelf: [DiscoverGuide]]()
        var stations = [DiscoverGuide]()
        var seen = Set<HomeShelf>()
        let requested = shelves.filter { seen.insert($0).inserted }
        var loaded = Set<String>()
        for path in requested.map(\.endpoint) where loaded.insert(path).inserted {
            if path == "shortcut" { continue }
            let sectionsAtPath = requested.filter { $0.endpoint == path }
            let rows = sectionsAtPath.filter { !$0.canDeferPreview || !headings.contains($0) }
            for shelf in sectionsAtPath where !rows.contains(shelf) {
                previews[shelf] = DiscoveryPreview(cards: [], note: "")
            }
            if rows.isEmpty { continue }
            do {
                try Task.checkCancellation()
                if let feature = rows.first, feature.discovery, feature != .nextPick {
                    previews[feature] = try await discoveryPreview(feature, period: periods[feature] ?? .month)
                    continue
                }
                if path == HomeShelf.libraryGenres.endpoint {
                    let page = try await BrowseSource(.genres).load(self, layout: layout)
                    groups[.libraryGenres] = page.picks.map { Pick($0.pin, HomeShelf.libraryGenres.title) }
                    continue
                }
                if path == "stated" {
                    let artists = try await lovedArtists().items.compactMap { ExploreItem(loved: $0) }
                    if !artists.isEmpty {
                        guidesByShelf[.loved] = [DiscoverGuide(title: HomeShelf.loved.title, items: artists)]
                    }
                    continue
                }
                if path == "saved" {
                    groups[.savedMixes] = layout.mixes.map { Pick($0.pin, HomeShelf.savedMixes.title) }
                    continue
                }
                if path == "smart" {
                    let local = layout.smart.map { Pick($0.pin, HomeShelf.smart.title) }
                    groups[.smart] = local
                    let lists = try await smartSummaries() ?? []
                    groups[.smart] = local + lists.map { Pick($0.0.pin, HomeShelf.smart.title, art: $0.1) }
                    continue
                }
                if ["favorites", "rated", "shuffle", "tracks"].contains(path), let shelf = rows.first {
                    var filter = TrackFilter()
                    if shelf == .rated { filter.rating = 4 }
                    if shelf == .tracks { filter.sort = .title }
                    let page = try await tracks(favorites: shelf == .favorites, recent: shelf == .rated, shuffle: shelf == .shuffle, filter: filter)
                    groups[shelf] = page.items.map { Pick($0.pin, shelf.title) }
                    if let next = page.next {
                        cursors[shelf] = QueueContinuation(cursor: next, favorites: shelf == .favorites,
                            recent: shelf == .rated, source: nil, shuffle: shelf == .shuffle, filter: filter, extent: page.extent)
                    }
                    continue
                }
                if path == "playlists" {
                    groups[.playlists] = try await playlistCards().map { Pick($0.pin, HomeShelf.playlists.title, art: $0.art) }
                    continue
                }
                let result: Row
                if let completed { result = completed } else { result = try await read(path) }
                guard let sections = result["sections"] as? [Row] else { throw DNError.invalidResponse }
                if DiscoverProgress.flag(result) == true { building += rows.filter { $0.background } }
                if path == "discover" {
                    let guides = try await boardGuides(result, includeDeck: rows.contains(.deck))
                    if rows.contains(.stations) { stations = guides.filter { $0.station != nil } }
                    let charts = guides.filter { $0.station == nil }
                    if rows.contains(.highlights) { guidesByShelf[.highlights] = charts.filter { !$0.localOnly } }
                    let selected = rows.contains(.lounge) ? try await withLounge(result, charts) : charts
                    for shelf in rows where ShelfCategory.recommendations.shelves.contains(shelf) {
                        guidesByShelf[shelf] = selected.filter { $0.block.recommendation == shelf }
                    }
                }
                // Both views of history share one visibility check and the same
                // Home build. A heading-only shelf never reaches this lookup.
                let histories = rows.filter(\.isHistory)
                let pendingHistory = !histories.isEmpty && historyPending(result)
                if pendingHistory { building += histories }
                var missing: LibraryContents?
                if !pendingHistory && !histories.isEmpty && !sections.contains(where: { $0.text("key") == "recently_played" }) {
                    missing = LibraryContents(note: try await missingHistoryNote())
                }
                for shelf in rows where guidesByShelf[shelf] == nil {
                    if shelf.isHistory && pendingHistory { continue }
                    if shelf.isHistory, let missing {
                        if shelf == .listens { history = missing } else { albumHistory = missing }
                        continue
                    }
                    if shelf == .nextPick {
                        previews[shelf] = nextDiscoverPick(result, access: libraryAccess)
                        continue
                    }
                    if shelf == .listens {
                        history = recentHistory(result)
                        continue
                    }
                    if shelf == .played {
                        let data = recentHistory(result, albums: true)
                        if data.listens.contains(where: { $0.albumID == nil }) {
                            albumHistory = data
                            continue
                        }
                    }
                    let selected = sections.filter { shelf.matches($0.text("key")) }
                    // Preserve chart order and catalog actions on mixed shelves.
                    // A wholly local shelf keeps direct library navigation.
                    if shelf.catalog {
                        var charts = discoverGuides(["sections": selected], includeLocal: true).filter { $0.station == nil }
                        if charts.contains(where: { $0.items.contains(where: { $0.needsCatalog }) }) {
                            // Only fill artwork. Playing still requires a unique match across pages.
                            if shelf == .artists, charts.contains(where: { chart in
                                chart.items.contains { $0.canLookUp && $0.tile == nil }
                            }) {
                                let favorites: [Track]
                                do { favorites = try await tracks(favorites: true, limit: 100).items }
                                catch DNError.signedOut { throw DNError.signedOut }
                                catch { try Task.checkCancellation(); favorites = [] }
                                for i in charts.indices {
                                    for j in charts[i].items.indices {
                                        let row = charts[i].items[j]
                                        if row.canLookUp, row.tile == nil, let match = row.match(favorites) {
                                            charts[i].items[j].songArt = CollectionArt([match]).parts.first
                                        }
                                    }
                                }
                            }
                            guidesByShelf[shelf] = charts
                            continue
                        }
                    }
                    groups[shelf] = discoverRows(["sections": selected], owner: sessionScope).filter {
                        switch shelf {
                        case .stations: return $0.pin.kind == .radio
                        case .mixes: return $0.pin.kind == .mix
                        case .rediscover, .neverPlayed: return $0.shelf == shelf.title
                        case .played, .added, .libraryAlbums, .newReleases, .latest, .anniversaries:
                            return $0.pin.kind == .album
                        default: return true
                        }
                    }.map { Pick($0.pin, shelf.title, $0.tracks, art: $0.art, mix: $0.mix) }
                }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch {
                try Task.checkCancellation()
                failed.append(contentsOf: rows)
            }
        }
        return HomePicks(order: requested, groups: groups, unavailable: failed, guidesByShelf: guidesByShelf, stations: stations, cursors: cursors, previews: previews, history: history, albumHistory: albumHistory, building: building.filter { !failed.contains($0) })
    }
}
