import OtoHariCore

extension LibraryBlock {
    static func browsePage(for destination: Destination) -> LibraryBlock? {
        if destination == .added { return .added }
        return LibraryPages.categories.first { $0.destination == destination }
    }

    // Recently added has its own route and order, but shares the Albums view preferences.
    var categoryDisplayPage: LibraryBlock { self == .added ? .albums : self }

    // Offline shelves share the Tracks navigation route. Resolve the display
    // separately so that Back and playback keep using the original shelf key.
    func savedCategoryPage(shelfKey: String? = nil, filters: [FilteredSection] = []) -> LibraryBlock? {
        guard let shelfKey else {
            return LibraryPages.categories.contains(categoryDisplayPage) ? categoryDisplayPage : nil
        }
        switch HomeShelf(rawValue: shelfKey) {
        case .added, .libraryAlbums, .played: return .albums
        case .libraryArtists: return .artists
        default:
            guard let section = filters.first(where: { $0.key == shelfKey }), section.kind != .songs else { return nil }
            return LibraryBlock.browsePage(for: section.destination)
        }
    }
}

extension BrowseSource {
    var phoneCategoryPage: LibraryBlock? {
        detail == nil ? LibraryBlock.browsePage(for: destination) : nil
    }

    // Saved sections own the query and ordering, even when their results use
    // the same album, artist or song tiles as a regular Library page.
    var fixedCategoryOrder: Bool { section != nil || destination == .added }
}

extension AdaptiveLayoutMetrics {
    // A short window can lose the whole list to two tool rows, selection and the dock.
    // Keep the category title and search input fixed when moving tools into the list.
    var compactLibraryWindow: Bool { !television && height < 500 }

    func scrollsLibraryTools(accessibilityText: Bool) -> Bool {
        compactLibraryWindow || (!television && accessibilityText)
    }
}

#if os(tvOS) || os(iOS)
import SwiftUI
import Combine
import OtoHariHome
import OtoHariPlayback

struct LoadingPlaylistRow: View {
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

extension Library {
    var showsBrowseFilters: Bool {
        guard recap == nil, !requests, fileSearch == nil else { return false }
        if source.fixedCategoryOrder { return phoneLibraryPage != nil }
        return source.searchable && (television || tab != .downloads || detail != nil)
    }

    func scrollsBrowseFilters(_ metrics: AdaptiveLayoutMetrics) -> Bool {
        #if os(iOS)
        return phoneLibraryPage != nil && metrics.scrollsLibraryTools(accessibilityText: searchTextSize.isAccessibilitySize)
        #else
        return false
        #endif
    }

    #if os(iOS)
    @ViewBuilder func categorySearchField(_ metrics: AdaptiveLayoutMetrics) -> some View {
        // Keep the field mounted while typing switches results to hints and back.
        if (phonePlaylists && (playlistDisplay.searching || !source.query.isEmpty)) ||
            (phoneCategory && !source.fixedCategoryOrder && categorySearching) {
            librarySearchField.font(.subheadline)
                .padding(.bottom, phoneCategory && !scrollsBrowseFilters(metrics) ? 14 : 0)
        }
    }
    #endif

    @ViewBuilder var filters: some View {
        #if os(iOS)
        if let page = phoneLibraryPage, source.fixedCategoryOrder {
            categoryCommands(page).font(.subheadline)
        } else { browseControls }
        #else
        browseControls
        #endif
    }

    private var browseControls: some View {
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
                             folders: canOrganizePlaylists ? { toggleFolderView() } : nil, loadingFolders: openingFolder != nil,
                             hasQuery: !source.query.isEmpty, clear: {
            search = ""
            if !source.query.isEmpty { submitSearch() }
        }, options: playlistOptions)
        playlistBreadcrumbs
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
        if !phoneSearch && !phonePlaylists && !phoneCategory { librarySearchField }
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

    func submitSearch() { filterArtists(source.artistScope, rememberTerm: true) }

    func filterArtists(_ scope: ArtistScope, rules: SmartRules? = nil, category: Destination? = nil,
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
    private var alphabetEnabled: Bool {
        phoneCategory && !source.fixedCategoryOrder && AlphabetJump.enabled(source.librarySort, count: picks.count + tracks.count)
    }
    #endif

    func results(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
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
            .task(id: playlistDisplay.scope) {
                guard phonePlaylists, restored == nil,
                      let key = playlistDisplay.folderAnchors[playlistDisplay.scope] else { return }
                await Task.yield()
                if !Task.isCancelled { proxy.scrollTo("item:rows:Playlists:" + key, anchor: .top) }
            }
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
        }
    }

    private func changeArtistSection(_ artist: Pin, section: ArtistSection, release: LibraryRelease) {
        source = BrowseSource(tab, detail: artist, query: source.query, artistScope: source.artistScope, artistSection: section, release: release)
        restored = nil
        refresh(reset: true)
    }

    @ViewBuilder func artistHeader(_ artist: Pin) -> some View {
        let change: (ArtistSection, LibraryRelease) -> Void = { changeArtistSection(artist, section: $0, release: $1) }
        #if os(iOS)
        if phoneArtist {
            PhoneArtistOverview(model: model, player: player, session: session, artist: artist, canPlay: !tracks.isEmpty,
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
        BrowseScrollView {
            LazyVStack(spacing: television ? 24 : 14) {
                #if os(iOS)
                if showsBrowseFilters && scrollsBrowseFilters(metrics) {
                    LibraryContent { self.filters }
                }
                #endif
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
                PhoneAlbumBar(pinned: true, back: { shuffling = nil; backToList() }) { EmptyView() }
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
        .id(resultIdentity)
    }

    private var resultIdentity: String {
        // See all can be several screens down the overview. Start the new list at its own header.
        if let artist = phoneArtistPin { return artist.id + ":" + source.artistSection.rawValue }
        return detail?.id ?? tab.rawValue + source.query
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
        if tab == .added && detail == nil && phoneLibraryPage == nil {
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
        if phoneTrackFilters && !source.fixedCategoryOrder && quickFilters {
            PhoneTrackFilters(rules: source.rules, favoritesPage: tab == .favorites, apply: { updated in
                filterArtists(source.artistScope, rules: updated, clearOrder: true)
            }, edit: { filtering = true }, saveSmart: saveFilteredRules,
                addTracks: addFilteredSongs).id("track-filters")
        }
        #endif
        if television, let section = source.section {
            HStack {
                Button(source.returnHome ? language[.pinBackHome] : language[.pinBackLibrary], action: leaveSection)
                Text(section.name).font(.headline).foregroundStyle(.tint)
            }
            if let store = player.downloads, let collection = DownloadCollection(section) {
                CollectionAction(store: store, source: collection) { downloadDraft = $0 }
            }
        } else if source.section == nil && !phoneSearch && canSaveFilter && (television || !source.filterable) {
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
        else if source.section != nil && !television && tracks.isEmpty && picks.isEmpty && next == nil {
            Text(language[.searchNoMatch]).foregroundStyle(.secondary)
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
            Text(listenBrainzCounts.isEmpty ? "In your library · ListenBrainz chart unavailable" : "In your library · ListenBrainz top 50 first")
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
            if let pin = albumPin, !session.offlineOnly, player.downloads?.online != false {
                SimilarAlbumsByEar(session: session, id: pin.key, place: album.profile?.place, expired: forget) { go(tab, $0) }
            }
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

    var phoneLibraryPage: LibraryBlock? {
        guard !television, !phoneSearch else { return nil }
        return source.phoneCategoryPage
    }

    #if os(iOS)
    func categoryHeader(_ page: LibraryBlock, route: BrowseSource) -> some View {
        let title = route.section?.name ?? language[page.heading]
        return HStack(spacing: 6) {
            PhoneAlbumButton(label: language[.back], icon: "chevron_left", raised: false) {
                if route.section != nil || route.returnHome { leaveSection() } else { go(.collection) }
            }
            AppGlyph(name: page.directoryGlyph).frame(width: 20, height: 20)
            Text(title).font(.title2.bold()).foregroundStyle(uiColors.accent).lineLimit(2)
                .needleHeading(title).accessibilityAddTraits(.isHeader)
            Spacer(minLength: 0)
        }
    }

    private func categoryCommands(_ page: LibraryBlock) -> some View {
        let rows = tracks
        return PhoneCategoryCommands(session: session, player: player, layout: model.layout, title: source.section?.name ?? language[page.heading],
            picks: picks, tracks: rows, next: more, expired: forget, cancelShuffle: { shuffling = nil }) {
                shuffleButton(rows, query: more == nil ? nil : source, albumStyle: true)
            } filter: {
                if !source.fixedCategoryOrder { categoryFilter(page) }
            } options: {
                categoryOptions(page.categoryDisplayPage, rows: rows)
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
        if let section = source.section, let store = player.downloads, let collection = DownloadCollection(section) {
            CollectionAction(store: store, source: collection, browseAction: true) { downloadDraft = $0 }
        }
        if !rows.isEmpty {
            Button("Add to Up Next") { shuffling = nil; player.enqueue(rows, placement: .upNext, session: session) }
            if !session.offlineOnly { Button("Add to playlist") { playlistTool = .add(rows) } }
            Button("Select tracks") { phoneSelection.activate(rows) }
        }
        if model.canEdit {
            Divider()
            if page != .genres {
                Button { model.togglePageGrid(page) } label: {
                    Label(display.grid ? "List view" : "Grid view", systemImage: display.grid ? "list.bullet" : "square.grid.2x2")
                }
                if display.grid { gridColumnPicker(page) }
            }
            compactRowsOption(page)
        }
        if let draft = source.devicePlaylist {
            Button("Save as smart playlist") { smartInitial = draft; smart = true }
        }
    }

    var searchPage: LibraryBlock? {
        guard phoneSearch, tab != .playlists else { return nil }
        return LibraryPages.categories.first { $0.destination == tab }
    }

    // Search inherits the Library page until the listener edits this scope.
    private var searchDisplayKey: String? {
        model.storageKey.map { $0 + ".search.display." + tab.rawValue }
    }

    var searchResultDisplay: ShelfDisplay {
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
                LibraryMenuCheck(title: language[.boardCompact], isOn: display.density == .compact) { compact in
                    updateSearchDisplay { $0.density = compact ? .compact : .normal }
                }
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
        if !tracks.isEmpty {
            LibraryMenuCheck(title: language[.searchSongActions], isOn: searchSongActions) { searchSongActions = $0 }
        }
    }

    func compactRowsOption(_ page: LibraryBlock) -> some View {
        LibraryMenuCheck(title: language[.boardCompact], isOn: model.library.pages[page].density == .compact) {
            model.setPageCompact(page, compact: $0)
        }
    }

    func gridColumnPicker(_ page: LibraryBlock) -> some View {
        Picker("Grid columns", selection: Binding(get: { model.library.pages[page].columns },
                                                   set: { model.setPageColumns(page, count: $0) })) {
            ForEach(1...6, id: \.self) { count in Text(String(count)).tag(count) }
        }.pickerStyle(.menu)
    }
    #endif

    #if os(iOS)
    func adaptiveDisplay(_ base: ShelfDisplay, metrics: AdaptiveLayoutMetrics?, split: Bool) -> ShelfDisplay {
        guard let metrics, metrics.isTabletLayout, base.grid else { return base }
        let collapsed = isTabletRailCollapsed(metrics: metrics)
        let target = metrics.adaptiveColumns(splitActive: split, railExpanded: !collapsed)
        guard base.columns < target else { return base }
        var next = base
        next.resize(target)
        return next
    }
    #else
    func adaptiveDisplay(_ base: ShelfDisplay, metrics: AdaptiveLayoutMetrics?, split: Bool) -> ShelfDisplay {
        base
    }
    #endif

    #if os(iOS)
    func phoneLibraryPicks(_ page: LibraryBlock, metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        let rows = picks
        let display = adaptiveDisplay(phoneSearch ? searchResultDisplay : model.library.pages[page.categoryDisplayPage],
                                      metrics: metrics, split: split)
        return PhoneLibraryPicks(session: session, model: model,
                          display: display, picks: rows,
                          downloads: player.downloads, open: { index in
            let pick = rows[index]
            choose(rows, at: index, shelf: "item:rows:" + pick.shelf, neighbors: rows.filter { $0.shelf == pick.shelf })
        })
    }

    func phoneLibraryTracks(_ rows: [Track], page: LibraryBlock, metrics: AdaptiveLayoutMetrics?, split: Bool) -> some View {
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

    #endif
}
#endif
