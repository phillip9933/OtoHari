#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct Explore: View {
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let guide: DiscoverGuide?
    @Binding var cursors: [GuideCursor]
    @ObservedObject var model: HomeModel
    let started: () -> Void
    let expired: () -> Void
    let open: (Pin) -> Void
    let play: ([Track], Int) -> Void
    let add: ([Track]) -> Void
    let trackActions: (Track) -> Void
    let recommendationsChanged: () -> Void
    let close: () -> Void
    @State private var history = false
    @State private var feedback: Recommendation?
    @State private var batch: GuideBatch?
    @State var section: ExploreSection
    @State private var editingCities = false
    @State private var seenAttempt = 0
    @State private var seenFailed = false
    @State var period: ChartPeriod
    @State private var upcoming = false
    @State private var hasUpcoming = false
    let inset: CGFloat
    let interactive: Bool
    #if os(iOS)
    @Environment(\.choosingMusic) private var choosing
    #endif
    @State private var offsets = [0]
    @Environment(\.appLanguage) private var language
    @State private var nextCursor: GuideCursor?
    @State private var advancing = false
    @State private var pageFailed = false
    #if os(tvOS)
    @FocusState private var retryFocused: Bool
    @State private var genreMenu = false
    @FocusState private var stationFocused: Bool
    #endif
    @FocusState private var focusedRow: Int?
    @State private var returnRow: Int?
    @State private var stationRequest: UUID?
    private var starting: Bool { stationRequest != nil }
    @State private var songRequest: UUID?
    @State private var stationNotice = ""
    @State private var revision = 0
    @State private var result: ExplorePage?
    @State private var loading = true
    @State private var selected: CatalogArtist?
    @State private var pending: Int?
    @State private var missing: Int?

    var body: some View {
        #if os(iOS)
        explorer
        #else
        if history {
            DiscoverChoicesScreen(session: session, initial: "", expired: expired) {
                history = false
                reload([0])
            }
        } else if let feedback {
            RecommendationFeedback(session: session, pick: feedback, expired: expired) { changed in
                self.feedback = nil
                if changed { recommendationsChanged() }
            }
        } else if let batch {
            ReviewGuide(batch: batch, session: session, player: player, expired: expired, add: add) { self.batch = nil }
        } else {
            explorer
        }
        #endif
    }

    private var explorer: some View {
        PreviewHost(player: player, expired: expired, back: back) {
            #if os(iOS)
            let popAllowed = interactive && !choosing && !editingCities
            VStack(spacing: 8) {
                browse
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            }
            .navigationDestination(isPresented: Binding(
                get: { selected != nil },
                set: {
                    if !$0 && selected != nil {
                        selected = nil
                        if section == .following { revision += 1 }
                    }
                }
            )) {
                if let selected {
                    ArtistCatalog(session: session, player: player, artist: selected, showLibrary: true,
                                  expired: expired, open: open, play: play, close: back)
                        .padding(inset)
                        .modifier(PhoneDockPage())
                        .background(uiColors.canvas.ignoresSafeArea())
                        .toolbar(.hidden, for: .navigationBar)
                        .interactivePop(enabled: popAllowed)
                }
            }
            .navigationDestination(isPresented: $history) {
                DiscoverChoicesScreen(session: session, initial: "", expired: expired) {
                    history = false
                    reload([0])
                }
                .padding(inset)
                .modifier(PhoneDockPage())
                .background(uiColors.canvas.ignoresSafeArea())
                .toolbar(.hidden, for: .navigationBar)
                .interactivePop(enabled: popAllowed)
            }
            .navigationDestination(isPresented: Binding(
                get: { feedback != nil },
                set: { if !$0 { feedback = nil } }
            )) {
                if let feedback {
                    RecommendationFeedback(session: session, pick: feedback, expired: expired) { changed in
                        self.feedback = nil
                        if changed { recommendationsChanged() }
                    }
                    .padding(inset)
                    .modifier(PhoneDockPage())
                    .background(uiColors.canvas.ignoresSafeArea())
                    .toolbar(.hidden, for: .navigationBar)
                    .interactivePop(enabled: popAllowed)
                }
            }
            .navigationDestination(isPresented: Binding(
                get: { batch != nil },
                set: { if !$0 { batch = nil } }
            )) {
                if let batch {
                    ReviewGuide(batch: batch, session: session, player: player, expired: expired, add: add) { self.batch = nil }
                        .padding(inset)
                        .modifier(PhoneDockPage())
                        .background(uiColors.canvas.ignoresSafeArea())
                        .toolbar(.hidden, for: .navigationBar)
                        .interactivePop(enabled: popAllowed)
                }
            }
            #else
            ZStack {
                browse.opacity(selected == nil ? 1 : 0).disabled(selected != nil).accessibilityHidden(selected != nil)
                if let selected {
                    ArtistCatalog(session: session, player: player, artist: selected, showLibrary: true,
                                  expired: expired, open: open, play: play, close: back)
                }
            }
            #endif
        }
        #if !os(iOS)
        .onChange(of: selected == nil) { closed in
            if closed && interactive { restoreRow() }
        }
        #endif
        .onChange(of: interactive) { visible in
            // A pending lookup must not replace playback underneath a queue or player.
            if !visible { stationRequest = nil; pending = nil; songRequest = nil }
            #if os(tvOS)
            if visible && selected == nil {
                if returnRow != nil { restoreRow() }
                else if guide?.playbackStation != nil { stationFocused = true }
            }
            #endif
        }
        .adaptiveSheet(isPresented: $editingCities) {
            ConcertCities(session: session, expired: expired) { reload([0]) }
        }
        .task(id: section) {
            guard guide == nil, section == .releases else { hasUpcoming = false; return }
            let available = await session.supportsDN36()
            if !Task.isCancelled { hasUpcoming = available }
        }
        .task(id: revision) {
            seenFailed = false
            loading = true
            pageFailed = false
            // Keep the displayed page and its navigation history until the
            // server has returned the requested chart, genre or release page.
            let advance = advancing ? nextCursor : nil
            let nextOffset = advancing ? result?.next : nil
            defer {
                if !Task.isCancelled {
                    loading = false
                    advancing = false
                }
            }
            do {
                if advance == nil { nextCursor = nil }
                if let guide {
                    if let genre = guide.genre {
                        let offset = nextOffset ?? cursors.last.flatMap { Int($0.value) } ?? 0
                        let page = try await session.genrePage(genre, offset: offset)
                        try Task.checkCancellation()
                        if let nextOffset { cursors.append(GuideCursor(String(nextOffset))) }
                        result = page
                    } else if !cursors.isEmpty {
                        // Commit the cursor after success so Retry keeps the current rows.
                        var pages = cursors
                        if let advance { pages.append(advance) }
                        let releases = try await session.artistReleases(pages: pages)
                        try Task.checkCancellation()
                        if advance != nil { cursors = pages }
                        nextCursor = releases.nextPage
                        result = ExplorePage(items: releases.items, next: nil,
                                             notice: language[.newFromArtists] + " · " + String(releases.total))
                    } else {
                        let page = try await session.guidePage(guide)
                        try Task.checkCancellation()
                        result = page
                    }
                } else {
                    let data = try await session.explore(section, period: period, offset: nextOffset ?? offsets.last ?? 0, upcoming: upcoming)
                    try Task.checkCancellation()
                    if let nextOffset { offsets.append(nextOffset) }
                    result = data
                }
            } catch DNError.signedOut { expired() }
            catch {
                guard !Task.isCancelled else { return }
                if advance != nil || nextOffset != nil { pageFailed = true } else { result = nil }
            }
        }
        .task(id: stationRequest) {
            guard let request = stationRequest, let station = guide?.playbackStation else { return }
            defer { if !Task.isCancelled && stationRequest == request { stationRequest = nil } }
            stationNotice = ""
            do {
                let tracks = try await session.open(station).items
                try Task.checkCancellation()
                guard stationRequest == request, player.acceptPlay(request) else { return }
                guard !tracks.isEmpty else { stationNotice = language[.exploreStationEmpty]; return }
                if player.downloads != nil { model.rememberBatch(station, songs: tracks) }
                model.rememberArt([], detail: station, songs: tracks)
                player.startStation(Station(radio: station), tracks: tracks, session: session)
                started()
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { stationNotice = language[.exploreStationError] } }
        }
        .task(id: pending) {
            guard let index = pending, let items = result?.items, items.indices.contains(index) else { return }
            let item = items[index]
            missing = nil
            defer { if !Task.isCancelled, pending == index { pending = nil } }
            do {
                if item.canPlay || item.canLookUp {
                    guard let request = songRequest else { return }
                    let track = try await session.guideTrack(item)
                    try Task.checkCancellation()
                    guard pending == index, player.acceptPlay(request) else { return }
                    if let track {
                        if television { returnRow = index }
                        play([track], 0)
                    } else { missing = index }
                } else if let album = item.album {
                    let pin = try await session.libraryAlbum(album)
                    try Task.checkCancellation()
                    guard pending == index else { return }
                    open(pin)
                }
            } catch DNError.signedOut { expired() }
            catch { if !Task.isCancelled { missing = index } }
        }
    }

    private func restoreRow() {
        guard let index = returnRow else { return }
        returnRow = nil
        if result?.items.indices.contains(index) == true { focusedRow = index }
    }

    private func playOrCancel(_ index: Int) {
        if pending == index { pending = nil; return }
        songRequest = player.requestPlay()
        pending = index
    }

    private func back() {
        if selected != nil {
            selected = nil
            if section == .following { revision += 1 }
        } else if !cursors.isEmpty {
            turn(Array(cursors.dropLast()))
        } else if offsets.count > 1 {
            reload(Array(offsets.dropLast()))
        } else { close() }
    }

    private func turn(_ pages: [GuideCursor]) {
        cursors = pages
        reload([0])
    }

    private func reload(_ pages: [Int]) {
        pending = nil
        missing = nil
        advancing = false
        offsets = pages
        result = nil
        loading = true
        revision += 1
    }

    private var browse: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 8) {
            HStack {
                #if os(iOS)
                Button(action: back) {
                    AppGlyph(name: "arrow_left").frame(width: 22, height: 22).frame(width: 44, height: 44)
                }.buttonStyle(.plain).accessibilityLabel(language[.back])
                #else
                Button(language[.back], action: back)
                #endif
                if guide?.genre != nil, let parts = result?.genreCovers, !parts.isEmpty {
                    CollectionCover(session: session, parts: parts, side: television ? 60 : 44).accessibilityHidden(true)
                }
                Text(guide?.title ?? language[.discoverCharts]).font(.headline).foregroundStyle(.tint).lineLimit(2)
                Spacer()
                if guide == nil || guide?.genre != nil || !cursors.isEmpty {
                    #if os(iOS)
                    Button { reload(offsets) } label: {
                        AppGlyph(name: "refresh_cw").frame(width: 20, height: 20).frame(width: 44, height: 44)
                    }.buttonStyle(.plain).accessibilityLabel(language[.refresh])
                    #else
                    Button(language[.refresh]) { reload(offsets) }
                    #endif
                }
            }
            if let guide {
                if guide.block == .topPicks || guide.canRefreshDeck {
                    HStack(spacing: television ? 28 : 10) {
                        Button(language[.answers]) { history = true }
                        if guide.canRefreshDeck {
                            RefreshDeck(session: session, guide: guide, expired: expired, reload: recommendationsChanged)
                        }
                    }.font(.caption)
                }
                if let genre = guide.genre {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: television ? 28 : 12) { genreButtons(genre) }.fixedSize(horizontal: true, vertical: false)
                        VStack { genreButtons(genre) }
                    }.font(.caption)
                    #if os(tvOS)
                    .confirmationDialog(genre.title, isPresented: $genreMenu, titleVisibility: .visible) {
                        genreOptions(genre)
                    }
                    #endif
                    if !stationNotice.isEmpty { Text(stationNotice).font(.caption) }
                    if !cursors.isEmpty { Button(language[.pagePrevious], action: back) }
                }
                if let station = guide.station {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: television ? 28 : 12) { stationButtons(station) }.fixedSize(horizontal: true, vertical: false)
                        VStack { stationButtons(station) }
                    }.font(.caption)
                    Text(language[.exploreStationInfo]).font(.caption).foregroundStyle(.secondary)
                    if !stationNotice.isEmpty { Text(stationNotice).font(.caption) }
                }
                if guide.releases {
                    if cursors.isEmpty { Button(language[.allNewReleases]) { turn([GuideCursor("")]) } }
                    else { Button(cursors.count > 1 ? language[.pagePrevious] : language[.toHighlights], action: back) }
                }
            } else { choices }
            if guide == nil && section == .concerts {
                Button(language[.exploreConcertCities]) { editingCities = true }
            }
            if seenFailed && result?.seenSection == section {
                HStack {
                    Text(language[.exploreSeenError]).font(.caption)
                    Button(language[.retry]) { seenAttempt += 1 }
                }
            }
            if offsets.count > 1 { Button(language[.pagePrevious]) { reload(Array(offsets.dropLast())) } }
            if loading { ProgressView() }
            if let result {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 30 : 14) {
                        if !result.notice.isEmpty { Text(result.notice).foregroundStyle(.secondary) }
                        if result.items.isEmpty && (section != .concerts || result.notice.isEmpty) {
                            Text(language[guide?.releases == true && cursors.count > 1 ? .noMoreHere : .emptyGuide]).foregroundStyle(.secondary)
                        }
                        if !loading && pending == nil && !starting {
                            ForEach(GuideBatch.choices(result.items), id: \.title) { choice in
                                Button(choice.label(language)) { batch = choice }
                            }
                        }
                        ForEach(result.items.indices, id: \.self) { index in
                            if let title = result.heading(at: index, language: language) {
                                Text(title).font(.headline).foregroundStyle(.tint).accessibilityAddTraits(.isHeader)
                            }
                            #if os(iOS)
                            phoneEntry(result, index: index)
                            #else
                            row(result.items[index], index: index)
                            if let pick = result.items[index].recommendation, pending == nil {
                                Button(language[.feedback]) { feedback = pick }
                            }
                            #endif
                            if missing == index {
                                Text(result.items[index].canLookUp ? language[.guideVerifyFailed]
                                     : result.items[index].canPlay ? language[.guideRecordingFailed]
                                     : language[.artistOpenFailed]).foregroundStyle(.secondary)
                            }
                        }
                        if result.hasJamBase {
                            #if os(iOS)
                            if let url = URL(string: "https://www.jambase.com/") {
                                Link(language[.guideConcertCredit] + " ↗", destination: url)
                            }
                            #else
                            Text(language[.guideConcertCredit] + " · jambase.com").foregroundStyle(.secondary)
                            #endif
                        }
                        if nextCursor != nil || result.next != nil {
                            if pageFailed { Text(language[.releaseLoadFailed]).foregroundStyle(.secondary) }
                            if loading || advancing { ProgressView() }
                            else {
                                Button(language[pageFailed ? .retry : .pageNext]) {
                                    pending = nil
                                    missing = nil
                                    advancing = true
                                    revision += 1
                                }
                                #if os(tvOS)
                                .focused($retryFocused)
                                .onAppear { if pageFailed { retryFocused = true } }
                                #endif
                            }
                        }
                    }.padding(television ? 36 : 6)
                }.disabled(starting || advancing).id(cursors).id(offsets)
                .task(id: seenAttempt) {
                    guard guide == nil, let fullList = result.seenSection else { return }
                    seenFailed = false
                    do { try await session.markFollowingSeen(fullList) }
                    catch DNError.signedOut { if !Task.isCancelled { expired() } }
                    catch { if !Task.isCancelled { seenFailed = true } }
                }
            } else if !loading { Text(language[.exploreLoadError]) }
            Spacer(minLength: 0)
        }
    }

    @ViewBuilder private func genreButtons(_ pin: Pin) -> some View {
        #if os(iOS)
        Button(language[.exploreGenreTracks]) { open(pin) }.listeningSecondary().disabled(starting)
        if pin.libraryRadio != nil {
            Button(action: toggleStation) {
                Label(language[starting ? .cancel : .exploreStationStart], systemImage: starting ? "xmark" : "radio")
            }.listeningPrimary().disabled(pending != nil)
        }
        if model.canPin || pin.libraryRadio != nil {
            Menu { genreOptions(pin) } label: {
                Image(systemName: "ellipsis").frame(width: 44, height: 44)
            }.accessibilityLabel(language[.more])
        }
        #else
        Button(language[.exploreGenreTracks]) { open(pin) }.disabled(starting)
        if pin.libraryRadio != nil {
            Button(language[starting ? .cancel : .exploreStationStart], action: toggleStation)
                .disabled(pending != nil).focused($stationFocused)
        }
        if model.canPin || pin.libraryRadio != nil {
            Button(language[.more]) { genreMenu = true }.disabled(starting)
        }
        #endif
    }

    @ViewBuilder private func genreOptions(_ pin: Pin) -> some View {
        if let station = pin.libraryRadio {
            Button(language[.exploreStationQueue]) { open(station) }.disabled(starting)
            if model.canPin {
                Button(language[model.layout.contains(station) ? .unpinStation : .pinStation]) { model.toggle(station) }
            }
        }
        if model.canPin {
            Button(language[model.layout.contains(pin) ? .unpinGenreHome : .pinGenreHome]) { model.toggle(pin) }
        }
    }

    private func toggleStation() {
        stationRequest = starting ? nil : player.requestPlay()
    }

    @ViewBuilder private func stationButtons(_ pin: Pin) -> some View {
        let pinned = model.layout.contains(pin)
        let pinLabel = language[pinned ? .unpinStation : .pinStation]
        #if os(iOS)
        Button(action: toggleStation) {
            Label(language[starting ? .cancel : .exploreStationStart], systemImage: starting ? "xmark" : "radio")
        }.listeningPrimary().disabled(pending != nil)
        Button { open(pin) } label: {
            AppGlyph(name: "list_music").frame(width: 20, height: 20).foregroundStyle(uiColors.text)
                .frame(width: 44, height: 44).phoneSurface(uiColors.raised, in: Circle(), role: .control)
        }.buttonStyle(.plain).accessibilityLabel(language[.exploreStationQueue]).disabled(starting)
        if model.canPin {
            Button { model.toggle(pin) } label: {
                AppGlyph(name: "pin").frame(width: 20, height: 20)
                    .foregroundStyle(pinned ? uiColors.accent : uiColors.text)
                    .frame(width: 44, height: 44).phoneSurface(uiColors.raised, in: Circle(), role: .control)
            }.buttonStyle(.plain).accessibilityLabel(pinLabel)
                .accessibilityAddTraits(pinned ? .isSelected : [])
        }
        #else
        Button(language[starting ? .cancel : .exploreStationStart], action: toggleStation)
            .disabled(pending != nil)
            .focused($stationFocused)
            .onAppear { stationFocused = true }
        Button(language[.exploreStationQueue]) { open(pin) }.disabled(starting)
        if model.canPin { Button(pinLabel) { model.toggle(pin) } }
        #endif
    }

    @ViewBuilder private var choices: some View {
        #if os(iOS)
        HStack(spacing: 8) {
            Menu {
                ForEach(ExploreSection.allCases, id: \.rawValue) { option in
                    Button(option.label(language)) { section = option; upcoming = false; reload([0]) }
                }
            } label: { Label(section.label(language), systemImage: "chevron.down") }
            if section.chart {
                Menu {
                    ForEach(ChartPeriod.allCases, id: \.rawValue) { option in
                        Button(option.label(language)) { period = option; reload([0]) }
                    }
                } label: { Label(period.label(language), systemImage: "chevron.down") }
            } else if section == .releases && (hasUpcoming || upcoming) {
                Menu {
                    Button(language[.exploreRecent]) { upcoming = false; reload([0]) }
                    Button(language[.exploreUpcoming]) { upcoming = true; reload([0]) }
                } label: { Label(language[upcoming ? .exploreUpcoming : .exploreRecent], systemImage: "chevron.down") }
            }
        }.listeningSecondary()
        #else
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: television ? 28 : 10) {
                ForEach(ExploreSection.allCases, id: \.rawValue) { option in
                    Button(option.label(language)) { section = option; upcoming = false; reload([0]) }
                        .foregroundStyle(section == option ? uiColors.accent : .primary)
                        .accessibilityAddTraits(section == option ? .isSelected : [])
                }
            }.padding(television ? 22 : 2)
        }
        if section.chart {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 28 : 10) {
                    ForEach(ChartPeriod.allCases, id: \.rawValue) { option in
                        Button(option.label(language)) { period = option; reload([0]) }
                            .foregroundStyle(period == option ? uiColors.accent : .primary)
                            .accessibilityAddTraits(period == option ? .isSelected : [])
                    }
                }.padding(television ? 22 : 2)
            }.font(.caption)
        } else if section == .releases && (hasUpcoming || upcoming) {
            HStack(spacing: 28) {
                Button(language[.exploreRecent]) { upcoming = false; reload([0]) }
                    .accessibilityAddTraits(upcoming ? [] : .isSelected)
                Button(language[.exploreUpcoming]) { upcoming = true; reload([0]) }
                    .accessibilityAddTraits(upcoming ? .isSelected : [])
            }.font(.caption)
        }
        #endif
    }

    #if os(iOS)
    private func phoneEntry(_ page: ExplorePage, index: Int) -> some View {
        let item = page.items[index]
        let single = guide != nil && page.items.count == 1 && guide?.genre == nil && guide?.station == nil
        let rank = guide == nil && section.chart ? UInt(offsets.last ?? 0) + UInt(index) + 1 : nil
        return PhoneGuideEntry(session: session, player: player, item: item, single: single, rank: rank,
                               pending: pending == index, expired: expired, open: open, artist: { selected = $0 },
                               feedback: { feedback = $0 }, more: trackActions, playSong: { play([$0], 0) }) {
            if item.canPlay || item.canLookUp { playOrCancel(index) }
            else { pending = pending == index ? nil : index }
        }
        .disabled(starting || (pending != nil && pending != index))
        .id(EntryIdentity(revision: revision, index: index, title: item.title, detail: item.subtitle))
    }

    private struct EntryIdentity: Hashable {
        let revision, index: Int
        let title, detail: String
    }
    #endif

    private func row(_ item: ExploreItem, index: Int) -> some View {
        HStack(spacing: television ? 30 : 12) {
            if guide == nil && section.chart { Text(String(UInt(offsets.last ?? 0) + UInt(index) + 1)).foregroundStyle(.secondary) }
            if let tile = item.tile { AlbumThumbnail(session: session, id: "", tile: tile) }
            VStack(alignment: .leading) {
                Text(item.title).font(.headline).lineLimit(2)
                let caption = item.caption(language)
                if !caption.isEmpty { Text(caption).font(.caption).foregroundStyle(.secondary) }
                if !item.note.isEmpty { Text(item.note).font(.caption).foregroundStyle(.secondary) }
            }
            Spacer()
            if item.canLookUp {
                VStack(spacing: television ? 24 : 8) {
                    Button(pending == index ? language[.cancel] : language[.exploreOwned]) { playOrCancel(index) }
                        .focused($focusedRow, equals: index)
                    if let sample = item.trackPreview {
                        CatalogSampleButton(session: session, player: player, item: sample).disabled(pending != nil)
                    }
                }
            } else if item.canPlay, let pin = item.local {
                VStack(spacing: television ? 24 : 8) {
                    Button(pending == index ? language[.cancel] : language[.play]) { playOrCancel(index) }
                        .focused($focusedRow, equals: index)
                    Button(language[.miniAlbum]) { open(pin) }
                }
            } else if let artist = item.artist {
                Button(language[.miniArtist]) { returnRow = index; selected = artist }
                    .focused($focusedRow, equals: index)
            }
            else if let pin = item.local { Button(language[.artistOpen]) { open(pin) } }
            else if let sample = item.trackPreview {
                CatalogSampleButton(session: session, player: player, item: sample)
            } else if let album = item.album {
                if album.owned {
                    VStack(spacing: television ? 24 : 8) {
                        Button(pending == index ? language[.cancel] : language[.artistOpen]) { pending = pending == index ? nil : index }
                        if pending == nil, let sample = item.libraryPreview {
                            CatalogSampleButton(session: session, player: player, item: sample)
                        }
                    }
                } else {
                    VStack(spacing: television ? 24 : 8) {
                        if !album.sample.artist.isEmpty {
                            CatalogSampleButton(session: session, player: player, item: album.sample)
                        }
                        CatalogDetails(session: session, player: player, item: album.sample, expired: expired)
                    }
                }
            }
        }
        .disabled(pending != nil && pending != index)
    }
}

#if os(iOS)
private struct PhoneGuideEntry: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let item: ExploreItem
    let single: Bool
    let rank: UInt?
    let pending: Bool
    let expired: () -> Void
    let open: (Pin) -> Void
    let artist: (CatalogArtist) -> Void
    let feedback: (Recommendation) -> Void
    let more: (Track) -> Void
    let playSong: (Track) -> Void
    let resolve: () -> Void
    @State private var details = false
    @State private var matched: Track?
    @State private var checked = false
    @State private var attempt = 0
    @Environment(\.listeningColors) private var colors

    private var song: Bool { item.canLookUp || item.canPlay }
    private var sample: CatalogItem? {
        if let preview = item.trackPreview ?? item.libraryPreview { return preview }
        if let album = item.album, !album.owned { return album.sample }
        return nil
    }
    private var action: String? {
        if pending { return language[.cancel] }
        if song { return single && matched == nil ? language[.exploreCheck] : language[.play] }
        if item.artist != nil { return language[.exploreArtist] }
        if let album = item.album, album.owned || album.group != nil { return language[.viewAlbum] }
        return item.local == nil ? nil : language[.artistOpen]
    }
    private func activate() {
        if pending { resolve() }
        else if let matched { playSong(matched) }
        else if single && song { checked = false; attempt += 1 }
        else if song { resolve() }
        else if let pin = item.local { open(pin) }
        else if let target = item.artist { artist(target) }
        else if item.album?.owned == true { resolve() }
        else if item.album?.group != nil { details = true }
    }

    private var fallbackGlyph: String {
        if item.local?.kind == .genre { return "tags" }
        if item.artist != nil || item.local?.kind == .artist { return "user_round" }
        if song || item.trackPreview != nil { return "audio_lines" }
        return "disc_3"
    }

    @ViewBuilder private func artwork(_ side: CGFloat) -> some View {
        if let matched {
            AlbumThumbnail(session: session, id: matched.albumId, side: side)
        } else if let tile = item.tile {
            AlbumThumbnail(session: session, id: "", side: side, tile: tile)
        } else {
            AppGlyph(name: fallbackGlyph)
                .frame(width: side * 0.56, height: side * 0.56).foregroundStyle(colors.muted)
                .frame(width: side, height: side)
        }
    }

    private var hero: some View {
        VStack(spacing: 12) {
            artwork(220)
            Text(item.title).font(.title2.bold())
            let caption = item.caption(language)
            if !caption.isEmpty { Text(caption).foregroundStyle(colors.muted) }
            if !item.note.isEmpty { Text(item.note).font(.callout).foregroundStyle(colors.muted) }
            if song && !checked { ProgressView() }
            else if song && matched == nil && !pending {
                Text(language[.guideVerifyFailed]).font(.caption).foregroundStyle(colors.muted)
            }
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 10) { controls }.fixedSize(horizontal: true, vertical: false)
                VStack(spacing: 6) { controls }
            }
            if song, let pin = matched?.albumPin ?? item.local {
                Button { open(pin) } label: { Label(language[.viewAlbum], systemImage: "opticaldisc") }.listeningSecondary()
            }
            if let pick = item.recommendation {
                Button(language[.feedback]) { feedback(pick) }.listeningSecondary()
            }
        }
        .frame(maxWidth: .infinity).multilineTextAlignment(.center)
        .task(id: attempt) {
            guard song && !checked else { return }
            do {
                let track = try await session.guideTrack(item)
                try Task.checkCancellation()
                matched = track
            } catch DNError.signedOut { if !Task.isCancelled { expired() } }
            catch { /* Preview and manual retry remain available. */ }
            if !Task.isCancelled { checked = true }
        }
    }

    @ViewBuilder private var controls: some View {
        if let action, !song || checked {
            Button(action, action: activate).listeningPrimary()
        }
        if let sample, !pending {
            MixSampleButton(session: session, player: player, sample: sample, expired: expired, onCard: true)
        }
        if let matched {
            Button { more(matched) } label: {
                AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20).frame(width: 44, height: 44)
            }.buttonStyle(.plain).accessibilityLabel(language[.guideTrackActions])
        }
    }

    private var compact: some View {
        HStack(spacing: 6) {
            Button(action: activate) {
                HStack(spacing: 10) {
                    if let rank { Text(String(rank)).font(.caption).foregroundStyle(colors.muted) }
                    artwork(52)
                    VStack(alignment: .leading, spacing: 3) {
                        Text(item.title).font(.headline).lineLimit(2)
                        let caption = item.caption(language)
                        if !caption.isEmpty { Text(caption).font(.subheadline).foregroundStyle(colors.muted) }
                        if !item.note.isEmpty { Text(item.note).font(.caption).foregroundStyle(colors.muted) }
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if action != nil {
                        AppGlyph(name: pending ? "x" : song ? "play" : "chevron_right")
                            .frame(width: 18, height: 18).foregroundStyle(colors.muted)
                    }
                }.contentShape(Rectangle())
            }.buttonStyle(.plain).disabled(action == nil).accessibilityHint(Text(action ?? ""))
            if !pending {
                if let sample {
                    MixSampleButton(session: session, player: player, sample: sample, expired: expired, onCard: true).frame(width: 44)
                }
                if let pick = item.recommendation {
                    Button { feedback(pick) } label: {
                        Image(systemName: "checklist").frame(width: 44, height: 44)
                    }.accessibilityLabel(language[.feedback])
                }
                if song, let pin = item.local {
                    Button { open(pin) } label: {
                        Image(systemName: "opticaldisc").frame(width: 44, height: 44)
                    }.accessibilityLabel(language[.viewAlbum])
                }
            }
        }.buttonStyle(.plain)
    }

    var body: some View {
        Group { if single { hero } else { compact } }
            .adaptiveSheet(isPresented: $details) {
                if let album = item.album {
                    AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired, open: open,
                                  item: album.sample, close: { details = false }).padding(16)
                }
            }
    }
}
#endif

private struct RefreshDeck: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let guide: DiscoverGuide
    let expired: () -> Void
    let reload: () -> Void
    @State private var confirm = false
    @State private var pending: Task<Void, Never>?
    @State private var result: DeckRefresh?
    @State private var failed = false

    var body: some View {
        Group {
            if pending != nil { ProgressView(language[.deckUpdating]) }
            else if let result {
                if result == .ready { Button(result.label(language), action: reload) }
                else { Text(result.label(language)).foregroundStyle(.secondary) }
            } else if failed { Text(language[.deckUnknown]) }
            else { Button(language[.deckRefreshAction]) { confirm = true } }
        }
        .modalDialog(language[.deckConfirm], isPresented: $confirm) {
            Button(language[.refresh]) {
                guard pending == nil else { return }
                pending = Task {
                    defer { pending = nil }
                    do {
                        let update = try await session.refreshDeck(guide)
                        if !Task.isCancelled { result = update }
                    } catch DNError.signedOut { expired() }
                    catch { if !Task.isCancelled { failed = true } }
                }
            }
            Button(language[.cancel], role: .cancel) {}
        } message: { Text(language[.deckExplain]) }
        .onDisappear { pending?.cancel() }
    }
}

private struct ReviewGuide: View {
    @Environment(\.appLanguage) private var language
    let batch: GuideBatch
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let expired: () -> Void
    let add: ([Track]) -> Void
    let close: () -> Void
    @Environment(\.listeningColors) private var colors
    @State private var draft: TrackSelection?
    @State private var failed = false
    @State private var attempt = 0

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 16 : 12) {
            if let selection = $draft.whilePresented(), !selection.wrappedValue.rows.isEmpty {
                Text(language[.guideMatches] + " · " + language[.queuePosition]
                    .replacingOccurrences(of: "{n}", with: String(selection.wrappedValue.rows.count))
                    .replacingOccurrences(of: "{total}", with: String(batch.count)))
                    .font(television ? .body : .caption.weight(.medium))
                    .foregroundStyle(.tint)
                TrackPicker(session: session, player: player, draft: selection, add: add, cancel: close, close: close)
            } else {
                #if os(iOS)
                VStack(alignment: .leading, spacing: 16) {
                    HStack(spacing: 10) {
                        PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: close)
                        Text(language[.guideMatches]).font(.title3.weight(.semibold)).foregroundStyle(colors.text)
                        Spacer()
                    }
                    VStack(spacing: 12) {
                        if failed {
                            Text(language[.guideCheckFailed]).font(.body).foregroundStyle(colors.text)
                            Button(language[.retry]) { attempt += 1 }.listeningSecondary()
                        } else if draft == nil {
                            ProgressView(language[.guideChecking])
                        } else {
                            Text(language[.guideNoMatches])
                                .font(.subheadline).foregroundStyle(colors.muted)
                        }
                    }
                    .padding(20)
                    .frame(maxWidth: .infinity)
                    .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                    .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line))
                    Spacer(minLength: 0)
                }
                #else
                VStack {
                    Button(language[.back], action: close)
                    if failed {
                        Text(language[.guideCheckFailed])
                        Button(language[.retry]) { attempt += 1 }
                    } else if draft == nil {
                        ProgressView(language[.guideChecking])
                    } else {
                        Text(language[.guideNoMatches])
                    }
                }
                .onExitCommand(perform: close)
                #endif
            }
        }
        .task(id: attempt) {
            failed = false
            do {
                var choices = TrackSelection(try await batch.resolve(session))
                try Task.checkCancellation()
                choices.all()
                draft = choices
            } catch DNError.signedOut {
                if !Task.isCancelled { expired() }
            } catch {
                if !Task.isCancelled { failed = true }
            }
        }
    }
}
#endif
