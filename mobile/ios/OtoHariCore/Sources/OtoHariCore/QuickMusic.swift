import Foundation

/// A missing catalog or provider is an empty state, not a failed network request.
public struct QuickMenuNotice: Error {
    public let message: String
}

/// The exact queue occurrence, including its continuation when playback reaches the end of a page.
public struct QuickSelection: Sendable {
    public let tracks: [Track]
    public let index: Int
    public let next: QueueContinuation?
    public let station: Station?
    public let downloaded: Bool
    public var song: Track { tracks[index] }
    public var startsMix: Bool { index == 0 && station?.pattern != nil }
    // A DN random ordering has its own cursor. Keep the filter and search, never the old cursor.
    public func shuffledStart(_ session: DroppedNeedle.LibrarySession) async throws -> QuickSelection {
        guard !session.offlineOnly, let next, index == 0, station == nil, !downloaded else { throw DNError.invalidResponse }
        let page = try await session.tracks(favorites: next.favorites, source: next.source, term: next.term,
                                            shuffle: true, filter: next.filter ?? TrackFilter())
        guard !page.items.isEmpty else { throw DNError.invalidResponse }
        let more = page.next.map { QueueContinuation(cursor: $0, favorites: next.favorites, recent: false,
                                                      source: next.source, term: next.term, shuffle: true, filter: next.filter, extent: page.extent) }
        return QuickSelection(tracks: page.items, index: 0, next: more, station: nil, downloaded: false)
    }

    /// Resolve against today's downloads. A row tap must still address that
    /// occurrence. Only whole-list actions may skip a missing first song.
    public static func fromDownloads(_ rows: [Track], at: Int?, lookup: (String) -> Track?) -> QuickSelection? {
        if let at, !rows.indices.contains(at) { return nil }
        var tracks = [Track]()
        tracks.reserveCapacity(rows.count)
        var start = 0
        for (i, row) in rows.enumerated() {
            let song = lookup(row.id)
            if i == at {
                guard song != nil else { return nil }
                start = tracks.count
            }
            if let song { tracks.append(song) }
        }
        guard !tracks.isEmpty else { return nil }
        return QuickSelection(tracks: tracks, index: start, next: nil, station: nil, downloaded: true)
    }

    public func available(ids: Set<String>) -> Bool { !downloaded || tracks.allSatisfy { ids.contains($0.id) } }
}

public struct QuickRow: Sendable {
    public let title, detail: String
    public let folder: QuickMusic?
    public let selection: QuickSelection?
    public let homePin: Pin?
    public let sample: CatalogItem?
    public let weekly: WeeklyAlbum?
    private let offerExplore: Bool
    private let mixSeed: Track?
    private let weeklyArtist: CatalogArtist?
    public var exploreLabel: String {
        if weeklyArtist != nil { return "Artist" }
        return mixSeed == nil ? "Explore" : "Sound mix"
    }
    public var explore: QuickMusic? {
        if let weeklyArtist { return QuickMusic.artistMenu(weeklyArtist) }
        if let mixSeed { return QuickMusic.mixOptions(mixSeed) }
        return offerExplore ? QuickMusic.options(selection, homePin) : nil
    }

    fileprivate init(_ title: String, _ detail: String = "", folder: QuickMusic? = nil,
                     selection: QuickSelection? = nil, homePin: Pin? = nil, offerExplore: Bool = false,
                     sample: CatalogItem? = nil, weekly: WeeklyAlbum? = nil, mixSeed: Track? = nil,
                     weeklyArtist: CatalogArtist? = nil) {
        precondition(weekly == nil || sample != nil)
        self.weekly = weekly
        self.weeklyArtist = weeklyArtist
        self.mixSeed = mixSeed
        self.offerExplore = offerExplore
        self.homePin = homePin.flatMap { $0.key.isEmpty || $0.title.isEmpty ? nil : $0 }
        precondition(sample != nil ? (folder == nil && selection == nil) : ((folder == nil) != (selection == nil)))
        self.sample = sample
        self.title = title
        self.detail = detail
        self.folder = folder
        self.selection = selection
    }
}

/// Apply these updates only if the player is still waiting for this response.
public struct QuickRead: Sendable {
    public let rows: [QuickRow]
    public let picks: [Pick]
    public let opened: Pin?
    public let mix: DailyMix?

    init(_ rows: [QuickRow] = [], picks: [Pick] = [], opened: Pin? = nil, mix: DailyMix? = nil) {
        self.rows = rows
        self.picks = picks
        self.opened = opened
        self.mix = mix
    }
}

/// Hosts retain typed routes locally. Catalog lookups keep only a search term or canonical song identifier.
public struct QuickMusic: Sendable {
    public enum Screen: Equatable, Sendable { case choices, requests, year, weeklySettings, weeklyPicks }
    private enum Route: Sendable {
        case pins, pinWindow(Int), library, lists, discover, queue
        case panel(Screen), listeningGroups, members(TasteGroup)
        case byEar(Track?), earSeeds(Bool, String?), matches(Track), soundMix(Track, SoundPattern)
        case playlistChoices, suggestions(PlaylistSeed)
        case artistReleases(CatalogArtist, Discography, Int), artistAlbum(ArtistEntry)
        case catalog(String, page: CatalogPage? = nil, replace: Bool = false)
        case chart(ExploreSection, ChartPeriod, Int)
        case librarySongs(GuideBatch)
        case board(DiscoverLayout, replace: Bool = false), group([QuickRow]), recommendation(ExploreItem)
        case songOptions(QuickSelection), collectionOptions(Pin), genrePicks(Pin, Int)
        case replay(RecentListen), credits(Track)
        case nextPick, arrivals(WeeklyTab, String?), arrival(WeeklyAlbum)
        case files(LibraryBlock?), shelf(HomeShelf), search(String, LibraryBlock)
        case browse(BrowseSource, String?), later(QueueContinuation, [Track])
        case songs([Track], Bool), more(ArraySlice<QuickRow>)
    }
    private let route: Route
    public let title: String
    private init(_ title: String, _ route: Route) { self.title = title; self.route = route }

    // Keep the chosen heading through loading, history and cursor navigation.
    private func shortcut(_ heading: String?) -> QuickRow {
        let folder = Self(heading ?? title, route)
        return QuickRow(folder.title, folder: folder)
    }
    /// Presented by the interactive TV host, outside the song and car browsers.
    public var screen: Screen? {
        if case .panel(let value) = route { return value }
        return nil
    }
    public var needsDownloadIndex: Bool {
        switch route {
        case .panel, .queue, .group, .more: return false
        default: return true
        }
    }
    public var emptyMessage: String {
        switch route {
        case .pins, .pinWindow: return "No pins here. Go back to choose music."
        case .catalog: return "No catalog matches. Try another title or artist."
        case .listeningGroups: return "No listening groups yet."
        case .soundMix: return "No matches for this mix. Try another pattern or song."
        case .matches: return "No analyzed songs sound close to this one yet."
        case .earSeeds(let favorites, _): return favorites ? "No favorite songs yet." : "No recently added songs."
        case .playlistChoices: return "No playlists of your own on this server."
        case .suggestions: return "No library matches for this playlist."
        case .genrePicks: return "No albums or artists available for this genre."
        case .credits: return "No unique library match for this song."
        case .nextPick: return "No new pick right now. Check This week for the current set."
        case .arrivals: return "No albums available here yet."
        case .chart(.concerts, _, _): return "No upcoming concerts with artist details."
        case .artistReleases: return "No releases or songs available here yet."
        case .shelf(.loved): return "No artists marked as loved yet."
        case .chart: return "No library matches here yet."
        case .board: return "No library matches in these Discover sections."
        case .librarySongs: return "No unique library matches. Try Search."
        case .recommendation: return "No matching song in your library."
        case .shelf(let shelf) where Self.charts.contains(shelf): return "No library matches here yet."
        case .replay: return "No unique library match. Try Search."
        case .shelf(let shelf) where Self.recent.contains(shelf): return "No recent library matches."
        default: return "No music here yet."
        }
    }
    private static let discover = Self("Discover", .discover)
    public static let pins = Self("Pinned to Home", .pins)
    public static let library = Self("Library", .library)
    public static let lists = Self("Playlists", .lists)
    public static let queue = Self("Play Queue", .queue)

    public static func forCarTab(_ tab: CarTab) -> Self {
        switch tab {
        case .library: return .library
        case .playlists: return .lists
        case .favorites: return .shelf(.favorites)
        case .downloads: return .files()
        case .pinned: return .pins
        case .queue: return .queue
        case .recent: return .shelf(.played)
        case .discover: return .discover
        }
    }
    public static func searchTerm(_ input: String) -> String? {
        let query = input.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...128).contains(query.utf16.count), !SongLink.present(query), query.rangeOfCharacter(from: .controlCharacters) == nil else { return nil }
        return query
    }

    // Record only the first page of a submitted TV search, never a selected collection or continuation.
    public var searchHint: SearchHint? {
        switch route {
        case .browse(let source, nil) where source.detail == nil:
            return SearchHint(source.query, source.destination, scope: source.artistScope)
        case .search(let term, let block):
            return block.destination.flatMap { SearchHint(term, $0) }
        default: return nil
        }
    }

    public static func searchAll(_ input: String) -> Self? {
        searchTerm(input).map { Self("Search · All", .browse(BrowseSource(.all, query: $0), nil)) }
    }

    /// Only the explicit catalog action can open this route. Never add it to recent searches.
    public static func catalog(_ input: String) -> Self? {
        if SongLink.present(input) {
            return SongLink.extract(input).map { Self("Song matches", .catalog($0, replace: false)) }
        }
        return searchTerm(input).map { Self("Beyond your library", .catalog($0, replace: false)) }
    }

    var replacesPage: Bool {
        if case .board(_, true) = route { return true }
        if case .catalog(_, _, true) = route { return true }
        return false
    }

    var pinOffset: Int? {
        switch route {
        case .pins: return 0
        case .pinWindow(let offset): return offset
        default: return nil
        }
    }

    var isPins: Bool {
        if case .pins = route { return true }
        return false
    }

    var isWindow: Bool {
        if case .more = route { return true }
        return false
    }

    public static func repeatSearch(_ hint: SearchHint) -> Self? {
        guard let term = searchTerm(hint.term) else { return nil }
        let source = BrowseSource(hint.destination, query: term, artistScope: hint.scope)
        return Self("Search · " + hint.label, .browse(source, nil))
    }

    public static let searchBlocks: [LibraryBlock] = [.tracks, .albums, .artists, .playlists, .genres, .favorites]
    public static func search(_ term: String, in block: LibraryBlock = .tracks) -> Self {
        Self("Search · " + block.title, .search(term, block))
    }
    public static func files(_ block: LibraryBlock? = nil) -> Self { Self(block?.title ?? "Downloads", .files(block)) }
    private static func shelf(_ shelf: HomeShelf) -> Self { Self(shelf.title, .shelf(shelf)) }
    private static let sections: [HomeShelf] = [.favorites, .rated, .shuffle, .tracks, .mixes, .stations, .playlists, .smart, .savedMixes]
    private static let recent: [HomeShelf] = [.listens, .played]
    private static let discovery: [HomeShelf] = [.rediscover, .neverPlayed]
    private static let charts: [HomeShelf] = [.top, .popular, .trending, .artists, .highlights, .newReleases] +
        ShelfCategory.recommendations.shelves
    private static let supported = sections + recent + discovery + charts + [
        HomeShelf.libraryAlbums, .libraryArtists, .libraryGenres, .genres, .added, .latest, .anniversaries
    ]
    private static let blocks: [LibraryBlock] = [.added, .albums, .artists, .genres, .tracks]
    private static func folders(_ routes: [Self]) -> [QuickRow] { routes.map { QuickRow($0.title, folder: $0) } }

    private static func chartMenu(interactive: Bool) -> Self {
        let periods = [HomeShelf.popularMonth, .trendingMonth, .topMonth].compactMap { shelf -> Self? in
            guard let section = shelf.explore else { return nil }
            let choices = ChartPeriod.allCases.map { period in
                QuickRow(period.rawValue, folder: Self(shelf.titleFor(period), .chart(section, period, 0)))
            }
            return Self(section.rawValue, .group(choices))
        }
        let following = [HomeShelf.following, .followedReleases, .concerts].compactMap {
            preview($0, nil, interactive: interactive)
        }
        return Self(DiscoverBlock.charts.title, .group(folders(periods + following)))
    }

    private static func preview(_ shelf: HomeShelf, _ display: ShelfDisplay?, interactive: Bool = false) -> Self? {
        if shelf == .told { return interactive ? Self(shelf.title, .panel(.choices)) : nil }
        if shelf == .requests { return interactive ? Self(shelf.title, .panel(.requests)) : nil }
        if shelf == .groups { return interactive ? Self(shelf.title, .listeningGroups) : nil }
        if shelf == .taste && interactive {
            return Self(shelf.title, .group(folders([Self(HomeShelf.groups.title, .listeningGroups),
                                                .shelf(.loved), Self(HomeShelf.told.title, .panel(.choices))])))
        }
        if shelf == .loved { return interactive ? .shelf(.loved) : nil }
        if shelf == .nextPick { return interactive ? Self(shelf.title, .nextPick) : nil }
        if shelf == .forPlaylist { return Self(shelf.title, .playlistChoices) }
        if shelf == .byEar { return Self(shelf.title, .byEar(nil)) }
        if display?.preview == false, let source = shelf.librarySource() { return Self(shelf.title, .browse(source, nil)) }
        if let tab = shelf.weekly { return Self(shelf.title, .arrivals(tab, nil)) }
        guard let section = shelf.explore, interactive || section != .concerts else { return nil }
        let period = display?.period ?? .month
        return Self(shelf.titleFor(period), .chart(section, period, 0))
    }

    // Keep the selected recording as the anchor even if playback advances while browsing.
    public static func fromSong(_ song: Track) -> QuickRow {
        QuickRow("Explore this song", song.title, folder: Self(song.title, .group(songRows(song))), homePin: song.pin)
    }

    static func songOptions(_ choice: QuickSelection) -> Self { Self(choice.song.title, .songOptions(choice)) }
    static func collectionOptions(_ pin: Pin) -> Self { Self(pin.title, .collectionOptions(pin)) }

    fileprivate static func options(_ choice: QuickSelection?, _ pin: Pin?) -> Self? {
        if let choice {
            let song = choice.song
            guard !choice.downloaded, !song.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  !song.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
            return Self(song.title, .songOptions(choice))
        }
        guard let pin, pin.kind == .artist || pin.libraryRadio != nil else { return nil }
        return Self(pin.title, .collectionOptions(pin))
    }

    private static func artistRows(_ pin: Pin) -> [QuickRow] {
        ArtistSection.allCases.map { section in
            let source = BrowseSource(.collection, detail: pin, artistSection: section)
            let route = Self(section.rawValue + " · " + pin.title, .browse(source, nil))
            return QuickRow(section.rawValue, pin.title, folder: route, homePin: section == .songs ? pin : nil)
        }
    }

    private static func foldWords(_ query: String) -> [String] {
        Array(Set(DownloadSearch.fold(query).split(whereSeparator: \.isWhitespace).map(String.init)))
    }

    private static func matchesFoldWords(_ words: [String], _ fields: String...) -> Bool {
        guard !words.isEmpty else { return true }
        let combined = DownloadSearch.fold(fields.joined(separator: "\0"))
        return words.allSatisfy { combined.contains($0) }
    }

    /// Instant local catalog search across downloaded and playback-cached tracks with zero network calls.
    public static func offlineCatalogSearch(_ term: String, page: CatalogPage? = nil,
                                            downloads: DownloadedLibrary, layout: HomeLayout = HomeLayout(),
                                            matches: [UUID: [String]] = [:]) async throws -> CatalogMatches {
        let query = term.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty else {
            return CatalogMatches(items: [], incomplete: false, artists: [], page: page)
        }
        if SongLink.present(term) {
            return CatalogMatches(items: [], incomplete: false, artists: [],
                                  notice: "Go online to look up song links.", page: page)
        }
        let words = foldWords(query)
        func localPin(_ pick: Pick) -> Pin {
            let pin = pick.pin
            guard (pin.kind == .album || pin.kind == .artist), pin.key.hasPrefix("id:") else { return pin }
            return Pin(pin.kind, String(pin.key.dropFirst(3)), pin.title, pin.detail, radioID: pin.radioID)
        }
        let includeArtists = page == nil || page?.bucket == .artists
        let includeAlbums = page == nil || page?.bucket == .albums
        let includeTracks = page == nil || page?.bucket == .tracks
        let includeExtras = page == nil

        var collections = [Pin]()
        if includeArtists {
            let artistPicks = downloads.artistPage(.all).picks.filter {
                matchesFoldWords(words, $0.pin.title)
            }
            collections += artistPicks.map(localPin)
        }
        if includeAlbums {
            let albumPicks = downloads.contents(.albums).picks.filter { pick in
                let years = Set(pick.tracks.compactMap(\.year)).map(String.init).joined(separator: "\0")
                return matchesFoldWords(words, pick.pin.title, pick.pin.detail, years)
            }
            collections += albumPicks.map(localPin)
        }
        if includeExtras {
            let genrePicks = downloads.contents(.genres).picks.filter {
                matchesFoldWords(words, $0.pin.title)
            }
            let playlistPicks = downloads.playlists(layout.smart, matches: matches).picks.filter {
                matchesFoldWords(words, $0.pin.title)
            }
            collections += genrePicks.map(localPin) + playlistPicks.map(localPin)
        }
        let localTracks = includeTracks ? try await DownloadSearch.savedSongs(downloads.saved, query: query) : []
        return CatalogMatches(items: [], incomplete: false, artists: [],
                              local: localTracks, collections: collections, page: page)
    }

    private static func collectionOptions(_ pin: Pin, interactive: Bool, offlineOnly: Bool = false) -> [QuickRow] {
        var rows = pin.kind == .artist ? artistRows(pin) : [
            QuickRow("Songs", pin.title, folder: Self(pin.title, .browse(BrowseSource(.collection, detail: pin), nil)), homePin: pin)
        ]
        if !offlineOnly, let radio = pin.libraryRadio {
            let label = pin.label + " radio"
            let route = Self(label + " · " + pin.title, .browse(BrowseSource(.collection, detail: radio), nil))
            rows.append(QuickRow(label, pin.title, folder: route, homePin: radio))
        }
        if !offlineOnly, interactive, pin.kind == .genre, genreGuide(pin.key)?.title == pin.key {
            rows.append(QuickRow("Discover genre", pin.title, folder: Self("Discover · " + pin.title, .genrePicks(pin, 0))))
        }
        return rows
    }

    fileprivate static func mixOptions(_ seed: Track) -> Self {
        let rows = SoundPattern.allCases.map { pattern in
            QuickRow(pattern.label, pattern.hint, folder: Self(pattern.label + " · " + seed.title, .soundMix(seed, pattern)))
        }
        return Self("Sound mix · " + seed.title, .group(rows))
    }

    private static func songRows(_ song: Track, creditsOnly: Bool = false) -> [QuickRow] {
        var choices = [QuickRow]()
        func browse(_ title: String, _ detail: String, _ pin: Pin?) {
            guard let pin else { return }
            let source = BrowseSource(.collection, detail: pin)
            let heading = detail.isEmpty ? title : title + " · " + detail
            choices.append(QuickRow(title, detail, folder: Self(heading, .browse(source, nil)), homePin: pin,
                                    offerExplore: pin.kind == .genre))
        }
        func artist(_ label: String, _ id: String?, _ name: String) {
            guard let id, !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return }
            let pin = Pin(.artist, id, name.isEmpty ? label : name, radioID: id == song.artistId ? song.seed?.artist : nil)
            choices.append(QuickRow(label, pin.title, folder: Self(pin.title, .group(artistRows(pin))), homePin: pin))
        }
        browse("Album", song.albumTitle, song.albumPin)
        artist("Artist", song.artistId, song.artistName)
        if song.albumArtistId != song.artistId {
            artist("Album artist", song.albumArtistId, song.albumArtistName ?? "")
        }
        let genre = song.seed?.genre.map { Pin(.genre, $0, $0) }
        if let genre { browse("Genre", genre.title, genre) }
        if !creditsOnly && !song.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            if song.artistId == nil || song.albumPin == nil {
                choices.append(QuickRow("Look up credits", song.title, folder: Self("Library credits", .credits(song))))
            }
            browse("Similar songs", song.title, song.similarPin)
            browse("Song radio", song.title, song.pin.libraryRadio)
            browse("Radio by sound", song.title, song.soundRadio)
            if song.soundRadio != nil {
                choices.append(QuickRow("Sound mix", song.title, folder: mixOptions(song)))
            }
        }
        browse("Album radio", song.albumTitle, song.albumPin?.libraryRadio)
        browse("Artist radio", song.artistName, TrackLink.artist.target(song)?.libraryRadio)
        if let genre { browse("Genre radio", genre.title, genre.libraryRadio) }
        return choices
    }

    public static func shortcuts(_ layout: HomeLayout, filters: [FilteredSection] = [],
                                 displays: [String: ShelfDisplay] = [:]) -> [QuickRow] {
        window(homeRows(layout, filters: filters, displays: displays, includeFallback: true)[...], limit: 41)
    }

    private static func homeRows(_ layout: HomeLayout, filters: [FilteredSection], displays: [String: ShelfDisplay],
                                 includeFallback: Bool) -> [QuickRow] {
        func visible(_ shelf: HomeShelf) -> Bool {
            (supported.contains(shelf) || preview(shelf, nil, interactive: includeFallback) != nil) && (shelf != .savedMixes || !layout.mixes.isEmpty)
        }
        var routes: [Self] = layout.pins.isEmpty ? [] : [.pins]
        let preferred = layout.shelves.filter(visible)
        var slots = [Int: [Self]]()
        for filter in filters.onBoard(true) where filter.valid {
            guard let slot = filter.home else { continue }
            let index = layout.shelves.prefix(slot.after).filter(visible).count
            slots[index, default: []].append(Self(filter.name, .browse(filter.source(onHome: true), nil)))
        }
        for index in 0...preferred.count {
            routes += slots[index] ?? []
            guard index < preferred.count else { break }
            let section = preferred[index]
            let folder = preview(section, displays[section.rawValue], interactive: includeFallback) ?? .shelf(section)
            routes.append(Self(layout.titles[section] ?? folder.title, folder.route))
        }
        if layout.recent { routes.append(Self("Recently added tracks", .browse(BrowseSource(.home), nil))) }
        guard includeFallback else { return folders(routes) }
        for section in sections where !preferred.contains(section) && visible(section) { routes.append(.shelf(section)) }
        return folders(routes + [.discover, .library])
    }

    public static func carRoots(limit: Int, downloads: Bool, offlineOnly: Bool = false,
                                layout: CarLayout = CarLayout()) -> [QuickRow] {
        let effective = layout.effectiveTabs(limit: limit, downloads: downloads, sessionOffline: offlineOnly)
        guard !effective.isEmpty else { return [] }
        return folders(effective.map(Self.forCarTab))
    }

    // TV uses the listener's Library layout, independent of the bounded car menu.
    private static func remoteLibrary(_ board: LibraryLayout, filters: [FilteredSection]) -> [QuickRow] {
        func route(_ block: LibraryBlock) -> Self {
            if block == .playlists { return .lists }
            guard let destination = block.destination else { return .shelf(.listens) }
            return Self(block.title, .browse(BrowseSource(destination), nil))
        }
        let visible = board.visible
        let slots = Dictionary(grouping: filters.onBoard(false).filter { $0.valid }) {
            min($0.library?.after ?? 0, visible.count)
        }
        var rows: [QuickRow] = []
        for index in 0...visible.count {
            for section in slots[index] ?? [] {
                let folder = Self(section.name, .browse(section.source(onHome: false), nil))
                rows.append(QuickRow(section.name, section.kind.rawValue, folder: folder))
            }
            if index < visible.count {
                let block = visible[index]
                rows.append(QuickRow(block.title, folder: route(block)))
            }
        }
        var other = LibraryBlock.allCases.filter { !visible.contains($0) }.map(route)
        other += [.pins, .shelf(.played), .shelf(.rated), .shelf(.shuffle), .shelf(.mixes), .shelf(.stations), .discover]
        rows.append(QuickRow("Other sections", folder: Self("Other sections", .group(folders(other)))))
        return rows
    }

    private func songs(_ tracks: [Track], next: QueueContinuation? = nil, station: Station? = nil,
                       downloaded: Bool = false, start: Int = 0) -> [QuickRow] {
        tracks.indices.dropFirst(start).map { index in
            let song = tracks[index]
            return QuickRow(song.title, song.artistName, selection: QuickSelection(tracks: tracks, index: index,
                next: next, station: station, downloaded: downloaded), offerExplore: true)
        }
    }

    // Keep preview-only suggestions out of vehicle browsers and offline playback.
    private func mixRows(_ mix: DailyMix) -> [QuickRow] {
        let playable = songs(mix.tracks)
        return mix.entries.compactMap { entry in
            if let index = entry.queueIndex { return playable[index] }
            guard let sample = entry.sample else { return nil }
            return QuickRow(entry.title, entry.subtitle, sample: sample)
        }
    }

    private func collections(_ picks: [Pick], downloaded: Bool = false, includeSamples: Bool = false) -> [QuickRow] {
        picks.compactMap { pick in
            let pin = pick.pin
            let detail = pin.detail.isEmpty ? pin.label : pin.detail
            if let song = pin.directTrack {
                return QuickRow(pin.title, detail, selection: QuickSelection(tracks: [song], index: 0,
                    next: nil, station: nil, downloaded: downloaded), offerExplore: true)
            }
            if pin.catalogOnly, !downloaded {
                guard includeSamples else { return nil }
                if let album = pin.catalogAlbum {
                    return QuickRow(pin.title, detail, homePin: pin, sample: album)
                }
                guard let artist = pin.catalogArtist else { return nil }
                return QuickRow(pin.title, detail, folder: Self.artistMenu(artist), homePin: pin)
            }
            if includeSamples, !downloaded, let mix = pick.mix {
                let rows = mixRows(mix)
                guard !rows.isEmpty else { return nil }
                return QuickRow(pin.title, mix.summary, folder: Self(pin.title, .group(rows)), homePin: pin)
            }
            if !pick.tracks.isEmpty {
                return QuickRow(pin.title, detail, folder: Self(pin.title, .songs(pick.tracks, downloaded)),
                                homePin: downloaded ? nil : pin)
            }
            if downloaded || pick.mix != nil { return nil }
            return collection(pin, detail)
        }
    }

    public static func fromPin(_ pin: Pin) -> Self {
        Self(pin.title, .browse(BrowseSource(.collection, detail: pin), nil))
    }

    private func collection(_ pin: Pin, _ detail: String) -> QuickRow {
        QuickRow(pin.title, detail, folder: Self.fromPin(pin),
                 homePin: pin, offerExplore: true)
    }

    private func weeklyRow(_ album: WeeklyAlbum, includeSamples: Bool) -> QuickRow? {
        let detail = [album.artist, album.heading, album.status].filter { !$0.isEmpty }.joined(separator: " · ")
        let artist = includeSamples ? album.catalogArtist : nil
        if album.playable { return QuickRow(album.title, detail, folder: Self(album.title, .arrival(album)), weeklyArtist: artist) }
        guard includeSamples, let sample = album.sampleItem else { return nil }
        return QuickRow(album.title, detail, sample: sample, weekly: album, weeklyArtist: artist)
    }

    private func previewRow(_ item: ExploreItem) -> QuickRow? {
        guard item.album?.owned != true, let clip = item.trackPreview ?? item.album?.sample,
              !clip.artist.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !clip.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return QuickRow(item.title, item.subtitle, sample: clip)
    }

    private func catalogRows(_ matches: CatalogMatches, term: String) throws -> [QuickRow] {
        if let message = matches.notice { throw QuickMenuNotice(message: message) }
        let artists = matches.artists.map { artist in
            let detail = [artist.detail, artist.local == nil ? "" : "In library"].filter { !$0.isEmpty }
            return QuickRow(artist.name, detail.joined(separator: " · "), folder: Self.artistMenu(artist))
        }
        var rows = [QuickRow]()
        let flat = matches.page != nil || SongLink.present(term)
        if flat {
            rows += artists
            for pin in matches.collections {
                rows.append(collection(pin, ["In library", pin.detail].filter { !$0.isEmpty }.joined(separator: " · ")))
            }
            rows += songs(matches.local)
        } else if let section = group("Artists", artists) { rows.append(section) }
        for kind in CatalogKind.allCases {
            let samples = matches.items.filter { $0.kind == kind }.map { item in
                let detail = [item.artist, item.context, item.requested ? "Requested" : ""].filter { !$0.isEmpty }
                return QuickRow(item.title, detail.joined(separator: " · "), sample: item)
            }
            if flat { rows += samples }
            else if let section = group(kind == .album ? "Albums" : "Tracks", samples) { rows.append(section) }
        }
        func category(_ page: CatalogPage, replace: Bool = true) -> Self {
            let heading = page.bucket.rawValue.capitalized + " · Page " + String(page.number)
            return Self(heading, .catalog(term, page: page, replace: replace))
        }
        let categories = matches.categories.map { bucket in
            QuickRow("All " + bucket.rawValue, "Library and catalog", folder: category(CatalogPage(bucket), replace: false))
        }
        if categories.count == 1 { rows += categories }
        else if let section = group("Browse by category", categories) { rows.append(section) }
        if matches.incomplete {
            rows.append(QuickRow("Refresh results", "Some results are unavailable.",
                                 folder: Self(title, .catalog(term, page: matches.page, replace: true))))
        }
        if let next = matches.next {
            rows.append(QuickRow("Next page", "Page " + String(next.number), folder: category(next)))
        }
        if let previous = matches.page?.previous {
            let detail = (rows.isEmpty ? "No more results · Page " : "Page ") + String(previous.number)
            rows.append(QuickRow("Previous page", detail, folder: category(previous)))
        }
        return rows
    }

    fileprivate static func artistMenu(_ artist: CatalogArtist) -> Self {
        var options = [QuickRow]()
        if let local = artist.local {
            options.append(QuickRow("In your library", artist.name, folder: Self(local.title, .group(artistRows(local))), homePin: local))
        }
        let radio = artist.radio
        options.append(QuickRow("Artist radio", artist.name,
                                folder: Self(artist.name, .browse(BrowseSource(.collection, detail: radio), nil)), homePin: radio))
        let sections: [Discography] = [.topSongs, .topAlbums, .all, .albums, .eps, .singles]
        for section in sections {
            let title = section.rawValue + " · " + artist.name
            options.append(QuickRow(section.rawValue, artist.name, folder: Self(title, .artistReleases(artist, section, 0))))
        }
        return Self(artist.name, .group(options))
    }

    private func releaseRows(_ page: ArtistPage, artist: CatalogArtist, section: Discography) throws -> [QuickRow] {
        // Preserve chart order. Only locally resolved songs contribute queue positions.
        var playable = songs(page.entries.compactMap(\.song)).makeIterator()
        var rows = page.entries.compactMap { entry -> QuickRow? in
            if entry.song != nil { return playable.next() }
            let sample = entry.sample
            if entry.owned && sample.kind == .album {
                let detail = [sample.context, "In library"].filter { !$0.isEmpty }.joined(separator: " · ")
                return QuickRow(sample.title, detail, folder: Self(sample.title, .artistAlbum(entry)))
            }
            return QuickRow(sample.title, sample.context, sample: sample)
        }
        if let offset = page.next {
            rows.append(QuickRow("More", page.notice, folder: Self(title, .artistReleases(artist, section, offset))))
        }
        if rows.isEmpty && !page.notice.isEmpty { throw QuickMenuNotice(message: page.notice) }
        return rows
    }

    private func recommendations(_ items: [ExploreItem], includeSamples: Bool) -> [QuickRow] {
        let batches = GuideBatch.choices(items).map { batch in
            QuickRow(batch.title, "Review exact matches", folder: Self(batch.title, .librarySongs(batch)))
        }
        return batches + items.compactMap { item -> QuickRow? in
            if item.canPlay || item.canLookUp || item.album?.owned == true {
                let detail = item.canLookUp ? "Find in library · " + item.subtitle : item.subtitle
                return QuickRow(item.title, detail, folder: Self(item.title, .recommendation(item)))
            }
            if includeSamples, let artist = item.artist {
                return QuickRow(item.title, item.subtitle, folder: Self.artistMenu(artist))
            }
            guard let pin = item.local else { return includeSamples ? previewRow(item) : nil }
            return collection(pin, pin.detail.isEmpty ? pin.label : pin.detail)
        }
    }

    private func group(_ name: String, _ rows: [QuickRow]) -> QuickRow? {
        guard !rows.isEmpty else { return nil }
        return QuickRow(name, rows.count == 1 ? "1 item" : "\(rows.count) items", folder: Self(name, .group(rows)))
    }

    // Home can change during playback. A pin window remembers its position, never stale targets.
    static func pinRows(_ pins: [Pin], offset: Int, limit: Int) -> [QuickRow] {
        precondition((2...100).contains(limit))
        guard offset < pins.count else { return [] }
        let end = pins.count - offset > limit ? offset + limit - 1 : pins.count
        let items = Self.pins.collections(pins[offset..<end].map { Pick($0, Self.pins.title) }, includeSamples: true)
        if end == pins.count { return items }
        return items + [QuickRow("More", folder: Self(Self.pins.title, .pinWindow(end)))]
    }

    /// Bound the host list without truncating the actual music queue.
    public static func window(_ rows: ArraySlice<QuickRow>, limit: Int) -> [QuickRow] {
        precondition((2...100).contains(limit))
        if rows.count <= limit { return Array(rows) }
        return rows.prefix(limit - 1) + [QuickRow("More", folder: Self("More", .more(rows.dropFirst(limit - 1))))]
    }

    /// Start the whole list only from its first page, with automatic continuation.
    public func pagedStart(_ rows: [QuickRow]) -> QuickSelection? {
        switch route {
        case .songOptions, .later, .more, .browse(_, .some): return nil
        default: break
        }
        guard let first = rows.first?.selection, first.index == 0, first.next != nil,
              first.station == nil, !first.downloaded else { return nil }
        return first
    }

    // Adding an entire collection to an existing queue needs all the tracks up front.
    public func completeTracks(_ rows: [QuickRow]) -> [Track] {
        switch route {
        case .songOptions, .later, .more, .browse(_, .some): return []
        default: break
        }
        // A mix may start with a whole window of samples. More owns the rest of the same snapshot.
        guard let row = rows.first(where: { $0.sample == nil }) else { return [] }
        var selection = row.selection
        if let folder = row.folder, case .more(let remaining) = folder.route {
            selection = remaining.first(where: { $0.selection != nil })?.selection
        }
        guard let first = selection, first.index == 0, first.next == nil,
              first.station == nil, first.tracks.count > 1 else { return [] }
        for row in rows {
            if let folder = row.folder {
                guard case .more = folder.route else { return [] }
            }
        }
        return first.tracks
    }

    public func load(_ session: DroppedNeedle.LibrarySession, layout: HomeLayout,
                     downloads: DownloadedLibrary? = nil, limit: Int = 41,
                     discover: DiscoverLayout = DiscoverLayout(), filters: [FilteredSection] = [],
                     displays: [String: ShelfDisplay] = [:], playing: Track? = nil,
                     libraryLayout: LibraryLayout? = nil, includeSamples: Bool = false) async throws -> [QuickRow] {
        try await read(session, layout: layout, downloads: downloads, limit: limit, discover: discover,
                       filters: filters, displays: displays, playing: playing, libraryLayout: libraryLayout,
                       includeSamples: includeSamples).rows
    }

    public func read(_ session: DroppedNeedle.LibrarySession, layout: HomeLayout,
                     downloads: DownloadedLibrary? = nil, limit: Int = 41,
                     discover: DiscoverLayout = DiscoverLayout(), filters: [FilteredSection] = [],
                     displays: [String: ShelfDisplay] = [:], playing: Track? = nil,
                     libraryLayout: LibraryLayout? = nil, includeSamples: Bool = false,
                     language: AppLanguage = .en) async throws -> QuickRead {
        var picks: [Pick] = []
        var opened: Pin?
        var contents: DailyMix?
        guard (2...100).contains(limit) else { throw DNError.invalidResponse }
        func offlineSearchPicks(_ query: String, in block: LibraryBlock, artistScope: ArtistScope = .all,
                                from downloads: DownloadedLibrary) -> [Pick] {
            let words = Self.foldWords(query)
            switch block {
            case .albums:
                return downloads.contents(.albums).picks.filter { pick in
                    let years = Set(pick.tracks.compactMap(\.year)).map(String.init).joined(separator: "\0")
                    return Self.matchesFoldWords(words, pick.pin.title, pick.pin.detail, years)
                }
            case .artists:
                return downloads.artistPage(artistScope).picks.filter {
                    Self.matchesFoldWords(words, $0.pin.title)
                }
            case .genres:
                return downloads.contents(.genres).picks.filter {
                    Self.matchesFoldWords(words, $0.pin.title)
                }
            case .playlists:
                return downloads.playlists(layout.smart).picks.filter {
                    Self.matchesFoldWords(words, $0.pin.title)
                }
            case .added:
                return downloads.contents(.added).picks.filter {
                    Self.matchesFoldWords(words, $0.pin.title, $0.pin.detail)
                }
            default:
                return []
            }
        }
        func offlinePinRows(_ pin: Pin, artistSection: ArtistSection = .songs, from downloads: DownloadedLibrary) -> [QuickRow] {
            switch pin.kind {
            case .track:
                return downloads.byID[pin.key].map { songs([$0], downloaded: true) } ?? []
            case .album:
                if pin.key.hasPrefix("name:") {
                    let match = downloads.contents(.albums).picks.first { $0.pin.key == pin.key }
                    return songs(match?.tracks ?? [], downloaded: true)
                }
                let albumKey = pin.key.hasPrefix("id:") ? String(pin.key.dropFirst(3)) : pin.key
                let tracks = downloads.saved.filter { $0.albumId == albumKey }.sorted(by: downloads.albumOrder)
                return songs(tracks, downloaded: true)
            case .catalogAlbum:
                let target = pin.key.lowercased()
                let tracks = downloads.saved.filter { $0.seed?.album?.lowercased() == target }.sorted(by: downloads.albumOrder)
                return songs(tracks, downloaded: true)
            case .artist:
                let artistKey = pin.key.hasPrefix("id:") ? String(pin.key.dropFirst(3)) : pin.key
                func matchesArtist(_ track: Track) -> Bool {
                    if pin.key.hasPrefix("name:") {
                        let target = String(pin.key.dropFirst(5))
                        return track.artistName.caseInsensitiveCompare(target) == .orderedSame ||
                            track.albumArtistName?.caseInsensitiveCompare(target) == .orderedSame
                    }
                    if track.artistId == artistKey || track.albumArtistId == artistKey { return true }
                    if let radio = pin.radioID, track.seed?.artist?.lowercased() == radio.lowercased() { return true }
                    return false
                }
                func matchesContributor(_ track: Track) -> Bool {
                    if pin.key.hasPrefix("name:") {
                        let target = String(pin.key.dropFirst(5))
                        return track.artistName.caseInsensitiveCompare(target) == .orderedSame &&
                            track.albumArtistName?.caseInsensitiveCompare(target) != .orderedSame
                    }
                    return track.artistId == artistKey && track.albumArtistId != artistKey
                }
                switch artistSection {
                case .albums:
                    let picks = downloads.contents(.albums).picks.filter { $0.tracks.contains(where: matchesArtist) }
                    return collections(picks, downloaded: true)
                case .appearances:
                    let picks = downloads.contents(.albums).picks.filter { $0.tracks.contains(where: matchesContributor) }
                    return collections(picks, downloaded: true)
                case .related:
                    return []
                case .favorites:
                    let tracks = downloads.saved.filter { matchesArtist($0) && downloads.feedback[$0.id, .favorite]?.value == 1 }
                        .sorted(by: downloads.ordered)
                    return songs(tracks, downloaded: true)
                case .rated:
                    let tracks = downloads.saved.filter { matchesArtist($0) && (downloads.feedback[$0.id, .rating]?.value ?? 0) > 0 }
                        .sorted(by: downloads.ordered)
                    return songs(tracks, downloaded: true)
                case .songs, .popularity:
                    if let members = DownloadCollection(pin).flatMap({ downloads.index?.members[$0.id] }) {
                        let excluded = downloads.index?.excluded ?? []
                        let tracks = members.filter { !excluded.contains($0) }.compactMap { downloads.byID[$0] }
                        if !tracks.isEmpty { return songs(tracks, downloaded: true) }
                    }
                    let tracks = downloads.saved.filter(matchesArtist).sorted(by: downloads.ordered)
                    return songs(tracks, downloaded: true)
                }
            case .catalogArtist:
                let target = pin.key.lowercased()
                let tracks = downloads.saved.filter { $0.seed?.artist?.lowercased() == target }.sorted(by: downloads.ordered)
                return songs(tracks, downloaded: true)
            case .genre:
                let tracks = downloads.saved.filter {
                    $0.seed?.genre?.caseInsensitiveCompare(pin.key) == .orderedSame
                }.sorted(by: downloads.ordered)
                return songs(tracks, downloaded: true)
            case .playlist, .smart, .localSmart:
                let picks = downloads.playlists(layout.smart).picks
                let match = picks.first { $0.pin.id == pin.id } ?? picks.first { $0.pin.kind == pin.kind && $0.pin.key == pin.key }
                return songs(match?.tracks ?? [], downloaded: true)
            case .customMix:
                guard let mix = layout.mixes.first(where: { $0.pin.id == pin.id }) else { return [] }
                let previous = mix.downloaded { downloads.byID[$0] }
                let tracks = previous.isEmpty ? DownloadedMixIndex(downloads.saved).matches(mix).compactMap { downloads.byID[$0] } : previous
                return songs(tracks, downloaded: true)
            case .mix:
                return songs((pin.lastBatch ?? []).prefix(100).compactMap { downloads.byID[$0] }, downloaded: true)
            case .radio:
                let saved = (pin.lastBatch ?? []).prefix(100).compactMap { downloads.byID[$0] }
                if !saved.isEmpty { return songs(saved, downloaded: true) }
                let parts = pin.key.split(separator: ":", maxSplits: 1)
                guard parts.count == 2 else { return [] }
                let seed = String(parts[1]).lowercased()
                let tracks: [Track]
                switch parts[0] {
                case "genre": tracks = downloads.saved.filter { $0.seed?.genre?.lowercased() == seed }
                case "artist": tracks = downloads.saved.filter { $0.seed?.artist?.lowercased() == seed }
                case "album": tracks = downloads.saved.filter { $0.seed?.album?.lowercased() == seed }
                default: tracks = []
                }
                return songs(tracks.sorted(by: downloads.ordered), downloaded: true)
            case .similar:
                return []
            }
        }
        func offlinePinPick(_ pin: Pin, from downloads: DownloadedLibrary) -> Pick? {
            guard !pin.catalogOnly, pin.kind != .similar else { return nil }
            if pin.kind == .track {
                guard let song = downloads.byID[pin.key] else { return nil }
                return Pick(song.pin, Self.pins.title, [song])
            }
            let tracks = offlinePinRows(pin, from: downloads).compactMap { $0.selection?.song }
            guard !tracks.isEmpty else { return nil }
            return Pick(pin, Self.pins.title, tracks)
        }
        func offlineBrowse(_ source: BrowseSource, _ cursor: String? = nil) -> [QuickRow] {
            guard cursor == nil, let downloads else { return [] }
            if let section = source.section {
                guard let filtered = downloads.filtered(section) else { return [] }
                if let grouped = filtered.grouped { return collections(grouped.picks, downloaded: true) }
                return songs(filtered.songs(), downloaded: true)
            }
            if let detail = source.detail {
                return offlinePinRows(detail, artistSection: source.artistSection, from: downloads)
            }
            let query = source.query.trimmingCharacters(in: .whitespacesAndNewlines)
            switch source.destination {
            case .all:
                let picks = [.artists, .albums, .genres, .playlists].flatMap { block in
                    offlineSearchPicks(query, in: block, artistScope: source.artistScope, from: downloads)
                }
                let tracks = downloads.saved.filter(DownloadSearch.matchesSong(query))
                return collections(picks, downloaded: true) + songs(tracks, downloaded: true)
            case .tracks, .favorites:
                let favoritesOnly = source.destination == .favorites
                if source.rules.count == 0 {
                    let pool = favoritesOnly ? downloads.contents(.favorites).songs : downloads.saved
                    return songs(pool.filter(DownloadSearch.matchesSong(query)), downloaded: true)
                }
                guard source.playlistRules.canEvaluateSaved else { return [] }
                let ids = source.playlistRules.savedIDs(downloads.saved, ledger: downloads.feedback,
                                                        query: query, favoritesOnly: favoritesOnly) { _ in false }
                return songs(ids.compactMap { downloads.byID[$0] }, downloaded: true)
            case .albums:
                return collections(offlineSearchPicks(query, in: .albums, from: downloads), downloaded: true)
            case .artists:
                return collections(offlineSearchPicks(query, in: .artists, artistScope: source.artistScope, from: downloads), downloaded: true)
            case .genres:
                return collections(offlineSearchPicks(query, in: .genres, from: downloads), downloaded: true)
            case .playlists:
                return collections(offlineSearchPicks(query, in: .playlists, from: downloads), downloaded: true)
            case .added:
                return collections(offlineSearchPicks(query, in: .added, from: downloads), downloaded: true)
            case .home:
                guard layout.recent else { return [] }
                let recent = downloads.saved.filter { $0.dateAdded != nil }
                    .sorted { ($0.dateAdded ?? 0) > ($1.dateAdded ?? 0) }
                return songs(recent, downloaded: true)
            default:
                return []
            }
        }
        func browse(_ source: BrowseSource, _ cursor: String? = nil) async throws -> [QuickRow] {
            if session.offlineOnly { return offlineBrowse(source, cursor) }
            let page = try await source.load(session, layout: layout, cursor: cursor)
            if source.destination == .all {
                // Keep albums and artists browsable. Only the song bucket belongs in playback.
                return collections(page.picks) + songs(page.tracks)
            }
            if includeSamples, let mix = page.mix {
                opened = page.dailyMix
                contents = mix
                return mixRows(mix)
            }
            let radio = source.detail.flatMap { $0.kind == .radio ? Station(radio: $0) : nil }
            // An appearance cursor is for releases. Never substitute unrelated songs
            // from a compilation when the selected artist has no matching files.
            let appearances = source.detail?.kind == .artist && source.artistSection == .appearances
            let continuation = source.continuation(page.next, extent: page.extent)
            var rows = page.tracks.isEmpty && !appearances ? collections(page.picks) :
                songs(page.tracks, next: continuation, station: radio)
            if let continuation, radio == nil {
                rows.append(QuickRow("More", folder: Self(title, .later(continuation, page.tracks))))
            } else if let next = page.next, next != cursor, !rows.isEmpty || appearances {
                rows.append(QuickRow("More", folder: Self(title, .browse(source, next))))
            }
            return rows
        }
        var rows: [QuickRow]
        switch route {
        case .library:
            if session.offlineOnly {
                return try await Self.files().read(session, layout: layout, downloads: downloads, limit: limit)
            }
            if let libraryLayout {
                rows = Self.remoteLibrary(libraryLayout, filters: filters)
                break
            }
            var routes: [Self] = [.pins] + Self.recent.map(Self.shelf) + [.discover]
            let home = Self.homeRows(layout, filters: filters, displays: displays, includeFallback: false)
            if home.count > (layout.pins.isEmpty ? 0 : 1) { routes.insert(Self("Home", .group(home)), at: 0) }
            for block in Self.blocks {
                if let destination = block.destination { routes.append(Self(block.title, .browse(BrowseSource(destination), nil))) }
            }
            routes += [.lists, .shelf(.favorites), .shelf(.rated), .shelf(.shuffle), .shelf(.mixes), .shelf(.stations)]
            if downloads != nil { routes.append(.files()) }
            rows = Self.folders(routes)
        case .discover:
            if session.offlineOnly {
                guard downloads != nil else { return QuickRead() }
                var offlineRoutes: [Self] = [.shelf(.shuffle), .shelf(.favorites), .shelf(.rated), .shelf(.played), .shelf(.listens)]
                if !layout.mixes.isEmpty { offlineRoutes.insert(.shelf(.savedMixes), at: 0) }
                rows = Self.folders(offlineRoutes)
                break
            }
            let arrived = Self(HomeShelf.kept.title, .arrivals(.kept, nil))
            let board = Self("My Discover", .board(discover))
            let charts: [HomeShelf] = [.top, .popular, .trending]
            var routes = [board, .shelf(.mixes), .shelf(.stations)]
            if includeSamples && !session.offlineOnly { routes.append(Self("Weekly picks", .panel(.weeklyPicks))) }
            routes.append(arrived)
            rows = Self.folders(routes + (Self.discovery + charts).map(Self.shelf))
        case .board(let order, let replace):
            guard !session.offlineOnly else { return QuickRead() }
            // A layout with just chart or weekly shortcuts needs no Discover document.
            var page = BrowsePage()
            var unavailable = false
            if order.sections.contains(where: { $0.preview == nil }) {
                do {
                    page = try await BrowseSource(.discover).load(session, layout: layout, includeDeck: order.sections.contains(.deck),
                                                                  includeLounge: order.sections.contains(.lounge))
                } catch DNError.signedOut { throw DNError.signedOut }
                catch is CancellationError { throw CancellationError() }
                catch {
                    try Task.checkCancellation()
                    // A failed retry must keep the previous board available via Back.
                    guard includeSamples, !replace, !session.offlineOnly else { throw error }
                    unavailable = true
                }
            }
            picks = page.picks
            let inline = Set(order.sections.compactMap(\.preview))
            let shortcuts = order.shortcuts.compactMap { block -> QuickRow? in
                let link: Self?
                switch block {
                case .taste: link = Self.preview(.taste, nil, interactive: includeSamples)
                case .year: link = includeSamples ? Self(block.title, .panel(.year)) : nil
                case .settings: link = includeSamples ? Self(block.title, .panel(.weeklySettings)) : nil
                case .requests: link = Self.preview(.requests, nil, interactive: includeSamples)
                case .playlist: link = Self(block.title, .playlistChoices)
                case .charts: link = Self.chartMenu(interactive: includeSamples)
                case .byEar: link = Self(block.title, .byEar(page.soundSeed))
                default:
                    guard let shelf = HomeShelf(rawValue: block.rawValue), shelf.weekly != nil, !inline.contains(shelf) else { return nil }
                    link = Self.preview(shelf, nil)
                }
                guard let link else { return nil }
                return link.shortcut(order.titles[block])
            }
            let sections: [QuickRow] = order.rows(page.picks, page.guides, onDemand: true).compactMap { row in
                if row.block == .anniversaries && row.rows.isEmpty {
                    return Self.shelf(.anniversaries).shortcut(row.title)
                }
                if let shelf = row.block.preview, let link = Self.preview(shelf, order.displays[row.block], interactive: includeSamples) {
                    return link.shortcut(order.titles[row.block])
                }
                return group(row.title, collections(row.rows, includeSamples: includeSamples) + recommendations(row.guides.flatMap(\.items), includeSamples: includeSamples))
            }
            rows = shortcuts
            if includeSamples, let notice = unavailable ? "Couldn’t load recommendations." : page.progress?.notice(order, empty: sections.isEmpty) {
                rows.append(QuickRow(unavailable ? "Retry recommendations" : "Check again", notice,
                                     folder: Self(title, .board(order, replace: true))))
            }
            rows += sections
        case .panel: return QuickRead()
        case .listeningGroups:
            guard !session.offlineOnly else { return QuickRead() }
            let taste = try await session.discoverTaste()
            rows = taste.groups.filter { !$0.artists.isEmpty }.map { group in
                QuickRow(group.name, group.shareLabel, folder: Self(group.name, .members(group)))
            }
            if rows.isEmpty && taste.updating { throw QuickMenuNotice(message: "DroppedNeedle is updating your taste.") }
        case .members(let group):
            rows = group.artists.compactMap { artist in
                // A taste MBID can open radio or charts, but it is not a local artist ID.
                guard let catalog = CatalogArtist(id: artist.id, name: artist.name, detail: "", local: nil) else { return nil }
                return QuickRow(artist.name, artist.listeningSummary, folder: Self.artistMenu(catalog))
            }
        case .playlistChoices:
            guard !session.offlineOnly else { return QuickRead() }
            rows = try await session.playlistSeeds().map { seed in
                QuickRow(seed.title, seed.category, folder: Self(seed.title, .suggestions(seed)))
            }
        case .suggestions(let seed):
            guard !session.offlineOnly else { return QuickRead() }
            rows = recommendations(try await session.suggestions(for: seed).items, includeSamples: includeSamples)
        case .byEar(let seed):
            guard !session.offlineOnly else { return QuickRead() }
            func option(_ label: String, _ song: Track?) -> QuickRow? {
                guard let song, validID(song.id), !song.title.isEmpty else { return nil }
                let detail = [song.title, song.artistName].filter { !$0.isEmpty }.joined(separator: " · ")
                return QuickRow(label, detail, folder: Self("Like " + song.title, .matches(song)), mixSeed: includeSamples ? song : nil)
            }
            rows = [option("Now playing", playing),
                    option("Discover pick", seed?.id == playing?.id ? nil : seed)].compactMap { $0 }
            rows += Self.folders([Self("Favorite songs", .earSeeds(true, nil)),
                                  Self("Recently added songs", .earSeeds(false, nil))])
        case .earSeeds(let favorites, let cursor):
            guard !session.offlineOnly else { return QuickRead() }
            let page = try await session.tracks(favorites: favorites, cursor: cursor, recent: !favorites)
            rows = page.items.map {
                QuickRow($0.title, $0.artistName, folder: Self("Like " + $0.title, .matches($0)), mixSeed: includeSamples ? $0 : nil)
            }
            if let next = page.next, next != cursor, !rows.isEmpty {
                rows.append(QuickRow("More", folder: Self(title, .earSeeds(favorites, next))))
            }
        case .soundMix(let seed, let pattern):
            guard !session.offlineOnly else { return QuickRead() }
            let station = Station(pattern, seed: seed)
            let matches = try await station.next(session, queue: [])
            guard !matches.isEmpty else { return QuickRead() }
            let batch = [seed] + matches
            let start = QuickSelection(tracks: batch, index: 0, next: nil, station: station, downloaded: false)
            rows = [QuickRow("Start mix", seed.title + " · " + seed.artistName, selection: start)] + songs(batch, station: station, start: 1)
        case .matches(let seed):
            guard !session.offlineOnly else { return QuickRead() }
            let matches = try await session.soundMatches(seed.id, place: seed.membership)
            let tracks = matches.map(\.track)
            rows = matches.enumerated().map { index, match in
                let parts = [match.track.artistName, match.closeness(in: language)] + match.tags.prefix(2)
                let detail = parts.filter { !$0.isEmpty }.joined(separator: " · ")
                let selection = QuickSelection(tracks: tracks, index: index, next: nil, station: nil, downloaded: false)
                let untitled = match.track.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                return QuickRow(untitled ? "Untitled song" : match.track.title, detail, selection: selection,
                                homePin: untitled ? nil : match.track.pin, offerExplore: true)
            }
        case .artistReleases(let artist, let section, let offset):
            guard !session.offlineOnly else { return QuickRead() }
            let page = try await session.artistPage(artist, section: section, offset: offset)
            rows = try releaseRows(page, artist: artist, section: section)
        case .artistAlbum(let entry):
            guard !session.offlineOnly else { return QuickRead() }
            let album = try await session.libraryAlbum(entry)
            rows = try await browse(BrowseSource(.collection, detail: album))
        case .chart(let section, let period, let offset):
            guard !session.offlineOnly else { return QuickRead() }
            let page = try await session.explore(section, period: period, offset: offset)
            if section == .concerts && page.items.isEmpty && !page.notice.isEmpty {
                throw QuickMenuNotice(message: page.notice)
            }
            rows = recommendations(page.items, includeSamples: includeSamples)
            if let next = page.next {
                rows.append(QuickRow("More", folder: Self(title, .chart(section, period, next))))
            }
        case .songOptions(let choice):
            let song = choice.song
            if session.offlineOnly {
                rows = [QuickRow("Play from here", song.artistName, selection: choice)]
            } else {
                rows = [QuickRow("Play from here", song.artistName, selection: choice, homePin: song.pin)] + Self.songRows(song)
            }
        case .collectionOptions(let pin):
            rows = Self.collectionOptions(pin, interactive: includeSamples && !session.offlineOnly, offlineOnly: session.offlineOnly)
        case .genrePicks(let genre, let offset):
            guard includeSamples, !session.offlineOnly else { return QuickRead() }
            let page = try await session.genrePage(genre, offset: offset)
            guard let owned = page.genreLibraryCount else { throw DNError.invalidResponse }
            let popular = page.items.dropFirst(owned)
            rows = [
                group("In your library", recommendations(Array(page.items.prefix(owned)), includeSamples: true)),
                group("Popular albums", recommendations(popular.filter { $0.album != nil }, includeSamples: true)),
                group("Popular artists", recommendations(popular.filter { $0.album == nil }, includeSamples: true))
            ].compactMap { $0 }
            if let next = page.next {
                rows.append(QuickRow("More", genre.title, folder: Self(title, .genrePicks(genre, next))))
            }
        case .group(let entries): rows = entries
        case .credits(let song):
            guard !session.offlineOnly else { return QuickRead() }
            guard let batch = LibraryDetails.batches([song]).first,
                  let match = try await batch.resolve(session)[song.id] else { return QuickRead() }
            rows = Self.songRows(match, creditsOnly: true)
        case .librarySongs(let batch):
            guard !session.offlineOnly else { return QuickRead() }
            rows = songs(try await batch.resolve(session))
        case .recommendation(let item):
            guard !session.offlineOnly else { return QuickRead() }
            if let album = item.album {
                let pin = try await session.libraryAlbum(album)
                rows = try await browse(BrowseSource(.collection, detail: pin))
            } else if let song = try await session.guideTrack(item) {
                rows = songs([song])
            } else if includeSamples, let preview = previewRow(item) {
                rows = [preview]
            } else { rows = [] }
        case .lists:
            if session.offlineOnly {
                var routes: [Self] = [.files(.playlists)]
                if !layout.smart.isEmpty { routes.append(.shelf(.smart)) }
                if !layout.mixes.isEmpty { routes.append(.shelf(.savedMixes)) }
                rows = Self.folders(routes)
            } else {
                var routes: [Self] = [Self("Saved playlists", .browse(BrowseSource(.playlists), nil)), .shelf(.smart)]
                if !layout.mixes.isEmpty { routes.append(.shelf(.savedMixes)) }
                rows = Self.folders(routes + [.shelf(.mixes)])
            }
        case .pins:
            if session.offlineOnly {
                guard let downloads else { return QuickRead() }
                rows = collections(layout.pins.compactMap { offlinePinPick($0, from: downloads) }, downloaded: true)
            } else {
                rows = includeSamples ? Self.pinRows(layout.pins, offset: 0, limit: limit) :
                    collections(layout.pins.map { Pick($0, title) })
            }
        case .pinWindow(let offset):
            if session.offlineOnly {
                guard let downloads, offset < layout.pins.count else { return QuickRead() }
                rows = collections(layout.pins.dropFirst(offset).compactMap { offlinePinPick($0, from: downloads) }, downloaded: true)
            } else {
                rows = Self.pinRows(layout.pins, offset: offset, limit: limit)
            }
        case .nextPick:
            guard !session.offlineOnly else { return QuickRead() }
            // A phone may have answered the teaser while TV was open. Never resolve by row number.
            let board = try await session.homePicks([.nextPick], layout: layout)
            guard board.unavailable.isEmpty else { throw DNError.invalidResponse }
            guard let teaser = board.previews[.nextPick]?.cards.first?.weekly else { return QuickRead() }
            let week = try await session.weekly(.week)
            guard let current = week.selected(teaser).albums.first, current.state.isEmpty || current.state == "open",
                  let row = weeklyRow(current, includeSamples: includeSamples) else { return QuickRead() }
            rows = [row]
        case .arrivals(let tab, let cursor):
            guard !session.offlineOnly else { return QuickRead() }
            let page = try await session.weekly(tab, cursor: cursor)
            var ready = page.albums.compactMap { weeklyRow($0, includeSamples: includeSamples) }
            if let next = page.next { ready.append(QuickRow("More", folder: Self(title, .arrivals(tab, next)))) }
            rows = ready
        case .arrival(let album):
            guard !session.offlineOnly else { return QuickRead() }
            let pin = try await session.weeklyPin(album)
            rows = try await browse(BrowseSource(.collection, detail: pin))
        case .replay(let listen):
            guard !session.offlineOnly else { return QuickRead() }
            // Resolve one event at a time. A recording ID is never a playable file ID.
            if listen.isAlbum {
                guard let album = try await session.listenAlbum(listen) else { return QuickRead() }
                rows = try await browse(BrowseSource(.collection, detail: album))
            } else {
                guard let song = try await session.findListen(listen).track else { return QuickRead() }
                rows = songs([song])
            }
        case .shelf(let shelf):
            if session.offlineOnly {
                guard let downloads else { return QuickRead() }
                switch shelf {
                case .listens: rows = songs(downloads.recentPlays, downloaded: true)
                case .played:
                    var seen = Set<String>()
                    let order = downloads.recentPlays.map(\.albumId).filter { !$0.isEmpty && seen.insert($0).inserted }
                    var groups = [String: Pick]()
                    for pick in downloads.contents(.albums).picks {
                        if let id = pick.tracks.first?.albumId { groups[id] = pick }
                    }
                    rows = collections(order.compactMap { groups[$0] }, downloaded: true)
                case .tracks:
                    let sorted = downloads.saved.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
                    rows = songs(sorted, downloaded: true)
                case .shuffle: rows = songs(downloads.saved.shuffled(), downloaded: true)
                case .favorites: rows = songs(downloads.contents(.favorites).songs, downloaded: true)
                case .rated:
                    let rated = downloads.saved.filter { (downloads.feedback[$0.id, .rating]?.value ?? 0) >= 4 }
                        .sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
                    rows = songs(rated, downloaded: true)
                case .playlists:
                    rows = collections(downloads.playlists(layout.smart).picks.filter { $0.pin.kind == .playlist }, downloaded: true)
                case .smart:
                    let local = layout.smart.compactMap { list -> Pick? in
                        let tracks = downloads.deviceSongs(list)
                        return tracks.isEmpty ? nil : Pick(list.pin, HomeShelf.smart.title, tracks)
                    }
                    let synced = downloads.playlists(layout.smart).picks.filter { $0.pin.kind == .smart }
                    rows = collections(local + synced, downloaded: true)
                case .savedMixes:
                    let mixIndex = DownloadedMixIndex(downloads.saved)
                    let picks = layout.mixes.compactMap { mix -> Pick? in
                        let previous = mix.downloaded { downloads.byID[$0] }
                        let tracks = previous.isEmpty ? mixIndex.matches(mix).compactMap { downloads.byID[$0] } : previous
                        return tracks.isEmpty ? nil : Pick(mix.pin, HomeShelf.savedMixes.title, tracks)
                    }
                    rows = collections(picks, downloaded: true)
                case .libraryAlbums: rows = collections(downloads.contents(.albums).picks, downloaded: true)
                case .libraryArtists: rows = collections(downloads.contents(.artists).picks, downloaded: true)
                case .genres, .libraryGenres: rows = collections(downloads.contents(.genres).picks, downloaded: true)
                case .added: rows = collections(downloads.contents(.added).picks, downloaded: true)
                default: return QuickRead()
                }
                break
            }
            let board = try await session.homePicks([shelf], layout: layout)
            if !board.unavailable.isEmpty && board.picks.isEmpty { throw DNError.invalidResponse }
            picks = board.picks
            if let history = board.history ?? board.albumHistory {
                let choices = history.listens.filter { $0.canResolve }.map {
                    QuickRow($0.title, $0.detail, folder: Self($0.title, .replay($0)))
                }
                return QuickRead(Self.window(choices[...], limit: limit))
            }
            let tracks = board.songs(shelf)
            if tracks.isEmpty {
                let guides = board.guides(shelf)
                if guides.count > 1 {
                    rows = guides.compactMap { group($0.title, recommendations($0.items, includeSamples: includeSamples)) }
                } else { rows = collections(board.picks, includeSamples: includeSamples) + recommendations(guides.flatMap(\.items), includeSamples: includeSamples) }
            } else {
                let next = board.continuation(shelf)
                rows = songs(tracks, next: next)
                if let next { rows.append(QuickRow("More", folder: Self(title, .later(next, tracks)))) }
            }
        case .later(let next, let previous):
            guard !session.offlineOnly else { return QuickRead() }
            // Show only the new rows, but Previous and Play from here need the entire list.
            let page = try await next.upcomingPage(current: { previous }) { try await $0.load(session) }
            let tracks = previous + page.additions
            rows = songs(tracks, next: page.next, start: previous.count)
            if let more = page.next { rows.append(QuickRow("More", folder: Self(title, .later(more, tracks)))) }
        case .queue:
            return QuickRead()
        case .files(let block):
            guard let downloads else { throw DNError.invalidResponse }
            if let block {
                let page = block == .playlists ? downloads.playlists(layout.smart) : downloads.contents(block)
                if block == .tracks || block == .favorites || block == .played {
                    rows = songs(page.picks.compactMap(\.pin.directTrack), downloaded: true)
                } else { rows = collections(page.picks, downloaded: true) }
            } else {
                let history: [LibraryBlock] = downloads.recentPlays.isEmpty ? [] : [.played]
                rows = Self.folders((history + [.favorites, .playlists] + Self.blocks).map { .files($0) })
            }
        case .songs(let tracks, let downloaded): rows = songs(tracks, downloaded: downloaded)
        case .browse(let source, let cursor): rows = try await browse(source, cursor)
        case .more(let slice): return QuickRead(Self.window(slice, limit: limit))
        case .catalog(let term, let page, _):
            guard includeSamples, !session.offlineOnly else { return QuickRead() }
            let matches = try await session.catalogSearch(term, page: page)
            rows = try catalogRows(matches, term: term)
        case .search(let term, let block):
            guard let query = Self.searchTerm(term), Self.searchBlocks.contains(block),
                  let destination = block.destination else { throw DNError.invalidResponse }
            if session.offlineOnly {
                guard let downloads else { return QuickRead() }
                switch block {
                case .tracks:
                    rows = songs(downloads.saved.filter(DownloadSearch.matchesSong(query)), downloaded: true)
                case .favorites:
                    rows = songs(downloads.contents(.favorites).songs.filter(DownloadSearch.matchesSong(query)), downloaded: true)
                default:
                    rows = collections(offlineSearchPicks(query, in: block, from: downloads), downloaded: true)
                }
            } else {
                rows = try await browse(BrowseSource(destination, query: query, artistScope: .all))
            }
        }
        return QuickRead(Self.window(rows[...], limit: limit), picks: picks, opened: opened, mix: contents)
    }
}
