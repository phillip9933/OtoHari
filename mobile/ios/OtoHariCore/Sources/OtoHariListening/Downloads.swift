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

private enum OfflineShelf {
    case saved, automatic, cache

    var label: InterfaceLabel {
        switch self {
        case .saved: return .offlineManual
        case .automatic: return .offlineAuto
        case .cache: return .signalCache
        }
    }

    var field: InterfaceLabel {
        switch self {
        case .saved: return .offlineFilterManual
        case .automatic: return .offlineFilterAuto
        case .cache: return .offlineFilterCache
        }
    }

    func summary(_ language: AppLanguage, count: Int) -> String {
        let songs = language[count == 1 ? .offlineOne : .offlineMany].replacingOccurrences(of: "{n}", with: String(count))
        let format: InterfaceLabel
        switch self {
        case .saved: format = .offlineManualCount
        case .automatic: format = .offlineAutoCount
        case .cache: format = .offlineCacheCount
        }
        return language[format].replacingOccurrences(of: "{songs}", with: songs)
    }

    func includes(_ song: SavedTrack) -> Bool {
        if song.automatic { return self == .automatic }
        if song.cached { return self == .cache }
        return self == .saved
    }

    var empty: InterfaceLabel {
        switch self {
        case .saved: return .offlineManualHint
        case .automatic: return .offlineAutoHint
        case .cache: return .offlineCacheHint
        }
    }
}

#if os(iOS)
private struct PhoneOfflineHeader: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var typeSize
    @Binding var shelf: OfflineShelf
    let count: Int
    @Binding var query: String
    @Binding var tools: Bool

    private func choice(_ item: OfflineShelf) -> some View {
        let active = item == shelf
        return Button { shelf = item } label: {
            Text(language[item.label]).font(.footnote.bold()).multilineTextAlignment(.center)
                .foregroundStyle(active ? colors.onAction : colors.text)
                .padding(.horizontal, 6).padding(.vertical, 9).frame(maxWidth: .infinity, minHeight: 54)
                .background(active ? colors.action : colors.phoneRaised, in: RoundedRectangle(cornerRadius: 12))
        }.buttonStyle(.plain).accessibilityAddTraits(active ? .isSelected : [])
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack {
                PhonePageTitle(language[.savedOffline])
                Spacer()
                PageAction(label: language[.offlineTools], icon: "sliders_horizontal") { tools = true }
            }
            let layout = typeSize > .large ? AnyLayout(VStackLayout(spacing: 8)) : AnyLayout(HStackLayout(spacing: 8))
            layout { choice(.saved); choice(.automatic); choice(.cache) }
            Text(shelf.summary(language, count: count)).font(.subheadline).foregroundStyle(.secondary)
            HStack {
                AppGlyph(name: "search").frame(width: 20, height: 20).foregroundStyle(.secondary).accessibilityHidden(true)
                TextField(language[shelf.field], text: $query).submitLabel(.done).autocorrectionDisabled()
                if !query.isEmpty {
                    Button { query = "" } label: { Image(systemName: "xmark").frame(width: 44, height: 44) }
                        .buttonStyle(.plain).accessibilityLabel(Text(language[.offlineFilterClear]))
                }
            }.padding(.horizontal, 12).frame(minHeight: 48)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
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
    @Environment(\.appLanguage) private var language
    #if os(iOS)
    @Environment(\.listeningColors) private var colors
    private enum ToolDestination {
        case search(String)
        case settings(DownloadPolicy)
    }
    @State private var destination: ToolDestination?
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

    #if os(iOS)
    private func finishTools() {
        showMaintenance = false
        guard let next = destination else { return }
        destination = nil
        switch next {
        case .search(let term): searchFiles(term)
        case .settings(let settings): edit(settings)
        }
    }

    private var toolsSheet: some View {
        VStack(spacing: 8) {
            HStack {
                Text(language[.offlineTools]).font(.title2.bold()).accessibilityAddTraits(.isHeader)
                Spacer()
                PageAction(label: language[.close], icon: "x") { tools = false }
            }.padding(.top, 16)
            ScrollView {
                VStack(alignment: .leading, spacing: 8) {
                    toolsPanel
                }.padding(.bottom, 16)
            }
        }
        .padding(.horizontal, 20)
        .foregroundStyle(colors.text, colors.muted)
        .tint(colors.accent)
        .background(colors.surface.ignoresSafeArea())
        .presentationDragIndicator(.visible)
        .presentationDetents([.medium, .large])
    }
    #endif

    @ViewBuilder private var toolsPanel: some View {
        let size = store.songs.reduce(Int64(0)) { $0 + $1.bytes }
        #if os(iOS)
        Text(language[.offlineSpace].replacingOccurrences(of: "{size}", with: ByteCountFormatter.string(fromByteCount: size, countStyle: .file)))
            .font(.subheadline).foregroundStyle(.secondary)
        DownloadTool(language[.offlineSearchAll], icon: "magnifyingglass") {
            destination = .search((typed ?? query).trimmingCharacters(in: .whitespacesAndNewlines))
            tools = false
        }
        if store.busy { TransferStatus(store: store) }
        if let message = store.message { Text(message).font(.caption).foregroundStyle(.secondary) }
        DownloadCollections(store: store, lists: lists, filters: filters, edit: {
            destination = .settings($0)
            tools = false
        }, play: { songs in
            tools = false
            play(songs)
        })
        CacheSummary(store: store)
        if !store.busy && ((!store.songs.isEmpty && !store.offlineOnly) || store.played != nil) {
            Divider()
            DisclosureGroup(isExpanded: $showMaintenance) {
                maintenance
            } label: {
                Label(language[.offlineHistory], systemImage: "clock.arrow.circlepath")
                    .frame(minHeight: 44)
            }
        }
        #else
        Text("\(store.songs.count) saved · \(ByteCountFormatter.string(fromByteCount: size, countStyle: .file))")
            .foregroundStyle(.secondary)
        CacheSummary(store: store)
        DownloadCollections(store: store, lists: lists, filters: filters, edit: edit, play: play)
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
        let empty = language[shelf.empty]
        #else
        let request = Request(query: query, files: store.songs)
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
                #endif
                TransferStatus(store: store)
                UnfinishedDownloads(store: store)
                EditStatus(store: store)
                if let message = store.message { Text(message).font(.caption) }
                #if os(tvOS)
                toolsPanel
                #endif
                if !store.songs.isEmpty {
                    Picker("Show downloads", selection: $filter) {
                        Text(language[.savedAll]).tag(FeedbackField?.none)
                        Text(language[.savedFavorites]).tag(FeedbackField?.some(.favorite))
                        Text(language[.offlineRated]).tag(FeedbackField?.some(.rating))
                    }
                    #if os(iOS)
                    .pickerStyle(.segmented).padding(.vertical, 4)
                    #endif
                }
                if !store.ready || checking { ProgressView() }
                else if songs.isEmpty {
                    Text(request.query.isEmpty && filter == nil ? empty : language[.offlineNoMatch])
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
        .scrollDismissesKeyboard(.interactively)
        .sheet(isPresented: $tools, onDismiss: finishTools) { toolsSheet }
        .onChange(of: request) { _ in selection?.close() }
        .onChange(of: songs) { _ in selection?.close() }
        #endif
    }
}
#endif
