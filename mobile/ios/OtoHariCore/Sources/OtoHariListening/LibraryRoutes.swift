#if os(tvOS) || os(iOS)
import SwiftUI
import Combine
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

#if os(iOS)
struct HomeSwipeSample: Equatable {
    let owner: String
    let shelf: HomeShelf
    let pins: [Pin]
}

enum LibraryNavRoute: Hashable {
    case category(Destination)
    case section(key: String, returnHome: Bool, historyIndex: Int)
    case detail(id: String, kind: Pin.Kind, historyIndex: Int)
    case boardBlock(LibraryBlock, saved: Bool)
    case boardItem(String)
    case fileSearch
    case fileSearchBlock(LibraryBlock)
    case fileSearchItem(String)
    case playlistDiscovery
    case byEar
    case explore(String)
    case catalog(String)
    case weekly(WeeklyTab)
    case weeklySettings
    case discoverChoices
    case taste
    case recap(Int)
    case builder
    case smart
    case editions(String)
    case albumTransfers(String)
    case history
}

struct LibraryNavState: Equatable {
    struct HistoryEntry: Equatable {
        let destination: Destination
        let detail: Pin?
        let sectionKey: String?
        let returnHome: Bool
        let shelf: String?
        let fromSmart: Bool
        let hasByEar: Bool
        let guideID: String?
    }

    let tab: Destination
    let detail: Pin?
    let sectionKey: String?
    let returnHome: Bool
    let historyShelf: HomeShelf?
    let phoneSearch: Bool
    let requests: Bool
    let onBoard: Bool
    let downloadedHome: Bool
    let boardBlock: LibraryBlock?
    let boardSelected: String?
    let fileSearchActive: Bool
    let fileSearchBlock: LibraryBlock?
    let fileSearchSelected: String?
    let history: [HistoryEntry]
    let editionsPinID: String?
    let albumTransfers: String?
    let playlistDiscovery: Bool
    let byEarActive: Bool
    let exploreID: String?
    let catalogKey: String?
    let weekly: WeeklyTab?
    let weeklySettings: Bool
    let discoverChoices: Bool
    let taste: Bool
    let recap: Int?
    let builderActive: Bool
    let smart: Bool
    let historyOpen: Bool
}

enum LibraryNavSync {
    static func rootTab(for state: LibraryNavState) -> Destination? {
        if state.requests { return nil }
        if state.phoneSearch || state.tab == .all { return .all }
        if let first = state.history.first {
            switch first.destination {
            case .home: return .home
            case .discover: return .discover
            case .all: return .all
            default: return .collection
            }
        }
        if state.tab == .home || state.returnHome { return .home }
        if state.tab == .discover { return .discover }
        if state.tab == .queue { return .queue }
        return .collection
    }

    static func path(for state: LibraryNavState) -> [LibraryNavRoute] {
        if state.requests { return [] }
        var routes: [LibraryNavRoute] = []
        if state.fileSearchActive {
            routes.append(.fileSearch)
            if let block = state.fileSearchBlock {
                routes.append(.fileSearchBlock(block))
                if let selected = state.fileSearchSelected {
                    routes.append(.fileSearchItem(selected))
                }
            }
            return routes
        }
        if state.onBoard || state.downloadedHome {
            if let block = state.boardBlock {
                routes.append(.boardBlock(block, saved: state.downloadedHome))
                if let selected = state.boardSelected {
                    routes.append(.boardItem(selected))
                }
            }
            appendSubpages(for: state, into: &routes)
            return routes
        }

        let isLibraryCategory: (Destination, Bool, String?) -> Bool = { dest, returnHome, sectionKey in
            !returnHome && sectionKey == nil && !state.phoneSearch &&
                (Destination.library.contains(dest) || dest == .downloads || dest == .added)
        }

        if !state.history.isEmpty {
            for (idx, entry) in state.history.enumerated() {
                if idx == 0 && entry.detail == nil && isLibraryCategory(entry.destination, entry.returnHome, entry.sectionKey) {
                    routes.append(.category(entry.destination))
                }
                if entry.fromSmart {
                    routes.append(.smart)
                }
                if entry.hasByEar {
                    routes.append(.byEar)
                } else if entry.detail == nil, let guideID = entry.guideID {
                    routes.append(.explore(guideID))
                }
                if entry.detail == nil && (entry.sectionKey != nil || entry.returnHome) {
                    let key = entry.sectionKey ?? entry.shelf ?? entry.destination.rawValue
                    routes.append(.section(key: key, returnHome: entry.returnHome, historyIndex: idx))
                }
                if let pin = entry.detail {
                    routes.append(.detail(id: pin.id, kind: pin.kind, historyIndex: idx))
                }
            }
        }

        if let pin = state.detail {
            if state.history.isEmpty && isLibraryCategory(state.tab, state.returnHome, state.sectionKey) {
                routes.append(.category(state.tab))
            }
            routes.append(.detail(id: pin.id, kind: pin.kind, historyIndex: state.history.count))
        } else if state.sectionKey != nil || state.returnHome {
            let key = state.sectionKey ?? state.historyShelf?.rawValue ?? state.tab.rawValue
            routes.append(.section(key: key, returnHome: state.returnHome, historyIndex: state.history.count))
        } else if isLibraryCategory(state.tab, state.returnHome, state.sectionKey) {
            routes.append(.category(state.tab))
        }

        appendSubpages(for: state, into: &routes)
        return routes
    }

    private static func appendSubpages(for state: LibraryNavState, into routes: inout [LibraryNavRoute]) {
        if let pinID = state.editionsPinID {
            routes.append(.editions(pinID))
        } else if let transfers = state.albumTransfers {
            routes.append(.albumTransfers(transfers))
        } else if state.playlistDiscovery {
            routes.append(.playlistDiscovery)
        } else if state.byEarActive {
            routes.append(.byEar)
        } else if let exploreID = state.exploreID {
            routes.append(.explore(exploreID))
        } else if let catalogKey = state.catalogKey {
            routes.append(.catalog(catalogKey))
        } else if let weekly = state.weekly {
            routes.append(.weekly(weekly))
        } else if state.weeklySettings {
            routes.append(.weeklySettings)
        } else if state.discoverChoices {
            routes.append(.discoverChoices)
        } else if state.taste {
            routes.append(.taste)
        } else if let year = state.recap {
            routes.append(.recap(year))
        } else if state.builderActive {
            routes.append(.builder)
        } else if state.smart {
            routes.append(.smart)
        } else if state.historyOpen {
            routes.append(.history)
        }
    }
}
#endif

extension Library {
    #if os(iOS)
    var phoneRoute: String {
        if gridTarget != nil { return "editor" }
        if requests { return "requests" }
        if fileSearch != nil { return "downloads" }
        if catalog { return "catalog" }
        if smart { return "smart" }
        if playlistTool != nil { return "playlist-tools" }
        if builder != nil { return "builder" }
        if editing { return "layout" }
        return tab.rawValue + "/" + (detail?.id ?? "")
    }

    var navState: LibraryNavState {
        let activeBoard = downloadedHome ? downloadedBoard : board
        return LibraryNavState(
            tab: tab,
            detail: detail,
            sectionKey: source.section?.key,
            returnHome: source.returnHome,
            historyShelf: source.historyShelf,
            phoneSearch: phoneSearch,
            requests: requests,
            onBoard: onBoard,
            downloadedHome: downloadedHome,
            boardBlock: activeBoard.block,
            boardSelected: activeBoard.selected,
            fileSearchActive: fileSearch != nil,
            fileSearchBlock: fileSearch?.block,
            fileSearchSelected: fileSearch?.selected,
            history: history.map { page in
                LibraryNavState.HistoryEntry(
                    destination: page.source.destination,
                    detail: page.source.detail,
                    sectionKey: page.source.section?.key,
                    returnHome: page.source.returnHome,
                    shelf: page.shelf,
                    fromSmart: page.fromSmart,
                    hasByEar: page.byEar != nil,
                    guideID: page.guide?.navigationID
                )
            },
            editionsPinID: editions ? detail?.id : nil,
            albumTransfers: albumTransfers,
            playlistDiscovery: playlistDiscovery,
            byEarActive: byEar != nil,
            exploreID: (exploring || guide != nil) ? (guide?.navigationID ?? "charts") : nil,
            catalogKey: catalog ? (initialArtist?.id ?? (lookup ?? source.query)) : nil,
            weekly: weekly,
            weeklySettings: weeklySettings,
            discoverChoices: choices != nil,
            taste: taste,
            recap: recap,
            builderActive: builder != nil,
            smart: smart,
            historyOpen: historyOpen && !settings
        )
    }

    var computedNavPath: [LibraryNavRoute] {
        LibraryNavSync.path(for: navState)
    }

    var activeRootTab: Destination? {
        LibraryNavSync.rootTab(for: navState)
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
        guard !settings, !expanded, !playlistDiscovery, byEar == nil, !exploring, guide == nil, !catalog,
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

    private var libraryRootPreview: some View {
        let saved = player.downloads.map { session.offlineOnly || (board.saved ?? !$0.online) } ?? false
        let directory = model.library.directory && model.filters.onBoard(false).isEmpty
        return VStack(alignment: .leading, spacing: directory ? 0 : 14) {
            HStack {
                PhonePageTitle(language[.library])
                Spacer()
                if player.downloads != nil && !session.offlineOnly {
                    SubpageIconBadge(icon: "filter", active: saved)
                }
                if directory && saved {
                    PageAction(label: language[.searchDownloads], icon: "search", action: {})
                } else if !directory && !saved {
                    PageAction(label: language[.refresh], icon: "refresh_cw", action: {})
                }
                if model.canEdit {
                    PageAction(label: language[.savedEditLibrary], icon: "pencil", action: {})
                }
            }.padding(.vertical, directory ? 12 : 0)
            libraryBoardPreview
        }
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

    // Preserve just the first Home shelf. The current tab's picks can belong
    // to an entirely different destination when the listener swipes back.
    private var homeSwipeSample: HomeSwipeSample? {
        guard let owner = model.storageKey, home, !downloadedHome, !session.offlineOnly,
              let first = picks.first, let shelf = model.layout.shelves.first(where: { $0.title == first.shelf })
        else { return nil }
        let pins = picks.prefix(6).prefix { $0.shelf == first.shelf }.map(\.pin)
        return HomeSwipeSample(owner: owner, shelf: shelf, pins: pins)
    }

    @ViewBuilder private var homePreviewRows: some View {
        let pins = Array(model.layout.pins.prefix(6))
        if !pins.isEmpty {
            Text(language[.homePinned]).font(.headline)
            ForEach(pins.indices, id: \.self) { i in homePreviewLine(pins[i]) }
        }
        if pins.count < 5, let sample = lastHomeSample, sample.owner == model.storageKey,
           model.layout.shelves.contains(sample.shelf) {
            Text(model.layout.title(sample.shelf, language)).font(.headline)
            if sample.pins.first?.kind == .album {
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 2), spacing: 12) {
                    ForEach(sample.pins.indices, id: \.self) { index in
                        let pin = sample.pins[index]
                        VStack(alignment: .leading, spacing: 4) {
                            Color.clear.aspectRatio(1, contentMode: .fit)
                                .overlay {
                                    GeometryReader { area in
                                        AlbumThumbnail(session: session, id: pin.key,
                                                       side: area.size.width, memoryOnly: true)
                                    }
                                }
                            Text(pin.title).font(.headline)
                            Text(pin.detail).foregroundStyle(uiColors.muted).font(.subheadline)
                        }.lineLimit(1)
                    }
                }
            } else {
                ForEach(sample.pins.indices, id: \.self) { i in homePreviewLine(sample.pins[i]) }
            }
        }
    }

    private func homePreviewLine(_ pin: Pin) -> some View {
        HStack {
            if pin.kind == .artist || pin.kind == .album {
                AlbumThumbnail(session: session, id: pin.key, artist: pin.kind == .artist ? pin : nil,
                               memoryOnly: true)
            } else {
                AppGlyph(name: "pin").frame(width: 26, height: 26).foregroundStyle(uiColors.muted)
            }
            VStack(alignment: .leading) {
                Text(pin.title).font(.headline)
                Text(pin.detail).foregroundStyle(uiColors.muted).font(.subheadline)
            }.lineLimit(1)
        }
    }

    // A drag preview must not launch a second library query, consume a queue
    // continuation, begin a waveform decode or change the listener's settings.
    @ViewBuilder func swipePreview(_ origin: SwipeOrigin, step: Int) -> some View {
        switch origin {
        case .section:
            if let target = dockTarget(step: step) {
                if target.id == "settings" {
                    settingsDirectoryPreview
                } else {
                    VStack(alignment: .leading, spacing: 12) {
                        VStack(alignment: .leading, spacing: 12) {
                            if target.id == "home" {
                                let offline = session.offlineOnly || savedHome == true
                                PhoneHeader(offline: offline, settings: {})
                                if !offline {
                                    yearBanner
                                    homePreviewRows
                                }
                            } else if target.id == "requests" {
                                RequestPhoneHeader(downloads: false, close: {}, switchTab: {})
                            } else if target.id == "search" {
                                PhoneSearchHeader(input: .constant(""), libraryOnly: .constant(libraryOnly),
                                    hasQuery: false, corners: CGFloat(theme.style?.corners ?? 12),
                                    submit: {}, clear: {}, choose: { _ in }, downloads: nil,
                                    year: {}, playlists: {}, mixes: {}) { EmptyView() }
                            } else if target.id == "library" {
                                libraryRootPreview
                            } else {
                                PhonePageTitle(language[target.label])
                            }
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .clipped()
                        phoneDock(split: false, previewTab: target.route, previewRequests: target.id == "requests")
                            .padding(.horizontal, player.preferences.interfaceAppearance.floating ? 0 : -screenInset)
                    }.padding([.top, .horizontal], screenInset).foregroundStyle(uiColors.text)
                }
            }
        case .browsing, .settings, .player, .page:
            EmptyView()
        }
    }
    #endif
    // Keep the selected screen out of the generic type of every preceding
    // route. Nesting all five ViewBuilder chains exhausted the iPhone main
    // thread stack on a cold render. Defer construction until SwiftUI asks
    // for the selected page, after the routing frames have unwound.
    @inline(never)
    private func routePage<Content: View>(@ViewBuilder _ content: @escaping @MainActor () -> Content) -> AnyView {
        AnyView(LibraryContent(make: content))
    }

    func libraryRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
        #if os(iOS)
        if let style = fullVisual, player.current != nil, !expanded {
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
        } else if !settings && editing && onBoard {
            return routePage {
                LibraryEditor(model: model, language: language) { _ in editing = false }
            }
        } else if !settings && editing && discover {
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
        } else if !settings && editing {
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
        } else if !settings, let downloadDraft, let store = player.downloads {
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
        } else if !expanded && !quickQueue, let playlistTool {
            return routePage {
                PlaylistTools(session: session, tool: playlistTool, owner: model.storageKey, expired: forget,
                              changed: reconcilePlaylist, close: closePlaylist)
            }
        } else if !settings, let gridTarget {
            return routePage {
                GridEditor(prefs: player.preferences, profile: gridTarget, screenInset: screenInset) { self.gridTarget = nil }
            }
        } else {
            return nowPlayingRoutes(automaticLayout: automaticLayout, split: split, metrics: metrics)
        }
        #else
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
        #endif
    }

    #if os(iOS)
    func isTabletRailCollapsed(metrics: AdaptiveLayoutMetrics) -> Bool {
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
        EmptyView()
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

    func closePlaylistDiscovery() {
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

    func immersivePlayer(_ target: LayoutTarget) -> Bool {
        expanded && !playerQueue && !settings && gridTarget == nil && !timerOpen && actions == nil &&
            !lyrics && !showQueueSuggestions && ratingTrack == nil && player.current != nil &&
            target.resolve(player.preferences.grids)?.immersive == true
    }

    #if os(iOS)
    @ViewBuilder private func phoneNavigationPage<Content: View>(split: Bool, metrics: AdaptiveLayoutMetrics, @ViewBuilder _ content: () -> Content) -> some View {
        content()
            .padding(.vertical, screenInset)
            .padding(.leading, metrics.isTabletLayout ? 0 : screenInset)
            .padding(.trailing, split ? 0 : screenInset)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background(uiColors.canvas.ignoresSafeArea())
    }

    @ViewBuilder private func phoneRootScreen(split: Bool, metrics: AdaptiveLayoutMetrics, isTop: Bool) -> some View {
        if activeRootTab == nil {
            RequestList(session: session, player: player, expired: forget) { requests = false }
        } else if (activeRootTab == .collection && (!isTop || !onBoard || board.block != nil))
            || (downloadedHome && !isTop && downloadedBoard.block != nil) {
            boardRootSnapshot(downloaded: downloadedHome)
        } else if !isTop, let first = history.first, first.source.detail == nil, first.source.section == nil, !first.source.returnHome {
            snapshotPage(first)
        } else {
            browsing(split: split && recap == nil, metrics: metrics)
        }
    }

    @ViewBuilder private func phoneDestinationView(_ route: LibraryNavRoute, automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics, isTop: Bool) -> some View {
        switch route {
        case .editions:
            if let detail, detail.kind == .album {
                AlbumVersions(session: session, player: player, library: tracks, libraryComplete: completeAlbum,
                              pin: detail, profile: album.profile, expired: forget, open: {
                    editions = false
                    go(tab, $0, replaceCopy: true)
                }) { editions = false }
            }
        case .albumTransfers(let group):
            ServerDownloadList(session: session, player: player, expired: forget, group: group) {
                self.albumTransfers = nil
            }
        case .playlistDiscovery:
            playlistDiscoveryPage(tablet: metrics.isTabletLayout)
        case .byEar:
            if let activeByEar = byEar ?? history.last(where: { $0.byEar != nil })?.byEar {
                byEarPage(activeByEar, tablet: metrics.isTabletLayout)
            }
        case .explore:
            explorePage(tablet: metrics.isTabletLayout)
        case .catalog:
            catalogPage(tablet: metrics.isTabletLayout)
        case .weekly(let initial):
            let origin = selectedPick == nil ? nil : restored
            let leave = {
                weekly = nil
                selectedPick = nil
                refreshPreferences()
            }
            WeeklyPicks(session: session, player: player, initial: initial, selected: selectedPick, expired: forget,
                        open: { go(tab, $0, shelf: origin?.shelf, returnKey: origin?.pinID) }, close: leave)
                .modifier(artistSelection("weekly", leave: leave))
        case .weeklySettings:
            WeeklySettings(session: session, expired: forget) { weeklySettings = false }
        case .discoverChoices:
            DiscoverChoicesScreen(session: session, initial: choices ?? "", expired: forget) {
                choices = nil
                refreshPreferences()
            }
        case .taste:
            TasteView(session: session, seeds: [], expired: forget, first: groupFirst) {
                taste = false
                groupFirst = nil
                refreshPreferences()
            }
        case .recap(let year):
            YearReview(session: session, player: player, model: model, initial: year, expired: forget,
                       open: { go(tab, $0) }, phone: YearActions(settings: { settings = true },
                            selectYear: { recap = $0 })) { recap = nil }
        case .builder:
            if let mixSource = builder {
                MixBuilder(session: session, player: player, model: model, expired: forget,
                           open: { builder = nil; go(tab, $0) }, source: mixSource) { builder = nil }
            }
        case .smart:
            SmartPlaylists(session: session, model: model, player: player, initial: smartInitial,
                           initialDN: source.accountPlaylist,
                           initialNames: filterArtistNames, expired: forget,
                           select: { shuffling = nil; collections = $0 },
                           open: { pin in
                               let fromManager = smartTarget == nil
                               closeSmart()
                               if detail?.id != pin.id { go(tab, pin, fromSmart: fromManager) }
                           }, target: smartTarget, changed: smartChanged, close: closeSmart)
                .modifier(PhoneSelectionScope(session: session, player: player, layout: model.layout,
                                              route: ["smart"], expired: forget, add: {
                    closeSmart()
                    playlistTool = .add($0)
                }, model: phoneSelection))
        case .history:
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
        case .fileSearch:
            if !isTop {
                VStack(alignment: .leading, spacing: 12) {
                    SubpageHeader(title: language[.searchDownloads], backLabel: language[.back], back: {})
                    Spacer(minLength: 0)
                }
            } else {
                browsing(split: split && recap == nil, metrics: metrics)
            }
        case .fileSearchBlock(let block):
            if !isTop {
                VStack(alignment: .leading, spacing: 12) {
                    SubpageHeader(title: model.library.label(block, language), eyebrow: language[.downloads], backLabel: language[.back], back: {})
                    Spacer(minLength: 0)
                }
            } else {
                browsing(split: split && recap == nil, metrics: metrics)
            }
        case .fileSearchItem:
            browsing(split: split && recap == nil, metrics: metrics)
        case .boardBlock(let block, let saved):
            if !isTop {
                VStack(alignment: .leading, spacing: 12) {
                    SubpageHeader(title: model.library.label(block, language), eyebrow: saved ? language[.downloads] : language[.library], backLabel: language[.back], back: {})
                    Spacer(minLength: 0)
                }
            } else {
                browsing(split: split && recap == nil, metrics: metrics)
            }
        case .boardItem:
            browsing(split: split && recap == nil, metrics: metrics)
        case .category:
            if !isTop, let first = history.first, first.source.detail == nil {
                snapshotPage(first)
            } else {
                browsing(split: split && recap == nil, metrics: metrics)
            }
        case .section(_, _, let idx), .detail(_, _, let idx):
            if history.indices.contains(idx) {
                snapshotPage(history[idx])
            } else {
                browsing(split: split && recap == nil, metrics: metrics)
            }
        }
    }

    @ViewBuilder private func boardRootSnapshot(downloaded: Bool) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if downloaded {
                PhoneHeader(offline: true, settings: {})
                libraryBoardPreview
            } else {
                libraryRootPreview
            }
            Spacer(minLength: 0)
        }
    }

    @ViewBuilder private func snapshotPage(_ page: ReturnPage) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            if let pin = page.source.detail {
                if pin.kind == .album {
                    PhoneAlbumBar(pinned: true, back: {}) { EmptyView() }
                } else {
                    SubpageHeader(title: pin.title, eyebrow: pin.label(language), backLabel: language[.back], back: {})
                }
            } else if let section = page.source.section {
                SubpageHeader(title: section.name, backLabel: language[.back], back: {})
            } else if let shelf = page.source.historyShelf {
                SubpageHeader(title: model.layout.title(shelf, language), backLabel: language[.back], back: {})
            } else if let category = LibraryPages.categories.first(where: { $0.destination == page.source.destination }) {
                categoryHeader(category)
            } else if page.source.destination == .home {
                PhoneHeader(offline: session.offlineOnly || savedHome == true, settings: {})
                if !downloadedHome { yearBanner }
            } else {
                PhonePageTitle(navigationLabel(page.source.destination))
            }
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 10) {
                    if let pin = page.source.detail, pin.kind == .album {
                        HStack(spacing: 12) {
                            AlbumThumbnail(session: session, id: pin.key, side: 64)
                            VStack(alignment: .leading, spacing: 3) {
                                Text(pin.title).font(.title3.bold()).foregroundStyle(uiColors.heading)
                                if !pin.detail.isEmpty { Text(pin.detail).font(.subheadline).foregroundStyle(uiColors.muted) }
                            }
                        }
                    }
                    if !page.picks.isEmpty {
                        ForEach(page.picks.prefix(20), id: \.pin.id) { pick in
                            HStack(spacing: 10) {
                                AlbumThumbnail(session: session, id: pick.pin.directTrack?.albumId ?? pick.pin.key,
                                               side: 44, artist: pick.pin.kind == .artist ? pick.pin : nil)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(pick.pin.title).font(.body.weight(.semibold)).foregroundStyle(uiColors.text)
                                    if !pick.pin.detail.isEmpty { Text(pick.pin.detail).font(.caption).foregroundStyle(uiColors.muted) }
                                }.lineLimit(1)
                            }
                        }
                    } else {
                        ForEach(page.tracks.prefix(20)) { track in
                            HStack(spacing: 10) {
                                AlbumThumbnail(session: session, id: track.albumId, side: 44)
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(track.title).font(.body.weight(.semibold)).foregroundStyle(uiColors.text)
                                    Text(track.artistName).font(.caption).foregroundStyle(uiColors.muted)
                                }.lineLimit(1)
                            }
                        }
                    }
                }
            }
        }
    }

    private func popNavRoute(_ route: LibraryNavRoute) {
        switch route {
        case .editions: editions = false
        case .albumTransfers: albumTransfers = nil
        case .playlistDiscovery: closePlaylistDiscovery()
        case .byEar: byEar = nil
        case .explore: leaveExplore()
        case .catalog: leaveCatalog()
        case .weekly:
            weekly = nil
            selectedPick = nil
            refreshPreferences()
        case .weeklySettings: weeklySettings = false
        case .discoverChoices:
            choices = nil
            refreshPreferences()
        case .taste:
            taste = false
            groupFirst = nil
            refreshPreferences()
        case .recap: recap = nil
        case .builder: builder = nil
        case .smart: closeSmart()
        case .history: historyOpen = false
        case .fileSearchItem: fileSearch?.back()
        case .fileSearchBlock: fileSearch?.back()
        case .fileSearch: fileSearch = nil
        case .boardItem: (downloadedHome ? downloadedBoard : board).back()
        case .boardBlock: (downloadedHome ? downloadedBoard : board).back()
        case .detail: backToList()
        case .section: leaveSection()
        case .category: go(.collection)
        }
    }
    #endif

    private func nowPlayingRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
        let activeLayout = player.preferences.layoutOverride ?? automaticLayout
        #if os(iOS)
        let activeRailTab: Destination? = requests ? nil : (fromSearch || fileSearch != nil ? .all : tab)
        let popAllowed = !settings && !phoneSelection.isSelecting && !editing && !editingPlaylist && playlistWrite == nil &&
            gridTarget == nil && downloadDraft == nil && dnDraft == nil && !filtering &&
            !managingSections && sectionDraft == nil && playlistTool == nil && collections == nil && selection == nil
        let activePath = computedNavPath
        return routePage {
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
                HStack(spacing: metrics.isTabletLayout ? 20 : 36) {
                    NavigationStack(path: $navPath) {
                        phoneNavigationPage(split: split, metrics: metrics) {
                            phoneRootScreen(split: split, metrics: metrics, isTop: activePath.isEmpty)
                        }
                        .toolbar(.hidden, for: .navigationBar)
                        .interactivePop(enabled: false)
                        .navigationDestination(for: LibraryNavRoute.self) { route in
                            let isTop = activePath.last == route
                            phoneNavigationPage(split: split, metrics: metrics) {
                                phoneDestinationView(route, automaticLayout: automaticLayout, split: split, metrics: metrics, isTop: isTop)
                            }
                            .toolbar(.hidden, for: .navigationBar)
                            .interactivePop(enabled: popAllowed)
                        }
                    }
                    .padding(.vertical, -screenInset)
                    .padding(.leading, metrics.isTabletLayout ? 0 : -screenInset)
                    .padding(.trailing, split ? 0 : -screenInset)
                    .onAppear {
                        let target = computedNavPath
                        if navPath != target {
                            var t = Transaction(); t.disablesAnimations = true
                            withTransaction(t) { navPath = target }
                        }
                    }
                    .onChange(of: navState) { [oldState = navState] nextState in
                        let nextPath = LibraryNavSync.path(for: nextState)
                        guard navPath != nextPath else { return }
                        let rootChanged = LibraryNavSync.rootTab(for: oldState) != LibraryNavSync.rootTab(for: nextState)
                        if rootChanged {
                            var t = Transaction(); t.disablesAnimations = true
                            withTransaction(t) { navPath = nextPath }
                        } else {
                            navPath = nextPath
                        }
                    }
                    .onChange(of: navPath) { nextPath in
                        let expected = computedNavPath
                        guard nextPath != expected, nextPath.count < expected.count else { return }
                        let popped = expected[nextPath.count..<expected.count].reversed()
                        for route in popped {
                            popNavRoute(route)
                        }
                    }
                    .sectionSwipe(dockSwipePage(split: split || metrics.isTabletLayout)) { step in
                        if let target = dockTarget(step: step) {
                            selectDockItem(target)
                        }
                    }
                    .background { playlistActionTarget }
                    .modifier(PhoneDock(controls: phoneDock(split: split, tablet: metrics.isTabletLayout), inset: screenInset))
                    if split {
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
                    }
                }
                .padding(.leading, metrics.isTabletLayout ? screenInset : 0)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .onAppear { if player.current == nil { playerOrigin = nil } }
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
                let usesCalderaBackdrop = television && activeLayout.resolve(player.preferences.grids) == nil
                VStack(spacing: usesCalderaBackdrop ? 8 : 0) {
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
                .background {
                    if usesCalderaBackdrop {
                        uiColors.canvas
                            .ignoresSafeArea()
                    }
                }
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
    // The player stays mounted behind its sheets. A drag in Lyrics or the
    // track menu must scroll that sheet, never open Queue underneath it.
    private var playerSwipeAvailable: Bool {
        player.current != nil && !playerQueue && !lyrics && !timerOpen && !settings &&
            !showQueueSuggestions && playerActions == nil && actions == nil &&
            ratingTrack == nil && radioTrack == nil && playlistTool == nil &&
            gridTarget == nil && fullVisual == nil
    }

    private func moveFromPlayerSwipe(_ pane: PlayerPane) {
        guard playerSwipeAvailable else { return }
        playerPane(pane)
    }

    private var phonePlayerMove: ((PlayerPane) -> Void)? {
        guard playerSwipeAvailable else { return nil }
        return moveFromPlayerSwipe
    }

    private func immersivePlayerContent(_ activeLayout: LayoutTarget) -> some View {
        LibraryContent { self.playerPanel(target: activeLayout) }
            .background { playlistActionTarget }
            .playerSwipe(.playing, enabled: playerSwipeAvailable, scroll: .bottom, move: moveFromPlayerSwipe)
            .statusBarHidden()
            .persistentSystemOverlays(.hidden)
            .accessibilityElement(children: .contain)
            .accessibilityLabel("Now Playing")
            .accessibilityAction(.escape) { collapsePlayer() }
            .accessibilityAction(named: Text("Back to music")) { collapsePlayer() }
    }

    private func phonePlayerHeader(_ grid: PlayerGrid) -> some View {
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
    }

    private func phonePlayerContent(_ activeLayout: LayoutTarget, portrait: Bool, grid: PlayerGrid) -> some View {
        LibraryContent {
            self.playerPanel(target: activeLayout, portrait: portrait, layout: grid)
        }
        .background { PlayerScreen(player: player) }
        .background { playlistActionTarget }
        .contextualPopoverOrSheet(item: $playerActions) { track in
            playerActionSheet(track, target: activeLayout)
        }
    }

    @ViewBuilder func phoneExpandedPlayer(automaticLayout: LayoutTarget, activeLayout: LayoutTarget,
                                          grid: PlayerGrid, overlay: Bool) -> some View {
        // Presenting a child sheet must not replace or inset the immersive grid below it.
        if grid.immersive && player.current != nil {
            immersivePlayerContent(activeLayout)
        } else {
            let portrait = automaticLayout != .phoneLandscape && automaticLayout != .tv
            PhoneGridFrame(grid: grid, overlay: overlay, move: phonePlayerMove, header: {
                self.phonePlayerHeader(grid)
            }) {
                self.phonePlayerContent(activeLayout, portrait: portrait, grid: grid)
            }
        }
    }

    @ViewBuilder func phoneExpandedPlayerSheet(automaticLayout: LayoutTarget, activeLayout: LayoutTarget) -> some View {
        let grid = PlayerGrid.defaultGrid(for: activeLayout, grids: player.preferences.grids, bar: player.preferences.timeline)
        let inset = grid.immersive && player.current != nil ? CGFloat.zero : screenInset
        // Switching the content in the artwork tile must not reserve a new header row.
        let overlay = grid.overlayHeader && !inlineLyrics
        phoneExpandedPlayer(automaticLayout: automaticLayout, activeLayout: activeLayout, grid: grid, overlay: overlay)
            .padding(overlay ? 0 : inset)
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .background { AlbumBackdrop() }
            .presentationDragIndicator(settings ? .hidden : .visible)
            .sheet(isPresented: $playerQueue) {
                phoneQueueSheet(fromPlayer: true, activeLayout: activeLayout)
            }
            .sheet(isPresented: $lyrics) {
                phoneLyricsSheet
            }
            .sheet(isPresented: $timerOpen) {
                phoneSleepSheet
            }
            .contextualPopoverOrSheet(item: $ratingTrack) { track in
                phoneRatingSheet(track)
            }
            .contextualPopoverOrSheet(item: $radioTrack) { track in
                phoneRadioSheet(track)
            }
            .sheet(isPresented: Binding(get: { !playerQueue && showQueueSuggestions }, set: { if !$0 { showQueueSuggestions = false } })) {
                phoneSuggestionsSheet
            }
            .contextualPopoverOrSheet(item: Binding(get: { !playerQueue ? actions : nil }, set: { if $0 == nil { actions = nil } })) { track in
                phoneTrackActionsSheet(track, target: activeLayout)
            }
            .sheet(item: Binding(get: { !playerQueue ? playlistTool : nil }, set: { if $0 == nil { playlistTool = nil } })) { tool in
                PlaylistTools(session: session, tool: tool, owner: model.storageKey, expired: forget,
                              changed: reconcilePlaylist, close: closePlaylist)
                    .padding(screenInset)
                    .listeningSheetSurface()
                    .presentationDragIndicator(.visible)
            }
            .settingsPage(presented: settings) {
                phoneSettings(automaticLayout: automaticLayout)
            }
            .interactiveDismissDisabled(settings)
            .fullScreenCover(item: Binding(get: { settings ? nil : gridTarget }, set: { gridTarget = $0 })) { target in
                GridEditor(prefs: player.preferences, profile: target, screenInset: screenInset) {
                    self.gridTarget = nil
                }
                .padding(screenInset)
                .listeningSheetSurface()
            }
            .fullScreenCover(item: $fullVisual) { style in
                if player.current != nil {
                    FullVisual(player: player, session: session, style: style, change: { fullVisual = $0 }, close: { fullVisual = nil })
                        .background { PlayerScreen(player: player) }
                }
            }
    }

    @ViewBuilder func phoneQueueSheet(fromPlayer: Bool, activeLayout: LayoutTarget) -> some View {
        VStack(spacing: 10) { queuePanel }
            .padding(screenInset)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .background { AlbumBackdrop() }
            .background { playlistActionTarget }
            .presentationDragIndicator(.visible)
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
            .contextualPopoverOrSheet(item: $actions) { track in
                phoneTrackActionsSheet(track, target: activeLayout)
            }
            .sheet(item: $playlistTool) { tool in
                PlaylistTools(session: session, tool: tool, owner: model.storageKey, expired: forget,
                              changed: reconcilePlaylist, close: closePlaylist)
                    .padding(screenInset)
                    .listeningSheetSurface()
                    .presentationDragIndicator(.visible)
            }
            .sheet(isPresented: $showQueueSuggestions) {
                phoneSuggestionsSheet
            }
    }

    @ViewBuilder func phoneSettings(automaticLayout: LayoutTarget) -> some View {
        let editorPresented = Binding<Bool>(
            get: { editing || gridTarget != nil || historyOpen || downloadDraft != nil },
            set: { open in
                guard !open else { return }
                closeHomeEditor()
                gridTarget = nil
                historyOpen = false
                downloadDraft = nil
            }
        )
        PlaybackSettings(session: session, player: player, prefs: player.preferences, automaticLayout: automaticLayout,
                         back: closeSettings, signOut: forget, editGrid: { gridTarget = $0 }, history: { historyOpen = true },
                         navigate: navigateFromSettings,
                         layoutEditor: layoutEditorAction,
                         downloadOptions: downloadSettingsAction, swipeBack: true,
                         selected: $settingsTopic, settingsTab: $settingsTab)
            .fullScreenCover(isPresented: editorPresented) {
                Group {
                    if editing && onBoard {
                        LibraryEditor(model: model, language: language) { _ in editing = false }
                    } else if editing && discover {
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
                    } else if editing {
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
                    } else if let gridTarget {
                        GridEditor(prefs: player.preferences, profile: gridTarget, screenInset: screenInset) {
                            self.gridTarget = nil
                        }
                    } else if historyOpen {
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
                    } else if let downloadDraft, let store = player.downloads {
                        DownloadOptions(store: store, draft: downloadDraft, lists: model.layout.smart, filters: model.filters, session: session) {
                            self.downloadDraft = nil
                        }
                    }
                }
                .padding(screenInset)
                .listeningSheetSurface()
            }
    }

    @ViewBuilder var phoneLyricsSheet: some View {
        if let track = player.current {
            LyricsView(session: session, track: track, player: player, close: { lyrics = false })
                .id(track.id)
                .padding(screenInset)
                .background { if expanded { PlayerScreen(player: player) } }
                .listeningSheetSurface()
                .presentationDragIndicator(.visible)
        }
    }

    var phoneSleepSheet: some View {
        SleepPanel(player: player) { timerOpen = false }
            .presentationDragIndicator(.visible)
    }

    func phoneRatingSheet(_ track: Track) -> some View {
        ScrollView {
            VStack(spacing: 18) {
                HStack {
                    Spacer()
                    PhoneAlbumButton(label: language[.close], icon: "x") { ratingTrack = nil }
                }
                Text(track.title).font(.title2.bold()).lineLimit(2).multilineTextAlignment(.center)
                Text(track.artistName).foregroundStyle(.secondary)
                Feedback(session: session, track: track, store: player.downloads, changed: feedbackChanged).id(track.id)
            }.padding(20)
        }
        .listeningSheetSurface()
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }

    func phoneRadioSheet(_ track: Track) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                PhoneAlbumButton(label: language[.back], icon: "chevron_left", raised: false) { radioTrack = nil }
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
                }.padding(4)
            }
        }
        .padding(screenInset)
        .listeningSheetSurface()
        .presentationDragIndicator(.visible)
    }

    var phoneSuggestionsSheet: some View {
        SuggestionList(session: session, player: player, expired: forget) { showQueueSuggestions = false }
            .id(player.queueID)
            .padding(screenInset)
            .listeningSheetSurface()
            .presentationDragIndicator(.visible)
    }

    @ViewBuilder func phoneTrackActionsSheet(_ track: Track, target: LayoutTarget) -> some View {
        if expanded && !playerQueue {
            playerActionSheet(track, target: target)
        } else {
            browseTrackMenu(track, target: target).id(track.id)
        }
    }
    #endif

    func forget() {
        signOut()
    }

    private var navigationItems: [Destination] {
        if session.offlineOnly { return [.home, .downloads, .collection, .queue] }
        return [.home, .discover, .all, .collection, .queue]
    }

    func navigationLabel(_ section: Destination) -> String {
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


    func savedQueueSheet(_ filter: QueueFilter, store: SavedQueues) -> some View {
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
                .onAppear { lastHomeSample = homeSwipeSample }
                .onChange(of: homeSwipeSample) { sample in
                    if let sample { lastHomeSample = sample }
                }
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
        if television, let year = recap {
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

    func browsing(split: Bool, metrics: AdaptiveLayoutMetrics) -> some View {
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
                #if os(tvOS)
                if split {
                    GeometryReader { panel in
                        playerPanel(target: player.preferences.layoutOverride ?? windowTarget(panel.size))
                    }
                }
                #endif
            }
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
    var fileSearchObserver: AnyPublisher<Void, Never> {
        guard let fileSearch else { return Empty().eraseToAnyPublisher() }
        return fileSearch.$block.dropFirst().map { _ in () }
            .merge(with: fileSearch.$selected.dropFirst().map { _ in () })
            .eraseToAnyPublisher()
    }

    var selectionRoute: [String] {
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
    }
    #endif
}
#endif
