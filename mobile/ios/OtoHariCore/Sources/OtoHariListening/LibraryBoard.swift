#if os(iOS) || os(tvOS)
import SwiftUI
import Combine
import OtoHariHome
import OtoHariPlayback
import OtoHariCore

@MainActor
final class BoardState: ObservableObject {
    let shuffleSeed = UInt64.random(in: 0 ... .max)
    @Published var saved: Bool?
    var returnToQueues = false
    @Published var online = [LibraryBlock: LibraryContents]()
    @Published var block: LibraryBlock?
    @Published var selected: String?
    @Published var filtered: String?
    @Published var from: LibraryBlock?
    @Published var focus: String?

    @Published private(set) var revision = 0
    func invalidate(_ block: LibraryBlock) { online[block] = nil; revision += 1 }
    func reset() { filtered = nil; block = nil; selected = nil; from = nil; focus = nil }
    @Published private(set) var deviceQuery: String?
    @Published private(set) var category: LibraryBlock?
    func search(_ term: String, _ scope: LibraryBlock?) {
        let text = String(term.prefix(256))
        guard deviceQuery != text || category != scope else { return }
        reset()
        deviceQuery = text
        category = scope
    }
    func back() {
        if selected == nil || deviceQuery != nil { block = nil }
        selected = nil
    }
}

private struct FileSnapshot: Equatable {
    let songs: [SavedTrack]
    let played: [String]
    let index: DownloadIndex?
    let generation: Int
    let sections: [FilteredSection]
}

private struct DeviceSearchLoader: View {
    @ObservedObject var store: SavedMusic
    @ObservedObject var state: BoardState
    @Binding var matches: [LibraryBlock: LibraryContents]?
    @State private var index: DownloadSearch?

    private struct Request: Equatable {
        let id: UUID?
        let query: String
        let scope: LibraryBlock?
    }

    var body: some View {
        let files = FileSnapshot(songs: store.songs, played: [], index: store.index, generation: 0, sections: [])
        let request = Request(id: index?.id, query: state.deviceQuery ?? "", scope: state.category)
        Color.clear.task(id: files) {
            index = nil
            matches = nil
            let next = try? await build(files)
            if !Task.isCancelled { index = next }
        }.task(id: request) {
            matches = nil
            guard let index, index.id == request.id else { return }
            do {
                try await Task.sleep(nanoseconds: 100_000_000)
                let page = try await index.results(request.query, scope: request.scope)
                try Task.checkCancellation()
                matches = page
            } catch { /* Superseded by a new query or file inventory. */ }
        }
    }

    private nonisolated func build(_ files: FileSnapshot) async throws -> DownloadSearch {
        try await DownloadSearch(DownloadedLibrary(files.songs.map(\.track), index: files.index, feedback: FeedbackLedger()))
    }
}

private struct SavedLibraryLoader: View {
    @ObservedObject var store: SavedMusic
    @Binding var local: [LibraryBlock: LibraryContents]
    @Binding var shelves: [String: FilteredDownloads]
    let sections: [FilteredSection]

    var body: some View {
        let snapshot = FileSnapshot(songs: store.songs, played: store.played ?? [], index: store.index,
                                    generation: store.feedback.generation, sections: sections)
        Color.clear.task(id: snapshot) {
            let next = await build(snapshot, store.feedback)
            if !Task.isCancelled { local = next.0; shelves = next.1 }
        }
    }

    private nonisolated func build(_ snapshot: FileSnapshot, _ marks: FeedbackLedger) async
        -> ([LibraryBlock: LibraryContents], [String: FilteredDownloads]) {
        let collection = DownloadedLibrary(snapshot.songs.map(\.track), index: snapshot.index,
                                           feedback: marks, played: snapshot.played)
        var result = [LibraryBlock: LibraryContents]()
        for section in LibraryBlock.allCases {
            if Task.isCancelled { break }
            result[section] = collection.contents(section)
        }
        var files = [String: FilteredDownloads]()
        for section in snapshot.sections where section.library != nil {
            if Task.isCancelled { break }
            files[section.key] = collection.filtered(section)
        }
        return (result, files)
    }
}

private struct SavedHomeSnapshot: Equatable {
    let files: FileSnapshot
    let layout: HomeLayout
    let displays: [String: ShelfDisplay]
}

private struct SavedHomeLoader: View {
    @ObservedObject var store: SavedMusic
    @ObservedObject var model: HomeModel
    @Binding var rows: [DownloadedHomeRow]?
    let seed: UInt64

    var body: some View {
        let files = FileSnapshot(songs: store.songs, played: store.played ?? [], index: store.index, generation: store.feedback.generation,
                                 sections: model.filters.filter { $0.home != nil })
        let snapshot = SavedHomeSnapshot(files: files, layout: model.layout, displays: model.displays)
        if store.ready {
            Color.clear.task(id: snapshot) {
                let feedback = store.feedback
                var matches = [UUID: [String]]()
                for list in snapshot.layout.smart where snapshot.layout.shelves.contains(.smart) || snapshot.layout.contains(list.pin) {
                    if Task.isCancelled { return }
                    matches[list.id] = await store.matches(list)
                }
                let result = await build(snapshot, feedback, matches, seed)
                if !Task.isCancelled { rows = result }
            }
        }
    }

    private nonisolated func build(_ snapshot: SavedHomeSnapshot, _ marks: FeedbackLedger,
                                   _ matches: [UUID: [String]], _ seed: UInt64) async -> [DownloadedHomeRow] {
        let files = snapshot.files
        let library = DownloadedLibrary(files.songs.map(\.track), index: files.index, feedback: marks, played: files.played)
        return library.home(snapshot.layout, displays: snapshot.displays, filters: files.sections, matches: matches, shuffleSeed: seed)
    }
}

struct LibraryBoard: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var model: HomeModel
    let player: LibraryPlayer
    let queue: [Track]
    let now: Int
    @ObservedObject var state: BoardState
    let showAllHome: (() -> Void)?
    let searchDownloads: () -> Void
    let closeSearch: () -> Void
    @State private var matches: [LibraryBlock: LibraryContents]?
    let edit: () -> Void
    let manage: () -> Void
    let filtered: (FilteredSection) -> Void
    let browse: (Destination) -> Void
    let open: (Pin, [Pin]) -> Void
    let more: (Track) -> Void
    let chooseTracks: (TrackSelection) -> Void
    let year: () -> Void
    let mixes: () -> Void
    let queues: ((Bool) -> Void)?
    let jamLibrary: JamLibrary
    @State private var jams = false
    private var canOpenJams: Bool { !television && !saved && !session.offlineOnly && player.downloads?.online != false }
    @Environment(\.appLanguage) private var language
    @FocusState private var queuesFocused: Bool
    let expired: () -> Void
    let listen: ListenSelection
    @State private var homeRows: [DownloadedHomeRow]?
    @State private var playedPin: String?
    @State private var local = [LibraryBlock: LibraryContents]()
    @State private var shelves = [String: FilteredDownloads]()
    @State private var failed = Set<LibraryBlock>()
    @State private var previous = [LibraryBlock: LibraryContents]()
    @State private var previousRevision: Int?
    @State private var revision = 0

    private var saved: Bool {
        guard let store = player.downloads else { return false }
        return showAllHome != nil || session.offlineOnly || (state.saved ?? !store.online)
    }
    private var contents: [LibraryBlock: LibraryContents] { state.deviceQuery != nil ? (matches ?? [:]) : saved ? local : state.online }

    var body: some View {
        VStack(spacing: television ? 22 : 8) {
            if let block = state.block { expanded(block) }
            else if state.deviceQuery != nil { searchResults }
            else if let showAllHome { downloadedHome(showAllHome) }
            else if !television && model.library.usesDefaultSections && model.filters.onBoard(false).isEmpty { directory }
            else { overview }
        }
        #if os(iOS)
        .sheet(isPresented: $jams) {
            JamPanel(session: session, player: player, expired: expired, song: nil, library: jamLibrary)
                .presentationDragIndicator(.visible)
        }
        #endif
        .background {
            if state.deviceQuery != nil, let store = player.downloads {
                if store.ready { DeviceSearchLoader(store: store, state: state, matches: $matches) }
            } else if showAllHome != nil, let store = player.downloads {
                SavedHomeLoader(store: store, model: model, rows: $homeRows, seed: state.shuffleSeed)
            } else if saved, let store = player.downloads {
                // Avoid scanning the library for heading-only sections until opened.
                let sections = model.filters.filter { section in
                    section.library != nil && (section.library?.display?.preview != false ||
                        state.block == .tracks && state.filtered == section.key)
                }
                SavedLibraryLoader(store: store, local: $local, shelves: $shelves, sections: sections)
            }
        }
    }

    private func downloadedHome(_ showAll: @escaping () -> Void) -> some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: 14) {
                    #if os(iOS)
                    Text(language[.home]).font(.largeTitle.bold()).foregroundStyle(.tint)
                    if !session.offlineOnly { savedNotice(showAll) }
                    #else
                    Text("Home · Downloaded only").font(.headline).foregroundStyle(.tint)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 132), spacing: 10)]) {
                        if !session.offlineOnly { Button("Show all music", action: showAll) }
                        Button("Downloads") { browse(.downloads) }
                        Button("Search downloads", action: searchDownloads)
                        if model.canEdit { Button("Edit Home", action: edit) }
                    }
                    #endif
                    if let homeRows {
                        if homeRows.isEmpty {
                            #if os(iOS)
                            Text("No offline music in these sections.").font(.body).foregroundStyle(.secondary)
                            DirectoryLink(label: "Offline music", icon: "download") { browse(.downloads) }
                            #else
                            Text("No downloaded music in these sections. Open Downloads to see all saved songs.").foregroundStyle(.secondary)
                            #endif
                        }
                        ForEach(homeRows) { row in
                            VStack(alignment: .leading, spacing: 10) {
                                Button {
                                    state.reset()
                                    state.filtered = row.id
                                    state.block = .tracks
                                } label: {
                                    HStack {
                                        Text(row.title)
                                        #if os(iOS)
                                        Spacer()
                                        #endif
                                        Image(systemName: "chevron.right").foregroundStyle(.secondary)
                                    }.font(.headline).frame(minHeight: 44).contentShape(Rectangle())
                                }
                                #if os(iOS)
                                .buttonStyle(.plain)
                                #endif
                                if row.id == ShelfDisplay.pins, let playedPin, let page = row.page,
                                   let index = page.picks.firstIndex(where: { $0.pin.id == playedPin }) {
                                    PinBatchActions(title: page.picks[index].pin.title,
                                        browse: { activate(.tracks, page, index, filter: row.id) },
                                        close: { self.playedPin = nil })
                                }
                                if row.display.preview {
                                    ShelfPreview(session: session, model: model, display: row.display, picks: row.preview(),
                                                 restoreID: state.filtered == row.id ? state.focus : nil,
                                                 restored: { state.focus = nil }, local: player.downloads) { index in
                                        playedPin = nil
                                        if let pick = row.playbackPin(at: index), let store = player.downloads, player.listeningAlong == nil {
                                            if let batch = store.selection(pick.tracks, at: nil) {
                                                playedPin = pick.pin.id
                                                player.play(batch.tracks, at: batch.index, session: session)
                                            }
                                        } else if let page = row.page { activate(.tracks, page, index, filter: row.id) }
                                        else if let files = row.files { playRows(files.songs(), at: index) }
                                    }
                                }
                            }.id(row.id)
                        }
                    } else { ProgressView("Checking downloads…") }
                }.padding(4)
            }.task(id: homeRows != nil) {
                if let key = state.filtered { proxy.scrollTo(key, anchor: .center) }
            }
        }.font(.caption)
    }

    private func enter(_ block: LibraryBlock) {
        state.filtered = nil
        state.from = block
        if !saved, let target = block.destination { browse(target) }
        else { state.saved = saved; state.block = block }
    }

    private var canFilterOffline: Bool {
        !television && showAllHome == nil && state.deviceQuery == nil && player.downloads != nil && !session.offlineOnly
    }

    private func showOffline(_ enabled: Bool) {
        state.reset()
        state.saved = enabled
    }

    @ViewBuilder private var libraryFilters: some View {
        #if os(iOS)
        if canFilterOffline {
            Menu {
                Toggle("Show offline music", isOn: Binding(get: { saved }, set: showOffline))
            } label: {
                AppGlyph(name: "filter").frame(width: 20, height: 20).frame(width: 44, height: 44)
                    .foregroundStyle(saved ? Color.accentColor : Color.primary).contentShape(Rectangle())
            }.accessibilityLabel("Library filters").accessibilityAddTraits(saved ? .isSelected : [])
        }
        #endif
    }

    @ViewBuilder private var offlineNotice: some View {
        #if os(iOS)
        if canFilterOffline && saved { savedNotice { showOffline(false) } }
        #endif
    }

    #if os(iOS)
    private func savedNotice(_ clear: @escaping () -> Void) -> some View {
        HStack {
            Text("Offline music only").foregroundStyle(.secondary)
            Spacer()
            Button(action: clear) {
                Label("Show all music", systemImage: "xmark").frame(minHeight: 44)
            }.buttonStyle(.plain).foregroundStyle(.tint)
        }.font(.subheadline).padding(.vertical, 4)
    }
    #endif

    private var directory: some View {
        ScrollView {
            VStack(spacing: 0) {
                HStack {
                    Text(language[.library]).font(.largeTitle.bold()).foregroundStyle(.tint)
                    Spacer()
                    libraryFilters
                    if saved { PageAction(label: "Search downloads", icon: "search", action: searchDownloads) }
                    if model.canEdit { PageAction(label: "Edit Library", icon: "pencil", action: edit) }
                }.padding(.vertical, 12)
                offlineNotice
                ForEach([LibraryBlock.playlists, .artists, .albums, .tracks, .genres], id: \.self) { block in
                    DirectoryLink(label: block.title, icon: block.directoryGlyph, category: true) { enter(block) }
                }
                Spacer().frame(height: 20)
                if !saved { DirectoryLink(label: "Mix Builder", icon: "audio_lines", action: mixes) }
                DirectoryLink(label: language[.playQueue], icon: "list_music",
                              subtitle: saved ? nil : language[.queueServices]) { browse(.queue) }
                if canOpenJams { DirectoryLink(label: "Jams", icon: "users_round") { jams = true } }
                if let queues { DirectoryLink(label: language[.savedQueues], icon: "list_video") { queues(saved) } }
                if player.downloads != nil {
                    DirectoryLink(label: "Offline music", icon: "download") { browse(.downloads) }
                }
                if !saved { DirectoryLink(label: "Your Year", icon: "calendar_days", action: year) }
                ForEach([LibraryBlock.added, .played, .favorites], id: \.self) { block in
                    DirectoryLink(label: block.title, icon: block.directoryGlyph) { enter(block) }
                }
                if !saved && model.canEdit {
                    if !model.filters.isEmpty { DirectoryLink(label: "Saved filters", icon: "sliders_horizontal", action: manage) }
                }
            }.padding(.bottom, 16)
            #if os(iOS)
            .buttonStyle(.plain)
            #endif
        }
    }

    private var overview: some View {
        ScrollViewReader { proxy in
            ScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 28 : 14) {
                    HStack {
                        if television { Text("Library").font(.headline).foregroundStyle(.tint) }
                        else { Text(language[.library]).font(.largeTitle.bold()).foregroundStyle(.tint) }
                        Spacer()
                        libraryFilters
                        if !saved {
                            PageAction(label: "Refresh", icon: "refresh_cw") {
                                if previousRevision != state.revision { previous = [:] }
                                previousRevision = state.revision
                                previous.merge(state.online) { _, current in current }
                                state.online = [:]; failed = []; revision += 1
                            }
                        }
                        if model.canEdit { PageAction(label: television ? "Edit" : "Edit Library", icon: "pencil", action: edit).accessibilityLabel("Edit Library") }
                    }
                    offlineNotice
                    shortcuts
                    ForEach(Array(model.library.visible.enumerated()), id: \.element) { index, block in
                        customSections(index)
                        section(block).id(block)
                    }
                    customSections(model.library.visible.count)
                }.padding(television ? 28 : 4)
            }.task {
                if let key = state.filtered { proxy.scrollTo(key, anchor: .center) }
                else if let block = state.from { proxy.scrollTo(block, anchor: .center) }
            }
        }.font(.caption)
    }

    private func customSections(_ position: Int) -> some View {
        let sections = model.filters.onBoard(false).filter { section in
            guard let slot = section.library else { return false }
            return min(slot.after, model.library.visible.count) == position
        }
        return ForEach(sections) { item in
            if saved {
                downloadedShelf(item).id(item.key)
            } else {
                FilteredShelf(session: session, model: model, player: player, section: item, home: false,
                              revision: revision + state.revision, focus: state.filtered == item.key ? state.focus : nil,
                              restored: { state.focus = nil }, expired: expired, browse: { filtered(item) },
                              songActions: ShelfSongActions(player: player, options: more)) { pin, neighbors in
                    state.from = nil
                    state.filtered = item.key
                    state.focus = pin.id
                    open(pin, neighbors)
                }.id(item.key)
            }
        }
    }

    private func downloadedShelf(_ item: FilteredSection) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Button {
                state.reset()
                state.saved = true
                state.filtered = item.key
                state.block = .tracks
            } label: {
                HStack { Text(item.name); Image(systemName: "chevron.right") }
                    .font(.headline).frame(minHeight: 44)
            }
            if let display = item.library?.style(item.kind, tv: television), display.preview {
                if let files = shelves[item.key] {
                    if !files.note.isEmpty { Text(files.note).foregroundStyle(.secondary) }
                    if files.count > 0 {
                        ShelfPreview(session: session, model: model, display: display, picks: files.preview(display.capacity),
                                     restoreID: state.filtered == item.key ? state.focus : nil,
                                     restored: { state.focus = nil }, local: player.downloads) { index in
                            if let page = files.grouped { activate(.tracks, page, index, filter: item.key) }
                            else { playRows(files.songs(), at: index) }
                        }
                    }
                } else { ProgressView() }
            }
        }
    }

    private var shortcuts: some View {
        let gap: CGFloat = television ? 28 : 10
        return LazyVGrid(columns: [GridItem(.adaptive(minimum: television ? 320 : 132), spacing: gap)], spacing: gap) {
            if player.downloads != nil {
                if television && !session.offlineOnly {
                    LibraryShortcut(label: saved ? "Show all music" : "Downloaded only", icon: saved ? "library_big" : "download") {
                        state.reset(); state.saved = !saved
                    }
                }
                LibraryShortcut(label: television ? "Downloads" : "Offline music", icon: "download") { browse(.downloads) }
                if saved { LibraryShortcut(label: "Search downloads", icon: "search", action: searchDownloads) }
            }
            if !saved {
                if television { Button("Search") { browse(.all) } }
                LibraryShortcut(label: "Favorites", icon: "heart") { browse(.favorites) }
                LibraryShortcut(label: "Playlists", icon: "list_music") { browse(.playlists) }
                if model.canEdit && (television || !model.filters.isEmpty) { LibraryShortcut(label: "Saved filters", icon: "sliders_horizontal", action: manage) }
                LibraryShortcut(label: "Mix Builder", icon: "audio_lines", action: mixes)
                LibraryShortcut(label: "Your Year", icon: "calendar_days", action: year)
            } else if !canFilterOffline { Text("Downloaded music").foregroundStyle(.tint) }
            if !television {
                LibraryShortcut(label: language[.playQueue], icon: "list_music") { browse(.queue) }
                if canOpenJams { LibraryShortcut(label: "Jams", icon: "users_round") { jams = true } }
            }
            if let queues {
                LibraryShortcut(label: language[.savedQueues], icon: "list_end") {
                    state.returnToQueues = television
                    queues(saved)
                }
                .focused($queuesFocused)
                .task {
                    guard state.returnToQueues else { return }
                    await Task.yield()
                    guard !Task.isCancelled else { return }
                    queuesFocused = true
                    state.returnToQueues = false
                }
            }
        }
        #if os(iOS)
        .listeningSecondary()
        #endif
    }

    private func load(_ block: LibraryBlock) async {
        guard !saved, state.online[block] == nil, !failed.contains(block) else { return }
        do {
            let page = try await session.librarySection(block)
            try Task.checkCancellation()
            state.online[block] = page
            previous[block] = nil
            model.rememberArt(page.picks)
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { if !Task.isCancelled { failed.insert(block) } }
    }

    private func retry(_ block: LibraryBlock) -> some View {
        Button("Retry " + block.title) { failed.remove(block); revision += 1 }
    }

    private func section(_ block: LibraryBlock) -> some View {
        let display = model.library.display(block, tv: television)
        let fallback = !saved && previousRevision == state.revision ? previous[block] : nil
        return VStack(alignment: .leading, spacing: television ? 24 : 10) {
            Button {
                enter(block)
            } label: {
                LibrarySectionLabel(block: block)
            }
            if display.preview {
                if !saved && failed.contains(block) { retry(block) }
                else if fallback != nil { Text("Refreshing…").foregroundStyle(.secondary) }
                if let page = contents[block] ?? fallback {
                    if page.count == 0 { Text(page.note.isEmpty ? "No music here yet." : page.note).foregroundStyle(.secondary) }
                    else {
                        ShelfPreview(session: session, model: model, display: display, picks: page.picks,
                                     restoreID: state.from == block ? state.focus : nil,
                                     restored: { state.focus = nil }, listens: page.listens, listenMenu: listen,
                                     local: saved ? player.downloads : nil,
                                     songActions: ShelfSongActions(player: player, options: more)) { i in
                            activate(block, page, i)
                        }
                    }
                } else if saved || !failed.contains(block) { ProgressView() }
            }
        }.task(id: "\(state.revision)-\(revision)-\(saved)-\(display.preview)") { if display.preview { await load(block) } }
    }

    @ViewBuilder private var searchResults: some View {
        let query = state.deviceQuery ?? ""
        HStack {
            Button("Back", action: closeSearch)
            TextField("Search downloads", text: Binding(get: { state.deviceQuery ?? "" },
                set: { state.search($0, state.category) }))
                .onSubmit { model.rememberSearch(query, state.category?.destination ?? .all) }
                .listeningInput()
            if !query.isEmpty { Button("Clear") { state.search("", state.category) } }
        }
        ScrollView(.horizontal, showsIndicators: false) {
            HStack {
                Button("All") { state.search(query, nil) }
                    .underline(state.category == nil)
                ForEach(DownloadSearch.categories, id: \.self) { category in
                    Button(category.title) { state.search(query, category) }
                        .underline(state.category == category)
                }
            }.frame(minHeight: 44)
        }.fixedSize(horizontal: false, vertical: true)
        let recent = model.searches.rows.filter { $0.destination == .all || $0.downloadCategory != nil }
        if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !recent.isEmpty {
            HStack {
                Text("Recent searches").font(.headline)
                Spacer()
                Button("Clear history", action: model.clearSearches)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    ForEach(recent) { hint in
                        Button { state.search(hint.term, hint.downloadCategory) } label: {
                            VStack(alignment: .leading) {
                                Text(hint.term).lineLimit(1)
                                Text(hint.downloadCategory?.title ?? "All").font(.caption)
                            }.frame(maxWidth: 240, minHeight: 44)
                        }
                    }
                }
            }.fixedSize(horizontal: false, vertical: true)
        }
        if let matches {
            if matches.isEmpty { Text("No matches in downloaded music.").foregroundStyle(.secondary) }
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 10) {
                        ForEach(DownloadSearch.categories, id: \.self) { block in
                            if let page = matches[block] { resultSection(block, page) }
                        }
                    }
                }.onAppear {
                    if let focus = state.focus { proxy.scrollTo(focus, anchor: .center) }
                }
            }
        } else { ProgressView("Checking downloads…"); Spacer() }
    }

    @ViewBuilder private func resultSection(_ block: LibraryBlock, _ page: LibraryContents) -> some View {
        let count = state.category == nil ? min(4, page.count) : page.count
        HStack {
            Text("\(block.title) · \(page.count)").font(.headline)
            Spacer()
            if count < page.count {
                Button("See all") { state.search(state.deviceQuery ?? "", block) }
            }
        }
        ForEach(0..<count, id: \.self) { i in
            let pick = page.picks[i]
            let song = block == .tracks ? page.songs[i] : nil
            let subtitle = DownloadSearch.subtitle(pick)
            HStack {
                Button {
                    model.rememberSearch(state.deviceQuery ?? "", state.category?.destination ?? .all)
                    activate(block, page, i)
                } label: {
                    label(pick.pin.title, subtitle, song?.albumId ?? pick.tracks.first?.albumId,
                          parts: pick.pin.isCollection ? pick.art.parts : [], artist: pick.savedArtist,
                          playlist: pick.pin.isCollection ? pick.pin : nil)
                }
                #if os(iOS)
                .selectOfflineResult(page, at: i, song: song != nil)
                #else
                .contextMenu {
                    if song != nil {
                        Button("Select tracks") { chooseTracks(TrackSelection(page.songs, start: i)) }
                    }
                }
                #endif
                if let song { Button("More") { more(song) } }
            }.id(pick.pin.id)
        }
    }

    private func playRows(_ rows: [Track], at: Int? = nil, next: QueueContinuation? = nil, shuffle: Bool = false) {
        if saved || state.deviceQuery != nil {
            guard let choice = player.downloads?.selection(rows, at: at) else { return }
            if shuffle { player.playShuffled(choice.tracks, session: session) }
            else { player.play(choice.tracks, at: choice.index, session: session) }
        } else if shuffle { player.playShuffled(rows, session: session) }
        else { player.play(rows, at: at ?? 0, session: session, next: next) }
    }

    private func activate(_ block: LibraryBlock, _ page: LibraryContents, _ index: Int, filter: String? = nil) {
        if !page.listens.isEmpty { listen(page.listens[index], .open); return }
        if !page.songs.isEmpty {
            playRows(page.songs, at: index, next: page.next)
            return
        }
        let pin = page.picks[index].pin
        if saved && pin.kind == .track {
            playRows(page.picks[index].tracks, at: 0)
            return
        }
        state.filtered = filter
        state.from = filter == nil ? block : nil
        state.focus = pin.id
        if saved { state.saved = true; state.block = block; state.selected = pin.id }
        else {
            let display = model.library.display(block, tv: television)
            open(pin, page.picks.prefix(display.capacity).map(\.pin))
        }
    }

    private func expanded(_ block: LibraryBlock) -> some View {
        let key = saved && block == .tracks ? state.filtered : nil
        let row = homeRows?.first { $0.id == key }
        let shelf = showAllHome != nil ? row?.files : key.flatMap { shelves[$0] }
        let page = showAllHome != nil ? row?.page : (key == nil ? contents[block] : shelf?.grouped)
        let selected = page?.picks.first { $0.pin.id == state.selected }
        let songs = state.selected == nil ? page?.songs ?? [] : selected?.tracks ?? []
        let run = selected.flatMap { DetailSequence($0.pin, pins: page?.picks.map(\.pin) ?? []) }
        return VStack {
            HStack {
                Button("Back", action: state.back)
                Text(selected?.pin.title ?? row?.title ?? shelf?.name ?? block.title).lineLimit(2).foregroundStyle(.tint)
                Spacer()
            }
            offlineNotice
            ScrollViewReader { proxy in
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 28 : 12) {
                        if let shelf, !shelf.note.isEmpty { Text(shelf.note).foregroundStyle(.secondary) }
                        if showAllHome != nil && homeRows != nil && row == nil {
                            Text("No downloaded music in this section.")
                        } else if let shelf, page == nil, state.selected == nil {
                            if shelf.count > 0 { songRows(shelf.songs()) }
                        } else if let shelf, page == nil {
                            Text("This download is no longer available in " + shelf.name + ".")
                        } else if state.deviceQuery != nil && matches != nil && page == nil {
                            Text("This download is no longer available.")
                        } else if !saved && failed.contains(block) { retry(block) }
                        else if let page {
                            if page.count == 0 { Text(page.note.isEmpty ? "No music here yet." : page.note) }
                            else if !songs.isEmpty {
                                if showAllHome != nil, selected?.pin.kind == .radio {
                                    Text("Downloaded songs only. Reopen the station online for live radio.").foregroundStyle(.secondary)
                                }
                                if showAllHome != nil, selected?.pin.kind == .mix {
                                    Text("Downloaded songs from the last mix opened on this device.").foregroundStyle(.secondary)
                                }
                                if saved, let store = player.downloads, let artist = selected?.savedArtist {
                                    ArtistPicture(session: session, name: artist.title, side: 88, link: nil, artist: artist,
                                                  saved: store, cachedAlbum: songs.first?.albumId)
                                }
                                if saved, let store = player.downloads, let selected, selected.pin.hasCoverEditor {
                                    HStack {
                                        CollectionCover(session: session, parts: selected.art.parts, side: 52,
                                                        cacheOnly: store, pin: selected.pin)
                                        PlaylistCoverButton(session: session, pin: selected.pin, tracks: songs, expired: {}, saved: store)
                                    }
                                }
                                #if os(iOS)
                                if saved, block == .tracks, state.selected == nil, key == nil,
                                   state.deviceQuery == nil, showAllHome == nil, let store = player.downloads {
                                    songActions(songs)
                                    PhoneLibraryTracks(session: session, display: model.library.pages[.tracks],
                                                       tracks: songs, current: songs.playingRow(in: player.queue, at: player.index),
                                                       cacheOnly: store,
                                                       subtitle: { $0.artistName },
                                                       play: { playRows(songs, at: $0) },
                                                       action: more)
                                } else { songRows(songs) }
                                #else
                                songRows(songs)
                                #endif
                            }
                            else if state.selected != nil { Text("This download is no longer available.") }
                            else {
                                if let shelf { songActions(shelf.songs()) }
                                #if os(iOS)
                                if saved, LibraryPages.categories.contains(block), key == nil, state.deviceQuery == nil,
                                   showAllHome == nil, page.listens.isEmpty, let store = player.downloads {
                                    PhoneSavedPage(session: session, store: store, display: model.library.pages[block],
                                                   picks: page.picks) { activate(block, page, $0, filter: key) }
                                } else { expandedRows(block, page, key) }
                                #else
                                expandedRows(block, page, key)
                                #endif
                            }
                        } else { ProgressView() }
                    }.padding(television ? 28 : 4)
                }.id(state.selected).task(id: state.selected) {
                    guard state.selected == nil, let id = state.focus,
                          let index = page?.picks.firstIndex(where: { $0.pin.id == id }) else { return }
                    proxy.scrollTo(index, anchor: .center)
                }
            }
        }.detailSwipe(run, session: session) { step in
            guard let next = run?.moved(step) else { return }
            state.selected = next.current.id
            state.focus = next.current.id
        }.task(id: revision) { await load(block) }
    }

    private func expandedRows(_ block: LibraryBlock, _ page: LibraryContents, _ key: String?) -> some View {
        ForEach(0..<page.count, id: \.self) { i in
            HStack {
                Button { activate(block, page, i, filter: key) } label: {
                    if page.listens.isEmpty {
                        let pick = page.picks[i]
                        let detail = pick.pin.kind == .track ? pick.pin.detail : "\(pick.tracks.count) saved"
                        label(pick.pin.title, detail, pick.tracks.first?.albumId,
                              parts: pick.pin.isCollection ? pick.art.parts : [], artist: saved ? pick.savedArtist : nil, playlist: pick.pin.isCollection ? pick.pin : nil)
                    } else {
                        let event = page.listens[i]
                        label(event.title, event.detail, event.albumID, tile: event.tile, playedAt: event.playedAt)
                    }
                }
                if !page.listens.isEmpty {
                    ListenOptions(event: page.listens[i], listen: listen)
                }
            }
        }
    }

    private func songActions(_ songs: [Track]) -> some View {
        HStack {
            Button("Play") { playRows(songs) }
            Button("Shuffle") { playRows(songs, shuffle: true) }
            Button("Select") { chooseTracks(TrackSelection(songs)) }
        }
    }

    @ViewBuilder private func songRows(_ songs: [Track]) -> some View {
        let activeRow = songs.playingRow(in: queue, at: now)
        songActions(songs)
        ForEach(songs.indices, id: \.self) { i in
            let song = songs[i]
            HStack {
                Button { playRows(songs, at: i) } label: {
                    HStack {
                        if i == activeRow { Image(systemName: "waveform").foregroundStyle(.tint) }
                        label(song.title, song.artistName, song.albumId)
                    }
                }
                .accessibilityAddTraits(i == activeRow ? .isSelected : [])
                #if os(iOS)
                .selectSong(songs, at: i, local: saved)
                #else
                .contextMenu {
                    Button("Select tracks") { chooseTracks(TrackSelection(songs, start: i)) }
                }
                #endif
                Button("More") { more(song) }
            }
        }
    }

    private func label(_ title: String, _ subtitle: String, _ album: String?, parts: [String] = [], tile: String? = nil, artist: Pin? = nil, playlist: Pin? = nil, playedAt: Date? = nil) -> some View {
        HStack {
            if saved, let store = player.downloads, !parts.isEmpty || playlist?.hasCoverEditor == true {
                CollectionCover(session: session, parts: parts, side: 48, cacheOnly: store, pin: playlist)
            } else if saved, let artist, let store = player.downloads {
                AlbumThumbnail(session: session, id: album ?? "", artist: artist, cacheOnly: store)
            } else if let album, !album.isEmpty {
                AlbumThumbnail(session: session, id: album, cacheOnly: saved ? player.downloads : nil)
            } else if !saved, let tile {
                AlbumThumbnail(session: session, id: "", tile: tile)
            }
            VStack(alignment: .leading) {
                Text(title).font(.headline).lineLimit(1)
                Text(subtitle).font(.caption).opacity(0.8).lineLimit(1)
                if let playedAt { ListenTime(instant: playedAt) }
            }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        }
    }
}
#endif
