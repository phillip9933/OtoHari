#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

struct MissingLoudnessSetting: View {
    @Environment(\.appLanguage) private var language
    let player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Toggle(language[.measureMissingLoudness], isOn: Binding(
                get: { prefs.measureMissingLoudness }, set: player.setMeasureMissingLoudness
            ))
            Text(language[.measureMissingLoudnessHint])
                .font(.footnote)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
        .disabled(!prefs.hasListener)
    }
}

func speedLabel(_ rate: Float) -> String {
    String(format: "%g×", Double(rate))
}

struct PlaybackSpeed: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    var menuRow = false
    #if os(iOS)
    @Environment(\.listeningColors) private var colors
    #endif
    @State private var open = false
    @FocusState private var focus: Float?

    var body: some View {
        #if os(iOS)
        Group {
            if menuRow {
                Button { open = true } label: {
                    HStack(spacing: 14) {
                        AppGlyph(name: "gauge").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                        Text(language[.speed]).foregroundStyle(colors.text).multilineTextAlignment(.leading)
                        Spacer(minLength: 8)
                        Text(speedLabel(player.speed)).font(.subheadline.monospacedDigit()).foregroundStyle(colors.muted)
                    }
                    .padding(.horizontal, 12)
                    .frame(maxWidth: .infinity, minHeight: 46, alignment: .leading)
                    .contentShape(Rectangle())
                }.buttonStyle(.plain)
            } else {
                Button { open = true } label: {
                    HStack(spacing: 8) {
                        AppGlyph(name: "gauge").frame(width: 16, height: 16)
                        Text(language[.speed] + " · " + speedLabel(player.speed))
                    }
                }.listeningSecondary()
            }
        }
        .sheet(isPresented: $open) {
            VStack(spacing: 8) {
                HStack {
                    Text(language[.speed]).font(.title2.bold())
                        .frame(maxWidth: .infinity, alignment: .leading)
                    PhoneAlbumButton(label: language[.close], icon: "x") { open = false }
                }
                ScrollViewReader { proxy in
                    ScrollView {
                        VStack(spacing: 0) {
                            ForEach(LibraryPlayer.speeds, id: \.self) { rate in
                                let selected = player.speed == rate
                                Button {
                                    player.setSpeed(rate)
                                    open = false
                                } label: {
                                    HStack {
                                        Text(speedLabel(rate) + (rate == 1 ? " · Normal" : ""))
                                            .monospacedDigit().foregroundStyle(colors.text)
                                        Spacer()
                                        if selected {
                                            AppGlyph(name: "check").frame(width: 18, height: 18)
                                                .foregroundStyle(colors.accent).accessibilityHidden(true)
                                        }
                                    }.padding(.horizontal, 12).frame(minHeight: 48).contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .accessibilityAddTraits(selected ? .isSelected : [])
                                .id(rate)
                            }
                        }
                        .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 14))
                    }
                    .onAppear { proxy.scrollTo(player.speed, anchor: .center) }
                }
            }.padding().listeningSheetSurface().presentationDragIndicator(.visible)
        }
        #else
        Button(language[.speed] + " · " + speedLabel(player.speed)) { open = true }
            .sheet(isPresented: $open) {
                VStack(spacing: television ? 24 : 12) {
                    Text(language[.speed]).font(.headline)
                    ScrollViewReader { proxy in
                        ScrollView {
                            VStack(spacing: television ? 22 : 8) {
                                ForEach(LibraryPlayer.speeds, id: \.self) { rate in
                                    let selected = player.speed == rate
                                    let label = speedLabel(rate) + (rate == 1 ? " · Normal" : "")
                                    Button {
                                        player.setSpeed(rate)
                                        open = false
                                    } label: {
                                        Text((selected ? "✓  " : "") + label)
                                            .frame(minWidth: 120, minHeight: 44)
                                    }
                                    .accessibilityLabel(Text(label))
                                    .accessibilityAddTraits(selected ? .isSelected : [])
                                    .id(rate).focused($focus, equals: rate)
                                }
                            }.padding()
                        }
                        .task {
                            proxy.scrollTo(player.speed, anchor: .center)
                            await Task.yield()
                            if television && !Task.isCancelled { focus = player.speed }
                        }
                    }
                    Button(language[.cancel]) { open = false }
                }.padding().listeningSheetSurface()
            }
        #endif
    }
}

private struct StreamingStatus: View {
    let session: DroppedNeedle.LibrarySession
    let route: DeviceReport.Connection
    let signOut: () -> Void
    @State private var attempt = 0
    @State private var conversion = ""

    private var connection: String {
        switch route {
        case .wifi: return "Connection · Wi-Fi"
        case .ethernet: return "Connection · Ethernet"
        case .cellular: return "Connection · Cellular"
        case .offline: return "Connection · Offline"
        case .other: return "Connection · Other network"
        case .unknown: return "Connection · Unknown"
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(connection).foregroundStyle(.secondary)
            if session.routeState.lanURL != nil {
                Text("Server route · " + session.routeState.badgeTitle).foregroundStyle(.secondary)
            }
            switch conversion {
            case "on": Text("DN can convert streams for both profiles.")
            case "off": Text("Conversion is off in DN. Original files will play until conversion is enabled in Connect Apps.")
            case "unavailable": Text("DN can’t use FFmpeg. Original files can still play.")
            case "": Text("Checking server conversion…")
            default: Text("Couldn’t check server conversion support.")
            }
            if !conversion.isEmpty && conversion != "on" {
                Button("Check conversion again") { conversion = ""; attempt += 1 }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
            }
        }
        .task(id: attempt) {
            do {
                let value = try await session.conversionState()
                guard !Task.isCancelled else { return }
                conversion = value.isEmpty ? "unknown" : value
            } catch DNError.signedOut { if !Task.isCancelled { signOut() } }
            catch { if !Task.isCancelled { conversion = "unknown" } }
        }
    }
}

struct PlaybackSettings: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let automaticLayout: LayoutTarget
    let back: () -> Void
    let signOut: () -> Void
    let editGrid: (LayoutTarget) -> Void
    let history: () -> Void
    let navigate: (Destination?) -> Void
    let layoutEditor: ((Destination) -> Void)?
    let downloadOptions: (() -> Void)?
    var swipeBack = false
    @Binding var selected: SettingsTopic?
    @Binding var settingsTab: SettingsTab
    @Environment(\.listeningColors) private var settingsColors
    @State private var confirm = false
    @State private var profile = false
    #if os(iOS)
    private enum SettingsRoute: Hashable {
        case category(SettingsCategory)
        case topic(SettingsTopic)
    }
    @State private var profileRevision = 0
    @State private var navPath: [SettingsRoute] = []
    #endif
    @State private var access = false
    @State private var listening = false
    @State private var editingMini = false
    @State private var mediaOpen = false
    @State private var serverConnection = false
    @State private var audioDsp = false

    private var layoutTarget: LayoutTarget { prefs.layoutOverride ?? automaticLayout }

    @AppStorage("interface.language") private var overrideCode = ""
    @AppStorage(CodecBadgeFormatter.preferenceKey) private var showCodecBadges = false
    @State private var query = ""
    @FocusState private var searching: Bool

    private var signOutPrompt: String {
        if player.downloads == nil { return "Sign out on this device?" }
        return "Remove this sign-in’s downloads, pending listens and unsynced song changes, then sign out?"
    }

    private func clearSearch() {
        query = ""
        searching = television
    }

    private func topics(_ search: String) -> Set<SettingsTopic> {
        SettingsTopic.matching(search, downloads: player.downloads != nil,
                               online: !prefs.offlineOnly, cache: session.viewedMedia != nil,
                               listener: prefs.hasListener, history: player.offlineHistory != nil)
            .subtracting(television ? [.buttonStyle, .lockScreen, .car] : [])
    }

    var body: some View {
        content
    }

    #if os(iOS)
    private func pushCategory(_ next: SettingsCategory) {
        if !navPath.contains(.category(next)) {
            navPath.append(.category(next))
        }
    }

    private func popCategory() {
        if let last = navPath.last, case .category = last {
            navPath.removeLast()
        }
    }

    private func popTopic() {
        if let last = navPath.last, case .topic = last {
            navPath.removeLast()
        }
        selected = nil
    }

    private func select(_ topic: SettingsTopic) {
        switch topic {
        case .profile: profile = true
        case .devices: access = true
        case .listening: listening = true
        case .discover: history()
        case .layout: editGrid(layoutTarget)
        default:
            selected = topic
            if navPath.last != .topic(topic) {
                navPath.append(.topic(topic))
            }
        }
    }

    private func topicDetail(_ topic: SettingsTopic) -> some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                PhoneSettingsHeader(title: language[.settings], back: popTopic)
                if topic == .speed {
                    Text(language[.playbackOptions])
                        .font(.title2.bold()).foregroundStyle(.tint)
                    StoragePanel { controls(for: .speed) }
                    StoragePanel { controls(for: .playQueue) }
                    StoragePanel { controls(for: .screen) }
                    if player.downloads != nil { controls(for: .offline) }
                } else {
                    controls(for: topic)
                }
            }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 24)
        }
    }

    // The directory remains visible underneath an interactive pop. Only the
    // pushed route renders a category, and both views share the same pop policy
    // because SwiftUI can refresh either one during navigation.
    private var navigationAvailable: Bool {
        !confirm && !profile && !access && !listening
    }

    private var canSwipeBack: Bool { !navPath.isEmpty && navigationAvailable }

    private var directory: some View {
        PhoneSettingsDirectory(session: session, player: player, query: $query, tab: $settingsTab,
            profileRevision: profileRevision,
            offline: prefs.offlineOnly || session.offlineOnly,
            matches: topics(query), back: back, navigate: navigate, layoutEditor: layoutEditor,
            downloadOptions: downloadOptions, signOut: { confirm = true }, open: select,
            onOpenCategory: pushCategory)
    }

    @ViewBuilder private var content: some View {
        NavigationStack(path: $navPath) {
            directory
                .padding(.horizontal, 14)
                .padding(.top, 12)
                .background(settingsColors.canvas.ignoresSafeArea())
                .toolbar(.hidden, for: .navigationBar)
                .settingsEdgeBack(enabled: swipeBack && navPath.isEmpty && navigationAvailable, root: true, back: back)
                .interactivePop(enabled: canSwipeBack)
                .navigationDestination(for: SettingsRoute.self) { route in
                    Group {
                        switch route {
                        case .category(let cat):
                            PhoneSettingsDirectory(
                                session: session,
                                player: player,
                                query: $query,
                                tab: $settingsTab,
                                profileRevision: profileRevision,
                                offline: prefs.offlineOnly || session.offlineOnly,
                                matches: topics(query),
                                back: popCategory,
                                navigate: navigate,
                                layoutEditor: layoutEditor,
                                downloadOptions: downloadOptions,
                                signOut: { confirm = true },
                                open: select,
                                fixedCategory: cat,
                                onOpenCategory: pushCategory
                            )
                        case .topic(let topic):
                            topicDetail(topic)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.top, 12)
                    .background(settingsColors.canvas.ignoresSafeArea())
                    .toolbar(.hidden, for: .navigationBar)
                    .settingsEdgeBack(enabled: swipeBack && canSwipeBack && navPath.last == route) {
                        guard canSwipeBack, navPath.last == route else { return }
                        switch route {
                        case .category: popCategory()
                        case .topic: popTopic()
                        }
                    }
                    .interactivePop(enabled: canSwipeBack)
                }
        }
        .background(settingsColors.canvas.ignoresSafeArea())
        .onAppear {
            let valid = selected.flatMap { topics("").contains($0) ? $0 : nil }
            if let valid {
                if navPath.last != .topic(valid) {
                    var t = Transaction(); t.disablesAnimations = true
                    withTransaction(t) { navPath = [.topic(valid)] }
                }
            } else if settingsTab == .storage && navPath.isEmpty {
                var t = Transaction(); t.disablesAnimations = true
                withTransaction(t) { navPath = [.category(.storage)] }
            }
        }
        .onChange(of: selected) { next in
            if let next, topics("").contains(next) {
                if navPath.last != .topic(next) {
                    navPath.append(.topic(next))
                }
            } else {
                navPath.removeAll { if case .topic = $0 { return true }; return false }
            }
        }
        .onChange(of: navPath) { next in
            let currentTopic = next.compactMap { route -> SettingsTopic? in
                if case .topic(let t) = route { return t }
                return nil
            }.last
            if selected != currentTopic { selected = currentTopic }
            let currentCategory = next.compactMap { route -> SettingsCategory? in
                if case .category(let c) = route { return c }
                return nil
            }.last
            let tab: SettingsTab = currentCategory == .storage ? .storage : .audio
            if settingsTab != tab { settingsTab = tab }
        }
        .modalDialog(signOutPrompt, isPresented: $confirm) {
            Button(language[.signOut], role: .destructive, action: signOut)
            Button(language[.cancel], role: .cancel) {}
        }
        .adaptiveSheet(isPresented: $profile, onDismiss: { profileRevision += 1 }) {
            AccountProfileScreen(session: session, expired: signOut)
        }
        .adaptiveSheet(isPresented: $access) { AccountAccess(session: session, handoff: player.handoff, expired: signOut) }
        .adaptiveSheet(isPresented: $listening) { ListeningSettings(session: session, expired: signOut) }
    }
    #else
    private var content: some View {
        let matches = topics(query)
        let labels = language.settingsLabels
        let words = query.split(whereSeparator: { $0.isWhitespace }).map(String.init)
        let links: [(destination: Destination, title: String)] = [
            (.home, labels.home), (.collection, labels.library), (.discover, labels.discover)
        ]
        let layouts = links.filter { link in
            layoutEditor != nil && (link.destination != .discover || !(prefs.offlineOnly || session.offlineOnly))
                && words.allSatisfy { link.title.localizedCaseInsensitiveContains($0) }
        }
        return ScrollView {
            VStack(alignment: .leading, spacing: television ? 30 : 18) {
                HStack {
                    Button(language[.back], action: back)
                    Spacer()
                    Button(language[.signOut]) { confirm = true }
                        .modalDialog(signOutPrompt, isPresented: $confirm) {
                            Button(language[.signOut], role: .destructive, action: signOut)
                            Button(language[.cancel], role: .cancel) {}
                        }
                }
                HStack {
                    TextField(language[.searchSettings], text: $query)
                        .focused($searching)
                        .onChange(of: query) { value in
                            if value.count > 160 { query = String(value.prefix(160)) }
                        }
                    if !query.isEmpty {
                        Button(language[.clear], action: clearSearch).accessibilityLabel(Text(language[.clearSearch]))
                    }
                }
                ForEach(layouts.indices, id: \.self) { index in
                    let link = layouts[index]
                    Button(link.title) { layoutEditor?(link.destination) }
                }
                let dspMatch = words.allSatisfy {
                    "Audio DSP & Headroom crossfeed mono downmix balance preamp replaygain clipping limiter skip silence".localizedCaseInsensitiveContains($0)
                }
                let routeMatch = words.allSatisfy {
                    "Server connection dual url lan wan local remote auto switching proxy".localizedCaseInsensitiveContains($0)
                }
                if matches.isEmpty && layouts.isEmpty && !routeMatch && !dspMatch {
                    Text(language[.empty]).foregroundStyle(.secondary)
                }
                ForEach(SettingsTopic.allCases.filter { matches.contains($0) }, id: \.self) { topic in
                    controls(for: topic)
                }
                if dspMatch {
                    Button("Audio DSP & Headroom · " + prefs.sound.dspSettingsSummary) { audioDsp = true }
                        .fullScreenCover(isPresented: $audioDsp) {
                            AudioDspSettingsScreen(player: player, prefs: prefs)
                        }
                }
                if routeMatch {
                    Button("Server connection · " + session.routeState.badgeTitle) { serverConnection = true }
                        .fullScreenCover(isPresented: $serverConnection) {
                            ServerConnectionSettings(session: session, prefs: prefs, offline: prefs.offlineOnly || session.offlineOnly)
                        }
                }
            }.padding(television ? 36 : 6)
        }.onExitCommand(perform: query.isEmpty ? nil : clearSearch)
    }
    #endif

    @ViewBuilder private func controls(for topic: SettingsTopic) -> some View {
        switch topic {
        case .language:
            #if os(iOS)
            PhoneLanguageSettings(code: $overrideCode)
            #else
            Text(language[.language]).font(.title2.bold()).foregroundStyle(.tint)
            choices([nil] + AppLanguage.allCases.map { Optional($0) }, AppLanguage(rawValue: overrideCode),
                    label: { $0?.title ?? language[.system] }, set: { overrideCode = $0?.rawValue ?? "" })
            #endif
        case .offline:
            #if os(iOS)
            StoragePanel {
                Toggle(language[.offline], isOn: Binding(get: { prefs.offlineOnly }, set: player.setOfflineOnly))
                Text("Only play music saved on this device. Turning this on pauses playback and transfers.").foregroundStyle(.secondary)
            }
            #else
            Toggle(language[.offline], isOn: Binding(get: { prefs.offlineOnly }, set: player.setOfflineOnly))
            Text("Play only downloaded songs. Turning this on pauses playback and stops current transfers. Pending listens and song edits wait until you go online.")
                .foregroundStyle(.secondary)
            #endif
        case .volume:
            #if os(iOS)
            Text(language == .en ? "Cast audio and volume" : language[.volume]).font(.title2.bold()).foregroundStyle(.tint)
            PhoneCastControls(player: player, prefs: prefs)
            Divider()
            OutputProfiles(player: player, prefs: prefs, offline: prefs.offlineOnly || session.offlineOnly)
            #else
            AudioOutput(player: player)
            PlayerVolume(player: player)
            #endif
        case .profile:
            Button(language[.profile] + " · DN") { profile = true }
                .adaptiveSheet(isPresented: $profile) {
                    AccountProfileScreen(session: session, expired: signOut)
                }
        case .devices:
            Button(language[.devices] + " · DN") { access = true }
                .adaptiveSheet(isPresented: $access) {
                    AccountAccess(session: session, handoff: player.handoff, expired: signOut)
                }
        case .listening:
            Button(language[.listening] + " · DN") { listening = true }
                .adaptiveSheet(isPresented: $listening) {
                    ListeningSettings(session: session, expired: signOut)
                }
        case .discover:
            Button(language[.discoverHistory] + " · DN", action: history)
        case .screen:
            ScreenSetting()
        case .cache:
            if let cache = session.viewedMedia {
                if television {
                    Button(mediaOpen ? language[.close] + " · " + language[.cache] : language[.cache]) { mediaOpen.toggle() }
                } else {
                    #if os(iOS)
                    Text(language == .en ? "Device storage" : language[.cache]).font(.largeTitle.bold()).foregroundStyle(.tint)
                    if let store = player.downloads { DeviceStorage(store: store) { navigate(.downloads) } }
                    #endif
                }
                if !television || mediaOpen {
                    if television {
                        Text("Keep recently viewed artwork and lyrics on this device. Clearing them leaves downloads intact.")
                            .foregroundStyle(.secondary)
                    }
                    ForEach(ViewedKind.allCases, id: \.self) { kind in
                        MediaLimit(session: session, cache: cache, kind: kind, expired: signOut)
                    }
                }
            }
        case .theme:
            ThemeSettings(session: session, prefs: prefs, expired: signOut)
            #if os(iOS)
            StoragePanel {
                Toggle("Codec badges on library cards", isOn: $showCodecBadges)
                Text("Show subtle format pills (FLAC, ALAC, 24-bit, MP3) on album cards and headers.")
                    .font(.caption).foregroundStyle(.secondary)
            }
            #else
            Toggle("Codec badges on library cards", isOn: $showCodecBadges)
            Text("Show subtle format pills (FLAC, ALAC, 24-bit, MP3) on album cards and headers.")
                .font(.caption).foregroundStyle(.secondary)
            #endif
        case .start:
            #if os(iOS)
            PhoneNavigationSettings(prefs: prefs, downloads: player.downloads != nil)
            #else
            Text(language[.start]).font(.title2.bold()).foregroundStyle(.tint)
            choices(StartScreen.allCases, prefs.startScreen, label: { $0.title }, set: prefs.setStartScreen)
            if prefs.startScreen == .automatic {
                Text(television ? "Open Home." : "Open Home or your downloaded library when offline.").foregroundStyle(.secondary)
            } else if prefs.startScreen == .player {
                Text("Open the saved queue paused, or Library when empty.").foregroundStyle(.secondary)
            }
            #endif
        case .layout:
            Text(language[.layout]).font(.title2.bold()).foregroundStyle(.tint)
            Button("Edit " + layoutTarget.title) { editGrid(layoutTarget) }
        case .lockScreen:
            #if os(iOS)
            PhoneLockScreenSettings(player: player)
            #else
            EmptyView()
            #endif
        case .mini:
            #if os(iOS)
            PhoneMiniSettings(prefs: prefs)
            #else
            Button(editingMini ? language[.close] + " · " + language[.mini] : language[.mini]) { editingMini.toggle() }
            if editingMini { miniSettings }
            #endif
        case .speed:
            Text(language[.speed]).font(.headline)
            settingChoices(language[.speed], LibraryPlayer.speeds, player.speed, label: speedLabel, set: player.setSpeed)
        case .buttonStyle:
            #if os(iOS)
            Text(language[.buttonStyle]).font(.title2.bold()).foregroundStyle(.tint)
            PhoneInterfaceSettings(prefs: prefs)
            #else
            EmptyView()
            #endif
        case .car:
            #if os(iOS)
            PhoneCarSettings(prefs: prefs, downloads: player.downloads != nil)
            #else
            EmptyView()
            #endif
        case .playQueue:
            if television { Text(language[.playQueue]).font(.title2.bold()).foregroundStyle(.tint) }
            Toggle(language[.queueAutoplay], isOn: Binding(get: { prefs.autoplay }, set: player.setAutoplay))
            Text(language[.autoplayExplanation])
                .foregroundStyle(.secondary)
        case .fades:
            FadeControls(player: player, prefs: prefs, id: nil)
        case .gain:
            gainControls
        case .equalizer:
            equalizerControls
        case .history:
            if let history = player.offlineHistory { HistorySettings(history: history) }
        case .quality:
            streamingControls
        }
    }

    @ViewBuilder private var streamingControls: some View {
        Text(language[.quality]).font(.title2.bold()).foregroundStyle(.tint)
        Text("Direct play keeps the original file. Turn on transcoding to reduce data use for new streams.")
            .foregroundStyle(.secondary)
        profile(language[.wifi], prefs.wifi, cellular: false)
        profile(television ? language[.networks] : language[.mobile], prefs.cellular, cellular: true)
        if prefs.offlineOnly || session.offlineOnly {
            Text("Offline mode is on. Stream settings apply when you reconnect.").foregroundStyle(.secondary)
        } else {
            StreamingStatus(session: session, route: prefs.currentConnection, signOut: signOut)
        }
        if prefs.wifi.codec == .opus || prefs.cellular.codec == .opus {
            Text("Opus uses MP3 on devices without Ogg Opus playback.").foregroundStyle(.secondary)
        }
        Text("Download quality is set separately.").foregroundStyle(.secondary)
    }

    private func updateMini(_ edit: (inout MiniLayout) -> Void) {
        var value = prefs.mini
        edit(&value)
        prefs.setMini(value)
    }

    private var miniSettings: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 12) {
            Text("For this listener on this device").foregroundStyle(.secondary)
            Toggle("Cover art", isOn: Binding(get: { prefs.mini.artwork },
                set: { flag in updateMini { $0.artwork = flag } }))
            Toggle("Track progress", isOn: Binding(get: { prefs.mini.progress },
                set: { flag in updateMini { $0.progress = flag } }))
            Text("Second line")
            choices(MiniText.allCases, prefs.mini.secondary, label: { $0.title }) { text in
                updateMini { $0.secondary = text }
            }
            Text("Before Play/Pause")
            choices(MiniButton.allCases, prefs.mini.before, label: { $0.title }) { button in
                updateMini { $0.place(left: true, button: button) }
            }
            Text("After Play/Pause")
            choices(MiniButton.allCases, prefs.mini.after, label: { $0.title }) { button in
                updateMini { $0.place(left: false, button: button) }
            }
            Button("Reset mini-player") { prefs.setMini(MiniLayout()) }
        }
    }

    @State private var editingBands = false

    @ViewBuilder private var gainControls: some View {
        let sound = prefs.equalizer.curve
        Text(language[.gain]).font(.title2.bold()).foregroundStyle(.tint)
        Text("Balance track volume or preserve differences within an album.").foregroundStyle(.secondary)
        settingChoices(language[.gain], ReplayGain.allCases, sound.gain, label: { $0.rawValue }, set: player.setReplayGain)
        if sound.gain == .track { MissingLoudnessSetting(player: player, prefs: prefs) }
        Button("Audio DSP & Headroom · " + prefs.sound.dspSettingsSummary) { audioDsp = true }
            #if os(iOS)
            .listeningSecondary()
            #endif
            .adaptiveSheet(isPresented: $audioDsp) {
                AudioDspSettingsScreen(player: player, prefs: prefs)
            }
    }

    @ViewBuilder private var equalizerControls: some View {
        let eq = prefs.equalizer
        #if os(iOS)
        Text(language[.signalEqualizer]).font(.title2.bold()).foregroundStyle(.tint)
        #endif
        if prefs.hasListener {
            Text(television ? language[.preset] : "Music preset").font(.headline).foregroundStyle(.tint)
            Text("Start here for a quick change to the sound. This preset follows you across outputs.")
                .font(.footnote).foregroundStyle(.secondary)
            settingChoices(language[.preset], OtoHariIntentCommand.musicPresets, eq.music ?? "Off", label: { $0 }) { name in
                player.setMusicPreset(name == "Off" ? nil : name)
            }
        }
        #if os(tvOS)
        Text(language[.equalizer]).font(.headline).foregroundStyle(.tint)
        if let output = eq.output {
            Text(output.name).font(.headline)
            if !output.format.isEmpty { Text(output.format).foregroundStyle(.secondary) }
            if output.external {
                Text("The AirPlay receiver controls this output.").foregroundStyle(.secondary)
            } else {
                Toggle("Use separate EQ", isOn: Binding(get: { eq.assigned },
                    set: { player.setOutputProfile(output, enabled: $0) }))
            }
        } else {
            Text("Shared default").font(.headline).foregroundStyle(.tint)
            Text("Start playback to tune a specific output. Until then, edits apply to the shared curve.")
                .font(.footnote).foregroundStyle(.secondary)
        }
        if eq.output?.external != true { outputControls(eq).id(eq.output) }
        #else
        Divider()
        OutputProfiles(player: player, prefs: prefs, offline: prefs.offlineOnly || session.offlineOnly)
        Divider()
        if prefs.hasListener && eq.output?.external != true {
            if eq.headphone == nil { PeakProfile(prefs: prefs, player: player) }
            else {
                Text("Remove headphone correction to use your manual parametric profile on this output.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
        }
        #endif
    }

    #if os(tvOS)
    @ViewBuilder private func outputControls(_ eq: Equalization) -> some View {
        let sound = eq.curve
        Toggle(television ? language[.equalizer] : "10-band EQ", isOn: Binding(get: { sound.enabled }, set: { enabled in
            var value = sound
            value.enabled = enabled
            player.setOutputCurve(eq, value)
        }))
        if sound.enabled {
            if eq.music != nil {
                Text("Both curves are combined with headroom for boosts.").foregroundStyle(.secondary)
            }
            let presets = SoundSettings.presets
            let selected = presets.firstIndex { $0.levels == sound.levels } ?? -1
            if television { Text(selected < 0 ? "Custom" : presets[selected].name).foregroundStyle(.tint) }
            else { Text("Output preset") }
            let options = selected < 0 && !television ? [-1] + Array(presets.indices) : Array(presets.indices)
            settingChoices("Output preset", options, selected, label: { $0 < 0 ? "Custom" : presets[$0].name }) { index in
                guard presets.indices.contains(index) else { return }
                player.setOutputCurve(eq, SoundSettings(gain: sound.gain, enabled: true, levels: presets[index].levels))
            }
            Button(editingBands ? "Hide bands" : "Adjust bands") { editingBands.toggle() }
            if editingBands {
                ForEach(SoundSettings.bands.indices, id: \.self) { band in
                    let name = SoundSettings.bands[band] + " Hz"
                    let level = sound.levels[band]
                    HStack {
                        Text(name)
                        Spacer()
                        Button { adjust(eq, band, -1) } label: { Image(systemName: "minus").frame(minWidth: 44, minHeight: 44) }
                            .accessibilityLabel("Decrease " + name).disabled(level <= -12)
                        Text("\(level) dB").monospacedDigit().foregroundStyle(.tint).frame(minWidth: television ? 130 : 65)
                        Button { adjust(eq, band, 1) } label: { Image(systemName: "plus").frame(minWidth: 44, minHeight: 44) }
                            .accessibilityLabel("Increase " + name).disabled(level >= 12)
                    }
                }
            }
        }
    }

    private func adjust(_ eq: Equalization, _ band: Int, _ delta: Int) {
        var value = eq.curve
        value.adjust(band, by: delta)
        player.setOutputCurve(eq, value)
    }

    #endif

    @ViewBuilder private func profile(_ name: String, _ quality: StreamQuality, cellular: Bool) -> some View {
        QualityProfile(name: name, quality: quality,
                       cellularBuffer: cellular ? Binding(get: { prefs.bufferOnCellular },
                                                          set: { prefs.setBufferOnCellular($0) }) : nil) {
            prefs.set($0, cellular: cellular)
        }
    }
}

struct QualityProfile: View {
    @Environment(\.appLanguage) private var language
    let name: String
    let quality: StreamQuality
    var cellularBuffer: Binding<Bool>? = nil
    let apply: (StreamQuality) -> Void
    @State private var previous: Codec = .mp3

    var body: some View {
        #if os(iOS)
        StoragePanel {
            Toggle(isOn: Binding(get: { quality.codec != .original }, set: { enabled in
                if !enabled { previous = quality.codec }
                apply(StreamQuality(codec: enabled ? previous : .original, kbps: quality.kbps))
            })) {
                VStack(alignment: .leading) {
                    Text(name).font(.headline)
                    Text(language[quality.codec == .original ? .directPlayback : .transcodeAudio]).foregroundStyle(.secondary)
                }
            }.accessibilityLabel(Text(language[.transcodeAudio] + " " + name))
            if quality.codec != .original {
                HStack(alignment: .top, spacing: 10) {
                    VStack(alignment: .leading) {
                        Text(language[.audioFormat]).foregroundStyle(.secondary)
                        settingChoices(name + " · " + language[.audioFormat], [Codec.mp3, .opus], quality.codec, label: { $0.rawValue }) {
                            apply(StreamQuality(codec: $0, kbps: quality.kbps))
                        }
                    }.frame(maxWidth: .infinity)
                    VStack(alignment: .leading) {
                        Text(language[.audioBitrate]).foregroundStyle(.secondary)
                        settingChoices(name + " · " + language[.audioBitrate], StreamQuality.rates, quality.kbps, label: { "\($0) kbps" }) {
                            apply(StreamQuality(codec: quality.codec, kbps: $0))
                        }
                    }.frame(maxWidth: .infinity)
                }
            }
            if let cellularBuffer {
                Divider()
                Toggle(isOn: cellularBuffer) {
                    Text(language[.cellularBuffer]).fixedSize(horizontal: false, vertical: true)
                }
                .accessibilityHint(Text(language[.cellularBufferHint]))
                Text(language[.cellularBufferHint]).font(.footnote).foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        #else
        Text(name).font(.headline)
        settingChoices(name, Codec.allCases, quality.codec, label: { $0.rawValue }) {
            apply(StreamQuality(codec: $0, kbps: quality.kbps))
        }
        if quality.codec != .original {
            Text("Bitrate · \(quality.kbps) kbps").font(.caption).foregroundStyle(.secondary)
            settingChoices("Bitrate", StreamQuality.rates, quality.kbps, label: { String($0) }) {
                apply(StreamQuality(codec: quality.codec, kbps: $0))
            }
        }
        #endif
    }
}

private func settingChoices<T: Hashable>(_ title: String, _ values: [T], _ selected: T,
                                         label: @escaping (T) -> String, set: @escaping (T) -> Void) -> some View {
    #if os(iOS)
    PhoneSettingsChoice(label: title, options: values, selection: Binding(get: { selected }, set: set), name: label)
    #else
    choices(values, selected, label: label, set: set)
    #endif
}

private func choices<T: Hashable>(_ values: [T], _ selected: T, label: @escaping (T) -> String,
                                   set: @escaping (T) -> Void) -> some View {
    ScrollView(.horizontal, showsIndicators: false) {
        HStack(spacing: television ? 28 : 12) {
            ForEach(values, id: \.self) { value in
                Button(label(value)) { set(value) }
                    .frame(minWidth: 44, minHeight: 44)
                    .overlay(alignment: .bottom) {
                        if selected == value { Capsule().fill(.tint).frame(height: 3) }
                    }
                    .accessibilityAddTraits(value == selected ? .isSelected : [])
            }
        }.padding(television ? 16 : 4)
    }
}

private struct MediaLimit: View {
    @Environment(\.appLanguage) private var language
    let session: DroppedNeedle.LibrarySession
    let cache: ViewedMedia
    let kind: ViewedKind
    let expired: () -> Void
    @State private var current: ViewedUsage?
    @State private var pending: Int?
    @State private var busy = false
    @State private var failed = false

    private func apply(_ limit: Int, clear: Bool = false) {
        guard !busy else { return }
        busy = true
        pending = nil
        Task { @MainActor in
            failed = false
            do { try await cache.configure(kind, limitMiB: limit, clear: clear) }
            catch { failed = true }
            current = await cache.usage(kind)
            busy = false
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 10) {
            #if os(iOS)
            Text(kind == .artwork ? "Cover artwork" : kind.rawValue).font(.headline).foregroundStyle(.tint)
            if let usage = current {
                StoragePanel {
                    VStack(alignment: .leading, spacing: 6) {
                        Text(kind.rawValue + " cache limit").font(.subheadline.weight(.medium))
                        PhoneSettingsChoice(
                            label: kind.rawValue + " cache limit",
                            options: kind.limits,
                            selection: Binding(get: { usage.limitMiB }, set: { limit in
                                if limit < usage.limitMiB && usage.bytes > limit * 1048576 { pending = limit }
                                else { apply(limit) }
                            }),
                            name: { $0 == 0 ? "Off" : "\($0) MiB" }
                        ).disabled(busy)
                    }
                    Text("\(usage.count) cached · " + ByteCountFormatter.string(fromByteCount: Int64(usage.bytes), countStyle: .binary))
                        .foregroundStyle(.secondary)
                    if kind == .artwork && !busy && pending == nil && usage.limitMiB > 0 && !session.offlineOnly {
                        ArtistArtworkSync(session: session, cache: cache, expired: expired) {
                            Task { current = await cache.usage(kind) }
                        }
                    }
                    if let limit = pending {
                        let clear = limit == 0 || limit == usage.limitMiB
                        Text(limit == 0 ? "Turn off caching and clear this cache?" :
                             clear ? "Clear cached \(kind.rawValue.lowercased())?" : "Reduce cache to \(limit) MiB and remove older files?")
                        HStack {
                            Button(language[.cancel]) { pending = nil }
                            Button(clear ? language[.clear] : "Reduce", role: .destructive) { apply(limit, clear: clear) }
                        }
                    } else {
                        Button("Clear \(kind.rawValue.lowercased()) cache") { pending = usage.limitMiB }
                            .disabled(busy || (usage.count == 0 && !failed))
                    }
                    if failed { Text("Couldn’t update the cache. Try again.") }
                }
            }
            #else
            Text(kind.rawValue).font(.headline)
            if let current {
                Text("\(current.count) cached · " + ByteCountFormatter.string(fromByteCount: Int64(current.bytes), countStyle: .file))
                    .foregroundStyle(.secondary)
                choices(kind.limits, current.limitMiB, label: { $0 == 0 ? "Off" : "\($0) MB" }) { limit in
                    if limit == 0 && current.count > 0 { pending = 0 } else { apply(limit) }
                }
                if let limit = pending {
                    Text(limit == 0 ? "Turn off caching and clear cached \(kind.rawValue.lowercased())?" : "Clear cached \(kind.rawValue.lowercased())?")
                    HStack {
                        Button(language[.cancel]) { pending = nil }
                        Button(language[.clear], role: .destructive) { apply(limit, clear: true) }
                    }
                } else if current.count > 0 || failed {
                    Button("Clear cached \(kind.rawValue.lowercased())") { pending = current.limitMiB }
                }
                if failed { Text("Couldn’t clear every file. Try again.") }
            }
            #endif
        }.task { current = await cache.usage(kind) }
    }
}

struct FadeControls: View {
    @Environment(\.appLanguage) private var language
    let player: LibraryPlayer
    @ObservedObject var prefs: PlaybackPreferences
    let id: String?
    @State private var expanded = false

    private func label(_ ms: Int) -> String {
        ms == 0 ? language[.motionOff] : ms == 500 ? "0.5 s" : "\(ms / 1000) s"
    }

    private func name(_ mode: SongTransition) -> String {
        switch mode {
        case .inherit: return language[.usePlaybackSettings]
        case .off: return language[.noFades]
        case .custom: return language[.chooseFadeTimes]
        }
    }

    private func song(_ track: String) -> some View {
        let saved = prefs.songFade(track)
        let mode = SongTransition(saved)
        let pair = saved ?? prefs.fades.defaults
        let title = language[.songFades]
        return VStack(alignment: .leading, spacing: television ? 24 : 8) {
            if television {
                Button(title + " · " + name(mode)) { expanded.toggle() }
            } else {
                Text(title).font(.headline)
            }
            if !television || expanded {
                settingChoices(title, SongTransition.allCases, mode, label: name) { selection in
                    if selection != mode {
                        player.setFades(selection.rule(pair), for: track)
                    }
                }
                if mode != .inherit {
                    Text(language[.songFadeHint]).font(.callout).foregroundStyle(.secondary)
                }
                if mode == .custom {
                    // A stable menu needn't redraw when the opposite edge changes.
                    // Read that edge at selection time to avoid undoing the previous edit.
                    row(language[.fadeIn], value: pair.input) { input in
                        guard let latest = prefs.songFade(track), latest.custom else { return }
                        player.setFades(TrackFades(input, latest.output, custom: true), for: track)
                    }
                    row(language[.fadeOut], value: pair.output) { output in
                        guard let latest = prefs.songFade(track), latest.custom else { return }
                        player.setFades(TrackFades(latest.input, output, custom: true), for: track)
                    }
                }
            }
        }.id(track)
    }

    var body: some View {
        if let id {
            if prefs.hasListener && !id.isEmpty && id.count <= 256 { song(id) }
        } else {
            defaults
        }
    }

    private var defaults: some View {
        let pair = prefs.fades.defaults
        let summary = prefs.smartFade > 0 ? language[.smartFades] + " · " + label(prefs.smartFade) :
            pair.enabled ? "\(language[.fadeIn]) \(label(pair.input)) · \(language[.fadeOut]) \(label(pair.output))" : label(0)
        let title = language[.fades]
        return VStack(alignment: .leading, spacing: television ? 24 : 12) {
            if television {
                Button(expanded ? language[.fadeClose] : title + " · " + summary) { expanded.toggle() }
            } else {
                Text(title).font(.largeTitle.bold()).foregroundStyle(.tint)
            }
            if expanded || !television {
                if !television {
                    Toggle(language[.smartFades], isOn: Binding(get: { prefs.smartFade > 0 },
                        set: { player.setSmartFade($0 ? prefs.preferredSmartFade : 0) }))
                    Text(language[.smartFadeGuide])
                        .foregroundStyle(.secondary)
                    if prefs.smartFade > 0 {
                        row(language[.smartFadeMaximum], value: prefs.smartFade,
                            choices: PlaybackPreferences.overlapChoices.filter { $0 > 0 }) { player.setSmartFade($0) }
                        Text(language[.fadeDataHint]).foregroundStyle(.secondary)
                    }
                    Divider()
                    Text(prefs.smartFade > 0 ? language[.fadeFallback] : language[.fadeManual]).font(.headline).foregroundStyle(.tint)
                } else {
                    row(language[.fadeLimitTV], value: prefs.smartFade,
                        choices: PlaybackPreferences.overlapChoices) { player.setSmartFade($0) }
                    Text(language[.smartFadeGuide])
                        .foregroundStyle(.secondary)
                    if prefs.smartFade > 0 {
                        Text(language[.fadeDataHint])
                            .foregroundStyle(.secondary)
                    }
                }
                Text(language[.fadeManualGuide]).foregroundStyle(.secondary)
                row(language[.fadeIn], value: pair.input) {
                    player.setFades(TrackFades($0, prefs.fades.defaults.output), for: nil)
                }
                row(language[.fadeOut], value: pair.output) {
                    player.setFades(TrackFades(prefs.fades.defaults.input, $0), for: nil)
                }
            }
        }
    }

    private func row(_ title: String, value: Int, choices: [Int] = TrackFades.durations, apply: @escaping (Int) -> Void) -> some View {
        VStack(alignment: .leading) {
            Text(title)
            #if os(iOS)
            PhoneSettingsChoice(label: title, options: choices, selection: Binding(get: { value }, set: apply), name: label)
            #else
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 24 : 10) {
                    ForEach(choices, id: \.self) { ms in
                        Button(label(ms)) { apply(ms) }
                            .frame(minWidth: 44, minHeight: 44)
                            .overlay(alignment: .bottom) {
                                if ms == value { Capsule().fill(.tint).frame(height: 3) }
                            }
                            .accessibilityAddTraits(ms == value ? .isSelected : [])
                    }
                }.padding(television ? 16 : 4)
            }
            #endif
        }
    }
}

struct SleepPanel: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    let close: () -> Void

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: television ? 32 : 16) {
                #if os(iOS)
                HStack {
                    Text(language[.timer]).font(.title2.bold())
                        .frame(maxWidth: .infinity, alignment: .leading)
                    PhoneAlbumButton(label: language[.close], icon: "x", action: close)
                }
                PhoneTimerControls(status: player.sleepLabel, cancel: {
                    player.cancelSleep()
                    close()
                }, start: { draft in
                    player.setSleep(draft.count, minutes: draft.minutes, finish: draft.minutes && draft.finish)
                    close()
                })
                #else
                Button(language[.back], action: close)
                TelevisionTimerControls(player: player, applied: close)
                #endif
            }
            .frame(maxWidth: television ? 1060 : 540, alignment: .leading)
            .padding(television ? 44 : 16)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .listeningSheetSurface()
        .onChange(of: player.current == nil) { empty in if empty { close() } }
    }
}

#if os(iOS)
private struct PhoneTimerControls: View {
    @Environment(\.appLanguage) private var language
    @Environment(\.listeningColors) private var colors
    let status: String?
    let cancel: () -> Void
    let start: (SleepDraft) -> Void
    @State private var draft = SleepDraft()

    private func duration(_ value: Int) -> String {
        let key: InterfaceLabel = draft.minutes ? .timerLength : (value == 1 ? .queueOneTrack : .queueManyTracks)
        return language[key].replacingOccurrences(of: "{n}", with: String(value))
    }

    private var readout: some View {
        HStack(spacing: 8) {
            Button { draft.count -= 1 } label: {
                Image(systemName: "minus").frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel(Text(language[.timerDecrease])).disabled(draft.count == 1)
            Text(duration(draft.count))
                .font(.title.bold().monospacedDigit()).foregroundStyle(colors.text)
                .multilineTextAlignment(.center).frame(maxWidth: .infinity)
            Button { draft.count += 1 } label: {
                Image(systemName: "plus").frame(width: 44, height: 44).contentShape(Rectangle())
            }
            .accessibilityLabel(Text(language[.timerIncrease])).disabled(draft.count == draft.limit)
        }
        .buttonStyle(.plain)
    }

    private var presets: some View {
        let options = draft.minutes ? [15, 30, 45, 60, 90] : [1, 2, 3, 5, 10]
        return HStack(spacing: 0) {
            ForEach(options, id: \.self) { value in
                let selected = draft.count == value
                Button { draft.count = value } label: {
                    Text(String(value)).font(.body.monospacedDigit())
                        .fontWeight(selected ? .bold : .regular)
                        .foregroundStyle(selected ? colors.accent : colors.muted)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .overlay(alignment: .bottom) {
                            if selected { Capsule().fill(colors.accent).frame(width: 24, height: 3) }
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text(duration(value)))
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }.dynamicTypeSize(...DynamicTypeSize.accessibility1)
    }

    var body: some View {
        if let status {
            HStack(spacing: 10) {
                AppGlyph(name: "timer").frame(width: 20, height: 20).foregroundStyle(colors.accent)
                Text(status).font(.body.monospacedDigit())
                Spacer(minLength: 0)
                Button(action: cancel) { Text(language[.timerCancel]).frame(minHeight: 44) }
                    .buttonStyle(.plain).foregroundStyle(colors.accent)
            }
            .padding(.horizontal, 12).padding(.vertical, 4)
            .phoneSurface(colors.raised, in: RoundedRectangle(cornerRadius: 12))
        }
        Picker(language[.timer], selection: $draft.minutes) {
            Text(language[.timerMinutes]).tag(true)
            Text(language[.navTracks]).tag(false)
        }
        .pickerStyle(.segmented)
        VStack(spacing: 6) {
            readout
            Slider(value: Binding(get: { Double(draft.count) }, set: { draft.count = Int($0.rounded()) }),
                   in: 1...Double(draft.limit), step: 1)
                .accessibilityLabel(Text(language[.timer]))
                .accessibilityValue(Text(duration(draft.count)))
            presets
        }
        if draft.minutes {
            Toggle(language[.timerFinish], isOn: $draft.finish).toggleStyle(DraftCheckStyle())
        }
        Button { start(draft) } label: {
            Text(language[status == nil ? .timerStart : .timerReplace]).frame(maxWidth: .infinity)
        }.listeningPrimary()
    }
}
#else
private struct TelevisionTimerControls: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    var applied: () -> Void = {}
    @State private var draft = SleepDraft()
    private var minutes: Bool { draft.minutes }
    private var count: Int { draft.count }
    private var units: String { minutes ? "min" : (count == 1 ? "track" : "tracks") }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 22 : 14) {
            Text(language[.timer]).font(.title2.bold()).foregroundStyle(.tint)
            if let status = player.sleepLabel {
                HStack {
                    Text(status)
                    Spacer(minLength: 8)
                    Button("Cancel timer") { player.cancelSleep(); applied() }
                }
            }
            HStack {
                Button(minutes ? "✓ Minutes" : "Minutes") { draft.minutes = true }
                    .accessibilityAddTraits(minutes ? .isSelected : [])
                Button(minutes ? "Tracks" : "✓ Tracks") { draft.minutes = false }
                    .accessibilityAddTraits(minutes ? [] : .isSelected)
            }
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 24 : 8) {
                    ForEach(minutes ? [15, 30, 45, 60, 90] : [1, 2, 3, 5, 10], id: \.self) { value in
                        Button(String(value)) { draft.count = value }
                            .accessibilityAddTraits(count == value ? .isSelected : [])
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityLabel(Text("\(value) " + (minutes ? "minutes" : "tracks")))
                    }
                }.padding(television ? 16 : 0)
            }
            HStack(spacing: 12) {
                Button { draft.count -= 1 } label: { Image(systemName: "minus").frame(minWidth: 36, minHeight: 36) }
                    .accessibilityLabel("Decrease").disabled(count == 1)
                Text("\(count) \(units)").font(.headline.monospacedDigit()).foregroundStyle(.tint)
                Button { draft.count += 1 } label: { Image(systemName: "plus").frame(minWidth: 36, minHeight: 36) }
                    .accessibilityLabel("Increase").disabled(count == draft.limit)
            }
            if minutes { Toggle("Finish last track", isOn: $draft.finish) }
            Button(player.sleepLabel == nil ? "Start timer" : "Replace timer") {
                player.setSleep(count, minutes: minutes, finish: minutes && draft.finish)
                applied()
            }
        }.font(.body)
    }
}

#endif

private struct HistorySettings: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var history: OfflineListening
    @State private var confirm = false

    var body: some View {
        Toggle(language[.history], isOn: Binding(get: { history.enabled }, set: history.setEnabled))
            .disabled(history.busy || !history.ready)
        Text("Send completed offline plays to DroppedNeedle when connected. Turning this off also pauses sending. Pending listens expire after 14 days.")
            .foregroundStyle(.secondary)
        if history.failed { Text("Offline history storage unavailable.") }
        if history.pending > 0 {
            Button("Discard pending listens (\(history.pending))") { confirm = true }
                #if os(iOS)
                .listeningSecondary()
                #endif
                .disabled(history.busy || !history.ready)
                .modalDialog("Discard pending listens?", isPresented: $confirm) {
                    Button("Discard", role: .destructive, action: history.discard)
                }
        }
    }
}

@MainActor
struct ServerConnectionSettings: View {
    let session: DroppedNeedle.LibrarySession
    @ObservedObject var prefs: PlaybackPreferences
    let offline: Bool

    @Environment(\.dismiss) private var dismiss
    @Environment(\.listeningColors) private var colors
    @State private var routeState: ServerRouteState
    @State private var lanDraft: String
    @State private var allowLocalHTTP: Bool
    @State private var ssidsDraft: [String]
    @State private var mode: ServerRouteMode
    @State private var bypassProxyOnLAN: Bool
    @State private var attachProxyOnWAN: Bool
    @State private var testing = false
    @State private var probeResult: ServerRouteProbeResult?
    @State private var errorMessage: String?
    @State private var savedNote: String?
    @State private var confirmClear = false
    @State private var observerID: UUID?

    init(session: DroppedNeedle.LibrarySession, prefs: PlaybackPreferences, offline: Bool) {
        self.session = session
        self.prefs = prefs
        self.offline = offline
        let config = session.routeConfig
        _routeState = State(initialValue: session.routeState)
        _lanDraft = State(initialValue: config.lanURL ?? "")
        _allowLocalHTTP = State(initialValue: config.allowLocalHTTP)
        _ssidsDraft = State(initialValue: config.lanSSIDs)
        _mode = State(initialValue: config.mode)
        _bypassProxyOnLAN = State(initialValue: config.bypassProxyOnLAN)
        _attachProxyOnWAN = State(initialValue: config.attachProxyOnWAN)
    }

    private var connectionLabel: String {
        switch prefs.currentConnection {
        case .wifi: return "Wi-Fi"
        case .ethernet: return "Ethernet"
        case .cellular: return "Cellular"
        case .offline: return "Offline"
        case .other: return "Other network"
        case .unknown: return "Unknown"
        }
    }

    @ViewBuilder
    private func sectionPanel<Content: View>(@ViewBuilder content: @escaping () -> Content) -> some View {
        #if os(iOS)
        StoragePanel(content: content)
        #else
        VStack(alignment: .leading, spacing: 18, content: content)
            .padding(24)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(colors.surface, in: RoundedRectangle(cornerRadius: 16))
        #endif
    }

    var body: some View {
        VStack(alignment: .leading, spacing: television ? 24 : 14) {
            HStack(spacing: 12) {
                PageAction(label: "Back", icon: "arrow_left") { dismiss() }
                Text("Server connection").font(.title2.bold()).foregroundStyle(colors.accent)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
            }

            ScrollView {
                VStack(alignment: .leading, spacing: television ? 22 : 16) {
                    statusPanel
                    routingPanel
                    lanEditorPanel
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.bottom, 24)
            }
            #if os(iOS)
            .scrollDismissesKeyboard(.interactively)
            #endif
        }
        .padding(television ? 44 : 18)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .listeningSheetSurface()
        #if os(tvOS)
        .onExitCommand { dismiss() }
        #endif
        .onAppear {
            session.updateRouteNetwork(ServerRouteNetwork(connection: prefs.currentConnection))
            routeState = session.routeState
            if observerID == nil {
                observerID = session.observeRoute { next in
                    Task { @MainActor in routeState = next }
                }
            }
        }
        .onDisappear {
            if let observerID {
                session.removeRouteObserver(observerID)
                self.observerID = nil
            }
        }
        .onChange(of: prefs.currentConnection) { next in
            session.updateRouteNetwork(ServerRouteNetwork(connection: next))
        }
        .modalDialog("Remove Local (LAN) URL?", isPresented: $confirmClear) {
            Button("Remove LAN URL", role: .destructive) { clearLANURL() }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("The app will connect using only your primary Remote (WAN) URL. Downloads and queues stay intact.")
        }
    }

    private var statusPanel: some View {
        sectionPanel {
            Text("Active route").font(.headline).foregroundStyle(colors.accent)
            HStack {
                Text("Status").foregroundStyle(colors.muted)
                Spacer()
                Text(routeState.badgeTitle).font(.subheadline.weight(.semibold))
                    .foregroundStyle(routeState.activeRoute == .lan ? colors.accent : colors.text)
            }
            HStack(alignment: .top) {
                Text("Active URL").foregroundStyle(colors.muted)
                Spacer(minLength: 12)
                Text(routeState.activeURL.absoluteString)
                    .font(.footnote.monospaced())
                    .multilineTextAlignment(.trailing)
                    .foregroundStyle(colors.text)
            }
            HStack(alignment: .top) {
                Text("Primary (WAN)").foregroundStyle(colors.muted)
                Spacer(minLength: 12)
                Text(routeState.remoteURL.absoluteString)
                    .font(.footnote.monospaced())
                    .multilineTextAlignment(.trailing)
                    .foregroundStyle(colors.muted)
            }
            HStack {
                Text("Network").foregroundStyle(colors.muted)
                Spacer()
                Text(offline ? "Offline mode" : connectionLabel).foregroundStyle(colors.text)
            }
            if session.hasProxyCredentials {
                HStack {
                    Text("Proxy headers").foregroundStyle(colors.muted)
                    Spacer()
                    Text(routeState.usingProxyHeaders ? "Attached" : "Bypassed").foregroundStyle(colors.text)
                }
            }
            if routeState.fallbackActive {
                Text("Local (LAN) URL was unreachable; using Remote (WAN) URL.")
                    .font(.footnote).foregroundStyle(colors.muted)
            }
            if let probeResult {
                let prefix = probeResult.reachable ? "Verified" : "Unreachable"
                let code = probeResult.statusCode.map { " (HTTP \($0))" } ?? ""
                let detail = probeResult.errorMessage.map { " · \($0)" } ?? ""
                Text("\(prefix) \(probeResult.route.rawValue)\(code)\(detail)")
                    .font(.footnote)
                    .foregroundStyle(probeResult.reachable ? colors.accent : .orange)
            } else if let error = routeState.lastError, !error.isEmpty {
                Text(error).font(.footnote).foregroundStyle(colors.muted)
            }
            Button(testing ? "Testing…" : "Test connection") {
                Task { await runProbe() }
            }
            .listeningSecondary()
            .disabled(testing || offline)
        }
    }

    private var routingPanel: some View {
        sectionPanel {
            Text("Switching & proxy").font(.headline).foregroundStyle(colors.accent)
            Toggle("Auto LAN / WAN switching", isOn: Binding(
                get: { mode == .auto },
                set: { enabled in
                    if enabled { mode = .auto }
                    else if mode == .auto { mode = .wan }
                    applyImmediatePolicy()
                }
            ))
            Text("Use Local (LAN) on Wi-Fi or wired networks when reachable, and fall back immediately to Remote (WAN) on cellular or timeout.")
                .font(.footnote).foregroundStyle(colors.muted)

            if mode != .auto {
                let manualOptions: [ServerRouteMode] = [.lan, .wan]
                let selection = Binding<ServerRouteMode>(
                    get: { mode == .lan ? .lan : .wan },
                    set: { next in
                        mode = next
                        applyImmediatePolicy()
                    }
                )
                Text("Manual route").font(.subheadline.weight(.medium))
                #if os(iOS)
                PhoneSettingsChoice(
                    label: "Manual route",
                    options: manualOptions,
                    selection: selection,
                    name: { $0 == .lan ? "LAN only" : "WAN only" }
                )
                #else
                choices(manualOptions, selection.wrappedValue, label: { $0 == .lan ? "LAN only" : "WAN only" }) { next in
                    mode = next
                    applyImmediatePolicy()
                }
                #endif
            }

            Divider()
            Toggle("Bypass proxy headers on LAN", isOn: Binding(
                get: { bypassProxyOnLAN },
                set: { value in
                    bypassProxyOnLAN = value
                    applyImmediatePolicy()
                }
            ))
            Text("Skip Cloudflare Access service headers when routing over LAN.")
                .font(.footnote).foregroundStyle(colors.muted)

            Toggle("Attach proxy headers on WAN", isOn: Binding(
                get: { attachProxyOnWAN },
                set: { value in
                    attachProxyOnWAN = value
                    applyImmediatePolicy()
                }
            ))
            Text(session.hasProxyCredentials
                 ? "Send configured Cloudflare Access service headers on Remote (WAN) requests."
                 : "Applies when Cloudflare Access proxy credentials are configured at sign-in.")
                .font(.footnote).foregroundStyle(colors.muted)
        }
    }

    private var lanEditorPanel: some View {
        sectionPanel {
            Text("Local (LAN) URL").font(.headline).foregroundStyle(colors.accent)
            HStack(spacing: 8) {
                TextField("https://music.local or http://192.168.1.50:8688", text: $lanDraft)
                    .autocorrectionDisabled()
                    .textInputAutocapitalization(.never)
                    #if os(iOS)
                    .keyboardType(.URL)
                    #endif
                    .listeningInput()
                if !lanDraft.isEmpty {
                    Button("Clear") {
                        lanDraft = ""
                        errorMessage = nil
                    }
                    .listeningSecondary()
                }
            }
            Toggle("Allow unencrypted HTTP on LAN", isOn: $allowLocalHTTP)
                #if os(iOS)
                .toggleStyle(DraftCheckStyle())
                #endif
            Text("Use a private IPv4 address (10.x, 172.16–31.x, 192.168.x) or .local name. Proxy tokens are never sent over HTTP.")
                .font(.footnote).foregroundStyle(colors.muted)

            // NWPathMonitor reports transport, not network names. Preserve restrictions from older
            // versions without inviting new ones this build could never match.
            if !ssidsDraft.isEmpty {
                Text("Restricted Wi-Fi networks").font(.subheadline.weight(.medium))
                Text(ssidsDraft.joined(separator: ", ")).foregroundStyle(colors.text)
                Text("This app can’t read Wi-Fi names. Auto uses your remote server on Wi-Fi while this restriction is saved.")
                    .font(.footnote).foregroundStyle(colors.muted)
                Button("Allow any Wi-Fi network") {
                    ssidsDraft = []
                    savedNote = nil
                    errorMessage = nil
                }
                .listeningSecondary()
            } else if !session.routeConfig.lanSSIDs.isEmpty {
                Text("Save LAN settings to allow automatic LAN checks on any Wi-Fi network.")
                    .font(.footnote).foregroundStyle(colors.muted)
            }

            if let errorMessage {
                Text(errorMessage).font(.footnote).foregroundStyle(.orange)
            } else if let savedNote {
                Text(savedNote).font(.footnote).foregroundStyle(colors.accent)
            }

            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) { draftActions }
                VStack(alignment: .leading, spacing: 10) { draftActions }
            }
        }
    }

    @ViewBuilder
    private var draftActions: some View {
        Button("Save LAN settings") { saveDraft() }
            .listeningPrimary()
        if routeState.lanURL != nil {
            Button("Remove LAN URL", role: .destructive) { confirmClear = true }
                .listeningSecondary()
        }
    }

    private func applyImmediatePolicy() {
        var next = session.routeConfig
        next.mode = mode
        next.bypassProxyOnLAN = bypassProxyOnLAN
        next.attachProxyOnWAN = attachProxyOnWAN
        do {
            try DeviceVault.saveRoute(next, for: session)
            routeState = session.routeState
            errorMessage = nil
        } catch {
            errorMessage = "Couldn’t save connection preferences."
        }
    }

    private func saveDraft() {
        errorMessage = nil
        savedNote = nil
        probeResult = nil
        let trimmed = lanDraft.trimmingCharacters(in: .whitespacesAndNewlines)
        let next = ServerRouteConfig(
            lanURL: trimmed.isEmpty ? nil : trimmed,
            allowLocalHTTP: allowLocalHTTP,
            mode: mode,
            lanSSIDs: ssidsDraft,
            bypassProxyOnLAN: bypassProxyOnLAN,
            attachProxyOnWAN: attachProxyOnWAN
        )
        do {
            try DeviceVault.saveRoute(next, for: session)
            let saved = session.routeConfig
            lanDraft = saved.lanURL ?? ""
            ssidsDraft = saved.lanSSIDs
            routeState = session.routeState
            savedNote = saved.lanURL == nil ? "LAN URL cleared." : "Saved LAN settings. Offline library & queues stay unchanged."
            if saved.lanURL != nil && !offline {
                Task { await runProbe() }
            }
        } catch DNError.invalidServer {
            errorMessage = allowLocalHTTP
                ? "Enter an HTTPS address, or an HTTP private IPv4 (10.x, 172.16–31.x, 192.168.x) or .local address."
                : "Enter an HTTPS address, or enable HTTP on LAN for a local address."
        } catch {
            errorMessage = "Couldn’t save LAN settings."
        }
    }

    private func clearLANURL() {
        lanDraft = ""
        allowLocalHTTP = false
        ssidsDraft = []
        mode = .auto
        probeResult = nil
        errorMessage = nil
        let next = ServerRouteConfig(
            lanURL: nil,
            allowLocalHTTP: false,
            mode: .auto,
            lanSSIDs: [],
            bypassProxyOnLAN: bypassProxyOnLAN,
            attachProxyOnWAN: attachProxyOnWAN
        )
        do {
            try DeviceVault.saveRoute(next, for: session)
            routeState = session.routeState
            savedNote = "LAN URL removed."
        } catch {
            errorMessage = "Couldn’t remove LAN URL."
        }
    }

    private func runProbe() async {
        guard !testing else { return }
        testing = true
        defer { testing = false }
        let result = await session.testRouteConnection()
        probeResult = result
        routeState = session.routeState
    }
}
#endif
