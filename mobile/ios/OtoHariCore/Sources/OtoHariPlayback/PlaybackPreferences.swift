#if canImport(Network) && canImport(Combine)
import Foundation
import Combine
import Network
import OtoHariCore

@MainActor
public final class PlaybackPreferences: ObservableObject {
    @Published public private(set) var wifi = StreamQuality()
    @Published public private(set) var cellular = StreamQuality()
    @Published public private(set) var bufferOnCellular = false
    @Published public private(set) var measureMissingLoudness = false
    let localLoudness = LocalLoudness.Cache()

    func setMeasureMissingLoudness(_ enabled: Bool) {
        guard let owner, enabled != measureMissingLoudness else { return }
        measureMissingLoudness = enabled
        defaults.set(enabled, forKey: owner + ".localLoudness")
        if !enabled { localLoudness.clear() }
    }
    @Published public private(set) var equalizer = Equalization()
    @Published public private(set) var dsp = SoundSettings()
    private let defaults: UserDefaults
    private let curves: EqualizerStore
    @Published public private(set) var parametric: ParametricEQ?
    @Published public private(set) var parametricEnabled = false
    package var sound: SoundSettings {
        var value = equalizer.effective.withDsp(from: dsp)
        value.parametric = equalizer.headphone?.profile ?? (parametricEnabled ? parametric : nil)
        return value
    }
    func profile(_ value: ParametricEQ?, enabled: Bool) {
        guard let owner else { return }
        parametric = value
        parametricEnabled = value != nil && enabled
        defaults.set(value?.exportAPO(), forKey: owner + ".peakEQ")
        defaults.set(parametricEnabled, forKey: owner + ".peakOn")
    }
    public var dspSettings: SoundSettings { sound }
    @Published public private(set) var fades = FadeProfile()

    private var storedFades = [String: [Int]]()

    public func songFade(_ id: String) -> TrackFades? {
        fades.songs[id]
    }

    func transitionProfile(_ first: String, _ next: String) -> FadeProfile {
        fades
    }

    public static let overlapChoices = SmartFade.choices
    @Published public private(set) var smartFade = 0

    public var preferredSmartFade: Int {
        if smartFade > 0 { return smartFade }
        let saved = UserDefaults.standard.integer(forKey: "playback.smartFadeLimitMs")
        return saved > 0 && Self.overlapChoices.contains(saved) ? saved : 8000
    }

    func setSmartFade(_ ms: Int) {
        guard Self.overlapChoices.contains(ms) else { return }
        if ms == 0 && smartFade > 0 { UserDefaults.standard.set(smartFade, forKey: "playback.smartFadeLimitMs") }
        smartFade = ms
        UserDefaults.standard.set(ms, forKey: "playback.smartFadeMs")
    }

    func setFades(_ value: TrackFades?, for id: String?) {
        if let id, owner == nil || id.isEmpty || id.count > 256 { return }
        fades.set(value, for: id)
        let prefs = UserDefaults.standard
        if id == nil {
            prefs.set(fades.defaults.input, forKey: "playback.fadeIn")
            prefs.set(fades.defaults.output, forKey: "playback.fadeOut")
        } else if let id, let owner {
            if let value { storedFades[id] = value.custom ? [value.input, value.output] : [-1] }
            else { storedFades.removeValue(forKey: id) }
            prefs.set(storedFades, forKey: owner + ".trackFades")
        }
    }

    @Published public private(set) var offlineOnly = false
    var online: Bool { !offlineOnly && monitor.currentPath.status == .satisfied }

    func restoreMode(_ session: DroppedNeedle.LibrarySession) {
        let offline = UserDefaults.standard.bool(forKey: "offline." + session.offlineScope)
        session.policy.offlineOnly = offline
        offlineOnly = offline
    }

    func setMode(_ session: DroppedNeedle.LibrarySession, offline: Bool) {
        session.policy.offlineOnly = offline
        let key = "offline." + session.offlineScope
        if offline { UserDefaults.standard.set(true, forKey: key) }
        else { UserDefaults.standard.removeObject(forKey: key) }
        offlineOnly = offline
    }

    func replay(_ mode: ReplayGain) {
        equalizer.replay(mode)
        UserDefaults.standard.set(mode.rawValue, forKey: "playback.gain")
    }

    func music(_ preset: String?) {
        guard let owner else { return }
        equalizer.listener(preset)
        curves.setPreset(equalizer.music, for: owner)
    }

    private func correction(_ device: OutputDevice) -> HeadphoneEQ? {
        device.external ? nil : curves.correction(device.key, owner: owner)
    }

    func setCorrection(_ device: OutputDevice, _ value: HeadphoneEQ?) -> Bool {
        guard let owner, equalizer.correct(device, using: value) else { return false }
        curves.setCorrection(value, id: device.key, owner: owner)
        return true
    }

    package func outputProfiles() -> [OutputProfile] { curves.profiles(equalizer, owner: owner) }

    func saveOutput(_ row: OutputProfile) {
        var state = equalizer
        curves.save(row, owner: owner, state: &state)
        if equalizer != state { equalizer = state }
    }

    func output(_ next: OutputDevice?) {
        guard next != equalizer.output else { return }
        let saved = next.flatMap(correction)
        equalizer.route(next, saved: curves.saved(next), correction: saved)
    }

    func assign(_ output: OutputDevice, enabled: Bool) {
        guard output.key == equalizer.output?.key, !output.external else { return }
        equalizer.assign(output, enabled: enabled)
        if enabled { curves.storeCurve(equalizer) } else { curves.remove(output) }
    }

    func edit(_ expected: Equalization, settings: SoundSettings) {
        let previous = equalizer
        equalizer.edit(expected, settings: settings)
        if previous != equalizer { curves.storeCurve(equalizer) }
    }

    public func updateDsp(_ edit: (inout SoundSettings) -> Void) {
        var next = dsp
        edit(&next)
        let normalized = SoundSettings().withDsp(from: next)
        guard normalized != dsp else { return }
        dsp = normalized
        if let encoded = try? JSONEncoder().encode(normalized) {
            defaults.set(encoded, forKey: "playback.dsp")
        }
    }

    public func setCrossfeed(_ mode: CrossfeedMode) { updateDsp { $0.crossfeed = mode } }
    public func setMonoDownmix(_ enabled: Bool) { updateDsp { $0.monoDownmix = enabled } }
    public func setBalance(_ value: Double) { updateDsp { $0.balance = value } }
    public func setReplayGainPreamp(_ db: Double) { updateDsp { $0.replayGainPreampDB = db } }
    public func setUntaggedPreamp(_ db: Double) { updateDsp { $0.untaggedPreampDB = db } }
    public func setPreventClipping(_ enabled: Bool) { updateDsp { $0.preventClipping = enabled } }
    public func setSkipSilence(_ enabled: Bool) { updateDsp { $0.skipSilence = enabled } }
    public func setSilenceThreshold(_ db: Double) { updateDsp { $0.silenceThresholdDB = db } }
    public func setSilenceMinMs(_ ms: Int) { updateDsp { $0.silenceMinMs = ms } }
    public func resetDsp() { updateDsp { $0 = SoundSettings() } }

    private static let interfaceKey = InterfaceAppearance.preferenceKey
    @Published public private(set) var interfaceAppearance = InterfaceAppearance(UserDefaults.standard.string(forKey: PlaybackPreferences.interfaceKey))
    public var needsInterfaceImport: Bool { UserDefaults.standard.object(forKey: Self.interfaceKey) == nil }

    public func setInterface(_ value: InterfaceAppearance) {
        guard let encoded = value.encoded else { return }
        UserDefaults.standard.set(encoded, forKey: Self.interfaceKey)
        interfaceAppearance = value
    }

    @Published public private(set) var theme = DeviceTheme.preset(.dark)
    @Published public private(set) var followsTheme = false

    public func followTheme(_ enabled: Bool) {
        guard let owner, enabled != followsTheme else { return }
        UserDefaults.standard.set(enabled, forKey: owner + ".followTheme")
        followsTheme = enabled
        theme = resolvedTheme(owner)
    }

    private func resolvedTheme(_ key: String) -> DeviceTheme {
        .selected(local: UserDefaults.standard.string(forKey: key + ".theme"),
                  account: UserDefaults.standard.string(forKey: key + ".accountTheme"), follow: followsTheme)
    }

    public func applyAccountTheme(_ value: DeviceTheme?) {
        guard followsTheme, let owner else { return }
        UserDefaults.standard.set(value?.key, forKey: owner + ".accountTheme")
        theme = value ?? resolvedTheme(owner)
    }

    @Published public private(set) var profileTheme: DeviceTheme?
    @Published public private(set) var customTheme: DeviceTheme?
    @Published public private(set) var artworkScope = ArtworkScope.off
    public func setArtworkScope(_ value: ArtworkScope) {
        guard let owner else { return }
        UserDefaults.standard.set(value.rawValue, forKey: owner + ".artworkColors")
        artworkScope = value
    }

    private var themeShelf: ThemeShelf? {
        owner.flatMap { ThemeShelf(UserDefaults.standard.data(forKey: $0 + ".themeShelf")) }
    }
    public func themeCopies() -> [ThemeCopy] { themeShelf?.copies ?? [] }
    public func saveThemeCopy(_ copy: ThemeCopy) -> Bool { writeThemes(themeShelf?.adding(copy)) }
    public func removeThemeCopy(_ id: String) -> Bool { writeThemes(themeShelf?.removing(id)) }

    private func writeThemes(_ value: Data?) -> Bool {
        guard let owner, let value else { return false }
        UserDefaults.standard.set(value, forKey: owner + ".themeShelf")
        return true
    }

    // A downloaded revision and Undo leave the last local edit intact.
    public func selectTheme(_ value: DeviceTheme) {
        guard let owner, value.style?.issue == nil else { return }
        followsTheme = false
        UserDefaults.standard.set(false, forKey: owner + ".followTheme")
        UserDefaults.standard.set(value.key, forKey: owner + ".theme")
        theme = value
    }

    public func setTheme(_ value: DeviceTheme) {
        guard let owner else { return }
        if case .custom(let draft) = value {
            guard draft.issue == nil else { return }
            UserDefaults.standard.set(value.key, forKey: owner + ".customTheme")
            customTheme = value
        }
        if case .profile = value {
            UserDefaults.standard.set(value.key, forKey: owner + ".profileTheme")
            profileTheme = value
        }
        followsTheme = false
        UserDefaults.standard.set(false, forKey: owner + ".followTheme")
        UserDefaults.standard.set(value.key, forKey: owner + ".theme")
        theme = value
    }

    @Published public private(set) var timeline = TimelineOptions()
    public func setTimeline(_ value: TimelineOptions) {
        guard let owner, let data = try? JSONEncoder().encode(value) else { return }
        UserDefaults.standard.set(data, forKey: owner + ".timeline")
        timeline = value
    }

    @Published public private(set) var grids = [LayoutTarget: PlayerGrid]()
    @Published public private(set) var layoutOverride: LayoutTarget?

    public func setLayoutOverride(_ target: LayoutTarget?) {
        guard let owner else { return }
        UserDefaults.standard.set(target?.rawValue, forKey: owner + ".layoutOverride")
        layoutOverride = target
    }

    private var shelf: LayoutShelf? {
        owner.flatMap { LayoutShelf(UserDefaults.standard.data(forKey: $0 + ".layoutShelf")) }
    }

    public func layoutCopies() -> [LayoutChoice] { shelf?.copies ?? [] }
    public func saveCopy(_ item: LayoutChoice) -> Bool { updateShelf(shelf?.adding(item)) }
    public func removeCopy(_ id: String) -> Bool { updateShelf(shelf?.removing(id)) }

    private func updateShelf(_ data: Data?) -> Bool {
        guard let owner, let data else { return false }
        UserDefaults.standard.set(data, forKey: owner + ".layoutShelf")
        return true
    }

    public func draft(_ target: LayoutTarget) -> PlayerGrid? {
        guard let key = owner.map({ $0 + target.suffix }) else { return nil }
        return DeviceLayout.read(UserDefaults.standard.data(forKey: key + ".draft"))
    }

    public func keepDraft(_ target: LayoutTarget, _ value: PlayerGrid?) {
        guard let key = owner.map({ $0 + target.suffix }) else { return }
        UserDefaults.standard.set(try? value.map { try DeviceLayout.encode($0) }, forKey: key + ".draft")
    }

    public func saveGrid(_ target: LayoutTarget, _ value: PlayerGrid?) {
        guard let key = owner.map({ $0 + target.suffix }) else { return }
        UserDefaults.standard.set(try? value.map { try DeviceLayout.encode($0) }, forKey: key)
        UserDefaults.standard.removeObject(forKey: key + ".draft")
        grids[target] = value
    }

    @Published public private(set) var startScreen = StartScreen.automatic

    public func setStartScreen(_ screen: StartScreen) {
        guard let owner else { return }
        UserDefaults.standard.set(screen.rawValue, forKey: owner + ".startScreen")
        startScreen = screen
    }

    @Published public private(set) var mini = MiniLayout()

    public func setMini(_ value: MiniLayout) {
        guard let owner, let data = try? value.encode() else { return }
        UserDefaults.standard.set(data, forKey: owner + ".mini")
        mini = value
    }

    @Published public private(set) var carLayout = CarLayout()

    public func setCarLayout(_ value: CarLayout) {
        guard let owner, let data = try? value.encode() else { return }
        UserDefaults.standard.set(data, forKey: owner + ".carLayout")
        carLayout = value
    }

    @Published public private(set) var autoplay = false
    func setAutoplay(_ enabled: Bool) {
        autoplay = enabled
        if let owner { UserDefaults.standard.set(enabled, forKey: owner + ".autoplay") }
    }

    private let monitor = NWPathMonitor()
    private var pathHistory = StreamRecovery.PathHistory<NWEndpoint>()
    var routeRevision: UInt64 { pathHistory.revision }
    let shuffle = ShuffleHistory()
    private var owner: String?
    public var hasListener: Bool { owner != nil }

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.curves = EqualizerStore(prefs: defaults)
        let prefs = defaults
        let limit = prefs.integer(forKey: "playback.smartFadeMs")
        if Self.overlapChoices.contains(limit) { smartFade = limit }
        fades.defaults = TrackFades(prefs.integer(forKey: "playback.fadeIn"), prefs.integer(forKey: "playback.fadeOut"))
        equalizer = curves.load()
        if let data = prefs.data(forKey: "playback.dsp"),
           let decoded = try? JSONDecoder().decode(SoundSettings.self, from: data) {
            dsp = SoundSettings().withDsp(from: decoded)
        }
        monitor.pathUpdateHandler = { [weak self] path in
            // Preserve ordered samples even if currentPath is already back online.
            DispatchQueue.main.async { [weak self] in
                guard let self else { return }
                self.pathHistory.observe(Self.route(for: path), gateways: path.gateways)
                let connection = self.diagnosticConnection
                if self.currentConnection != connection { self.currentConnection = connection }
            }
        }
        monitor.start(queue: DispatchQueue(label: "app.otohari.network"))
    }

    deinit { monitor.cancel() }

    public func connect(_ key: String) {
        guard owner == nil else { return }
        owner = key
        if let route = equalizer.output, let saved = correction(route) {
            _ = equalizer.correct(route, using: saved)
        }
        measureMissingLoudness = defaults.bool(forKey: key + ".localLoudness")
        parametric = defaults.string(forKey: key + ".peakEQ").flatMap { try? ParametricEQ.importAPO($0) }
        parametricEnabled = parametric != nil && defaults.bool(forKey: key + ".peakOn")
        artworkScope = ArtworkScope(rawValue: UserDefaults.standard.string(forKey: key + ".artworkColors") ?? "") ?? .off
        followsTheme = UserDefaults.standard.bool(forKey: key + ".followTheme")
        theme = resolvedTheme(key)
        let saved = DeviceTheme.restore(UserDefaults.standard.string(forKey: key + ".profileTheme"))
        if case .profile = saved { profileTheme = saved } else { profileTheme = nil }
        let custom = DeviceTheme.restore(UserDefaults.standard.string(forKey: key + ".customTheme"))
        if case .custom = custom { customTheme = custom } else { customTheme = nil }
        if let data = UserDefaults.standard.data(forKey: key + ".timeline"),
           let options = try? JSONDecoder().decode(TimelineOptions.self, from: data) { timeline = options }
        layoutOverride = UserDefaults.standard.string(forKey: key + ".layoutOverride").flatMap(LayoutTarget.init(rawValue:))
        for target in LayoutTarget.allCases {
            grids[target] = DeviceLayout.read(UserDefaults.standard.data(forKey: key + target.suffix))
        }
        startScreen = StartScreen(rawValue: UserDefaults.standard.string(forKey: key + ".startScreen") ?? "") ?? .automatic
        mini = MiniLayout(saved: UserDefaults.standard.data(forKey: key + ".mini"))
        carLayout = CarLayout(saved: UserDefaults.standard.data(forKey: key + ".carLayout"))
        shuffle.connect(key)
        equalizer.listener(curves.preset(for: key))
        storedFades = UserDefaults.standard.dictionary(forKey: key + ".trackFades") as? [String: [Int]] ?? [:]
        fades.songs = storedFades.compactMapValues { row in
            if row == [-1] { return TrackFades() }
            guard row.count == 2, row.allSatisfy(TrackFades.durations.contains) else { return nil }
            return TrackFades(row[0], row[1], custom: true)
        }
        autoplay = UserDefaults.standard.bool(forKey: key + ".autoplay")
        #if os(iOS)
        bufferOnCellular = SongBuffer.cellularPreference(in: .standard, owner: key)
        #endif
        wifi = StreamQuality(key: UserDefaults.standard.string(forKey: key + ".wifi"))
        cellular = StreamQuality(key: UserDefaults.standard.string(forKey: key + ".cellular"))
    }

    public func set(_ quality: StreamQuality, cellular useCellular: Bool) {
        if useCellular { cellular = quality } else { wifi = quality }
        if let owner { UserDefaults.standard.set(quality.key, forKey: owner + (useCellular ? ".cellular" : ".wifi")) }
    }

    public func setBufferOnCellular(_ enabled: Bool) {
        bufferOnCellular = enabled
        if let owner { UserDefaults.standard.set(enabled, forKey: owner + ".bufferOnCellular") }
    }

    // Use a single path snapshot when the phone is switching networks.
    var canBufferCurrentSong: Bool {
        let path = monitor.currentPath
        return !offlineOnly && SongBuffer.allowsReadAhead(route: Self.route(for: path),
            constrained: path.isConstrained, expensive: path.isExpensive, cellular: bufferOnCellular)
    }

    var metered: Bool {
        let path = monitor.currentPath
        return path.status != .satisfied || path.isExpensive || path.isConstrained || path.usesInterfaceType(.cellular)
    }

    func aheadProfile(_ policy: DownloadPolicy) -> AheadProfile? {
        let path = monitor.currentPath
        guard policy.readsAhead, !offlineOnly, path.status == .satisfied else { return nil }
        let mobile = path.usesInterfaceType(.cellular)
        guard mobile || path.usesInterfaceType(.wifi) || path.usesInterfaceType(.wiredEthernet) else { return nil }
        let settings = mobile ? policy.aheadCellular : policy.aheadWifi
        guard settings.count > 0 else { return nil }
        return AheadProfile(cellular: mobile, quality: mobile ? cellular : wifi, settings: settings)
    }

    @Published public private(set) var currentConnection: DeviceReport.Connection = .unknown
    public var diagnosticConnection: DeviceReport.Connection {
        switch streamRoute {
        case .wifi: return .wifi
        case .ethernet: return .ethernet
        case .cellular: return .cellular
        case .other: return .other
        case nil: return monitor.currentPath.status == .unsatisfied ? .offline : .unknown
        }
    }

    var streamRoute: StreamRecovery.Route? { Self.route(for: monitor.currentPath) }

    private static func route(for path: NWPath) -> StreamRecovery.Route? {
        guard path.status == .satisfied else { return nil }
        if path.usesInterfaceType(.cellular) { return .cellular }
        if path.usesInterfaceType(.wifi) { return .wifi }
        if path.usesInterfaceType(.wiredEthernet) { return .ethernet }
        return .other
    }

    var selected: StreamQuality { streamSelection.quality }

    var streamSelection: (quality: StreamQuality, wifi: Bool?) {
        switch streamRoute {
        case .wifi, .ethernet: return (wifi, true)
        case .cellular, .other: return (cellular, false)
        case nil: return (cellular, nil)
        }
    }
}
#endif
