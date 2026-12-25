#if os(tvOS) || os(iOS)
import SwiftUI
import Combine
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

// Keep the lazy stack's tuple small. Building every possible section in the
// same frame can exhaust the iPhone main stack even when most rows are hidden.
// A view boundary defers each section without adding a new layout container.
private struct LibraryContent<Content: View>: View {
    let make: @MainActor () -> Content

    var body: some View { make() }
}

#if os(iOS)
private struct PhoneDockStack<Controls: View>: View {
    @Environment(\.phoneAppearance) private var appearance
    @ViewBuilder let controls: Controls

    var body: some View {
        VStack(spacing: appearance.floating ? 5 : 0) {
            controls
        }
    }
}
#endif

private struct LoadingPlaylistRow: View {
    let number: Int
    let track: Track

    var body: some View {
        HStack {
            Text(String(number)).foregroundStyle(.secondary).frame(minWidth: 32)
            VStack(alignment: .leading) {
                Text(track.title).bold()
                Text(track.artistName).font(.subheadline).foregroundStyle(.secondary)
            }.lineLimit(1)
            Spacer()
        }.padding(.vertical, 7)
    }
}

private struct PinPlayback {
    let plan: HomeLayout.PinnedPlan
    let play: UUID
    var songs: [Track]?
    var message: InterfaceLabel? = .pinPreparing
}

private struct ShuffleRequest {
    let id = UUID()
    let source: BrowseSource
    let shelf: HomeShelf?
    let play: UUID
}

private struct ReturnPage {
    let source: BrowseSource
    var tracks: [Track]
    var serverPlays = [String: Int]()
    var picks: [Pick]
    var next: String?
    var queueExtent: QueueExtent?
    let shelf: String?
    var pinID: String
    let guide: DiscoverGuide?
    let releasePages: [GuideCursor]
    let owned: OwnedReleases?
    var reload = false
    var run: DetailSequence?
    var guides = [DiscoverGuide]()
    var progress: DiscoverProgress?
    var soundSeed: Track?
    var daily: DailyMix?
    var playlistOrder: [PlaylistSlot]?
    var playlistDocument: PlaylistDocument?
    var fromSmart = false
    var playlistsIncomplete = false
    var recentPlays: LibraryContents?
    var byEar: ByEarVisit?

    var anchor: String? {
        guard let shelf else { return nil }
        return shelf.hasPrefix("item:") ? shelf + ":" + pinID : shelf
    }
}

// Keep the parent sequence for Back and swipes. A scrolled list also needs
// its loaded rows and cursor so the anchor exists when the tab returns.
private struct LibraryVisit {
    let source: BrowseSource
    let parents: [ReturnPage]
    let draft: String
    let list: ReturnPage?
}

struct UnavailablePlaylistRow: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    let entry: MissingPlaylistTrack
    let position: Int
    let expired: () -> Void
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors

    var body: some View {
        let online = !session.offlineOnly && player.downloads?.online != false && player.listeningAlong == nil
        let sample = online ? entry.sample : nil
        HStack(spacing: television ? 24 : 8) {
            Text(String(position + 1)).font(.caption.monospacedDigit()).frame(minWidth: 25)
            VStack(alignment: .leading, spacing: 3) {
                if !entry.title.isEmpty { Text(entry.title).font(.headline).foregroundStyle(colors.text).lineLimit(2) }
                Text([entry.artist, entry.album, entry.waiting ? AlbumPlace.waiting.label : language[.playlistUnavailable]].filter { !$0.isEmpty }.joined(separator: " · "))
                    .font(.caption).fixedSize(horizontal: false, vertical: true)
            }.frame(maxWidth: .infinity, alignment: .leading)
            if let sample {
                MixSampleButton(session: session, player: player, sample: sample, expired: expired, onCard: true)
                    .frame(maxWidth: television ? 250 : 116)
            }
        }
        .foregroundStyle(colors.muted)
        .padding(.vertical, 6)
        .overlay(alignment: .bottom) { Rectangle().fill(colors.line).frame(height: 1) }
        #if os(tvOS)
        .focusable(sample == nil)
        #endif
    }
}

@MainActor
struct Library: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    #if os(iOS)
    @Environment(\.dynamicTypeSize) private var searchTextSize
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass
    #endif
    let account: ListeningAccount
    private var session: DroppedNeedle.LibrarySession { account.session }
    @Binding var theme: DeviceTheme
    let signOut: () -> Void
    @Environment(\.scenePhase) private var phase
    @ObservedObject private var player: LibraryPlayer
    @StateObject private var board = BoardState()
    @StateObject private var downloadedBoard = BoardState()
    @State private var fileSearch: BoardState?

    private func openFiles(_ term: String = "") {
        let state = BoardState()
        state.saved = true
        state.search(term, nil)
        fileSearch = state
    }
    @State private var savedHome: Bool?
    private var downloadedHome: Bool { home && (session.offlineOnly || savedHome == true) && player.downloads != nil }
    private var onBoard: Bool { tab == .collection && detail == nil }
    @ObservedObject private var model: HomeModel

    init(account: ListeningAccount, theme: Binding<DeviceTheme>, settings: Binding<Bool>,
         settingsTab: Binding<SettingsTab>, signOut: @escaping () -> Void) {
        self.account = account
        self._theme = theme
        self._settings = settings
        self._settingsTab = settingsTab
        self.signOut = signOut
        self.player = account.player
        self.model = account.model
    }
    @AppStorage("albumStars") private var showRatings = false
    @State private var albumState = AlbumDetails()
    @State private var ratingRevision = 0
    private var phoneArtist: Bool { !television && detail?.kind == .artist && source.artistSection == .songs }
    @State private var artistSongsRequest = 0
    private var album: AlbumDetails { albumState.owner == detail?.id ? albumState : AlbumDetails() }
    private var albumPin: Pin? { detail?.kind == .album ? detail : nil }
    // Search may retain its text when opening a result. The album itself loads independently.
    private var completeAlbum: Bool {
        !loading && !failed && next == nil && !tracks.isEmpty && !source.rules.active && source.account == nil
    }
    private var stars: Bool { albumPin != nil && showRatings || source.artistSection == .rated }
    @State private var access: LibraryAccess?
    @State private var membershipRevision = 0
    @State private var source = BrowseSource(.home)
    @State private var history = [ReturnPage]()
    @State private var visits = [Destination: LibraryVisit]()
    #if os(iOS)
    @State private var viewport = LibraryViewport()
    #endif
    @State private var portraitRevisions = [String: Int]()
    @State private var refocus = 0
    @State private var pageRetry: UUID?
    @State private var pageFailed: UUID?
    private var detailRequest: DetailSequence.Request? {
        guard let sequence, sequence.nearEnd else { return nil }
        return sequence.request
    }
    private var pendingDetail: DetailSequence.Request? {
        guard phase == .active, !expanded, !settings, let request = detailRequest,
              request.id != pageFailed, request.automatic || request.id == pageRetry else { return nil }
        return request
    }
    private var sequence: DetailSequence? { detail == nil ? nil : history.last?.run }
    @State private var restored: ReturnPage?
    @State private var restoredRevision = -1
    private var tab: Destination { source.destination }
    private var detail: Pin? { source.detail }
    @State private var historyOpen = false
    @State private var importPrompt: HistoryPrompt?
    private var mayOffer: Bool {
        discover && phase == .active && !model.importDismissed && model.canEdit && !settings && !historyOpen &&
            !expanded && !editing && !session.offlineOnly && player.downloads?.online != false
    }
    private struct HistoryVisit: Equatable {
        let owner: String?
        let revision: Int
    }

    @MainActor private func checkImportProgress() async {
        guard mayOffer else { return }
        let owner = model.storageKey
        do {
            repeat {
                let following = importPrompt != nil && importPrompt != .offer
                let next = try await session.discoverImportPrompt(following: following)
                guard !Task.isCancelled, owner == model.storageKey else { return }
                if importPrompt?.active == true && next == .progress(.current) { model.invalidateHistory() }
                importPrompt = next
                guard next?.active == true else { return }
                try await Task.sleep(nanoseconds: 30_000_000_000)
            } while !Task.isCancelled
        } catch DNError.signedOut {
            if !Task.isCancelled, owner == model.storageKey { forget() }
        } catch {
            if !Task.isCancelled, owner == model.storageKey { importPrompt = nil }
        }
    }
    @Binding private var settings: Bool
    @Binding private var settingsTab: SettingsTab
    @State private var settingsTopic: SettingsTopic?
    @State private var timerOpen = false
    @State private var gridTarget: LayoutTarget?
    @State private var savedQueues: SavedQueues?
    #if os(iOS)
    @State private var tabletRailCollapsed: Bool?
    #endif
    private enum QueueFilter { case all, downloaded }
    @State private var savedFilter: QueueFilter?
    @State private var quickQueue = false
    @State private var editing = false
    @State private var arrangingPins = false
    @State private var returnToPins = false
    #if os(tvOS)
    @Namespace private var pinTools
    #endif
    private enum HomeShortcut: Hashable { case edit, pins }
    @FocusState private var pinShortcut: HomeShortcut?

    private func closeHomeEditor() {
        returnToPins = television && arrangingPins
        arrangingPins = false
        editing = false
    }
    @State private var opened = Set<String>()
    @State private var pendingListen: RecentListen?
    @State private var listenRequest: UUID?

    @State private var listenAction = ListenAction.open

    private func lookupListen(_ event: RecentListen, _ action: ListenAction) {
        listenAction = action
        listenRequest = event.isAlbum || action == .options ? nil : player.requestPlay()
        pendingListen = event
    }

    @State private var pendingLink: PendingLink?
    @State private var tracks: [Track] = []
    @State private var smartPreview: (revision: Int, count: Int, tracks: [Track])?
    @State private var serverPlays = [String: Int]()
    @State private var daily: DailyMix?
    @State private var playlistOrder: [PlaylistSlot]?
    @State private var playlistDocument: PlaylistDocument?
    @State private var editingPlaylist = false
    #if os(iOS)
    @State private var playlistWrite: Task<Void, Never>?
    @State private var playlistProblem: String?
    #endif
    @State private var mixReceipts = [String: String]()
    @State private var recentPlays: LibraryContents?
    @State private var libraryPicks: [Pick] = []
    @State private var paging: HomeShelf?
    @State private var pageError: HomeShelf?
    @State private var loadedShelves = [HomeShelf]()
    @State private var loadedPeriods = [HomeShelf: ChartPeriod]()
    private var periods: [HomeShelf: ChartPeriod] {
        var result = [HomeShelf: ChartPeriod]()
        for shelf in requested where shelf.explore?.chart == true {
            if discover, let block = DiscoverBlock.allCases.first(where: { $0.preview == shelf }) {
                result[shelf] = model.discover.displays[block]?.period ?? .month
            } else { result[shelf] = model.displays[shelf.rawValue]?.period ?? .month }
        }
        return result
    }
    @FocusState private var homeLinkFocus: String?
    @FocusState private var focusedPager: HomeShelf?
    @State private var loadedHeadings = Set<HomeShelf>()
    private var headings: Set<HomeShelf> {
        if discover {
            return Set(model.discover.sections.compactMap { block in
                model.discover.displays[block]?.preview == false ? block.preview : nil
            })
        }
        return Set(requested.filter { $0.canDeferPreview && model.displays[$0.rawValue]?.preview == false })
    }
    private var shelfLoadID: [String] {
        let hidden = headings, ranges = periods
        return requested.map { shelf in
            let key = (hidden.contains(shelf) ? "-" : "+") + shelf.rawValue
            return key + (ranges[shelf]?.rawValue ?? "")
        } + [String(shelfRetry)]
    }
    @State private var extras = HomePicks()
    @State private var loadingShelves = false
    @State private var weeklyNotice: (build: WeeklyRefresh, label: InterfaceLabel)?
    @State private var shelfRetry = 0
    @State private var refreshShelves = [HomeShelf]()
    @State private var genreMinimum = 0
    private var picks: [Pick] {
        if home { return requested != loadedShelves ? [] : extras.picks }
        // Selection, playback and display use the same subset of the complete index.
        if genreMinimum > 0 && phoneLibraryPage == .genres {
            return libraryPicks.filter { ($0.genreTrackCount ?? 0) >= genreMinimum }
        }
        return libraryPicks
    }
    private var requested: [HomeShelf] {
        if home { return downloadedHome ? [] : model.layout.shelves }
        guard discover else { return [] }
        if loading && !reloadingBoard && model.discover.sections.contains(.anniversaries) { return [] }
        var shelves = model.discover.sections.compactMap { $0.preview }
        if (!loading || reloadingBoard) && model.discover.needsAnniversaries(libraryPicks) { shelves.append(.anniversaries) }
        return shelves
    }
    @State private var next: String?
    @State private var queueExtent: QueueExtent?
    @State private var owned: OwnedReleases?
    @State private var loading = true
    @State private var smartLimit = false
    @State private var failed = false
    @State private var themeRefresh = 0
    @State private var revision = 0
    @State private var observedPlayRevision = 0
    @State private var smartRead = 0
    @State private var boardRevision: Int?
    @State private var rebuildRequest: Int?
    @State private var rebuildAccepted = false
    @State private var refreshNotice: InterfaceLabel?
    private var reloadingBoard: Bool { boardRevision == revision }
    private var shelves: Bool {
        television && (source.artistCollections || detail == nil && [.home, .discover, .all, .collection, .added, .artists, .albums, .playlists].contains(tab))
    }
    private var discover: Bool { tab == .discover && detail == nil }
    private var home: Bool { source.isHome }
    private var more: QueueContinuation? { source.continuation(next, extent: queueExtent) }

    @State private var search = ""
    @State private var libraryOnly = false
    @State private var searchCategory: Destination?
    // Keep the submitted request and field draft in this listener’s session only.
    @State private var searchReturn: (source: BrowseSource, draft: String)?
    @State private var searchSongActions = false
    private var fromSearch: Bool { !television && !session.offlineOnly && (tab == .all || tab == searchCategory) }
    private var phoneSearch: Bool { fromSearch && source.searchable && source.section == nil }
    private var phonePlaylists: Bool { !television && tab == .playlists && !phoneSearch && detail == nil && source.section == nil }
    private var phonePlaylistDetail: Bool { !television && detail?.hasCoverEditor == true }
    #if os(iOS)
    @State private var searchDisplayOverrides = [String: ShelfDisplay]()
    @State private var playlistDisplay = PhonePlaylistDisplay()
    @State private var importingPlaylist = false
    @State private var creatingPlaylist = false
    @StateObject private var inlineCatalog = InlineCatalogModel()
    private var inlineCatalogEnabled: Bool {
        phoneSearch && !libraryOnly && detail == nil && !source.query.isEmpty &&
            !SongLink.present(source.query) && tab.supportsInlineCatalog
    }
    private var inlineCatalogKey: String {
        inlineCatalogEnabled ? tab.rawValue + ":" + source.query : ""
    }
    #endif
    @FocusState private var searchButtonFocused: Bool
    @State private var expanded = false
    #if os(iOS)
    @State private var collapseRequest = 0
    #endif

    private func collapsePlayer() {
        #if os(iOS)
        collapseRequest &+= 1
        #else
        playerPane(.mini)
        #endif
    }

    @State private var playerOrigin: PlayerOrigin?
    @FocusState private var playerShortcutFocused: Bool
    @State private var playerQueue = false

    private func playerPane(_ pane: PlayerPane) {
        expanded = pane != .mini
        if playerQueue && pane != .queue && queueFromArtwork {
            queueFromArtwork = false
            artwork = pane == .playing && player.current != nil
        }
        playerQueue = pane == .queue
    }
    @State private var artwork = false
    @State private var fullVisual: Visualizer?
    @State private var musicHistory = QuickHistory()
    @State private var queueFromArtwork = false
    @State private var lyrics = false
    @State private var inlineLyrics = false
    @AppStorage(Visualizer.preference) private var playerVisual = Visualizer.none
    @State private var requests = false
    @State private var downloadDraft: DownloadPolicy?
    @State private var editions = false
    @State private var albumTransfers: String?
    @State private var recap: Int?
    @State private var weeklySettings = false
    @State private var weekly: WeeklyTab?
    @State private var selectedPick: WeeklyAlbum?
    @State private var chartPeriod = ChartPeriod.month
    @State private var chartStart = ExploreSection.popular
    @State private var filtering = false
    @State private var quickFilters = false
    @State private var categorySearching = false
    private var phoneCategory: Bool { phoneLibraryPage != nil && phoneLibraryPage != .playlists }
    private var phoneTrackFilters: Bool {
        phoneLibraryPage != nil && source.filterable && source.account == nil
    }
    private var saveFilteredRules: (() -> Void)? {
        guard source.hasLibraryFilters || !source.query.isEmpty, let draft = source.devicePlaylist else { return nil }
        return { smartInitial = draft; smart = true }
    }
    private var addFilteredSongs: (() -> Void)? {
        // "Add all" requires a complete result without albums awaiting approval.
        guard (source.hasLibraryFilters || !source.query.isEmpty), !loading, !failed, !session.offlineOnly,
              next == nil, picks.isEmpty, !tracks.isEmpty else { return nil }
        return { playlistTool = .add(tracks) }
    }
    private var canSaveFilter: Bool {
        // A saved section can store local rules, a search term and artist scope, but not a DN rule group.
        model.filtersAvailable && model.filters.count < 64 && source.canSaveSection &&
            (source.rules.count > 0 || !source.query.isEmpty || (tab == .artists && source.artistScope != .albums))
    }
    @State private var dnDraft: AccountRules?
    @State private var filterArtistNames = [String: String]()
    private enum FilterSupport { case checking, available, unsupported, retry }
    @State private var dnFilters = FilterSupport.checking
    @State private var serverPlaysAvailable: Bool?
    @State private var smartTarget: Pin?
    @State private var playlistsIncomplete = false
    @State private var smart = false
    @State private var managingSections = false
    @State private var sectionDraft: FilteredSection?
    @State private var smartInitial: SmartRules?
    @State private var builder: MixSource?
    @State private var byEar: ByEarVisit?
    @State private var soundSeed: Track?
    @State private var choices: String?
    @State private var groupFirst: String?
    @State private var taste = false
    @State private var playlistDiscovery = false
    @State private var playlistChoices: [PlaylistSeed]?
    @State private var lastSeed: String?
    @State private var exploring = false
    @State private var guides = [DiscoverGuide]()
    @State private var progress: DiscoverProgress?
    @State private var allDiscoverLinks = false
    @State private var guide: DiscoverGuide?
    @State private var releasePages = [GuideCursor]()
    @State private var initialArtist: CatalogArtist?
    @State private var pinnedCatalogAlbum: Pin?
    @State private var pendingSong: String?
    @State private var lookup: String?
    @State private var catalog = false
    @State private var playlistTool: PlaylistTool?
    @State private var collections: CollectionSelection?
    @State private var selection: TrackSelection?
    private struct LoadedTracks {
        let songs: [Track]
        let queue: UUID?
    }
    @State private var batch: LoadedTracks?
    @State private var queueChanged = false
    @State private var showQueueSuggestions = false
    @State private var radioTrack: Track?
    @State private var ratingTrack: Track?
    @State private var actions: Track?
    #if os(iOS)
    // The action bar and individual cells subscribe to this object. Dragging
    // across rows needn't rebuild the entire player and browse hierarchy.
    @State private var phoneSelection = PhoneSelection()
    @State private var playerActions: Track?
    @State private var playerFeedbackRevision = 0
    #endif
    @State private var pinPlayback: PinPlayback?
    // Home stays mounted behind discovery pages. Pending pin playback belongs
    // to the visible board, even when navigation doesn't change the source.
    private var pinsActive: Bool { home && boardVisible }
    private var boardVisible: Bool {
        !downloadedHome && !session.offlineOnly && phase == .active &&
            !settings && !editing && !expanded && !historyOpen && !requests && !quickQueue &&
            guide == nil && !exploring && !catalog && !playlistDiscovery && byEar == nil &&
            weekly == nil && !weeklySettings && choices == nil && !taste && recap == nil
    }
    @State private var shuffling: ShuffleRequest?
    @State private var shuffleError: ShuffleRequest?

    var body: some View {
        libraryContent
            .task(id: phase) { await observeLibrary() }
            #if os(iOS)
            .onChange(of: player.preferences.interfaceAppearance.tabs) { _ in visits.removeAll() }
            .withLayoutFilterForm(model)
            .modifier(PhoneInterfaceScope(prefs: player.preferences))
            #endif
            .onChange(of: shuffling == nil ? player.historyRevision : nil) { revision in
                guard let revision, revision != observedPlayRevision else { return }
                observedPlayRevision = revision
                for i in history.indices where history[i].source.usesPlayHistory || history[i].source.isSmartPlaylist { history[i].reload = true }
                // Reload results from the first cursor. Already queued tracks retain their own snapshot.
                if source.usesPlayHistory && !session.offlineOnly { refresh(reset: true) }
            }
            .task(id: pendingDetail?.id) { if let request = pendingDetail { await extend(request) } }
            .task(id: revision) {
                account.albumTurn.discard(before: revision)
                if revision != restoredRevision { await load() }
            }
            .task(id: pendingBuild) { if let id = pendingBuild { await finishBuild(id) } }
            .task(id: shelfLoadID) { await loadShelves() }
            .task(id: homeBuild) { if let homeBuild { await finishShelves(homeBuild) } }
            .task(id: homeDiscoverBuild) { if let homeDiscoverBuild { await finishShelves(homeDiscoverBuild) } }
            .task(id: paging) { await pageShelf() }
            .task(id: shuffling?.id) { await shuffleShelf() }
            .task(id: pinPlayback?.play) { await playPin() }
            #if os(iOS)
            .task(id: inlineCatalogKey) {
                if inlineCatalogEnabled {
                    await inlineCatalog.load(session: session, query: source.query, tab: tab, expired: forget)
                } else {
                    inlineCatalog.clear()
                }
            }
            #endif
            .onChange(of: pinsActive) { active in if !active { pinPlayback = nil } }
    }

    #if os(iOS)
    private var phoneRoute: String {
        if settings { return "settings" }
        if gridTarget != nil { return "editor" }
        if playerQueue || quickQueue { return "queue" }
        if expanded { return "player" }
        if requests { return "requests" }
        if fileSearch != nil { return "downloads" }
        if catalog { return "catalog" }
        if smart { return "smart" }
        if playlistTool != nil { return "playlist-tools" }
        if builder != nil { return "builder" }
        if editing { return "layout" }
        return tab.rawValue + "/" + (detail?.id ?? "")
    }
    #endif

    #if os(iOS)
    private var dockSwipeTabs: [PhoneNavigation.Item] {
        PhoneNavigation.swipeTabs(for: player.preferences.interfaceAppearance,
                                  offline: session.offlineOnly || savedHome == true,
                                  downloads: player.downloads != nil)
    }

    private var activeDockID: String? {
        if requests { return "requests" }
        if fromSearch { return "search" }
        guard detail == nil, source.section == nil, !source.returnHome else { return nil }
        return dockSwipeTabs.first(where: { $0.route == tab })?.id
    }

    private func dockSwipePage(split: Bool) -> SwipePage? {
        guard !expanded, !playlistDiscovery, byEar == nil, !exploring, guide == nil, !catalog,
              recap == nil, detail == nil, sequence == nil, !quickQueue, !source.isQueue,
              actions == nil, !split, !quickFilters, fileSearch == nil,
              !editing, !editingPlaylist, !phoneSelection.isSelecting,
              source.section == nil, !source.returnHome,
              (!onBoard || (board.block == nil && board.selected == nil && board.deviceQuery == nil)),
              let currentID = activeDockID,
              let index = dockSwipeTabs.firstIndex(where: { $0.id == currentID }) else { return nil }
        let previous = index > 0
        let next = index + 1 < dockSwipeTabs.count
        guard previous || next else { return nil }
        return SwipePage(id: "dock:" + currentID, label: currentID, previous: previous, next: next)
    }

    private func dockTarget(step: Int) -> PhoneNavigation.Item? {
        guard let currentID = activeDockID,
              let index = dockSwipeTabs.firstIndex(where: { $0.id == currentID }) else { return nil }
        let targetIndex = index + step
        guard dockSwipeTabs.indices.contains(targetIndex) else { return nil }
        return dockSwipeTabs[targetIndex]
    }

    private func selectDockItem(_ item: PhoneNavigation.Item) {
        if let route = item.route { selectRoot(route) }
        else if item.id == "settings" { settings = true }
        else { openRequestsTab() }
    }

    private var settingsDirectoryPreview: some View {
        PhoneSettingsDirectory(session: session, player: player, query: .constant(""), offline: player.preferences.offlineOnly || session.offlineOnly,
            matches: SettingsTopic.matching("", downloads: player.downloads != nil,
                online: !player.preferences.offlineOnly, cache: session.viewedMedia != nil,
                listener: player.preferences.hasListener, history: player.offlineHistory != nil),
            back: {}, navigate: { _ in }, layoutEditor: model.canEdit ? { _ in } : nil,
            downloadOptions: downloadSettingsAction, signOut: {}, open: { _ in })
            .padding(screenInset)
    }

    @ViewBuilder private var libraryBoardPreview: some View {
        let layout = model.library
        let sections = model.filters.onBoard(false)
        let directory = layout.directory && sections.isEmpty
        let keys = sections.sectionKeys(layout.visible.map(\.rawValue), home: false)
        ForEach(keys.prefix(directory ? layout.toolsIndex : 7), id: \.self) { key in
            if let block = LibraryBlock(rawValue: key) {
                if directory {
                    DirectoryLink(label: layout.label(block, language), icon: block.directoryGlyph, category: block.category) {}
                } else {
                    LibrarySectionLabel(title: layout.label(block, language), block: block)
                }
            } else if let section = sections.first(where: { $0.key == key }) {
                DirectoryLink(label: section.name, icon: "sliders_horizontal") {}
            }
        }
    }

    @ViewBuilder private var homePreviewRows: some View {
        let pins = Array(model.layout.pins.prefix(7))
        let sample = picks.isEmpty ? tracks.prefix(7).map(\.pin) : picks.prefix(7).map(\.pin)
        let rows = Array((pins + sample).prefix(7))
        if !pins.isEmpty { Text(language[.homePinned]).font(.headline) }
        ForEach(rows.indices, id: \.self) { i in
            let pin = rows[i]
            HStack {
                AppGlyph(name: i < pins.count ? "pin" : (pin.kind == .artist ? "user_round" : "disc_3"))
                    .frame(width: 26, height: 26).foregroundStyle(uiColors.muted)
                VStack(alignment: .leading) {
                    Text(pin.title).font(.headline)
                    Text(pin.detail).foregroundStyle(uiColors.muted).font(.subheadline)
                }.lineLimit(1)
            }
        }
    }

    // A drag preview must not launch a second library query, consume a queue
    // continuation, begin a waveform decode or change the listener's settings.
    @ViewBuilder private func swipePreview(_ origin: SwipeOrigin, step: Int) -> some View {
        switch origin {
        case .browsing:
            settingsDirectoryPreview
        case .section:
            if let target = dockTarget(step: step) {
                if target.id == "settings" {
                    settingsDirectoryPreview
                } else {
                    VStack(alignment: .leading, spacing: 12) {
                        if target.id == "home" {
                            PhoneHeader(offline: session.offlineOnly || savedHome == true, settings: {})
                            if !downloadedHome { yearBanner }
                        } else {
                            Text(language[target.label])
                                .font(.title2.bold()).foregroundStyle(uiColors.heading)
                        }
                        if target.id == "library" {
                            libraryBoardPreview
                        } else if target.id == "requests" {
                            Divider()
                        } else if target.id == "home" && !downloadedHome {
                            homePreviewRows
                        }
                        Spacer(minLength: 0)
                        phoneDock(split: false, previewTab: target.route, previewRequests: target.id == "requests")
                            .padding(.horizontal, player.preferences.interfaceAppearance.floating ? 0 : -screenInset)
                    }.padding([.top, .horizontal], screenInset).foregroundStyle(uiColors.text)
                }
            }
        case .player(.mini), .player(.queue):
            if let track = player.current {
                PhonePlayerPreview(player: player, session: session, song: track)
            }
        case .player(.playing) where step > 0:
            VStack(spacing: 10) {
                QueueView(player: player, prefs: player.preferences, session: session, expired: {},
                          canSave: savedQueues != nil, showSaved: {}, savePlaylist: { _ in }, back: {}, fromPlayer: true, more: { _ in })
            }.padding(screenInset)
        case .player(.playing), .settings:
            VStack(alignment: .leading, spacing: 12) {
                if home && !requests && fileSearch == nil {
                    PhoneHeader(offline: session.offlineOnly || savedHome == true, settings: {})
                    if !downloadedHome { yearBanner }
                } else {
                    Text(requests ? language[.requests] : detail?.title ?? navigationLabel(tab))
                        .font(.title2.bold()).foregroundStyle(uiColors.heading)
                }
                if requests || fileSearch != nil {
                    Divider()
                } else if onBoard {
                    libraryBoardPreview
                } else {
                    homePreviewRows
                }
                Spacer(minLength: 0)
                phoneDock(split: false)
                    .padding(.horizontal, player.preferences.interfaceAppearance.floating ? 0 : -screenInset)
            }.padding([.top, .horizontal], screenInset).foregroundStyle(uiColors.text)
        case .page:
            EmptyView()
        }
    }
    #endif

    private var screenInset: CGFloat { television ? 20 : 14 }

    private var libraryScreen: some View {
        GeometryReader { geometry in
            let automaticLayout = windowTarget(geometry.size)
            let activeLayout = player.preferences.layoutOverride ?? automaticLayout
            #if os(iOS)
            let metrics = AdaptiveLayoutMetrics(horizontalSizeClass: horizontalSizeClass, size: geometry.size, television: television)
            let split = !shelves && player.current != nil &&
                (metrics.isTabletLayout ? metrics.showsSplitPlayer : (geometry.size.width >= 850 && geometry.size.height >= 650))
            #else
            let metrics = AdaptiveLayoutMetrics(regularWidth: false, width: Double(geometry.size.width),
                                                height: Double(geometry.size.height), television: television)
            let split = !shelves && player.current != nil && geometry.size.width >= 850 && geometry.size.height >= 650
            #endif
            VStack(spacing: theme.style.map { CGFloat($0.spacing) * (television ? 1.5 : 1) } ?? (television ? 24 : 10)) {
                libraryRoutes(automaticLayout: automaticLayout, split: split, metrics: metrics)
            }.padding(immersivePlayer(activeLayout) ? 0 : screenInset)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .alert("Song link", isPresented: Binding(get: { pendingSong != nil },
                set: { if !$0 { pendingSong = nil } }), presenting: pendingSong) { link in
                if !link.isEmpty && !session.offlineOnly {
                    Button("Look up") { lookup = link; catalog = true }
                    Button("Cancel", role: .cancel) {}
                } else { Button("Close", role: .cancel) {} }
            } message: { link in
                if link.isEmpty { Text("Unsupported song link. Search by title and artist instead.") }
                else if session.offlineOnly { Text("Go online to look up song links.") }
                else { Text("DN may contact the music provider to identify this song.\n\n" + link) }
            }
            #if os(iOS)
            .phoneRouteMotion(phoneRoute, skipFadeFrom: "player")
            .modifier(PhoneSlideLayers(route: phoneRoute, preview: swipePreview))
            .edgeBackSwipe(action: phoneEdgeBackAction)
            #endif
            .modifier(AlbumAppearance(player: player, prefs: player.preferences, target: activeLayout,
                                      expanded: expanded && !playerQueue && !settings && gridTarget == nil,
                                      queue: !settings && (playerQueue || !expanded && (quickQueue || source.isQueue))))
            .onChange(of: player.current == nil) { empty in
                if empty { fullVisual = nil }
            }
            .onChange(of: expanded) { open in
                guard !open else { return }
                playerQueue = false
                queueFromArtwork = false
                musicHistory = QuickHistory()
                inlineLyrics = false
            }
        }
    }

    #if os(tvOS)
    private var handlesRemoteBack: Bool {
        !historyOpen && sectionDraft == nil && !managingSections
        && pendingListen == nil && pendingLink == nil && gridTarget == nil && selection == nil
        && collections == nil && !editions && albumTransfers == nil && !smart && builder == nil && !filtering && dnDraft == nil && !requests
        && recap == nil && !weeklySettings && weekly == nil && choices == nil && !taste && (byEar == nil || expanded)
        && (expanded || (!exploring && guide == nil && !catalog)) && playlistTool == nil
        && (playlistDiscovery || quickQueue || savedFilter != nil || timerOpen || settings || showQueueSuggestions
            || radioTrack != nil || ratingTrack != nil || actions != nil || lyrics || expanded
            || editing || detail != nil || tab != .home)
    }
    #endif

    private var libraryNavigation: some View {
        #if os(tvOS)
        let exitAction: (() -> Void)? = handlesRemoteBack ? { back() } : nil
        return libraryScreen
            .onPlayPauseCommand { player.playPausePressed() }
            .onExitCommand(perform: exitAction)
        #else
        return libraryScreen
            .sheet(item: $smartTarget) { pin in
                smartEditor(pin) { smartTarget = nil }.editorSheet()
            }
            .sheet(isPresented: $creatingPlaylist) {
                PhoneCreatePlaylist(session: session, model: model, player: player, expired: forget) {
                    creatingPlaylist = false
                    if phonePlaylists {
                        playlistDisplay.shelf = nil
                        playlistDisplay.searching = false
                        search = ""
                        source = BrowseSource(.playlists, returnHome: source.returnHome)
                    }
                    playlistEdited(true)
                }
            }
            .sheet(isPresented: Binding(get: { savedFilter != nil && savedQueues != nil },
                                        set: { if !$0 { savedFilter = nil } })) {
                if let savedFilter, let savedQueues {
                    savedQueueSheet(savedFilter, store: savedQueues)
                        .padding(16)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .background(uiColors.surface.ignoresSafeArea())
                        .presentationDetents([.medium, .large])
                        .presentationDragIndicator(.visible)
                }
            }
        #endif
    }

    private var libraryLookups: some View {
        libraryNavigation
        .modifier(LinkLookup(session: session, pending: $pendingLink, expired: forget, open: openLinked))
        .modifier(ListenLookup(session: session, player: player, pending: $pendingListen, request: listenRequest,
                               action: listenAction, options: { shuffling = nil; actions = $0 }, expired: forget,
                               openAlbum: { pin, event in
            go(tab, pin, shelf: "rows:" + HomeShelf.played.title,
               neighbors: recentPlays?.albumNeighbors ?? [], returnKey: event.albumKey)
        }))
    }

    private func offerTracks(_ songs: [Track]) {
        shuffling = nil
        batch = LoadedTracks(songs: songs, queue: television ? player.manualQueueID : nil)
    }

    private var libraryDialogs: some View {
        let presented = Binding<Bool>(get: { batch != nil }, set: { if !$0 { batch = nil } })
        let count = batch?.songs.count ?? 0
        return libraryLookups.modalDialog(count == 1 ? "1 loaded track" : "\(count) loaded tracks", isPresented: presented, presenting: batch) { selectionMenu in
            let songs = selectionMenu.songs
            #if os(iOS)
            Button("Select tracks") { phoneSelection.activate(songs, local: tab == .downloads && detail == nil) }
            #else
            Button("Select tracks") { selection = TrackSelection(songs) }
            #endif
            #if os(tvOS)
            if let origin = selectionMenu.queue {
                televisionPlacements(language) { placement in
                    queueChanged = !player.enqueueQuick(origin: origin, tracks: songs, placement: placement)
                }
            }
            #else
            Button("Play next") { player.enqueue(songs, placement: .next, session: session) }
            Button("Add to Up Next") { player.enqueue(songs, placement: .upNext, session: session) }
            Button("Add to queue") { player.enqueue(songs, placement: .end, session: session) }
            #endif
            if !session.offlineOnly { Button("Add to playlist") { playlistTool = .add(songs) } }
            Button("Cancel", role: .cancel) {}
        }
        #if os(tvOS)
        .alert(language[.queueUnavailable], isPresented: $queueChanged) {
            Button(language[.close], role: .cancel) {}
        }
        #endif
    }

    private var artworkScope: PortraitScope {
        PortraitScope(owner: model.storageKey, revisions: portraitRevisions, sharedCoverRevision: revision, changed: { key in
            portraitRevisions[key, default: 0] += 1
        }, thumbnails: player.albumCovers)
    }

    private struct PinCoverRefresh: Equatable {
        let owner: String
        let revision: Int
        let request: PinnedCovers
    }

    private var pinCoverRefresh: PinCoverRefresh? {
        guard home, !downloadedHome, !session.offlineOnly, phase == .active,
              player.downloads?.online != false, let owner = model.storageKey,
              let request = PinnedCovers(model.layout, headings: headings) else { return nil }
        return PinCoverRefresh(owner: owner, revision: revision, request: request)
    }

    private var libraryContent: some View {
        libraryDialogs
        .fullScreenCover(item: $pinnedCatalogAlbum) { pin in
            if let item = pin.catalogAlbum {
                AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: forget,
                              open: { _ in }, item: item, close: { pinnedCatalogAlbum = nil })
                    .padding(television ? 64 : 0)
            }
        }
        .environment(\.catalogHome, model)
        .environment(\.portraitScope, artworkScope)
        #if os(iOS)
        .environment(\.openSetting, { topic in
            playerActions = nil
            actions = nil
            settingsTab = .audio
            settingsTopic = topic
            settings = true
        })
        #endif
        .task(id: pinCoverRefresh) {
            guard let refresh = pinCoverRefresh else { return }
            do {
                let baseline = model.layout
                let covers = try await refresh.request.load(session)
                guard !Task.isCancelled, model.storageKey == refresh.owner else { return }
                if !editing { model.refreshPlaylistTitles(covers, requested: baseline) }
                model.rememberArt(covers.filter { model.layout.contains($0.pin) })
            } catch DNError.signedOut {
                if !Task.isCancelled, model.storageKey == refresh.owner { forget() }
            } catch { /* Leave the last good artwork in place. */ }
        }
        .onChange(of: discover) { if !$0 { importPrompt = nil } }
        .onChange(of: model.storageKey) { _ in importPrompt = nil }
        .task(id: mayOffer ? HistoryVisit(owner: model.storageKey, revision: revision) : nil) {
            await checkImportProgress()
        }
        .task(id: home && !downloadedHome && phase == .active && model.storageKey != nil && !historyOpen) {
            guard home, !downloadedHome, !historyOpen, phase == .active, model.storageKey != nil else { return }
            do { try await model.checkYear(session) }
            catch DNError.signedOut { if !Task.isCancelled { forget() } }
            catch { /* Optional. Home remains usable offline. */ }
        }
        .background { AccountThemeRefresh(prefs: player.preferences, session: session, refresh: themeRefresh, expired: forget) }
        .onReceive(player.preferences.$theme.removeDuplicates()) { value in
            if theme != value { theme = value }
        }
        // Presenting a full-screen cover can hide Library without ending the session.
        // Only forget() tears down playback, downloads and listen reporting.
        .onDisappear { player.checkpoint() }
        .background {
            if let store = player.downloads {
                DownloadRefresh(store: store, lists: model.layout.smart, filters: model.filters,
                                active: phase == .active && model.storageKey != nil && downloadDraft == nil)
                    .onReceive(store.$appliedFeedback.dropFirst()) { _ in feedbackChanged() }
                    .task(id: phase) {
                        guard phase == .active else { return }
                        while !Task.isCancelled {
                            store.syncFeedback()
                            do { try await Task.sleep(nanoseconds: 15_000_000_000) } catch { return }
                        }
                    }
                    .onReceive(store.$expired) { expired in if expired { forget() } }
            }
        }
        .background {
            if let detail, detail.kind == .album || source.artistSection == .rated {
                AlbumLoader(session: session, pin: detail, tracks: tracks, complete: !loading && !failed && next == nil,
                            stars: stars, refresh: ratingRevision, state: $albumState, expired: forget).id(detail.id)
            }
        }
    }

    private var pendingBuild: Int? {
        guard discover, phase == .active, !loading, !failed, !settings, !expanded, !editing, !historyOpen,
              !session.offlineOnly, progress?.refreshing == true, refreshNotice == nil else { return nil }
        return revision
    }

    private var discoverNotice: String? {
        refreshNotice.map { language[$0] } ?? progress?.notice(model.discover, empty: picks.isEmpty && guides.isEmpty, language: language)
    }

    private func finishBuild(_ id: Int) async {
        guard let progress, pendingBuild == id else { return }
        do {
            let result = try await progress.settled(session, includeDeck: model.discover.sections.contains(.deck),
                                                    includeLounge: model.discover.sections.contains(.lounge))
            guard !Task.isCancelled, pendingBuild == id else { return }
            guard let result else {
                refreshNotice = .discoverStillUpdating
                return
            }
            libraryPicks = result.picks
            guides = result.guides
            soundSeed = result.soundSeed
            self.progress = result.progress
            model.refreshDailyMixes(result.picks)
            model.rememberArt(result.picks)
        } catch DNError.signedOut { if !Task.isCancelled && pendingBuild == id { forget() } }
        catch {
            if !Task.isCancelled && pendingBuild == id { refreshNotice = .discoverUpdateFailed }
        }
    }

    private var shelfUpdates: Bool {
        home && !downloadedHome && !session.offlineOnly && phase == .active &&
            !settings && !editing && !expanded && !historyOpen && !loadingShelves && !loading &&
            requested == loadedShelves && headings == loadedHeadings && periods == loadedPeriods
    }

    private var homeBuild: ShelfBuild? { shelfUpdates ? extras.homeBuild : nil }
    private var homeDiscoverBuild: ShelfBuild? { shelfUpdates ? extras.discoverBuild : nil }

    // Home and Discover finish independently. Keep newly paged songs in the other shelves.
    private func finishShelves(_ build: ShelfBuild) async {
        let generation = shelfRetry
        do {
            let result = try await build.settled(session)
            guard !Task.isCancelled, generation == shelfRetry, homeBuild == build || homeDiscoverBuild == build else { return }
            extras = extras.replacing(result, keepUnavailable: true)
            model.refreshDailyMixes(result.picks)
            model.rememberArt(result.picks)
        } catch DNError.signedOut { if !Task.isCancelled && generation == shelfRetry { forget() } }
        catch { /* Cancellation leaves the existing board intact. */ }
    }

    private func loadShelves() async {
        paging = nil
        pageError = nil
        guard !requested.isEmpty else { loadingShelves = false; refreshShelves = []; return }
        let subset = requested == loadedShelves && headings == loadedHeadings && periods == loadedPeriods ? requested.filter { refreshShelves.contains($0) } : []
        if subset.isEmpty && restoredRevision == revision && requested == loadedShelves && headings == loadedHeadings && periods == loadedPeriods && extras.unavailable.isEmpty {
            loadingShelves = false
            return
        }
        loadingShelves = true
        defer {
            if !Task.isCancelled { loadingShelves = false; refreshShelves = [] }
        }
        do {
            let owner = model.storageKey
            let baseline = model.layout
            let value = try await session.homeBoard(subset.isEmpty ? requested : subset, layout: baseline, headings: headings, periods: periods)
            guard !Task.isCancelled, model.storageKey == owner else { return }
            if !editing { model.refreshPlaylistTitles(value.picks, requested: baseline) }
            extras = subset.isEmpty ? value : extras.replacing(value, keepUnavailable: true)
            model.refreshDailyMixes(value.picks)
            model.rememberArt(value.picks)
            loadedPeriods = periods
            loadedHeadings = headings
            loadedShelves = requested
        } catch DNError.signedOut { if !Task.isCancelled { forget() } }
        catch { /* An interrupted load leaves the visible rows intact. */ }
    }

    private func pageShelf() async {
        guard let shelf = paging else { return }
        defer { if !Task.isCancelled { paging = nil } }
        guard let next = extras.continuation(shelf) else { return }
        let generation = shelfRetry
        do {
            let visible = extras.songs(shelf)
            let page = try await next.loadShelfPage(session, visible: visible)
            try Task.checkCancellation()
            if home && generation == shelfRetry && extras.continuation(shelf) == next {
                extras = extras.appending(shelf, expected: next, page: page)
                // Leave focus alone if the listener has moved on while the request was in flight.
                if television && focusedPager == shelf && opened.contains(shelf.rawValue),
                   let target = extras.focusAfterPaging(shelf, previousCount: visible.count) {
                    restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks, next: self.next, queueExtent: queueExtent,
                                          shelf: "rows:" + shelf.title, pinID: target, guide: nil,
                                          releasePages: [], owned: nil)
                }
            }
        } catch DNError.signedOut { if !Task.isCancelled { forget() } }
        catch { if !Task.isCancelled { pageError = shelf } }
    }

    private func shuffleShelf() async {
        guard let request = shuffling else { return }
        do {
            let (selection, next) = try await request.source.shuffled(session)
            guard !Task.isCancelled, shuffling?.id == request.id else { return }
            if player.acceptPlay(request.play) {
                player.playShuffled(selection, session: session, next: next, server: true)
            }
        } catch {
            guard !Task.isCancelled, shuffling?.id == request.id else { return }
            if case DNError.signedOut = error { forget() }
            else { shuffleError = request }
        }
        shuffling = nil
    }

    // Keep the selected screen out of the generic type of every preceding
    // route. Nesting all five ViewBuilder chains exhausted the iPhone main
    // thread stack on a cold render. Defer construction until SwiftUI asks
    // for the selected page, after the routing frames have unwound.
    @inline(never)
    private func routePage<Content: View>(@ViewBuilder _ content: @escaping @MainActor () -> Content) -> AnyView {
        AnyView(LibraryContent(make: content))
    }

    private func libraryRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
        if let style = fullVisual, player.current != nil {
            return routePage {
                FullVisual(player: player, session: session, style: style, change: { fullVisual = $0 }, close: { fullVisual = nil })
                    .background { PlayerScreen(player: player) }
            }
        }
        if let choices = $collections.whilePresented() {
            return routePage {
                CollectionPicker(session: session, player: player, layout: model.layout, draft: choices, expired: forget, add: {
                    smart = false
                    smartInitial = nil
                    collections = nil
                    playlistTool = .add($0)
                }) { collections = nil }
            }
        } else if let draft = $selection.whilePresented() {
            return routePage {
                TrackPicker(session: session, player: player, draft: draft, add: {
                    selection = nil
                    playlistTool = .add($0)
                }, close: { selection = nil })
            }
        } else if managingSections || sectionDraft != nil {
            return routePage {
                FilterManager(model: model, initial: sectionDraft) { sectionDraft = nil; managingSections = false }
            }
        } else if editing && onBoard {
            return routePage {
                LibraryEditor(model: model, language: language) { _ in editing = false }
            }
        } else if editing && discover {
            return routePage {
                DiscoverEditor(model: model, language: language) { saved in
                    editing = false
                    if saved {
                        if model.discover.sections.contains(.deck), !guides.contains(where: { $0.block == .deck }) {
                            refresh(reset: true)
                        }
                        opened = opened.filter { !$0.hasPrefix("discover.") }
                        restored = nil
                    }
                }
            }
        } else if editing {
            return routePage {
                HomeEditor(model: model, language: language, pinsOnly: arrangingPins, transfer: { code, review in
                    HomeLayoutTransfer(code: code, review: review)
                }) { saved in
                    let onlyPins = arrangingPins
                    closeHomeEditor()
                    if saved && !onlyPins {
                        opened = []
                        refresh(reset: true)
                    }
                }
            }
        } else if let downloadDraft, let store = player.downloads {
            return routePage {
                DownloadOptions(store: store, draft: downloadDraft, lists: model.layout.smart, filters: model.filters, session: session) { self.downloadDraft = nil }
            }
        } else if let dnDraft {
            return routePage {
                AccountEditor(session: session, rules: dnDraft, name: "", names: filterArtistNames, expired: forget, close: { self.dnDraft = nil },
                              update: { next, _ in self.dnDraft = next }, save: {
                    self.dnDraft = nil
                    filterArtists(source.artistScope, rules: SmartRules(), group: dnDraft)
                }, destination: tab, pickedArtist: { filterArtistNames[$0.key] = $0.title })
            }
        } else if filtering {
            return routePage {
                TrackFilters(rules: source.rules, favorites: tab == .favorites, advanced: true, cancel: { filtering = false }) { applied in
                    filtering = false
                    filterArtists(source.artistScope, rules: applied, clearOrder: true)
                }
            }
        } else if let albumTransfers {
            return routePage {
                ServerDownloadList(session: session, player: player, expired: forget, group: albumTransfers) {
                    self.albumTransfers = nil
                }
            }
        } else if editions, let detail, detail.kind == .album {
            return routePage {
                AlbumVersions(session: session, player: player, library: tracks, libraryComplete: completeAlbum,
                              pin: detail, profile: album.profile, expired: forget, open: {
                    editions = false
                    go(tab, $0, replaceCopy: true)
                }) { editions = false }
            }
        } else {
            return discoveryRoutes(automaticLayout: automaticLayout, split: split, metrics: metrics)
        }
    }

    #if os(iOS)
    private func isTabletRailCollapsed(metrics: AdaptiveLayoutMetrics) -> Bool {
        tabletRailCollapsed ?? !metrics.prefersExpandedSidebar
    }

    private func tabletRailCollapsedBinding(metrics: AdaptiveLayoutMetrics) -> Binding<Bool> {
        Binding(
            get: { isTabletRailCollapsed(metrics: metrics) },
            set: { tabletRailCollapsed = $0 }
        )
    }

    private func artistSelection(_ source: String, leave: @escaping () -> Void) -> ArtistSelectionScope {
        ArtistSelectionScope(session: session, player: player, layout: model.layout, source: source,
                             expired: forget, add: { songs in
            leave()
            playlistTool = .add(songs)
        }, selection: phoneSelection)
    }
    #endif

    @ViewBuilder private func exploreDock(tablet: Bool) -> some View {
        #if os(iOS)
        phoneDock(split: false, tablet: tablet)
        #else
        EmptyView()
        #endif
    }

    private func byEarPage(_ visit: ByEarVisit, tablet: Bool = false) -> AnyView {
        routePage {
            ByEar(session: session, player: player, visit: visit, expired: forget, play: { tracks, index in
                player.play(tracks, at: index, session: session)
                if television { visit.returnControl = .play }
                expanded = true
            }, station: { go(tab, $0) }, close: { byEar = nil }, dock: exploreDock(tablet: tablet), inset: screenInset,
                  interactive: television || (!expanded && !quickQueue && actions == nil))
        }
    }

    private func explorePage(tablet: Bool = false) -> AnyView {
        return routePage {
            Explore(session: session, player: player, guide: guide, cursors: $releasePages, model: model, started: {
                expanded = true
            }, expired: forget, open: { pin in
                if guide?.genre != nil && detail?.id == pin.id { leaveExplore() }
                else { exploring = false; go(tab, pin) }
            }, play: { tracks, index in
                player.play(tracks, at: index, session: session)
                expanded = true
            }, add: { songs in
                leaveExplore()
                playlistTool = .add(songs)
            }, trackActions: { track in
                leaveExplore()
                shuffling = nil
                actions = track
            }, recommendationsChanged: {
                leaveExplore()
                restored = nil
                refresh()
            }, close: {
                playlistDiscovery = guide?.block == .playlist
                leaveExplore()
            }, section: chartStart, period: chartPeriod, dock: exploreDock(tablet: tablet),
               inset: screenInset, interactive: !expanded && !quickQueue && actions == nil)
            #if os(iOS)
            .modifier(artistSelection("explore", leave: leaveExplore))
            #endif
        }
    }

    private func closePlaylistDiscovery() {
        playlistDiscovery = false
        playlistChoices = nil
    }

    private func playlistDiscoveryPage(tablet: Bool = false) -> AnyView {
        routePage {
            PlaylistDiscovery(session: session, last: lastSeed, choices: $playlistChoices, expired: forget, select: { id, result in
                lastSeed = id
                playlistDiscovery = false
                guide = result
            }, close: closePlaylistDiscovery)
            #if os(iOS)
            .modifier(ArtistBrowseDock(controls: exploreDock(tablet: tablet), inset: screenInset))
            #endif
        }
    }

    private func catalogPage(tablet: Bool = false) -> AnyView {
        routePage {
            CatalogSearch(session: session, player: player, query: lookup ?? source.query, initial: initialArtist, expired: forget,
                          open: { leaveCatalog(); go(tab, $0) }, play: { tracks, index in
                player.play(tracks, at: index, session: session)
                expanded = true
            }, addRecording: { leaveCatalog(); playlistTool = .recording($0) }, close: leaveCatalog)
            #if os(iOS)
            .modifier(ArtistBrowseDock(controls: exploreDock(tablet: tablet), inset: screenInset))
            .modifier(artistSelection("catalog", leave: leaveCatalog))
            #endif
        }
    }

    @ViewBuilder private var televisionBrowser: some View {
        if exploring || guide != nil { explorePage() }
        else { catalogPage() }
    }

    private func discoveryRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
        if television && playlistDiscovery {
            return playlistDiscoveryPage()
        } else if television && (exploring || guide != nil || catalog) {
            // Retain the loaded guide and its nested artist chart beneath Now Playing.
            return routePage {
                ZStack {
                    televisionBrowser.opacity(expanded ? 0 : 1).disabled(expanded)
                        .allowsHitTesting(!expanded).accessibilityHidden(expanded)
                    if expanded {
                        VStack(spacing: theme.style.map { CGFloat($0.spacing) * 1.5 } ?? 24) {
                            playbackRoutes(automaticLayout: automaticLayout, split: split, metrics: metrics)
                        }
                    }
                }
            }
        } else if television && requests {
            return routePage {
                RequestList(session: session, player: player, expired: forget) { requests = false }
            }
        } else if smart {
            return routePage {
                SmartPlaylists(session: session, model: model, player: player, initial: smartInitial,
                               initialDN: source.accountPlaylist,
                               initialNames: filterArtistNames, expired: forget,
                               select: { shuffling = nil; collections = $0 },
                               open: { pin in
                                   let fromManager = smartTarget == nil
                                   closeSmart()
                                   if detail?.id != pin.id { go(tab, pin, fromSmart: fromManager) }
                               }, target: smartTarget, changed: smartChanged, close: closeSmart)
                    #if os(iOS)
                    .modifier(PhoneSelectionScope(session: session, player: player, layout: model.layout,
                                                  route: ["smart"], expired: forget, add: {
                        closeSmart()
                        playlistTool = .add($0)
                    }, model: phoneSelection))
                    #endif
            }
        } else if let source = builder {
            return routePage {
                MixBuilder(session: session, player: player, model: model, expired: forget,
                           open: { builder = nil; go(tab, $0) }, source: source) { builder = nil }
            }
        } else if television, !expanded, let byEar {
            return byEarPage(byEar)
        } else {
            return personalRoutes(automaticLayout: automaticLayout, split: split, metrics: metrics)
        }
    }

    private func personalRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
        if let first = choices {
            return routePage {
                DiscoverChoicesScreen(session: session, initial: first, expired: forget) {
                    choices = nil
                    refreshPreferences()
                }
            }
        } else if taste {
            return routePage {
                TasteView(session: session, seeds: [], expired: forget, first: groupFirst) {
                    taste = false
                    groupFirst = nil
                    refreshPreferences()
                }
            }
        } else if television, let year = recap {
            return routePage {
                YearReview(session: session, player: player, model: model, initial: year, expired: forget,
                           open: { recap = nil; go(tab, $0) }) { recap = nil }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                if let track = player.current {
                    HStack {
                        Text(track.title).foregroundStyle(.tint).lineLimit(1)
                        Spacer()
                        Button(player.playing ? language[.pause] : language[.play], action: player.toggle)
                        Button("Skip", action: player.next)
                    }.font(.caption)
                }
            }
        } else if weeklySettings {
            return routePage {
                WeeklySettings(session: session, expired: forget) { weeklySettings = false }
            }
        } else if let initial = weekly {
            return routePage {
                let origin = selectedPick == nil ? nil : restored
                let leave = {
                    weekly = nil
                    selectedPick = nil
                    refreshPreferences()
                }
                WeeklyPicks(session: session, player: player, initial: initial, selected: selectedPick, expired: forget,
                            open: { go(tab, $0, shelf: origin?.shelf, returnKey: origin?.pinID) }, close: leave)
                #if os(iOS)
                .modifier(artistSelection("weekly", leave: leave))
                #endif
            }
        } else if let playlistTool {
            return routePage {
                PlaylistTools(session: session, tool: playlistTool, owner: model.storageKey, expired: forget,
                              changed: reconcilePlaylist, close: closePlaylist)
            }
        } else if television, let savedFilter, let savedQueues {
            return routePage {
                savedQueueSheet(savedFilter, store: savedQueues)
            }
        } else if let gridTarget {
            return routePage {
                GridEditor(prefs: player.preferences, profile: gridTarget, screenInset: screenInset) { self.gridTarget = nil }
            }
        } else if historyOpen {
            return routePage {
                HistoryScreen(session: session, expired: forget, started: { importPrompt = .progress($0) }) { changed in
                    historyOpen = false
                    if changed {
                        model.invalidateHistory()
                        extras = HomePicks()
                        loadedShelves = []
                        if home || discover {
                            reloadShelves(requested)
                            refresh(reset: true)
                        }
                    }
                }
            }
        } else {
            return playbackRoutes(automaticLayout: automaticLayout, split: split, metrics: metrics)
        }
    }

    private func scrolledList() -> ReturnPage? {
        #if os(iOS)
        guard detail == nil, !loading, !failed, !source.usesPlayHistory, !source.hasLibraryFilters,
              source.account == nil, [.albums, .artists, .genres, .tracks].contains(tab),
              let row = viewport.row, row.index > 0 else { return nil }
        return ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks,
                          next: next, queueExtent: queueExtent, shelf: row.shelf, pinID: row.key, guide: nil, releasePages: [], owned: owned)
        #else
        return nil
        #endif
    }

    private func openRequestsTab() {
        closePlaylistDiscovery()
        if catalog { leaveCatalog() }
        byEar = nil
        if exploring || guide != nil { leaveExplore() }
        recap = nil
        quickQueue = false
        requests = true
    }

    private func selectRoot(_ destination: Destination) {
        closePlaylistDiscovery()
        if catalog { leaveCatalog() }
        guard !television, !session.offlineOnly, savedHome != true else {
            visits.removeAll()
            go(destination)
            return
        }
        if fromSearch, !source.returnHome, source.section == nil, Destination.library.contains(tab) || tab == .added {
            let root: Destination = .all
            if root == destination && (requests || recap != nil) {
                requests = false
                recap = nil
                return
            }
            let draft = phoneSearch ? search : source.query
            if root != destination && !history.contains(where: { $0.fromSmart }) &&
                !SongLink.present(source.query) && !SongLink.present(draft) {
                visits[root] = LibraryVisit(source: source, parents: history, draft: draft, list: scrolledList())
            } else { visits[root] = nil }
        }
        let visit = visits.removeValue(forKey: destination)
        go(destination, fromDock: true)
        if let visit {
            history = visit.parents
            for i in history.indices {
                let parent = history[i].source
                if parent.usesPlayHistory || parent.isSmartPlaylist || parent.destination == .favorites {
                    history[i].reload = true
                }
            }
            source = visit.source
            search = visit.draft
            if destination == .all { searchCategory = visit.source.destination }
            if let list = visit.list { restorePage(list) }
        }
    }

    private func closeSettings() {
        settings = false
        settingsTopic = nil
        settingsTab = .audio
    }

    private func navigateFromSettings(_ destination: Destination?) {
        closeSettings()
        quickQueue = false
        playerPane(.mini)
        if let destination { selectRoot(destination) }
        else { openRequestsTab() }
    }

    private var layoutEditorAction: ((Destination) -> Void)? {
        guard model.canEdit else { return nil }
        return { destination in
            go(destination)
            editing = true
        }
    }

    private var downloadSettingsAction: (() -> Void)? {
        guard let policy = player.downloads?.index?.policy else { return nil }
        return { downloadDraft = policy }
    }

    private func playbackRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
        let activeLayout = player.preferences.layoutOverride ?? automaticLayout
        if settings {
            return routePage {
                PlaybackSettings(session: session, player: player, prefs: player.preferences, automaticLayout: automaticLayout,
                                 back: closeSettings, signOut: forget, editGrid: { gridTarget = $0 }, history: { historyOpen = true },
                                 navigate: navigateFromSettings,
                                 layoutEditor: layoutEditorAction,
                                 downloadOptions: downloadSettingsAction, swipeBack: !expanded && !quickQueue,
                                 selected: $settingsTopic, settingsTab: $settingsTab)
            }
        } else if showQueueSuggestions {
            return routePage {
                SuggestionList(session: session, player: player, expired: forget) { showQueueSuggestions = false }
                    .id(player.queueID)
            }
        } else if let track = radioTrack {
            return routePage {
                VStack {
                    HStack {
                        #if os(iOS)
                        PhoneAlbumButton(label: "Back", icon: "chevron_left") { radioTrack = nil }
                        #else
                        Button("Back") { radioTrack = nil }
                        #endif
                        Text("Track radio").font(.title2.bold()).foregroundStyle(.tint)
                        Spacer()
                    }
                    ScrollView {
                        VStack(spacing: 20) {
                            SoundMixPicker(session: session, player: player, track: track, expired: forget,
                                           standalone: true) { started in
                                radioTrack = nil
                                if started { playerPane(.playing) }
                            }.id(track.id)
                        }.padding(television ? 24 : 4)
                    }
                }
            }
        } else if let track = ratingTrack {
            return routePage {
                ScrollView {
                    VStack(spacing: 22) {
                        Text(track.title).font(.title.bold()).lineLimit(2)
                        Text(track.artistName).foregroundStyle(.secondary)
                        Feedback(session: session, track: track, store: player.downloads, changed: feedbackChanged).id(track.id)
                        Button("Close") { ratingTrack = nil }
                    }.padding(television ? 36 : 10)
                }
            }
        } else if let track = actions, television || expanded || split || quickQueue || source.isQueue {
            return routePage {
                trackMenu(track, target: activeLayout)
            }
        } else if lyrics, let track = player.current {
            return routePage {
                LyricsView(session: session, track: track, player: player, close: { lyrics = false })
                    .id(track.id)
                    .background { if expanded { PlayerScreen(player: player) } }
            }
        } else if timerOpen {
            return routePage {
                SleepPanel(player: player) { timerOpen = false }
            }
        } else {
            return nowPlayingRoutes(automaticLayout: automaticLayout, split: split, metrics: metrics)
        }
    }

    private func immersivePlayer(_ target: LayoutTarget) -> Bool {
        expanded && !playerQueue && !settings && gridTarget == nil && !timerOpen && actions == nil &&
            !lyrics && !showQueueSuggestions && ratingTrack == nil && player.current != nil &&
            target.resolve(player.preferences.grids)?.immersive == true
    }

    #if os(iOS)
    @ViewBuilder private func phoneBrowser(split: Bool, metrics: AdaptiveLayoutMetrics) -> some View {
        if playlistDiscovery { playlistDiscoveryPage(tablet: metrics.isTabletLayout) }
        else if let byEar { byEarPage(byEar, tablet: metrics.isTabletLayout) }
        else if exploring || guide != nil { explorePage(tablet: metrics.isTabletLayout) }
        else if catalog { catalogPage(tablet: metrics.isTabletLayout) }
        else { browsing(split: split && recap == nil, metrics: metrics) }
    }
    #endif

    private func nowPlayingRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
        let activeLayout = player.preferences.layoutOverride ?? automaticLayout
        #if os(iOS)
        let activeRailTab: Destination? = requests ? nil : (fromSearch || fileSearch != nil ? .all : tab)
        return routePage {
            ZStack {
                HStack(spacing: 0) {
                    if metrics.isTabletLayout {
                        TabletNavigationRail(
                            tab: activeRailTab,
                            offline: session.offlineOnly || savedHome == true,
                            downloads: player.downloads != nil,
                            corners: CGFloat(theme.style?.corners ?? 12),
                            collapsed: tabletRailCollapsedBinding(metrics: metrics),
                            requests: openRequestsTab,
                            settings: { settings = true },
                            go: selectRoot
                        )
                        .padding(.leading, -screenInset)
                        .padding(.vertical, -screenInset)
                    }
                    LibraryContent { self.phoneBrowser(split: split, metrics: metrics) }
                        .padding(.leading, metrics.isTabletLayout ? screenInset : 0)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .onAppear { if player.current == nil { playerOrigin = nil } }
                        .sectionSwipe(dockSwipePage(split: split || metrics.isTabletLayout)) { step in
                            if let target = dockTarget(step: step) {
                                selectDockItem(target)
                            }
                        }
                        .background { playlistActionTarget }
                        .opacity(quickQueue ? 0 : 1)
                        .disabled(quickQueue || expanded)
                        .accessibilityHidden(quickQueue || actions != nil || expanded)
                        .allowsHitTesting(actions == nil && !expanded)
                        .overlay {
                            if quickQueue && !expanded {
                                VStack(alignment: .leading) {
                                    queuePanel
                                }
                                .padding(.leading, metrics.isTabletLayout ? screenInset : 0)
                                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                            }
                        }
                }
                .accessibilityHidden(actions != nil || expanded)
                .allowsHitTesting(actions == nil && !expanded)
                .overlay {
                    if let track = actions, !expanded {
                        browseTrackMenu(track, target: activeLayout).padding(-screenInset).id(track.id)
                    }
                }

                if expanded {
                    // The dock extends past the page inset. Size the sliding layer
                    // to the whole screen, keeping only its controls inset.
                    let inset = immersivePlayer(activeLayout) ? CGFloat.zero : screenInset
                    let grid = PlayerGrid.defaultGrid(for: activeLayout, grids: player.preferences.grids, bar: player.preferences.timeline)
                    let overlay = grid.overlayHeader && !inlineLyrics && playerVisual == .none
                    phoneExpandedPlayer(automaticLayout: automaticLayout, activeLayout: activeLayout, grid: grid, overlay: overlay)
                        .padding(overlay ? 0 : inset)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background { AlbumBackdrop() }
                        .allowsHitTesting(!playerQueue)
                        .accessibilityHidden(playerQueue)
                        .modifier(PhoneSlideLayers(route: "player", revealsUnderlay: true,
                                                   collapseRequest: collapseRequest,
                                                   collapse: { playerPane(.mini) }) { origin, step in
                            if step > 0 { swipePreview(origin, step: step) }
                        })
                        .padding(-inset)
                }

                if expanded && playerQueue {
                    VStack(spacing: 10) { queuePanel }
                        .padding(screenInset)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background { AlbumBackdrop() }
                        .background { playlistActionTarget }
                        .modifier(PhoneSlideLayers(route: "queue", revealsUnderlay: true) { _, _ in EmptyView() })
                        .padding(-screenInset)
                }
            }
        }
        #else
        if expanded && playerQueue {
            return routePage {
                HStack {
                    Button(player.current == nil ? "Back to music" : (queueFromArtwork ? "Back to artwork" : "Now Playing")) {
                        playerPane(player.current == nil ? .mini : .playing)
                    }
                    Spacer()
                }.playerSwipe(.queue, enabled: player.current != nil, move: playerPane)
                queuePanel
            }
        } else if immersivePlayer(activeLayout) {
            return routePage {
                LibraryContent { self.playerPanel(target: activeLayout) }
                    .playerSwipe(.playing, enabled: !television, move: playerPane)
                    .ignoresSafeArea()
                    .fullScreenCover(isPresented: $artwork, onDismiss: {
                        guard queueFromArtwork, expanded else { musicHistory = QuickHistory(); return }
                        playerQueue = true
                    }) {
                        ArtworkDisplay(player: player, session: session, expired: forget, model: model,
                                       history: $musicHistory, savedQueues: savedQueues, changed: feedbackChanged,
                                       playlistEdited: playlistEdited, fullQueue: {
                            queueFromArtwork = true
                            artwork = false
                        })
                    }
            }
        } else if expanded {
            return routePage {
                HStack {
                    Button("Back to music") { expanded = false }
                    Spacer()
                    if player.current != nil && player.allowsSuggestions && !session.offlineOnly { Button(language[.suggestions]) { showQueueSuggestions = true } }
                    Button("Artwork") { artwork = true }
                        .fullScreenCover(isPresented: $artwork, onDismiss: {
                            // Keep the presenting button mounted until the cover has closed.
                            guard queueFromArtwork, expanded else { musicHistory = QuickHistory(); return }
                            playerQueue = true
                        }) {
                            ArtworkDisplay(player: player, session: session, expired: forget, model: model,
                                           history: $musicHistory, savedQueues: savedQueues, changed: feedbackChanged,
                                           playlistEdited: playlistEdited, fullQueue: {
                                queueFromArtwork = true
                                artwork = false
                            })
                        }
                    if player.current != nil {
                        let layout = activeLayout.resolve(player.preferences.grids)
                        let sleep = player.sleepLabel.map { "Sleep · " + $0 } ?? "Sleep timer"
                        if layout?.item(.queue) == nil && layout?.item(.queuePanel) == nil && layout?.item(.upNext) == nil && (layout != nil || !television) {
                            Button { playerQueue = true } label: {
                                Image(systemName: "music.note.list").frame(width: 44, height: 44)
                            }.accessibilityLabel(Text(language[.queue]))
                        }
                        Button(sleep) { timerOpen = true }
                        if layout?.item(.output) == nil { AudioOutput(player: player, compact: true) }
                    }
                }.font(.caption).playerSwipe(.playing, enabled: player.current != nil, move: playerPane)
                LibraryContent { self.playerPanel(target: activeLayout) }
                    .playerSwipe(.playing, enabled: !television && activeLayout.resolve(player.preferences.grids) != nil, move: playerPane)
                    .background { PlayerScreen(player: player) }
            }
        } else {
            return routePage {
                LibraryContent { self.browsing(split: split && self.recap == nil, metrics: metrics) }
                    .onAppear { if player.current == nil { playerOrigin = nil } }
                    .opacity(quickQueue ? 0 : 1)
                    .disabled(quickQueue)
                    .accessibilityHidden(quickQueue || actions != nil)
                    .overlay {
                        if quickQueue {
                            VStack(alignment: .leading) {
                                Button("Back to music") { quickQueue = false }
                                queuePanel
                            }.frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        }
                    }
            }
        }
        #endif
    }

    #if os(iOS)
    @ViewBuilder private func phoneExpandedPlayer(automaticLayout: LayoutTarget, activeLayout: LayoutTarget,
                                                   grid: PlayerGrid, overlay: Bool) -> some View {
        if immersivePlayer(activeLayout) {
            LibraryContent { self.playerPanel(target: activeLayout) }
                .playerSwipe(.playing, enabled: true, move: playerPane)
                .background { playlistActionTarget }
                .statusBarHidden()
                .persistentSystemOverlays(.hidden)
                .accessibilityElement(children: .contain)
                .accessibilityLabel("Now Playing")
                .accessibilityAction(.escape) { collapsePlayer() }
                .accessibilityAction(named: Text("Back to music")) { collapsePlayer() }
        } else {
            PhoneGridFrame(grid: grid, overlay: overlay, move: playerPane, header: {
                HStack {
                    Button(action: collapsePlayer) {
                        GridHeaderIcon(name: "chevron_down")
                    }.accessibilityLabel("Back to music")
                    Spacer()
                    if player.current != nil, grid.needsQueueShortcut {
                        Button { playerQueue = true } label: {
                            GridHeaderIcon(name: "list_music")
                        }.accessibilityLabel(Text(language[.queue]))
                    }
                }.buttonStyle(.plain).foregroundStyle(uiColors.text)
            }) {
                LibraryContent {
                    self.playerPanel(target: activeLayout, portrait: automaticLayout != .phoneLandscape && automaticLayout != .tv, layout: grid)
                }
                .background { PlayerScreen(player: player) }
                .background { playlistActionTarget }
                .sheet(item: $playerActions) { track in
                    playerActionSheet(track, target: activeLayout)
                }
            }
        }
    }

    private var phoneEdgeBackAction: (() -> Void)? {
        if fullVisual != nil { return { fullVisual = nil } }
        // Never interfere with vertical player/queue modals, active editors, or multi-select.
        if expanded || quickQueue || lyrics || timerOpen || ratingTrack != nil || actions != nil { return nil }
        if editing || editingPlaylist || gridTarget != nil || downloadDraft != nil || dnDraft != nil
            || filtering || managingSections || sectionDraft != nil || playlistTool != nil
            || collections != nil || selection != nil || phoneSelection.isSelecting || playlistWrite != nil {
            return nil
        }
        if settings { return nil } // PlaybackSettings owns the directory and its child routes.
        if editions { return { editions = false } }
        if albumTransfers != nil { return { albumTransfers = nil } }
        if exploring || guide != nil { return nil } // Explore owns its nested pages and Back gesture.
        if playlistDiscovery { return closePlaylistDiscovery }
        if catalog { return nil } // CatalogSearch owns Back, including the selected artist.
        if smart { return { closeSmart() } }
        if builder != nil { return { builder = nil } }
        if byEar != nil { return nil } // By Ear handles picker and pending station cancellation.
        if choices != nil { return { choices = nil } }
        if taste { return { taste = false } }
        if weekly != nil { return nil } // WeeklyPicks owns its nested routes and selected album.
        if weeklySettings { return { weeklySettings = false } }
        if showQueueSuggestions { return { showQueueSuggestions = false } }
        if radioTrack != nil { return { radioTrack = nil } }
        if historyOpen { return { historyOpen = false } }
        if recap != nil { return { recap = nil } }
        if let results = fileSearch {
            return {
                if results.block != nil { results.back() } else { fileSearch = nil }
            }
        }
        if onBoard && (board.selected != nil || board.block != nil) {
            return { board.back() }
        }
        if detail != nil { return { backToList() } }
        if source.section != nil || source.returnHome { return { leaveSection() } }
        if (Destination.library.contains(tab) || tab == .downloads || tab == .added) && !phoneSearch {
            return { go(.collection) }
        }
        return nil
    }
    #endif

    private func forget() {
        signOut()
    }

    private var navigationItems: [Destination] {
        if session.offlineOnly { return [.home, .downloads, .collection, .queue] }
        return [.home, .discover, .all, .collection, .queue]
    }

    private func navigationLabel(_ section: Destination) -> String {
        switch section {
        case .home: return language[.home]
        case .collection: return language[.library]
        case .all: return language[.search]
        case .queue: return language[.queue]
        case .discover: return language[.discover]
        case .downloads: return language[.downloads]
        default: return section.rawValue.capitalized
        }
    }

    private var navigation: some View {
        HStack(spacing: television ? 20 : 12) {
            ForEach(navigationItems, id: \.self) { section in
                let library = section == .collection
                Button(navigationLabel(section)) { go(section) }
                    .lineLimit(2).minimumScaleFactor(0.8)
                    .frame(minHeight: 44)
                    .overlay(alignment: .bottom) {
                        if library ? ((Destination.library.contains(tab) && (!television || tab != .all)) || [.collection, .added].contains(tab) || (tab == .downloads && !session.offlineOnly)) : tab == section {
                            Capsule().fill(.tint).frame(height: 4)
                        }
                    }
            }
        }.font(television ? .caption : .subheadline.bold())
    }

    private var filters: some View {
        VStack {
            #if os(iOS)
            if phoneSearch { LibraryContent { self.searchHeader } }
            #endif
            LibraryContent { self.categoryStrip }
            if source.supportsCollection, !session.offlineOnly, let access {
                Picker("Collection", selection: Binding(get: { source.albumView }, set: { view in
                    guard view != source.albumView else { return }
                    source.albumView = view
                    restored = nil
                    refresh(reset: true)
                })) {
                    ForEach(access.views, id: \.self) { view in Text(view.label).tag(view) }
                }
                #if os(iOS)
                .pickerStyle(.menu)
                #endif
            }
            LibraryContent { self.sortActions }
            LibraryContent { self.filterActions }
            if let group = source.account { LibraryContent { self.activeRules(group) } }
            LibraryContent { self.scopeControls }
            #if os(iOS)
            if phonePlaylists { LibraryContent { self.playlistFilters } }
            #endif
        }.font(television ? .caption : .subheadline)
    }

    #if os(iOS)
    @ViewBuilder private var searchHeader: some View {
        PhoneSearchHeader(input: $search, libraryOnly: $libraryOnly,
            hasQuery: !source.query.isEmpty, corners: CGFloat(theme.style?.corners ?? 12),
            submit: submitSearch, clear: { search = ""; submitSearch() },
            choose: { destination in
                if destination == .downloads || destination == .favorites {
                    go(destination)
                } else if !SongLink.present(search) {
                    filterArtists(source.artistScope, rules: SmartRules(), category: destination,
                                  rememberTerm: !search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }
            },
            downloads: player.downloads == nil ? nil : { openFiles(search) },
            year: { recap = 0 }, playlists: {
                playlistDisplay = PhonePlaylistDisplay()
                go(.playlists, fromDock: true)
            }, mixes: { builder = .library }, category: tab) {
                LibraryContent { self.searchResultOptions }
            }
            .onChange(of: tab) { _ in searchSongActions = false }
            .onChange(of: source.query) { _ in searchSongActions = false }
            .onDisappear { searchSongActions = false }
    }

    @ViewBuilder private var playlistFilters: some View {
        PhonePlaylistToolbar(display: $playlistDisplay, grid: model.library.pages[.playlists].grid,
                             toggleGrid: { model.togglePageGrid(.playlists) }, picks: picks,
                             importFile: session.offlineOnly ? nil : { importingPlaylist = true },
                             create: { creatingPlaylist = true },
                             hasQuery: !source.query.isEmpty, clear: {
            search = ""
            if !source.query.isEmpty { submitSearch() }
        }, options: playlistOptions)
        .sheet(isPresented: $importingPlaylist) {
            PhonePlaylistImport(session: session, expired: forget) { playlistEdited(true) }
        }
        if playlistDisplay.searching || !source.query.isEmpty { librarySearchField }
    }

    #endif

    @ViewBuilder private var categoryStrip: some View {
        if !phoneSearch && !phonePlaylists && !phoneCategory && !session.offlineOnly {
            ScrollViewReader { strip in
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack {
                        ForEach((player.downloads == nil ? [] : [Destination.downloads]) + Destination.library, id: \.self) { category in
                            Button(category.rawValue.capitalized) { go(category) }
                                .id(category)
                                .frame(minHeight: 44)
                                .overlay(alignment: .bottom) {
                                    if category == tab { Capsule().fill(.tint).frame(height: 3) }
                                }
                        }
                        if player.downloads != nil { Button("Search downloads") { openFiles(search) }.frame(minHeight: 44) }
                        Button("Your Year") { recap = 0 }.frame(minHeight: 44)
                    }.padding(television ? 22 : 4)
                }
                .preserveHorizontalScroll()
                .onAppear { if !television { strip.scrollTo(tab) } }
                .onChange(of: tab) { selected in
                    if !television { withAnimation { strip.scrollTo(selected) } }
                }
            }
        } else if !phoneSearch && !phonePlaylists && !phoneCategory && player.downloads != nil {
            Button("Search downloads") { openFiles(search) }.frame(minHeight: 44)
        }
    }

    @ViewBuilder private var scopeControls: some View {
        if tab == .artists && !phoneSearch && !phoneCategory {
            ArtistScopeChoices(scope: source.artistScope) { filterArtists($0) }
        }
        if !phoneSearch && !phonePlaylists && (!phoneCategory || categorySearching) {
            librarySearchField.padding(.bottom, phoneLibraryPage == nil ? 0 : 14)
        }
    }

    @ViewBuilder private var sortActions: some View {
        let phoneSort = phoneLibraryPage.map { [LibraryBlock.albums, .artists, .tracks, .genres, .favorites].contains($0) } ?? false
        if phoneSort || source.supportsServerOrder {
            Group {
                #if os(iOS)
                if phoneSort, let page = phoneLibraryPage {
                    categoryCommands(page)
                    HStack(spacing: 8) {
                        LibrarySortMenu(source: source, serverPlaysAvailable: serverPlaysAvailable == true) { next in
                            restored = nil
                            quickFilters = false
                            source = source.withSort(next)
                            refresh(reset: true)
                        }
                        PhoneAlbumButton(label: language[.search], icon: "search", active: categorySearching || !source.query.isEmpty, raised: false) {
                            categorySearching.toggle()
                            if categorySearching { quickFilters = false } else { search = source.query }
                        }
                    }
                }
                #endif
                if phoneSearch { Color.clear.frame(height: 0) }
                else if !phoneSort && source.supportsServerOrder {
                    HStack {
                        if serverPlaysAvailable == true || source.serverOrder != nil {
                            Button(source.serverOrder == nil ? "Server plays" : "Hide server plays") {
                                filterArtists(source.artistScope, order: .most, clearOrder: source.serverOrder != nil)
                            }
                            if let order = source.serverOrder {
                                Button(order.title) {
                                    filterArtists(source.artistScope, order: order == .most ? .least : .most)
                                }
                            }
                        }
                    }
                }
            }.task {
                guard source.supportsServerOrder, serverPlaysAvailable == nil else { return }
                do {
                    let available = try await session.supportsServerPlays()
                    try Task.checkCancellation()
                    serverPlaysAvailable = available
                } catch {
                    guard !Task.isCancelled else { return }
                    if case DNError.signedOut = error { forget(); return }
                    serverPlaysAvailable = false
                }
            }
        }
    }

    private var librarySearchField: some View {
            HStack {
                TextField(tab == .all ? "Search your library" : "Search " + tab.rawValue, text: $search)
                    .onSubmit { submitSearch() }
                    .preserveHorizontalScroll()
                    .padding(CGFloat(theme.style?.spacing ?? 12))
                    .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: CGFloat(theme.style?.corners ?? 12)))
                PageAction(label: language[.search], icon: "search", action: submitSearch).focused($searchButtonFocused)
                if !source.query.isEmpty { Button("Clear") { search = ""; submitSearch() } }
            }
    }

    private func activeRules(_ group: AccountRules) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: television ? 24 : 12) {
                Text(group.matchLabel).foregroundStyle(.secondary)
                ForEach(group.groups.indices, id: \.self) { index in
                    let label = group.groups[index].label(names: filterArtistNames)
                    Button {
                        let next = group.removingGroup(at: index)
                        filterArtists(source.artistScope, group: next, clearGroup: next == nil)
                    } label: {
                        HStack { Text(label); Image(systemName: "xmark.circle") }.frame(minHeight: 44)
                    }.accessibilityLabel(Text("Remove " + label))
                }
                ForEach(group.rules.indices, id: \.self) { index in
                    let label = group.rules[index].label(names: filterArtistNames, albums: tab == .albums)
                    Button {
                        let next = group.removing(at: index)
                        filterArtists(source.artistScope, group: next, clearGroup: next == nil)
                    } label: {
                        HStack { Text(label); Image(systemName: "xmark.circle") }.frame(minHeight: 44)
                    }.accessibilityLabel(Text("Remove " + label))
                }
            }.padding(television ? 20 : 4)
        }.preserveHorizontalScroll()
    }

    @ViewBuilder private var filterActions: some View {
        let eligible = source.supportsAccountFilter
        let showFilterActions = !phoneCategory || quickFilters || source.account != nil
        HStack {
            if phoneSearch || phoneCategory { Color.clear.frame(width: 0, height: 0) }
            else if phoneTrackFilters {
                Button {
                    quickFilters.toggle()
                } label: {
                    HStack {
                        AppGlyph(name: "filter").frame(width: 19, height: 19)
                        Text(source.hasLibraryFilters ? "Filtered · Edit" : "Filter and sort")
                    }.frame(minHeight: 44)
                }.accessibilityAddTraits(quickFilters ? .isSelected : [])
            } else if source.filterable && source.account == nil {
                Button(source.hasLibraryFilters ? "Filtered · Edit" : "Filter and sort") { filtering = true }
            }
            if !phoneSearch && showFilterActions && eligible && dnFilters == .retry {
                Button("Retry DN filters") { dnFilters = .checking }
            }
            if !phoneSearch && showFilterActions && eligible && dnFilters == .available && !source.hasLibraryFilters {
                Button { dnDraft = source.account ?? source.initialAccountRules } label: {
                    HStack {
                        if phoneLibraryPage != nil { AppGlyph(name: "filter").frame(width: 19, height: 19) }
                        Text(source.account == nil ? "DN smart filter" : "Edit DN filter")
                    }.frame(minHeight: 44)
                }
                if source.account != nil { Button("Clear filter") { filterArtists(source.artistScope, clearGroup: true) } }
            }
        }.task(id: eligible && dnFilters == .checking) {
            guard eligible, dnFilters == .checking else { return }
            do {
                let supported = try await session.supportsRuleGroups()
                try Task.checkCancellation()
                dnFilters = supported ? .available : .unsupported
            } catch {
                guard !Task.isCancelled else { return }
                if case DNError.signedOut = error { forget(); return }
                dnFilters = .retry
            }
        }
    }

    private func submitSearch() { filterArtists(source.artistScope, rememberTerm: true) }

    private func filterArtists(_ scope: ArtistScope, rules: SmartRules? = nil, category: Destination? = nil,
                               rememberTerm: Bool = false, group: AccountRules? = nil, clearGroup: Bool = false,
                               order: ServerOrder? = nil, clearOrder: Bool = false) {
        if SongLink.present(search) {
            if phoneSearch && libraryOnly { return }
            search = SongLink.extract(search) ?? ""
            pendingSong = search
            return
        }
        if !source.returnHome { history = [] }
        restored = nil
        let destination = category ?? tab
        // The category picker and search hints both change scope within the Search tab.
        if phoneSearch, category != nil, destination != .favorites { searchCategory = destination }
        if rememberTerm { model.rememberSearch(search, destination, scope: scope) }
        let options = rules ?? source.rules
        source = BrowseSource(destination, query: search.trimmingCharacters(in: .whitespacesAndNewlines), artistScope: scope,
                              filter: options.filter, matchAny: options.any, conditions: options.extras, groups: options.groups,
                              returnHome: source.returnHome, account: clearGroup || destination != tab ? nil : group ?? source.account,
                              serverOrder: clearOrder || destination != tab ? nil : order ?? source.serverOrder,
                              collectionSort: destination == tab ? source.collectionSort : nil,
                              albumView: destination == tab ? source.albumView : .mine)
        refresh(reset: true)
    }

    #if os(iOS)
    private func playerActionSheet(_ track: Track, target: LayoutTarget) -> some View {
        PhonePlayerActions(session: session, player: player, model: model, track: track, expired: forget, changed: {
            playerFeedbackRevision += 1
            feedbackChanged()
        }, hasArtwork: hasArtwork(target)) { destination in
            playerActions = nil
            switch destination {
            case .visual(let style): fullVisual = style
            case .dismiss: break
            case .close: collapsePlayer()
            case .edit: gridTarget = target
            case .suggestions: showQueueSuggestions = true
            case .playlist: playlistTool = .add([track])
            case .browse(let pin): openLinked(pin)
            case .follow(let link): follow(track, link)
            case .mix: radioTrack = track
            }
        }
    }
    #endif

    private func hasArtwork(_ target: LayoutTarget) -> Bool {
        guard let layout = target.resolve(player.preferences.grids) else { return true }
        return layout.item(.artwork) != nil
    }

    private func playerPanel(target: LayoutTarget, portrait: Bool = false, layout: PlayerGrid? = nil) -> some View {
        #if os(iOS)
        let revision = portrait ? playerFeedbackRevision : 0
        #else
        let revision = 0
        #endif
        return NowPlaying(player: player, session: session, model: model, expanded: $expanded, playerOrigin: $playerOrigin,
                   collapse: collapsePlayer, showLyrics: { lyrics = true }, inlineLyrics: $inlineLyrics, showActions: {
                       shuffling = nil
                       #if os(iOS)
                       if portrait { playerActions = player.current; return }
                       #endif
                       actions = player.current
                   },
                   showRating: { ratingTrack = player.current }, feedbackChanged: feedbackChanged, showQueue: { playerPane(.queue) },
                   grid: layout ?? target.resolve(player.preferences.grids), artworkOpen: artwork, follow: follow, showSettings: { settings = true }, showSleep: { timerOpen = true },
                   playlist: { playlistTool = .add([$0]) }, soundMix: { radioTrack = $0 },
                   fullVisual: { fullVisual = $0 }, feedbackRevision: revision)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
    }

    private func refreshPreferences() {
        let affected = requested.filter { $0.weekly != nil || $0.personal }
        if !affected.isEmpty { reloadShelves(affected) }
    }

    private func reloadShelves(_ rows: [HomeShelf]) {
        if !loadingShelves { refreshShelves = rows }
        else if !refreshShelves.isEmpty { refreshShelves = requested.filter { refreshShelves.contains($0) || rows.contains($0) } }
        shelfRetry += 1
    }

    private func feedbackChanged() {
        board.invalidate(.favorites)
        if albumPin != nil || phoneArtist { ratingRevision += 1 }
        else if home && (requested.contains(.favorites) || requested.contains(.rated)) {
            reloadShelves(requested.filter { $0 == .favorites || $0 == .rated })
        } else if detail?.kind == .smart || detail?.kind == .localSmart || tab == .favorites ||
                    source.rules.active || source.account != nil || source.artistSection.personal {
            refresh(reset: true)
        }
    }

    private func openLinked(_ pin: Pin) {
        expanded = false
        go(tab, pin)
    }

    private func follow(_ track: Track, _ link: TrackLink) {
        #if os(iOS)
        playerActions = nil
        #endif
        actions = nil
        if let pin = link.target(track) { openLinked(pin) }
        else { pendingLink = PendingLink(song: track, link: link) }
    }

    #if os(iOS)
    private func browseTrackMenu(_ track: Track, target: LayoutTarget) -> some View {
        PhoneTrackActions(session: session, player: player, model: model, track: track,
                          expired: forget, changed: feedbackChanged, hasArtwork: hasArtwork(target)) { action in
            actions = nil
            switch action {
            case .close: break
            case .playlist: playlistTool = .add([track])
            case .visual(let style): fullVisual = style
            case .player: expanded = true
            case .editLayout: gridTarget = target
            case .suggestions: showQueueSuggestions = true
            case .browse(let pin): openLinked(pin)
            case .follow(let link): follow(track, link)
            }
        }
    }
    #endif

    private func trackMenu(_ track: Track, target: LayoutTarget) -> some View {
        let fromPlayer = expanded && !playerQueue
        return ScrollView {
            VStack(spacing: 24) {
                Text(track.title).font(.title.bold())
                Text(track.artistName).foregroundStyle(.secondary)
                TrackReportButton(session: session, player: player, track: track)
                if fromPlayer && !session.offlineOnly {
                    Button("Track radio") { actions = nil; radioTrack = track }
                    if player.current?.id == track.id && player.allowsSuggestions {
                        Button(language[.findSimilarTracks]) { actions = nil; showQueueSuggestions = true }
                    }
                }
                if let store = player.downloads { DownloadControl(store: store, tracks: [track], single: true) }
                if player.current?.id == track.id {
                    if expanded && target.resolve(player.preferences.grids)?.immersive == true {
                        Button("Play queue") { actions = nil; playerPane(.queue) }
                        Button("Sleep timer") { actions = nil; timerOpen = true }
                        if television { Button("Artwork") { actions = nil; artwork = true } }
                    }
                    if !fromPlayer && !session.offlineOnly && player.allowsSuggestions {
                        Button(language[.queueSuggestions]) { actions = nil; showQueueSuggestions = true }
                    }
                    #if os(iOS)
                    if expanded && target.resolve(player.preferences.grids)?.immersive != true {
                        HStack {
                            Button("Back ten seconds") { player.seek(by: -10) }
                            Button("Forward ten seconds") { player.seek(by: 10) }
                        }.disabled(!player.canSeek)
                        if let album = track.albumPin { PinButton(album, model: model, specifyKind: true) }
                    }
                    #endif
                    PlaybackSpeed(player: player)
                    VisualChoices(open: { actions = nil; expanded = true },
                                  fullVisual: hasArtwork(target) ? nil : { actions = nil; fullVisual = $0 })
                    ScreenSetting()
                    if player.preferences.hasListener {
                        Button("Edit player layout") { actions = nil; gridTarget = target }
                    }
                }
                SignalPath(session: session, player: player, prefs: player.preferences, track: track).id(track.id)
                #if os(tvOS)
                TelevisionQueueActions(player: player, tracks: [track]) { actions = nil }.id(track.id)
                #else
                Button("Play next") { player.enqueue([track], placement: .next, session: session); actions = nil }
                Button("Add to Up Next") { player.enqueue([track], placement: .upNext, session: session); actions = nil }
                Button("Add to queue") { player.enqueue([track], placement: .end, session: session); actions = nil }
                #endif
                if !session.offlineOnly {
                    Button("Add to playlist") { actions = nil; playlistTool = .add([track]) }
                    JamButton(session: session, player: player, expired: forget, song: track).id(track.id)
                }
                if !session.offlineOnly {
                    if let station = track.pin.libraryRadio {
                        Button(fromPlayer ? "Library radio" : "Track radio") { actions = nil; expanded = false; go(tab, station) }
                    }
                    if let station = track.soundRadio {
                        Button("Radio by sound") { actions = nil; expanded = false; go(tab, station) }
                    }
                    if !fromPlayer {
                        SoundMixPicker(session: session, player: player, track: track, expired: forget) { started in
                            actions = nil
                            if started { expanded = true }
                        }.id(track.id)
                    }
                    Button(fromPlayer ? "Songs like this one" : "Find similar tracks") {
                        actions = nil; expanded = false; go(tab, track.similarPin)
                    }
                }
                Button(TrackLink.artist.rawValue) { follow(track, .artist) }
                Button(TrackLink.album.rawValue) { follow(track, .album) }
                PinButton(track.pin, model: model, specifyKind: true)
                FadeControls(player: player, prefs: player.preferences, id: track.id)
                Feedback(session: session, track: track, store: player.downloads, changed: feedbackChanged).id(track.id)
                Button("Close") { actions = nil }
            }.padding(32)
        }.frame(maxWidth: .infinity)
    }

    #if os(iOS)
    private var alphabetEnabled: Bool {
        phoneCategory && AlphabetJump.enabled(source.librarySort, count: picks.count + tracks.count)
    }
    #endif

    private func results(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        ScrollViewReader { proxy in
            refreshableRows(metrics: metrics, split: split).observePicks(session).task(id: restored?.anchor) {
                guard let anchor = restored?.anchor else { return }
                await Task.yield()
                guard !Task.isCancelled else { return }
                if anchor == "rows:" + HomeShelf.played.title,
                   source.historyShelf == .played || (opened.contains(HomeShelf.played.rawValue) && extras.albumHistory != nil),
                   let pinID = restored?.pinID {
                    proxy.scrollTo("listen:" + pinID, anchor: .center)
                } else { proxy.scrollTo(anchor, anchor: .center) }
                if anchor.hasPrefix("item:") { restored = nil }
            }
            #if os(iOS)
            .overlay(alignment: .trailing) {
                if alphabetEnabled {
                    AlphabetRail(selection: phoneSelection, sort: source.librarySort, picks: picks, tracks: tracks,
                                 next: next, loading: loading, failed: failed, more: { refresh() }) {
                        proxy.scrollTo($0, anchor: .top)
                    }.id([tab.rawValue, source.query, source.librarySort.title, source.artistScope.rawValue])
                }
            }
            .onChange(of: quickFilters) { expanded in
                if expanded && phoneTrackFilters { proxy.scrollTo("track-filters", anchor: .top) }
            }
            .onChange(of: artistSongsRequest) { _ in proxy.scrollTo("artist-songs", anchor: .top) }
            #endif
        }.detailSwipe(sequence, session: session, albumAccount: account, move: advance)
    }

    private func changeArtistSection(_ artist: Pin, section: ArtistSection, release: LibraryRelease) {
        source = BrowseSource(tab, detail: artist, query: source.query, artistScope: source.artistScope, artistSection: section, release: release)
        restored = nil
        refresh(reset: true)
    }

    @ViewBuilder private func artistHeader(_ artist: Pin) -> some View {
        let change: (ArtistSection, LibraryRelease) -> Void = { changeArtistSection(artist, section: $0, release: $1) }
        #if os(iOS)
        if phoneArtist {
            PhoneArtistOverview(model: model, session: session, artist: artist, canPlay: !tracks.isEmpty,
                                revision: ratingRevision, current: player.current?.id, expired: forget, play: {
                shuffling = nil
                player.play(tracks, at: 0, session: session, next: more)
            }, shuffle: shuffleButton(tracks, query: more != nil ? source : nil, artistStyle: true),
               open: { go(tab, $0, neighbors: $1) },
               browse: { initialArtist = $0; catalog = true }, change: change,
               showSongs: { artistSongsRequest += 1 },
               playTrack: { songs, index, continuation in
                shuffling = nil
                player.play(songs, at: index, session: session, next: continuation)
            }, more: { shuffling = nil; actions = $0 }).id(artist.id)
        }
        #endif
        if !phoneArtist {
            ArtistHeader(session: session, artist: artist, section: source.artistSection,
                         release: source.release, partial: owned?.partial == true, expired: forget,
                         radio: { go(tab, $0) }, browse: { initialArtist = $0; catalog = true }, change: change)
        }
    }

    @ViewBuilder private func refreshableRows(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        #if os(iOS)
        if home || discover {
            resultRows(metrics: metrics, split: split).refreshable {
                await refreshHome()
            }
        } else { resultRows(metrics: metrics, split: split) }
        #else
        resultRows(metrics: metrics, split: split)
        #endif
    }

    @MainActor private func refreshHome() async {
        guard home || discover, !downloadedHome, !session.offlineOnly, !loading, !loadingShelves else { return }
        refreshBoard()
        let request = revision
        while (home || discover) && revision == request && (loading || loadingShelves) && !Task.isCancelled {
            try? await Task.sleep(nanoseconds: 80_000_000)
        }
    }

    private func resultRows(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        ScrollView {
            LazyVStack(spacing: television ? 24 : 14) {
                LibraryContent { self.resultIntro }
                LibraryContent { self.resultFilters }
                LibraryContent { self.resultCommands }
                LibraryContent { self.resultDetail }
                LibraryContent { self.resultShelves(metrics: metrics, split: split) }
                LibraryContent { self.resultExtras }
                LibraryContent { self.resultState }
                LibraryContent { self.resultTracks(metrics: metrics, split: split) }
                LibraryContent { self.resultFooter }
            }.padding(television ? 28 : 4)
            #if os(iOS)
            .padding(.trailing, alphabetEnabled ? 32 : 0)
            #endif
        }
        #if os(iOS)
        .safeAreaInset(edge: .top, spacing: 0) {
            if detail?.kind == .album && !phoneSelection.isSelecting {
                PhoneAlbumBar(pinned: true, back: { shuffling = nil; backToList() }) {
                    PhoneAlbumButton(label: language[.settings], icon: "menu") { shuffling = nil; settings = true }
                }
            }
        }
        .disabled(playlistWrite != nil && (detail?.kind == .playlist || source.isSmartPlaylist))
        .overlay {
            if playlistWrite != nil && (detail?.kind == .playlist || source.isSmartPlaylist) {
                ProgressView("Saving…").padding().background(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
            }
        }
        .alert("Check playlist", isPresented: Binding(
            get: { playlistProblem != nil }, set: { if !$0 { playlistProblem = nil } }
        ), presenting: playlistProblem) { _ in
            Button("Reload") { refresh(reset: true) }
            Button("Cancel", role: .cancel) {}
        } message: { Text($0) }
        .coordinateSpace(name: "library-viewport")
        .onPreferenceChange(LibraryRowPreference.self) { viewport.row = $0 }
        #endif
        .id(detail?.id ?? tab.rawValue + source.query)
    }

    private var genreSuggestion: DiscoverGuide? {
        guard (phoneSearch || television), !loading, !failed, tab == .genres,
              search.trimmingCharacters(in: .whitespacesAndNewlines) == source.query else { return nil }
        return source.genreSearchGuide(picks, libraryOnly: libraryOnly,
                                       offline: session.offlineOnly || player.downloads?.online == false)
    }

    @ViewBuilder private var resultIntro: some View {
        if detail == nil && source.returnHome && source.section == nil &&
            (television || (phoneLibraryPage == nil && source.historyShelf == nil) || requests || fileSearch != nil) {
            Button(language[.pinBackHome], action: leaveSection)
            if let shelf = source.historyShelf { heading(model.layout.title(shelf, language)) }
        }
        if tab == .added && detail == nil {
            if !source.returnHome { Button(language[.pinBackLibrary]) { go(.collection) } }
            Text(language[.savedAdded]).font(.headline).foregroundStyle(.tint)
        }
        if home { yearBanner }
        if let target = genreSuggestion {
            LibraryShortcut(label: language[.genreSearchAction].replacingOccurrences(of: "{term}", with: target.title),
                            icon: "tags") { guide = target }
        }
        if !phoneSearch && tab == .all && detail == nil && !source.query.isEmpty {
            Button(language[.searchBeyond]) { catalog = true }
        }
        if discover { discoverHeader }
    }

    @ViewBuilder private var resultFilters: some View {
        #if os(iOS)
        if phoneTrackFilters && quickFilters {
            PhoneTrackFilters(rules: source.rules, favoritesPage: tab == .favorites, apply: { updated in
                filterArtists(source.artistScope, rules: updated, clearOrder: true)
            }, edit: { filtering = true }, saveSmart: saveFilteredRules,
                addTracks: addFilteredSongs).id("track-filters")
        }
        #endif
        if let section = source.section {
            HStack {
                Button(source.returnHome ? language[.pinBackHome] : language[.pinBackLibrary], action: leaveSection)
                Text(section.name).font(.headline).foregroundStyle(.tint)
            }
            if let store = player.downloads, let collection = DownloadCollection(section) {
                CollectionAction(store: store, source: collection) { downloadDraft = $0 }
            }
        } else if !phoneSearch && canSaveFilter && (television || !source.filterable) {
            Button("Save filters as section") { sectionDraft = FilteredSection(fromSource: source) }
        }
    }

    private var canSaveAccountPlaylist: Bool {
        guard let playlist = source.accountPlaylist else { return false }
        return access != nil || !playlist.extended
    }

    @ViewBuilder private var resultCommands: some View {
        if !phoneSearch && source.serverOrder != nil {
            Text("Saved filters and playlists keep their own sort order.").font(.caption).foregroundStyle(.secondary)
        }
        if !phoneSearch && canSaveAccountPlaylist {
            Button("Save as smart playlist") { smart = true }
        } else if !phoneSearch && source.filterable && source.account != nil {
            Text(!source.query.isEmpty ? "Clear the search to save these rules as a playlist."
                 : source.albumView != .mine ? "Switch to My library to save a smart playlist."
                 : access != nil ? "Saving Favorites requires space for a Favorite rule and at most one level of groups."
                 : "To save Favorites as a playlist, use Match all with up to 7 rules.").foregroundStyle(.secondary)
        }
        if !phoneSearch && !phoneCategory, let draft = source.devicePlaylist {
            Button("Save as smart playlist") {
                smartInitial = draft
                smart = true
            }
        }
        if (tab == .playlists || tab == .all) && detail == nil {
            if !phonePlaylists && !phoneSearch {
                #if os(tvOS)
                Button("Smart playlists") { smart = true }
                #endif
                HStack {
                    if tab == .playlists {
                        #if os(tvOS)
                        Button("New playlist") { playlistTool = .create }
                        #else
                        Button("New playlist") { creatingPlaylist = true }
                        #endif
                    }
                    Button("Mix Builder") { builder = .library }
                }
            }
            if playlistsIncomplete {
                Text("Some playlists couldn’t load.").foregroundStyle(.secondary)
                Button("Retry playlists") { refresh(reset: true) }
            }
        }
    }

    @ViewBuilder private var resultDetail: some View {
        if let detail {
            let candidate = player.downloads != nil && !loading && !failed ? detail.remembering(tracks) : detail
            if !phoneArtist && !phonePlaylistDetail && (television || (detail.kind != .album && detail.kind != .mix && detail.kind != .radio)) {
                HStack {
                    Button("Back", action: backToList)
                    Text(detail.title).lineLimit(1).foregroundStyle(.tint)
                    Spacer()
                    PinButton(candidate, model: model)
                }
            }
            #if os(tvOS)
            if let sequence, sequence.count > 1 || detailRequest != nil {
                DetailControls(run: sequence, refocus: $refocus, move: advance, loading: pendingDetail != nil,
                               moreLabel: detailMoreLabel, load: requestMoreDetails)
            }
            #else
            if detailRequest != nil, sequence?.next == nil {
                if pendingDetail != nil { Text("Loading more…").foregroundStyle(.secondary) }
                else { Button(detailMoreLabel, action: requestMoreDetails) }
            }
            #endif
            #if os(iOS)
            if detail.kind == .mix || detail.kind == .radio {
                let parts = daily.map { CollectionArt(mix: $0).parts } ?? []
                PhonePlaylistTitle(session: session, pin: candidate,
                                   parts: parts.isEmpty ? model.gallery.art(detail.id).parts : parts,
                                   backTitle: playlistBackLabel, back: backToList, pinModel: model)
            } else if detail.hasCoverEditor {
                playlistHeading(detail)
            }
            #else
            if detail.hasCoverEditor {
                HStack {
                    CollectionCover(session: session, parts: model.gallery.art(detail.id).parts,
                                    side: television ? 106 : 54, pin: detail)
                    PlaylistCoverButton(session: session, pin: detail, tracks: tracks, expired: forget,
                                        changed: applyCover)
                }
            }
            if detail.hasCoverEditor { Button("Manage playlist") { managePlaylist(detail) } }
            WebDetail(url: session.webPage(detail), label: "Open in web app")
            #endif
            if source.isSmartPlaylist && !session.offlineOnly && !failed && (!loading || reloadingBoard) {
                smartRefresh(detail)
            }
            if detail.kind == .album {
                if let access, !session.offlineOnly {
                    AlbumMembership(session: session, access: access, pin: detail, expired: forget, changed: libraryChanged)
                        .id(detail.id + String(membershipRevision))
                }
                #if os(iOS)
                LibraryContent { self.phoneAlbum(candidate) }
                #else
                AlbumHeader(tracks: tracks, paged: next != nil, session: session, pin: detail, state: album, stars: $showRatings, versions: { editions = true },
                            transfers: { albumTransfers = $0 }) { go(tab, $0) }
                #endif
            } else if detail.kind == .artist {
                LibraryContent { self.artistHeader(detail) }
            } else if !phonePlaylistDetail, let station = detail.libraryRadio {
                Button(detail.kind == .genre ? language[.exploreGenreRadio] : detail.label + " radio") { go(tab, station) }
            }
            if detail.kind == .genre, let target = genreGuide(detail.key) {
                Button(language[.exploreGenre]) { guide = target }
            }
            if detail.kind == .radio && (!loading || reloadingBoard) && !failed {
                radioControls(detail)
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    @ViewBuilder private func radioControls(_ pin: Pin) -> some View {
        let start: () -> Void = {
            shuffling = nil
            player.startStation(Station(radio: pin), tracks: tracks, session: session)
            expanded = true
        }
        let newMix: () -> Void = {
            guard !loading else { return }
            if !tracks.isEmpty { model.rememberBatch(pin, songs: tracks) }
            refreshBoard()
        }
        if television { Text(pin.caption(language)).font(.caption).foregroundStyle(.secondary) }
        if let refreshNotice { Text(language[refreshNotice]).foregroundStyle(.secondary) }
        #if os(iOS)
        if tracks.isEmpty {
            Button(language[.mixRadioNew], action: newMix).listeningSecondary()
            Text(language[.exploreStationEmpty]).foregroundStyle(.secondary)
        } else {
            HStack {
                Button(action: start) {
                    Label(language[.exploreStationStart], systemImage: "radio")
                }.listeningPrimary()
                Spacer(minLength: 4)
                PhoneAlbumButton(label: language[.mixRadioNew], icon: "refresh_cw", action: newMix)
            }
            Text(language[.radioInfo]).font(.subheadline).foregroundStyle(.secondary)
            Divider()
            HStack(spacing: 4) {
                Text(language[tracks.count == 1 ? .queueOneTrack : .queueManyTracks]
                    .replacingOccurrences(of: "{n}", with: String(tracks.count))).font(.headline)
                Spacer(minLength: 0)
                PhoneAlbumButton(label: language[.radioPlayOnce], icon: "play") {
                    shuffling = nil
                    player.play(tracks, at: 0, session: session, next: more)
                }
                shuffleButton(tracks, query: more == nil ? nil : source, albumStyle: true)
                PhoneAlbumButton(label: language[.morePick], icon: "ellipsis_vertical") { offerTracks(tracks) }
            }
        }
        #else
        HStack {
            if !tracks.isEmpty { Button(language[.exploreStationStart], action: start) }
            Button(language[.mixRadioNew], action: newMix)
        }.font(.caption)
        Text(language[tracks.isEmpty ? .exploreStationEmpty : .radioInfo]).font(.caption).foregroundStyle(.secondary)
        #endif
    }

    @ViewBuilder private func homeResultShelves(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        homePins(metrics: metrics, split: split)
        ForEach(Array(visible.enumerated()), id: \.element.rawValue) { position, shelf in
            customSections(position)
            if let shortcut = shelf.shortcut {
                Button { openShortcut(shortcut) } label: {
                    HStack {
                        Text(model.layout.title(shelf, language))
                        Spacer()
                        Image(systemName: "chevron.right")
                    }.frame(minHeight: 44).contentShape(Rectangle())
                }
                #if os(iOS)
                .font(.headline).buttonStyle(.plain)
                #endif
            } else if requested == loadedShelves, model.displays[shelf.rawValue]?.preview != false,
                      let data = extras.historyFor(shelf), !data.listens.isEmpty {
                let anchor = "rows:" + shelf.title
                let style = model.displays[shelf.rawValue] ?? (shelf == .played ? ShelfDisplay.discovery(television: television) : nil)
                let title = !television && shelf == .listens && model.layout.titles[shelf] == nil
                    ? language[.savedPlayed] : model.layout.title(shelf, language)
                sectionHeading(title, shelf.rawValue, expandable: true)
                ListenShelf(session: session, model: model, data: data,
                            display: style.map { adaptiveDisplay($0, metrics: metrics, split: split) },
                            expanded: opened.contains(shelf.rawValue),
                            restoreID: restored?.shelf == anchor ? restored?.pinID : nil,
                            restored: { restored = nil }, listen: lookupListen)
                    .id(anchor)
            } else if shelf.discovery || (requested == loadedShelves && shelf.guidePreview && extras.guides(shelf).count == 1) {
                discoverySection(shelf, display: model.displays[shelf.rawValue], anchor: "rows:" + shelf.title,
                                 chart: extras.guides(shelf).first, metrics: metrics, split: split)
            } else { LibraryContent { self.homeSection(shelf, metrics: metrics, split: split) } }
        }
        customSections(visible.count)
    }

    @ViewBuilder private func discoverResultShelves(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        discoverRows(metrics: metrics, split: split)
        if !television { discoverShortcuts }
    }

    @ViewBuilder private func browseResultShelves(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        if television,
           let choices = CollectionSelection(picks) {
            Button { shuffling = nil; collections = choices } label: {
                Label("Select music", systemImage: "checkmark.circle")
            }.font(.caption)
        }
        #if os(iOS)
        if phonePlaylists || (phoneSearch && tab == .playlists) {
            if !picks.isEmpty { playlistGrid(metrics: metrics, split: split) }
        } else if let page = phoneLibraryPage ?? searchPage, page != .tracks, page != .favorites, !picks.isEmpty {
            phoneLibraryPicks(page, metrics: metrics, split: split)
        } else if phoneSearch && tab == .all {
            phoneLibraryHits
        } else { pickRows(picks) }
        #else
        if shelves { televisionCollections } else { pickRows(picks) }
        #endif
    }

    @ViewBuilder private func resultShelves(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        if let recentPlays {
            let anchor = "rows:" + HomeShelf.played.title
            ListenShelf(session: session, model: model, data: recentPlays, display: nil, expanded: true,
                        restoreID: restored?.shelf == anchor ? restored?.pinID : nil,
                        restored: { restored = nil }, listen: lookupListen)
        } else if home {
            LibraryContent { self.homeResultShelves(metrics: metrics, split: split) }
        } else if discover {
            LibraryContent { self.discoverResultShelves(metrics: metrics, split: split) }
        }
        else {
            LibraryContent { self.browseResultShelves(metrics: metrics, split: split) }
        }
    }

    @ViewBuilder private var resultExtras: some View {
        if home || (discover && !requested.isEmpty) {
            if loadingShelves { ProgressView(language[.homeLoadingSections]) }
            if !loadingShelves && requested == loadedShelves && !requested.isEmpty && !extras.unavailable.isEmpty {
                let names = extras.unavailable.map { home ? model.layout.title($0, language) : $0.label(language) }
                Text(language[.homeSectionFailure].replacingOccurrences(of: "{title}", with: names.joined(separator: ", ")))
                    .foregroundStyle(.secondary)
                Button(language[.homeRetrySections]) { reloadShelves(extras.unavailable) }
            }
            if home && model.layout.recent { sectionHeading(language[.savedAdded], ShelfDisplay.recent) }
        }
        if loading || failed, next == nil, tracks.isEmpty, !phonePlaylistDetail,
           let detail, let store = player.downloads {
            OfflineBatchButton(store: store, model: model, detail: detail) {
                player.play($0, at: 0, session: session)
            }
        }
    }

    @ViewBuilder private var resultState: some View {
        if failed {
            if smartLimit { Text("More than 10,000 matches. Narrow the rules to continue.") }
            #if os(iOS)
            if phoneSearch {
                PhoneSearchFailure(retry: { refresh() },
                                   downloads: player.downloads == nil ? nil : { openFiles(source.query) })
            } else { Button(language[.pinLoadRetry]) { refresh() } }
            #else
            Button(language[.pinLoadRetry]) { refresh() }
            #endif
            if next != nil, source.account?.usesClock == true {
                Text(language[refreshNotice ?? .homeExpiredPage]).foregroundStyle(.secondary)
                Button(language[.homeFirstPage], action: refreshBoard)
            }
            if !smartLimit, let list = model.layout.smart.first(where: { $0.pin.id == detail?.id }), let store = player.downloads {
                OfflineSmartButton(store: store, list: list) { player.play($0, at: 0, session: session) }
            }
            if let mix = model.layout.mixes.first(where: { $0.pin.id == detail?.id }), let store = player.downloads {
                OfflineMixButton(store: store, mix: mix) { player.play($0, at: 0, session: session) }
            }
            if player.downloads != nil && !phoneSearch {
                if source.searchable { Button("Search downloads") { openFiles(source.query) } }
                else { Button("Open downloads") { go(.downloads) } }
            }
        } else if loading && phonePlaylistDetail && source.isSmartPlaylist && !reloadingBoard {
            if let preview = smartPreview, preview.revision == revision {
                ProgressView("\(language[.savedLoading]) · \(preview.count)")
                ForEach(preview.tracks.indices, id: \.self) { index in
                    LoadingPlaylistRow(number: index + 1, track: preview.tracks[index])
                }
            } else { ProgressView(language[.savedLoading]) }
        } else if loading { ProgressView() }
        else if owned != nil && picks.isEmpty {
            Text(next == nil ? "No library releases of this type." : "Load more to check the remaining releases.")
                .foregroundStyle(.secondary)
        }
        else if detail?.kind == .mix && tracks.isEmpty {
            Text(language[.mixDailyEmpty]).foregroundStyle(.secondary)
            Button(language[.mixRefresh]) { refresh(reset: true) }
        }
        else if phoneLibraryPage == .favorites && tracks.isEmpty && next == nil {
            emptyFavorites
        }
        else if detail?.kind != .radio && !(phoneSearch && tab == .all && source.query.isEmpty) && !inlineCatalogSuppressesEmpty && recentPlays == nil && tracks.isEmpty && playlistOrder == nil && picks.isEmpty && visible.isEmpty && genreSuggestion == nil && !discover && (!home || model.layout.recent) {
            Text(detail?.kind == .artist ? "No matches in your library for " + source.artistSection.rawValue + "." :
                 tab == .all && detail == nil && source.query.isEmpty ? "Search artists, albums and tracks together." : source.query.isEmpty ?
                 language[.homeNoMusic] : language[.searchNoMatch])
                .foregroundStyle(.secondary)
        }
    }

    @ViewBuilder private func resultTracks(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        if tab == .all && detail == nil && !tracks.isEmpty { heading(phoneSearch ? (access == nil ? "Songs in your library" : "Songs on the server") : "Tracks") }
        if source.artistSection == .appearances && !tracks.isEmpty { heading("Guest tracks") }
        if detail?.kind == .artist && source.artistSection == .popularity && !tracks.isEmpty {
            Text("ListenBrainz top 50 first when available. Other songs stay in library order.")
                .font(.callout).foregroundStyle(.secondary)
        }
        if phoneArtist { Text("All songs").font(.headline).frame(maxWidth: .infinity, alignment: .leading).id("artist-songs") }
        if home, let rawDisplay = preview(ShelfDisplay.recent), !tracks.isEmpty {
            let display = adaptiveDisplay(rawDisplay, metrics: metrics, split: split)
            ShelfPreview(session: session, model: model, display: display,
                         picks: tracks.prefix(display.capacity).map { Pick($0.pin, "Recently added") },
                         songActions: shelfSongActions) { index in
                shuffling = nil
                player.play(tracks, at: index, session: session, next: more)
            }
        } else { LibraryContent { self.resultSongs(metrics: metrics, split: split) } }
    }

    private var inlineCatalogSuppressesEmpty: Bool {
        #if os(iOS)
        return inlineCatalogEnabled && (inlineCatalog.loading || inlineCatalog.hasResults)
        #else
        return false
        #endif
    }

    @ViewBuilder private var resultFooter: some View {
        if albumPin != nil && !loading && !failed && next == nil {
            #if os(tvOS)
            if completeAlbum, let pin = albumPin, let profile = album.profile {
                MissingAlbumTracks(session: session, player: player, pin: pin, profile: profile,
                                   library: tracks, expired: forget)
            }
            #endif
            AlbumFooter(notes: album.notes, tracks: tracks)
        }
        #if os(iOS)
        if inlineCatalogEnabled {
            let libraryArtistIds = Set(picks.compactMap { $0.pin.kind == .artist ? $0.pin.key : nil })
            InlineCatalogResults(
                session: session,
                player: player,
                catalog: inlineCatalog,
                query: source.query,
                tab: tab,
                display: searchResultDisplay,
                libraryArtistIds: libraryArtistIds,
                expired: forget,
                openArtist: { artist in initialArtist = artist; catalog = true },
                addRecording: { song in playlistTool = .recording(song) }
            )
        }
        #endif
    }

    @ViewBuilder private var yearBanner: some View {
        if let offer = model.yearOffer, offer.year > model.dismissedYear {
            #if os(iOS)
            HomeTicket(year: offer.year, open: { recap = offer.year }, dismiss: { model.dismissYear(offer.year) })
            #else
            HStack {
                Button { recap = offer.year } label: {
                    VStack(alignment: .leading) {
                        Text("Your Year " + String(offer.year)).bold()
                        Text("\(offer.plays) plays · \(offer.label)").font(.caption)
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
                Button("Dismiss") { model.dismissYear(offer.year) }.font(.caption)
            }
            #endif
        }
    }

    @ViewBuilder private var discoverHeader: some View {
        HStack {
            if television { heading(language[.discover]) } else { Text(language[.discover]).font(.title2.bold()).foregroundStyle(uiColors.heading) }
            Spacer()
            if television && (!loading || reloadingBoard) {
                PageAction(label: language[loading || loadingShelves ? .discoverRefresh : .refresh], icon: "refresh_cw", action: refreshBoard)
            }
            if television && model.canEdit { PageAction(label: language[.editCommand], icon: "pencil") { editing = true }.accessibilityLabel(language[.discoverEdit]) }
        }.font(.caption)
        if let discoverNotice { Text(discoverNotice).font(.caption).foregroundStyle(.secondary) }
        if mayOffer, let importPrompt {
            HistoryBanner(prompt: importPrompt, open: { historyOpen = true }, dismiss: model.dismissImport)
        }
        if television { discoverShortcuts }
    }

    @ViewBuilder private var discoverShortcuts: some View {
        let findGenre = !loading && model.discover.sections.contains(.genres) && !picks.contains(where: { $0.pin.kind == .genre })
        let links = model.discover.shortcuts
        let limit = findGenre ? 3 : 4
        if television && findGenre {
            FindGenre(rows: []) { guide = $0 }
        }
        if !television && links.count > limit {
            HStack {
                Text(language[.boardShortcuts]).font(.headline).foregroundStyle(uiColors.accent).accessibilityAddTraits(.isHeader)
                Spacer()
                Button { allDiscoverLinks.toggle() } label: {
                    Text(language[allDiscoverLinks ? .homeShowLess : .homeShowAll])
                        .font(.subheadline.weight(.semibold)).frame(minHeight: 44).contentShape(Rectangle())
                }
                .buttonStyle(.plain).foregroundStyle(uiColors.accent)
                .accessibilityLabel(language[allDiscoverLinks ? .homeShowLess : .homeShowAll] + " · " + language[.boardShortcuts])
            }
        }
        if !links.isEmpty || (!television && findGenre) {
            let gap: CGFloat = television ? 30 : 10
            let visibleLinks = links.prefix(television || allDiscoverLinks ? links.count : limit)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 320 : 130), spacing: gap)], spacing: gap) {
                if !television && findGenre { FindGenre(rows: []) { guide = $0 } }
                ForEach(visibleLinks, id: \.rawValue) { action in
                    #if os(tvOS)
                    Button { openShortcut(action) } label: {
                        Text(model.discover.label(action, language)).frame(maxWidth: .infinity, minHeight: 38)
                    }
                    #else
                    LibraryShortcut(label: model.discover.label(action, language), icon: action.shortcutGlyph) {
                        openShortcut(action)
                    }
                    #endif
                }
            }.font(.caption)
        }
    }

    private func openShortcut(_ block: DiscoverBlock) {
        switch block {
        case .week: weekly = .week
        case .further: weekly = .further
        case .later: weekly = .later
        case .past: weekly = .past
        case .year: recap = 0
        case .settings: weeklySettings = true
        case .playlist: playlistChoices = nil; playlistDiscovery = true
        case .charts: chartStart = .popular; chartPeriod = .month; exploring = true
        case .byEar: byEar = ByEarVisit(seed: soundSeed ?? player.current)
        case .taste: taste = true
        case .requests: requests = true
        default: break
        }
    }

    @ViewBuilder private func discoverRows(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let sections = model.discover.rows(picks, guides, extras: requested == loadedShelves ? extras : HomePicks(), phone: !television)
        if sections.isEmpty && discoverNotice == nil && !loading && !failed && (requested.isEmpty || (!loadingShelves && requested == loadedShelves && extras.unavailable.isEmpty)) {
            Text(language[.discoverEmpty]).foregroundStyle(.secondary)
        }
        ForEach(sections) { row in
            let rawDisplay = model.discover.displays[row.block] ??
                (row.block.recommendation == nil ? nil : ShelfDisplay.discovery(television: television))
            let display = rawDisplay.map { adaptiveDisplay($0, metrics: metrics, split: split) }
            let name = "rows:" + row.id
            let title = row.block == .albums ? row.title : model.discover.label(row.block, language)
            if row.block == .genres { FindGenre(rows: row.rows) { guide = $0 } }
            if let feature = row.block.preview {
                discoverySection(feature, display: rawDisplay, anchor: name, customName: model.discover.titles[row.block],
                                 metrics: metrics, split: split)
            } else if let shelf = row.block.recommendation, row.guides.count == 1 {
                discoverySection(shelf, display: rawDisplay, anchor: name, chart: row.guides.first,
                                 customName: model.discover.titles[row.block], metrics: metrics, split: split)
            } else {
                if display != nil { sectionHeading(title, row.id, expandable: true) }
                if let display, !opened.contains(row.id) {
                    ShelfPreview(session: session, model: model, display: display, picks: row.rows,
                                 guides: row.guides, restoreID: restored?.shelf == name ? restored?.pinID : nil,
                                 restored: { restored = nil }, songActions: shelfSongActions) { index in
                        if row.guides.isEmpty { choose(row.rows, at: index, shelf: name, neighbors: Array(row.rows.prefix(display.capacity))) }
                        else { guide = row.guides[index] }
                    }.id(name)
                } else if !row.guides.isEmpty {
                    if row.guides.count == 1, let one = row.guides.first, one.title == row.title {
                        if display == nil { heading(title) }
                        HStack {
                            if let tile = one.items.first(where: { $0.tile != nil })?.tile {
                                AlbumThumbnail(session: session, id: "", side: television ? 100 : 56, tile: tile)
                            }
                            musicRow(one.hint, "Browse") { guide = one }
                        }
                    } else { suggestions(row.guides, title, showTitle: display == nil) }
                } else if shelves {
                    televisionGroup(title, row.rows, showTitle: display == nil, rowID: row.id)
                } else {
                    if display == nil { heading(title) }
                    pickRows(row.rows, showTitle: false, group: row.id)
                }
            }
        }
    }

    @ViewBuilder private func weeklyShelfUpdate(_ build: WeeklyRefresh, summary: String, hasPicks: Bool) -> some View {
        let active = boardVisible && !loading && !loadingShelves && player.downloads?.online != false
        if let notice = weeklyNotice, notice.build === build {
            if notice.label == .showNewPicks {
                Button(language[.showNewPicks]) { reloadShelves([.week]) }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
                    .disabled(!active)
            } else {
                Text(language[notice.label]).font(.caption).foregroundStyle(.secondary)
            }
        } else {
            Text(summary).font(.caption).foregroundStyle(.secondary).task(id: active ? build : nil) {
                guard active else { return }
                do {
                    let page = try await build.settled(session, language: language)
                    guard !Task.isCancelled, extras.previews[.week]?.weeklyRefresh === build, !session.offlineOnly else { return }
                    if let page, !hasPicks {
                        extras = extras.replacingWeek(build, with: page)
                    } else {
                        weeklyNotice = (build, page == nil ? .discoverStillUpdating : .showNewPicks)
                    }
                } catch DNError.signedOut { if !Task.isCancelled { forget() } }
                catch { /* A hidden shelf resumes its remaining checks on return. */ }
            }
        }
    }

    @ViewBuilder private func discoverySection(_ shelf: HomeShelf, display: ShelfDisplay?, anchor: String,
                                               chart: DiscoverGuide? = nil, customName: String? = nil,
                                               metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let style = adaptiveDisplay(display ?? .discovery(television: television), metrics: metrics, split: split)
        let current = requested == loadedShelves && periods[shelf] == loadedPeriods[shelf]
        let data = chart?.preview(capacity: style.capacity) ?? (current ? extras.previews[shelf] : nil)
        let label = customName ?? (home ? model.layout.titles[shelf] : nil) ?? shelf.titleFor(style.period, language: language)
        let headingID = "heading:" + anchor
        let open: () -> Void = {
            if television {
                restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks, next: next, queueExtent: queueExtent,
                                      shelf: headingID, pinID: "", guide: nil, releasePages: [], owned: nil)
            }
            if let chart { guide = chart }
            if shelf == .told { choices = "" }
            if shelf == .groups { taste = true }
            if let tab = shelf.weekly { weekly = tab }
            if let section = shelf.explore { chartStart = section; chartPeriod = style.period; exploring = true }
        }
        if !television {
            Button(action: open) {
                HStack {
                    Text(label).font(.headline).foregroundStyle(uiColors.text)
                    Spacer()
                    AppGlyph(name: "chevron_right").frame(width: 20, height: 20).foregroundStyle(uiColors.muted)
                }.frame(minHeight: 44).contentShape(Rectangle())
            }.buttonStyle(.plain).accessibilityLabel(language[.homeShowAll] + " · " + label).accessibilityAddTraits(.isHeader)
        } else {
            // Up and Down follow the current column. A trailing-only action
            // can be skipped entirely between the shortcuts and the cards.
            Button(action: open) {
                HStack {
                    Text(label).font(.headline)
                    Spacer()
                    Text(language[.homeShowAll]).font(.caption)
                    Image(systemName: "chevron.right").font(.caption)
                }.frame(maxWidth: .infinity).contentShape(Rectangle())
            }.accessibilityLabel(language[.homeShowAll] + " · " + label)
                .focused($homeLinkFocus, equals: headingID)
                .id(headingID)
                .task(id: restored?.shelf) {
                    guard restored?.shelf == headingID else { return }
                    await Task.yield()
                    guard !Task.isCancelled else { return }
                    homeLinkFocus = headingID
                    restored = nil
                }
        }
        if let data, style.preview {
            let summary = data.summary(language)
            if let build = data.weeklyRefresh {
                weeklyShelfUpdate(build, summary: summary, hasPicks: !data.cards.isEmpty)
            } else if !summary.isEmpty {
                Text(summary).font(.caption).foregroundStyle(.secondary)
            } else if data.cards.isEmpty {
                Text(language[.emptyGuide]).font(.caption).foregroundStyle(.secondary)
            }
            // Pass the value from this player observer, so joining or leaving
            // a Jam updates all visible cards without a subscription per tile.
            let canPreview = player.listeningAlong == nil && !session.offlineOnly && player.downloads?.online != false
            ShelfPreview(session: session, model: model, display: style, picks: [],
                         restoreID: restored?.shelf == anchor ? restored?.pinID : nil, restored: { restored = nil },
                         cards: data.cards, refreshingCards: loadingShelves || !refreshShelves.isEmpty,
                         discovery: (player, forget, canPreview)) { index in
                let card = data.cards[index]
                if television {
                    restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks, next: next, queueExtent: queueExtent,
                                          shelf: anchor, pinID: card.returnKey(index), guide: nil, releasePages: [], owned: nil)
                }
                if shelf == .told { choices = card.preference ?? "" }
                if shelf == .groups { groupFirst = card.preference; taste = true }
                selectedPick = card.weekly
                weekly = shelf.weekly
                if !television, let entry = card.guide?.items.first, let pin = entry.local,
                   !entry.canPlay, entry.recommendation == nil {
                    go(tab, pin, shelf: anchor)
                } else { guide = card.guide }
            }.id(anchor)
        }
    }

    private func preview(_ id: String) -> ShelfDisplay? {
        opened.contains(id) ? nil : model.displays[id]
    }

    @ViewBuilder private func sectionHeading(_ title: String, _ id: String, expandable: Bool = false) -> some View {
        if expandable || model.displays[id] != nil {
            let expanded = opened.contains(id)
            Button {
                if expanded { opened.remove(id) } else { opened.insert(id) }
            } label: {
                #if os(iOS)
                HStack {
                    Text(title)
                    Spacer()
                    Image(systemName: expanded ? "chevron.up" : "chevron.down")
                        .accessibilityLabel(language[expanded ? .homeShowLess : .homeShowAll])
                }.frame(minHeight: 44).contentShape(Rectangle())
                #else
                Text(title + " · " + language[expanded ? .homeShowLess : .homeShowAll])
                #endif
            }.font(.headline).frame(maxWidth: .infinity, alignment: .leading)
            #if os(iOS)
            .buttonStyle(.plain)
            #endif
        } else { heading(title) }
    }

    @ViewBuilder private func homeSection(_ shelf: HomeShelf, metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let name = "rows:" + shelf.title
        let label = !television && shelf == .added && model.layout.titles[shelf] == nil ? language[.savedAdded] : model.layout.title(shelf, language)
        let all = picks.filter { $0.shelf == shelf.title }
        let charts = requested == loadedShelves ? extras.guides(shelf) : []
        let chartDisplay: ShelfDisplay? = shelf.guidePreview || (!television && shelf == .added) ? .discovery(television: television) : nil
        let hasMore = requested == loadedShelves && extras.continuation(shelf) != nil
        let custom = model.displays[shelf.rawValue] != nil || chartDisplay != nil
        let preview = model.displays[shelf.rawValue]?.preview != false
        let linked = shelf.headingSource(source.artistScope, preview: preview && !all.isEmpty)
        let controls = linked != nil || custom || hasMore || all.first?.pin.kind == .track || all.count > ShelfDisplay.standard
        let rows = controls && !custom && !opened.contains(shelf.rawValue) ? shelf.standardPreview(all) : all
        if let linked {
            Button { browseList(linked, anchor: shelf.anchor) } label: {
                HStack {
                    Text(label)
                    Spacer()
                    Image(systemName: "chevron.right")
                }.font(.headline).frame(minHeight: 44).contentShape(Rectangle())
            }
            #if os(iOS)
            .buttonStyle(.plain)
            #endif
            .focused($homeLinkFocus, equals: shelf.anchor)
            .id(shelf.anchor)
            .task(id: restored?.shelf) {
                guard restored?.shelf == shelf.anchor else { return }
                await Task.yield()
                guard !Task.isCancelled else { return }
                if television { homeLinkFocus = shelf.anchor }
                restored = nil
            }
        } else if controls { sectionHeading(label, shelf.rawValue, expandable: true) }
        if !controls && (!rows.isEmpty || !charts.isEmpty) { heading(label) }
        if linked == nil && opened.contains(shelf.rawValue), all.first?.pin.kind == .track {
            shelfActions(shelf, songs: extras.songs(shelf))
        }
        if linked != nil && (!preview || (all.isEmpty && charts.isEmpty)) {
            if preview && !loadingShelves && requested == loadedShelves && headings == loadedHeadings && extras.emptyPreview(shelf) {
                Text(language[extras.historyFor(shelf)?.note ?? .emptyGuide]).foregroundStyle(.secondary)
            }
        } else if !opened.contains(shelf.rawValue), let rawDisplay = model.displays[shelf.rawValue] ?? chartDisplay {
            let display = adaptiveDisplay(rawDisplay, metrics: metrics, split: split)
            ShelfPreview(session: session, model: model, display: display, picks: rows,
                         guides: charts,
                         restoreID: restored?.shelf == name ? restored?.pinID : nil,
                         restored: { restored = nil }, songActions: shelfSongActions) { index in
                if !charts.isEmpty { guide = charts[index] }
                else { choose(rows, at: index, shelf: name, neighbors: Array(rows.prefix(display.capacity))) }
            }.id(name)
        } else if !charts.isEmpty { suggestions(charts, shelf.title, showTitle: false) }
        else if shelves { televisionGroup(shelf.title, rows, showTitle: false) }
        else { pickRows(rows, showTitle: false) }
        if linked == nil && hasMore && opened.contains(shelf.rawValue) {
            let action: InterfaceLabel = pageError == shelf ? .homeRetryShelf : paging == shelf ? .homeLoadingShelf : .homeLoadShelf
            Button(language[action].replacingOccurrences(of: "{title}", with: label)) {
                guard paging == nil, !loadingShelves else { return }
                pageError = nil
                paging = shelf
            }
            .focused($focusedPager, equals: shelf)
            .disabled(!television && (paging != nil || loadingShelves))
        }
    }

    @ViewBuilder private func shuffleButton(_ songs: [Track], query: BrowseSource?, shelf: HomeShelf? = nil,
                                            albumStyle: Bool = false, artistStyle: Bool = false) -> some View {
        let cancel = shuffling.map { $0.shelf == shelf } ?? false
        let retry = shuffleError.map { $0.shelf == shelf } ?? false
        let label = language[cancel ? .homeShuffleCancel : retry ? .homeShuffleRetry : .shuffle]
        let action: () -> Void = {
            shuffleError = nil
            shuffling = nil
            if cancel { return }
            if let query { shuffling = ShuffleRequest(source: query, shelf: shelf, play: player.requestPlay()) }
            else { player.playShuffled(songs, session: session) }
        }
        #if os(iOS)
        if artistStyle {
            Button(action: action) {
                HStack(spacing: 4) {
                    AppGlyph(name: cancel ? "x" : retry ? "refresh_cw" : "shuffle").frame(width: 17, height: 17)
                    Text(cancel || retry ? label : language[.shuffleAll])
                }.font(.subheadline.bold()).padding(.horizontal, 10).frame(minHeight: 44)
                    .foregroundStyle(uiColors.text).phoneSurface(uiColors.raised, in: Capsule(), role: .control)
            }.buttonStyle(.plain)
        } else if albumStyle {
            PhoneAlbumButton(label: label, icon: cancel ? "x" : retry ? "refresh_cw" : "shuffle", action: action)
        } else { Button(label, action: action) }
        #else
        Button(label, action: action)
        #endif
    }

    @ViewBuilder private func shelfActions(_ shelf: HomeShelf, songs: [Track]) -> some View {
        if !songs.isEmpty {
            let next = extras.continuation(shelf)
            HStack(spacing: television ? 28 : 8) {
                Button(language[.play]) { shuffling = nil; player.play(songs, at: 0, session: session, next: next) }
                if songs.count > 1 || next != nil {
                    shuffleButton(songs, query: extras.shuffleSource(shelf), shelf: shelf)
                }
                Button(language[.morePick]) { offerTracks(songs) }
            }.font(.caption)
        }
    }

    private func activatePin(_ pin: Pin) {
        pinPlayback = nil
        shuffling = nil
        // Catalog IDs identify Discover pages, never local tracks or playback plans.
        if pin.catalogOnly {
            if pin.catalogAlbum != nil { pinnedCatalogAlbum = pin }
            else if let artist = pin.catalogArtist { initialArtist = artist; catalog = true }
            return
        }
        if pinsActive, player.downloads?.online != false, player.listeningAlong == nil,
           let plan = model.layout.playbackPlan(pin) {
            pinPlayback = PinPlayback(plan: plan, play: player.requestPlay())
        } else if let song = pin.directTrack { player.play([song], at: 0, session: session) }
        else { browsePin(pin) }
    }

    private func playPin() async {
        guard let request = pinPlayback, request.message == .pinPreparing else { return }
        let plan = request.plan
        let songs: [Track]?
        do { songs = try await plan.load(session) }
        catch DNError.signedOut {
            if !Task.isCancelled, pinPlayback?.play == request.play { forget() }
            return
        } catch { songs = nil }
        guard !Task.isCancelled, pinPlayback?.play == request.play else { return }
        guard pinsActive, player.acceptPlay(request.play), model.layout.playbackPlan(plan.pin) == plan,
              player.listeningAlong == nil, player.downloads?.online != false else {
            pinPlayback = nil
            return
        }
        guard let songs, !songs.isEmpty else {
            pinPlayback?.message = songs == nil ? .pinLoadError : .pinNoSongs
            return
        }
        if let mix = plan.mix {
            if player.downloads != nil { model.rememberMix(mix, songs: songs) }
        } else {
            model.rememberBatch(plan.pin, songs: songs)
        }
        pinPlayback?.songs = songs
        pinPlayback?.message = nil
        if plan.mix == nil && plan.pin.kind == .radio {
            player.startStation(Station(radio: plan.pin), tracks: songs, session: session)
        } else {
            player.play(songs, at: 0, session: session)
        }
    }

    private func browsePin(_ pin: Pin, batch: [Track]? = nil) {
        let display = preview(ShelfDisplay.pins)
        let shown = model.layout.pins.prefix(display?.capacity ?? model.layout.pins.count)
        go(tab, pin, shelf: shelves || display != nil ? "pins" : "item:pins", neighbors: Array(shown))
        if let batch, source.detail == pin {
            tracks = batch
            loading = false
            restoredRevision = revision
        }
    }

    @ViewBuilder private var pinPlaybackStatus: some View {
        if let result = pinPlayback {
            let pin = result.plan.pin
            if let songs = result.songs {
                PinBatchActions(title: pin.title, browse: { browsePin(pin, batch: songs) }, close: { pinPlayback = nil })
            } else {
                HStack(spacing: television ? 24 : 8) {
                    if let message = result.message {
                        Text(language[message].replacingOccurrences(of: "{title}", with: pin.title))
                    }
                    Button(language[result.message == .pinPreparing ? .cancel : .close]) { pinPlayback = nil }
                }.font(.subheadline)
            }
        }
    }

    private func customSections(_ position: Int) -> some View {
        let sections = model.filters.onBoard(true).filter { section in
            guard let slot = section.home else { return false }
            return requested.prefix(slot.after).filter { visible.contains($0) }.count == position
        }
        return ForEach(sections) { item in
            FilteredShelf(session: session, model: model, player: player, section: item, home: true,
                          revision: revision + board.revision, focus: restored?.shelf == item.key ? restored?.pinID : nil,
                          restored: { restored = nil }, expired: forget, browse: { browseSection(item) }, songActions: shelfSongActions) { pin, neighbors in
                go(tab, pin, shelf: item.key, neighbors: neighbors)
            }.id(item.key)
        }
    }

    private func openDownloadedHome() {
        downloadedBoard.reset()
        savedHome = true
        refresh(reset: true)
    }

    private var shelfSongActions: ShelfSongActions {
        ShelfSongActions(player: player) { track in
            shuffling = nil
            actions = track
        }
    }

    @ViewBuilder private func homePins(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let pins = model.layout.pins
        #if os(tvOS)
        HStack {
            if pins.isEmpty { heading(language[.homePinned]) }
            else { sectionHeading(language[.homePinned], ShelfDisplay.pins) }
            if model.canEdit && (!requested.isEmpty || model.layout.recent || model.filters.contains(where: { $0.home != nil }) || pinCoverRefresh != nil) {
                PageAction(label: language[.homeRefreshButton], icon: "refresh_cw", action: refreshBoard)
                .disabled(loading || loadingShelves)
            }
            if model.canEdit {
                PageAction(label: language[.savedEditHome], icon: "pencil") { editing = true }
                    .font(.caption).focused($pinShortcut, equals: .edit)
                if model.canPin && !pins.isEmpty {
                    Button(language[.pinArrange]) { arrangingPins = true; editing = true }
                        .font(.caption).focused($pinShortcut, equals: .pins)
                        .prefersDefaultFocus(returnToPins, in: pinTools)
                }
            } else if !model.canEdit && !loading { Button(language[.pinRetry]) { refresh(reset: true) } }
        }
        .focusScope(pinTools)
        .task(id: returnToPins) {
            // A cancelled draft remounts the whole shelf. Wait for the focus
            // targets before moving the remote back to its originating button.
            guard returnToPins else { return }
            await Task.yield()
            guard !Task.isCancelled, !editing else { return }
            pinShortcut = model.canPin && !pins.isEmpty ? .pins : .edit
            returnToPins = false
        }
        #else
        if !model.canEdit && !loading {
            HStack {
                Spacer()
                Button(language[.pinRetry]) { refresh(reset: true) }
            }
        }
        #endif
        if reloadingBoard, let refreshNotice { Text(language[refreshNotice]).font(.caption).foregroundStyle(.secondary) }
        if homeBuild != nil || homeDiscoverBuild != nil {
            Text(language[.pinUpdating]).font(.caption).foregroundStyle(.secondary)
        }
        if television && player.downloads != nil {
            Button("Downloaded only", action: openDownloadedHome).font(.caption)
        }
        #if os(iOS)
        if !pins.isEmpty {
            HStack {
                sectionHeading(language[.homePinned], ShelfDisplay.pins)
                if model.canPin {
                    Button { arrangingPins = true; editing = true } label: {
                        Label(language[.pinArrange], systemImage: "slider.horizontal.3")
                            .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                    }.buttonStyle(.plain).foregroundStyle(.tint).layoutPriority(1)
                }
            }
        }
        #endif
        pinPlaybackStatus
        if model.canEdit && !model.canPin {
            Text(language[.pinUnavailable]).font(.caption).foregroundStyle(.secondary)
        } else if model.layout.pins.isEmpty {
            if television || requested.isEmpty && !model.layout.recent && !model.filters.contains(where: { $0.home != nil }) {
                Text(language[.pinHint]).font(.caption).foregroundStyle(.secondary)
            }
        } else if let rawDisplay = preview(ShelfDisplay.pins) {
            let display = adaptiveDisplay(rawDisplay, metrics: metrics, split: split)
            ShelfPreview(session: session, model: model, display: display,
                         picks: pins.prefix(display.capacity).map { Pick($0, "Pinned") },
                         restoreID: restored?.shelf == "pins" ? restored?.pinID : nil,
                         restored: { restored = nil }, songActions: shelfSongActions) { index in activatePin(pins[index]) }.id("pins")
        } else if shelves {
            TelevisionShelf(session: session, picks: pins.map { Pick($0, "Pinned") },
                            model: model, showPin: false, songActions: shelfSongActions,
                            restoreID: restored?.shelf == "pins" ? restored?.pinID : nil,
                            restored: { restored = nil }) { _, pin in
                activatePin(pin)
            }.id("pins")
        } else {
            ForEach(pins) { pin in
                HStack {
                    if let tile = pin.catalogTile {
                        AlbumThumbnail(session: session, id: "", tile: tile)
                    } else if pin.kind == .artist {
                        AlbumThumbnail(session: session, id: pin.key, artist: pin)
                    } else if pin.kind == .album {
                        AlbumThumbnail(session: session, id: pin.key)
                    } else if let track = pin.directTrack {
                        AlbumThumbnail(session: session, id: track.albumId)
                    } else {
                        CollectionCover(session: session, parts: model.gallery.art(pin.id).parts, side: 48, pin: pin)
                    }
                    musicRow(pin.title, pin.caption(language, includeKind: true)) { activatePin(pin) }
                }.id("item:pins:" + pin.id)
            }
        }
    }

    private func choose(_ rows: [Pick], at position: Int, shelf: String, neighbors: [Pick]) {
        guard rows.indices.contains(position) else { return }
        let pick = rows[position]
        guard pick.pin.directTrack != nil else {
            openCollection(pick, shelf: shelf, neighbors: neighbors)
            return
        }
        shuffling = nil
        let more = visible.first(where: { $0.title == pick.shelf }).flatMap { extras.continuation($0) }
        if let selection = shelfSong(rows, at: position, loaded: picks, next: more) {
            player.play(selection.tracks, at: selection.index, session: session, next: selection.next)
        }
    }

    private func openCollection(_ pick: Pick, shelf: String, neighbors: [Pick]) {
        shuffling = nil
        let candidates = home ? extras.stations : guides
        if home || tab == .discover, detail == nil, pick.pin.kind == .radio, let match = candidates.first(where: { $0.station?.id == pick.pin.id }) {
            guide = match
            return
        }
        if pick.pin.kind == .genre, discover || (home && pick.shelf == HomeShelf.genres.title),
           let target = genreGuide(pick.pin.key) {
            guide = target
            return
        }
        go(tab, pick.pin, shelf: shelf, neighbors: neighbors.map(\.pin))
        if source.detail == pick.pin, let selected = pick.dailyMixPage {
            tracks = selected.tracks
            daily = selected.mix
            playlistOrder = nil
            loading = false
            restoredRevision = revision
            if player.downloads != nil { model.rememberBatch(pick.pin, songs: tracks) }
        }
    }

    private var visible: [HomeShelf] {
        home ? extras.sections(requested) : []
    }

    @ViewBuilder private func suggestions(_ recommendations: [DiscoverGuide], _ title: String, showTitle: Bool = true) -> some View {
        if !recommendations.isEmpty {
            if showTitle { heading(title) }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 28 : 12) {
                    ForEach(recommendations.indices, id: \.self) { index in
                        Button(recommendations[index].title) { guide = recommendations[index] }
                    }
                }.padding(television ? 26 : 4)
            }.font(.caption).preserveHorizontalScroll()
        }
    }

    @ViewBuilder private func televisionGroup(_ name: String, _ rows: [Pick], showTitle: Bool = true, rowID: String? = nil) -> some View {
        let anchor = "rows:" + (rowID ?? name)
        if showTitle { heading(name.isEmpty ? tab.rawValue.capitalized : name) }
        shelfCards(rows, anchor: anchor).id(anchor)
    }

    private func shelfCards(_ rows: [Pick], anchor: String) -> TelevisionShelf {
        let restoreID: String? = restored?.shelf == anchor ? restored?.pinID : nil
        var shelf = TelevisionShelf(session: session, picks: rows, model: model, songActions: shelfSongActions,
                                    restoreID: restoreID, restored: { restored = nil }) { index, _ in
            choose(rows, at: index, shelf: anchor, neighbors: rows)
        }
        shelf.playMix = { tracks in player.play(tracks, at: 0, session: session) }
        #if os(tvOS)
        if tab == .playlists { shelf.manage = { pin in managePlaylist(pin) } }
        #endif
        return shelf
    }

    private var televisionCollections: some View {
        let groups = Dictionary(grouping: picks, by: \.shelf)
        var seen = Set<String>()
        let names = picks.map(\.shelf).filter { seen.insert($0).inserted }
        return ForEach(names, id: \.self) { name in
            televisionGroup(name, groups[name] ?? [])
        }
    }

    #if os(iOS)
    private var phoneLibraryHits: some View {
        let display = searchResultDisplay
        let results = picks
        let names = results.reduce(into: [String]()) { if !$0.contains($1.shelf) { $0.append($1.shelf) } }
        return ForEach(names, id: \.self) { name in
            let anchor = "item:rows:" + name
            let rows = results.filter { $0.shelf == name }
            Text(name).font(.headline).frame(maxWidth: .infinity, alignment: .leading)
            PageRows(display: display) {
                ForEach(rows, id: \.pin.id) { pick in
                    PhoneLibraryHit(session: session, model: model, pin: pick.pin, display: display, open: {
                        openCollection(pick, shelf: anchor, neighbors: rows)
                    }).selectCollection(results, pin: pick.pin).id(anchor + ":" + pick.pin.id)
                }
            }
        }
    }
    #endif

    private func pickRows(_ picks: [Pick], showTitle: Bool = true, group: String? = nil) -> some View {
        ForEach(picks.indices, id: \.self) { index in
            let pick = picks[index]
            let anchor = "item:rows:" + (group ?? pick.shelf)
            if showTitle && (index == 0 || picks[index - 1].shelf != pick.shelf) { heading(pick.shelf) }
            HStack(spacing: 24) {
                if pick.pin.isCollection {
                    CollectionCover(session: session,
                        parts: pick.art.parts.isEmpty ? model.gallery.art(pick.pin.id).parts : pick.art.parts, side: 48, pin: pick.pin)
                }
                if pick.pin.kind == .artist { AlbumThumbnail(session: session, id: pick.pin.key, artist: pick.pin) }
                if pick.pin.kind == .album { AlbumThumbnail(session: session, id: pick.pin.key) }
                if let track = pick.pin.directTrack { AlbumThumbnail(session: session, id: track.albumId) }
                let description = pick.subtitle
                musicRow(pick.pin.title, pick.mix?.summary(language) ?? (pick.tracks.isEmpty ? description : "\(pick.tracks.count) in your library")) {
                    choose(picks, at: index, shelf: anchor, neighbors: showTitle ? picks.filter { $0.shelf == pick.shelf } : picks)
                }
                #if os(iOS)
                .selectCollection(picks, at: index, enabled: !home && !discover)
                #endif
                #if os(tvOS)
                if tab == .playlists && pick.pin.hasCoverEditor {
                    Button { managePlaylist(pick.pin) } label: { Image(systemName: "ellipsis").frame(minWidth: 44, minHeight: 44) }
                        .accessibilityLabel("Manage " + pick.pin.title)
                }
                #endif
                PinButton(player.downloads == nil ? pick.pin : pick.pin.remembering(pick.tracks), model: model)
            }.id(anchor + ":" + pick.pin.id + (pick.pin.kind == .track ? ":" + String(index) : ""))
        }
    }

    #if os(iOS)
    private var missingTracksExpiration: (() -> Void)? {
        guard completeAlbum else { return nil }
        return { forget() }
    }

    private func phoneAlbum(_ pin: Pin) -> some View {
        PhoneAlbumHeader(session: session, pin: pin, state: album, stars: $showRatings, model: model, player: player,
                         turnCover: account.albumTurn.cover(for: pin, revision: revision), tracks: tracks, paged: next != nil, serverPlays: serverPlays,
                         missingTracksExpired: missingTracksExpiration,
                         shuffle: { songs, natural in
            shuffleButton(songs, query: natural && more != nil && !home ? source : nil, albumStyle: true)
        }, action: { action in
            shuffling = nil
            switch action {
            case .back: backToList()
            case .settings: settings = true
            case .queue: quickQueue = true
            case .editions: editions = true
            case .transfers(let group): albumTransfers = group
            case .open(let target): go(tab, target)
            case .song(let track): actions = track
            case .play(let songs, let position, let natural):
                player.play(songs, at: position, session: session, next: natural ? more : nil)
            case .select(let songs): phoneSelection.activate(songs)
            case .playlist(let songs): playlistTool = .add(songs)
            case .downloads(let draft): downloadDraft = draft
            case .cancelShuffle: shuffleError = nil
            }
        }).id(pin.id)
    }
    #endif

    @ViewBuilder private func resultSongs(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        if !editingPlaylist, let pin = detail, pin.kind == .playlist, !session.offlineOnly, player.downloads?.online != false,
           let playlistOrder, playlistOrder.contains(where: { slot in
               if case .missing(let track) = slot { return track.mayReview }
               return false
           }) {
            Button { playlistTool = .missing(pin) } label: {
                Label("Review missing songs", systemImage: "music.note.list")
            }.frame(minHeight: 44)
        }
        #if os(iOS)
        if albumPin != nil {
            if next != nil && !loading && !failed { Button("Load more") { refresh() } }
        } else if editingPlaylist, let doc = currentPlaylist, doc.canEdit {
            PhonePlaylistEditRows(document: doc, order: playlistOrder, done: { editingPlaylist = false },
                                  edit: { changePlaylist(doc, change: $0) }).id(doc.pin.id)
        } else if let detail, detail.hasCoverEditor {
            playlistSongs(currentPlaylist?.pin ?? detail)
        } else { songRows(tracks, metrics: metrics, split: split) }
        #else
        songRows(tracks, metrics: metrics, split: split)
        #endif
    }

    private var emptyFavorites: some View {
        let filtered = !source.query.isEmpty || source.hasLibraryFilters || source.account != nil
        return VStack(spacing: 8) {
            AppGlyph(name: "heart").frame(width: 36, height: 36).foregroundStyle(.tint)
            Text(filtered ? "No matching favorites" : "No favorites yet").font(.headline)
            if filtered {
                Button("Show all favorites") {
                    search = ""
                    quickFilters = false
                    filterArtists(source.artistScope, rules: SmartRules(), clearGroup: true, clearOrder: true)
                }
            } else {
                Text("Tap the heart on a song to save it here.").font(.subheadline).foregroundStyle(.secondary)
            }
        }.frame(maxWidth: .infinity).padding(.vertical, 36)
    }

    private var phoneLibraryPage: LibraryBlock? {
        guard !television, !phoneSearch, detail == nil, source.section == nil else { return nil }
        return LibraryPages.categories.first { $0.destination == tab }
    }

    #if os(iOS)
    private func categoryHeader(_ page: LibraryBlock) -> some View {
        HStack(spacing: 6) {
            PhoneAlbumButton(label: language[.back], icon: "chevron_left", raised: false) {
                if source.returnHome { leaveSection() } else { go(.collection) }
            }
            Menu {
                ForEach(Destination.library.filter { $0 != tab }, id: \.self) { destination in
                    let block = LibraryBlock.allCases.first { $0.destination == destination }
                    Button(block.map { language[$0.heading] } ?? language[.savedAll]) { go(destination) }
                }
                if player.downloads != nil {
                    Button(language[.downloads]) { go(.downloads) }
                    Button(language[.searchDownloads]) { openFiles(search) }
                }
                Button(language[.discoverYear]) { recap = 0 }
                Button(language[.playQueue]) { quickQueue = true }
            } label: {
                HStack(spacing: 6) {
                    AppGlyph(name: page.directoryGlyph).frame(width: 20, height: 20)
                    Text(language[page.heading]).font(.title2.bold()).foregroundStyle(uiColors.accent).lineLimit(1)
                        .minimumScaleFactor(0.8)
                    Image(systemName: "chevron.down").font(.caption)
                }.frame(minHeight: 44)
            }.buttonStyle(.plain).accessibilityHint(language[.sortCategory]).accessibilityAddTraits(.isHeader)
            Spacer(minLength: 0)
        }
    }

    private func categoryCommands(_ page: LibraryBlock) -> some View {
        let rows = tracks
        return PhoneCategoryCommands(session: session, player: player, layout: model.layout, title: language[page.heading],
            picks: picks, tracks: rows, next: more, expired: forget, cancelShuffle: { shuffling = nil }) {
                shuffleButton(rows, query: more == nil ? nil : source, albumStyle: true)
            } filter: {
                categoryFilter(page)
            } options: {
                categoryOptions(page, rows: rows)
            }
            .id(selectionRoute)
    }

    @ViewBuilder private func categoryFilter(_ page: LibraryBlock) -> some View {
        let filtered = source.hasLibraryFilters || source.account != nil || (page == .artists && source.artistScope != .albums)
        let title = filtered ? "Filtered · Edit" : "Filter and sort"
        if page == .genres {
            Menu {
                Picker("Minimum track count", selection: $genreMinimum) {
                    ForEach([0, 2, 5, 10, 25, 50, 100], id: \.self) { minimum in
                        Text(minimum == 0 ? "Any track count" : "\(minimum)+ tracks").tag(minimum)
                    }
                }
            } label: {
                AppGlyph(name: "filter").frame(width: 20, height: 20)
                    .foregroundStyle(genreMinimum > 0 ? uiColors.accent : uiColors.text).frame(width: 44, height: 44)
                    .phoneSurface(uiColors.phoneRaised, in: Circle(), role: .control)
            }.accessibilityLabel("Filter genres")
                .accessibilityValue(Text(genreMinimum == 0 ? "Any track count" : "\(genreMinimum)+ tracks"))
        } else if page == .artists {
            Menu {
                ForEach(ArtistScope.allCases, id: \.self) { scope in
                    Button { filterArtists(scope) } label: {
                        if scope == source.artistScope { Label(scope.label(language), systemImage: "checkmark") }
                        else { Text(scope.label(language)) }
                    }
                }
                if dnFilters == .available {
                    Button("DN smart filter") { dnDraft = source.account ?? source.initialAccountRules }
                } else if dnFilters == .retry { Button("Retry DN filters") { dnFilters = .checking } }
            } label: {
                AppGlyph(name: "filter").frame(width: 20, height: 20)
                    .foregroundStyle(filtered ? uiColors.accent : uiColors.text).frame(width: 44, height: 44)
                    .phoneSurface(uiColors.phoneRaised, in: Circle(), role: .control)
            }.accessibilityLabel(Text(title)).accessibilityValue(Text(source.artistScope.label(language)))
        } else if source.supportsAccountFilter && (phoneTrackFilters || dnFilters == .available || dnFilters == .retry) {
            PhoneAlbumButton(label: title, icon: "filter", active: filtered || quickFilters) {
                categorySearching = false
                search = source.query
                if phoneTrackFilters { quickFilters.toggle() }
                else if dnFilters == .retry { dnFilters = .checking }
                else { dnDraft = source.account ?? source.initialAccountRules }
            }
        }
    }

    @ViewBuilder private func categoryOptions(_ page: LibraryBlock, rows: [Track]) -> some View {
        let display = model.library.pages[page]
        if !rows.isEmpty {
            Button("Add to Up Next") { shuffling = nil; player.enqueue(rows, placement: .upNext, session: session) }
            if !session.offlineOnly { Button("Add to playlist") { playlistTool = .add(rows) } }
            Button("Select tracks") { phoneSelection.activate(rows) }
        }
        if model.canEdit && page != .genres {
            Divider()
            Button { model.togglePageGrid(page) } label: {
                Label(display.grid ? "List view" : "Grid view", systemImage: display.grid ? "list.bullet" : "square.grid.2x2")
            }
            if display.grid { gridColumnPicker(page) }
            Toggle("Compact rows", isOn: Binding(get: { display.density == .compact },
                set: { model.setPageCompact(page, compact: $0) }))
        }
        if let draft = source.devicePlaylist {
            Button("Save as smart playlist") { smartInitial = draft; smart = true }
        }
    }

    private var searchPage: LibraryBlock? {
        guard phoneSearch, tab != .playlists else { return nil }
        return LibraryPages.categories.first { $0.destination == tab }
    }

    // Search inherits the Library page until the listener edits this scope.
    private var searchDisplayKey: String? {
        model.storageKey.map { $0 + ".search.display." + tab.rawValue }
    }

    private var searchResultDisplay: ShelfDisplay {
        let saved: ShelfDisplay? = searchDisplayKey.flatMap { key in
            searchDisplayOverrides[key] ?? UserDefaults.standard.string(forKey: key).flatMap { ShelfDisplay($0) }
        }
        return model.library.pages.searchDisplay(for: tab, saved: saved, largeText: searchTextSize.isAccessibilitySize)
    }

    private func updateSearchDisplay(_ change: (inout ShelfDisplay) -> Void) {
        guard let key = searchDisplayKey else { return }
        var display = searchResultDisplay
        change(&display)
        searchDisplayOverrides[key] = display
        UserDefaults.standard.set(display.encoded, forKey: key)
    }

    @ViewBuilder private var searchResultOptions: some View {
        if searchDisplayKey != nil {
            Menu("Result display") {
                let display = searchResultDisplay
                if tab != .genres {
                    Picker("Display", selection: Binding(get: { display.grid }, set: { grid in
                        updateSearchDisplay { $0.grid = grid }
                    })) {
                        Text("Grid").tag(true)
                        Text("List").tag(false)
                    }
                    if display.grid {
                        Picker("Grid columns", selection: Binding(get: { display.columns }, set: { count in
                            updateSearchDisplay { $0.resize(count) }
                        })) {
                            ForEach(1...6, id: \.self) { count in Text(String(count)).tag(count) }
                        }.pickerStyle(.menu)
                    }
                }
                Toggle("Compact rows", isOn: Binding(get: { display.density == .compact }, set: { compact in
                    updateSearchDisplay { $0.density = compact ? .compact : .normal }
                }))
            }
        }
        if let page = searchPage {
            let sort = source.librarySort
            Menu(language[.sortMenu] + " · " + sort.title(language)) {
                ForEach(source.sortChoices(serverPlaysAvailable == true), id: \.self) { field in
                    Button(field == sort.field ? sort.title(language) : language[field.heading]) {
                        restored = nil
                        source = source.withSort(field == sort.field ? sort.reversed : LibrarySort(field))
                        refresh(reset: true)
                    }
                }
            }
            if page == .artists {
                Picker("Artists", selection: Binding(get: { source.artistScope }, set: { filterArtists($0) })) {
                    ForEach(ArtistScope.allCases, id: \.self) { option in Text(option.label(language)).tag(option) }
                }.pickerStyle(.menu)
            }
            if source.filterable && source.account == nil {
                Button("Track filters") { filtering = true }
            }
            if source.supportsAccountFilter && dnFilters == .available && !source.hasLibraryFilters {
                Button(source.account == nil ? "DN smart filter" : "Edit DN filter") {
                    dnDraft = source.account ?? source.initialAccountRules
                }
            }
            if source.supportsAccountFilter && dnFilters == .retry {
                Button("Retry DN filters") { dnFilters = .checking }
            }
            if source.account != nil {
                Button("Clear filter") { filterArtists(source.artistScope, clearGroup: true) }
            }
            if canSaveFilter && !source.filterable { Button("Save filters as section") { sectionDraft = FilteredSection(fromSource: source) } }
            if canSaveAccountPlaylist {
                Button("Save as smart playlist") { smart = true }
            } else if let draft = source.devicePlaylist {
                Button("Save as smart playlist") { smartInitial = draft; smart = true }
            }
            Divider()
        }
        if tab == .playlists { Button("New playlist") { creatingPlaylist = true } }
        if !tracks.isEmpty { Toggle("Song actions", isOn: $searchSongActions) }
    }

    private func gridColumnPicker(_ page: LibraryBlock) -> some View {
        Picker("Grid columns", selection: Binding(get: { model.library.pages[page].columns },
                                                   set: { model.setPageColumns(page, count: $0) })) {
            ForEach(1...6, id: \.self) { count in Text(String(count)).tag(count) }
        }.pickerStyle(.menu)
    }

    #if os(iOS)
    private func adaptiveDisplay(_ base: ShelfDisplay, metrics: AdaptiveLayoutMetrics?, split: Bool) -> ShelfDisplay {
        guard let metrics, metrics.isTabletLayout, base.grid else { return base }
        let collapsed = isTabletRailCollapsed(metrics: metrics)
        let target = metrics.adaptiveColumns(splitActive: split, railExpanded: !collapsed)
        guard base.columns < target else { return base }
        var next = base
        next.resize(target)
        return next
    }
    #else
    private func adaptiveDisplay(_ base: ShelfDisplay, metrics: AdaptiveLayoutMetrics?, split: Bool) -> ShelfDisplay {
        base
    }
    #endif

    private func phoneLibraryPicks(_ page: LibraryBlock, metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let rows = picks
        let display = adaptiveDisplay(phoneSearch ? searchResultDisplay : model.library.pages[page],
                                      metrics: metrics, split: split)
        return PhoneLibraryPicks(session: session, model: model,
                          display: display, picks: rows,
                          remember: player.downloads != nil, open: { index in
            let pick = rows[index]
            choose(rows, at: index, shelf: "item:rows:" + pick.shelf, neighbors: rows.filter { $0.shelf == pick.shelf })
        })
    }

    private func phoneLibraryTracks(_ rows: [Track], page: LibraryBlock, metrics: AdaptiveLayoutMetrics?, split: Bool) -> some View {
        let display = adaptiveDisplay(phoneSearch ? searchResultDisplay : model.library.pages[page],
                                      metrics: metrics, split: split)
        return PhoneLibraryTracks(session: session, display: display, tracks: rows,
                           current: rows.playingRow(in: player.queue, at: player.index), subtitle: { track in
            let detail = album.subtitle(track, album: nil, stars: stars)
            guard let count = serverPlays[track.id] else { return detail }
            return (count == 1 ? "1 server play" : "\(count) server plays") + " · " + detail
        }, play: { index in
            shuffling = nil
            player.play(rows, at: index, session: session, next: more)
        }, action: { track in
            shuffling = nil
            actions = track
        })
    }

    private var playlistBackLabel: String {
        if history.last?.fromSmart == true { return language[.pinBackSmart] }
        if fromSearch { return language[.pinBackSearch] }
        if tab == .home { return language[.pinBackHome] }
        if tab == .playlists { return language[.pinBackPlaylists] }
        if tab == .discover && detail?.kind == .mix { return language[.pinBackDiscover] }
        return language[.back]
    }

    @ViewBuilder private var playlistOptions: some View {
        if model.canEdit && model.library.pages[.playlists].grid {
            gridColumnPicker(.playlists)
        }
        Button("Mix Builder") { builder = .library }
        if player.downloads != nil {
            Button("Search downloads") { openFiles(search) }
            Button("Downloads") { go(.downloads) }
        }
        Button("Your Year") { recap = 0 }
        ForEach(Destination.library.filter { $0 != .playlists }, id: \.self) { category in
            Button(navigationLabel(category)) { go(category) }
        }
    }

    private func playlistGrid(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let display = phoneSearch ? PhonePlaylistDisplay() : playlistDisplay
        let page = adaptiveDisplay(phoneSearch ? searchResultDisplay : model.library.pages[.playlists],
                                   metrics: metrics, split: split)
        return PhonePlaylistGrid(session: session, model: model, picks: picks, display: display,
                          remember: player.downloads != nil, open: { pick, rows in
            openCollection(pick, shelf: "item:rows:Playlists", neighbors: rows)
        }, editSmart: editSmartPlaylist, player: player, expired: forget, page: page)
    }

    private func smartEditor(_ pin: Pin, close: @escaping () -> Void) -> SmartPlaylists {
        SmartPlaylists(session: session, model: model, player: player, initial: nil,
                       expired: forget, select: { _ in }, open: { _ in }, target: pin,
                       changed: smartChanged, close: close)
    }

    @ViewBuilder private func playlistActions(_ pin: Pin, shown: [Track], open: Binding<Bool>,
                                               editingSmart: Binding<Bool>) -> some View {
        if model.canPin {
            Button { model.toggle(pin) } label: {
                Label(language[model.layout.contains(pin) ? .unpinHome : .pinHome], systemImage: "pin")
            }
        }
        if let doc = currentPlaylist, doc.canEdit, !doc.entries.isEmpty {
            Button {
                open.wrappedValue = false
                editingPlaylist = true
            } label: { Label("Edit tracks", systemImage: "list.bullet.indent") }
        } else if pin.kind == .smart || pin.kind == .localSmart {
            Button { editingSmart.wrappedValue = true } label: {
                Label("Edit smart playlist", systemImage: "pencil")
            }
        }
        WebDetail(url: session.webPage(pin), label: "Open playlist in web app") { open.wrappedValue = false }
        PlaylistCoverButton(session: session, pin: pin, tracks: tracks, expired: forget, changed: applyCover)
        if currentPlaylist?.canShare == true {
            Button { open.wrappedValue = false; playlistTool = .sharing(pin, leave: false) } label: {
                Label(language[.sharePlaylist], systemImage: "person.2")
            }
        }
        if pin.kind == .playlist, !session.offlineOnly, player.downloads?.online != false {
            Button { open.wrappedValue = false; playlistTool = .export(pin) } label: {
                Label(language[.exportPlaylist], systemImage: "square.and.arrow.down")
            }
        }
        if account.remembered, let owner = model.storageKey {
            PlaylistActionButton(owner: owner, pin: pin)
        }
        if let radio = pin.libraryRadio {
            Button { open.wrappedValue = false; go(tab, radio) } label: { Label("Playlist radio", systemImage: "radio") }
        }
        if !shown.isEmpty {
            PhonePlaylistQueueActions(online: !session.offlineOnly) { action in
                open.wrappedValue = false
                shuffling = nil
                switch action {
                case .select: phoneSelection.activate(shown)
                case .next: player.enqueue(shown, placement: .next, session: session)
                case .upNext: player.enqueue(shown, placement: .upNext, session: session)
                case .end: player.enqueue(shown, placement: .end, session: session)
                case .playlist: playlistTool = .add(shown)
                }
            }
        }
        if let store = player.downloads, !tracks.isEmpty {
            if !shown.isEmpty { DownloadControl(store: store, tracks: shown, browseAction: true) }
            if let collection = DownloadCollection(pin) {
                CollectionAction(store: store, source: collection, browseAction: true) { open.wrappedValue = false; downloadDraft = $0 }
            }
        }
        if source.isSmartPlaylist {
            SmartDeleteAction(pin: pin, session: session, model: model, online: player.downloads?.online != false,
                              expired: forget) { deletion in
                open.wrappedValue = false
                deleteSmartPlaylist(pin, deletion)
            }
        }
        if currentPlaylist?.canLeave == true {
            Divider()
            Button { open.wrappedValue = false; playlistTool = .sharing(pin, leave: true) } label: {
                Label(language[.leavePlaylist], systemImage: "rectangle.portrait.and.arrow.right")
            }
        }
        if let doc = currentPlaylist, doc.canDelete {
            Divider()
            DeletePlaylistButton(name: doc.pin.title) {
                open.wrappedValue = false
                changePlaylist(doc, change: .delete)
            }
        }
    }

    private var playlistRefreshAction: (() -> Void)? {
        guard source.isSmartPlaylist, !session.offlineOnly, !failed, !loading || reloadingBoard else { return nil }
        return { refreshBoard() }
    }

    private func playlistSongs(_ pin: Pin) -> some View {
        let fallback: OfflineBatchButton?
        if (loading || failed) && next == nil && tracks.isEmpty, let store = player.downloads {
            fallback = OfflineBatchButton(store: store, model: model, detail: pin) {
                player.play($0, at: 0, session: session)
            }
        } else { fallback = nil }
        return PhonePlaylistSongs(session: session, player: player, order: playlistOrder, unavailable: unavailableRow, tracks: tracks, paged: next != nil, downloads: player.downloads,
                                  fallback: fallback,
                                  queue: player.queue, playingIndex: player.index,
                                  refresh: playlistRefreshAction, refreshing: loading,
                                  play: { songs, index, natural in
            shuffling = nil
            player.play(songs, at: index, session: session, next: natural ? more : nil)
        }, more: { track in shuffling = nil; actions = track },
           actions: { playlistActions(pin, shown: $0, open: $1, editingSmart: $2) },
           smartEditor: { open in smartEditor(pin) { open.wrappedValue = false } },
           shuffle: playlistShuffle).id(pin.id)
    }

    private func playlistShuffle(_ songs: [Track]) -> some View {
        Button {
            shuffling = nil
            shuffleError = nil
            player.playShuffled(songs, session: session)
        } label: {
            HStack(spacing: 5) {
                AppGlyph(name: "shuffle").frame(width: 18, height: 18)
                Text("Shuffle")
            }.font(.body.weight(.semibold)).padding(.horizontal, 10).frame(minHeight: 44)
                .foregroundStyle(uiColors.text)
                .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
                .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(uiColors.line))
        }.buttonStyle(.plain)
    }

    private func phoneTransport(_ tracks: [Track], actionsLabel: String) -> some View {
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                PlaylistPlayButton { shuffling = nil; player.play(tracks, at: 0, session: session) }
                playlistShuffle(tracks)
                Spacer(minLength: 0)
                PageAction(label: actionsLabel, icon: "ellipsis_vertical") { offerTracks(tracks) }
            }
            HStack {
                PhoneAlbumButton(label: "Play", icon: "play", active: true) {
                    shuffling = nil; player.play(tracks, at: 0, session: session)
                }
                shuffleButton(tracks, query: nil, albumStyle: true)
                Spacer()
                PageAction(label: actionsLabel, icon: "ellipsis_vertical") { offerTracks(tracks) }
            }
        }
    }
    #endif

    private func songTransport(_ tracks: [Track]) -> some View {
        HStack {
            if !phoneArtist {
                Button("Play") { shuffling = nil; player.play(tracks, at: 0, session: session, next: more) }
                shuffleButton(tracks, query: more != nil && !home ? source : nil)
            }
            Button { offerTracks(tracks) } label: {
                Label("More for \(tracks.count) tracks", systemImage: "ellipsis.circle")
                    .labelStyle(.iconOnly)
            }
            if detail?.kind != .mix || daily == nil {
                Text(tracks.count == 1 ? "1 track" : "\(tracks.count) tracks").lineLimit(1).foregroundStyle(.secondary)
            }
            Spacer()
        }.font(.caption)
    }

    @ViewBuilder private func songRows(_ tracks: [Track], metrics: AdaptiveLayoutMetrics? = nil, split: Bool = false) -> some View {
        if (!phoneSearch || searchSongActions) && !tracks.isEmpty && (television || albumPin == nil) {
            #if os(iOS)
            if detail?.kind == .mix, daily != nil { phoneTransport(tracks, actionsLabel: "Mix actions") }
            else if tab == .downloads && detail == nil { phoneTransport(tracks, actionsLabel: "More for \(tracks.count) tracks") }
            else if !phoneCategory && detail?.kind != .radio { songTransport(tracks) }
            #else
            songTransport(tracks)
            #endif
        }
        if !phoneSearch || searchSongActions, let store = player.downloads, !tracks.isEmpty, tab != .downloads || detail != nil {
            DownloadControl(store: store, tracks: tracks, browseAction: phoneLibraryPage == .favorites)
            if let detail, let source = DownloadCollection(detail) {
                CollectionAction(store: store, source: source) { downloadDraft = $0 }
            }
        }
        if detail?.kind == .mix, let daily {
            mixRows(daily)
        } else if shelves && !tracks.isEmpty {
            TelevisionShelf(session: session, picks: tracks.map { Pick($0.pin, home ? "Recently added" : "Tracks") },
                            model: model, showPin: false, songActions: shelfSongActions) { index, _ in
                player.play(tracks, at: index, session: session, next: more)
            }
        } else {
            #if os(iOS)
            if detail?.kind == .radio || (phoneSearch && tab == .all) {
                phoneLibraryTracks(tracks, page: .tracks, metrics: metrics, split: split)
            } else if let page = phoneLibraryPage ?? searchPage, page == .tracks || page == .favorites {
                phoneLibraryTracks(tracks, page: page, metrics: metrics, split: split)
            } else { regularSongRows(tracks) }
            #else
            regularSongRows(tracks)
            #endif
        }
        if next != nil && !loading && !failed { Button("Load more") { refresh() } }
    }

    @ViewBuilder private func regularSongRows(_ tracks: [Track]) -> some View {
        let current = tracks.playingRow(in: player.queue, at: player.index)
        if detail?.kind == .playlist, let playlistOrder {
            ForEach(playlistOrder.indices, id: \.self) { position in
                switch playlistOrder[position] {
                case .missing(let entry):
                    unavailableRow(entry, position: position)
                case .playable(let index):
                    if tracks.indices.contains(index) {
                        regularSong(tracks, index: index, current: current, position: position)
                    }
                }
            }
        } else {
            ForEach(tracks.indices, id: \.self) { index in
                regularSong(tracks, index: index, current: current, position: nil)
            }
        }
    }

    private func unavailableRow(_ entry: MissingPlaylistTrack, position: Int) -> UnavailablePlaylistRow {
        UnavailablePlaylistRow(session: session, player: player, entry: entry, position: position, expired: forget)
    }

    @ViewBuilder private func regularSong(_ tracks: [Track], index: Int, current: Int?, position: Int?) -> some View {
        let track = tracks[index]
        HStack(spacing: !television && albumPin != nil ? 8 : 24) {
            let active = current == index
            if albumPin != nil && !album.flames.isEmpty { FlameIcon(tier: album.flames[track.id]) }
            let title = albumPin == nil ? track.title : album.title(track, index: index)
            let subtitle = tab == .downloads && detail == nil ? DownloadSearch.songDetail(track) :
                source.artistSection == .appearances ? track.albumTitle + " · " + track.artistName :
                album.subtitle(track, album: albumPin, stars: stars)
            let marks = tab == .downloads && detail == nil ? player.downloads?.feedback.summary(track.id) ?? "" :
                serverPlays[track.id].map { $0 == 1 ? "1 server play" : "\($0) server plays" } ?? ""
            musicRow(position.map { String($0 + 1) + "  " + title } ?? title, marks.isEmpty ? subtitle : marks + " · " + subtitle, active: active) {
                shuffling = nil
                player.play(tracks, at: index, session: session, next: more)
            }
            #if os(iOS)
            .selectSong(tracks, at: index, local: tab == .downloads && detail == nil)
            #else
            .contextMenu {
                Button("Select tracks") { shuffling = nil; selection = TrackSelection(tracks, start: index) }
            }
            #endif
            #if os(iOS)
            if albumPin != nil {
                PhoneAlbumButton(label: "More for " + track.title, icon: "ellipsis_vertical", raised: false) {
                    shuffling = nil; actions = track
                }
            } else { Button("More") { shuffling = nil; actions = track } }
            #else
            Button("More") { shuffling = nil; actions = track }
            #endif
        }
    }

    @ViewBuilder private func mixRows(_ mix: DailyMix) -> some View {
        let current = mix.tracks.playingRow(in: player.queue, at: player.index)
        let available = !session.offlineOnly && !player.preferences.offlineOnly &&
            player.downloads?.online != false && player.listeningAlong == nil
        let artwork = mix.entries.contains { $0.tile != nil }
        Text(mix.summary(language)).font(.caption).foregroundStyle(.secondary)
        ForEach(mix.entries.indices, id: \.self) { position in
            let entry = mix.entries[position]
            let anchor = "mix:" + String(position)
            let stacked = !television && entry.queueIndex == nil
            let layout = stacked ? AnyLayout(VStackLayout(alignment: .leading, spacing: 6)) :
                AnyLayout(HStackLayout(spacing: television ? 24 : 8))
            layout {
                HStack(spacing: television ? 18 : 10) {
                    if artwork {
                        let side: CGFloat = television ? 76 : 46
                        if let tile = entry.tile, !session.offlineOnly && !player.preferences.offlineOnly && player.downloads?.online != false {
                            AlbumThumbnail(session: session, id: "", side: side, tile: tile)
                                .clipShape(RoundedRectangle(cornerRadius: 8)).accessibilityHidden(true)
                        } else {
                            Image(systemName: "music.note").frame(width: side, height: side)
                                .background(uiColors.surface, in: RoundedRectangle(cornerRadius: 8)).accessibilityHidden(true)
                        }
                    }
                    if let index = entry.queueIndex {
                        musicRow(entry.title, entry.subtitle(language), active: current == index) {
                            shuffling = nil
                            player.play(mix.tracks, at: index, session: session)
                        }
                        #if os(iOS)
                        .selectSong(mix.tracks, at: index)
                        #else
                        .contextMenu {
                            Button("Select tracks") { shuffling = nil; selection = TrackSelection(mix.tracks, start: index) }
                        }
                        #endif
                    } else {
                        VStack(alignment: .leading, spacing: 4) {
                            Text(entry.title).font(.headline).lineLimit(2)
                            Text(entry.subtitle(language)).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            if let reason = entry.reason {
                                Text(reason).font(.caption).foregroundStyle(.secondary).lineLimit(2)
                            }
                        }.frame(maxWidth: .infinity, alignment: .leading)
                    }
                }.frame(maxWidth: .infinity, alignment: .leading)
                HStack(spacing: television ? 24 : 8) {
                    if television && available, let song = entry.request { mixRequest(song) }
                    if available, let sample = entry.sample {
                        MixSampleButton(session: session, player: player, sample: sample, expired: forget, onCard: true)
                            .frame(width: television ? 220 : (stacked ? 104 : 44))
                    }
                    Group {
                        if let index = entry.queueIndex {
                            #if os(iOS)
                            PhoneAlbumButton(label: "More for " + entry.title, icon: "ellipsis_vertical", raised: false) {
                                shuffling = nil; actions = mix.tracks[index]
                            }
                            #else
                            ShelfSongMenu(actions: shelfSongActions, track: mix.tracks[index], compact: true).id(mix.tracks[index].id)
                            #endif
                        } else if let album = entry.localAlbum {
                            Button("Album") { go(tab, album, shelf: anchor) }
                                .accessibilityLabel("Open " + entry.album)
                                .focused($homeLinkFocus, equals: anchor)
                                .task(id: restored?.anchor) {
                                    guard restored?.anchor == anchor else { return }
                                    await Task.yield()
                                    if !Task.isCancelled { homeLinkFocus = anchor; restored = nil }
                                }
                        } else if let item = entry.details {
                            CatalogDetails(session: session, player: player, item: item, expired: forget, label: "Album")
                        }
                    }.frame(width: television ? 180 : nil, alignment: .trailing)
                    if stacked && available, let song = entry.request { mixRequest(song) }
                }
            }.id(anchor)
        }
    }

    private func mixRequest(_ song: CatalogRecording) -> some View {
        SongRequestButton(session: session, player: player, song: song, receipts: $mixReceipts, expired: forget)
            .id(song.id)
    }

    private func heading(_ title: String) -> some View {
        Text(title).font(.headline).foregroundStyle(uiColors.heading).frame(maxWidth: .infinity, alignment: .leading)
    }

    private func musicRow(_ title: String, _ subtitle: String, active: Bool = false,
                          play: @escaping () -> Void) -> some View {
        Button(action: play) {
            HStack {
                if active { Image(systemName: "waveform") }
                VStack(alignment: .leading, spacing: 4) {
                    let face: Font.Design = theme.style?.typeface == "serif" ? .serif : .default
                    Text(title).font(.system(.headline, design: face)).lineLimit(1)
                    Text(subtitle).font(.system(.caption, design: face)).opacity(0.75).lineLimit(1)
                }.frame(maxWidth: .infinity, alignment: .leading)
            }
        }.accessibilityAddTraits(active ? .isSelected : [])
    }

    #if os(iOS)
    private var widgetActionTarget: some View {
        WidgetActionTarget(player: player) {
            quickQueue = false
            playerPane(.playing)
        }
    }

    private var playlistActionTarget: some View {
        PlaylistActionTarget(owner: model.storageKey) { pin in
            let target = pin.kind == .localSmart ? model.layout.smart.first { $0.pin.id == pin.id }?.pin : pin
            guard let target else { return }
            history = []
            search = ""
            expanded = false
            source = BrowseSource(.playlists, artistScope: source.artistScope)
            go(.playlists, target, replaceCopy: true)
        }
        .background { widgetActionTarget }
        .task(id: phase == .active && model.storageKey != nil && !session.offlineOnly &&
              pendingSong == nil && !libraryOnly && actions == nil && !catalog) {
            guard phase == .active, model.storageKey != nil, !session.offlineOnly,
                  !libraryOnly, pendingSong == nil, actions == nil, !catalog,
                  WidgetActions.shared.sink != nil, let link = SharedSongInbox.pending() else { return }
            // Reuse the normal confirmation. The extension never makes a DN request.
            quickQueue = false
            expanded = false
            go(.all)
            search = link
            pendingSong = link
        }
    }
    #endif

    private func editSmartPlaylist(_ pin: Pin) {
        guard pin.kind == .smart || pin.kind == .localSmart else { return }
        smartTarget = pin
        #if os(tvOS)
        smart = true
        #endif
    }

    #if os(tvOS)
    private func managePlaylist(_ pin: Pin) {
        if pin.kind == .playlist { playlistTool = .manage(pin) }
        else { editSmartPlaylist(pin) }
    }
    #else
    private var currentPlaylist: PlaylistDocument? {
        guard !loading, !failed, !session.offlineOnly, player.downloads?.online != false,
              let playlistDocument, playlistDocument.pin.id == detail?.id else { return nil }
        return playlistDocument
    }

    private var playlistRemoval: PlaylistRemoval? {
        guard let doc = currentPlaylist, doc.canEdit, playlistWrite == nil else { return nil }
        return PlaylistRemoval(document: doc, tracks: tracks, order: playlistOrder) { changePlaylist(doc, change: $0) }
    }

    private func playlistHeading(_ detail: Pin) -> some View {
        let rename: ((String) -> Void)?
        if let doc = currentPlaylist, doc.canRename, !editingPlaylist {
            rename = { changePlaylist(doc, change: .rename($0)) }
        } else { rename = nil }
        return PhonePlaylistTitle(session: session, pin: currentPlaylist?.pin ?? detail,
                                  parts: model.gallery.art(detail.id).parts,
                                  backTitle: playlistBackLabel, back: backToList, rename: rename,
                                  artworkTracks: tracks, expired: forget, changed: applyCover)
    }

    private func deleteSmartPlaylist(_ pin: Pin, _ deletion: SmartDeletion) {
        guard playlistWrite == nil, detail?.id == pin.id else { return }
        let owner = model.storageKey
        playlistWrite = Task { @MainActor in
            defer { playlistWrite = nil }
            do {
                switch deletion {
                case let .local(list):
                    guard list.pin.id == pin.id, model.canSaveSmart, model.layout.smart.contains(list) else {
                        playlistProblem = "Playlist changed. Reopen it before editing."
                        return
                    }
                    model.removeSmart(list)
                    guard !model.layout.smart.contains(where: { $0.id == list.id }) else {
                        playlistProblem = "Couldn’t delete this playlist from the device."
                        return
                    }
                    if let store = player.downloads { await store.rememberMatches(list, songs: []) }
                case let .account(list):
                    guard list.pin.id == pin.id, list.editable, !session.offlineOnly else { return }
                    try await session.deleteAccountList(list)
                }
                guard !Task.isCancelled, owner == model.storageKey else { return }
                let viewing = detail?.id == pin.id
                invalidatePlaylist(pin)
                reconcilePlaylist(pin, true)
                if viewing { backToList() }
            } catch DNError.signedOut { if !Task.isCancelled { forget() } }
            catch {
                guard !Task.isCancelled, owner == model.storageKey, detail?.id == pin.id else { return }
                playlistProblem = error is PlaylistChanged
                    ? "Playlist changed. Reopen it before editing."
                    : "Couldn’t confirm the change. Check DroppedNeedle before trying again."
            }
        }
    }

    private func changePlaylist(_ before: PlaylistDocument, change: PlaylistChange) {
        guard playlistWrite == nil, currentPlaylist == before else { return }
        let origin = revision
        let owner = model.storageKey
        playlistWrite = Task { @MainActor in
            defer { playlistWrite = nil }
            do {
                let result = try await session.changePlaylistPage(before, change: change)
                guard !Task.isCancelled, owner == model.storageKey else { return }
                let pin = result?.playlistDocument?.pin ?? before.pin
                invalidatePlaylist(pin)
                if result == nil, let owner {
                    let key = "playlistDestination." + owner
                    if UserDefaults.standard.string(forKey: key) == pin.key { UserDefaults.standard.removeObject(forKey: key) }
                }
                if let result { model.rememberArt([], detail: pin, songs: result.tracks) }
                let viewing = detail?.id == pin.id
                reconcilePlaylist(pin, result == nil)
                guard viewing else { return }
                guard let result else { backToList(); return }
                guard revision == origin else { refresh(reset: true); return }
                playlistDocument = result.playlistDocument
                playlistOrder = result.playlistOrder
                tracks = result.tracks
                if result.playlistDocument?.canEdit != true || result.playlistDocument?.entries.isEmpty == true {
                    editingPlaylist = false
                }
            } catch DNError.signedOut { if !Task.isCancelled { forget() } }
            catch {
                guard !Task.isCancelled, owner == model.storageKey else { return }
                invalidatePlaylist(before.pin)
                guard detail?.id == before.pin.id, revision == origin else { return }
                editingPlaylist = false
                playlistDocument = nil
                playlistProblem = error is PlaylistChanged
                    ? "The playlist changed. Reload to see the latest tracks before editing again."
                    : "Couldn’t confirm the change. Reload to check DroppedNeedle before trying again."
            }
        }
    }

    private func invalidatePlaylist(_ pin: Pin) {
        board.invalidate(.playlists)
        visits = visits.filter {
            $0.value.source.destination != .playlists && $0.value.source.destination != .all &&
            $0.value.source.detail?.id != pin.id
        }
        for i in history.indices {
            let parent = history[i].source
            if parent.destination == .playlists || parent.destination == .all || parent.isHome || parent.detail?.id == pin.id {
                history[i].reload = true
            }
        }
    }
    #endif

    private func closeSmart() {
        smart = false
        smartInitial = nil
        smartTarget = nil
    }

    private func smartChanged(_ pin: Pin, _ deleted: Bool) {
        #if os(iOS)
        invalidatePlaylist(pin)
        #else
        visits = visits.filter { $0.value.source.destination != .playlists }
        for i in history.indices {
            let parent = history[i].source
            if parent.destination == .playlists || parent.isHome { history[i].reload = true }
        }
        #endif
        if smartTarget?.id == pin.id && deleted { closeSmart() }
        if detail?.id == pin.id {
            if deleted { backToList() }
            else {
                source = BrowseSource(tab, detail: pin, query: source.query, artistScope: source.artistScope)
                refresh(reset: true)
            }
        } else if detail == nil && (tab == .playlists || home || tab == .all) { refresh(reset: true) }
    }

    private func reconcilePlaylist(_ pin: Pin, _ deleted: Bool) {
        #if os(iOS)
        if let owner = model.storageKey, PlaylistActions.shared.links(owner).contains(pin) {
            PlaylistActions.shared.update(pin, owner: owner, remove: deleted)
        }
        #endif
        model.reconcilePlaylist(pin, deleted: deleted)
        if detail?.id == pin.id {
            source = BrowseSource(tab, detail: deleted ? nil : pin, query: source.query, artistScope: source.artistScope)
        }
    }

    private func applyCover(_ result: Pick) {
        visits = visits.filter { $0.value.source.destination != .playlists }
        model.rememberArt([result])
        board.invalidate(.playlists)
        for i in history.indices {
            let rows = history[i].picks
            guard rows.contains(where: { $0.pin.id == result.pin.id }) else { continue }
            history[i].picks = rows.map { item in
                item.pin.id == result.pin.id ? item.replacingArt(result.art) : item
            }
        }
    }

    private func closePlaylist(_ dirty: Bool) {
        playlistTool = nil
        playlistEdited(dirty)
    }

    private func playlistEdited(_ dirty: Bool) {
        if dirty { visits = visits.filter { $0.value.source.destination != .playlists } }
        if dirty { board.invalidate(.playlists) }
        if dirty && (tab == .playlists || tab == .all || detail?.kind == .playlist || home) {
            history = []
            restored = nil
            refreshShelves = []
            shelfRetry += 1
            refresh(reset: true)
        }
    }

    private func savedQueueSheet(_ filter: QueueFilter, store: SavedQueues) -> some View {
        SavedQueueList(player: player, store: store, session: session, expired: forget,
                       playlist: { tracks, _, _ in savedFilter = nil; playlistTool = .add(tracks) },
                       downloadsOnly: filter == .downloaded, close: { savedFilter = nil })
    }

    private var queueBack: (() -> Void)? {
        if expanded && playerQueue { return { playerPane(player.current == nil ? .mini : .playing) } }
        if quickQueue { return { quickQueue = false } }
        return nil
    }

    @ViewBuilder private var queuePanel: some View {
        QueueView(player: player, prefs: player.preferences, session: session, expired: forget, canSave: savedQueues != nil,
                  showSaved: { savedFilter = .all }, savePlaylist: { playlistTool = .add($0) },
                  jamLibrary: JamLibrary(layout: model.layout, saved: savedQueues),
                  back: queueBack, fromPlayer: expanded && playerQueue,
                  focusCurrentOnAppear: expanded || quickQueue || playerOrigin == nil) {
            shuffling = nil; actions = $0
        }
    }

    @ViewBuilder private func browseHeader(tablet: Bool) -> some View {
        #if os(iOS)
        if home && !requests && fileSearch == nil {
            PhoneHeader(offline: session.offlineOnly || savedHome == true, tablet: tablet, settings: { settings = true })
        } else if recap != nil || (albumPin != nil && !requests && fileSearch == nil) {
            // The recap and phone album header carries Back and Settings over its artwork.
            EmptyView()
        } else if phoneArtist, let artist = detail, !requests, fileSearch == nil {
            HStack(spacing: 5) {
                PhoneAlbumButton(label: "Back", icon: "arrow_left", raised: false, action: backToList)
                Text(artist.title).font(.title2.bold()).foregroundStyle(uiColors.accent).lineLimit(2)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
        } else if let shelf = source.historyShelf, !requests, fileSearch == nil {
            HStack(spacing: 6) {
                PhoneAlbumButton(label: language[.back], icon: "chevron_left", raised: false, action: leaveSection)
                Text(model.layout.title(shelf, language)).font(.title2.bold()).foregroundStyle(uiColors.accent)
                    .lineLimit(2).accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
        } else if let page = phoneLibraryPage, page != .playlists, !requests, fileSearch == nil {
            categoryHeader(page)
        } else if phonePlaylists && !requests && fileSearch == nil {
            HStack(spacing: 6) {
                PhoneAlbumButton(label: language[.back], icon: "chevron_left", raised: false) {
                    if source.returnHome { leaveSection() } else { go(.collection) }
                }
                AppGlyph(name: "list_music").frame(width: 20, height: 20)
                Text(language[.navPlaylists]).font(.title2.bold()).foregroundStyle(uiColors.accent)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
            }
        } else {
            EmptyView()
        }
        #else
        HStack {
            if player.current != nil {
                Button(language[.nowPlaying]) {
                    playerOrigin = .header
                    expanded = true
                }
                .focused($playerShortcutFocused)
                .task {
                    guard playerOrigin == .header else { return }
                    playerShortcutFocused = true
                    playerOrigin = nil
                }
            } else {
                Text(session.offlineOnly ? "OtoHari · Offline" : "OtoHari").font(.title2.bold()).foregroundStyle(.tint)
            }
            Spacer()
            navigation
            Spacer()
            Button(language[.settings]) { settings = true }
        }.font(.caption)
        #endif
    }

    @ViewBuilder private func browseContent(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        if let year = recap {
            YearReview(session: session, player: player, model: model, initial: year, expired: forget,
                       open: { go(tab, $0) }, phone: YearActions(settings: { settings = true },
                            selectYear: { recap = $0 })) { recap = nil }
        } else if requests {
            RequestList(session: session, player: player, expired: forget) { requests = false }
        } else if fileSearch != nil || onBoard || downloadedHome {
            let activeBoard = fileSearch ?? (downloadedHome ? downloadedBoard : board)
            LibraryBoard(session: session, model: model, player: player,
                         queue: player.queue, now: player.index, state: activeBoard,
                         showAllHome: downloadedHome && fileSearch == nil ? { savedHome = false; refresh(reset: true) } : nil,
                         searchDownloads: { openFiles() }, closeSearch: { fileSearch = nil },
                         edit: { editing = true }, manage: { managingSections = true }, filtered: browseSection,
                         browse: { if !television && $0 == .queue { quickQueue = true } else { go($0) } }, open: { go(tab, $0, neighbors: $1) },
                         more: { actions = $0 }, chooseTracks: { draft in
                             #if os(iOS)
                             phoneSelection.activate(draft.rows, local: activeBoard.saved == true || session.offlineOnly ||
                                                        fileSearch != nil || downloadedHome)
                             #else
                             selection = draft
                             #endif
                         }, year: { recap = 0 },
                         mixes: { builder = $0 },
                         queues: savedQueues == nil ? nil : { savedFilter = $0 ? .downloaded : .all },
                         jamLibrary: JamLibrary(layout: model.layout, saved: savedQueues),
                         expired: forget, listen: lookupListen).id(ObjectIdentifier(activeBoard))
        } else if (television || tab != .downloads || detail != nil) && model.searches.showHints(source, input: search) {
            SearchHints(session: session, model: model, source: source, input: search,
                        online: phase == .active && player.downloads?.online != false, clear: {
                model.clearSearches()
                searchButtonFocused = television
                if search.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !source.query.isEmpty { submitSearch() }
            }) { hint in
                search = hint.term
                searchButtonFocused = television
                let scope = hint.destination == .artists ? hint.scope : source.artistScope
                filterArtists(scope, rules: hint.destination == tab ? source.rules : SmartRules(),
                              category: hint.destination, rememberTerm: true)
            }.id([tab.rawValue, source.artistScope.rawValue, search])
        } else if source.isQueue {
            queuePanel
        } else if tab == .downloads, detail == nil, let store = player.downloads {
            DownloadList(store: store, query: source.query, searchFiles: { openFiles($0) }, lists: model.layout.smart, filters: model.filters,
                         edit: { downloadDraft = $0 }, play: { player.play($0, at: 0, session: session) }) {
                songRows($0)
            }
        } else { LibraryContent { self.results(metrics: metrics, split: split) } }
    }

    private func browsing(split: Bool, metrics: AdaptiveLayoutMetrics) -> some View {
        VStack(spacing: television ? 24 : 6) {
            LibraryContent { self.browseHeader(tablet: metrics.isTabletLayout) }
            HStack(spacing: television ? 36 : (metrics.isTabletLayout ? 20 : 36)) {
                VStack {
                    if recap == nil && !requests && fileSearch == nil && source.searchable && source.section == nil && (television || tab != .downloads || detail != nil) {
                        LibraryContent { self.filters }
                    }
                    LibraryContent { self.browseContent(metrics: metrics, split: split) }
                }.frame(maxWidth: .infinity, maxHeight: .infinity)
                #if os(iOS)
                .modifier(PhoneSelectionScope(session: session, player: player, layout: model.layout,
                                              route: selectionRoute, expired: forget, add: { playlistTool = .add($0) },
                                              model: phoneSelection, removal: playlistRemoval,
                                              manageDownloads: tab == .downloads && detail == nil && fileSearch == nil))
                #endif
                if split {
                    #if os(iOS)
                    if metrics.isTabletLayout {
                        TabletSplitPlayerPanel(
                            panelWidth: CGFloat(metrics.splitPanelWidth),
                            playerContent: { size in
                                playerPanel(target: player.preferences.layoutOverride ?? windowTarget(size))
                            },
                            queueContent: {
                                queuePanel
                            }
                        )
                    } else {
                        GeometryReader { panel in
                            playerPanel(target: player.preferences.layoutOverride ?? windowTarget(panel.size))
                        }
                    }
                    #else
                    GeometryReader { panel in
                        playerPanel(target: player.preferences.layoutOverride ?? windowTarget(panel.size))
                    }
                    #endif
                }
            }
            #if os(iOS)
            .modifier(PhoneDock(controls: phoneDock(split: split, tablet: metrics.isTabletLayout), inset: screenInset))
            #endif
            #if os(tvOS)
            if !split {
                MiniPlayer(session: session, player: player, prefs: player.preferences,
                           expand: { playerOrigin = .mini; expanded = true }, quickQueue: $quickQueue,
                           playerOrigin: $playerOrigin)
            }
            #endif
        }
    }

    #if os(iOS)
    private var selectionRoute: [String] {
        let visible = fileSearch ?? (downloadedHome ? downloadedBoard : board)
        return [tab.rawValue, detail?.id ?? "", source.query, search, String(revision),
                visible.block?.rawValue ?? "", visible.selected ?? "", visible.deviceQuery ?? "",
                visible.category?.rawValue ?? "", requests ? "requests" : "", recap.map { String($0) } ?? ""]
    }

    private func phoneDock(split: Bool, tablet: Bool = false, previewTab: Destination? = nil, previewRequests: Bool = false) -> some View {
        let activeTab: Destination? = previewRequests ? nil : (previewTab ?? (requests ? nil : (fromSearch || fileSearch != nil ? .all : tab)))
        return PhoneDockStack {
            if !split {
                MiniPlayer(session: session, player: player, prefs: player.preferences,
                           expand: { expanded = true }, quickQueue: $quickQueue, playerOrigin: $playerOrigin)
            }
            if !tablet {
                PhoneNavigation(tab: activeTab, offline: session.offlineOnly || savedHome == true,
                                downloads: player.downloads != nil, corners: CGFloat(theme.style?.corners ?? 12),
                                requests: openRequestsTab, settings: { settings = true }, go: selectRoot)
            }
        }
        .preserveEdgeBackExclusion()
    }
    #endif

    private func back() {
        if playlistDiscovery { closePlaylistDiscovery() }
        else if savedFilter != nil { savedFilter = nil }
        else if timerOpen { timerOpen = false }
        else if editing { closeHomeEditor() }
        else if settings { closeSettings() }
        else if ratingTrack != nil { ratingTrack = nil }
        else if showQueueSuggestions { showQueueSuggestions = false }
        else if radioTrack != nil { radioTrack = nil }
        else if actions != nil { actions = nil }
        else if lyrics { lyrics = false }
        else if playerQueue { playerPane(player.current == nil ? .mini : .playing) }
        else if inlineLyrics { inlineLyrics = false }
        else if expanded { collapsePlayer() }
        else if quickQueue { quickQueue = false }
        else if let results = fileSearch {
            if results.block != nil { results.back() } else { fileSearch = nil }
        }
        else if onBoard && board.block != nil { board.back() }
        else if detail != nil { backToList() }
        else if source.searchable && source.section == nil && search.trimmingCharacters(in: .whitespacesAndNewlines) != source.query {
            search = source.query
            searchButtonFocused = television
        }
        else if source.section != nil || source.returnHome { leaveSection() }
        else if !source.query.isEmpty { search = ""; submitSearch() }
        else if Destination.library.contains(tab) || tab == .downloads || tab == .added { go(.collection) }
        else { go(.home) }
    }

    private var detailMoreLabel: String {
        pageFailed != nil && pageFailed == detailRequest?.id ? "Retry loading more" : "Load more"
    }

    private func requestMoreDetails() {
        pageFailed = nil
        pageRetry = detailRequest?.id
    }

    private func extend(_ request: DetailSequence.Request) async {
        guard let parent = history.last, parent.run?.request?.id == request.id else { return }
        do {
            let page = try await parent.source.load(session, layout: model.layout, cursor: request.cursor, owned: parent.owned)
            try Task.checkCancellation()
            // Apply against the live position. Never restore an earlier selection after a swipe.
            guard var latest = history.last, let update = latest.run?.extending(request, page: page) else { return }
            latest.run = update.run
            latest.picks += update.fresh
            latest.next = update.run.request?.cursor
            if !page.tracks.isEmpty {
                var seen = Set(latest.tracks.map(\.id))
                latest.serverPlays.merge(page.serverPlays) { old, _ in old }
                latest.tracks += page.tracks.filter { seen.insert($0.id).inserted }
            }
            history[history.count - 1] = latest
            if pageRetry == request.id, update.run.next != nil { refocus = 1 }
        } catch {
            guard !Task.isCancelled, history.last?.run?.request?.id == request.id else { return }
            if case DNError.signedOut = error { forget() }
            else { pageFailed = request.id }
        }
    }

    private func advance(_ step: Int) {
        guard let current = sequence, let next = current.moved(step), !history.isEmpty else { return }
        let index = history.count - 1
        history[index].run = next
        history[index].pinID = next.current.id
        refocus = step
        source = BrowseSource(tab, detail: next.current, query: source.query, artistScope: source.artistScope,
                              artistSection: source.artistSection, release: source.release)
        refresh(reset: true)
        if let page = account.albumTurn.commit(next.current, revision: revision) {
            tracks = page.tracks
            serverPlays = page.serverPlays
        }
    }

    private func backToList() {
        refocus = 0
        guard let parent = history.popLast() else { go(tab); return }
        restorePage(parent)
    }

    private func restorePage(_ parent: ReturnPage) {
        if parent.fromSmart { smart = true }
        playlistsIncomplete = parent.playlistsIncomplete
        shuffling = nil
        shuffleError = nil
        failed = false
        loading = false
        source = parent.source
        guides = parent.guides
        progress = parent.progress
        soundSeed = parent.soundSeed
        daily = parent.daily
        playlistOrder = parent.playlistOrder
        playlistDocument = parent.playlistDocument
        editingPlaylist = false
        if onBoard, let run = parent.run { board.focus = run.current.id }
        next = parent.next
        queueExtent = parent.queueExtent
        tracks = parent.tracks
        serverPlays = parent.serverPlays
        recentPlays = parent.recentPlays
        libraryPicks = parent.picks
        byEar = parent.byEar
        byEar?.returnControl = .browse
        guide = parent.guide
        releasePages = parent.releasePages
        owned = parent.owned
        restored = parent.shelf == nil ? nil : parent
        if parent.reload {
            // A changed playlist invalidates the saved rows. Never append a fresh first page to them.
            refresh(reset: true)
        } else {
            revision += 1
            restoredRevision = revision
        }
    }

    private func leaveExplore() {
        if television, detail == nil, let genre = guide?.genre, picks.contains(where: { $0.pin.id == genre.id }) {
            let shelf = discover ? DiscoverBlock.genres.displayKey : HomeShelf.genres.title
            restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks, next: next, queueExtent: queueExtent,
                                  shelf: "rows:" + shelf, pinID: genre.id, guide: nil, releasePages: [], owned: nil)
        }
        if television, let station = guide?.station, let shelf = picks.first(where: { $0.pin.id == station.id })?.shelf {
            restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks, next: next, queueExtent: queueExtent,
                                  shelf: "rows:" + (discover ? DiscoverBlock.stations.displayKey : shelf), pinID: station.id, guide: nil, releasePages: [], owned: nil)
        }
        let affected = requested.filter { $0.explore != nil }
        if !affected.isEmpty && (exploring || guide?.items.contains(where: { $0.artist != nil }) == true) {
            reloadShelves(affected)
        }
        releasePages = []
        exploring = false
        guide = nil
    }

    private func leaveCatalog() {
        if television, home, let pin = initialArtist?.homePin, model.layout.contains(pin) {
            restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks,
                                  next: next, queueExtent: queueExtent, shelf: "pins", pinID: pin.id,
                                  guide: guide, releasePages: releasePages, owned: owned)
        }
        initialArtist = nil
        lookup = nil
        catalog = false
    }

    private func browseSection(_ section: FilteredSection) {
        browseList(section.source(onHome: home), anchor: section.key)
    }

    private func browseList(_ route: BrowseSource, anchor: String) {
        guard !session.offlineOnly else { return }
        let parent = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks, next: next, queueExtent: queueExtent,
                                shelf: anchor, pinID: anchor, guide: guide, releasePages: releasePages,
                                owned: owned, reload: loading || failed)
        go(route.destination)
        history.append(parent)
        source = route
    }

    private func leaveSection() {
        guard let key = source.section?.key ?? (source.returnHome ? history.last?.shelf : nil), history.last?.shelf == key else {
            go(source.returnHome ? .home : .collection)
            return
        }
        if !source.returnHome {
            board.from = nil
            board.filtered = key
            board.focus = key
        }
        backToList()
    }

    private func go(_ section: Destination, _ pin: Pin? = nil, shelf: String? = nil, replaceCopy: Bool = false,
                    neighbors: [Pin] = [], returnKey: String? = nil, fromSmart: Bool = false,
                    fromDock: Bool = false) {
        if catalog { leaveCatalog() }
        playerOrigin = nil
        requests = false
        recap = nil
        quickFilters = false
        categorySearching = false
        if section != .genres { genreMinimum = 0 }
        fileSearch = nil
        let localBrowse = session.offlineOnly || (!television && savedHome == true)
        if phoneSearch && !localBrowse {
            searchReturn = SongLink.present(search) || SongLink.present(source.query) ? nil : (source, search)
        }
        let openingSearch = !television && !localBrowse && section == .all && pin == nil
        let resume = openingSearch ? searchReturn : nil
        if pin == nil { searchCategory = resume?.source.destination }
        if !television && localBrowse && section == .all && pin == nil {
            quickQueue = false
            openFiles()
            return
        }
        if localBrowse && (pin != nil || ![Destination.collection, .downloads, .queue, .home].contains(section)) {
            go(.collection)
            board.saved = true
            switch pin?.kind {
            case .album: board.block = .albums
            case .artist: board.block = .artists
            case .genre: board.block = .genres
            case .playlist, .smart, .localSmart: board.block = .playlists
            case nil: board.block = LibraryBlock.allCases.first { $0.destination == section } ?? .tracks
            default: board.block = .tracks
            }
            if let pin {
                switch pin.kind {
                case .album, .artist: board.selected = pin.kind.rawValue + ":id:" + pin.key
                case .genre: board.selected = pin.kind.rawValue + ":" + pin.key.lowercased()
                case .playlist, .smart, .localSmart: board.selected = pin.id
                default: board.selected = nil
                }
            } else { board.selected = nil }
            return
        }
        refocus = 0
        queueFromArtwork = false
        playerQueue = false
        quickQueue = false
        if section == .home && pin == nil {
            downloadedBoard.reset()
            if player.downloads?.online == false { savedHome = true }
        }
        if section == .collection && [.home, .queue, .discover].contains(tab) {
            board.reset()
            board.online = [:]
        }
        if !replaceCopy, let pin, tab == section, fromSmart || (!loading && !failed) || !neighbors.isEmpty {
            if history.count == 8 { history.removeFirst() }
            history.append(ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, picks: libraryPicks,
                                      next: next, queueExtent: queueExtent, shelf: shelf, pinID: returnKey ?? pin.id, guide: guide, releasePages: releasePages, owned: owned,
                                      reload: (loading || failed) && next == nil, run: DetailSequence(pin, pins: neighbors, source: source, picks: libraryPicks, cursor: next),
                                      guides: guides, progress: progress, soundSeed: soundSeed, daily: daily, playlistOrder: playlistOrder,
                                      playlistDocument: playlistDocument, fromSmart: fromSmart,
                                      playlistsIncomplete: playlistsIncomplete, recentPlays: recentPlays, byEar: byEar))
        } else if !replaceCopy { history = [] }
        restored = nil
        byEar = nil
        exploring = false
        guide = nil
        releasePages = []
        if section != .discover || pin == nil { guides = []; progress = nil }
        // A pinned category can share its destination with Search while owning a different query.
        let keepQuery = !fromDock && (tab == section || source.searchable && source.section == nil &&
            Destination.library.contains(tab) && (Destination.library.contains(section) || section == .downloads))
        if openingSearch { search = resume?.draft ?? "" }
        else if fromDock || tab != section { search = keepQuery ? source.query : "" }
        source = resume?.source ?? BrowseSource(section, detail: pin, query: !openingSearch && keepQuery ? source.query : "", artistScope: source.artistScope,
                              collectionSort: !television && pin == nil && section == .genres ? LibrarySort(.genre) : nil)
        editing = false
        arrangingPins = false
        returnToPins = false
        refresh(reset: true)
    }

    // Keep the current rows and focus until the listener requests a complete new snapshot.
    @ViewBuilder private func smartRefresh(_ pin: Pin) -> some View {
        if !phonePlaylistDetail {
            Button(language[loading ? .discoverRefresh : .homeRefreshMatches], action: refreshBoard).disabled(loading)
        }
        if !loading {
            if let refreshNotice { Text(language[refreshNotice]).foregroundStyle(.secondary) }
            else if smartRead != player.historyRevision &&
                (pin.kind == .smart || model.layout.smart.first(where: { $0.pin.id == pin.id })?.rules.usesPlayHistory == true) {
                Text(language[.homeHistoryChange]).foregroundStyle(.secondary)
            }
        }
    }

    private func refreshBoard() {
        // DN expires the history filter clock after 24 hours. Replace these rows only
        // when a fresh first page succeeds, leaving the playback queue independent.
        let restart = failed && next != nil && source.account?.usesClock == true
        guard !loading, !loadingShelves, home || discover || source.isSmartPlaylist || detail?.kind == .radio || restart else { return }
        // Both the tvOS remote and iOS pull gesture refresh the account theme.
        if home || discover { themeRefresh &+= 1 }
        restored = nil
        shuffling = nil
        shuffleError = nil
        if !requested.isEmpty { reloadShelves(requested) }
        let wasLoaded = !failed || next != nil
        failed = false
        refreshNotice = nil
        loading = true
        revision += 1
        boardRevision = wasLoaded ? revision : nil
        if discover && !rebuildAccepted { rebuildRequest = revision }
    }

    @MainActor private func libraryChanged() {
        visits.removeAll()
        for i in history.indices { history[i].reload = true }
        if access?.views.contains(source.albumView) != true { source.albumView = .mine }
        restored = nil
        membershipRevision += 1
        if !session.offlineOnly && tab != .downloads && !editing { refresh(reset: true) }
    }

    @MainActor private func reconcileLibrary(_ refresh: Bool) async {
        do {
            let latest = try await session.refreshAccess()
            guard !Task.isCancelled else { return }
            let different = access != latest
            access = latest
            if different || refresh { libraryChanged() }
        } catch DNError.signedOut { forget() }
        catch { /* Keep the last online account while reconnecting. */ }
    }

    @MainActor private func observeLibrary() async {
        guard phase == .active, !session.offlineOnly else { return }
        await reconcileLibrary(membershipRevision > 0)
        while access != nil && !Task.isCancelled && !session.offlineOnly {
            try? await session.readJamEvents(library: true) { await reconcileLibrary(true) }
            do { try await Task.sleep(nanoseconds: 60_000_000_000) } catch { return }
            await reconcileLibrary(false)
        }
    }

    private func refresh(reset: Bool = false) {
        pinPlayback = nil
        refreshNotice = nil
        rebuildAccepted = false
        rebuildRequest = nil
        shuffling = nil
        shuffleError = nil
        if reset || next == nil || editing {
            if tab == .discover && detail == nil { guides = []; progress = nil }
            next = nil
            queueExtent = nil
            owned = nil
            tracks = []
            serverPlays = [:]
            daily = nil
            playlistOrder = nil
            playlistDocument = nil
            editingPlaylist = false
            playlistsIncomplete = false
            recentPlays = nil
            libraryPicks = []
        }
        failed = false
        loading = true
        revision += 1
    }

    private func load() async {
        if tab == .downloads && detail == nil { loading = false; return }
        do {
            do {
                let profile = try await account.connect()
                try Task.checkCancellation()
                savedQueues = account.saved
                if savedHome == nil, let store = player.downloads, profile?.offline ?? !store.online {
                    savedHome = true
                }
                if revision == 0, home {
                    let opening = player.preferences.startScreen
                    if opening == .player { await player.awaitQueueRestore() }
                    try Task.checkCancellation()
                    if revision == 0, home, !editing, !expanded, !settings {
                        let local = player.downloads != nil && (session.offlineOnly || profile?.offline == true)
                        let target = opening.resolve(offlineLibrary: local, hasSong: player.current != nil, television: television)
                        switch target {
                        case .library, .player:
                            go(.collection)
                            if local { board.saved = true }
                            expanded = target == .player
                            return
                        case .discover:
                            go(session.offlineOnly ? .collection : .discover)
                            return
                        default: break
                        }
                    }
                }
            }
            catch DNError.signedOut { throw DNError.signedOut }
            catch { try Task.checkCancellation() }
            if downloadedHome { loading = false; return }
            let mix = model.layout.mixes.first { $0.pin.id == detail?.id }
            let smartList = model.layout.smart.first { $0.pin.id == detail?.id }
            if discover && rebuildRequest == revision {
                // Consume once, even if SwiftUI restarts this task after navigating away.
                rebuildRequest = nil
                let accepted = try await session.requestDiscoverRefresh()
                try Task.checkCancellation()
                rebuildAccepted = accepted
            }
            let atStart = player.historyRevision
            let result: BrowsePage
            if let page = try await account.albumTurn.take(detail, revision: revision) {
                result = page
            } else {
                let origin = revision
                let preview: (@MainActor @Sendable (Int, [Track]) -> Void)?
                if phonePlaylistDetail && source.isSmartPlaylist && !reloadingBoard {
                    preview = { count, sample in
                        guard !Task.isCancelled, revision == origin else { return }
                        smartPreview = (origin, count, sample)
                    }
                } else { preview = nil }
                let excluded = reloadingBoard && detail?.kind == .radio ? tracks.map(\.id) : []
                result = try await source.load(session, layout: model.layout, cursor: reloadingBoard ? nil : next, owned: owned,
                                               includeDeck: model.discover.sections.contains(.deck), visibleTracks: tracks,
                                               includeSmartPlaylists: true, smartPreview: preview, radioExclude: excluded,
                                               includeLounge: model.discover.sections.contains(.lounge))
            }
            try Task.checkCancellation()
            playlistsIncomplete = result.playlistsIncomplete
            if let smartList, let store = player.downloads {
                await store.rememberMatches(smartList, songs: result.tracks)
                try Task.checkCancellation()
            }
            if source.isSmartPlaylist { smartRead = atStart }
            if let mix, player.downloads != nil { model.rememberMix(mix, songs: result.tracks) }
            if reloadingBoard && result.progress?.refreshing == true {
                // Keep the visible rows until the background build supplies a replacement.
                progress = result.progress
                rebuildAccepted = false
                loading = false
                return
            }
            if reloadingBoard {
                // Swap the first page only after a successful read, including an empty result.
                next = nil
                queueExtent = nil
                libraryPicks = []
                tracks = []
            }
            if rebuildAccepted {
                if result.progress?.refreshing != true { refreshNotice = .discoverRequested }
                rebuildAccepted = false
            }
            daily = result.mix
            playlistOrder = result.playlistOrder
            playlistDocument = result.playlistDocument
            if let current = result.dailyMix {
                source = BrowseSource(tab, detail: current, query: source.query, artistScope: source.artistScope)
            }
            if discover || result.dailyMix != nil { model.refreshDailyMixes(result.picks, opened: result.dailyMix) }
            if next == nil {
                model.rememberArt(result.picks, detail: detail, songs: result.tracks, mix: result.mix)
                if player.downloads != nil, let pin = result.dailyMix ?? detail {
                    model.rememberBatch(pin, songs: result.tracks)
                }
            }
            if discover { soundSeed = result.soundSeed; guides = result.guides; progress = result.progress }
            recentPlays = result.recentPlays
            if next == nil { serverPlays = result.serverPlays }
            else { serverPlays.merge(result.serverPlays) { old, _ in old } }
            owned = result.owned
            if owned != nil || source.albumView != .mine {
                var seen = Set(libraryPicks.map { $0.pin.id })
                libraryPicks += result.picks.filter { seen.insert($0.pin.id).inserted }
            } else { libraryPicks += result.picks }
            if albumPin != nil && next == nil {
                // The gesture may already have presented this first page.
                tracks = result.tracks
            } else if source.artistSection == .appearances {
                var seen = Set(tracks.map { $0.id })
                tracks += result.tracks.filter { seen.insert($0.id).inserted }
            } else { tracks += result.tracks }
            queueExtent = next == nil ? result.extent : queueExtent?.appending(result.extent)
            next = result.next
        } catch {
            guard !Task.isCancelled else { return }
            if case DNError.signedOut = error { forget() }
            else if reloadingBoard {
                refreshNotice = .homeRefreshPrevious
                if next != nil, source.account?.usesClock == true { failed = true }
            }
            else { smartLimit = error is SmartLimit; failed = true }
        }
        loading = false
    }
}
#endif
