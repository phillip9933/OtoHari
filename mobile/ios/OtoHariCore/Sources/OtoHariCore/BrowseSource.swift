import Foundation

public enum ServerOrder: String, CaseIterable, Codable, Sendable {
    case most = "desc", least = "asc"
    public var title: String { self == .most ? "Most played" : "Least played" }
}

// DN cursors are scoped to the sort key and direction. A new sort starts a new walk.
public enum LibraryField: String, Sendable {
    case albumTitle = "Album title", artistName = "Artist name", genre = "Name", trackTitle = "Track title"
    case artist = "Artist", album = "Album", added = "Date added", year = "Release year"
    case favorited = "Date favorited"
    case albumCount = "Album count", trackCount = "Track count", plays = "Server plays"

    public var heading: InterfaceLabel {
        switch self {
        case .artist: return .miniArtist
        case .album: return .miniAlbum
        case .albumTitle: return .sortAlbumTitle
        case .artistName: return .sortArtistName
        case .genre: return .sortGenre
        case .trackTitle: return .sortTrackTitle
        case .added: return .sortAdded
        case .year: return .sortYear
        case .albumCount: return .sortAlbumCount
        case .trackCount: return .sortTrackCount
        case .favorited: return .sortFavorited
        case .plays: return .sortPlays
        }
    }

    var key: String {
        switch self {
        case .albumTitle, .artistName, .genre: return "name"
        case .favorited: return ""
        case .trackTitle: return "title"
        case .artist: return "artist"
        case .album: return "album"
        case .added: return "date_added"
        case .year: return "year"
        case .albumCount: return "album_count"
        case .trackCount: return "count"
        case .plays: return "server_plays"
        }
    }
}

public struct LibrarySort: Equatable, Sendable {
    public let field: LibraryField
    public let descending: Bool
    public var reversed: Self { Self(field, descending: !descending) }
    private var arrow: String { descending ? " ↓" : " ↑" }
    public var title: String { field.rawValue + arrow }
    public func title(_ language: AppLanguage) -> String { language[field.heading] + arrow }
    var order: String { descending ? "desc" : "asc" }

    public init(_ field: LibraryField, descending: Bool? = nil) {
        self.field = field
        self.descending = descending ?? [.favorited, .added, .year, .albumCount, .trackCount, .plays].contains(field)
    }
}

extension DroppedNeedle.LibrarySession {
    public func supportsServerPlays() async throws -> Bool {
        let me = try await read("me")
        guard !me.text("id").isEmpty, me.text("role") == "admin" else { return false }
        let page = try await read("library/albums", query: [.init(name: "limit", value: "1"),
                                                          .init(name: "include_server_plays", value: "true")])
        return page["server_plays"] is Row
    }
}

public enum ArtistScope: String, CaseIterable, Codable, Sendable {
    case albums = "album_artists", contributors, all
    public var title: String { label(.en) }

    public func label(_ language: AppLanguage) -> String {
        switch self {
        case .albums: return language[.scopeAlbumArtists]
        case .contributors: return language[.scopeContributors]
        case .all: return language[.savedAll]
        }
    }
}

public enum Destination: String, CaseIterable, Sendable {
    case home, discover, collection, added, all, albums, artists, genres, tracks, playlists, favorites, downloads, queue
    public static let library: [Destination] = [.all, .albums, .artists, .genres, .tracks, .playlists, .favorites]
}

public struct BrowsePage: Sendable {
    public let extent: QueueExtent?
    public let tracks: [Track]
    public let serverPlays: [String: Int]
    public let listenBrainzCounts: [String: Int]
    public let next: String?
    public let picks: [Pick]
    public let soundSeed: Track?
    public let guides: [DiscoverGuide]
    public let owned: OwnedReleases?
    public let dailyMix: Pin?
    public let mix: DailyMix?
    public let playlistOrder: [PlaylistSlot]?
    public let playlistDocument: PlaylistDocument?
    public let recentPlays: LibraryContents?
    public let progress: DiscoverProgress?
    public let playlistsIncomplete: Bool

    init(_ page: TrackPage? = nil, playlistDocument: PlaylistDocument? = nil, picks: [Pick] = [], next: String? = nil, soundSeed: Track? = nil, guides: [DiscoverGuide] = [], owned: OwnedReleases? = nil, playlistsIncomplete: Bool = false, progress: DiscoverProgress? = nil, recentPlays: LibraryContents? = nil) {
        self.recentPlays = recentPlays
        self.progress = progress
        self.playlistsIncomplete = playlistsIncomplete
        self.owned = owned
        dailyMix = page?.dailyMix
        mix = page?.mix
        playlistOrder = page?.playlistOrder
        self.playlistDocument = playlistDocument
        self.guides = guides
        self.soundSeed = soundSeed
        extent = page?.extent
        tracks = page?.items ?? []
        serverPlays = page?.serverPlays ?? [:]
        listenBrainzCounts = page?.listenBrainzCounts ?? [:]
        self.next = page?.next ?? next
        self.picks = picks
    }
}

public struct BrowseSource: Sendable {
    public let account: AccountRules?
    public let serverOrder: ServerOrder?
    public let collectionSort: LibrarySort?
    public var albumView: AlbumView = .mine

    public var hasLibraryFilters: Bool { rules.count > 0 }
    public var initialAccountRules: AccountRules {
        if filterable && AccountRules.sorts.contains(filter.sort) {
            return AccountRules(sort: filter.sort, descending: filter.descending)
        }
        return AccountRules()
    }
    private var sortsByFavoriteDate: Bool { destination == .favorites && account == nil && !resolved }
    public var librarySort: LibrarySort {
        if let serverOrder { return LibrarySort(.plays, descending: serverOrder == .most) }
        if filterable {
            if sortsByFavoriteDate && filter.sort == .standard {
                if let collectionSort, collectionSort.field == .favorited { return collectionSort }
                return LibrarySort(.favorited)
            }
            let field: LibraryField
            switch account?.sort ?? filter.sort {
            case .artist: field = .artist
            case .album: field = .album
            case .added: field = .added
            case .plays: field = .plays
            default: field = .trackTitle
            }
            return LibrarySort(field, descending: account?.descending ?? filter.descending)
        }
        if let collectionSort { return collectionSort }
        switch destination {
        case .albums: return LibrarySort(.albumTitle)
        case .artists: return LibrarySort(.artistName)
        default: return LibrarySort(.genre)
        }
    }

    public func sortChoices(_ serverPlays: Bool) -> [LibraryField] {
        var values: [LibraryField]
        switch destination {
        case .albums: values = [.albumTitle, .artist, .added, .year]
        case .artists: values = [.artistName, .albumCount, .added]
        case .genres: values = [.genre, .trackCount]
        case .tracks, .favorites:
            values = [.trackTitle, .artist, .album, .added]
            if sortsByFavoriteDate { values.insert(.favorited, at: 0) }
        default: return []
        }
        if supportsServerOrder && (serverPlays || serverOrder != nil) { values.append(.plays) }
        return values
    }

    public func withSort(_ next: LibrarySort) -> BrowseSource {
        guard detail == nil, section == nil, sortChoices(true).contains(next.field) else { return self }
        var options = filter
        var group = account
        var collection = collectionSort
        var order: ServerOrder?
        if next.field == .plays {
            order = next.descending ? .most : .least
        } else if next.field == .favorited {
            options.sort = .standard
            options.descending = false
            collection = next
        } else if filterable, let key = TrackSort(rawValue: next.field.key) {
            collection = nil
            if group != nil {
                group?.sort = key
                group?.descending = next.descending
            } else {
                options.sort = key
                options.descending = next.descending
            }
        } else {
            collection = next
        }
        return BrowseSource(destination, query: query, artistScope: artistScope, filter: options,
                            artistSection: artistSection, release: release, matchAny: rules.any,
                            conditions: rules.extras, groups: rules.groups, returnHome: returnHome,
                            account: group, serverOrder: order, collectionSort: collection, albumView: albumView)
    }

    public let section: FilteredSection?
    public let returnHome: Bool
    public let historyShelf: HomeShelf?
    public let destination: Destination
    public let detail: Pin?
    public let query: String
    public let rules: SmartRules
    public var filter: TrackFilter { rules.filter }
    public var playlistRules: SmartRules { rules.within(favorites: destination == .favorites, query: term) }
    // Device playlists and saved sections cannot encode a server collection or a DN rule group.
    public var canSaveSection: Bool { supportsAccountFilter && account == nil && albumView == .mine }
    public var devicePlaylist: SmartRules? {
        guard filterable, account == nil, albumView == .mine else { return nil }
        let draft = playlistRules
        return draft.valid ? draft : nil
    }
    private var resolved: Bool { filterable && rules.advanced }
    public var supportsServerOrder: Bool {
        detail == nil && section == nil && !resolved && (filterable || destination == .artists || destination == .albums)
    }
    public var filterable: Bool { detail == nil && (destination == .tracks || destination == .favorites) }
    public let artistSection: ArtistSection
    public let release: LibraryRelease
    public var artistCollections: Bool { detail?.kind == .artist && artistSection.collections }
    private var trackFilter: TrackFilter {
        if detail?.kind == .artist { return artistSection.filter }
        guard filterable else { return TrackFilter() }
        var result = filter
        if librarySort == LibrarySort(.favorited, descending: false) { result.oldestFavorites = true }
        return result
    }
    public let artistScope: ArtistScope
    public var isHome: Bool { destination == .home && detail == nil && historyShelf == nil }
    public var isSmartPlaylist: Bool { detail?.kind == .smart || detail?.kind == .localSmart }
    public var usesPlayHistory: Bool {
        historyShelf != nil || filterable && (rules.usesPlayHistory || account?.allRules.contains { $0.field == .plays || $0.field == .last } == true)
    }
    public var supportsCollection: Bool {
        detail == nil && section == nil && [.albums, .artists, .tracks].contains(destination)
    }
    private var trackView: AlbumView { destination == .tracks && supportsCollection ? albumView : .mine }
    public var supportsAccountFilter: Bool {
        section == nil && detail == nil && (filterable || destination == .albums || destination == .artists)
    }

    // Favorites is an outer AND. Only wrap an ANY filter when doing so preserves the one-level limit.
    public var accountPlaylist: AccountRules? {
        guard albumView == .mine, filterable, term.isEmpty, let group = account, group.valid else { return nil }
        return destination == .tracks ? group : group.withFavorites()
    }
    public var isQueue: Bool { destination == .queue && detail == nil }
    public var searchable: Bool { detail == nil && (Destination.library.contains(destination) || destination == .downloads) }
    private var term: String { searchable ? query.trimmingCharacters(in: .whitespacesAndNewlines) : "" }

    public init(_ destination: Destination, detail: Pin? = nil, query: String = "", artistScope: ArtistScope = .albums, filter: TrackFilter = TrackFilter(), artistSection: ArtistSection = .songs, release: LibraryRelease = .all,
                matchAny: Bool = false, conditions: [SmartCondition: String] = [:], groups: [SmartRules] = [],
                section: FilteredSection? = nil, returnHome: Bool = false, account: AccountRules? = nil,
                serverOrder: ServerOrder? = nil, collectionSort: LibrarySort? = nil, historyShelf: HomeShelf? = nil, albumView: AlbumView = .mine) {
        self.historyShelf = historyShelf
        self.albumView = albumView
        self.collectionSort = collectionSort
        self.serverOrder = serverOrder
        self.account = account
        self.section = section
        self.returnHome = returnHome
        self.release = release
        self.artistSection = artistSection
        self.rules = SmartRules(filter: filter, any: matchAny, extras: conditions, groups: groups)
        self.destination = destination
        self.detail = detail
        self.query = query
        self.artistScope = artistScope
    }

    public func continuation(_ cursor: String?, extent: QueueExtent? = nil) -> QueueContinuation? {
        guard !resolved, !artistCollections, detail?.catalogOnly != true, detail != nil || isHome || destination == .tracks || destination == .favorites else { return nil }
        return cursor.map { QueueContinuation(cursor: $0, favorites: destination == .favorites && detail == nil,
                                              recent: isHome, source: detail, term: term, filter: trackFilter.active ? trackFilter : nil,
                                              account: account, serverOrder: serverOrder, view: trackView, extent: extent) }
    }

    public func shuffled(_ session: DroppedNeedle.LibrarySession) async throws -> ([Track], QueueContinuation?) {
        guard !resolved, !artistCollections else { throw DNError.invalidResponse }
        let favorites = destination == .favorites && detail == nil
        let page = try await session.tracks(favorites: favorites, source: detail, term: term, shuffle: true, filter: trackFilter, account: account, view: trackView)
        guard !page.items.isEmpty else { throw DNError.invalidResponse }
        let more = page.next.map { QueueContinuation(cursor: $0, favorites: favorites, recent: false,
                                                     source: detail, term: term, shuffle: true, filter: trackFilter.active ? trackFilter : nil, account: account, view: trackView, extent: page.extent) }
        return (page.items, more)
    }

    // Home and car menus already have independent smart shelves. Merge only in Library.
    private func playlists(_ session: DroppedNeedle.LibrarySession, layout: HomeLayout, includeSmart: Bool) async throws -> BrowsePage {
        var incomplete = false
        func readGroup(_ load: () async throws -> [Pick]) async throws -> [Pick] {
            try Task.checkCancellation()
            do { return try await load() }
            catch DNError.signedOut { throw DNError.signedOut }
            catch {
                guard includeSmart, !(error is CancellationError) else { throw error }
                incomplete = true
                return []
            }
        }
        let saved = try await readGroup { try await session.playlistCards() }
        var rows = saved.filter { $0.shelf == "Playlists" }
        if includeSmart {
            rows += layout.smart.map { Pick($0.pin, "Smart playlists on this device") }
            rows += try await readGroup {
                let lists = try await session.smartSummaries() ?? []
                return lists.map { Pick($0.0.pin, "DN smart playlists", art: $0.1) }
            }
        }
        try Task.checkCancellation()
        rows += saved.filter { $0.shelf != "Playlists" }
        return BrowsePage(picks: rows.filter { term.isEmpty || $0.pin.title.localizedCaseInsensitiveContains(term) },
                          playlistsIncomplete: incomplete)
    }

    public func load(_ session: DroppedNeedle.LibrarySession, layout: HomeLayout, cursor: String? = nil, owned: OwnedReleases? = nil,
                     includeDeck: Bool = false, visibleTracks: [Track]? = nil, includeSmartPlaylists: Bool = false,
                     smartPreview: (@MainActor @Sendable (Int, [Track]) -> Void)? = nil,
                     radioExclude: [String] = [], includeLounge: Bool = false) async throws -> BrowsePage {
        guard detail?.catalogOnly != true else { throw DNError.invalidResponse }
        if let historyShelf {
            guard historyShelf.isHistory, destination == .home, detail == nil, cursor == nil else { throw DNError.invalidResponse }
            return BrowsePage(recentPlays: try await session.readHistory(albums: historyShelf == .played))
        }
        if serverOrder != nil {
            guard supportsServerOrder else { throw DNError.invalidResponse }
        }
        if account != nil {
            guard supportsAccountFilter, !rules.active else { throw DNError.invalidResponse }
        }
        if let section {
            guard section.valid, section.destination == destination, detail == nil else { throw DNError.invalidResponse }
            if section.kind != .songs {
                let json = try await session.read("library/" + destination.rawValue, query: section.collectionParams(cursor))
                return try collections(json, cursor: cursor)
            }
        }
        if resolved {
            guard cursor == nil, rules.extras[.query] == nil, rules.valid else { throw DNError.invalidResponse }
            let page = try await session.smartResults(rules: playlistRules, view: trackView)
            return BrowsePage(page, picks: page.approvalAlbums)
        }
        // Only a library track cursor can refill a queue. Leave release paging and
        // complete lists (including repeated playlist entries) with their own loaders.
        if trackView == .mine, let visibleTracks, !isHome || layout.recent, let continuation = continuation(cursor) {
            return BrowsePage(try await continuation.loadShelfPage(session, visible: visibleTracks))
        }
        if let detail, detail.kind == .artist {
            if artistSection == .albums && release != .all {
                return try await session.filteredAlbums(detail, type: release, cursor: cursor, previous: owned)
            }
            if artistSection == .popularity, cursor == nil { return BrowsePage(try await session.popularArtistSongs(detail)) }
            if artistSection.collections { return try await session.artistCollections(detail, section: artistSection, cursor: cursor) }
            return BrowsePage(try await session.tracks(favorites: false, cursor: cursor, source: detail, filter: trackFilter))
        }
        if let detail, detail.kind == .smart, let smartPreview {
            return BrowsePage(TrackPage(items: try await session.resolveSmart(id: detail.key, preview: smartPreview), next: nil))
        }
        if let detail, detail.kind == .localSmart {
            guard let list = layout.smart.first(where: { $0.pin.id == detail.id }) else { throw DNError.invalidResponse }
            return BrowsePage(TrackPage(items: try await session.resolveSmart(rules: list.rules, preview: smartPreview), next: nil))
        }
        if let detail, detail.kind == .customMix {
            guard let mix = layout.mixes.first(where: { $0.pin.id == detail.id }) else { throw DNError.invalidResponse }
            return BrowsePage(TrackPage(items: try await session.buildMix(mix), next: nil))
        }
        if let detail, detail.kind == .playlist {
            return try await session.playlistForDisplay(detail.key)
        }
        if let detail, detail.kind == .radio {
            let excluded = !radioExclude.isEmpty ? radioExclude : layout.savedBatch(detail)
            return BrowsePage(TrackPage(items: try await session.openRadio(detail, excludeTrackIDs: excluded), next: nil))
        }
        if let detail { return BrowsePage(try await session.open(detail, cursor: cursor)) }
        switch destination {
        case .home:
            guard layout.recent else { return BrowsePage() }
            return BrowsePage(try await session.tracks(favorites: false, cursor: cursor, recent: true))
        case .all: return try await session.librarySearch(term)
        case .discover:
            let document = try await session.read("discover")
            return try await session.discoverPage(document, includeDeck: includeDeck, includeLounge: includeLounge)
        case .playlists:
            return try await playlists(session, layout: layout, includeSmart: includeSmartPlaylists)
        case .tracks, .favorites:
            let songs = try await session.tracks(favorites: destination == .favorites, cursor: cursor, term: term,
                                                 filter: trackFilter, account: account, serverOrder: serverOrder, view: trackView)
            if let visibleTracks {
                let fresh = songs.additions(to: visibleTracks)
                return BrowsePage(TrackPage(items: fresh, next: songs.next, serverPlays: songs.serverPlays, extent: songs.extent), picks: songs.approvalAlbums)
            }
            return BrowsePage(songs, picks: songs.approvalAlbums)
        case .albums, .added, .artists, .genres:
            var params = [URLQueryItem]()
            if supportsCollection && albumView != .mine {
                guard session.libraryAccess?.views.contains(albumView) == true else { throw DNError.denied }
                params.append(.init(name: "view", value: albumView.rawValue))
            }
            if destination != .genres {
                params.append(.init(name: "limit", value: "40"))
                if !term.isEmpty { params.append(.init(name: "q", value: term)) }
                if let cursor { params.append(.init(name: "after", value: cursor)) }
            }
            if let serverOrder {
                params += [.init(name: "include_server_plays", value: "true"), .init(name: "sort", value: "server_plays"),
                           .init(name: "order", value: serverOrder.rawValue)]
            }
            if serverOrder == nil, let collectionSort, destination == .albums || destination == .artists {
                params += [.init(name: "sort", value: collectionSort.field.key), .init(name: "order", value: collectionSort.order)]
            }
            if let account { params.append(.init(name: "rule_group", value: try account.browseQuery(destination))) }
            if destination == .artists { params.append(.init(name: "scope", value: artistScope.rawValue)) }
            if destination == .added { params += [.init(name: "sort", value: "date_added"), .init(name: "order", value: "desc")] }
            let json = try await session.read("library/" + (destination == .added ? "albums" : destination.rawValue), query: params)
            return try collections(json, cursor: cursor)
        case .collection, .queue, .downloads: return BrowsePage()
        }
    }

    func collections(_ json: Row, cursor: String?) throws -> BrowsePage {
        let next = destination == .genres ? nil : json["next"] as? String
        guard let rows = json["items"] as? [Row], destination == .genres || rows.count <= 40,
              next.map({ (1...8192).contains($0.count) && $0 != cursor }) ?? true else { throw DNError.invalidResponse }
        let counts = json["server_plays"] as? Row
        guard serverOrder == nil || counts != nil else { throw DNError.invalidResponse }
        // Genres arrive as one complete index. Never reorder individual pages of albums or artists.
        let sort = librarySort
        let ordered = destination != .genres || collectionSort == nil ? rows : rows.sorted { first, second in
            let a = first["track_count"] as? Int ?? 0
            let b = second["track_count"] as? Int ?? 0
            if sort.field == .trackCount && a != b { return sort.descending ? a > b : a < b }
            let comparison = first.text("name").caseInsensitiveCompare(second.text("name"))
            return comparison == (sort.descending ? .orderedDescending : .orderedAscending)
        }
        let picks = try ordered.compactMap { row -> Pick? in
            let count = row["track_count"] as? Int ?? 0
            let amount = count == 1 ? "1 track" : "\(count) tracks"
            let pin: Pin
            if destination == .genres {
                let name = row.text("name")
                guard !name.isEmpty, term.isEmpty || name.localizedCaseInsensitiveContains(term) else { return nil }
                pin = Pin(.genre, name, name, amount)
            } else {
                guard let id = row.local("id") else { throw DNError.invalidResponse }
                pin = destination == .albums || destination == .added ? Pin(.album, id, row.text("title"), row.libraryDetail(row.text("artist_name")), radioID: RadioSeed(row)?.album)
                    : Pin(.artist, id, row.text("name"), amount, radioID: RadioSeed(row)?.artist)
            }
            var pick = Pick(pin, destination.rawValue.capitalized)
            if destination == .genres { pick.genreTrackCount = count }
            if serverOrder != nil, let counts {
                // DN omits zeroes from a valid play-count map.
                if let raw = counts[pin.key] {
                    guard let total = requestCount(raw) else { throw DNError.invalidResponse }
                    pick.serverPlays = total
                } else { pick.serverPlays = 0 }
            }
            return pick
        }
        return BrowsePage(picks: picks, next: next)
    }
}
