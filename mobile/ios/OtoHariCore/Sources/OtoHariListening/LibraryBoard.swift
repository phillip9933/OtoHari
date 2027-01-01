#if os(iOS) || os(tvOS)
import SwiftUI
import Combine
import OtoHariHome
import OtoHariPlayback
import OtoHariCore

#if os(iOS)
/// The app's tinted switch style is for inline settings. In a native menu
/// a custom switch can become an inert row, so use a checked action instead.
struct LibraryMenuCheck: View {
    let title: String
    let isOn: Bool
    let set: (Bool) -> Void

    var body: some View {
        Button { set(!isOn) } label: {
            if isOn { Label(title, systemImage: "checkmark") }
            else { Text(title) }
        }
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }
}
#endif

@MainActor
final class BoardState: ObservableObject {
    let shuffleSeed = UInt64.random(in: 0 ... .max)
    @Published var saved: Bool?
    @Published var savedArtists: ArtistScope = .albums
    var returnToQueues = false
    @Published var online = [LibraryBlock: LibraryContents]()
    @Published var block: LibraryBlock?
    @Published var selected: String?
    @Published var filtered: String?
    @Published var from: LibraryBlock?
    @Published var focus: String?

    @Published private(set) var revision = 0
    func invalidate(_ block: LibraryBlock) { online[block] = nil; revision += 1 }
    func reset() { savedArtists = .albums; filtered = nil; block = nil; selected = nil; from = nil; focus = nil }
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
        if selected == nil || deviceQuery != nil {
            savedArtists = .albums
            block = nil
        }
        selected = nil
    }
}

struct FileSnapshot: Equatable {
    let songs: [SavedTrack]
    let played: [String]
    let index: DownloadIndex?
    let generation: Int
    let sections: [FilteredSection]
    let lists: [DeviceList]
    let matchRevision: Int

    @MainActor func cached(_ store: SavedMusic) async -> [UUID: [String]] {
        var matches = [UUID: [String]]()
        for list in lists {
            if Task.isCancelled { break }
            matches[list.id] = await store.matches(list)
        }
        return matches
    }
}

private struct DeviceSearchLoader: View {
    @ObservedObject var store: SavedMusic
    @ObservedObject var state: BoardState
    @Binding var matches: [LibraryBlock: LibraryContents]?
    let lists: [DeviceList]
    @State private var index: DownloadSearch?

    private struct Request: Equatable {
        let id: UUID?
        let query: String
        let scope: LibraryBlock?
    }

    var body: some View {
        let files = FileSnapshot(songs: store.songs, played: [], index: store.index, generation: store.feedback.generation,
                                 sections: [], lists: lists, matchRevision: store.matchRevision)
        let request = Request(id: index?.id, query: state.deviceQuery ?? "", scope: state.category)
        Color.clear.task(id: files) {
            index = nil
            matches = nil
            let next = try? await build(files, store.feedback, await files.cached(store))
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

    private nonisolated func build(_ files: FileSnapshot, _ marks: FeedbackLedger,
                                   _ cached: [UUID: [String]]) async throws -> DownloadSearch {
        try Task.checkCancellation()
        let library = DownloadedLibrary(files.songs.map(\.track), index: files.index, feedback: marks)
        return try await DownloadSearch(library, lists: files.lists, matches: cached)
    }
}

struct ArtistScopeChoices: View {
    @Environment(\.appLanguage) private var language
    let scope: ArtistScope
    let choose: (ArtistScope) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: television ? 24 : 12) {
                ForEach(ArtistScope.allCases, id: \.self) { option in
                    Button(option.label(language)) { choose(option) }
                        .frame(minHeight: 44)
                        .overlay(alignment: .bottom) {
                            if scope == option { Capsule().fill(.tint).frame(height: 3) }
                        }
                        .accessibilityAddTraits(scope == option ? .isSelected : [])
                }
            }.padding(television ? 20 : 4)
        }.preserveHorizontalScroll()
    }
}

// Group the selected credit view off the main actor without rebuilding the other shelves.
private struct SavedArtistLoader: View {
    @ObservedObject var store: SavedMusic
    let scope: ArtistScope
    @Binding var result: (ArtistScope, LibraryContents)?

    private struct Request: Equatable {
        let songs: [SavedTrack]
        let scope: ArtistScope
    }

    var body: some View {
        let request = Request(songs: store.songs, scope: scope)
        Color.clear.task(id: request) {
            let page = await build(request)
            if !Task.isCancelled { result = (request.scope, page) }
        }
    }

    private nonisolated func build(_ request: Request) async -> LibraryContents {
        let files = DownloadedLibrary(request.songs.map(\.track), index: nil, feedback: FeedbackLedger())
        return files.artistPage(request.scope)
    }
}

private struct SavedLibraryLoader: View {
    @ObservedObject var store: SavedMusic
    @Binding var local: [LibraryBlock: LibraryContents]
    @Binding var shelves: [String: FilteredDownloads]
    let sections: [FilteredSection]
    let lists: [DeviceList]

    var body: some View {
        let snapshot = FileSnapshot(songs: store.songs, played: store.played ?? [], index: store.index,
                                    generation: store.feedback.generation, sections: sections,
                                    lists: lists, matchRevision: store.matchRevision)
        Color.clear.task(id: snapshot) {
            let next = await build(snapshot, store.feedback, await snapshot.cached(store))
            if !Task.isCancelled { local = next.0; shelves = next.1 }
        }
    }

    private nonisolated func build(_ snapshot: FileSnapshot, _ marks: FeedbackLedger,
                                   _ cached: [UUID: [String]]) async
        -> ([LibraryBlock: LibraryContents], [String: FilteredDownloads]) {
        let collection = DownloadedLibrary(snapshot.songs.map(\.track), index: snapshot.index,
                                           feedback: marks, played: snapshot.played)
        var result = [LibraryBlock: LibraryContents]()
        for section in LibraryBlock.allCases {
            if Task.isCancelled { break }
            result[section] = section == .playlists ? collection.playlists(snapshot.lists, matches: cached) : collection.contents(section)
        }
        let files = collection.filteredSections(snapshot.sections.filter { $0.library != nil })
        return (result, files)
    }
}

private struct SavedHomeSnapshot: Equatable {
    let files: FileSnapshot
    let layout: HomeLayout
    let language: AppLanguage
    let displays: [String: ShelfDisplay]
}

private struct SavedHomeLoader: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var store: SavedMusic
    @ObservedObject var model: HomeModel
    @Binding var rows: [DownloadedHomeRow]?
    let seed: UInt64

    var body: some View {
        let files = FileSnapshot(songs: store.songs, played: store.played ?? [], index: store.index, generation: store.feedback.generation,
                                 sections: model.filters.filter { $0.home != nil },
                                 lists: model.layout.smart.filter { model.layout.shelves.contains(.smart) || model.layout.contains($0.pin) },
                                 matchRevision: store.matchRevision)
        let snapshot = SavedHomeSnapshot(files: files, layout: model.layout, language: language, displays: model.displays)
        if store.ready {
            Color.clear.task(id: snapshot) {
                let feedback = store.feedback
                let matches = await files.cached(store)
                if Task.isCancelled { return }
                let result = await build(snapshot, feedback, matches, seed)
                if !Task.isCancelled { rows = result }
            }
        }
    }

    private nonisolated func build(_ snapshot: SavedHomeSnapshot, _ marks: FeedbackLedger,
                                   _ matches: [UUID: [String]], _ seed: UInt64) async -> [DownloadedHomeRow] {
        let files = snapshot.files
        let library = DownloadedLibrary(files.songs.map(\.track), index: files.index, feedback: marks, played: files.played)
        return library.home(snapshot.layout, displays: snapshot.displays, filters: files.sections, matches: matches,
                            shuffleSeed: seed, language: snapshot.language, tv: television)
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
    let mixes: (MixSource) -> Void
    let queues: ((Bool) -> Void)?
    let jamLibrary: JamLibrary
    @State private var jams = false
    private var canOpenJams: Bool { !television && !saved && !session.offlineOnly && player.downloads?.online != false }
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var uiColors
    @FocusState private var queuesFocused: Bool
    let expired: () -> Void
    let listen: ListenSelection
    @State private var homeRows: [DownloadedHomeRow]?
    @State private var playedPin: String?
    @State private var local = [LibraryBlock: LibraryContents]()
    @State private var alternateArtists: (ArtistScope, LibraryContents)?
    @State private var shelves = [String: FilteredDownloads]()
    @State private var failed = Set<LibraryBlock>()
    @State private var previous = [LibraryBlock: LibraryContents]()
    @State private var previousRevision: Int?
    @State private var revision = 0

    private var saved: Bool {
        guard let store = player.downloads else { return false }
        return showAllHome != nil || state.deviceQuery != nil || session.offlineOnly || (state.saved ?? !store.online)
    }
    private var contents: [LibraryBlock: LibraryContents] { state.deviceQuery != nil ? (matches ?? [:]) : saved ? local : state.online }

    var body: some View {
        VStack(spacing: television ? 22 : 8) {
            if let block = state.block { expanded(block) }
            else if state.deviceQuery != nil { searchResults }
            else if let showAllHome { downloadedHome(showAllHome) }
            else if !television && model.library.directory && model.filters.onBoard(false).isEmpty { directory }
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
                if store.ready { DeviceSearchLoader(store: store, state: state, matches: $matches, lists: model.layout.smart) }
            } else if showAllHome != nil, let store = player.downloads {
                SavedHomeLoader(store: store, model: model, rows: $homeRows, seed: state.shuffleSeed)
            } else if saved, let store = player.downloads {
                // Avoid scanning the library for heading-only sections until opened.
                let sections = model.filters.filter { section in
                    section.library != nil && (section.library?.display?.preview != false ||
                        state.block == .tracks && state.filtered == section.key)
                }
                SavedLibraryLoader(store: store, local: $local, shelves: $shelves, sections: sections, lists: model.layout.smart)
                if state.block == .artists, state.savedArtists != .albums {
                    SavedArtistLoader(store: store, scope: state.savedArtists, result: $alternateArtists)
                }
            }
        }
    }

    private func downloadedHome(_ showAll: @escaping () -> Void) -> some View {
        ScrollViewReader { proxy in
            BrowseScrollView {
                LazyVStack(alignment: .leading, spacing: 14) {
                    #if os(iOS)
                    // The parent Home header also stays visible in offline mode.
                    if !session.offlineOnly { savedNotice(showAll) }
                    if let store = player.downloads {
                        OfflineHomeSummaryCard(
                            player: player,
                            store: store,
                            showAll: showAll,
                            openDownloads: { browse(.downloads) },
                            playShuffled: { tracks in playRows(tracks, shuffle: true) }
                        )
                    }
                    #else
                    Text(language[.savedHome]).font(.headline).foregroundStyle(.tint)
                    LazyVGrid(columns: [GridItem(.adaptive(minimum: 132), spacing: 10)]) {
                        if !session.offlineOnly { Button(language[.savedShowAll], action: showAll) }
                        Button(language[.downloads]) { browse(.downloads) }
                        Button(language[.searchDownloads], action: searchDownloads)
                        if model.canEdit { Button(language[.savedEditHome], action: edit) }
                    }
                    if let store = player.downloads {
                        OfflineHomeSummaryCard(
                            player: player,
                            store: store,
                            showAll: showAll,
                            openDownloads: { browse(.downloads) },
                            playShuffled: { tracks in playRows(tracks, shuffle: true) }
                        )
                    }
                    #endif
                    if let homeRows {
                        if homeRows.isEmpty {
                            #if os(iOS)
                            if player.downloads?.songs.isEmpty != true {
                                Text(language[.savedEmptyHome]).font(.body).foregroundStyle(.secondary)
                                DirectoryLink(label: language[.savedOffline], icon: "download") { browse(.downloads) }
                            }
                            #else
                            Text(language[.savedEmptyTV]).foregroundStyle(.secondary)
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
                    } else { ProgressView(language[.savedChecking]) }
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
                LibraryMenuCheck(title: language[.savedShowOffline], isOn: saved, set: showOffline)
            } label: {
                SubpageIconBadge(icon: "filter", active: saved)
            }.accessibilityLabel(language[.savedLibraryFilters]).accessibilityAddTraits(saved ? .isSelected : [])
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
            Text(language[.savedOfflineOnly]).foregroundStyle(.secondary)
            Spacer()
            Button(action: clear) {
                Label(language[.savedShowAll], systemImage: "xmark").frame(minHeight: 44)
            }.buttonStyle(.plain).foregroundStyle(.tint)
        }.font(.subheadline).padding(.vertical, 4)
    }
    #endif

    private var directory: some View {
        BrowseScrollView {
            VStack(spacing: 0) {
                HStack {
                    #if os(iOS)
                    PhonePageTitle(language[.library])
                    #else
                    Text(language[.library]).font(.largeTitle.bold()).foregroundStyle(uiColors.heading)
                    #endif
                    Spacer()
                    libraryFilters
                    if saved { PageAction(label: language[.searchDownloads], icon: "search", action: searchDownloads) }
                    if model.canEdit { PageAction(label: language[.savedEditLibrary], icon: "pencil", action: edit) }
                }.padding(.vertical, 12)
                offlineNotice
                ForEach(model.library.visible.prefix(model.library.toolsIndex), id: \.self) { block in
                    DirectoryLink(label: model.library.label(block, language), icon: block.directoryGlyph, category: block.category) { enter(block) }
                }
                Spacer().frame(height: 20)
                DirectoryLink(label: language[.savedMixBuilder], icon: "audio_lines") {
                    mixes(saved ? .downloads : .library)
                }
                DirectoryLink(label: language[.playQueue], icon: "list_music",
                              subtitle: saved ? nil : language[.queueServices]) { browse(.queue) }
                if canOpenJams { DirectoryLink(label: language[.savedJams], icon: "users_round") { jams = true } }
                if let queues { DirectoryLink(label: language[.savedQueues], icon: "list_video") { queues(saved) } }
                if player.downloads != nil {
                    DirectoryLink(label: language[.savedOffline], icon: "download") { browse(.downloads) }
                }
                if !saved { DirectoryLink(label: language[.discoverYear], icon: "calendar_days", action: year) }
                ForEach(model.library.visible.dropFirst(model.library.toolsIndex), id: \.self) { block in
                    DirectoryLink(label: model.library.label(block, language), icon: block.directoryGlyph) { enter(block) }
                }
                if !saved && model.canEdit {
                    if !model.filters.isEmpty { DirectoryLink(label: language[.savedFilters], icon: "sliders_horizontal", action: manage) }
                }
            }.padding(.bottom, 16)
            #if os(iOS)
            .buttonStyle(.plain)
            #endif
        }
    }

    private var overview: some View {
        ScrollViewReader { proxy in
            BrowseScrollView {
                LazyVStack(alignment: .leading, spacing: television ? 28 : 14) {
                    HStack {
                        #if os(iOS)
                        PhonePageTitle(language[.library])
                        #else
                        Text(language[.library]).font(.headline).foregroundStyle(.tint)
                        #endif
                        Spacer()
                        libraryFilters
                        if !saved {
                            PageAction(label: language[.refresh], icon: "refresh_cw") {
                                if previousRevision != state.revision { previous = [:] }
                                previousRevision = state.revision
                                previous.merge(state.online) { _, current in current }
                                state.online = [:]; failed = []; revision += 1
                            }
                        }
                        if model.canEdit { PageAction(label: television ? language[.editCommand] : language[.savedEditLibrary], icon: "pencil", action: edit).accessibilityLabel(language[.savedEditLibrary]) }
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
                HStack {
                    Text(item.name)
                    #if os(iOS)
                    Spacer()
                    #endif
                    Image(systemName: "chevron.right").foregroundStyle(.secondary)
                }.font(.headline).frame(minHeight: 44).contentShape(Rectangle())
            }
            #if os(iOS)
            .buttonStyle(.plain)
            #endif
            if let display = item.library?.style(item.kind, tv: television), display.preview {
                if let files = shelves[item.key] {
                    if let note = files.note { Text(language[note]).foregroundStyle(.secondary) }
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
                    LibraryShortcut(label: saved ? language[.savedShowAll] : language[.savedOnly], icon: saved ? "library_big" : "download") {
                        state.reset(); state.saved = !saved
                    }
                }
                LibraryShortcut(label: television ? language[.downloads] : language[.savedOffline], icon: "download") { browse(.downloads) }
                if saved { LibraryShortcut(label: language[.searchDownloads], icon: "search", action: searchDownloads) }
            }
            if !saved {
                if television { Button(language[.search]) { browse(.all) } }
                if !model.library.linksByDefault {
                    LibraryShortcut(label: language[.savedFavorites], icon: "heart") { browse(.favorites) }
                    LibraryShortcut(label: language[.navPlaylists], icon: "list_music") { browse(.playlists) }
                }
                if model.canEdit && (television || !model.filters.isEmpty) { LibraryShortcut(label: language[.savedFilters], icon: "sliders_horizontal", action: manage) }
                LibraryShortcut(label: language[.savedMixBuilder], icon: "audio_lines") { mixes(.library) }
                LibraryShortcut(label: language[.discoverYear], icon: "calendar_days", action: year)
            } else if !canFilterOffline { Text(language[.savedMusicTitle]).foregroundStyle(.tint) }
            if !television {
                if saved {
                    LibraryShortcut(label: language[.savedMixBuilder], icon: "audio_lines") { mixes(.downloads) }
                }
                LibraryShortcut(label: language[.playQueue], icon: "list_music") { browse(.queue) }
                if canOpenJams { LibraryShortcut(label: language[.savedJams], icon: "users_round") { jams = true } }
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
            let page = try await session.librarySection(block, layout: model.layout)
            try Task.checkCancellation()
            state.online[block] = page
            #if os(iOS) && canImport(WatchConnectivity)
            if block == .played {
                PhoneWatchSessionBridge.shared.updateLibrary(player, albums: page.albumNeighbors)
            } else if block == .playlists {
                PhoneWatchSessionBridge.shared.updateLibrary(player, playlists: page.picks.prefix(64).map(\.pin))
            }
            #endif
            previous[block] = nil
            model.rememberArt(page.picks)
        } catch DNError.signedOut { if !Task.isCancelled { expired() } }
        catch { if !Task.isCancelled { failed.insert(block) } }
    }

    private func retry(_ block: LibraryBlock) -> some View {
        Button(language[.retry] + " " + model.library.label(block, language)) {
            if let page = state.online.removeValue(forKey: block) {
                if previousRevision != state.revision { previous = [:] }
                previousRevision = state.revision
                previous[block] = page
            }
            failed.remove(block)
            revision += 1
        }
    }

    private func section(_ block: LibraryBlock) -> some View {
        let display = model.library.display(block, tv: television)
        let fallback = !saved && previousRevision == state.revision ? previous[block] : nil
        return VStack(alignment: .leading, spacing: television ? 24 : 10) {
            Button {
                enter(block)
            } label: {
                LibrarySectionLabel(title: model.library.label(block, language), block: block)
            }
            if display.preview {
                if !saved && (failed.contains(block) || state.online[block]?.playlistsIncomplete == true) { retry(block) }
                else if fallback != nil { Text(language[.discoverRefresh]).foregroundStyle(.secondary) }
                if let page = contents[block] ?? fallback {
                    if page.count == 0 {
                        if !page.playlistsIncomplete { Text(language[page.note ?? .savedNoMusic]).foregroundStyle(.secondary) }
                    }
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
            #if os(iOS)
            SubpageBackButton(label: language[.back], action: closeSearch)
            #else
            Button(language[.back], action: closeSearch)
            #endif
            TextField(language[.searchDownloads], text: Binding(get: { state.deviceQuery ?? "" },
                set: { state.search($0, state.category) }))
                .onSubmit { model.rememberSearch(query, state.category?.destination ?? .all) }
                .listeningInput()
            if !query.isEmpty {
                #if os(iOS)
                Button { state.search("", state.category) } label: {
                    Text(language[.clear]).subpagePill()
                }.buttonStyle(.plain)
                #else
                Button(language[.clear]) { state.search("", state.category) }
                #endif
            }
        }
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                #if os(iOS)
                Button { state.search(query, nil) } label: {
                    Text(language[.savedAll]).subpagePill(active: state.category == nil)
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(state.category == nil ? .isSelected : [])
                ForEach(DownloadSearch.categories, id: \.self) { category in
                    Button { state.search(query, category) } label: {
                        Text(language[category.heading]).subpagePill(active: state.category == category)
                    }
                    .buttonStyle(.plain)
                    .accessibilityAddTraits(state.category == category ? .isSelected : [])
                }
                #else
                Button(language[.savedAll]) { state.search(query, nil) }
                    .underline(state.category == nil)
                ForEach(DownloadSearch.categories, id: \.self) { category in
                    Button(language[category.heading]) { state.search(query, category) }
                        .underline(state.category == category)
                }
                #endif
            }.frame(minHeight: 44)
        }.fixedSize(horizontal: false, vertical: true)
        let recent = model.searches.rows.filter { $0.destination == .all || $0.downloadCategory != nil }
        if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !recent.isEmpty {
            HStack {
                Text(language[.savedRecentSearches]).font(.headline)
                Spacer()
                Button(language[.savedClearHistory], action: model.clearSearches)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack {
                    ForEach(recent) { hint in
                        Button { state.search(hint.term, hint.downloadCategory) } label: {
                            VStack(alignment: .leading) {
                                Text(hint.term).lineLimit(1)
                                Text(hint.downloadCategory.map { language[$0.heading] } ?? language[.savedAll]).font(.caption)
                            }.frame(maxWidth: 240, minHeight: 44)
                        }
                    }
                }
            }.fixedSize(horizontal: false, vertical: true)
        }
        if let matches {
            if matches.isEmpty { Text(language[.savedNoResults]).foregroundStyle(.secondary) }
            ScrollViewReader { proxy in
                BrowseScrollView {
                    LazyVStack(alignment: .leading, spacing: 10) {
                        ForEach(DownloadSearch.categories, id: \.self) { block in
                            if let page = matches[block] { resultSection(block, page) }
                        }
                    }
                }.onAppear {
                    if let focus = state.focus { proxy.scrollTo(focus, anchor: .center) }
                }
            }
        } else { ProgressView(language[.savedChecking]); Spacer() }
    }

    @ViewBuilder private func resultSection(_ block: LibraryBlock, _ page: LibraryContents) -> some View {
        let count = state.category == nil ? min(4, page.count) : page.count
        HStack {
            Text("\(language[block.heading]) · \(page.count)").font(.headline)
            Spacer()
            if count < page.count {
                Button(language[.savedSeeAll]) { state.search(state.deviceQuery ?? "", block) }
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
                          playlist: pick.pin.isCollection ? pick.pin : nil,
                          pin: pick.pin, tracks: song.map { [$0] } ?? pick.tracks)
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
                if let song {
                    #if os(iOS)
                    PadAnchoredTrackMenuButton(
                        label: language[.queueMoreFor].replacingOccurrences(of: "{song}", with: song.title),
                        raised: false,
                        track: song,
                        onPhoneTap: { more(song) }
                    ) { selected, dismiss in
                        padTrackPopoverMenu(selected, dismiss: dismiss)
                    }
                    #else
                    Button(language[.morePick]) { more(song) }
                    #endif
                }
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
        let scopeArtists = saved && block == .artists && showAllHome == nil && state.deviceQuery == nil
        let page: LibraryContents?
        if scopeArtists && state.savedArtists != .albums {
            page = alternateArtists?.0 == state.savedArtists ? alternateArtists?.1 : nil
        } else {
            page = showAllHome != nil ? row?.page : (key == nil ? contents[block] : shelf?.grouped)
        }
        let selected = page?.picks.first { $0.pin.id == state.selected }
        let songs = state.selected == nil ? page?.songs ?? [] : selected?.tracks ?? []
        return VStack {
            #if os(iOS)
            let headerTitle = selected?.pin.title ?? row?.title ?? shelf?.name ?? model.library.label(block, language)
            let headerEyebrow = selected?.pin.label(language) ?? (saved ? language[.downloads] : language[.library])
            SubpageHeader(title: headerTitle, eyebrow: headerEyebrow, backLabel: language[.back], back: state.back)
            #else
            HStack {
                Button(language[.back], action: state.back)
                Text(selected?.pin.title ?? row?.title ?? shelf?.name ?? model.library.label(block, language))
                    .font(.title3.bold()).lineLimit(2).foregroundStyle(.tint)
                Spacer()
            }
            #endif
            offlineNotice
            if scopeArtists && state.selected == nil {
                ArtistScopeChoices(scope: state.savedArtists) { option in
                    if state.savedArtists != option {
                        state.focus = nil
                        alternateArtists = nil
                        state.savedArtists = option
                    }
                }
            }
            ScrollViewReader { proxy in
                BrowseScrollView {
                    LazyVStack(alignment: .leading, spacing: television ? 28 : 12) {
                        if let note = shelf?.note { Text(language[note]).foregroundStyle(.secondary) }
                        if showAllHome != nil && homeRows != nil && row == nil {
                            Text(language[.savedEmpty])
                        } else if let shelf, page == nil, state.selected == nil {
                            if shelf.count > 0 { songRows(shelf.songs()) }
                        } else if let shelf, page == nil {
                            Text("This download is no longer available in " + shelf.name + ".")
                        } else if state.deviceQuery != nil && matches != nil && page == nil {
                            Text("This download is no longer available.")
                        } else if !saved && failed.contains(block) { retry(block) }
                        else if let page {
                            if page.count == 0 { Text(language[page.note ?? .savedNoMusic]) }
                            else if !songs.isEmpty {
                                if showAllHome != nil, selected?.pin.kind == .radio {
                                    Text(language[.savedRadioInfo]).foregroundStyle(.secondary)
                                }
                                if showAllHome != nil, selected?.pin.kind == .mix {
                                    Text(language[.savedMixInfo]).foregroundStyle(.secondary)
                                }
                                if saved, let store = player.downloads, let artist = selected?.savedArtist {
                                    HStack(spacing: 12) {
                                        ArtistPicture(session: session, name: artist.title, side: 88, link: nil, artist: artist,
                                                      saved: store, cachedAlbum: songs.first?.albumId)
                                            .overlay(alignment: .bottomTrailing) {
                                                StoreDownloadRingOverlay(store: store, pin: artist, tracks: songs, size: television ? 28 : 22)
                                                    .padding(2)
                                            }
                                        CodecBadgePill(tracks: songs, store: store, pin: artist, compact: false)
                                    }
                                }
                                if saved, let store = player.downloads, let selected, selected.pin.hasCoverEditor {
                                    HStack {
                                        CollectionCover(session: session, parts: selected.art.parts, side: 52,
                                                        cacheOnly: store, pin: selected.pin)
                                        PlaylistCoverButton(session: session, pin: selected.pin, tracks: songs, expired: {}, saved: store)
                                        CodecBadgePill(tracks: songs, store: store, pin: selected.pin, compact: false)
                                    }
                                } else if let selected, selected.pin.kind == .album {
                                    CodecBadgePill(tracks: songs, store: player.downloads, pin: selected.pin, compact: false)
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
                                if saved, state.deviceQuery == nil, page.listens.isEmpty,
                                   let pageStyle = block.savedCategoryPage(shelfKey: key, filters: model.filters),
                                   let store = player.downloads {
                                    PhoneSavedPage(session: session, store: store, display: model.library.pages[pageStyle],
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
        }.task(id: revision) { await load(block) }
    }

    private func expandedRows(_ block: LibraryBlock, _ page: LibraryContents, _ key: String?) -> some View {
        ForEach(0..<page.count, id: \.self) { i in
            HStack {
                Button { activate(block, page, i, filter: key) } label: {
                    if page.listens.isEmpty {
                        let pick = page.picks[i]
                        let detail = pick.pin.kind == .track ? pick.pin.detail : language.trackCount(pick.tracks.count)
                        label(pick.pin.title, detail, pick.tracks.first?.albumId,
                              parts: pick.pin.isCollection ? pick.art.parts : [], artist: saved ? pick.savedArtist : nil,
                              playlist: pick.pin.isCollection ? pick.pin : nil,
                              pin: pick.pin, tracks: pick.tracks)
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
        #if os(iOS)
        HStack(spacing: 8) {
            Button { playRows(songs) } label: {
                HStack(spacing: 5) {
                    AppGlyph(name: "play").frame(width: 16, height: 16)
                    Text(language[.play])
                }
            }.listeningPrimary()
            Button { playRows(songs, shuffle: true) } label: {
                HStack(spacing: 5) {
                    AppGlyph(name: "shuffle").frame(width: 16, height: 16)
                    Text(language[.shuffle])
                }.subpagePill()
            }.buttonStyle(.plain)
            Button { chooseTracks(TrackSelection(songs)) } label: {
                HStack(spacing: 5) {
                    AppGlyph(name: "list_checks").frame(width: 16, height: 16)
                    Text(language[.savedSelect])
                }.subpagePill()
            }.buttonStyle(.plain)
            Spacer(minLength: 0)
        }
        #else
        HStack {
            Button(language[.play]) { playRows(songs) }
            Button(language[.shuffle]) { playRows(songs, shuffle: true) }
            Button(language[.savedSelect]) { chooseTracks(TrackSelection(songs)) }
        }
        #endif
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
                        label(song.title, song.artistName, song.albumId, tracks: [song])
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
                #if os(iOS)
                PadAnchoredTrackMenuButton(
                    label: language[.queueMoreFor].replacingOccurrences(of: "{song}", with: song.title),
                    raised: false,
                    track: song,
                    onPhoneTap: { more(song) }
                ) { selected, dismiss in
                    padTrackPopoverMenu(selected, dismiss: dismiss)
                }
                #else
                Button(language[.morePick]) { more(song) }
                #endif
            }
        }
    }

    #if os(iOS)
    @ViewBuilder
    private func padTrackPopoverMenu(_ song: Track, dismiss: @escaping () -> Void) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(song.title).font(.headline).lineLimit(2)
                    if !song.artistName.isEmpty {
                        Text(song.artistName).font(.subheadline).foregroundStyle(uiColors.muted).lineLimit(1)
                    }
                }
                Spacer(minLength: 8)
                CodecBadgePill(tracks: [song], store: player.downloads, compact: false)
            }
            Divider()
            Button {
                player.enqueue([song], placement: .next, session: session)
                dismiss()
            } label: {
                Label("Play next", systemImage: "text.insert").frame(maxWidth: .infinity, minHeight: 40, alignment: .leading)
            }.buttonStyle(.plain)
            Button {
                player.enqueue([song], placement: .upNext, session: session)
                dismiss()
            } label: {
                Label("Add to Up Next", systemImage: "music.note.list").frame(maxWidth: .infinity, minHeight: 40, alignment: .leading)
            }.buttonStyle(.plain)
            Button {
                player.enqueue([song], placement: .end, session: session)
                dismiss()
            } label: {
                Label("Add to queue", systemImage: "text.append").frame(maxWidth: .infinity, minHeight: 40, alignment: .leading)
            }.buttonStyle(.plain)
            if let store = player.downloads {
                DownloadControl(store: store, tracks: [song], single: true, browseAction: true)
            }
            Divider()
            Button {
                dismiss()
                more(song)
            } label: {
                Label("All song actions…", systemImage: "ellipsis.circle").frame(maxWidth: .infinity, minHeight: 40, alignment: .leading)
            }.buttonStyle(.plain)
            Spacer(minLength: 0)
        }
        .padding(18)
        .foregroundStyle(uiColors.text)
        .tint(uiColors.accent)
        .background(uiColors.surface.ignoresSafeArea())
    }
    #endif

    private func label(_ title: String, _ subtitle: String, _ album: String?, parts: [String] = [], tile: String? = nil, artist: Pin? = nil, playlist: Pin? = nil, playedAt: Date? = nil, pin: Pin? = nil, tracks: [Track] = []) -> some View {
        HStack {
            Group {
                if saved, let store = player.downloads, !parts.isEmpty || playlist?.hasCoverEditor == true {
                    CollectionCover(session: session, parts: parts, side: 48, cacheOnly: store, pin: playlist)
                } else if saved, let artist, let store = player.downloads {
                    AlbumThumbnail(session: session, id: album ?? "", artist: artist, cacheOnly: store)
                } else if let album, !album.isEmpty {
                    AlbumThumbnail(session: session, id: album, cacheOnly: saved ? player.downloads : nil)
                } else if !saved, let tile {
                    AlbumThumbnail(session: session, id: "", tile: tile)
                }
            }
            .overlay(alignment: .bottomTrailing) {
                if let store = player.downloads, pin != nil {
                    StoreDownloadRingOverlay(store: store, pin: pin, tracks: tracks, size: television ? 24 : 18)
                        .padding(2)
                }
            }
            VStack(alignment: .leading) {
                Text(title).font(.headline).lineLimit(1)
                Text(subtitle).font(.caption).opacity(0.8).lineLimit(1)
                if let playedAt { ListenTime(instant: playedAt) }
            }.frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            CodecBadgePill(tracks: tracks, store: player.downloads, pin: pin)
        }
    }
}

private struct OfflineHomeSummaryCard: View {
    @Environment(\.listeningColors) private var uiColors
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var store: SavedMusic
    let showAll: () -> Void
    let openDownloads: () -> Void
    let playShuffled: ([Track]) -> Void

    private var downloadedCount: Int {
        store.songs.reduce(0) { $0 + ($1.cached ? 0 : 1) }
    }

    private var cachedCount: Int {
        store.songs.reduce(0) { $0 + ($1.cached ? 1 : 0) }
    }

    private var isManualOffline: Bool {
        player.preferences.offlineOnly
    }

    var body: some View {
        #if os(iOS)
        StoragePanel {
            cardContent
        }
        .overlay(RoundedRectangle(cornerRadius: 13).strokeBorder(uiColors.line.opacity(0.65), lineWidth: 1))
        #else
        VStack(alignment: .leading, spacing: 12) {
            cardContent
        }
        .padding(18)
        .frame(maxWidth: .infinity, alignment: .leading)
        .phoneSurface(uiColors.surface, in: RoundedRectangle(cornerRadius: 16))
        .overlay(RoundedRectangle(cornerRadius: 16).strokeBorder(uiColors.line.opacity(0.65), lineWidth: 1))
        #endif
    }

    @ViewBuilder
    private var cardContent: some View {
        if store.ready && store.songs.isEmpty {
            HStack(spacing: 10) {
                AppGlyph(name: "download")
                    .frame(width: 20, height: 20)
                    .foregroundStyle(uiColors.accent)
                Text("No offline tracks yet")
                    .font(.headline)
                    .foregroundStyle(uiColors.text)
            }
            Text("Download albums, playlists, or turn on playback caching to listen without a connection.")
                .font(.subheadline)
                .foregroundStyle(uiColors.muted)
                .fixedSize(horizontal: false, vertical: true)
            actionGroup {
                if isManualOffline {
                    Button {
                        player.setOfflineOnly(false)
                        showAll()
                    } label: {
                        Label("Go online", systemImage: "wifi")
                    }
                    .listeningPrimary()
                }
                Button(action: openDownloads) {
                    Label(language[.savedOffline], systemImage: "arrow.down.circle")
                }
                .listeningSecondary()
            }
        } else {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                HStack(spacing: 8) {
                    AppGlyph(name: "hard_drive")
                        .frame(width: 18, height: 18)
                        .foregroundStyle(uiColors.accent)
                    Text("Offline Mode")
                        .font(.headline)
                        .foregroundStyle(uiColors.text)
                }
                Spacer(minLength: 8)
                Text(store.ready ? "\(downloadedCount) downloaded · \(cachedCount) cached" : language[.savedChecking])
                    .font(.caption.weight(.medium).monospacedDigit())
                    .foregroundStyle(uiColors.muted)
            }

            if player.guestDJ == .offlineLocal {
                Text("Offline Picks is adding songs to Up Next.")
                    .font(.subheadline)
                    .foregroundStyle(uiColors.accent)
            } else {
                Text("Playing from music saved on this device.")
                    .font(.subheadline)
                    .foregroundStyle(uiColors.muted)
            }

            let allTracks = store.songs.map(\.track)
            actionGroup {
                Button {
                    playShuffled(allTracks)
                } label: {
                    Label("Shuffle offline", systemImage: "shuffle")
                }
                .listeningPrimary()
                .disabled(!store.ready || allTracks.isEmpty)

                Button {
                    player.setGuestDJ(.offlineLocal)
                    if player.current == nil, !allTracks.isEmpty {
                        playShuffled(allTracks)
                    }
                } label: {
                    Label(
                        "Start Offline Picks",
                        systemImage: player.guestDJ == .offlineLocal ? "checkmark.circle.fill" : "hifispeaker"
                    )
                }
                .listeningSecondary()
                .disabled(!store.ready || allTracks.isEmpty)
                .accessibilityAddTraits(player.guestDJ == .offlineLocal ? .isSelected : [])

                if isManualOffline {
                    Button {
                        player.setOfflineOnly(false)
                        showAll()
                    } label: {
                        Label("Go online", systemImage: "wifi")
                    }
                    .listeningSecondary()
                }
            }
        }
    }

    @ViewBuilder
    private func actionGroup<Actions: View>(@ViewBuilder _ actions: () -> Actions) -> some View {
        #if os(iOS)
        ViewThatFits(in: .horizontal) {
            HStack(spacing: 8) {
                actions()
            }
            VStack(alignment: .leading, spacing: 8) {
                actions()
            }
        }
        #else
        HStack(spacing: 12) {
            actions()
        }
        #endif
    }
}
#endif
