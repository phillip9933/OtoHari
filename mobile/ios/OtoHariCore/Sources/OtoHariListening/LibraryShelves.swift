#if os(tvOS) || os(iOS)
import SwiftUI
import Combine
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

extension Library {

    @ViewBuilder private func homeResultShelves(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
        homePins(metrics: metrics, split: split)
        ForEach(Array(visible.enumerated()), id: \.element.rawValue) { position, shelf in
            customSections(position)
            if let shortcut = shelf.shortcut {
                Button { openShortcut(shortcut) } label: {
                    HStack {
                        let title = model.layout.title(shelf, language)
                        Text(title)
                            #if os(iOS)
                            .needleHeading(title)
                            #endif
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
            if phonePlaylists { playlistFolderRows }
            if !picks.isEmpty { playlistGrid(metrics: metrics, split: split) }
        } else if source.artistCollections && !picks.isEmpty {
            phoneLibraryPicks(source.artistSection == .related ? .artists : .albums, metrics: metrics, split: split)
        } else if let page = phoneLibraryPage ?? searchPage, page != .tracks, page != .favorites, !picks.isEmpty {
            phoneLibraryPicks(page, metrics: metrics, split: split)
        } else if phoneSearch && tab == .all {
            phoneLibraryHits
        } else { pickRows(picks) }
        #else
        if shelves { televisionCollections } else { pickRows(picks) }
        #endif
    }

    @ViewBuilder func resultShelves(metrics: AdaptiveLayoutMetrics, split: Bool) -> some View {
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

    @ViewBuilder var resultExtras: some View {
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
    @ViewBuilder var yearBanner: some View {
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

    @ViewBuilder var discoverHeader: some View {
        HStack {
            #if os(iOS)
            PhonePageTitle(language[.discover])
            #else
            heading(language[.discover])
            #endif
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
            VStack(alignment: .leading, spacing: 8) {
                Text(language[.discoverEmpty]).foregroundStyle(.secondary)
                #if os(iOS)
                if model.canEdit {
                    Button { editing = true } label: {
                        Label(language[.discoverEdit], systemImage: "pencil")
                    }.listeningSecondary()
                }
                #endif
            }.frame(maxWidth: .infinity, alignment: .leading)
        }
        ForEach(sections) { row in
            let rawDisplay = model.discover.displays[row.block] ??
                (row.block.recommendation == nil ? nil : ShelfDisplay.discovery(television: television))
            let display = rawDisplay.map { adaptiveDisplay($0, metrics: metrics, split: split) }
            let name = "rows:" + row.id
            let title = row.block == .albums ? row.title : model.discover.label(row.block, language)
            if row.block == .genres && !television {
                FindGenre(rows: row.rows, sectionTitle: title) { guide = $0 }
                if let display {
                    // Keep customized grid, list and heading-only previews intact.
                    ShelfPreview(session: session, model: model, display: display, picks: row.rows) { index in
                        choose(row.rows, at: index, shelf: name, neighbors: Array(row.rows.prefix(display.capacity)))
                    }.id(name)
                } else {
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 130), spacing: 10)], spacing: 10) {
                        ForEach(GenreDirectory.preview(row.rows), id: \.self) { genre in
                            LibraryShortcut(label: genre, icon: "tags") {
                                if let target = genreGuide(genre) { guide = target }
                            }
                        }
                    }.id(name)
                }
            } else if let feature = row.block.preview {
                discoverySection(feature, display: rawDisplay, anchor: name, customName: model.discover.titles[row.block],
                                 metrics: metrics, split: split)
            } else if let shelf = row.block.recommendation, row.guides.count == 1 {
                discoverySection(shelf, display: rawDisplay, anchor: name, chart: row.guides.first,
                                 customName: model.discover.titles[row.block], metrics: metrics, split: split)
            } else {
                if row.block == .genres { FindGenre(rows: row.rows) { guide = $0 } }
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
                restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks, next: next, queueExtent: queueExtent,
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
                    restored = ReturnPage(source: source, tracks: tracks, serverPlays: serverPlays, listenBrainzCounts: listenBrainzCounts, picks: libraryPicks, next: next, queueExtent: queueExtent,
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

    func preview(_ id: String) -> ShelfDisplay? {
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
                    Text(title).needleHeading(title)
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

    @ViewBuilder func shuffleButton(_ songs: [Track], query: BrowseSource?, shelf: HomeShelf? = nil,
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

    func playPin() async {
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

    var shelfSongActions: ShelfSongActions {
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
        if !pins.isEmpty || (canOrganizePlaylists && !playlistDisplay.folderPins.isEmpty) {
            HStack {
                sectionHeading(language[.homePinned], ShelfDisplay.pins)
                if model.canPin && !pins.isEmpty {
                    Button { arrangingPins = true; editing = true } label: {
                        Label(language[.pinArrange], systemImage: "slider.horizontal.3")
                            .font(.subheadline.weight(.semibold)).frame(minHeight: 44)
                    }.buttonStyle(.plain).foregroundStyle(.tint).layoutPriority(1)
                }
            }
        }
        pinnedPlaylistFolders
        #endif
        pinPlaybackStatus
        if model.canEdit && !model.canPin {
            Text(language[.pinUnavailable]).font(.caption).foregroundStyle(.secondary)
        } else if model.layout.pins.isEmpty {
            #if os(iOS)
            if canOrganizePlaylists && !playlistDisplay.folderPins.isEmpty { EmptyView() }
            else if requested.isEmpty && !model.layout.recent && !model.filters.contains(where: { $0.home != nil }) {
                Text(language[.pinHint]).font(.caption).foregroundStyle(.secondary)
            }
            #else
            if television || requested.isEmpty && !model.layout.recent && !model.filters.contains(where: { $0.home != nil }) {
                Text(language[.pinHint]).font(.caption).foregroundStyle(.secondary)
            }
            #endif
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
                    Group {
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
                    }
                    .overlay(alignment: .bottomTrailing) {
                        if let store = player.downloads, pin.kind == .album || pin.kind == .artist || pin.kind == .track {
                            StoreDownloadRingOverlay(
                                store: store,
                                pin: pin,
                                tracks: pin.directTrack.map { [$0] } ?? [],
                                size: television ? 24 : 18
                            )
                            .padding(2)
                        }
                    }
                    musicRow(pin.title, pin.caption(language, includeKind: true)) { activatePin(pin) }
                    CodecBadgePill(
                        tracks: pin.directTrack.map { [$0] } ?? [],
                        store: player.downloads,
                        pin: pin
                    )
                }.id("item:pins:" + pin.id)
            }
        }
    }

    func choose(_ rows: [Pick], at position: Int, shelf: String, neighbors: [Pick]) {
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

    func openCollection(_ pick: Pick, shelf: String, neighbors: [Pick]) {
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

    var visible: [HomeShelf] {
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
            pickRow(pick, picks: picks, index: index) {
                choose(picks, at: index, shelf: anchor, neighbors: showTitle ? picks.filter { $0.shelf == pick.shelf } : picks)
            }.id(anchor + ":" + pick.pin.id + (pick.pin.kind == .track ? ":" + String(index) : ""))
        }
    }

    private func pickRow(_ pick: Pick, picks: [Pick], index: Int, open: @escaping () -> Void) -> some View {
        let fallback = pick.tracks.isEmpty ? pick.subtitle : "\(pick.tracks.count) in your library"
        let subtitle = pick.mix?.summary(language) ?? fallback
        return HStack(spacing: 24) {
            Group {
                if pick.pin.isCollection {
                    CollectionCover(session: session,
                        parts: pick.art.parts.isEmpty ? model.gallery.art(pick.pin.id).parts : pick.art.parts, side: 48, pin: pick.pin)
                } else if pick.pin.kind == .artist {
                    AlbumThumbnail(session: session, id: pick.pin.key, artist: pick.pin)
                } else if pick.pin.kind == .album {
                    AlbumThumbnail(session: session, id: pick.pin.key)
                } else if let track = pick.pin.directTrack {
                    AlbumThumbnail(session: session, id: track.albumId)
                }
            }
            .overlay(alignment: .bottomTrailing) {
                if let store = player.downloads, pick.pin.kind == .album || pick.pin.kind == .artist || pick.pin.kind == .track {
                    StoreDownloadRingOverlay(
                        store: store,
                        pin: pick.pin,
                        tracks: pick.tracks.isEmpty ? (pick.pin.directTrack.map { [$0] } ?? []) : pick.tracks,
                        size: television ? 24 : 18
                    )
                    .padding(2)
                }
            }
            musicRow(pick.pin.title, subtitle, play: open)
            #if os(iOS)
            .selectCollection(picks, at: index, enabled: !home && !discover)
            #endif
            CodecBadgePill(
                tracks: pick.tracks.isEmpty ? (pick.pin.directTrack.map { [$0] } ?? []) : pick.tracks,
                store: player.downloads,
                pin: pick.pin
            )
            #if os(iOS)
            LibraryPickActions(
                pick: pick,
                model: model,
                player: player,
                session: session,
                onOpen: {
                    open()
                },
                onTrackMore: { song in
                    shuffling = nil
                    actions = song
                }
            )
            #endif
            #if os(tvOS)
            if tab == .playlists && pick.pin.hasCoverEditor {
                Button { managePlaylist(pick.pin) } label: { Image(systemName: "ellipsis").frame(minWidth: 44, minHeight: 44) }
                    .accessibilityLabel("Manage " + pick.pin.title)
            }
            PinButton(player.downloads == nil ? pick.pin : pick.pin.remembering(pick.tracks), model: model)
            #endif
        }
    }
}
#endif
