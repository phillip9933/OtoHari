#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

struct GridDownload: View {
    @ObservedObject var store: SavedMusic
    let track: Track
    @State private var open = false

    var body: some View {
        let saved = store.songs.contains { $0.track.id == track.id }
        Button { open = true } label: {
            Label(saved ? "Manage download" : "Download", systemImage: saved ? "checkmark.circle.fill" : "arrow.down.to.line")
                .labelStyle(.iconOnly).frame(minWidth: 36, minHeight: 44)
        }
        .sheet(isPresented: $open) {
            ScrollView {
                VStack(spacing: 20) {
                    Text(track.title).font(.headline)
                    DownloadControl(store: store, tracks: [track], single: true)
                    Button("Close") { open = false }
                }.padding(24)
            }.listeningSecondary()
        }
    }
}

struct DownloadControl: View {
    @ObservedObject var store: SavedMusic
    let tracks: [Track]
    var single = false
    var browseAction = false
    @State private var confirm = false

    var body: some View {
        let ids = Set(tracks.map(\.id))
        let remaining = ids.subtracting(store.songs.map { $0.track.id }).count
        let cached = store.songs.filter { $0.cached && ids.contains($0.track.id) }.count
        if !store.ready { ProgressView() }
        else if store.busy { TransferStatus(store: store) }
        else if single, let song = store.songs.first(where: { $0.track.id == tracks.first?.id }) {
            if song.cached { Text("Playback cache").foregroundStyle(.secondary) }
            if song.automatic || song.cached {
                Button("Keep manually") { store.keep(song) }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
            }
            Button("Remove download", role: .destructive) { confirm = true }
                #if os(iOS)
                .listeningSecondary()
                #endif
                .modalDialog("Remove downloaded copy?", isPresented: $confirm) {
                    Button("Remove", role: .destructive) { store.remove(song) }
                } message: { Text("It will stay excluded from automatic downloads until you save it again.") }
        } else if cached > 0 && remaining == 0 {
            let title = cached == 1 ? "Keep cached song" : "Keep \(cached) cached songs"
            Button { store.save(tracks) } label: {
                if browseAction { Label(title, systemImage: "arrow.down.circle") }
                else { Text(title) }
            }
            #if os(iOS)
            .listeningSecondary()
            #endif
        } else if remaining > 0 && store.offlineOnly {
            Text("Not downloaded").foregroundStyle(.secondary)
        } else if remaining > 0 {
            if browseAction {
                Button { store.save(tracks) } label: {
                    HStack(spacing: 12) {
                        AppGlyph(name: "download").frame(width: 18, height: 18)
                        Text("Save offline")
                    }.frame(maxWidth: .infinity, minHeight: 46, alignment: .leading).contentShape(Rectangle())
                }.buttonStyle(.plain)
            } else {
                Button { store.save(tracks) } label: {
                    #if os(iOS)
                    HStack(spacing: 8) {
                        AppGlyph(name: "download").frame(width: 16, height: 16)
                        Text(single ? "Download" : "Download \(remaining) shown")
                    }
                    #else
                    Text(single ? "Download" : "Download \(remaining) shown")
                    #endif
                }
                #if os(iOS)
                .listeningSecondary()
                #endif
            }
        } else { Text("Available offline").foregroundStyle(.secondary) }
        if store.current == nil, let message = store.message { Text(message).font(.caption) }
    }
}

struct OfflineSmartButton: View {
    @ObservedObject var store: SavedMusic
    let list: DeviceList
    let play: ([Track]) -> Void
    @State private var tracks = [Track]()
    var body: some View {
        let files = FileSnapshot(songs: store.songs, played: [], index: store.index, generation: store.feedback.generation,
                                 sections: [], lists: [list], matchRevision: store.matchRevision)
        VStack {
            if !tracks.isEmpty {
                Button("Play downloaded (\(tracks.count))") { play(tracks) }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
            }
        }.task(id: files) {
            tracks = []
            let next = await resolve(files, store.feedback, list, await store.matches(list))
            if !Task.isCancelled { tracks = next }
        }
    }

    private nonisolated func resolve(_ files: FileSnapshot, _ marks: FeedbackLedger, _ list: DeviceList,
                                     _ cached: [String]) async -> [Track] {
        guard !Task.isCancelled else { return [] }
        return DownloadedLibrary(files.songs.map(\.track), index: files.index, feedback: marks)
            .deviceSongs(list, cached: cached)
    }
}

struct TransferStatus: View {
    @ObservedObject var store: SavedMusic
    var body: some View {
        if let current = store.current {
            HStack {
                VStack(alignment: .leading) {
                    Text("Saving · \(store.remaining) left").foregroundStyle(.tint)
                    Text(current.title).lineLimit(1)
                    if store.progress < 0 { ProgressView() }
                    else { ProgressView(value: store.progress) }
                }
                Button(store.manual ? "Pause" : "Cancel") { store.cancel() }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
            }.font(.caption)
        } else if store.busy {
            HStack {
                Text("Updating downloads…").foregroundStyle(.tint)
                Button("Cancel") { store.cancel() }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
            }
        }
    }
}

private struct UnfinishedDownloads: View {
    @ObservedObject var store: SavedMusic
    @State private var confirm = false

    var body: some View {
        if store.ready && !store.busy && (store.recoveryError || !store.unfinished.isEmpty) {
            if store.recoveryError { Text("Couldn’t read the unfinished download list.") }
            else {
                Text("Unfinished downloads · \(store.unfinished.count)").foregroundStyle(.tint)
                if store.retryable.isEmpty {
                    Text(store.unfinished.first?.title ?? "").lineLimit(1).foregroundStyle(.secondary)
                } else {
                    Text("Couldn’t download").font(.subheadline.weight(.semibold))
                    ForEach(store.retryable) { song in
                        Text([song.title, song.artistName].filter { !$0.isEmpty }.joined(separator: " · "))
                            .lineLimit(2).foregroundStyle(.secondary)
                    }
                }
            }
            VStack(spacing: 8) {
                if !store.offlineOnly && !store.recoveryError {
                    if !store.retryable.isEmpty {
                        Button("Retry failed") { store.save(store.retryable) }.listeningPrimary()
                    }
                    if store.retryable.count < store.unfinished.count {
                        Button(store.retryable.isEmpty ? "Resume" : "Resume all") { store.save(store.unfinished) }
                            .listeningSecondary()
                    }
                }
                Button("Clear unfinished", role: .destructive) { confirm = true }
                    .modalDialog("Clear unfinished downloads?", isPresented: $confirm) {
                        Button("Clear", role: .destructive) { store.discardUnfinished() }
                    } message: { Text("Songs already saved will stay on this phone.") }
            }
        }
    }
}

private struct EarlierDownloadImport: View {
    @ObservedObject var store: SavedMusic
    var body: some View {
        if store.ready && !store.busy && !store.offlineOnly && store.hasEarlierDownloads {
            #if os(iOS)
            DownloadTool("Check for earlier downloads", icon: "arrow.down.circle") { store.checkEarlier() }
                .sheet(isPresented: Binding(
                    get: { store.earlierReview != nil }, set: { if !$0 { store.cancelReview() } }
                )) {
                    if let plan = store.earlierReview {
                        PhoneImportReview(plan: plan, cancel: store.cancelReview) { include in
                            store.checkEarlier(plan, includePending: include)
                        }
                    }
                }
            #else
            Button("Check for earlier downloads") { store.checkEarlier() }
                .alert("Import earlier downloads?", isPresented: Binding(
                    get: { store.earlierReview != nil }, set: { if !$0 { store.cancelReview() } }
                ), presenting: store.earlierReview) { plan in
                    if plan.pending > 0 {
                        Button(plan.count > 0 ? "Import all" : "Add to paused") { store.checkEarlier(plan, includePending: true) }
                    }
                    if plan.count > 0 { Button(plan.pending > 0 ? "Files only" : "Import") { store.checkEarlier(plan) } }
                    Button("Cancel", role: .cancel) { store.cancelReview() }
                } message: { plan in
                    let size = ByteCountFormatter.string(fromByteCount: plan.bytes, countStyle: .file)
                    let automatic = plan.automatic > 0 ? "\n\(plan.automatic) automatic downloads will become manual saves." : ""
                    let skipped = plan.skipped > 0 ? "\nUnreadable files skipped · \(plan.skipped)" : ""
                    let copy = plan.count == 0 ? "" : "Copy \(plan.count) songs (\(size)) plus available artwork, lyrics and waveforms. Original files stay in place."
                    let pending = plan.pending > 0 ? "\nUnfinished songs · \(plan.pending). Add them to Downloads to resume later." : ""
                    let unavailable = plan.queueUnavailable ? "\nCouldn’t read the earlier queue." : ""
                    Text(copy + pending + unavailable + automatic + skipped)
                }
            #endif
        }
    }
}

#if os(iOS)
private struct PhoneImportReview: View {
    let plan: EarlierDownloads
    let cancel: () -> Void
    let submit: (Bool) -> Void
    @State private var include = false
    @Environment(\.listeningColors) private var colors
    @Environment(\.appLanguage) private var language
    @Environment(\.dynamicTypeSize) private var textSize

    var body: some View {
        let pausedOnly = plan.count == 0
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text("Import earlier downloads?").font(.title2.bold()).accessibilityAddTraits(.isHeader)
                if !pausedOnly {
                    let size = ByteCountFormatter.string(fromByteCount: plan.bytes, countStyle: .file)
                    Text((plan.count == 1 ? "1 song" : "\(plan.count) songs") + " · " + size).font(.headline)
                    Text("Copy songs with available artwork, lyrics and waveforms. Original files stay in place.").foregroundStyle(colors.muted)
                    if plan.automatic > 0 {
                        Text(plan.automatic == 1 ? "1 automatic download will become a manual save." :
                             "\(plan.automatic) automatic downloads will become manual saves.").foregroundStyle(colors.muted)
                    }
                }
                if plan.pending > 0 {
                    let jobs = plan.pending == 1 ? "1 unfinished song" : "\(plan.pending) unfinished songs"
                    if pausedOnly {
                        Text(jobs).font(.headline)
                    } else {
                        Divider()
                        Toggle("Include " + jobs, isOn: $include).toggleStyle(DraftCheckStyle())
                    }
                    Text("These stay paused until you choose Resume in Downloads.").foregroundStyle(colors.muted)
                }
                if plan.queueUnavailable { Text("Couldn’t read earlier unfinished downloads.") }
                if plan.skipped > 0 { Text("Unreadable files skipped · \(plan.skipped)") }
                Divider()
                let layout = textSize.isAccessibilitySize ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
                layout {
                    Button(language[.cancel], role: .cancel, action: cancel).frame(minHeight: 44)
                    Button(pausedOnly ? "Add to paused" : "Import") { submit(pausedOnly || include) }.listeningPrimary()
                }.frame(maxWidth: .infinity, alignment: .trailing)
            }.padding(20).frame(maxWidth: 500, alignment: .leading)
        }
        .foregroundStyle(colors.text)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(colors.surface.ignoresSafeArea())
        .presentationDetents(textSize.isAccessibilitySize ? [.large] : [.medium, .large])
        .presentationDragIndicator(.visible)
        .onChange(of: plan) { _ in include = false }
    }
}
#endif

private struct CacheSummary: View {
    @ObservedObject var store: SavedMusic
    @State private var confirm = false

    var body: some View {
        let cached = store.songs.filter(\.cached)
        if !cached.isEmpty {
            let size = ByteCountFormatter.string(fromByteCount: cached.reduce(Int64(0)) { $0 + $1.bytes }, countStyle: .file)
            Text("Playback cache · \(cached.count) songs · \(size)").foregroundStyle(.secondary)
            Button("Clear playback cache", role: .destructive) { confirm = true }
                .disabled(store.busy)
                .modalDialog("Clear cached songs?", isPresented: $confirm) {
                    Button("Clear playback cache", role: .destructive) { store.clearPlaybackCache() }
                    Button("Cancel", role: .cancel) {}
                } message: { Text("Manual and automatic downloads will stay on this phone, along with songs in use or waiting to sync edits.") }
        }
    }
}

private enum OfflineShelf: String, CaseIterable {
    case saved = "Saved downloads"
    case automatic = "Automatic downloads"
    case cache = "Playback cache"

    func summary(_ count: Int) -> String {
        let songs = count == 1 ? "1 song" : "\(count) songs"
        switch self {
        case .saved: return "\(songs) saved by you"
        case .automatic: return "\(songs) saved from your collections"
        case .cache: return "\(songs) kept temporarily after playback"
        }
    }

    func includes(_ song: SavedTrack) -> Bool {
        if song.automatic { return self == .automatic }
        if song.cached { return self == .cache }
        return self == .saved
    }

    var empty: String {
        switch self {
        case .saved: return "Choose Save offline on a library song or selection to keep it here."
        case .automatic: return "Choose a collection in Download tools to keep songs here automatically."
        case .cache: return "Enable playback caching to keep completed streams here."
        }
    }
}

#if os(iOS)
private struct PhoneOfflineHeader: View {
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize
    @Binding var shelf: OfflineShelf
    let count: Int
    @Binding var query: String
    @Binding var tools: Bool

    private func choice(_ item: OfflineShelf) -> some View {
        let active = item == shelf
        return Button { shelf = item } label: {
            Text(item.rawValue).font(.footnote.bold()).multilineTextAlignment(.center)
                .foregroundStyle(active ? colors.onAction : colors.text)
                .padding(.horizontal, 6).padding(.vertical, 9).frame(maxWidth: .infinity, minHeight: 54)
                .background(active ? colors.action : colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
        }.buttonStyle(.plain).accessibilityAddTraits(active ? .isSelected : [])
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                Text("Offline music").font(.largeTitle.bold()).foregroundStyle(colors.heading)
                Spacer()
                PageAction(label: "Download tools", icon: "sliders_horizontal") { tools.toggle() }
            }
            let layout = typeSize > .large ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
            layout { choice(.saved); choice(.automatic); choice(.cache) }
            Text(shelf.summary(count)).font(.subheadline).foregroundStyle(.secondary)
            HStack {
                AppGlyph(name: "search").frame(width: 20, height: 20).foregroundStyle(.secondary).accessibilityHidden(true)
                TextField("Filter offline songs", text: $query).submitLabel(.done).autocorrectionDisabled()
                if !query.isEmpty {
                    Button { query = "" } label: { Image(systemName: "xmark").frame(width: 44, height: 44) }
                        .buttonStyle(.plain).accessibilityLabel("Clear filter")
                }
            }.padding(.horizontal, 12).frame(minHeight: 48)
        }
    }
}
#endif

struct DownloadTool: View {
    let title: String
    let icon: String
    let action: () -> Void

    init(_ title: String, icon: String, action: @escaping () -> Void) {
        self.title = title
        self.icon = icon
        self.action = action
    }

    var body: some View {
        #if os(iOS)
        Button(action: action) {
            Label(title, systemImage: icon).multilineTextAlignment(.leading)
                .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).contentShape(Rectangle())
        }.buttonStyle(.plain)
        #else
        Button(title, action: action)
        #endif
    }
}

struct DownloadList<Rows: View>: View {
    #if os(iOS)
    @Environment(\.musicSelection) private var selection
    #endif
    @ObservedObject var store: SavedMusic
    let query: String
    let searchFiles: (String) -> Void
    @State private var shelf: OfflineShelf = .saved
    @State private var typed: String?
    @State private var tools = false
    #if os(iOS)
    @State private var showMaintenance = false
    @State private var clearOrder = false
    #endif
    let lists: [DeviceList]
    let filters: [FilteredSection]
    let edit: (DownloadPolicy) -> Void
    let play: ([Track]) -> Void
    @State private var filter: FeedbackField?
    @ViewBuilder let rows: ([Track]) -> Rows

    @ViewBuilder private var toolsPanel: some View {
        let size = store.songs.reduce(Int64(0)) { $0 + $1.bytes }
        Text("\(store.songs.count) saved · \(ByteCountFormatter.string(fromByteCount: size, countStyle: .file))")
            .foregroundStyle(.secondary)
        #if os(iOS)
        DownloadTool("Search downloads", icon: "magnifyingglass") { searchFiles((typed ?? query).trimmingCharacters(in: .whitespacesAndNewlines)) }
        #endif
        CacheSummary(store: store)
        DownloadCollections(store: store, lists: lists, filters: filters, edit: edit, play: play)
        #if os(iOS)
        if !store.busy && ((!store.songs.isEmpty && !store.offlineOnly) || store.played != nil) {
            Divider()
            DisclosureGroup(isExpanded: $showMaintenance) {
                maintenance
            } label: {
                Label("Song details and play history", systemImage: "clock.arrow.circlepath")
                    .frame(minHeight: 44)
            }
        }
        #else
        maintenance
        #endif
    }

    @ViewBuilder private var maintenance: some View {
        if !store.songs.isEmpty && !store.busy && !store.offlineOnly {
            DownloadTool("Refresh favorites and ratings", icon: "heart") { store.refreshMarks() }
            DownloadTool("Refresh song details", icon: "info.circle") { store.refreshDetails() }
            Text("Update library details without downloading audio again.").font(.caption).foregroundStyle(.secondary)
            DownloadTool(store.played == nil ? "Save recent plays" : "Refresh recent plays", icon: "clock") { store.refreshPlayed() }
            Text("Save up to 100 downloads in DN play order. Refresh here to include newer plays.")
                .font(.caption).foregroundStyle(.secondary)
        }
        if !store.busy && store.played != nil {
            #if os(iOS)
            DownloadTool("Clear saved play order", icon: "trash") { clearOrder = true }
                .alert("Clear saved play order?", isPresented: $clearOrder) {
                    Button("Clear", role: .destructive) { store.clearPlayed() }
                    Button("Cancel", role: .cancel) {}
                } message: {
                    Text("Only the order on this device will be cleared. Downloads and DN listening history will stay intact.")
                }
            #else
            Button("Clear saved play order") { store.clearPlayed() }
            #endif
        }
    }

    private struct Request: Equatable {
        let query: String
        let files: [SavedTrack]
    }
    @State private var loaded: Request?
    @State private var matches: [Track] = []

    var body: some View {
        #if os(iOS)
        let request = Request(query: (typed ?? query).trimmingCharacters(in: .whitespacesAndNewlines),
                              files: store.songs.filter(shelf.includes))
        let showTools = tools
        let empty = shelf.empty
        #else
        let request = Request(query: query, files: store.songs)
        let showTools = true
        let empty = "Use More on a song to save it here."
        #endif
        let checking = !request.query.isEmpty && request != loaded
        let found = request.query.isEmpty ? request.files.map(\.track) : (checking ? [] : matches)
        let songs = found.filter { song in
            guard let filter else { return true }
            return (store.feedback[song.id, filter]?.value ?? 0) > 0
        }
        ScrollView {
            LazyVStack(spacing: 14) {
                #if os(iOS)
                PhoneOfflineHeader(shelf: $shelf, count: request.files.count, query: Binding(get: { typed ?? query }, set: { typed = $0 }), tools: $tools)
                    .onChange(of: tools) { open in if !open { showMaintenance = false } }
                #endif
                TransferStatus(store: store)
                UnfinishedDownloads(store: store)
                EarlierDownloadImport(store: store)
                EditStatus(store: store)
                if let message = store.message { Text(message).font(.caption) }
                if showTools {
                    #if os(iOS)
                    StoragePanel { toolsPanel }
                    #else
                    toolsPanel
                    #endif
                }
                if !store.songs.isEmpty {
                    Picker("Show downloads", selection: $filter) {
                        Text("All").tag(FeedbackField?.none)
                        Text("Favorites").tag(FeedbackField?.some(.favorite))
                        Text("Rated").tag(FeedbackField?.some(.rating))
                    }
                    #if os(iOS)
                    .pickerStyle(.segmented).padding(.vertical, 4)
                    #endif
                }
                if !store.ready || checking { ProgressView() }
                else if songs.isEmpty {
                    Text(request.query.isEmpty && filter == nil ? empty : "No matching songs.")
                        .frame(maxWidth: .infinity, alignment: .leading).foregroundStyle(.secondary)
                } else { rows(songs) }
            }.padding(4)
        }.task(id: request) {
            loaded = nil
            matches = []
            guard !request.query.isEmpty else { return }
            do {
                try await Task.sleep(nanoseconds: 100_000_000)
                let results = try await DownloadSearch.savedSongs(request.files.map(\.track), query: request.query)
                try Task.checkCancellation()
                matches = results
                loaded = request
            } catch { /* A new query or inventory cancels the previous search. */ }
        }
        #if os(iOS)
        .onChange(of: request) { _ in selection?.close() }
        .onChange(of: songs) { _ in selection?.close() }
        #endif
    }
}
#endif
