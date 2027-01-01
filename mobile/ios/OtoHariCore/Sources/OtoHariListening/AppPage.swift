#if os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

enum AppPage: String, Identifiable, CaseIterable {
    case statistics = "Library statistics"
    case shortcuts = "Siri & Shortcuts"
    case diagnostics = "Troubleshooting"
    case about = "About"
    case web = "Open in DN web app"

    var id: String { rawValue }
    func label(_ language: AppLanguage) -> String {
        switch self {
        case .statistics: return language[.appStats]
        case .shortcuts: return rawValue
        case .diagnostics: return language[.appTrouble]
        case .about: return language[.appAbout]
        case .web: return language[.appWeb]
        }
    }
    var icon: String {
        switch self {
        case .statistics: return "chart_no_axes_combined"
        case .shortcuts: return "audio_lines"
        case .diagnostics: return "list_checks"
        case .about: return "info"
        case .web: return "external_link"
        }
    }
    var keywords: String {
        switch self {
        case .statistics: return "totals tracks artists albums storage formats lossless favorites plays stats 統計"
        case .shortcuts: return "automations voice actions music EQ equalizer preset play pause skip sleep timer radio favorite rating"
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
    @State private var versionFailed = false
    @Environment(\.appLanguage) private var language
    @State private var notes: String?
    @State private var showNotes = false

    var body: some View {
        NavigationStack {
            List {
                if page == .about {
                    Section {
                        Text(language[.connectInfo])
                        let info = Bundle.main.infoDictionary
                        let app = info?["CFBundleShortVersionString"] as? String ?? language[.appUnknown]
                        let build = info?["CFBundleVersion"] as? String ?? language[.appUnknown]
                        LabeledContent(language[.appVersion], value: "\(app) (\(build))")
                        DisclosureGroup(language[.whatsNew], isExpanded: $showNotes) {
                            Text(InstalledNotes.version).font(.headline)
                            Text(verbatim: notes ?? language[.betaNotes]).textSelection(.enabled)
                        }.task(id: showNotes) {
                            guard showNotes else { return }
                            let result = await InstalledNotes.load(online: !offline)
                            if !Task.isCancelled { notes = result }
                        }
                        LabeledContent(language[.appServer], value: session.connectedAddress)
                        LabeledContent(language[.appDNVersion], value: offline ? language[.appOffline] : (versionFailed ? language[.appUnavailable] : (version ?? language[.appChecking])))
                        if versionFailed && !offline { Button(language[.retry]) { retry += 1 } }
                    }
                } else if page == .shortcuts {
                    SiriShortcutHelp()
                } else if offline {
                    Text(language[.appOnline])
                } else if page == .statistics {
                    LibraryTotals(session: session)
                } else {
                    WebTools(groups: session.webToolGroups(admin: admin))
                }
            }
            .navigationTitle(page.label(language))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button(language[.close]) { dismiss() } } }
            .task(id: retry) {
                guard page == .about, !offline else { return }
                version = nil
                versionFailed = false
                do {
                    let value = try await session.serverVersion()
                    if !Task.isCancelled { version = value }
                } catch { if !Task.isCancelled { versionFailed = true } }
            }
        }
    }
}

private struct SiriShortcutHelp: View {
    @Environment(\.listeningColors) private var colors

    var body: some View {
        Section {
            Text("In Shortcuts, search for OtoHari when adding an action to a shortcut or personal automation.")
            VStack(alignment: .leading, spacing: 8) {
                Label("Set Music EQ", systemImage: "slider.horizontal.3")
                    .font(.headline).foregroundStyle(colors.accent)
                Text("Try saying “Set OtoHari music EQ to Jazz.”")
                Text("Off removes the music preset for this listener. Your output EQ, saved curves and ReplayGain stay as they are.")
                    .font(.subheadline).foregroundStyle(colors.muted)
            }
            DisclosureGroup("Music presets") {
                ForEach(OtoHariIntentCommand.musicPresets, id: \.self) { preset in Text(preset) }
            }
        }
        .foregroundStyle(colors.text)
        .listRowBackground(colors.surface)
        Section("Other actions") {
            Label("Play or Pause OtoHari", systemImage: "playpause")
            Label("Next Track in OtoHari", systemImage: "forward.end")
            Label("Previous Track in OtoHari", systemImage: "backward.end")
            Label("Play Music in OtoHari", systemImage: "music.note")
            Label("Start Radio or Queue Mix", systemImage: "antenna.radiowaves.left.and.right")
            Label("Favorite Current Track", systemImage: "heart")
            Label("Rate Current Track", systemImage: "star")
            Label("Set OtoHari Sleep Timer", systemImage: "moon")
        }
        .foregroundStyle(colors.text)
        .listRowBackground(colors.surface)
    }
}

private struct WebTools: View {
    @Environment(\.appLanguage) private var language
    let groups: [WebToolGroup]
    @State private var query = ""
    @State private var expanded: Set<String> = ["Your account"]
    @State private var collapsed = Set<String>()

    private var term: String { query.trimmingCharacters(in: .whitespacesAndNewlines) }
    private func matches(_ title: String, _ label: String) -> Bool {
        term.isEmpty || (title + " " + label).localizedCaseInsensitiveContains(term)
    }

    var body: some View {
        Section(language[.appWebSign]) {
            TextField(language[.appWebFind], text: $query).autocorrectionDisabled()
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
                Text(language[.appWebEmpty]).foregroundStyle(.secondary)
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
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    @State private var retry = 0
    @State private var totals: LibraryStatistics?
    @State private var failed = false

    var body: some View {
        if let row = totals {
            Section(language[.appLibrary]) {
                LabeledContent(language[.navArtists], value: row.totalArtists.formatted())
                LabeledContent(language[.navAlbums], value: row.totalAlbums.formatted())
                LabeledContent(language[.appPlayable], value: row.totalTracks.formatted())
                if let count = row.losslessTracks { LabeledContent(language[.appLossless], value: count.formatted()) }
                LabeledContent(language[.appFiles], value: ByteCountFormatter.string(fromByteCount: row.totalSizeBytes, countStyle: .binary))
            }
            Section(language[.appActivity]) {
                if let count = row.yourPlays { LabeledContent(language[.appPlays], value: count.formatted()) }
                LabeledContent(language[.appArtists], value: row.favoriteArtists.formatted())
                LabeledContent(language[.appAlbums], value: row.favoriteAlbums.formatted())
                LabeledContent(language[.appTracks], value: row.favoriteTracks.formatted())
            }
            if !row.formatBreakdown.isEmpty {
                Section(language[.appFormats]) {
                    let formats = row.formatBreakdown.sorted {
                        $0.value == $1.value ? $0.key < $1.key : $0.value > $1.value
                    }
                    ForEach(formats, id: \.key) { entry in
                        LabeledContent(entry.key.isEmpty ? language[.appUnknown] : entry.key, value: entry.value.formatted())
                    }
                }
            }
        } else if failed {
            Text(language[.appStatsFailed])
            Button(language[.retry]) { failed = false; retry += 1 }
        } else {
            ProgressView(language[.appStatsLoading]).task(id: retry) {
                do { totals = try await session.libraryStatistics() }
                catch { if !Task.isCancelled { failed = true } }
            }
        }
    }
}
#endif
