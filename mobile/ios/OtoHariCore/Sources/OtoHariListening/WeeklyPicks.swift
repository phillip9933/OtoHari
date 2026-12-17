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

    @State private var page: WeeklyPage?
    @State private var pending: Task<Void, Never>?
    @State private var writing = false
    @State private var notice: String?
    @State private var adding: (origin: UUID, album: WeeklyAlbum)?
    @State private var options: WeeklyAlbum?
    @State private var answers: [DiscoverAnswer]?
    @State private var undo: DiscoverAnswer?
    @State private var receipts = [String: String]()
    @State private var explanations = [String: PickReason]()
    @State private var taste: [TasteArtist]?

    var body: some View {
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
                    #if os(tvOS)
                    .onExitCommand(perform: back)
                    #endif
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
    }

    private func closeArtist() {
        let index = artistPage?.index
        artistPage = nil
        if television { artistFocus = index }
    }

    private var filters: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 30 : 14) {
                Text(language[.pastWeeks]).font(.headline)
                TextField(language[.pickQuery], text: $draft.query)
                    .disabled(submission != nil)
                    .onChange(of: draft.query) { _ in filterFailed = false }
                if !draft.valid { Text(language[.pickQueryLimit]) }
                PickActions(spacing: television ? 32 : 10) {
                    ForEach(PastAnswer.allCases, id: \.self) { answer in
                        Button((draft.answer == answer ? "✓ " : "") + language[answer.title]) {
                            draft.answer = answer
                            filterFailed = false
                        }
                        .tint(draft.answer == answer ? uiColors.accent : .gray)
                        .focused($filterChoice, equals: answer)
                    }
                }.disabled(submission != nil)
                if draft.answer == .kept { Text(language[.keptHint]).font(.caption) }
                if submission != nil { ProgressView() }
                if filterFailed { Text(language[.filterFailed]).foregroundStyle(.red) }
                PickActions(spacing: television ? 32 : 10) {
                    Button(language[.applyFilter]) {
                        submission = PastFilter(query: draft.query.trimmingCharacters(in: .whitespacesAndNewlines), answer: draft.answer)
                    }.disabled(!draft.valid || submission != nil)
                    Button(language[.resetFilter]) { submission = PastFilter() }.disabled(submission != nil)
                    Button(language[.cancel], action: back)
                }
            }.padding(television ? 42 : 8)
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
        VStack(alignment: .leading, spacing: television ? 22 : 10) {
            HStack {
                Button(language[.back], action: back)
                if single == nil { Text(language[.discover]).font(.headline).foregroundStyle(.tint) }
                Spacer()
                if single != nil { Button(language[.fullList]) { load(tab) } }
                Button(language[.refresh]) { load(tab, pick: single) }
            }
            #if os(tvOS)
            PickActions(spacing: 24) {
                ForEach(WeeklyTab.allCases.filter { $0 != .kept }, id: \.self) { section in
                    Button(language[section.title]) { load(section) }
                        .tint(tab == section ? uiColors.accent : .gray)
                }
            }
            #else
            Picker(language[.discover], selection: Binding(get: { tab }, set: { load($0) })) {
                ForEach(WeeklyTab.allCases.filter { $0 != .kept }, id: \.self) { section in
                    Text(language[section.title]).tag(section)
                }
            }
            .pickerStyle(.menu)
            .accessibilityIdentifier("weekly-section")
            #endif
            HStack {
                Button(language[.answers], action: review).focused($answersButton)
                if tab == .past && single == nil {
                    Button(language[.pickFilter]) {
                        if pending == nil { draft = applied; filterFailed = false; editing = true }
                    }.focused($filterButton)
                    Text(applied.label(language)).lineLimit(1).foregroundStyle(.tint)
                }
            }.font(.caption)
            if pending != nil { ProgressView() }
            if let notice { Text(notice).font(.caption) }
            if let page {
                let week = single == nil && tab == .week
                let summary = week ? page.summary(language, receipts: Set(receipts.keys)) : page.note
                if !summary.isEmpty { Text(summary).font(.caption).foregroundStyle(.secondary) }
                if page.albums.isEmpty && single == nil && tab == .past {
                    Text(applied == PastFilter() ? language[.noPastWeeks] : language[.noMatchingPicks])
                } else if page.albums.isEmpty && page.note.isEmpty { Text(language[.noWeeklyAlbums]) }
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 30 : 16) {
                        if week && page.albums.isEmpty {
                            Button(language[.addDiscoverArtist]) { addingArtist = true }
                                .disabled(pending != nil).focused($addArtistFocus)
                        }
                        ForEach(page.albums.indices, id: \.self) { index in
                            let album = page.albums[index]
                            if !album.heading.isEmpty && (index == 0 || page.albums[index - 1].heading != album.heading) {
                                Text(album.heading).font(.headline)
                            }
                            card(album, index: index)
                            Divider()
                        }
                        if let cursor = page.next {
                            Button(language[.loadMore]) { load(tab, cursor: cursor) }
                        }
                    }.padding(television ? 36 : 6)
                }.observePicks(session).id(tab)
            }
            Spacer(minLength: 0)
        }
        .confirmationDialog(language[.queueAlbum], isPresented: Binding(
            get: { adding != nil }, set: { if !$0 { adding = nil } }
        ), titleVisibility: .visible, presenting: adding) { pick in
            Button(language[.albumNext]) { enqueue(pick.album, pick.origin, .next) }
            Button(language[.addToUpNext]) { enqueue(pick.album, pick.origin, .upNext) }
            Button(language[.albumQueueEnd]) { enqueue(pick.album, pick.origin, .end) }
            Button(language[.cancel], role: .cancel) {}
        } message: { pick in Text(pick.album.title) }
        .confirmationDialog(language[.answersAccount], isPresented: Binding(
            get: { options != nil }, set: { if !$0 { options = nil } }
        ), titleVisibility: .visible, presenting: options) { album in
            ForEach(album.actions(tab), id: \.self) { choice in
                Button(language[choice.title]) {
                    run("Couldn’t confirm this change. Check DroppedNeedle before trying again.", write: true) {
                        let text = try await session.decide(album, tab: tab, action: choice)
                        if let group = album.group { receipts[group] = text }
                        notice = text
                    }
                }
            }
            Button(language[.cancel], role: .cancel) {}
        } message: { album in Text(album.title + " · " + album.artist) }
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
            HStack {
                Button(language[.back], action: back)
                Text(language[.answers]).font(.headline).foregroundStyle(.tint)
                Spacer()
                Button(language[.refresh], action: review)
            }
            Text(language[.answersAccount]).foregroundStyle(.secondary)
            if pending != nil { ProgressView() }
            if let notice { Text(notice).font(.caption) }
            if !rows.contains(where: { $0.label != nil }) { Text(language[.noAnswers]) }
            ScrollView {
                LazyVStack(spacing: television ? 32 : 14) {
                    ForEach(rows.indices, id: \.self) { index in
                        let row = rows[index]
                        if let label = row.label(language) {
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
                        }
                    }
                }.padding(television ? 30 : 8)
            }
        }
        .confirmationDialog(language[.undoQuestion], isPresented: Binding(
            get: { undo != nil }, set: { if !$0 { undo = nil } }
        ), titleVisibility: .visible, presenting: undo) { answer in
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
        #if os(tvOS)
        .focusable(album.local == nil && album.group == nil && album.sampleItem == nil)
        #endif
        let reason = album.group.flatMap { explanations[$0]?.text } ?? album.reason
        if !reason.isEmpty { Text(reason).font(.callout).foregroundStyle(.secondary) }
        PickActions(spacing: television ? 28 : 12) {
            actions(album, index: index)
        }.font(.caption)
    }

    @ViewBuilder private func actions(_ album: WeeklyAlbum, index: Int) -> some View {
        if album.playable {
            Button(language[.viewAlbum]) {
                run("Couldn’t find this album in your library. Refresh your picks and try again.") {
                    let pin = try await session.weeklyPin(album)
                    try Task.checkCancellation()
                    close()
                    open(pin)
                }
            }
            .disabled(pending != nil)
            .accessibilityLabel(language[.viewAlbum] + " · " + album.title + " · " + album.artist)
            Button(language[.playAlbum]) {
                guard pending == nil else { return }
                let request = player.requestPlay()
                run("Couldn’t start this album.") {
                    let local = try await session.weeklyPin(album)
                    let list = try await session.open(local)
                    guard !list.items.isEmpty else { throw DNError.invalidResponse }
                    try Task.checkCancellation()
                    guard player.acceptPlay(request) else { return }
                    player.play(list.items, at: 0, session: session, next: BrowseSource(.discover, detail: local).continuation(list.next))
                    played()
                }
            }
            if !player.queue.isEmpty && player.stationStatus == nil {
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
            Button(explanations[group] == nil ? language[.whyPick] : language[.lessPick]) {
                if explanations[group] != nil { explanations[group] = nil }
                else {
                    run("Couldn’t load more details.") {
                        let text = try await session.pickReason(album)
                        explanations[group] = text
                    }
                }
            }
            if let seeds = explanations[group]?.seeds, !seeds.isEmpty {
                Button(language[.tuneArtists]) { if pending == nil { taste = seeds } }
            }
            if receipts[group] == nil && !album.actions(tab).isEmpty {
                Button(language[.morePick]) { if pending == nil { options = album } }
            }
            if tab != .past && receipts[group] == nil && (album.canSave || album.saved) {
                Button(album.saved ? language[.removeLater] : language[.saveLater]) {
                    run("Couldn’t confirm this change. Refresh Later to check.", write: true) {
                        try await session.setLater(album, saved: !album.saved)
                        page = page?.afterLater(tab, group: group, saved: !album.saved)
                        notice = album.saved ? language[.removedLater] : language[.savedLater]
                    }
                }
            }
        }
    }

    private func back() {
        guard !writing else { return }
        if editing {
            submission = nil
            editing = false
            if television { filterButton = true }
            return
        }
        if answers != nil {
            guard pending == nil else { return }
            answers = nil
            if television { answersButton = true }
            notice = nil
            if refreshAfterUndo {
                refreshAfterUndo = false
                load(tab, pick: single)
            }
        } else {
            pending?.cancel()
            close()
        }
    }

    private func load(_ section: WeeklyTab, cursor: String? = nil, pick: WeeklyAlbum? = nil, filter: PastFilter? = nil) {
        run(language[.picksFailed]) {
            tab = section
            editing = false
            if let filter { applied = filter }
            single = pick
            if cursor == nil { page = nil; explanations = [:]; receipts = [:] }
            let result = try await session.weekly(section, cursor: cursor, filter: applied, language: language)
            page = pick.map { result.selected($0) } ?? (cursor == nil ? result : page?.appending(result))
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
