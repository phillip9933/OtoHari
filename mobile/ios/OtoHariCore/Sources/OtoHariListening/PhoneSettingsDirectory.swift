import Foundation
import OtoHariCore

// A pushed category has its own lifecycle. Never reuse the directory's
// earlier permission result after changing accounts, going offline or retrying.
struct ServerPermissionCheck: Equatable {
    let session: UUID
    let offline: Bool
    let profileRevision: Int
    let attempt: Int

    enum Access: Equatable {
        case checking, offline, allowed, restricted, failed

        var message: InterfaceLabel? {
            switch self {
            case .checking: return .serverPermissionChecking
            case .offline: return .serverPermissionOffline
            case .restricted: return .serverPermissionRestricted
            case .failed: return .serverPermissionFailed
            case .allowed: return nil
            }
        }

        var canRetry: Bool { self == .failed || self == .restricted }
    }

    func access(after result: (check: Self, access: Access)?) -> Access {
        if offline { return .offline }
        guard let result, result.check == self else { return .checking }
        return result.access
    }
}

#if os(iOS) || os(tvOS)
import SwiftUI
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
enum SettingsCategory: String, CaseIterable, Identifiable {
    case playback, appearance, layouts, storage, account, app, server
    var id: String { rawValue }
}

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
    let title: String
    let back: () -> Void

    var body: some View {
        DirectorySettingsHeader(title: title, back: back) { EmptyView() }
    }
}

private struct DirectorySettingsHeader<Trailing: View>: View {
    @Environment(\.listeningColors) private var colors
    let title: String
    let back: () -> Void
    @ViewBuilder let trailing: () -> Trailing

    var body: some View {
        HStack(spacing: 12) {
            Button(action: back) {
                Label(title, systemImage: "chevron.backward").labelStyle(.titleAndIcon)
                    .font(.body.weight(.semibold))
                    .foregroundStyle(colors.accent)
                    .padding(.horizontal, 14).padding(.vertical, 6)
                    .frame(minWidth: 44, minHeight: 44)
                    .phoneSurface(colors.raised, in: Capsule(), role: .toolbar)
                    .contentShape(Capsule())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(title))
            Spacer(minLength: 0)
            trailing()
        }
    }
}

struct PhoneSettingsDirectory: View {
    let session: DroppedNeedle.LibrarySession
    let player: LibraryPlayer
    @Binding var query: String
    var tab: Binding<SettingsTab>? = nil
    var category: Binding<SettingsCategory?>? = nil
    var profileRevision: Int = 0
    let offline: Bool
    let matches: Set<SettingsTopic>
    let back: () -> Void
    let navigate: (Destination?) -> Void
    let layoutEditor: ((Destination) -> Void)?
    let downloadOptions: (() -> Void)?
    let signOut: () -> Void
    let open: (SettingsTopic) -> Void
    var fixedCategory: SettingsCategory? = nil
    var onOpenCategory: ((SettingsCategory) -> Void)? = nil
    @State private var localTab: SettingsTab = .audio
    @State private var localCategory: SettingsCategory?

    var body: some View {
        PhoneSettingsDirectoryBody(
            session: session,
            player: player,
            prefs: player.preferences,
            query: $query,
            tab: tab ?? $localTab,
            category: category ?? $localCategory,
            profileRevision: profileRevision,
            offline: offline,
            matches: matches,
            back: back,
            navigate: navigate,
            layoutEditor: layoutEditor,
            downloadOptions: downloadOptions,
            signOut: signOut,
            open: open,
            fixedCategory: fixedCategory,
            onOpenCategory: onOpenCategory
        )
    }
}

private struct PhoneSettingsDirectoryBody: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @ScaledMetric(relativeTo: .footnote) private var minimumWidth: CGFloat = 58
    @FocusState private var searching: Bool
    @State private var page: AppPage?
    @State private var permissionResult: (check: ServerPermissionCheck, access: ServerPermissionCheck.Access)?
    @State private var permissions = 0
    @State private var tool: AdminPage?
    @State private var showServerQR = false
    @State private var showServerConnection = false
    @State private var showAudioDsp = false
    @State private var routeState: ServerRouteState?
    @State private var headerProfile: AccountProfile?
    @State private var headerPhoto: Data?
    @State private var offlineProfileAlert = false
    @AppStorage(CodecBadgeFormatter.preferenceKey) private var showCodecBadges = false
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    @Binding var query: String
    @Binding var tab: SettingsTab
    @Binding var category: SettingsCategory?
    let profileRevision: Int
    let offline: Bool
    let matches: Set<SettingsTopic>
    let back: () -> Void
    let navigate: (Destination?) -> Void
    let layoutEditor: ((Destination) -> Void)?
    let downloadOptions: (() -> Void)?
    let signOut: () -> Void
    let open: (SettingsTopic) -> Void
    var fixedCategory: SettingsCategory? = nil
    var onOpenCategory: ((SettingsCategory) -> Void)? = nil

    private var activeCategory: SettingsCategory? { fixedCategory ?? category }

    private struct AvatarCheck: Equatable {
        let server: String
        let offline: Bool
        let revision: Int
    }

    private struct CategoryCard: Identifiable {
        let category: SettingsCategory
        let title: String
        let summary: String
        let icon: String
        var id: SettingsCategory { category }
    }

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

    private var permissionCheck: ServerPermissionCheck {
        ServerPermissionCheck(session: session.sessionScope, offline: offline,
                              profileRevision: profileRevision, attempt: permissions)
    }

    private var access: ServerPermissionCheck.Access { permissionCheck.access(after: permissionResult) }
    private var admin: Bool { access == .allowed }

    @ViewBuilder private var permissionStatus: some View {
        if let message = access.message {
            VStack(alignment: .leading, spacing: 8) {
                if access == .checking {
                    ProgressView { Text(language[message]) }
                } else {
                    Text(language[message]).font(.subheadline).foregroundStyle(colors.muted)
                }
                if access.canRetry {
                    Button(language[.serverPermissionRetry]) { permissions += 1 }.listeningSecondary()
                }
            }.padding(.top, 18)
        }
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
                      keywords: String? = nil, _ action: @escaping () -> Void) -> Row? {
            let search = keywords ?? (label == labels.downloads ? label + " playback cache upcoming songs tracks ahead 先読み save artwork lyrics covers prepare waveforms automatic downloads quality unmetered playlists 歌詞 波形" : label)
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
        let eqActive = prefs.sound.enabled || prefs.sound.parametric != nil
        if let r = topic(.equalizer, .signalEqualizer, "sliders_horizontal", detail: eqActive ? "On" : "Off", highlight: eqActive) { audioProcessing.append(r) }
        let replay = prefs.sound.gain != .off
        if let r = shortcut("Audio processing (DSP)", "headphones",
                            detail: replay ? "ReplayGain · " + gainValue : prefs.sound.dspSettingsSummary,
                            highlight: prefs.sound.hasDspEnhancements || replay,
                            keywords: matches.contains(.gain) ? query : "audio dsp headroom crossfeed mono downmix balance left right stereo preamp replaygain clipping limiter skip silence クロスフェード モノラル バランス プリアンプ 無音スキップ", {
            searching = false
            showAudioDsp = true
        }) { audioProcessing.append(r) }
        if let r = topic(.volume, .volume, "volume_2") { audioProcessing.append(r) }

        var appearanceTheme: [Row] = []
        if let r = topic(.theme, .theme, "palette", detail: prefs.theme.title, highlight: true) { appearanceTheme.append(r) }
        if isSearching, !offline, prefs.hasListener,
           let r = shortcut("Popular track flames", "star",
                            keywords: "Popular track flames album standouts listenbrainz", {
               searching = false
               open(.theme)
           }) { appearanceTheme.append(r) }
        if let r = topic(.buttonStyle, .buttonStyle, "sliders_horizontal") { appearanceTheme.append(r) }
        let dockLabel = prefs.interfaceAppearance.floating ? language[.floating] : language[.docked]
        if let r = topic(.start, .navigationStart, "panel_bottom", detail: dockLabel) { appearanceTheme.append(r) }
        if #available(iOS 17.0, *), player.hasWidget, let r = topic(.lockScreen, .lockScreen, "smartphone") {
            appearanceTheme.append(r)
        }
        if isSearching,
           let r = shortcut("Codec badges on library cards", "disc_3",
                            detail: showCodecBadges ? "On" : "Off",
                            highlight: showCodecBadges,
                            keywords: "codec badges library display format pill flac alac 24-bit mp3", {
               searching = false
               openCategory(.appearance)
           }) { appearanceTheme.append(r) }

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
        if isSearching, let r = topic(.profile, .profile, "user_round") { account.append(r) }
        if let r = topic(.devices, .devices, "smartphone") { account.append(r) }
        if let r = topic(.listening, .listening, "headphones") { account.append(r) }
        if isSearching, !offline, session.libraryAccess != nil,
           let r = shortcut("One rating for every copy", "star_filled",
                            keywords: "One rating for every copy share ratings copies library", {
               searching = false
               open(.listening)
           }) { account.append(r) }
        if let r = topic(.discover, .discoverHistory, "compass") { account.append(r) }
        let currentRoute = routeState ?? session.routeState
        let routeDetail = currentRoute.lanURL == nil ? "WAN" : currentRoute.badgeTitle
        if let r = shortcut("Server connection", "wifi", detail: routeDetail,
                            highlight: currentRoute.activeRoute == .lan,
                            keywords: "Server connection dual url lan wan local remote auto switching proxy cloudflare access ssid", {
            searching = false
            showServerConnection = true
        }) { account.append(r) }
        if session.serverQRAddress != nil,
           let r = shortcut("Show server QR code", "grid_2x2",
                            keywords: "Show server QR code address share connect scan", {
               searching = false
               showServerQR = true
           }) { account.append(r) }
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
        if admin {
            for item in AdminPage.allCases {
                let search = "Server administration " + item.rawValue + " " + item.keywords
                if fixedCategory == .server || words.allSatisfy({ search.localizedCaseInsensitiveContains($0) }) {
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
                            PhoneChromeIcon(name: item.icon, side: 19).foregroundStyle(colors.accent)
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

    private func openCategory(_ next: SettingsCategory) {
        if let onOpenCategory {
            onOpenCategory(next)
            return
        }
        category = next
        tab = next == .storage ? .storage : .audio
    }

    private func closeCategory() {
        if fixedCategory != nil {
            back()
            return
        }
        category = nil
        tab = .audio
    }

    private func initials(for name: String) -> String {
        name.split(whereSeparator: { $0.isWhitespace }).prefix(2)
            .compactMap(\.first).map { String($0).uppercased() }.joined()
    }

    private var profileAvatar: some View {
        Button {
            if offline {
                offlineProfileAlert = true
            } else {
                open(.profile)
            }
        } label: {
            SwiftUI.Group {
                if let headerPhoto, let image = UIImage(data: headerPhoto) {
                    Image(uiImage: image).resizable().scaledToFill()
                } else if let name = headerProfile?.name, !initials(for: name).isEmpty {
                    Text(initials(for: name))
                        .font(.subheadline.weight(.bold))
                        .foregroundStyle(colors.accent)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(colors.phoneRaised)
                } else {
                    AppGlyph(name: "user_round")
                        .frame(width: 20, height: 20)
                        .foregroundStyle(colors.accent)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(colors.phoneRaised)
                }
            }
            .frame(width: 40, height: 40)
            .clipShape(Circle())
            .overlay(Circle().stroke(colors.line.opacity(0.65), lineWidth: 1))
            .frame(width: 48, height: 48)
            .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(Text(headerProfile.map { "\(language[.profile]), \($0.name)" } ?? language[.profile]))
        .alert(language[.offline], isPresented: $offlineProfileAlert) {
            Button(language[.close], role: .cancel) {}
        } message: {
            Text(language[.onlineRequired])
        }
    }

    private func categoryCards(data: (audioCore: [Row], audioProcessing: [Row], appearanceTheme: [Row], appearanceLayouts: [Row], storage: [Row], account: [Row], app: [Row], server: [Row]), labels: SettingsLabels) -> [CategoryCard] {
        var cards: [CategoryCard] = []
        if !data.audioCore.isEmpty || !data.audioProcessing.isEmpty {
            cards.append(CategoryCard(
                category: .playback,
                title: labels.playback,
                summary: "\(qualityValue) · \(speedLabel(player.speed))",
                icon: "audio_lines"
            ))
        }
        if !data.appearanceTheme.isEmpty {
            let dockLabel = prefs.interfaceAppearance.floating ? language[.floating] : language[.docked]
            cards.append(CategoryCard(
                category: .appearance,
                title: language[.settingsTabAppearance],
                summary: "\(prefs.theme.title) · \(dockLabel)",
                icon: "palette"
            ))
        }
        if !data.appearanceLayouts.isEmpty {
            cards.append(CategoryCard(
                category: .layouts,
                title: "Layouts",
                summary: offline ? "\(labels.home), \(labels.library)" : "\(labels.home), \(labels.library), CarPlay",
                icon: "layout_grid"
            ))
        }
        if player.downloads != nil || !data.storage.isEmpty {
            let storageSummary: String
            if offline {
                storageSummary = language[.offline]
            } else if let savedCountValue, let storageSizeValue {
                storageSummary = "\(savedCountValue) · \(storageSizeValue)"
            } else {
                storageSummary = savedCountValue ?? storageSizeValue ?? "Cache & offline"
            }
            cards.append(CategoryCard(
                category: .storage,
                title: labels.storage,
                summary: storageSummary,
                icon: "hard_drive"
            ))
        }
        if !data.account.isEmpty {
            let currentRoute = routeState ?? session.routeState
            let accountSummary: String
            if offline {
                accountSummary = language[.signOut]
            } else if currentRoute.lanURL != nil {
                accountSummary = "Devices, \(currentRoute.badgeTitle)"
            } else {
                accountSummary = session.serverQRAddress != nil ? "Devices, listening, QR" : "Devices & listening"
            }
            cards.append(CategoryCard(
                category: .account,
                title: labels.account,
                summary: accountSummary,
                icon: "user_round"
            ))
        }
        if !data.app.isEmpty {
            let appSummary = offline ? "\(language.title) · \(language[.appAbout])" : "\(language.title) · \(language[.appStats])"
            cards.append(CategoryCard(
                category: .app,
                title: labels.app,
                summary: appSummary,
                icon: "info"
            ))
        }
        if !data.server.isEmpty {
            cards.append(CategoryCard(
                category: .server,
                title: "Server administration",
                summary: "Diagnostics, scans, releases",
                icon: "sliders_horizontal"
            ))
        }
        return cards
    }

    private func categoryTitle(_ item: SettingsCategory, labels: SettingsLabels) -> String {
        switch item {
        case .playback: return labels.playback
        case .appearance: return language[.settingsTabAppearance]
        case .layouts: return "Layouts"
        case .storage: return labels.storage
        case .account: return labels.account
        case .app: return labels.app
        case .server: return "Server administration"
        }
    }

    private func categoryCard(_ card: CategoryCard) -> some View {
        Button { openCategory(card.category) } label: {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .top) {
                    AppGlyph(name: card.icon)
                        .frame(width: 22, height: 22)
                        .foregroundStyle(colors.accent)
                        .frame(width: 40, height: 40)
                        .phoneSurface(colors.phoneRaised, in: RoundedRectangle(cornerRadius: 11), role: .control)
                    Spacer(minLength: 4)
                    AppGlyph(name: "chevron_right")
                        .frame(width: 15, height: 15)
                        .foregroundStyle(colors.muted)
                        .padding(.top, 4)
                }
                VStack(alignment: .leading, spacing: 3) {
                    Text(card.title)
                        .font(.subheadline.weight(.semibold))
                        .foregroundStyle(colors.text)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                    Text(card.summary)
                        .font(.caption)
                        .foregroundStyle(colors.muted)
                        .lineLimit(2)
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 0)
            }
            .padding(12)
            .frame(maxWidth: .infinity, minHeight: 114, maxHeight: .infinity, alignment: .topLeading)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
            .overlay(RoundedRectangle(cornerRadius: 14).stroke(colors.line.opacity(0.45), lineWidth: 1))
            .contentShape(RoundedRectangle(cornerRadius: 14))
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
    }

    private var statusText: String {
        if offline { return language[.offline] }
        switch language {
        case .en, .de, .it: return "Online"
        case .fr: return "En ligne"
        case .es: return "En línea"
        case .ja: return "オンライン"
        }
    }

    private func statusChip(link: Bool) -> some View {
        HStack(spacing: 6) {
            Circle().fill(offline ? colors.muted : colors.accent).frame(width: 7, height: 7)
                .accessibilityHidden(true)
            Text(statusText)
                .font(.caption.weight(.semibold))
                .foregroundStyle(colors.text)
            if link {
                AppGlyph(name: "chevron_right").frame(width: 12, height: 12)
                    .foregroundStyle(colors.muted).accessibilityHidden(true)
            }
        }
        .padding(.horizontal, 10).padding(.vertical, 5)
        .background(colors.raised, in: Capsule())
        .overlay(Capsule().stroke((offline ? colors.line : colors.accent.opacity(0.45)), lineWidth: 1))
    }

    @ViewBuilder private var statusBadge: some View {
        if player.downloads != nil && activeCategory != .storage {
            Button { openCategory(.storage) } label: {
                statusChip(link: true)
                    .frame(minWidth: 44, minHeight: 44)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(Text(statusText + " · " + language.settingsLabels.storage))
            .accessibilityIdentifier("settings-storage-shortcut")
        } else {
            statusChip(link: false)
        }
    }

    @ViewBuilder private func directoryHeading(_ title: String, showStatus: Bool) -> some View {
        let heading = Text(title).font(.title.bold()).foregroundStyle(colors.accent)
            .accessibilityAddTraits(.isHeader)
        if showStatus {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) {
                    heading
                    Spacer(minLength: 0)
                    statusBadge
                }
                VStack(alignment: .leading, spacing: 6) {
                    heading
                    statusBadge
                }
            }
        } else {
            heading
        }
    }

    @ViewBuilder
    private var libraryDisplaySection: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text("Library display")
                .font(.subheadline.weight(.bold))
                .foregroundStyle(colors.accent)
                .padding(.leading, 4)
                .accessibilityAddTraits(.isHeader)
            VStack(alignment: .leading, spacing: 4) {
                Toggle("Codec badges on library cards", isOn: $showCodecBadges)
                    .font(.body.weight(.semibold))
                Text("Show subtle format pills (FLAC, ALAC, 24-bit, MP3) on album cards and headers.")
                    .font(.caption)
                    .foregroundStyle(colors.muted)
            }
            .padding(14)
            .phoneSurface(colors.surface, in: RoundedRectangle(cornerRadius: 14))
        }
        .padding(.top, 18)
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
        let cards = categoryCards(data: data, labels: labels)
        let gridColumns = Array(repeating: GridItem(.flexible(), spacing: 10, alignment: .top),
                                count: dynamicTypeSize.isAccessibilitySize ? 1 : 2)
        ScrollView {
            VStack(alignment: .leading, spacing: 0) {
                if let current = activeCategory, !(fixedCategory == nil && isSearching) {
                    DirectorySettingsHeader(title: language[.settings], back: closeCategory) { profileAvatar }
                    directoryHeading(categoryTitle(current, labels: labels), showStatus: current == .storage)
                        .padding(.bottom, 4)
                    switch current {
                    case .playback:
                        section(labels.playback, rows: data.audioCore)
                        section(language[.signalProcessing], rows: data.audioProcessing)
                    case .appearance:
                        section(labels.appearance, rows: data.appearanceTheme)
                        libraryDisplaySection
                    case .layouts:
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
                    case .account:
                        section(labels.account, rows: data.account)
                    case .app:
                        section(labels.app, rows: data.app)
                    case .server:
                        permissionStatus
                        section("Server administration", rows: data.server)
                    }
                } else {
                    DirectorySettingsHeader(title: language[.back], back: back) { profileAvatar }
                    if !isSearching { navigation }
                    directoryHeading(language[.settings], showStatus: true)
                        .padding(.bottom, 10)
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
                        LazyVGrid(columns: gridColumns, spacing: 10) {
                            ForEach(cards) { card in
                                categoryCard(card)
                            }
                        }
                        .padding(.top, 14)
                        if access == .failed || (permissions > 0 && access == .checking) {
                            permissionStatus
                        }
                    }
                }
            }.padding(.bottom, 24)
        }.foregroundStyle(colors.text).buttonStyle(.plain).scrollDismissesKeyboard(.interactively)
        .onAppear {
            if fixedCategory == nil && onOpenCategory == nil && tab == .storage && category == nil {
                category = .storage
            }
            session.updateRouteNetwork(ServerRouteNetwork(connection: prefs.currentConnection))
            routeState = session.routeState
        }
        .onChange(of: prefs.currentConnection) { next in
            session.updateRouteNetwork(ServerRouteNetwork(connection: next))
            routeState = session.routeState
        }
        .task(id: AvatarCheck(server: session.connectedAddress, offline: offline, revision: profileRevision)) {
            guard !offline else {
                headerProfile = nil
                headerPhoto = nil
                return
            }
            do {
                let current = try await session.accountProfile()
                try Task.checkCancellation()
                headerProfile = current
                if current.hasPhoto, let data = try await session.profilePhoto(current) {
                    let prepared = try await PortraitFiles.shared.prepare(data, square: true)
                    try Task.checkCancellation()
                    headerPhoto = prepared
                } else {
                    headerPhoto = nil
                }
            } catch {
                // Keep fallback initials or icon if profile or photo fetch fails.
            }
        }
        .task(id: permissionCheck) { [check = permissionCheck] in
            permissionResult = nil
            guard !check.offline else { tool = nil; return }
            let result: ServerPermissionCheck.Access
            do {
                result = try await session.isServerAdmin() ? .allowed : .restricted
            } catch {
                result = .failed
            }
            guard !Task.isCancelled else { return }
            permissionResult = (check, result)
            if result != .allowed { tool = nil }
        }
        .sheet(item: $tool, onDismiss: { permissions += 1 }) { item in
            if admin {
                if item == .releases || item == .editions {
                    ReleasePreferencesScreen(session: session, editions: item == .editions)
                } else {
                    AdminScreen(session: session, page: item)
                }
            } else {
                permissionStatus.padding()
            }
        }
        .sheet(item: $page) { item in
            if item == .diagnostics {
                DeviceDiagnostics(player: player, offline: offline).id(ObjectIdentifier(player))
            } else {
                AppPageSheet(page: item, session: session, offline: offline, admin: admin)
            }
        }
        .sheet(isPresented: $showServerQR) {
            if let address = session.serverQRAddress {
                VStack(spacing: 18) {
                    Text("Server address").font(.headline)
                    if let image = linkQR(address) {
                        Image(uiImage: image).interpolation(.none).resizable().scaledToFit()
                            .padding(20).background(.white).frame(maxWidth: 380)
                            .accessibilityLabel("Server address QR code")
                    }
                    Text(address)
                        .font(.footnote.monospaced())
                        .multilineTextAlignment(.center)
                    Text("Only the address is shared. Sign in on the other device.")
                        .font(.subheadline)
                        .foregroundStyle(colors.muted)
                        .multilineTextAlignment(.center)
                    Button("Close") { showServerQR = false }.listeningSecondary()
                }
                .padding(24)
                .listeningSheetSurface()
            }
        }
        .adaptiveSheet(isPresented: $showServerConnection, onDismiss: { routeState = session.routeState }) {
            ServerConnectionSettings(session: session, prefs: prefs, offline: offline)
        }
        .adaptiveSheet(isPresented: $showAudioDsp) {
            AudioDspSettingsScreen(player: player, prefs: prefs)
        }
    }
}
#endif

