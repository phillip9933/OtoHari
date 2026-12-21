#if os(iOS) || os(tvOS)
import SwiftUI
import OtoHariCore
import OtoHariPlayback

typealias SettingsLabels = (
    navigation: String, appearance: String, playback: String, storage: String, account: String, app: String,
    home: String, library: String, discover: String, downloads: String
)

extension AppLanguage {
    var settingsLabels: SettingsLabels {
        switch self {
        case .en: return ("Navigation", "Appearance & layout", "Playback", "Downloads & storage", "Account", "App",
            self[.boardHome], self[.boardLibrary], self[.boardDiscover], "Download preferences")
        case .fr: return ("Navigation", "Apparence et disposition", "Lecture", "Téléchargements et stockage", "Compte", "Application",
            self[.boardHome], self[.boardLibrary], self[.boardDiscover], "Préférences de téléchargement")
        case .es: return ("Navegación", "Aspecto y diseño", "Reproducción", "Descargas y almacenamiento", "Cuenta", "Aplicación",
            self[.boardHome], self[.boardLibrary], self[.boardDiscover], "Preferencias de descarga")
        case .de: return ("Navigation", "Aussehen und Layout", "Wiedergabe", "Downloads und Speicher", "Konto", "App",
            self[.boardHome], self[.boardLibrary], self[.boardDiscover], "Download-Einstellungen")
        case .it: return ("Navigazione", "Aspetto e layout", "Riproduzione", "Download e spazio", "Account", "App",
            self[.boardHome], self[.boardLibrary], self[.boardDiscover], "Preferenze di download")
        case .ja: return ("ナビゲーション", "外観とレイアウト", "再生", "ダウンロードとストレージ", "アカウント", "アプリ",
            self[.boardHome], self[.boardLibrary], self[.boardDiscover], "ダウンロード設定")
        }
    }
}

enum SettingsTab: CaseIterable {
    case audio, appearance, storage, general

    func label(_ language: AppLanguage) -> String {
        switch self {
        case .audio: return language[.settingsTabAudio]
        case .appearance: return language[.settingsTabAppearance]
        case .storage: return language[.settingsTabStorage]
        case .general: return language[.settingsTabGeneral]
        }
    }
}
#endif

#if os(iOS)
private func formatQuality(_ quality: StreamQuality) -> String {
    switch quality.codec {
    case .original: return "Original"
    case .opus: return "Opus \(quality.kbps)k"
    case .mp3: return "MP3 \(quality.kbps)k"
    }
}

private func formatBytesCompact(_ bytes: Int64) -> String {
    if bytes >= 1_000_000_000 { return String(format: "%.1f GB", Double(bytes) / 1_000_000_000) }
    if bytes >= 1_000_000 { return "\(bytes / 1_000_000) MB" }
    if bytes > 0 { return "\(bytes / 1024) KB" }
    return "0 MB"
}

struct PhoneSettingsHeader: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let back: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 24) {
            AppGlyph(name: "symbol").frame(width: 54, height: 34).foregroundStyle(colors.accent)
            Button(action: back) {
                HStack(spacing: 6) {
                    AppGlyph(name: "chevron_left").frame(width: 16, height: 16)
                    Text(title).font(.body.weight(.semibold))
                }.foregroundStyle(colors.accent).frame(minHeight: 48).contentShape(Rectangle())
            }.buttonStyle(.plain)
        }
    }
}

struct PhoneSettingsDirectory: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @Binding var query: String
    var tab: Binding<SettingsTab>? = nil
    let offline: Bool
    let matches: Set<SettingsTopic>
    let back: () -> Void
    let navigate: (Destination?) -> Void
    let layoutEditor: ((Destination) -> Void)?
    let downloadOptions: (() -> Void)?
    let signOut: () -> Void
    let open: (SettingsTopic) -> Void
    @State private var localTab: SettingsTab = .audio

    var body: some View {
        PhoneSettingsDirectoryBody(
            session: session,
            player: player,
            prefs: player.preferences,
            query: $query,
            tab: tab ?? $localTab,
            offline: offline,
            matches: matches,
            back: back,
            navigate: navigate,
            layoutEditor: layoutEditor,
            downloadOptions: downloadOptions,
            signOut: signOut,
            open: open
        )
    }
}

private struct PhoneSettingsDirectoryBody: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @ScaledMetric(relativeTo: .footnote) private var minimumWidth: CGFloat = 58
    @FocusState private var searching: Bool
    @State private var page: AppPage?
    @State private var admin = false
    @State private var roleFailed = false
    @State private var permissions = 0
    @State private var tool: AdminPage?
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    @Binding var query: String
    @Binding var tab: SettingsTab
    let offline: Bool
    let matches: Set<SettingsTopic>
    let back: () -> Void
    let navigate: (Destination?) -> Void
    let layoutEditor: ((Destination) -> Void)?
    let downloadOptions: (() -> Void)?
    let signOut: () -> Void
    let open: (SettingsTopic) -> Void

    private struct Row: Identifiable {
        let title: String
        let icon: String
        var value: String? = nil
        var highlight: Bool = false
        let action: () -> Void
        var id: String { title }
    }
    private struct Group: Identifiable {
        let title: String
        let rows: [Row]
        var id: String { title }
    }

    private struct PermissionCheck: Equatable {
        let player: ObjectIdentifier
        let offline: Bool
        let attempt: Int
    }

    private var qualityValue: String {
        if prefs.wifi == prefs.cellular { return formatQuality(prefs.wifi) }
        return "\(formatQuality(prefs.wifi)) · \(formatQuality(prefs.cellular))"
    }

    private var fadeValue: String {
        if prefs.smartFade > 0 { return "Smart \(prefs.smartFade / 1000)s" }
        if prefs.fades.defaults.input > 0 || prefs.fades.defaults.output > 0 { return "Manual" }
        return "Off"
    }

    private var gainValue: String {
        switch prefs.sound.gain {
        case .off: return "Off"
        case .track: return "Track"
        case .album: return "Album"
        }
    }

    private var savedCountValue: String? {
        guard let store = player.downloads, store.ready else { return nil }
        return "\(store.songs.count) saved"
    }

    private var storageSizeValue: String? {
        guard let store = player.downloads, store.ready else { return nil }
        let total = store.songs.reduce(Int64(0)) { $0 + $1.bytes }
        return formatBytesCompact(total)
    }

    private var historyValue: String? {
        guard let history = player.offlineHistory, history.ready else { return nil }
        return history.enabled ? "On" : "Off"
    }

    private var isSearching: Bool {
        !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func buildGroups() -> (audioCore: [Row], audioProcessing: [Row], appearanceTheme: [Row], appearanceLayouts: [Row], storage: [Row], account: [Row], app: [Row], server: [Row]) {
        let labels = language.settingsLabels
        let words = query.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        func topic(_ value: SettingsTopic, _ name: InterfaceLabel, _ icon: String,
                   detail: String? = nil, highlight: Bool = false) -> Row? {
            guard matches.contains(value) else { return nil }
            var title = language[name]
            if language == .en {
                if value == .cache { title = "Device storage" }
                if value == .volume { title = "Cast audio and volume" }
            }
            return Row(title: title, icon: icon, value: detail, highlight: highlight) { open(value) }
        }
        func shortcut(_ label: String, _ icon: String, detail: String? = nil, highlight: Bool = false,
                      _ action: @escaping () -> Void) -> Row? {
            let search = label == labels.downloads ? label + " playback cache upcoming songs tracks ahead 先読み save artwork lyrics covers prepare waveforms automatic downloads quality unmetered playlists 歌詞 波形" : label
            guard words.allSatisfy({ search.localizedCaseInsensitiveContains($0) }) else { return nil }
            return Row(title: label, icon: icon, value: detail, highlight: highlight, action: action)
        }

        var audioCore: [Row] = []
        if let r = topic(.quality, .quality, "wifi", detail: qualityValue, highlight: prefs.wifi.codec == .original) { audioCore.append(r) }
        if let r = topic(.fades, .fades, "blend", detail: fadeValue, highlight: prefs.smartFade > 0) { audioCore.append(r) }
        if !matches.isDisjoint(with: [.speed, .playQueue, .screen, .offline]) {
            audioCore.append(Row(title: language[.playbackOptions], icon: "gauge", value: speedLabel(player.speed)) { open(.speed) })
        }

        var audioProcessing: [Row] = []
        if let r = topic(.equalizer, .equalizer, "sliders_horizontal", detail: prefs.sound.enabled ? "On" : "Off", highlight: prefs.sound.enabled) { audioProcessing.append(r) }
        if let r = topic(.gain, .gain, "audio_lines", detail: gainValue, highlight: prefs.sound.gain != .off) { audioProcessing.append(r) }
        if let r = topic(.volume, .volume, "volume_2") { audioProcessing.append(r) }

        var appearanceTheme: [Row] = []
        if let r = topic(.theme, .theme, "palette", detail: prefs.theme.title, highlight: true) { appearanceTheme.append(r) }
        if let r = topic(.buttonStyle, .buttonStyle, "sliders_horizontal") { appearanceTheme.append(r) }
        let dockLabel = prefs.interfaceAppearance.floating ? language[.floating] : language[.docked]
        if let r = topic(.start, .navigationStart, "panel_bottom", detail: dockLabel) { appearanceTheme.append(r) }

        var appearanceLayouts: [Row] = []
        if let layoutEditor {
            if let r = shortcut(labels.home, "house", { layoutEditor(.home) }) { appearanceLayouts.append(r) }
            if let r = shortcut(labels.library, "library_big", { layoutEditor(.collection) }) { appearanceLayouts.append(r) }
            if !offline, let r = shortcut(labels.discover, "compass", { layoutEditor(.discover) }) { appearanceLayouts.append(r) }
        }
        if let r = topic(.layout, .layout, "disc_3") { appearanceLayouts.append(r) }
        if let r = topic(.mini, .mini, "eighth_note") { appearanceLayouts.append(r) }
        if matches.contains(.car) {
            appearanceLayouts.append(Row(title: "CarPlay", icon: "sliders_horizontal") { open(.car) })
        }

        var storage: [Row] = []
        if let downloadOptions, let r = shortcut(labels.downloads, "sliders_horizontal", detail: savedCountValue, downloadOptions) { storage.append(r) }
        if let r = topic(.cache, .cache, "hard_drive", detail: storageSizeValue) { storage.append(r) }
        if let r = topic(.history, .history, "clock_arrow_left", detail: historyValue, highlight: player.offlineHistory?.enabled == true) { storage.append(r) }

        var account: [Row] = []
        if let r = topic(.profile, .profile, "user_round") { account.append(r) }
        if let r = topic(.devices, .devices, "smartphone") { account.append(r) }
        if let r = topic(.listening, .listening, "headphones") { account.append(r) }
        if let r = topic(.discover, .discoverHistory, "compass") { account.append(r) }
        if let r = shortcut(language[.signOut], "log_out", signOut) { account.append(r) }

        var app: [Row] = []
        if let r = topic(.language, .language, "languages", detail: language.title) { app.append(r) }
        for item in AppPage.allCases {
            if offline && (item == .statistics || item == .web) { continue }
            let label = item.label(language)
            if words.allSatisfy({ (label + " " + item.rawValue + " " + item.keywords).localizedCaseInsensitiveContains($0) }) {
                app.append(Row(title: label, icon: item.icon) {
                    searching = false
                    page = item
                })
            }
        }

        var server: [Row] = []
        if admin && !offline {
            for item in AdminPage.allCases {
                let search = "Server administration " + item.rawValue + " " + item.keywords
                if words.allSatisfy({ search.localizedCaseInsensitiveContains($0) }) {
                    server.append(Row(title: item.rawValue, icon: item.icon) {
                        searching = false
                        tool = item
                    })
                }
            }
        }
        return (audioCore, audioProcessing, appearanceTheme, appearanceLayouts, storage, account, app, server)
    }

    private var navigation: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(language.settingsLabels.navigation)
                .font(.caption.weight(.bold))
                .foregroundStyle(colors.muted).accessibilityAddTraits(.isHeader)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: minimumWidth), spacing: 6)], spacing: 6) {
                ForEach(PhoneNavigation.items(offline: offline)) { item in
                    Button { navigate(item.route) } label: {
                        VStack(spacing: 3) {
                            AppGlyph(name: item.icon).frame(width: 18, height: 18).foregroundStyle(colors.accent)
                            Text(language[item.label]).font(.caption2.weight(.semibold))
                                .foregroundStyle(colors.text).lineLimit(1).minimumScaleFactor(0.8)
                        }.padding(.vertical, 6).padding(.horizontal, 2).frame(maxWidth: .infinity, minHeight: 54)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                            .contentShape(Rectangle())
                    }
                }
            }
        }.padding(.bottom, 18)
    }

    private var search: some View {
        HStack(spacing: 8) {
            TextField(language[.searchSettings], text: $query)
                .textFieldStyle(.plain).focused($searching)
                .submitLabel(.search).onSubmit { searching = false }
                .textInputAutocapitalization(.never).autocorrectionDisabled()
                .onChange(of: query) { value in
                    if value.count > 160 { query = String(value.prefix(160)) }
                }
                .padding(.horizontal, 12).frame(minHeight: 46)
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
            if !query.isEmpty {
                Button {
                    query = ""
                    searching = false
                } label: {
                    AppGlyph(name: "x").frame(width: 20, height: 20)
                        .frame(width: 44, height: 44).contentShape(Rectangle())
                }.accessibilityLabel(Text(language[.clearSearch]))
            }
        }
    }

    private var tabBar: some View {
        HStack(spacing: 3) {
            ForEach(SettingsTab.allCases, id: \.self) { item in
                let active = tab == item
                Button { tab = item } label: {
                    Text(item.label(language))
                        .font(.caption.weight(active ? .bold : .semibold))
                        .lineLimit(1).minimumScaleFactor(0.78)
                        .foregroundStyle(active ? colors.onAction : colors.muted)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .background(active ? colors.action : Color.clear, in: RoundedRectangle(cornerRadius: 10))
                        .contentShape(RoundedRectangle(cornerRadius: 10))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(active ? .isSelected : [])
            }
        }
        .padding(4)
        .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 14), role: .control)
    }

    @ViewBuilder
    private func section(_ title: String, rows: [Row]) -> some View {
        if !rows.isEmpty {
            VStack(alignment: .leading, spacing: 8) {
                Text(title)
                    .font(.subheadline.weight(.bold))
                    .foregroundStyle(colors.accent)
                    .padding(.leading, 4)
                    .accessibilityAddTraits(.isHeader)
                VStack(spacing: 0) {
                    ForEach(rows) { row in
                        if row.id != rows.first?.id {
                            Rectangle().fill(colors.line.opacity(0.6)).frame(height: 1)
                        }
                        DirectoryLink(label: row.title, icon: row.icon,
                                      value: row.value, highlightValue: row.highlight,
                                      action: row.action)
                            .padding(.horizontal, 12)
                    }
                }
                .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            }.padding(.top, 18)
        }
    }

    var body: some View {
        let data = buildGroups()
        let labels = language.settingsLabels
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                PhoneSettingsHeader(title: language[.back], back: back)
                if !isSearching { navigation }
                HStack(alignment: .center) {
                    Text(language[.settings]).font(.title.bold()).foregroundStyle(colors.accent)
                        .accessibilityAddTraits(.isHeader)
                    Spacer(minLength: 8)
                    Button {
                        if player.downloads != nil { tab = .storage }
                    } label: {
                        HStack(spacing: 6) {
                            Circle().fill(offline ? colors.muted : colors.accent).frame(width: 7, height: 7)
                            Text(offline ? language[.offline] : "Online")
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(colors.text)
                        }
                        .padding(.horizontal, 10).padding(.vertical, 5)
                        .background(colors.raised, in: Capsule())
                        .overlay(Capsule().stroke((offline ? colors.line : colors.accent.opacity(0.45)), lineWidth: 1))
                    }.buttonStyle(.plain)
                }.padding(.bottom, 10)
                search.preserveHorizontalScroll()
                if isSearching {
                    let all: [(String, [Row])] = [
                        (labels.playback, data.audioCore + data.audioProcessing),
                        (labels.appearance, data.appearanceTheme + data.appearanceLayouts),
                        (labels.storage, data.storage),
                        (labels.account, data.account),
                        (labels.app, data.app),
                        ("Server administration", data.server)
                    ]
                    if all.allSatisfy({ $0.1.isEmpty }) {
                        Text(language[.empty]).foregroundStyle(colors.muted).padding(.top, 16)
                    }
                    ForEach(all.indices, id: \.self) { idx in
                        section(all[idx].0, rows: all[idx].1)
                    }
                } else {
                    tabBar.padding(.top, 12)
                    switch tab {
                    case .audio:
                        section(labels.playback, rows: data.audioCore)
                        section(language[.signalProcessing], rows: data.audioProcessing)
                    case .appearance:
                        section(labels.appearance, rows: data.appearanceTheme)
                        section("Layouts", rows: data.appearanceLayouts)
                    case .storage:
                        if player.downloads != nil {
                            VStack(alignment: .leading, spacing: 4) {
                                Toggle(language[.offline], isOn: Binding(get: { prefs.offlineOnly }, set: player.setOfflineOnly))
                                    .font(.body.weight(.semibold))
                                Text("Play only music saved on this device.")
                                    .font(.caption).foregroundStyle(colors.muted)
                            }
                            .padding(14)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
                            .padding(.top, 18)
                        }
                        section(labels.storage, rows: data.storage)
                    case .general:
                        section(labels.account, rows: data.account)
                        section(labels.app, rows: data.app)
                        section("Server administration", rows: data.server)
                        if roleFailed && !offline {
                            Text("Couldn’t check server permissions.").foregroundStyle(colors.muted).padding(.top)
                            Button("Reload permissions") { permissions += 1 }.foregroundStyle(colors.accent).padding(.vertical)
                        }
                    }
                }
            }.padding(.bottom, 24)
        }.foregroundStyle(colors.text).buttonStyle(.plain).scrollDismissesKeyboard(.interactively)
        .task(id: PermissionCheck(player: ObjectIdentifier(player), offline: offline, attempt: permissions)) {
            roleFailed = false
            admin = false
            guard !offline else { tool = nil; return }
            do {
                let allowed = try await session.isServerAdmin()
                if !Task.isCancelled { admin = allowed }
            } catch { if !Task.isCancelled { roleFailed = true } }
        }
        .sheet(item: $tool, onDismiss: { permissions += 1 }) { item in
            if admin && !offline {
                if item == .releases || item == .editions {
                    ReleasePreferencesScreen(session: session, editions: item == .editions)
                } else {
                    AdminScreen(session: session, page: item)
                }
            }
        }
        .sheet(item: $page) { item in
            if item == .diagnostics {
                DeviceDiagnostics(player: player, offline: offline).id(ObjectIdentifier(player))
            } else {
                AppPageSheet(page: item, session: session, offline: offline, admin: admin)
            }
        }
    }
}
#endif

