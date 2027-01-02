#if os(tvOS) || os(iOS)
import SwiftUI
import Combine
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

// Keep the lazy stack's tuple small. Building every possible section in the
// same frame can exhaust the iPhone main stack even when most rows are hidden.
// A view boundary defers each section without adding a new layout container.
struct LibraryContent<Content: View>: View {
    let make: @MainActor () -> Content

    var body: some View { make() }
}

#if os(iOS)
struct PhoneDockStack<NowPlaying: View, Navigation: View>: View {
    @Environment(\.phoneAppearance) private var appearance
    @Environment(\.minimizedDock) private var dock
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    let active: PhoneNavigation.Item?
    @ViewBuilder let nowPlaying: NowPlaying
    @ViewBuilder let navigation: Navigation

    var body: some View {
        let compact = dock?.wrappedValue == true && active != nil
        let duration = appearance.motion.duration
        let layout = compact ? AnyLayout(HStackLayout(spacing: 6))
                             : AnyLayout(VStackLayout(spacing: appearance.floating ? 6 : 0))
        layout {
            if compact, let active {
                Button {
                    dock?.wrappedValue = false
                } label: {
                    PhoneChromeIcon(name: active.icon, side: 21)
                        .symbolVariant(.fill)
                        .foregroundStyle(colors.accent)
                        .frame(width: 52, height: 52)
                        .phoneSurface(colors.raised, in: Circle(), role: .toolbar)
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(language[.showNavigationBar]))
                .accessibilityValue(Text(language[active.label]))
                .accessibilityIdentifier("phone-dock-expand")
                .transition(.opacity)
            }
            nowPlaying
            if !compact { navigation.transition(.opacity) }
        }
        .modifier(PhoneDockMaterialGroup())
        .animation(reduceMotion || duration == 0 ? nil : .easeInOut(duration: duration), value: compact)
    }
}
#endif


struct PinPlayback {
    let plan: HomeLayout.PinnedPlan
    let play: UUID
    var songs: [Track]?
    var message: InterfaceLabel? = .pinPreparing
}

struct ShuffleRequest {
    let id = UUID()
    let source: BrowseSource
    let shelf: HomeShelf?
    let play: UUID
}

struct ReturnPage {
    let source: BrowseSource
    var tracks: [Track]
    var serverPlays = [String: Int]()
    var listenBrainzCounts = [String: Int]()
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
struct LibraryVisit {
    let source: BrowseSource
    let parents: [ReturnPage]
    let draft: String
    let list: ReturnPage?
}


@MainActor
struct Library: View {
    @Environment(\.appLanguage) var language
    @Environment(\.listeningColors) var uiColors
    #if os(iOS)
    @Environment(\.dynamicTypeSize) var searchTextSize
    @Environment(\.horizontalSizeClass) var horizontalSizeClass
    @State var lastHomeSample: HomeSwipeSample?
    #endif
    let account: ListeningAccount
    var session: DroppedNeedle.LibrarySession { account.session }
    @Binding var theme: DeviceTheme
    let signOut: () -> Void
    @Environment(\.scenePhase) var phase
    @ObservedObject var player: LibraryPlayer
    @StateObject var board = BoardState()
    @StateObject var downloadedBoard = BoardState()
    @State var fileSearch: BoardState?

    func openFiles(_ term: String = "") {
        let state = BoardState()
        state.saved = true
        state.search(term, nil)
        fileSearch = state
    }
    @State var savedHome: Bool?
    var downloadedHome: Bool { home && (session.offlineOnly || savedHome == true) && player.downloads != nil }
    var onBoard: Bool { tab == .collection && detail == nil }
    @ObservedObject var model: HomeModel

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
    @AppStorage("albumStars") var showRatings = false
    @State var albumState = AlbumDetails()
    @State var ratingRevision = 0
    // Every artist section needs the fixed navigation bar. Only Songs has the full overview and its own Play and Pin actions.
    var phoneArtistPin: Pin? { !television && detail?.kind == .artist ? detail : nil }
    var phoneArtist: Bool { phoneArtistPin != nil && source.artistSection == .songs }
    @State var artistSongsRequest = 0
    var album: AlbumDetails { albumState.owner == detail?.id ? albumState : AlbumDetails() }
    var albumPin: Pin? { detail?.kind == .album ? detail : nil }
    // Search may retain its text when opening a result. The album itself loads independently.
    var completeAlbum: Bool {
        !loading && !failed && next == nil && !tracks.isEmpty && !source.rules.active && source.account == nil
    }
    var stars: Bool { albumPin != nil && (!television || showRatings) || source.artistSection == .rated }
    @State var access: LibraryAccess?
    @State var membershipRevision = 0
    @State var source = BrowseSource(.home)
    @State var history = [ReturnPage]()
    @State var visits = [Destination: LibraryVisit]()
    #if os(iOS)
    @State var viewport = LibraryViewport()
    @State var navPath: [LibraryNavRoute] = []
    @State var fileSearchTick = 0
    #endif
    @State var portraitRevisions = [String: Int]()
    @State var refocus = 0
    @State var pageRetry: UUID?
    @State var pageFailed: UUID?
    var detailRequest: DetailSequence.Request? {
        guard let sequence, sequence.nearEnd else { return nil }
        return sequence.request
    }
    var pendingDetail: DetailSequence.Request? {
        guard phase == .active, !expanded, !settings, let request = detailRequest,
              request.id != pageFailed, request.automatic || request.id == pageRetry else { return nil }
        return request
    }
    var sequence: DetailSequence? { detail == nil ? nil : history.last?.run }
    @State var restored: ReturnPage?
    @State var restoredRevision = -1
    var tab: Destination { source.destination }
    var detail: Pin? { source.detail }
    @State var historyOpen = false
    @State var importPrompt: HistoryPrompt?
    var mayOffer: Bool {
        discover && phase == .active && !model.importDismissed && model.canEdit && !settings && !historyOpen &&
            !expanded && !editing && !session.offlineOnly && player.downloads?.online != false
    }
    struct HistoryVisit: Equatable {
        let owner: String?
        let revision: Int
    }

    @MainActor func checkImportProgress() async {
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
    @Binding var settings: Bool
    @Binding var settingsTab: SettingsTab
    @State var settingsTopic: SettingsTopic?
    @State var timerOpen = false
    @State var gridTarget: LayoutTarget?
    @State var savedQueues: SavedQueues?
    #if os(iOS)
    @State var tabletRailCollapsed: Bool?
    #endif
    enum QueueFilter { case all, downloaded }
    @State var savedFilter: QueueFilter?
    @State var quickQueue = false
    @State var editing = false
    @State var arrangingPins = false
    @State var returnToPins = false
    #if os(tvOS)
    @Namespace var pinTools
    #endif
    enum HomeShortcut: Hashable { case edit, pins }
    @FocusState var pinShortcut: HomeShortcut?

    func closeHomeEditor() {
        returnToPins = television && arrangingPins
        arrangingPins = false
        editing = false
    }
    @State var opened = Set<String>()
    @State var pendingListen: RecentListen?
    @State var listenRequest: UUID?

    @State var listenAction = ListenAction.open

    func lookupListen(_ event: RecentListen, _ action: ListenAction) {
        listenAction = action
        listenRequest = event.isAlbum || action == .options ? nil : player.requestPlay()
        pendingListen = event
    }

    @State var pendingLink: PendingLink?
    @State var tracks: [Track] = []
    @State var smartPreview: (revision: Int, count: Int, tracks: [Track])?
    @State var serverPlays = [String: Int]()
    @State var listenBrainzCounts = [String: Int]()
    @State var daily: DailyMix?
    @State var playlistOrder: [PlaylistSlot]?
    @State var playlistDocument: PlaylistDocument?
    @State var editingPlaylist = false
    #if os(iOS)
    @State var playlistWrite: Task<Void, Never>?
    @State var playlistProblem: String?
    #endif
    @State var mixReceipts = [String: String]()
    @State var recentPlays: LibraryContents?
    @State var libraryPicks: [Pick] = []
    @State var paging: HomeShelf?
    @State var pageError: HomeShelf?
    @State var loadedShelves = [HomeShelf]()
    @State var loadedPeriods = [HomeShelf: ChartPeriod]()
    var periods: [HomeShelf: ChartPeriod] {
        var result = [HomeShelf: ChartPeriod]()
        for shelf in requested where shelf.explore?.chart == true {
            if discover, let block = DiscoverBlock.allCases.first(where: { $0.preview == shelf }) {
                result[shelf] = model.discover.displays[block]?.period ?? .month
            } else { result[shelf] = model.displays[shelf.rawValue]?.period ?? .month }
        }
        return result
    }
    @FocusState var homeLinkFocus: String?
    @FocusState var focusedPager: HomeShelf?
    @State var loadedHeadings = Set<HomeShelf>()
    var headings: Set<HomeShelf> {
        if discover {
            return Set(model.discover.sections.compactMap { block in
                model.discover.displays[block]?.preview == false ? block.preview : nil
            })
        }
        return Set(requested.filter { $0.canDeferPreview && model.displays[$0.rawValue]?.preview == false })
    }
    var shelfLoadID: [String] {
        let hidden = headings, ranges = periods
        return requested.map { shelf in
            let key = (hidden.contains(shelf) ? "-" : "+") + shelf.rawValue
            return key + (ranges[shelf]?.rawValue ?? "")
        } + [String(shelfRetry)]
    }
    @State var extras = HomePicks()
    @State var loadingShelves = false
    @State var weeklyNotice: (build: WeeklyRefresh, label: InterfaceLabel)?
    @State var shelfRetry = 0
    @State var refreshShelves = [HomeShelf]()
    @State var genreMinimum = 0
    var picks: [Pick] {
        if home { return requested != loadedShelves ? [] : extras.picks }
        // Selection, playback and display use the same subset of the complete index.
        if genreMinimum > 0 && phoneLibraryPage == .genres {
            return libraryPicks.filter { ($0.genreTrackCount ?? 0) >= genreMinimum }
        }
        return libraryPicks
    }
    var requested: [HomeShelf] {
        if home { return downloadedHome ? [] : model.layout.shelves }
        guard discover else { return [] }
        if loading && !reloadingBoard && model.discover.sections.contains(.anniversaries) { return [] }
        var shelves = model.discover.sections.compactMap { $0.preview }
        if (!loading || reloadingBoard) && model.discover.needsAnniversaries(libraryPicks) { shelves.append(.anniversaries) }
        return shelves
    }
    @State var next: String?
    @State var queueExtent: QueueExtent?
    @State var owned: OwnedReleases?
    @State var loading = true
    @State var smartLimit = false
    @State var failed = false
    @State var themeRefresh = 0
    @State var revision = 0
    @State var observedPlayRevision = 0
    @State var smartRead = 0
    @State var boardRevision: Int?
    @State var rebuildRequest: Int?
    @State var rebuildAccepted = false
    @State var refreshNotice: InterfaceLabel?
    var reloadingBoard: Bool { boardRevision == revision }
    var shelves: Bool {
        television && (source.artistCollections || detail == nil && [.home, .discover, .all, .collection, .added, .artists, .albums, .playlists].contains(tab))
    }
    var discover: Bool { tab == .discover && detail == nil }
    var home: Bool { source.isHome }
    var more: QueueContinuation? { source.continuation(next, extent: queueExtent) }

    @State var search = ""
    @State var libraryOnly = false
    @State var searchCategory: Destination?
    // Keep the submitted request and field draft in this listener’s session only.
    @State var searchReturn: (source: BrowseSource, draft: String)?
    @State var searchSongActions = false
    var fromSearch: Bool { !television && !session.offlineOnly && (tab == .all || tab == searchCategory) }
    var phoneSearch: Bool { fromSearch && source.searchable && source.section == nil }
    var phonePlaylists: Bool { !television && tab == .playlists && !phoneSearch && detail == nil && source.section == nil }
    var phonePlaylistDetail: Bool { !television && detail?.hasCoverEditor == true }
    #if os(iOS)
    @State var searchDisplayOverrides = [String: ShelfDisplay]()
    @Environment(\.needleStyle) var needleStyle
    @State var playlistDisplay = PhonePlaylistDisplay()
    @State var playlistFolderPanel: PlaylistFolderPanel?
    @State var openingFolder: PlaylistFolderScope?
    @State var importingPlaylist = false
    @State var creatingPlaylist = false
    @StateObject var inlineCatalog = InlineCatalogModel()
    var inlineCatalogEnabled: Bool {
        phoneSearch && !libraryOnly && detail == nil && !source.query.isEmpty &&
            !SongLink.present(source.query) && tab.supportsInlineCatalog
    }
    var inlineCatalogKey: String {
        inlineCatalogEnabled ? tab.rawValue + ":" + source.query : ""
    }
    #endif
    @FocusState var searchButtonFocused: Bool
    @State var expanded = false

    func collapsePlayer() {
        playerPane(.mini)
    }

    @State var playerOrigin: PlayerOrigin?
    @FocusState var playerShortcutFocused: Bool
    @State var playerQueue = false

    func playerPane(_ pane: PlayerPane) {
        expanded = pane != .mini
        if playerQueue && pane != .queue && queueFromArtwork {
            queueFromArtwork = false
            artwork = pane == .playing && player.current != nil
        }
        playerQueue = pane == .queue
    }
    @State var artwork = false
    @State var fullVisual: Visualizer?
    @State var musicHistory = QuickHistory()
    @State var queueFromArtwork = false
    @State var lyrics = false
    @State var inlineLyrics = false
    @State var requests = false
    @State var downloadDraft: DownloadPolicy?
    @State var editions = false
    @State var albumTransfers: String?
    @State var recap: Int?
    @State var weeklySettings = false
    @State var weekly: WeeklyTab?
    @State var selectedPick: WeeklyAlbum?
    @State var chartPeriod = ChartPeriod.month
    @State var chartStart = ExploreSection.popular
    @State var filtering = false
    @State var quickFilters = false
    @State var categorySearching = false
    var phoneCategory: Bool { phoneLibraryPage != nil && phoneLibraryPage != .playlists }
    var phoneTrackFilters: Bool {
        phoneLibraryPage != nil && source.filterable && source.account == nil
    }
    var saveFilteredRules: (() -> Void)? {
        guard source.hasLibraryFilters || !source.query.isEmpty, let draft = source.devicePlaylist else { return nil }
        return { smartInitial = draft; smart = true }
    }
    var addFilteredSongs: (() -> Void)? {
        // "Add all" requires a complete result without albums awaiting approval.
        guard (source.hasLibraryFilters || !source.query.isEmpty), !loading, !failed, !session.offlineOnly,
              next == nil, picks.isEmpty, !tracks.isEmpty else { return nil }
        return { playlistTool = .add(tracks) }
    }
    var canSaveFilter: Bool {
        // A saved section can store local rules, a search term and artist scope, but not a DN rule group.
        model.filtersAvailable && model.filters.count < 64 && source.canSaveSection &&
            (source.rules.count > 0 || !source.query.isEmpty || (tab == .artists && source.artistScope != .albums))
    }
    @State var dnDraft: AccountRules?
    @State var filterArtistNames = [String: String]()
    enum FilterSupport { case checking, available, unsupported, retry }
    @State var dnFilters = FilterSupport.checking
    @State var serverPlaysAvailable: Bool?
    @State var smartTarget: Pin?
    @State var playlistsIncomplete = false
    @State var smart = false
    @State var managingSections = false
    @State var sectionDraft: FilteredSection?
    @State var smartInitial: SmartRules?
    @State var builder: MixSource?
    @State var byEar: ByEarVisit?
    @State var soundSeed: Track?
    @State var choices: String?
    @State var groupFirst: String?
    @State var taste = false
    @State var playlistDiscovery = false
    @State var playlistChoices: [PlaylistSeed]?
    @State var lastSeed: String?
    @State var exploring = false
    @State var guides = [DiscoverGuide]()
    @State var progress: DiscoverProgress?
    @State var allDiscoverLinks = false
    @State var guide: DiscoverGuide?
    @State var releasePages = [GuideCursor]()
    @State var initialArtist: CatalogArtist?
    @State var pinnedCatalogAlbum: Pin?
    @State var pendingSong: String?
    @State var lookup: String?
    @State var catalog = false
    @State var playlistTool: PlaylistTool?
    @State var collections: CollectionSelection?
    @State var selection: TrackSelection?
    struct LoadedTracks {
        let songs: [Track]
        let queue: UUID?
    }
    @State var batch: LoadedTracks?
    @State var queueChanged = false
    @State var showQueueSuggestions = false
    @State var radioTrack: Track?
    @State var ratingTrack: Track?
    @State var actions: Track?
    #if os(iOS)
    // The action bar and individual cells subscribe to this object. Dragging
    // across rows needn't rebuild the entire player and browse hierarchy.
    @State var phoneSelection = PhoneSelection()
    @State var playerActions: Track?
    @State var playerFeedbackRevision = 0
    #endif
    @State var pinPlayback: PinPlayback?
    // Home stays mounted behind discovery pages. Pending pin playback belongs
    // to the visible board, even when navigation doesn't change the source.
    var pinsActive: Bool { home && boardVisible }
    var boardVisible: Bool {
        !downloadedHome && !session.offlineOnly && phase == .active &&
            !settings && !editing && !expanded && !historyOpen && !requests && !quickQueue &&
            guide == nil && !exploring && !catalog && !playlistDiscovery && byEar == nil &&
            weekly == nil && !weeklySettings && choices == nil && !taste && recap == nil
    }
    @State var shuffling: ShuffleRequest?
    @State var shuffleError: ShuffleRequest?

    var body: some View {
        libraryContent
            .task(id: phase) { await observeLibrary() }
            #if os(iOS)
            .task(id: phase) { await refreshVisibleFolder() }
            .task(id: model.storageKey) { playlistDisplay.loadFolderPins(for: model.storageKey) }
            .task(id: openingFolder) { await loadFolderView() }
            .onChange(of: phonePlaylists) { if !$0 { openingFolder = nil } }
            // A folder push can replace the entire grid, even when the two folders
            // have the same visible playlists. End the old selection on this stable view.
            .onChange(of: playlistDisplay.scope) { _ in
                if phonePlaylists && phoneSelection.isSelecting { phoneSelection.close() }
            }
            .onChange(of: canOrganizePlaylists) { enabled in
                if !enabled { openingFolder = nil; playlistDisplay.replaceFolders(nil); playlistFolderPanel = nil }
            }
            .onChange(of: player.preferences.interfaceAppearance.tabs) { _ in visits.removeAll() }
            .onReceive(fileSearchObserver) { _ in fileSearchTick &+= 1 }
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


    var screenInset: CGFloat { television ? 20 : 14 }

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
            }
            #if os(iOS)
            .environment(\.phoneDockSafeBottom, geometry.size.height > geometry.size.width && !metrics.isTabletLayout
                         ? geometry.safeAreaInsets.bottom : 0)
            .padding(screenInset)
            #else
            .padding(immersivePlayer(activeLayout) ? 0 : screenInset)
            #endif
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
            .sheet(isPresented: $expanded) {
                phoneExpandedPlayerSheet(automaticLayout: automaticLayout, activeLayout: activeLayout)
            }
            .sheet(isPresented: Binding(get: { quickQueue && !expanded }, set: { if !$0 { quickQueue = false } })) {
                phoneQueueSheet(fromPlayer: false, activeLayout: activeLayout)
            }
            .settingsPage(presented: settings && !expanded) {
                phoneSettings(automaticLayout: automaticLayout)
            }
            .sheet(item: Binding(get: { !expanded && !quickQueue ? actions : nil }, set: { if $0 == nil { actions = nil } })) { track in
                phoneTrackActionsSheet(track, target: activeLayout)
            }
            .sheet(isPresented: Binding(get: { !expanded && !quickQueue && lyrics }, set: { if !$0 { lyrics = false } })) {
                phoneLyricsSheet
            }
            .sheet(isPresented: Binding(get: { !expanded && !quickQueue && timerOpen }, set: { if !$0 { timerOpen = false } })) {
                phoneSleepSheet
            }
            .sheet(item: Binding(get: { !expanded && !quickQueue ? ratingTrack : nil }, set: { if $0 == nil { ratingTrack = nil } })) { track in
                phoneRatingSheet(track)
            }
            .sheet(item: Binding(get: { !expanded && !quickQueue ? radioTrack : nil }, set: { if $0 == nil { radioTrack = nil } })) { track in
                phoneRadioSheet(track)
            }
            .sheet(isPresented: Binding(get: { !expanded && !quickQueue && showQueueSuggestions }, set: { if !$0 { showQueueSuggestions = false } })) {
                phoneSuggestionsSheet
            }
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
            .sheet(item: $playlistFolderPanel) { panel in folderSheet(panel) }
            // The toolbar moves into the scroll view in short windows. Keep its
            // import sheet mounted across keyboard and orientation changes.
            .sheet(isPresented: $importingPlaylist) {
                PhonePlaylistImport(session: session, expired: forget) {
                    playlistDisplay.choose(.all)
                    playlistEdited(true)
                }
            }
            .sheet(isPresented: $creatingPlaylist) {
                PhoneCreatePlaylist(session: session, model: model, player: player, expired: forget) {
                    creatingPlaylist = false
                    if phonePlaylists {
                        playlistDisplay.choose(.all)
                        playlistDisplay.shelf = nil
                        playlistDisplay.searching = false
                        search = ""
                        source = BrowseSource(.playlists, returnHome: source.returnHome)
                    }
                    playlistEdited(true)
                }
            }
            .sheet(isPresented: Binding(get: { !quickQueue && !expanded && savedFilter != nil && savedQueues != nil },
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

    func offerTracks(_ songs: [Track]) {
        shuffling = nil
        batch = LoadedTracks(songs: songs, queue: television ? player.manualQueueID : nil)
    }

    private var libraryDialogs: some View {
        let presented = Binding<Bool>(get: { batch != nil }, set: { if !$0 { batch = nil } })
        let count = batch?.songs.count ?? 0
        return libraryLookups.modalDialog(count == 1 ? "1 loaded track" : "\(count) loaded tracks", isPresented: presented, presenting: batch) { selectionMenu in
            let songs = selectionMenu.songs
            #if os(iOS)
            phoneLoadedTrackActions(songs)
            #else
            Button("Select tracks") { selection = TrackSelection(songs) }
            if let origin = selectionMenu.queue {
                televisionPlacements(language) { placement in
                    queueChanged = !player.enqueueQuick(origin: origin, tracks: songs, placement: placement)
                }
            }
            if !session.offlineOnly { Button("Add to playlist") { playlistTool = .add(songs) } }
            #endif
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

    struct PinCoverRefresh: Equatable {
        let owner: String
        let revision: Int
        let request: PinnedCovers
    }

    var pinCoverRefresh: PinCoverRefresh? {
        guard home, !downloadedHome, !session.offlineOnly, phase == .active,
              player.downloads?.online != false, let owner = model.storageKey,
              let request = PinnedCovers(model.layout, headings: headings) else { return nil }
        return PinCoverRefresh(owner: owner, revision: revision, request: request)
    }

    private var libraryContent: some View {
        libraryDialogs
        .adaptiveSheet(item: $pinnedCatalogAlbum) { pin in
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
                            stars: stars, refresh: ratingRevision, membershipRevision: membershipRevision,
                            state: $albumState, expired: forget).id(detail.id)
            }
        }
    }

    private var pendingBuild: Int? {
        guard discover, phase == .active, !loading, !failed, !settings, !expanded, !editing, !historyOpen,
              !session.offlineOnly, progress?.refreshing == true, refreshNotice == nil else { return nil }
        return revision
    }

    var discoverNotice: String? {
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

    var homeBuild: ShelfBuild? { shelfUpdates ? extras.homeBuild : nil }
    var homeDiscoverBuild: ShelfBuild? { shelfUpdates ? extras.discoverBuild : nil }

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
                    restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks, next: self.next, queueExtent: queueExtent,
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


    func scrolledList() -> ReturnPage? {
        #if os(iOS)
        guard detail == nil, !loading, !failed, !source.usesPlayHistory, !source.hasLibraryFilters,
              source.account == nil, [.albums, .artists, .genres, .tracks].contains(tab),
              let row = viewport.row, row.index > 0 else { return nil }
        return ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks,
                          next: next, queueExtent: queueExtent, shelf: row.shelf, pinID: row.key, guide: nil, releasePages: [], owned: owned)
        #else
        return nil
        #endif
    }

    func openRequestsTab() {
        closePlaylistDiscovery()
        if catalog { leaveCatalog() }
        byEar = nil
        if exploring || guide != nil { leaveExplore() }
        recap = nil
        quickQueue = false
        requests = true
    }

    func selectRoot(_ destination: Destination) {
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

    func closeSettings() {
        settings = false
        settingsTopic = nil
        settingsTab = .audio
    }

    func navigateFromSettings(_ destination: Destination?) {
        closeSettings()
        quickQueue = false
        playerPane(.mini)
        if let destination { selectRoot(destination) }
        else { openRequestsTab() }
    }

    var layoutEditorAction: ((Destination) -> Void)? {
        guard model.canEdit else { return nil }
        return { destination in
            go(destination)
            editing = true
        }
    }

    var downloadSettingsAction: (() -> Void)? {
        guard let policy = player.downloads?.index?.policy else { return nil }
        return { downloadDraft = policy }
    }


    func refreshPreferences() {
        let affected = requested.filter { $0.weekly != nil || $0.personal }
        if !affected.isEmpty { reloadShelves(affected) }
    }

    func reloadShelves(_ rows: [HomeShelf]) {
        if !loadingShelves { refreshShelves = rows }
        else if !refreshShelves.isEmpty { refreshShelves = requested.filter { refreshShelves.contains($0) || rows.contains($0) } }
        shelfRetry += 1
    }

    func feedbackChanged() {
        #if os(iOS)
        WidgetActions.shared.sink?.refreshFeedback()
        #endif
        board.invalidate(.favorites)
        if albumPin != nil || phoneArtist { ratingRevision += 1 }
        else if home && (requested.contains(.favorites) || requested.contains(.rated)) {
            reloadShelves(requested.filter { $0 == .favorites || $0 == .rated })
        } else if detail?.kind == .smart || detail?.kind == .localSmart || tab == .favorites ||
                    source.rules.active || source.account != nil || source.artistSection.personal {
            refresh(reset: true)
        }
    }


    func back() {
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

    var detailMoreLabel: String {
        pageFailed != nil && pageFailed == detailRequest?.id ? "Retry loading more" : "Load more"
    }

    func requestMoreDetails() {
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
                latest.listenBrainzCounts.merge(page.listenBrainzCounts) { old, _ in old }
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

    func advance(_ step: Int) {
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
            listenBrainzCounts = page.listenBrainzCounts
        }
    }

    func backToList() {
        refocus = 0
        guard let parent = history.popLast() else { go(tab); return }
        restorePage(parent)
    }

    func restorePage(_ parent: ReturnPage) {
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
        listenBrainzCounts = parent.listenBrainzCounts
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

    func leaveExplore() {
        if television, detail == nil, let genre = guide?.genre, picks.contains(where: { $0.pin.id == genre.id }) {
            let shelf = discover ? DiscoverBlock.genres.displayKey : HomeShelf.genres.title
            restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks, next: next, queueExtent: queueExtent,
                                  shelf: "rows:" + shelf, pinID: genre.id, guide: nil, releasePages: [], owned: nil)
        }
        if television, let station = guide?.station, let shelf = picks.first(where: { $0.pin.id == station.id })?.shelf {
            restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks, next: next, queueExtent: queueExtent,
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

    func leaveCatalog() {
        if television, home, let pin = initialArtist?.homePin, model.layout.contains(pin) {
            restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks,
                                  next: next, queueExtent: queueExtent, shelf: "pins", pinID: pin.id,
                                  guide: guide, releasePages: releasePages, owned: owned)
        }
        initialArtist = nil
        lookup = nil
        catalog = false
    }

    func browseSection(_ section: FilteredSection) {
        browseList(section.source(onHome: home), anchor: section.key)
    }

    func browseList(_ route: BrowseSource, anchor: String) {
        guard !session.offlineOnly else { return }
        let parent = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks, next: next, queueExtent: queueExtent,
                                shelf: anchor, pinID: anchor, guide: guide, releasePages: releasePages,
                                owned: owned, reload: loading || failed)
        go(route.destination)
        history.append(parent)
        source = route
    }

    func leaveSection() {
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

    func go(_ section: Destination, _ pin: Pin? = nil, shelf: String? = nil, replaceCopy: Bool = false,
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
        #if os(iOS)
        if pin == nil && (fromDock || section != .playlists) {
            playlistDisplay.choose(.all)
            playlistDisplay.folderAnchors.removeAll()
        }
        #endif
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
            history.append(ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks,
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
    @ViewBuilder func smartRefresh(_ pin: Pin) -> some View {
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

    func refreshBoard() {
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

    @MainActor func libraryChanged() {
        visits.removeAll()
        for i in history.indices { history[i].reload = true }
        if access?.views.contains(source.albumView) != true { source.albumView = .mine }
        restored = nil
        membershipRevision += 1
        if !session.offlineOnly && tab != .downloads && !editing { refresh(reset: true) }
    }

    @MainActor private func reconcileLibrary(libraryEvent: Bool = false) async {
        do {
            let latest = try await session.refreshAccess()
            guard !Task.isCancelled else { return }
            guard libraryEvent || access != latest else { return }
            access = latest
            libraryChanged()
        } catch DNError.signedOut { forget() }
        catch { /* Keep the last online account while reconnecting. */ }
    }

    @MainActor private func observeLibrary() async {
        guard phase == .active, !session.offlineOnly else { return }
        // A prior local revision says nothing about changes while away. Keep the visible rows and scroll position.
        await reconcileLibrary()
        while access != nil && !Task.isCancelled && !session.offlineOnly {
            try? await session.readJamEvents(library: true) { await reconcileLibrary(libraryEvent: true) }
            do { try await Task.sleep(nanoseconds: 60_000_000_000) } catch { return }
            await reconcileLibrary()
        }
    }

    func refresh(reset: Bool = false) {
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
            listenBrainzCounts = [:]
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
            #if os(iOS) && canImport(WatchConnectivity)
            if let recent = result.recentPlays {
                PhoneWatchSessionBridge.shared.updateLibrary(player, albums: recent.albumNeighbors)
            }
            if phonePlaylists && next == nil {
                PhoneWatchSessionBridge.shared.updateLibrary(player, playlists: result.picks.prefix(64).map(\.pin))
            }
            #endif
            if next == nil { listenBrainzCounts = result.listenBrainzCounts }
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
