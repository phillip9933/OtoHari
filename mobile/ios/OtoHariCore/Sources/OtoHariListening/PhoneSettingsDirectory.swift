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
            "Home layout", "Library layout", "Discover layout", "Download preferences")
        case .fr: return ("Navigation", "Apparence et disposition", "Lecture", "Téléchargements et stockage", "Compte", "Application",
            "Disposition de l’accueil", "Disposition de la bibliothèque", "Disposition de Découvrir", "Préférences de téléchargement")
        case .es: return ("Navegación", "Aspecto y diseño", "Reproducción", "Descargas y almacenamiento", "Cuenta", "Aplicación",
            "Diseño de Inicio", "Diseño de Biblioteca", "Diseño de Descubrir", "Preferencias de descarga")
        case .de: return ("Navigation", "Aussehen und Layout", "Wiedergabe", "Downloads und Speicher", "Konto", "App",
            "Startseitenlayout", "Mediathek-Layout", "Entdecken-Layout", "Download-Einstellungen")
        case .it: return ("Navigazione", "Aspetto e layout", "Riproduzione", "Download e spazio", "Account", "App",
            "Layout Home", "Layout Libreria", "Layout Scopri", "Preferenze di download")
        case .ja: return ("ナビゲーション", "外観とレイアウト", "再生", "ダウンロードとストレージ", "アカウント", "アプリ",
            "ホームのレイアウト", "ライブラリのレイアウト", "見つけるのレイアウト", "ダウンロード設定")
        }
    }
}

#endif

#if os(iOS)
struct PhoneSettingsHeader: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let back: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 30) {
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
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @ScaledMetric(relativeTo: .footnote) private var minimumWidth: CGFloat = 64
    @FocusState private var searching: Bool
    @State private var page: AppPage?
    @State private var admin = false
    @State private var roleFailed = false
    @State private var permissions = 0
    @State private var tool: AdminPage?
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @Binding var query: String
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

    private var groups: [Group] {
        let labels = language.settingsLabels
        let words = query.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        var result: [Group] = []
        var rows: [Row] = []
        func topic(_ value: SettingsTopic, _ name: InterfaceLabel, _ icon: String) {
            guard matches.contains(value) else { return }
            var title = language[name]
            if language == .en {
                if value == .cache { title = "Device storage" }
                if value == .volume { title = "Cast audio and volume" }
            }
            rows.append(Row(title: title, icon: icon) { open(value) })
        }
        func shortcut(_ label: String, _ icon: String, _ action: @escaping () -> Void) {
            let search = label == labels.downloads ? label + " playback cache upcoming songs tracks ahead 先読み save artwork lyrics covers prepare waveforms automatic downloads quality unmetered playlists 歌詞 波形" : label
            if words.allSatisfy({ search.localizedCaseInsensitiveContains($0) }) {
                rows.append(Row(title: label, icon: icon, action: action))
            }
        }
        func section(_ label: String) {
            if !rows.isEmpty { result.append(Group(title: label, rows: rows)) }
            rows = []
        }

        if let layoutEditor {
            shortcut(labels.home, "house") { layoutEditor(.home) }
            shortcut(labels.library, "library_big") { layoutEditor(.collection) }
            if !offline { shortcut(labels.discover, "compass") { layoutEditor(.discover) } }
        }
        topic(.layout, .layout, "disc_3")
        topic(.mini, .mini, "eighth_note")
        topic(.theme, .theme, "palette")
        if matches.contains(.appIcon) {
            rows.append(Row(title: "App icon", icon: "grid_2x2") { open(.appIcon) })
        }
        topic(.buttonStyle, .buttonStyle, "sliders_horizontal")
        topic(.start, .navigationStart, "panel_bottom")
        if matches.contains(.car) {
            rows.append(Row(title: "CarPlay", icon: "sliders_horizontal") { open(.car) })
        }
        section(labels.appearance)

        topic(.quality, .quality, "wifi")
        topic(.fades, .fades, "blend")
        if !matches.isDisjoint(with: [.speed, .playQueue, .screen, .offline]) {
            rows.append(Row(title: language[.playbackOptions], icon: "gauge") { open(.speed) })
        }
        topic(.gain, .gain, "audio_lines")
        topic(.equalizer, .equalizer, "sliders_horizontal")
        topic(.volume, .volume, "volume_2")
        section(labels.playback)

        if let downloadOptions { shortcut(labels.downloads, "sliders_horizontal", downloadOptions) }
        topic(.cache, .cache, "hard_drive")
        topic(.history, .history, "clock_arrow_left")
        section(labels.storage)

        topic(.profile, .profile, "user_round")
        topic(.devices, .devices, "smartphone")
        topic(.listening, .listening, "headphones")
        topic(.discover, .discoverHistory, "compass")
        shortcut(language[.signOut], "log_out", signOut)
        section(labels.account)

        topic(.language, .language, "languages")
        for item in AppPage.allCases {
            if offline && (item == .statistics || item == .web) { continue }
            if words.allSatisfy({ (item.rawValue + " " + item.keywords).localizedCaseInsensitiveContains($0) }) {
                rows.append(Row(title: item.rawValue, icon: item.icon) {
                    searching = false
                    page = item
                })
            }
        }
        section(labels.app)
        if admin && !offline {
            for item in AdminPage.allCases {
                let search = "Server administration " + item.rawValue + " " + item.keywords
                if words.allSatisfy({ search.localizedCaseInsensitiveContains($0) }) {
                    rows.append(Row(title: item.rawValue, icon: item.icon) {
                        searching = false
                        tool = item
                    })
                }
            }
            section("Server administration")
        }
        return result
    }

    private var navigation: some View {
        VStack(alignment: .leading, spacing: 16) {
            Text(language.settingsLabels.navigation).font(.largeTitle.bold()).tracking(-1)
                .foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            LazyVGrid(columns: [GridItem(.adaptive(minimum: minimumWidth), spacing: 6)], spacing: 6) {
                ForEach(PhoneNavigation.items(offline: offline)) { item in
                    Button { navigate(item.route) } label: {
                        VStack(spacing: 4) {
                            AppGlyph(name: item.icon).frame(width: 20, height: 20).foregroundStyle(colors.accent)
                            Text(language[item.label]).font(.footnote.weight(.semibold))
                                .foregroundStyle(colors.text).multilineTextAlignment(.center)
                                .minimumScaleFactor(0.85)
                        }.padding(.vertical, 6).frame(maxWidth: .infinity, minHeight: 68)
                            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
                            .contentShape(Rectangle())
                    }
                }
            }
        }.padding(.bottom, 26)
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
                .padding(.horizontal, 12).frame(minHeight: 50)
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

    private func section(_ group: Group) -> some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(group.title).font(.headline).foregroundStyle(colors.accent).accessibilityAddTraits(.isHeader)
            VStack(spacing: 0) {
                ForEach(group.rows) { row in
                    if row.id != group.rows.first?.id {
                        Rectangle().fill(colors.line).frame(height: 1)
                    }
                    DirectoryLink(label: row.title, icon: row.icon, action: row.action)
                        .padding(.horizontal, 12)
                }
            }
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 12))
        }.padding(.top, 30)
    }

    var body: some View {
        let sections = groups
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                PhoneSettingsHeader(title: language[.back], back: back)
                if query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { navigation }
                Text(language[.settings]).font(.title.bold()).foregroundStyle(colors.accent)
                    .accessibilityAddTraits(.isHeader).padding(.bottom, 10)
                search.preserveHorizontalScroll()
                if sections.isEmpty { Text(language[.empty]).foregroundStyle(colors.muted).padding(.top, 16) }
                ForEach(sections) { group in section(group) }
                if roleFailed && !offline && query.isEmpty {
                    Text("Couldn’t check server permissions.").foregroundStyle(colors.muted).padding(.top)
                    Button("Reload permissions") { permissions += 1 }.foregroundStyle(colors.accent).padding(.vertical)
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

