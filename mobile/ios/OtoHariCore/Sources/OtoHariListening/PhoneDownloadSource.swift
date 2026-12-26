import OtoHariCore
#if os(iOS)
import SwiftUI
import OtoHariPlayback
#endif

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

// Infer the mode once. Removing a row from an existing Multiple draft must
// leave the picker open, even when only one collection (or none) remains.
struct DownloadSourceDraft {
    private(set) var mode: DownloadSourceChoice
    private var savedMultiple: [DownloadCollection]?

    init(_ sources: [DownloadCollection]) {
        mode = DownloadSourceChoice(sources)
    }

    func accepts(_ sources: [DownloadCollection]) -> Bool {
        mode == .multiple ? !sources.isEmpty : DownloadSourceChoice(sources) == mode
    }

    mutating func choose(_ value: DownloadSourceChoice, from sources: [DownloadCollection]) -> [DownloadCollection] {
        guard value != mode else { return sources }
        if mode == .multiple { savedMultiple = sources }
        mode = value
        switch value {
        case .off: return []
        case .recent: return [.recent]
        case .favorites: return [.favorites]
        case .playlist: return sources // Keep the previous draft until a playlist is actually chosen.
        case .multiple: return savedMultiple ?? sources
        }
    }
}

#if os(iOS)
struct PhoneDownloadSource: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var store: SavedMusic
    @Binding var selection: DownloadSourceDraft
    @Binding var sources: [DownloadCollection]
    @State private var playlists: [DownloadCollection] = []
    @State private var failed = false
    @State private var loading = false
    @State private var attempt = 0

    private var online: Bool { store.online && !store.offlineOnly }
    private var selected: String {
        DownloadSourceChoice(sources) == .playlist ? (sources.first?.id ?? "") : ""
    }

    private var options: [DownloadCollection] {
        var seen = Set<String>()
        let stored = (store.index?.policy.sources ?? []) + sources
        return (playlists + stored).filter { $0.kind == .playlist && seen.insert($0.id).inserted }
    }

    var body: some View {
        Text("Download source")
        PhoneSettingsChoice(label: "Download source", options: DownloadSourceChoice.allCases,
                            selection: Binding(get: { selection.mode }, set: { value in
                                sources = selection.choose(value, from: sources)
                            }), name: { $0.rawValue })
        if selection.mode == .playlist {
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
