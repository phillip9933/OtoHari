#if os(tvOS) || os(iOS)
import SwiftUI
import OtoHariCore
import OtoHariHome
import OtoHariPlayback

func speedLabel(_ rate: Float) -> String {
    String(format: "%g×", Double(rate))
}

struct PlaybackSpeed: View {
    @Environment(\.appLanguage) private var language
    @ObservedObject var player: LibraryPlayer
    @State private var open = false
    @FocusState private var focus: Float?

    var body: some View {
        Button { open = true } label: {
            #if os(iOS)
            HStack(spacing: 8) {
                AppGlyph(name: "gauge").frame(width: 16, height: 16)
                Text(language[.speed] + " · " + speedLabel(player.speed))
            }
            #else
            Text(language[.speed] + " · " + speedLabel(player.speed))
            #endif
        }
            #if os(iOS)
            .listeningSecondary()
            #endif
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
                #if os(iOS)
                .listeningSecondary()
                #endif
            }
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
    @State private var access = false
    @State private var listening = false
    @State private var editingMini = false
    @State private var reviewingEQ = false
    @State private var mediaOpen = false

    private var layoutTarget: LayoutTarget { prefs.layoutOverride ?? automaticLayout }

    @AppStorage("interface.language") private var overrideCode = ""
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
            .subtracting(television ? [.buttonStyle, .car] : [])
    }

    var body: some View {
        content
            #if os(iOS)
            .phoneRouteMotion(selected)
            #endif
    }

    #if os(iOS)
    private func select(_ topic: SettingsTopic) {
        switch topic {
        case .profile: profile = true
        case .devices: access = true
        case .listening: listening = true
        case .discover: history()
        case .layout: editGrid(layoutTarget)
        default: selected = topic
        }
    }

    private var directory: some View {
        PhoneSettingsDirectory(session: session, player: player, query: $query, tab: $settingsTab, offline: prefs.offlineOnly || session.offlineOnly,
            matches: topics(query), back: back, navigate: navigate, layoutEditor: layoutEditor,
            downloadOptions: downloadOptions, signOut: { confirm = true }, open: select)
            .modalDialog(signOutPrompt, isPresented: $confirm) {
                Button(language[.signOut], role: .destructive, action: signOut)
                Button(language[.cancel], role: .cancel) {}
            }
            .fullScreenCover(isPresented: $profile) { AccountProfileScreen(session: session, expired: signOut) }
            .fullScreenCover(isPresented: $access) { AccountAccess(session: session, handoff: player.handoff, expired: signOut) }
            .fullScreenCover(isPresented: $listening) { ListeningSettings(session: session, expired: signOut) }
    }

    @ViewBuilder private var content: some View {
        let topic = selected.flatMap { topics("").contains($0) ? $0 : nil }
        // Keep the actual directory and its scroll position under the detail.
        // Only one recognizer is active, so Back can never skip a level.
        ZStack {
            directory
                .disabled(topic != nil)
                .allowsHitTesting(topic == nil)
                .accessibilityHidden(topic != nil)
                .settingsSwipe(open: false, enabled: topic == nil && swipeBack && !confirm && !profile && !access && !listening) {
                    if query.isEmpty { back() } else { clearSearch() }
                }
            if let selected = topic {
                ScrollView {
                    VStack(alignment: .leading, spacing: 12) {
                        PhoneSettingsHeader(title: language[.settings]) { self.selected = nil }
                        if selected == .speed {
                            Text(language[.playbackOptions])
                                .font(.title2.bold()).foregroundStyle(.tint)
                            StoragePanel { controls(for: .speed) }
                            StoragePanel { controls(for: .playQueue) }
                            StoragePanel { controls(for: .screen) }
                            if player.downloads != nil { controls(for: .offline) }
                        } else {
                            controls(for: selected)
                        }
                    }.frame(maxWidth: .infinity, alignment: .leading).padding(.bottom, 24)
                }
                .background(settingsColors.canvas)
                .settingsSwipe(open: false, enabled: swipeBack) { self.selected = nil }
                .modifier(PhoneSlideLayers(route: "settings-detail", revealsUnderlay: true) { _, _ in EmptyView() })
            }
        }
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
                if matches.isEmpty && layouts.isEmpty {
                    Text(language[.empty]).foregroundStyle(.secondary)
                }
                ForEach(SettingsTopic.allCases.filter { matches.contains($0) }, id: \.self) { topic in
                    controls(for: topic)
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
            #else
            AudioOutput(player: player)
            PlayerVolume(player: player)
            #endif
        case .profile:
            Button(language[.profile] + " · DN") { profile = true }
                .fullScreenCover(isPresented: $profile) {
                    AccountProfileScreen(session: session, expired: signOut)
                }
        case .devices:
            Button(language[.devices] + " · DN") { access = true }
                .fullScreenCover(isPresented: $access) {
                    AccountAccess(session: session, handoff: player.handoff, expired: signOut)
                }
        case .listening:
            Button(language[.listening] + " · DN") { listening = true }
                .fullScreenCover(isPresented: $listening) {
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
        #if os(iOS)
        if EarlierSignIn.canReadEarlierWebStorage, let identity = prefs.earlierScope,
           prefs.canImportQuality(cellular: false) || prefs.canImportQuality(cellular: true) {
            EarlierStreamingSettings(prefs: prefs, identity: identity).id(identity)
        }
        #endif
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
    }

    #if os(iOS)
    @ViewBuilder private func earlierCurve(_ item: EarlierCurve, label: String, current: SoundSettings?) -> some View {
        let sound = item.settings
        Text(label + (sound.enabled ? " · On" : " · Off")).font(.headline)
        let bands = zip(SoundSettings.bands, sound.levels).map { "\($0.0) Hz  \($0.1) dB" }
        Text(bands.joined(separator: "  ·  ")).foregroundStyle(.secondary)
        if item.rounded { Text("Rounded to whole decibels.").foregroundStyle(.secondary) }
        if current?.enabled == sound.enabled && current?.levels == sound.levels {
            Text("Already in use").foregroundStyle(.tint)
        } else {
            Button("Copy " + label) { player.restoreEarlierCurve(item) }
        }
    }

    @ViewBuilder private func review(_ old: EarlierEqualizer, state: Equalization) -> some View {
        Button(reviewingEQ ? "Close 1.8 review" : "Review 1.8 equalizer") { reviewingEQ.toggle() }
        if reviewingEQ {
            Text("Choose what to copy. Each choice replaces that setting on this device.").foregroundStyle(.secondary)
            if let music = old.music {
                if state.music == music { Text(music + " · Current music preset").foregroundStyle(.tint) }
                else { Button("Use " + music + " music preset") { player.setMusicPreset(music) } }
            }
            if let defaults = old.defaults {
                earlierCurve(defaults, label: "Default EQ", current: state.defaults)
            }
            if let item = old.output, let device = state.output {
                earlierCurve(item, label: "Separate EQ for " + device.name, current: state.assigned ? state.curve : nil)
            }
        }
    }
    #endif

    @ViewBuilder private var equalizerControls: some View {
        let eq = prefs.equalizer
        #if os(iOS)
        Text(language[.equalizer]).font(.title2.bold()).foregroundStyle(.tint)
        if let old = prefs.earlierEqualizer { review(old, state: eq) }
        #endif
        if prefs.hasListener {
            Text(language[.preset]).font(.headline).foregroundStyle(.tint)
            Text("Saved for this listener on this device.").foregroundStyle(.secondary)
            settingChoices(language[.preset], ["Off"] + SoundSettings.presets.map { $0.name }, eq.music ?? "Off", label: { $0 }) { name in
                player.setMusicPreset(name == "Off" ? nil : name)
            }
        }
        Text(television ? language[.equalizer] : "Output settings").font(.headline).foregroundStyle(.tint)
        if let output = eq.output {
            Text(output.name).font(.headline)
            if !output.format.isEmpty { Text(output.format).foregroundStyle(.secondary) }
            if output.external {
                Text("The AirPlay receiver controls this output.").foregroundStyle(.secondary)
            } else {
                Toggle("Use separate EQ", isOn: Binding(get: { eq.assigned },
                    set: { player.setOutputProfile(output, enabled: $0) }))
            }
        }
        if eq.output?.external != true { outputControls(eq) }
    }

    @ViewBuilder private func outputControls(_ eq: Equalization) -> some View {
        let sound = eq.curve
        Text(eq.assigned ? "Changes apply to this output. Turn off separate EQ to return to the default." :
            "Editing the default for outputs without their own EQ.").foregroundStyle(.secondary)
        Toggle(television ? language[.equalizer] : "Enable output EQ", isOn: Binding(get: { sound.enabled }, set: { enabled in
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
            VStack(alignment: .leading, spacing: television ? 32 : 18) {
                #if os(iOS)
                PhoneAlbumButton(label: language[.back], icon: "chevron_left", action: close)
                #else
                Button(language[.back], action: close)
                #endif
                SleepControls(player: player, applied: close)
            }
            .frame(maxWidth: television ? 1060 : 540, alignment: .leading)
            .padding(television ? 44 : 16)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .listeningSheetSurface()
        .onChange(of: player.current == nil) { empty in if empty { close() } }
    }
}

private struct SleepControls: View {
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
                        #if os(iOS)
                        .listeningSecondary()
                        #endif
                }
            }
            #if os(iOS)
            HStack(spacing: 8) {
                if minutes {
                    Button("✓ Minutes") { draft.minutes = true }.listeningPrimary()
                        .accessibilityAddTraits(.isSelected)
                    Button("Tracks") { draft.minutes = false }.listeningSecondary()
                } else {
                    Button("Minutes") { draft.minutes = true }.listeningSecondary()
                    Button("✓ Tracks") { draft.minutes = false }.listeningPrimary()
                        .accessibilityAddTraits(.isSelected)
                }
            }
            #else
            HStack {
                Button(minutes ? "✓ Minutes" : "Minutes") { draft.minutes = true }
                    .accessibilityAddTraits(minutes ? .isSelected : [])
                Button(minutes ? "Tracks" : "✓ Tracks") { draft.minutes = false }
                    .accessibilityAddTraits(minutes ? [] : .isSelected)
            }
            #endif
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: television ? 24 : 8) {
                    ForEach(minutes ? [15, 30, 45, 60, 90] : [1, 2, 3, 5, 10], id: \.self) { value in
                        #if os(iOS)
                        if count == value {
                            Button(String(value)) { draft.count = value }
                                .listeningPrimary()
                                .accessibilityAddTraits(.isSelected)
                                .accessibilityLabel(Text("\(value) " + (minutes ? "minutes" : "tracks")))
                        } else {
                            Button(String(value)) { draft.count = value }
                                .listeningSecondary()
                                .accessibilityLabel(Text("\(value) " + (minutes ? "minutes" : "tracks")))
                        }
                        #else
                        Button(String(value)) { draft.count = value }
                            .accessibilityAddTraits(count == value ? .isSelected : [])
                            .frame(minWidth: 44, minHeight: 44)
                            .accessibilityLabel(Text("\(value) " + (minutes ? "minutes" : "tracks")))
                        #endif
                    }
                }.padding(television ? 16 : 0)
            }
            #if os(iOS)
            Slider(value: Binding(get: { Double(count) }, set: { draft.count = Int($0.rounded()) }),
                   in: 1...Double(draft.limit), step: 1)
                .accessibilityLabel(minutes ? "Minutes" : "Tracks before sleep")
            #endif
            HStack(spacing: 12) {
                Button { draft.count -= 1 } label: { Image(systemName: "minus").frame(minWidth: 36, minHeight: 36) }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
                    .accessibilityLabel("Decrease").disabled(count == 1)
                Text("\(count) \(units)").font(.headline.monospacedDigit()).foregroundStyle(.tint)
                Button { draft.count += 1 } label: { Image(systemName: "plus").frame(minWidth: 36, minHeight: 36) }
                    #if os(iOS)
                    .listeningSecondary()
                    #endif
                    .accessibilityLabel("Increase").disabled(count == draft.limit)
            }
            if minutes { Toggle("Finish last track", isOn: $draft.finish) }
            Button(player.sleepLabel == nil ? "Start timer" : "Replace timer") {
                player.setSleep(count, minutes: minutes, finish: minutes && draft.finish)
                applied()
            }
            #if os(iOS)
            .listeningPrimary()
            #endif
        }.font(.body)
    }
}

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
#endif
