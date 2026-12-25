#if os(tvOS) || os(iOS)
import SwiftUI
import Combine
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

extension Library {
    #if os(iOS)
    var phoneRoute: String {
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
    @ViewBuilder func swipePreview(_ origin: SwipeOrigin, step: Int) -> some View {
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
    // Keep the selected screen out of the generic type of every preceding
    // route. Nesting all five ViewBuilder chains exhausted the iPhone main
    // thread stack on a cold render. Defer construction until SwiftUI asks
    // for the selected page, after the routing frames have unwound.
    @inline(never)
    private func routePage<Content: View>(@ViewBuilder _ content: @escaping @MainActor () -> Content) -> AnyView {
        AnyView(LibraryContent(make: content))
    }

    func libraryRoutes(automaticLayout: LayoutTarget, split: Bool, metrics: AdaptiveLayoutMetrics) -> AnyView {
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

    var phoneEdgeBackAction: (() -> Void)? {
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
        .preserveEdgeBackExclusion()
    }
    #endif
}
#endif
