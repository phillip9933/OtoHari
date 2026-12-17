#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

enum DownloadSourceChoice: String, CaseIterable {
    case off = "Off", recent = "Recently added songs", favorites = "Favorite songs"
    case playlist = "DN playlist", multiple = "Multiple collections"

    init(_ sources: [DownloadCollection]) {
        guard let first = sources.first else { self = .off; return }
        guard sources.count == 1 else { self = .multiple; return }
        switch first.kind {
        case .recent: self = .recent
        case .favorites: self = .favorites
        case .playlist: self = .playlist
        default: self = .multiple
        }
    }
}

struct PhoneDownloadSource: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var store: SavedMusic
    @Binding var choice: DownloadSourceChoice?
    @Binding var sources: [DownloadCollection]
    @State private var playlists: [DownloadCollection] = []
    @State private var savedMultiple: [DownloadCollection]?
    @State private var failed = false
    @State private var loading = false
    @State private var attempt = 0

    private var mode: DownloadSourceChoice { choice ?? DownloadSourceChoice(sources) }
    private var online: Bool { store.online && !store.offlineOnly }
    private var selected: String {
        DownloadSourceChoice(sources) == .playlist ? (sources.first?.id ?? "") : ""
    }

    private func choose(_ value: DownloadSourceChoice) {
        guard value != mode else { return }
        if mode == .multiple { savedMultiple = sources }
        choice = value
        switch value {
        case .off: sources = []
        case .recent: sources = [.recent]
        case .favorites: sources = [.favorites]
        case .playlist: break // Keep the previous draft until a playlist is actually chosen.
        case .multiple: sources = savedMultiple ?? sources
        }
    }

    private var options: [DownloadCollection] {
        var seen = Set<String>()
        let stored = (store.index?.policy.sources ?? []) + sources
        return (playlists + stored).filter { $0.kind == .playlist && seen.insert($0.id).inserted }
    }

    var body: some View {
        Text("Download source")
        PhoneSettingsChoice(label: "Download source", options: DownloadSourceChoice.allCases,
                            selection: Binding(get: { mode }, set: choose), name: { $0.rawValue })
        if mode == .playlist {
            Text("DN playlist")
            let available = options
            let ids = available.map(\.id)
            PhoneSettingsChoice(label: "DN playlist", options: (selected.isEmpty ? [""] : []) + ids,
                                selection: Binding(get: { selected }, set: { id in
                if let source = available.first(where: { $0.id == id }) { sources = [source] }
            }), name: { id in available.first { $0.id == id }?.name ?? "Choose a playlist" })
            .disabled(ids.isEmpty)
            if loading { ProgressView("Loading playlists…") }
            else if failed { Button("Retry playlists") { attempt += 1 } }
            else if ids.isEmpty { Text(online ? "No DN playlists available." : "Connect to DN to choose a playlist.") }
            Color.clear.frame(height: 0).task(id: online ? attempt : nil) {
                guard online else { return }
                failed = false
                loading = true
                defer { loading = false }
                do {
                    let items = try await session.playlists()
                    try Task.checkCancellation()
                    playlists = items.compactMap { DownloadCollection($0) }
                        .sorted { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
                } catch { if !Task.isCancelled { failed = true } }
            }
        }
    }
}
#endif
