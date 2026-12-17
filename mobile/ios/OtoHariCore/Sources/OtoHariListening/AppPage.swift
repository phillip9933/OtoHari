#if os(iOS)
import SwiftUI
import OtoHariCore

enum AppPage: String, Identifiable, CaseIterable {
    case statistics = "Library statistics"
    case diagnostics = "Troubleshooting"
    case about = "About"
    case web = "Open in DN web app"

    var id: String { rawValue }
    var icon: String {
        switch self {
        case .statistics: return "chart_no_axes_combined"
        case .diagnostics: return "list_checks"
        case .about: return "info"
        case .web: return "external_link"
        }
    }
    var keywords: String {
        switch self {
        case .statistics: return "totals tracks artists albums storage formats lossless favorites plays stats 統計"
        case .diagnostics: return "device diagnostic report save share connection cache activity 診断"
        case .about: return "OtoHari DN version build connected server migration"
        case .web: return "browser profile linked accounts services libraries"
        }
    }
}

struct AppPageSheet: View {
    let page: AppPage
    let session: DroppedNeedle.LibrarySession
    let offline: Bool
    let admin: Bool
    @Environment(\.dismiss) private var dismiss
    @State private var retry = 0
    @State private var version: String?

    var body: some View {
        NavigationStack {
            List {
                if page == .about {
                    Section {
                        Text("OtoHari is an unofficial music player for DroppedNeedle.")
                        let info = Bundle.main.infoDictionary
                        let app = info?["CFBundleShortVersionString"] as? String ?? "Unknown"
                        let build = info?["CFBundleVersion"] as? String ?? "Unknown"
                        LabeledContent("OtoHari version", value: "\(app) (\(build))")
                        if EarlierSignIn.canReadEarlierWebStorage {
                            Text("WebKit is used only to import local data from OtoHari 1.8.")
                                .font(.footnote).foregroundStyle(.secondary)
                        }
                        LabeledContent("Connected server", value: session.connectedAddress)
                        LabeledContent("DN version", value: offline ? "Offline" : version ?? "Checking…")
                        if version == "Unavailable" && !offline { Button("Retry") { retry += 1 } }
                    }
                } else if offline {
                    Text("Go online to connect to DN.")
                } else if page == .statistics {
                    LibraryTotals(session: session)
                } else {
                    WebTools(groups: session.webToolGroups(admin: admin))
                }
            }
            .navigationTitle(page.rawValue)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Close") { dismiss() } } }
            .task(id: retry) {
                guard page == .about, !offline else { return }
                version = nil
                do { version = try await session.serverVersion() }
                catch { if !Task.isCancelled { version = "Unavailable" } }
            }
        }
    }
}

private struct WebTools: View {
    let groups: [WebToolGroup]
    @State private var query = ""
    @State private var expanded: Set<String> = ["Your account"]
    @State private var collapsed = Set<String>()

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    private func matches(_ title: String, _ label: String) -> Bool {
        term.isEmpty || (title + " " + label).localizedCaseInsensitiveContains(term)
    }

    var body: some View {
        Section("Your browser may ask you to sign in.") {
            TextField("Find a web tool", text: $query).autocorrectionDisabled()
                .textInputAutocapitalization(.never)
                .onChange(of: query) { _ in collapsed.removeAll() }
            ForEach(groups) { group in
                let links = group.links.filter { matches(group.title, $0.0) }
                if !links.isEmpty {
                    DisclosureGroup(group.title, isExpanded: expansion(group.title)) {
                        ForEach(links, id: \.0) { label, url in WebDetail(url: url, label: label) }
                    }
                }
            }
            if !groups.contains(where: { group in group.links.contains { matches(group.title, $0.0) } }) {
                Text("No matching tools.").foregroundStyle(.secondary)
            }
        }
    }

    private func expansion(_ title: String) -> Binding<Bool> {
        Binding(get: { term.isEmpty ? expanded.contains(title) : !collapsed.contains(title) },
                set: { open in
                    if term.isEmpty {
                        if open { expanded.insert(title) } else { expanded.remove(title) }
                    } else if open { collapsed.remove(title) } else { collapsed.insert(title) }
                })
    }
}

private struct LibraryTotals: View {
    let session: DroppedNeedle.LibrarySession
    @State private var retry = 0
    @State private var totals: LibraryStatistics?
    @State private var failed = false

    var body: some View {
        if let row = totals {
            Section("Music library") {
                LabeledContent("Artists", value: row.totalArtists.formatted())
                LabeledContent("Albums", value: row.totalAlbums.formatted())
                LabeledContent("Playable tracks", value: row.totalTracks.formatted())
                if let count = row.losslessTracks { LabeledContent("Lossless tracks", value: count.formatted()) }
                LabeledContent("Audio files", value: ByteCountFormatter.string(fromByteCount: row.totalSizeBytes, countStyle: .binary))
            }
            Section("Your activity") {
                if let count = row.yourPlays { LabeledContent("Plays", value: count.formatted()) }
                LabeledContent("Favorite artists", value: row.favoriteArtists.formatted())
                LabeledContent("Favorite albums", value: row.favoriteAlbums.formatted())
                LabeledContent("Favorite tracks", value: row.favoriteTracks.formatted())
            }
            if !row.formatBreakdown.isEmpty {
                Section("Tracks by format") {
                    let formats = row.formatBreakdown.sorted {
                        $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value
                    }
                    ForEach(formats, id: \.key) { entry in
                        LabeledContent(entry.key.isEmpty ? "Unknown" : entry.key, value: entry.value.formatted())
                    }
                }
            }
        } else if failed {
            Text("Couldn’t load library statistics from DN.")
            Button("Retry") { failed = false; retry += 1 }
        } else {
            ProgressView("Checking library…").task(id: retry) {
                do { totals = try await session.libraryStatistics() }
                catch { if !Task.isCancelled { failed = true } }
            }
        }
    }
}
#endif
