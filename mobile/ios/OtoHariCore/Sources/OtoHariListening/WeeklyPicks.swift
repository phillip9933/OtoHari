#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct WeeklyPicks: View {
    @Environment(\.listeningColors) private var uiColors
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    let expired: () -> Void
    let close: () -> Void
    let played: () -> Void
    let open: (Pin) -> Void
    @Environment(\.appLanguage) private var language
    @State private var addingArtist = false
    @FocusState private var addArtistFocus: Bool
    @State private var refreshAfterUndo = false
    @FocusState private var answersButton: Bool
    @State private var artistPage: (index: Int, artist: CatalogArtist)?
    @FocusState private var artistFocus: Int?
    @State private var tab: WeeklyTab
    @State private var applied: PastFilter
    @State private var draft = PastFilter()
    @State private var editing = false
    @State private var submission: PastFilter?
    @State private var filterFailed = false
    @FocusState private var filterButton: Bool
    #if os(tvOS)
    @State private var returningFromFilter = false
    @Namespace private var weeklyScope
    #endif
    @FocusState private var filterChoice: PastAnswer?
    @State private var single: WeeklyAlbum?

    init(session: DroppedNeedle.LibrarySession, player: LibraryPlayer, initial: WeeklyTab, selected: WeeklyAlbum?,
         expired: @escaping () -> Void, open: @escaping (Pin) -> Void, played: (() -> Void)? = nil,
         close: @escaping () -> Void) {
        self.session = session
        self.player = player
        self.expired = expired
        self.close = close
        self.played = played ?? close
        self.open = open
        _tab = State(initialValue: initial == .kept ? .past : initial)
        _applied = State(initialValue: PastFilter(answer: initial == .kept ? .kept : .all))
        _single = State(initialValue: selected)
    }

    @Environment(\.scenePhase) private var phase
    @Environment(\.isEnabled) private var enabled
    @State private var previewOpen = false
    @State private var weekRefresh: WeeklyRefresh?
    @State private var newPicksReady = false
    @State private var refreshFailed = false
    @State private var page: WeeklyPage?
    @State private var pending: Task<Void, Never>?
    @State private var writing = false
    @State private var notice: String?
    @State private var adding: (origin: UUID, album: WeeklyAlbum)?
    @State private var options: WeeklyAlbum?
    #if os(iOS)
    @Environment(\.choosingMusic) private var choosing
    @State private var previewingPick = false
    #endif
    @State private var answers: [DiscoverAnswer]?
    @State private var undo: DiscoverAnswer?
    @State private var singleDetails: (item: CatalogItem, album: WeeklyAlbum)?
    @State private var receipts = [String: String]()
    @State private var explanations = [String: PickReason]()
    @State private var taste: [TasteArtist]?

    var body: some View {
        #if os(iOS)
        let popAllowed = enabled && !choosing && !writing && singleDetails == nil && !previewingPick && !previewOpen
        list
            .navigationDestination(isPresented: Binding(
                get: { artistPage != nil },
                set: { if !$0 { closeArtist() } }
            )) {
                if let artistPage {
                    PreviewHost(player: player, expired: expired, back: closeArtist) {
                        ArtistCatalog(session: session, player: player, artist: artistPage.artist,
                                      showLibrary: false, expired: expired,
                                      open: { pin in close(); open(pin) },
                                      play: { songs, index in
                                          player.play(songs, at: index, session: session)
                                          played()
                                      }, close: closeArtist)
                    }
                    .padding(14)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .background(uiColors.canvas.ignoresSafeArea())
                    .toolbar(.hidden, for: .navigationBar)
                    .interactivePop(enabled: popAllowed)
                }
            }
            .navigationDestination(isPresented: $editing) {
                filters
                    .padding(14)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .background(uiColors.canvas.ignoresSafeArea())
                    .toolbar(.hidden, for: .navigationBar)
                    .interactivePop(enabled: !writing && submission == nil)
            }
            .navigationDestination(isPresented: Binding(
                get: { answers != nil },
                set: { if !$0 && answers != nil { closeAnswers() } }
            )) {
                if let answers {
                    history(answers)
                        .padding(14)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .background(uiColors.canvas.ignoresSafeArea())
                        .toolbar(.hidden, for: .navigationBar)
                        .interactivePop(enabled: !writing && pending == nil && undo == nil)
                }
            }
            .navigationDestination(isPresented: $addingArtist) {
                DiscoverChoicesScreen(session: session, initial: "", expired: expired, artistsOnly: true) {
                    addingArtist = false
                }
                .padding(14)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .background(uiColors.canvas.ignoresSafeArea())
                .toolbar(.hidden, for: .navigationBar)
                .interactivePop()
            }
            .navigationDestination(isPresented: Binding(
                get: { taste != nil },
                set: { if !$0 { taste = nil } }
            )) {
                if let taste {
                    TasteView(session: session, seeds: taste, expired: expired) { self.taste = nil }
                        .padding(14)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .background(uiColors.canvas.ignoresSafeArea())
                        .toolbar(.hidden, for: .navigationBar)
                        .interactivePop()
                }
            }
            .onAppear { if page == nil { load(tab, pick: single) } }
            .onDisappear { pending?.cancel() }
        #else
        Group {
            if addingArtist {
                DiscoverChoicesScreen(session: session, initial: "", expired: expired, artistsOnly: true) {
                    addingArtist = false
                    if television { addArtistFocus = true }
                }
            } else if let taste {
                TasteView(session: session, seeds: taste, expired: expired) { self.taste = nil }
            } else {
                ZStack {
                    Group {
                        if editing { filters } else if let answers { history(answers) } else { list }
                    }
                    .opacity(artistPage == nil ? 1 : 0)
                    .disabled(artistPage != nil).accessibilityHidden(artistPage != nil)
                    .onExitCommand(perform: back)
                    if let artistPage {
                        PreviewHost(player: player, expired: expired, back: closeArtist) {
                            ArtistCatalog(session: session, player: player, artist: artistPage.artist,
                                          showLibrary: false, expired: expired,
                                          open: { pin in close(); open(pin) },
                                          play: { songs, index in
                                              player.play(songs, at: index, session: session)
                                              played()
                                          }, close: closeArtist)
                        }
                    }
                }
            }
        }
        .onAppear { if page == nil { load(tab, pick: single) } }
        .onDisappear { pending?.cancel() }
        #endif
    }

    private func closeArtist() {
        let index = artistPage?.index
        artistPage = nil
        if television { artistFocus = index }
    }

    private var filters: some View {
        VStack(alignment: .leading, spacing: television ? 20 : 12) {
            #if os(iOS)
            HStack(spacing: 8) {
                PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
                Text(language[.pastWeeks]).font(.title3.bold()).foregroundStyle(uiColors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                Button(language[.resetFilter]) { submission = PastFilter() }
                    .foregroundStyle(uiColors.accent).disabled(submission != nil)
            }
            #endif
            ScrollView {
                VStack(alignment: .leading, spacing: television ? 30 : 14) {
                    #if os(tvOS)
                    Text(language[.pastWeeks]).font(.headline)
                    #endif
                    TextField(language[.pickQuery], text: $draft.query)
                        #if os(iOS)
                        .listeningInput()
                        #endif
                        .disabled(submission != nil)
                        .onChange(of: draft.query) { _ in filterFailed = false }
                    if !draft.valid { Text(language[.pickQueryLimit]).foregroundStyle(.red) }
                    #if os(iOS)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 112), spacing: 8)], spacing: 8) {
                        ForEach(PastAnswer.allCases, id: \.self) { answer in
                            let chosen = draft.answer == answer
                            Button {
                                draft.answer = answer
                                filterFailed = false
                            } label: {
                                Text((chosen ? "✓ " : "") + language[answer.title])
                                    .font(.subheadline.weight(chosen ? .semibold : .regular))
                                    .foregroundStyle(chosen ? uiColors.onAction : uiColors.text)
                                    .frame(maxWidth: .infinity, minHeight: 40).padding(.horizontal, 8)
                                    .phoneSurface(chosen ? uiColors.action : uiColors.surface, in: RoundedRectangle(cornerRadius: 10),
                                                  role: chosen ? .action : .control)
                                    .overlay(RoundedRectangle(cornerRadius: 10).stroke(chosen ? uiColors.action : uiColors.line))
                            }
                            .buttonStyle(.plain)
                            .accessibilityAddTraits(chosen ? .isSelected : [])
                        }
                    }.disabled(submission != nil)
                    #else
                    PickActions(spacing: 32) {
                        ForEach(PastAnswer.allCases, id: \.self) { answer in
                            Button((draft.answer == answer ? "✓ " : "") + language[answer.title]) {
                                draft.answer = answer
                                filterFailed = false
                            }
                            .tint(draft.answer == answer ? uiColors.accent : .gray)
                            .focused($filterChoice, equals: answer)
                        }
                    }.disabled(submission != nil)
                    #endif
                    if draft.answer == .kept { Text(language[.keptHint]).font(.caption).foregroundStyle(.secondary) }
                    if submission != nil { ProgressView() }
                    if filterFailed { Text(language[.filterFailed]).foregroundStyle(.red) }
                    #if os(tvOS)
                    PickActions(spacing: 32) {
                        Button(language[.applyFilter]) {
                            submission = PastFilter(query: draft.query.trimmingCharacters(in: .whitespacesAndNewlines), answer: draft.answer)
                        }.disabled(!draft.valid || submission != nil)
                        Button(language[.resetFilter]) { submission = PastFilter() }.disabled(submission != nil)
                        Button(language[.cancel], action: back)
                    }
                    #endif
                }.padding(television ? 42 : 4)
            }
            #if os(iOS)
            Divider().background(uiColors.line)
            HStack(spacing: 10) {
                Button(language[.cancel], action: back).frame(maxWidth: .infinity).listeningSecondary()
                Button(language[.applyFilter]) {
                    submission = PastFilter(query: draft.query.trimmingCharacters(in: .whitespacesAndNewlines), answer: draft.answer)
                }.frame(maxWidth: .infinity).listeningPrimary().disabled(!draft.valid || submission != nil)
            }
            #endif
        }
        .onAppear { if television { filterChoice = applied.answer } }
        .task(id: submission) {
            // Leaving the editor cancels this read. Only replace the list after a successful reply.
            guard let filter = submission else { return }
            filterFailed = false
            do {
                let result = try await session.weekly(.past, filter: filter, language: language)
                try Task.checkCancellation()
                applied = filter
                page = result
                explanations = [:]
                receipts = [:]
                notice = nil
                back()
            } catch {
                guard !Task.isCancelled else { return }
                submission = nil
                if case DNError.signedOut = error { expired() }
                else { filterFailed = true }
            }
        }
    }

    private var list: some View {
        Group {
            #if os(iOS)
            if let focused = single, !television {
                if let album = focused.confirmed(in: page) {
                    phoneSingleAlbum(album)
                } else {
                    phonePickRecovery(focused)
                }
            } else {
                // The host must outlive a menu selection or a recycled list row.
                listContent.modifier(SamplePopup(showing: $previewingPick, player: player, expired: expired))
            }
            #else
            listContent
            #endif
        }
        .adaptiveSheet(isPresented: Binding(get: { singleDetails != nil }, set: { if !$0 { singleDetails = nil } })) {
            if let active = singleDetails {
                AlbumVersions(session: session, player: player, pin: nil, profile: nil, expired: expired, open: { _ in },
                              item: active.item, weekly: active.album, close: { singleDetails = nil })
            }
        }
        .modalDialog(language[.queueAlbum], isPresented: Binding(
            get: { adding != nil }, set: { if !$0 { adding = nil } }
        ), presenting: adding) { pick in
            Button(language[.albumNext]) { enqueue(pick.album, pick.origin, .next) }
            Button(language[.addToUpNext]) { enqueue(pick.album, pick.origin, .upNext) }
            Button(language[.albumQueueEnd]) { enqueue(pick.album, pick.origin, .end) }
            Button(language[.cancel], role: .cancel) {}
        } message: { pick in Text(pick.album.title) }
        .modalDialog(language[.answersAccount], isPresented: Binding(
            get: { options != nil }, set: { if !$0 { options = nil } }
        ), presenting: options) { album in
            ForEach(album.actions(tab), id: \.self) { choice in
                Button(language[choice.title]) { answer(album, choice) }
            }
            Button(language[.cancel], role: .cancel) {}
        } message: { album in Text(album.title + " · " + album.artist) }
    }

    #if os(iOS)
    private func phonePickRecovery(_ focused: WeeklyAlbum) -> some View {
        let note = page?.note ?? ""
        return VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 4) {
                PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
                Text(focused.title).font(.title2.bold()).foregroundStyle(uiColors.text).lineLimit(1)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                if pending == nil {
                    PhoneAlbumButton(label: language[.refresh], icon: "refresh_cw", raised: false) { load(tab, pick: focused) }
                }
            }
            if pending != nil || (page == nil && notice == nil) {
                ProgressView().frame(maxWidth: .infinity)
                Spacer()
            } else {
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(notice ?? (note.isEmpty ? language[.noWeeklyAlbums] : note))
                            .foregroundStyle(uiColors.muted)
                        Button(language[.fullList]) { load(tab) }.listeningSecondary()
                    }.frame(maxWidth: .infinity, alignment: .leading)
                }
            }
        }
    }

    private func pickBar(_ album: WeeklyAlbum, pinned: Bool) -> some View {
        let group = album.group
        let pickActions = album.actions(tab)
        return PhoneAlbumBar(pinned: pinned, back: back) {
            Menu {
                Button(language[.fullList]) { load(tab) }
                if album.playable && !player.queue.isEmpty && player.stationStatus == nil {
                    Button(language[.queueAlbum]) { if pending == nil { adding = (player.queueID, album) } }
                }
                if let group, receipts[group] == nil && !pickActions.isEmpty {
                    Button(language[.morePick]) {
                        if weekReadOnly { notice = language[newPicksReady ? .showNewPicks : .homeRefreshPrevious] }
                        else if pending == nil { options = album }
                    }
                }
                if let group {
                    WebDetail(url: session.webAlbum(group), label: "Open album in web app")
                }
                Button(language[.refresh]) { load(tab, pick: single) }
            } label: {
                AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                    .foregroundStyle(uiColors.text).frame(width: 44, height: 44)
                    .phoneSurface(uiColors.raised, in: Circle(), role: .control)
            }.accessibilityLabel("More options for " + album.title)
        }
    }

    private func phoneSingleAlbum(_ album: WeeklyAlbum) -> some View {
        let group = album.group
        let status = group.flatMap { receipts[$0] } ?? album.status(language)
        let reason = group.flatMap { explanations[$0]?.text } ?? album.reason
        let pickActions = album.actions(tab)
        let previewItem = player.listeningAlong == nil ? album.expandedSample : nil
        return ScrollView {
            VStack(spacing: 0) {
                Color.clear.aspectRatio(1.22, contentMode: .fit).frame(maxWidth: 520)
                    .overlay {
                        GeometryReader { geo in
                            if let local = album.local {
                                AlbumThumbnail(session: session, id: local.key, side: geo.size.width)
                                    .position(x: geo.size.width / 2, y: geo.size.height / 2)
                            } else if let group {
                                AlbumThumbnail(session: session, id: "", side: geo.size.width, tile: "group:" + group)
                                    .position(x: geo.size.width / 2, y: geo.size.height / 2)
                            }
                        }.clipped()
                    }
                    .overlay {
                        LinearGradient(stops: [
                            .init(color: .clear, location: 0.52),
                            .init(color: uiColors.canvas.opacity(0.95), location: 0.92),
                            .init(color: uiColors.canvas, location: 1)
                        ], startPoint: .top, endPoint: .bottom)
                    }
                    .overlay(alignment: .top) { pickBar(album, pinned: false) }
                    .overlay(alignment: .bottom) {
                        Text(album.title).font(.title2.bold()).multilineTextAlignment(.center)
                            .lineLimit(2).padding(.horizontal, 16).accessibilityAddTraits(.isHeader)
                    }
                    .discoverPick(album)
                VStack(spacing: 6) {
                    if let artist = album.catalogArtist {
                        Button { if pending == nil { artistPage = (0, artist) } } label: {
                            Text(album.artist).font(.body.weight(.medium)).foregroundStyle(uiColors.accent)
                                .frame(minHeight: 44)
                        }.buttonStyle(.plain)
                    } else if !album.artist.isEmpty {
                        Text(album.artist).font(.body.weight(.medium)).foregroundStyle(uiColors.accent).padding(.top, 8)
                    }
                    if !status.isEmpty {
                        Text(status).font(.subheadline).foregroundStyle(uiColors.muted)
                    }
                    HStack(spacing: 10) {
                        if let group, receipts[group] == nil && !pickActions.isEmpty {
                            PhoneAlbumButton(label: language[.morePick] + " for " + album.title, icon: "sliders_horizontal") {
                                if pending == nil { options = album }
                            }
                        }
                        if album.playable {
                            Button {
                                guard pending == nil else { return }
                                let request = player.requestPlay()
                                run("Couldn’t start this album.") {
                                    let local = try await session.weeklyPin(album)
                                    let list = try await session.open(local)
                                    guard !list.items.isEmpty else { throw DNError.invalidResponse }
                                    try Task.checkCancellation()
                                    guard player.acceptPlay(request) else { return }
                                    player.play(list.items, at: 0, session: session, next: BrowseSource(.discover, detail: local).continuation(list.next, extent: list.extent))
                                    played()
                                }
                            } label: {
                                HStack(spacing: 6) {
                                    AppGlyph(name: "play").frame(width: 18, height: 18)
                                    Text(language[.playAlbum]).font(.headline)
                                }.frame(minWidth: 126, minHeight: 44).padding(.horizontal, 14)
                                    .foregroundStyle(uiColors.onAction)
                                    .phoneSurface(uiColors.action, in: Capsule(), role: .action)
                            }.buttonStyle(.plain).disabled(pending != nil)
                        } else if let previewItem {
                            MixSampleButton(session: session, player: player, sample: previewItem, expired: expired,
                                            weekly: album, onCard: true)
                                .frame(minHeight: 44)
                        }
                        if album.playable, let previewItem {
                            MixSampleButton(session: session, player: player, sample: previewItem, expired: expired,
                                            weekly: album, onCard: true)
                                .frame(width: 44, height: 44)
                        }
                        if let group, tab != .past && receipts[group] == nil && (album.canSave || album.saved) {
                            PhoneAlbumButton(label: album.saved ? language[.removeLater] : language[.saveLater],
                                             icon: "bookmark", active: album.saved) {
                                run("Couldn’t confirm this change. Refresh Later to check.", write: true) {
                                    try await session.setLater(album, saved: !album.saved)
                                    page = page?.afterLater(tab, group: group, saved: !album.saved)
                                    notice = album.saved ? language[.removedLater] : language[.savedLater]
                                }
                            }
                        }
                    }.padding(.vertical, 8)
                    if pending != nil { ProgressView() }
                    if let notice { Text(notice).font(.subheadline).foregroundStyle(uiColors.accent).multilineTextAlignment(.center) }
                }.padding(.horizontal, 18)
                VStack(alignment: .leading, spacing: 12) {
                    if !reason.isEmpty || group != nil {
                        VStack(alignment: .leading, spacing: 8) {
                            Text(language[.whyPick]).font(.headline).foregroundStyle(uiColors.text)
                            if !reason.isEmpty {
                                Text(reason).font(.subheadline).foregroundStyle(uiColors.muted)
                            }
                            HStack(spacing: 8) {
                                if let group {
                                    Button(explanations[group] == nil ? "More about this pick" : language[.lessPick]) {
                                        if explanations[group] != nil { explanations[group] = nil }
                                        else {
                                            run("Couldn’t load more details.") {
                                                let text = try await session.pickReason(album)
                                                explanations[group] = text
                                            }
                                        }
                                    }.listeningSecondary()
                                }
                                if let seeds = group.flatMap({ explanations[$0]?.seeds }), !seeds.isEmpty {
                                    Button(language[.tuneArtists]) { if pending == nil { taste = seeds } }.listeningSecondary()
                                }
                            }
                        }
                        .padding(14).frame(maxWidth: .infinity, alignment: .leading)
                        .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
                        .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(uiColors.line))
                    }
                    if album.canOpen {
                        discoverDetailRow(icon: "library_big", title: language[.viewAlbum],
                                          subtitle: album.playable ? "Open tracks, ratings, and offline downloads" : "Check album access and requests") {
                            run("Couldn’t find this album in your library. Refresh your picks and try again.") {
                                let pin = try await session.weeklyPin(album, forPlayback: false)
                                try Task.checkCancellation()
                                close()
                                open(pin)
                            }
                        }
                    }
                    if let item = album.detailsItem {
                        discoverDetailRow(icon: "disc_3",
                                          title: album.playable ? language[.editions] : "Tracks & editions",
                                          subtitle: album.playable ? "Browse editions and release notes" : "View track list, editions, and request options") {
                            singleDetails = (item, album)
                            Task { await session.reportOpened(album) }
                        }
                    }
                    if let artist = album.catalogArtist {
                        discoverDetailRow(icon: "user_round", title: "More by " + artist.name,
                                          subtitle: "View discography, top albums, and artist radio") {
                            if pending == nil { artistPage = (0, artist) }
                        }
                    }
                }.padding(.horizontal, 18).padding(.top, 8).padding(.bottom, 28)
            }
        }
        .safeAreaInset(edge: .top, spacing: 0) { pickBar(album, pinned: true) }
        .background(uiColors.canvas.ignoresSafeArea())
        .foregroundStyle(uiColors.text)
        .observePicks(session)
    }

    private func discoverDetailRow(icon: String, title: String, subtitle: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            HStack(spacing: 12) {
                AppGlyph(name: icon).frame(width: 20, height: 20).foregroundStyle(uiColors.accent)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(.body.weight(.semibold)).foregroundStyle(uiColors.text).lineLimit(1)
                    Text(subtitle).font(.caption).foregroundStyle(uiColors.muted).lineLimit(2)
                }.frame(maxWidth: .infinity, alignment: .leading)
                AppGlyph(name: "chevron_right").frame(width: 18, height: 18).foregroundStyle(uiColors.muted)
            }
            .padding(.horizontal, 14).padding(.vertical, 12).frame(minHeight: 56)
            .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).strokeBorder(uiColors.line))
            .contentShape(Rectangle())
        }.buttonStyle(.plain)
    }
    #endif

    // Keep one read budget per load. SwiftUI cancels the check while the list
    // is covered, or while an action could race with its response.
    private var activeRefresh: WeeklyRefresh? {
        guard phase == .active, enabled, tab == .week, single == nil, page?.updating == true,
              !newPicksReady, !previewOpen, pending == nil, artistPage == nil, !addingArtist,
              taste == nil, !editing, answers == nil, adding == nil, options == nil,
              singleDetails == nil, undo == nil else { return nil }
        #if os(iOS)
        if previewingPick { return nil }
        #endif
        return weekRefresh
    }

    @MainActor private func pollWeek(_ monitor: WeeklyRefresh) async {
        do {
            let ready = try await monitor.settled(session, language: language)
            try Task.checkCancellation()
            guard activeRefresh === monitor, let current = page else { return }
            weekRefresh = nil
            guard let ready else { notice = language[.discoverStillUpdating]; return }
            // Never change a focused card or a menu target. On confirmation
            // load the current set again, including any intervening answers.
            if current.albums.isEmpty { page = ready }
            else { newPicksReady = true }
        } catch DNError.signedOut {
            if !Task.isCancelled, activeRefresh === monitor {
                weekRefresh = nil
                expired()
            }
        } catch { /* A paused list resumes with the same remaining budget. */ }
    }

    private var listContent: some View {
        let monitor = activeRefresh
        return VStack(alignment: .leading, spacing: television ? 22 : 10) {
            #if os(iOS)
            if !television {
                HStack(spacing: 4) {
                    PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
                    Picker(language[.discover], selection: Binding(get: { tab }, set: { load($0) })) {
                        ForEach(WeeklyTab.allCases.filter { $0 != .kept }, id: \.self) { section in
                            Text(language[section.title]).tag(section)
                        }
                    }
                    .pickerStyle(.menu)
                    .accessibilityIdentifier("weekly-section")
                    .font(.title2.bold()).tint(uiColors.accent).lineLimit(1)
                    Spacer()
                    PhoneAlbumButton(label: language[.refresh], icon: "refresh_cw", raised: false) { load(tab, pick: single) }
                }
            } else {
                HStack {
                    Button(language[.back], action: back)
                    if single == nil { Text(language[.discover]).font(.headline).foregroundStyle(.tint) }
                    Spacer()
                    if single != nil { Button(language[.fullList]) { load(tab) } }
                    Button(language[.refresh]) { load(tab, pick: single) }
                }
            }
            #else
            HStack {
                Button(language[.back], action: back)
                if single == nil { Text(language[.discover]).font(.headline).foregroundStyle(.tint) }
                Spacer()
                if single != nil { Button(language[.fullList]) { load(tab) } }
                Button(language[newPicksReady ? .showNewPicks : .refresh]) { load(tab, pick: single) }
            }
            #endif
            #if os(tvOS)
            PickActions(spacing: 24) {
                ForEach(WeeklyTab.allCases.filter { $0 != .kept }, id: \.self) { section in
                    Button(language[section.title]) { load(section) }
                        .tint(tab == section ? uiColors.accent : .gray)
                }
            }
            #endif
            HStack(spacing: 8) {
                #if os(iOS)
                if tab == .week {
                    if newPicksReady {
                        Button(language[.showNewPicks]) { load(.week) }
                            .buttonStyle(.plain).fontWeight(.semibold).foregroundStyle(uiColors.accent)
                            .frame(minHeight: 44)
                    } else if let page {
                        Text(page.summary(language, receipts: Set(receipts.keys)))
                            .font(.caption).foregroundStyle(uiColors.muted)
                    }
                    Spacer(minLength: 0)
                }
                #endif
                Button(language[.answers], action: review).focused($answersButton)
                    #if os(iOS)
                    .buttonStyle(.plain).fontWeight(.semibold).foregroundStyle(uiColors.accent)
                    .frame(minHeight: 44)
                    #endif
                if tab == .past && single == nil {
                    Button(language[.pickFilter]) {
                        if pending == nil { draft = applied; filterFailed = false; editing = true }
                    }.focused($filterButton)
                        #if os(tvOS)
                        .prefersDefaultFocus(returningFromFilter, in: weeklyScope)
                        .task {
                            // This control leaves the hierarchy while the filter editor
                            // is on screen. Request focus only after it is mounted again.
                            guard returningFromFilter else { return }
                            await Task.yield()
                            guard !Task.isCancelled, !editing else { return }
                            filterButton = true
                            returningFromFilter = false
                        }
                        #endif
                        #if os(iOS)
                        .listeningSecondary()
                        #endif
                    Text(applied.label(language)).lineLimit(1).foregroundStyle(.tint)
                }
            }.font(television ? .caption : .subheadline)
            if pending != nil { ProgressView() }
            if let notice { Text(notice).font(.caption).foregroundStyle(.secondary) }
            if let page {
                let week = single == nil && tab == .week
                let summary = week ? page.summary(language, receipts: Set(receipts.keys)) : page.note
                if !newPicksReady && !summary.isEmpty && (television || !week) { Text(summary).font(.caption).foregroundStyle(.secondary) }
                if page.albums.isEmpty && single == nil && tab == .past {
                    Text(applied == PastFilter() ? language[.noPastWeeks] : language[.noMatchingPicks]).foregroundStyle(.secondary)
                } else if page.albums.isEmpty && !page.updating && page.note.isEmpty { Text(language[.noWeeklyAlbums]).foregroundStyle(.secondary) }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 30 : 12) {
                        if week && page.albums.isEmpty && !page.updating {
                            Button(language[.addDiscoverArtist]) { addingArtist = true }
                                .disabled(pending != nil).focused($addArtistFocus)
                                #if os(iOS)
                                .listeningPrimary()
                                #endif
                        }
                        ForEach(page.albums.indices, id: \.self) { index in
                            let album = page.albums[index]
                            if !album.heading.isEmpty && (index == 0 || page.albums[index - 1].heading != album.heading) {
                                Text(album.heading).font(.headline)
                            }
                            card(album, index: index)
                            #if os(tvOS)
                            Divider()
                            #endif
                        }
                        if let cursor = page.next {
                            Button(language[.loadMore]) { load(tab, cursor: cursor) }
                                #if os(iOS)
                                .frame(maxWidth: .infinity).listeningSecondary()
                                #endif
                        }
                    }.padding(television ? 36 : 4)
                }.observePicks(session).id(tab)
            }
            Spacer(minLength: 0)
        }
        #if os(tvOS)
        .focusScope(weeklyScope)
        #endif
        .onReceive(player.preview.$item) { previewOpen = $0 != nil }
        .task(id: monitor) { if let monitor { await pollWeek(monitor) } }
    }

    private func enqueue(_ album: WeeklyAlbum, _ origin: UUID, _ placement: QueuePlacement) {
        run("Couldn’t load the full album. The queue hasn’t changed.") {
            let songs = try await session.weeklyTracks(album)
            try Task.checkCancellation()
            notice = player.enqueueQuick(origin: origin, tracks: songs, placement: placement)
                ? "Added “\(album.title)” to the queue." : "The queue changed. Try again with an active queue."
        }
    }

    private func review() {
        run(language[.answersFailed]) {
            answers = try await session.discoverAnswers()
        }
    }

    private func history(_ rows: [DiscoverAnswer]) -> some View {
        VStack(alignment: .leading, spacing: television ? 26 : 12) {
            #if os(iOS)
            HStack(spacing: 8) {
                PhoneAlbumButton(label: language[.back], icon: "arrow_left", raised: false, action: back)
                Text(language[.answers]).font(.title3.bold()).foregroundStyle(uiColors.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer(minLength: 0)
                PhoneAlbumButton(label: language[.refresh], icon: "refresh_cw", raised: false, action: review)
            }
            #else
            HStack {
                Button(language[.back], action: back)
                Text(language[.answers]).font(.headline).foregroundStyle(.tint)
                Spacer()
                Button(language[.refresh], action: review)
            }
            #endif
            Text(language[.answersAccount]).font(.caption).foregroundStyle(.secondary)
            if pending != nil { ProgressView() }
            if let notice { Text(notice).font(.caption).foregroundStyle(.secondary) }
            if !rows.contains(where: { $0.label != nil }) { Text(language[.noAnswers]).foregroundStyle(.secondary) }
            ScrollView {
                LazyVStack(spacing: television ? 32 : 10) {
                    ForEach(rows.indices, id: \.self) { index in
                        let row = rows[index]
                        if let label = row.label(language) {
                            #if os(iOS)
                            HStack(spacing: 10) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(row.title).font(.body.weight(.semibold)).foregroundStyle(uiColors.text)
                                    if row.target == "album" { Text(row.artistName).font(.caption).foregroundStyle(uiColors.muted) }
                                    Text(label).font(.caption.weight(.semibold)).foregroundStyle(uiColors.accent)
                                }
                                Spacer(minLength: 0)
                                Button(language[.undoAnswer]) { if pending == nil { undo = row } }
                                    .listeningSecondary()
                                    .accessibilityLabel(language[.undoAnswer] + " · " + row.title)
                            }
                            .padding(14)
                            .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .overlay(RoundedRectangle(cornerRadius: 14).stroke(uiColors.line))
                            #else
                            HStack {
                                VStack(alignment: .leading) {
                                    Text(row.title).font(.headline)
                                    if row.target == "album" { Text(row.artistName).foregroundStyle(.secondary) }
                                    Text(label).foregroundStyle(.tint)
                                }
                                Spacer()
                                Button(language[.undoAnswer]) { if pending == nil { undo = row } }
                                    .accessibilityLabel(language[.undoAnswer] + " · " + row.title)
                            }
                            #endif
                        }
                    }
                }.padding(television ? 30 : 4)
            }
        }
        .modalDialog(language[.undoQuestion], isPresented: Binding(
            get: { undo != nil }, set: { if !$0 { undo = nil } }
        ), presenting: undo) { answer in
            Button(language[.undoAnswer]) {
                run(language[.undoFailed], write: true) {
                    try await session.undoAnswer(answer)
                    answers = rows.filter { $0 != answer }
                    receipts[answer.releaseGroupMbid.lowercased()] = nil
                    refreshAfterUndo = true
                    notice = language[.answerRemoved]
                }
            }
            Button(language[.cancel], role: .cancel) {}
        } message: { answer in
            Text([answer.title, answer.target == "album" ? answer.artistName : "", answer.label(language) ?? ""]
                .filter { !$0.isEmpty }.joined(separator: " · "))
        }
    }

    @ViewBuilder private func card(_ album: WeeklyAlbum, index: Int) -> some View {
        let reason = album.group.flatMap { explanations[$0]?.text } ?? album.reason
        #if os(iOS)
        let expanded = album.group.flatMap { explanations[$0] } != nil
        let status = album.group.flatMap { receipts[$0] } ?? album.status(language)
        VStack(alignment: .leading, spacing: 12) {
            pickHeading(album, status: status, reason: expanded ? "" : reason)
                .discoverPick(album)
            if expanded && !reason.isEmpty {
                Text(reason).font(.subheadline).foregroundStyle(uiColors.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
            pickCommands(album, index: index)
        }
        .padding(12)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 14))
        .overlay(RoundedRectangle(cornerRadius: 14).strokeBorder(uiColors.line).allowsHitTesting(false))
        #else
        HStack(spacing: 14) {
            if let local = album.local { AlbumThumbnail(session: session, id: local.key) }
            else if let group = album.group { AlbumThumbnail(session: session, id: "", tile: "group:" + group) }
            VStack(alignment: .leading) {
                Text(album.title).font(.headline)
                Text([album.artist, album.group.flatMap { receipts[$0] } ?? album.status(language)].filter { !$0.isEmpty }.joined(separator: " · "))
                    .foregroundStyle(.tint)
            }
        }
        .discoverPick(album)
        .focusable(album.local == nil && album.group == nil && album.sampleItem == nil)
        if !reason.isEmpty { Text(reason).font(.callout).foregroundStyle(.secondary) }
        PickActions(spacing: 28) {
            actions(album, index: index)
        }.font(.caption)
        #endif
    }

    private func playAlbum(_ album: WeeklyAlbum) {
        guard pending == nil else { return }
        let request = player.requestPlay()
        run("Couldn’t start this album.") {
            let local = try await session.weeklyPin(album)
            let list = try await session.open(local)
            guard !list.items.isEmpty else { throw DNError.invalidResponse }
            try Task.checkCancellation()
            guard player.acceptPlay(request) else { return }
            player.play(list.items, at: 0, session: session, next: BrowseSource(.discover, detail: local).continuation(list.next, extent: list.extent))
            played()
        }
    }

    private func viewAlbum(_ album: WeeklyAlbum) {
        run("Couldn’t find this album in your library. Refresh your picks and try again.") {
            let pin = try await session.weeklyPin(album, forPlayback: false)
            try Task.checkCancellation()
            close()
            open(pin)
        }
    }

    private func toggleReason(_ album: WeeklyAlbum, _ group: String) {
        if explanations[group] != nil { explanations[group] = nil }
        else {
            run("Couldn’t load more details.") {
                let text = try await session.pickReason(album)
                explanations[group] = text
            }
        }
    }

    private var weekReadOnly: Bool { newPicksReady || refreshFailed }

    private func answer(_ album: WeeklyAlbum, _ choice: PickAction) {
        guard !weekReadOnly else { notice = language[newPicksReady ? .showNewPicks : .homeRefreshPrevious]; return }
        run("Couldn’t confirm this change. Check DroppedNeedle before trying again.", write: true) {
            let text = try await session.decide(album, tab: tab, action: choice)
            if let group = album.group { receipts[group] = text }
            notice = text
        }
    }

    private func toggleLater(_ album: WeeklyAlbum, _ group: String) {
        guard !weekReadOnly else { notice = language[newPicksReady ? .showNewPicks : .homeRefreshPrevious]; return }
        run("Couldn’t confirm this change. Refresh Later to check.", write: true) {
            try await session.setLater(album, saved: !album.saved)
            page = page?.afterLater(tab, group: group, saved: !album.saved)
            notice = album.saved ? language[.removedLater] : language[.savedLater]
        }
    }

    #if os(iOS)
    private func showEditions(_ album: WeeklyAlbum, _ item: CatalogItem) {
        guard pending == nil else { return }
        singleDetails = (item, album)
        Task { await session.reportOpened(album) }
    }

    @ViewBuilder private func pickHeading(_ album: WeeklyAlbum, status: String, reason: String) -> some View {
        let canNavigate = album.canOpen || album.detailsItem != nil
        let header = HStack(alignment: .center, spacing: 12) {
            Group {
                if let local = album.local {
                    AlbumThumbnail(session: session, id: local.key, side: 88)
                } else if let group = album.group {
                    AlbumThumbnail(session: session, id: "", side: 88, tile: "group:" + group)
                } else {
                    AppGlyph(name: "disc_3").frame(width: 32, height: 32).foregroundStyle(uiColors.muted)
                }
            }
            .frame(width: 88, height: 88)
            .background(uiColors.raised).clipShape(RoundedRectangle(cornerRadius: 10)).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 3) {
                Text(album.title).font(.headline).foregroundStyle(uiColors.text).lineLimit(2)
                if !album.artist.isEmpty {
                    Text(album.artist).font(.subheadline.weight(.medium)).foregroundStyle(uiColors.accent).lineLimit(2)
                }
                if !status.isEmpty { Text(status).font(.caption.weight(.medium)).foregroundStyle(uiColors.text) }
                if !reason.isEmpty { Text(reason).font(.caption).foregroundStyle(uiColors.muted).lineLimit(2) }
            }
            .multilineTextAlignment(.leading)
            .frame(maxWidth: .infinity, alignment: .leading)
            if canNavigate {
                AppGlyph(name: "chevron_right").frame(width: 16, height: 16)
                    .foregroundStyle(uiColors.muted).accessibilityHidden(true)
            }
        }.contentShape(Rectangle())
        if canNavigate {
            Button {
                if album.canOpen { viewAlbum(album) }
                else if let item = album.detailsItem { showEditions(album, item) }
            } label: { header }
            .buttonStyle(.plain).disabled(pending != nil)
            .accessibilityHint(Text(language[album.canOpen ? .viewAlbum : .details]))
        } else { header }
    }

    private func preview(_ album: WeeklyAlbum, _ sample: CatalogItem) {
        guard pending == nil, player.downloads?.online != false,
              player.preview.open(sample, session: session, player: player, weekly: album) else { return }
        previewingPick = true
    }

    private func pickCommands(_ album: WeeklyAlbum, index: Int) -> some View {
        let sample = !session.offlineOnly && player.listeningAlong == nil && player.downloads?.online != false
            ? album.expandedSample : nil
        let context = [album.title, album.artist].filter { !$0.isEmpty }.joined(separator: " · ")
        return HStack(spacing: 10) {
            if album.playable || sample != nil {
                let title = language[album.playable ? .playAlbum : .previewMusic]
                let icon = album.playable ? "play" : "headphones"
                Button {
                    if album.playable { playAlbum(album) }
                    else if let sample { preview(album, sample) }
                } label: {
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: 7) {
                            AppGlyph(name: icon).frame(width: 18, height: 18)
                            Text(title).font(.subheadline.bold())
                        }.fixedSize(horizontal: true, vertical: false)
                        AppGlyph(name: icon).frame(width: 20, height: 20)
                    }
                    .padding(.horizontal, 16).frame(minHeight: 44)
                    .foregroundStyle(uiColors.onAction)
                    .phoneSurface(uiColors.action, in: Capsule(), role: .action)
                }.buttonStyle(.plain).accessibilityLabel(Text(title + " " + context))
            }
            Spacer(minLength: 0)
            if !weekReadOnly, let group = album.group, tab != .past, receipts[group] == nil, album.canSave || album.saved {
                Button { toggleLater(album, group) } label: {
                    Image(systemName: album.saved ? "bookmark.fill" : "bookmark")
                        .font(.system(size: 19, weight: .medium))
                        .foregroundStyle(album.saved ? uiColors.accent : uiColors.text)
                        .frame(width: 44, height: 44).phoneSurface(uiColors.raised, in: Circle(), role: .control)
                }.buttonStyle(.plain)
                    .accessibilityLabel(Text(language[album.saved ? .removeLater : .saveLater] + " · " + context))
                    .accessibilityAddTraits(album.saved ? .isSelected : [])
            }
            if album.canOpen || album.group != nil || album.catalogArtist != nil {
                pickMenu(album, index: index, sample: sample, context: context)
            }
        }.disabled(pending != nil)
    }

    private func feedbackIcon(_ choice: PickAction) -> String {
        switch choice {
        case .request: return "plus"
        case .known: return "checkmark"
        case .notNow: return "clock"
        case .artist: return "person.crop.circle.badge.minus"
        case .pass: return "forward.end"
        }
    }

    private func pickMenu(_ album: WeeklyAlbum, index: Int, sample: CatalogItem?, context: String) -> some View {
        Menu {
            Section(context) {
                if album.playable, let sample {
                    Button { preview(album, sample) } label: { Label(language[.previewMusic], systemImage: "headphones") }
                }
                if album.canOpen {
                    Button { viewAlbum(album) } label: { Label(language[.viewAlbum], systemImage: "rectangle.stack") }
                }
                if let item = album.detailsItem {
                    Button { showEditions(album, item) } label: {
                        Label(language[album.playable ? .editions : .details], systemImage: "opticaldisc")
                    }
                }
                if let artist = album.catalogArtist {
                    Button { artistPage = (index, artist) } label: { Label(language[.miniArtist], systemImage: "person") }
                }
                if album.playable && !player.queue.isEmpty && player.stationStatus == nil {
                    Button { adding = (player.queueID, album) } label: { Label(language[.queueAlbum], systemImage: "text.badge.plus") }
                }
                if let group = album.group {
                    Button { toggleReason(album, group) } label: {
                        Label(language[explanations[group] == nil ? .whyAlbum : .lessPick], systemImage: "info.circle")
                    }
                    if let seeds = explanations[group]?.seeds, !seeds.isEmpty {
                        Button { taste = seeds } label: { Label(language[.tuneArtists], systemImage: "slider.horizontal.3") }
                    }
                }
            }
            if !weekReadOnly, let group = album.group, receipts[group] == nil, !album.actions(tab).isEmpty {
                Section(language[.answersAccount]) {
                    ForEach(album.actions(tab), id: \.self) { choice in
                        Button { answer(album, choice) } label: {
                            Label(language[choice.title], systemImage: feedbackIcon(choice))
                        }
                    }
                }
            }
        } label: {
            AppGlyph(name: "ellipsis_vertical").frame(width: 20, height: 20)
                .foregroundStyle(uiColors.text).frame(width: 44, height: 44)
                .phoneSurface(uiColors.raised, in: Circle(), role: .control)
        }.accessibilityLabel(Text(language[.more] + " · " + context))
    }
    #else
    @ViewBuilder private func actions(_ album: WeeklyAlbum, index: Int) -> some View {
        if album.playable {
            Button(language[.playAlbum]) { playAlbum(album) }
        }
        if album.canOpen {
            Button(language[.viewAlbum]) { viewAlbum(album) }
            .disabled(pending != nil)
            .accessibilityLabel(language[.viewAlbum] + " · " + album.title + " · " + album.artist)
            if album.playable && !player.queue.isEmpty && player.stationStatus == nil {
                Button(language[.queueAlbum]) { if pending == nil { adding = (player.queueID, album) } }
            }
        }
        if let item = album.detailsItem {
            CatalogDetails(session: session, player: player, item: item, expired: expired, weekly: album,
                           label: album.playable ? language[.editions] : language[.details])
        }
        if let item = album.expandedSample {
            MixSampleButton(session: session, player: player, sample: item, expired: expired, weekly: album)
                .disabled(pending != nil)
        }
        if let artist = album.catalogArtist {
            Button(language[.miniArtist]) { artistPage = (index, artist) }
                .disabled(pending != nil)
                .accessibilityLabel(language[.miniArtist] + " · " + artist.name + " · " + album.title)
                .focused($artistFocus, equals: index)
        }
        if let group = album.group {
            Button(explanations[group] == nil ? language[.whyPick] : language[.lessPick]) { toggleReason(album, group) }
            if let seeds = explanations[group]?.seeds, !seeds.isEmpty {
                Button(language[.tuneArtists]) { if pending == nil { taste = seeds } }
            }
            if receipts[group] == nil && !album.actions(tab).isEmpty {
                Button(language[.morePick]) { if pending == nil { options = album } }
            }
            if tab != .past && receipts[group] == nil && (album.canSave || album.saved) {
                Button(album.saved ? language[.removeLater] : language[.saveLater]) { toggleLater(album, group) }
            }
        }
    }
    #endif

    private func closeAnswers() {
        answers = nil
        if television { answersButton = true }
        notice = nil
        if refreshAfterUndo {
            refreshAfterUndo = false
            load(tab, pick: single)
        }
    }

    private func back() {
        guard !writing else { return }
        if editing {
            submission = nil
            #if os(tvOS)
            returningFromFilter = true
            #endif
            editing = false
            return
        }
        if answers != nil {
            guard pending == nil else { return }
            closeAnswers()
        } else {
            pending?.cancel()
            close()
        }
    }

    private func load(_ section: WeeklyTab, cursor: String? = nil, pick: WeeklyAlbum? = nil, filter: PastFilter? = nil) {
        let fullWeek = section == .week && cursor == nil && pick == nil
        let keepWeek = fullWeek && tab == .week && single == nil && page != nil
        run(language[keepWeek ? .homeRefreshPrevious : .picksFailed]) {
            weekRefresh = nil
            refreshFailed = false
            tab = section
            editing = false
            if let filter { applied = filter }
            single = pick
            if cursor == nil && !keepWeek {
                page = nil
                explanations = [:]
                receipts = [:]
                newPicksReady = false
            }
            let result: WeeklyPage
            do {
                result = try await session.weekly(section, cursor: cursor, filter: applied, language: language)
            } catch {
                if keepWeek && !Task.isCancelled { refreshFailed = true }
                throw error
            }
            try Task.checkCancellation()
            if keepWeek {
                explanations = [:]
                receipts = [:]
                newPicksReady = false
            }
            page = pick.map { result.selected($0) } ?? (cursor == nil ? result : page?.appending(result))
            if fullWeek && result.updating { weekRefresh = WeeklyRefresh() }
        }
    }

    private func run(_ message: String, write: Bool = false, _ action: @escaping @MainActor () async throws -> Void) {
        guard pending == nil else { return }
        writing = write
        notice = nil
        pending = Task { @MainActor in
            defer { pending = nil; writing = false }
            do { try await action() }
            catch DNError.signedOut { expired() }
            catch is AnswerChanged {
                if answers != nil { refreshAfterUndo = true }
                notice = language[.answersChanged]
            }
            catch { if !Task.isCancelled { notice = message } }
        }
    }
}
#endif
