#if canImport(AVFoundation)
import AVFoundation
import CoreGraphics
import Combine
import OtoHariCore

@MainActor
public final class LibraryPlayer: ObservableObject {
    var engine = AVQueuePlayer()
    private var transportObservers = Set<AnyCancellable>()
    let smart = SmartTransition()
    let timelineReader = EdgeReader()
    let waveformRequests = WaveformRequests()

    var peakCache = [(key: String, peaks: [Float])]()
    var waveformPrefetchTask: Task<Void, Never>?

    var transportRunning: Bool {
        !seekState.pending && !seekState.awaitingMedia && engine.timeControlStatus == .playing
    }

    private var loadedBufferEnd: Double {
        guard let active, engine.currentItem === active.item else { return position }
        var end = position
        for value in active.item.loadedTimeRanges {
            let range = value.timeRangeValue
            if range.start.seconds <= end + 0.05, range.end.seconds.isFinite {
                end = max(end, range.end.seconds)
            }
        }
        return end
    }

    public var bufferedProgress: Double {
        guard duration > 0, let active, engine.currentItem === active.item else { return progress }
        // Display fully staged conversions and downloads as available. Seek
        // recovery still consults only AVPlayer's contiguous loaded ranges.
        if active.item.status == .readyToPlay && active.availableLocally { return 1 }
        return min(1, max(progress, loadedBufferEnd / duration))
    }

    func observeTransport() {
        transportObservers.removeAll()
        #if os(iOS)
        if volumePolicy != currentVolumePolicy { applyVolume() }
        engine.publisher(for: \.isExternalPlaybackActive).dropFirst().receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                self?.resetTransition()
                self?.downloads?.stopAhead()
                self?.applyVolume()
            }.store(in: &transportObservers)
        #endif
        engine.publisher(for: \.currentItem).dropFirst().receive(on: DispatchQueue.main)
            .sink { [weak self] _ in self?.advanceIfNeeded() }.store(in: &transportObservers)
        engine.publisher(for: \.timeControlStatus).receive(on: DispatchQueue.main)
            .sink { [weak self] _ in
                self?.advanceIfNeeded()
                if let self {
                    self.rendering = self.transportRunning
                    if self.playing && !self.seekState.pending && !self.seekState.awaitingMedia &&
                        self.engine.timeControlStatus == .playing {
                        self.prepareTransition()
                    }
                }
                self?.observeListen()
                self?.publish()
            }.store(in: &transportObservers)
    }

    public let preview = PreviewPlayer()
    public let handoff = PlayerHandoff()

    public static let speeds: [Float] = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2]
    @Published public private(set) var speed: Float = 1

    @Published public private(set) var volume = 100
    @Published public private(set) var volumePolicy = OutputVolumePolicy(output: nil, externalPlayback: false)
    public var adjustableVolume: Bool { volumePolicy.playerGain }

    #if os(iOS)
    var currentVolumePolicy: OutputVolumePolicy {
        OutputVolumePolicy(output: preferences.equalizer.output, externalPlayback: engine.isExternalPlaybackActive)
    }
    @Published public private(set) var outputDisconnected = false
    #endif

    public func setVolume(_ percent: Int) {
        guard adjustableVolume, (0...100).contains(percent), percent != volume else { return }
        volume = percent
        UserDefaults.standard.set(percent, forKey: "playback.volumePercent")
        applyVolume()
    }

    func applyVolume() {
        #if os(iOS)
        let policy = currentVolumePolicy
        if policy != volumePolicy { volumePolicy = policy }
        #endif
        smart.adjust(volumePolicy.playbackLevel(volume), player: engine)
        preview.volume = Float(volume) / 100
    }

    public func setSpeed(_ value: Float) {
        guard speed != value, Self.speeds.contains(value) else { return }
        if guest != nil { stopListeningAlong() }
        resetTransition()
        speed = value
        UserDefaults.standard.set(value, forKey: "playback.speed")
        engine.defaultRate = value
        // Autoplay can be looking up a replacement after the last item ended.
        // A preference change must never start a paused or exhausted queue.
        if playing && !ended && !failed && !seekState.pending && engine.currentItem != nil {
            if engine.timeControlStatus == .paused { playAfterInitialGain() }
            else { engine.rate = value }
            observeListen()
        }
        publish()
    }
    var sleepTimer = SleepTimer()
    private var alarm: Task<Void, Never>?
    @Published public private(set) var sleepLabel: String?

    public func setSleep(_ count: Int, minutes: Bool, finish: Bool) {
        advanceIfNeeded()
        guard current != nil else { return }
        alarm?.cancel()
        sleepTimer.start(count, minutes: minutes, finish: finish)
        refreshSound()
        sleepLabel = sleepTimer.label()
        guard let deadline = sleepTimer.deadline else { return }
        alarm = Task { [weak self] in
            while !Task.isCancelled {
                do { try await SleepTimer.waitForCheck(until: deadline) }
                catch { return }
                guard !Task.isCancelled, let self else { return }
                checkSleep()
                if sleepTimer.deadline == nil { return }
            }
        }
    }

    public func cancelSleep() {
        resetSleep()
        refreshSound()
    }

    func resetSleep() {
        alarm?.cancel()
        alarm = nil
        sleepTimer = SleepTimer()
        sleepLabel = nil
    }

    private func checkSleep() {
        guard sleepTimer.deadline != nil else { return }
        if sleepTimer.check(playing: engine.timeControlStatus == .playing) { pause() }
        sleepLabel = sleepTimer.label()
        if sleepTimer.deadline == nil { refreshSound() }
    }

    func manualChange() {
        if sleepTimer.tracks > 0 { resetSleep() }
    }

    public let preferences = PlaybackPreferences()
    let loudness = LoudnessCache()
    var active: PlaybackItem?
    var upcoming: PlaybackItem?
    var declined: NextPreparationFailure?
    private var itemObservers = Set<AnyCancellable>()


    var playbackProblem: PlaybackProblem?
    // A full-screen artwork view can overlap its presenter during a transition.
    var visualObservers = [UUID: Bool]() // true for FFT, false for stereo only


    let feed = StationFeed()
    @Published public private(set) var stationStatus: StationStatus?


    let radio = QueueRadio()
    @Published public internal(set) var radioStatus: RadioStatus?

    static let guestDJKey = "playback.guestDJ"
    @Published public internal(set) var guestDJ: GuestDJMode = .off
    var guestDJTask: Task<Void, Never>?
    var guestDJInjectedIDs = Set<String>()
    var guestDJLastOccurrence: UUID?
    var guestDJAnchor: String?
    @Published var guestDJSound: Bool?
    var guestDJCheckedAt: TimeInterval = 0


    @Published public private(set) var historyRevision = 0
    var reporter: ListenReporter?

    func makeReporter(_ session: DroppedNeedle.LibrarySession) -> ListenReporter {
        ListenReporter(session: session, routes: offlineHistory?.routes) { [weak self] in
            self?.historyRevision += 1
        }
    }
    var session: DroppedNeedle.LibrarySession?
    var activeSession: DroppedNeedle.LibrarySession? { session }
    private let artwork = PlaybackCover()
    package let queueCovers = QueueCovers<QueueCoverKey, CGImage>()
    // Grid cards can be up to 512px across. Keep enough entries for a full visible grid
    // so swiping away the player renders cached thumbnails immediately on frame 0.
    package let albumCovers = QueueCovers<String, CGImage>(parallelism: 3, capacity: 48)

    public func cachedCurrentArtwork(_ key: String, limit: Int) -> CGImage? {
        guard current?.artworkKey == key else { return nil }
        return artwork.cachedImage(for: key, limit: limit)
    }

    public func cacheCurrentArtwork(_ image: CGImage, for key: String, limit: Int) {
        guard current?.artworkKey == key else { return }
        artwork.storeImage(image, for: key, limit: limit)
    }

    public func currentArtwork(_ key: String) async -> Data? {
        guard let session, let track = current, track.artworkKey == key else { return nil }
        let store = downloads
        let data = await artwork.data(key) {
            if let saved = await store?.cover(track) { return saved }
            guard !Task.isCancelled else { return nil }
            if store?.online == false { return await session.cachedArtwork(track) }
            return try? await session.cover(track)
        }
        return current?.artworkKey == key ? data : nil
    }
    @Published public internal(set) var queue = [Track]() {
        didSet { queueRevision = UUID() }
    }
    public private(set) var queueRevision = UUID()

    @Published public internal(set) var upcomingOrder = UpcomingOrder(count: 0)
    @Published public internal(set) var index = 0
    @Published public var repeatMode = 0 {
        didSet { if repeatMode != 0 { stopRadio(); detachStation() }; checkpoint(); refreshSound(); publish() }
    }
    @Published public private(set) var occurrence = UUID()
    @Published public internal(set) var canSeek = false
    @Published public internal(set) var duration: Double = 0
    @Published public internal(set) var position: Double = 0

    /// Only the visible lyrics view needs a clock finer than the normal UI updates.
    public var lyricSpeed: Double {
        transportRunning ? Double(engine.rate) : 0
    }

    public var lyricPosition: Double { playbackPosition }

    var currentPlaybackPosition: Double { playbackPosition }

    var playbackPosition: Double {
        guard let active, engine.currentItem === active.item, !seekState.awaitingMedia else { return position }
        let seconds = active.item.playbackSeconds
        return seekState.position(clock: seconds, previous: position)
    }
    @Published public internal(set) var elapsed = "0:00 / –:––"

    func clock(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds < 1e9 else { return "–:––" }
        return String(format: "%d:%02d", Int(seconds) / 60, Int(seconds) % 60)
    }
    var ended = false
    var resumeOnRefill = false
    private var observers = Set<AnyCancellable>()
    private var timer: AnyCancellable?
    @Published public internal(set) var current: Track?
    @Published public internal(set) var playing = false
    @Published public private(set) var rendering = false
    public var buffering: Bool {
        playing && !rendering && !failed && !ended && !reconnecting && active != nil
    }
    @Published public private(set) var failed = false
    @Published public private(set) var reconnecting = false
    private var recovery = StreamRecovery()
    private var retryGain: PlaybackGain?
    private var reconnectTask: Task<Void, Never>?
    @Published public internal(set) var progress: Double = 0

    @Published var continuation: QueueContinuation?
    @Published public internal(set) var windowStart = 0
    public var partialQueue: Bool { hasMoreSongs || windowStart > 0 }
    public var hasMoreSongs: Bool { continuation != nil }
    public var queueCount: QueueCount {
        QueueCount(windowStart: windowStart, loaded: queue.count, next: continuation)
    }
    public var canPageForward: Bool { hasMoreSongs && session?.offlineOnly == false }
    var pending: Task<Void, Never>?
    public internal(set) var queueID = UUID()

    var requests = PlaybackRequests()
    var seekState = PlaybackSeek()

    public func requestPlay() -> UUID { requests.begin() }
    public func acceptPlay(_ request: UUID) -> Bool { requests.accept(request) }
    func cancelPlayRequest() { requests.cancel() }
    var canStartPreview: Bool {
        #if os(tvOS)
        if requests.away { return false }
        #endif
        return listeningAlong == nil
    }

    var cache: QueueCache?
    var lastSave: TimeInterval = 0
    private var interruption = Interruption()
    #if os(iOS) || os(tvOS)
    private let remote = RemotePlayback()
    #endif
    #if os(tvOS)
    private var remotePress = TVPlayPause()

    public func playPausePressed() {
        if remotePress.accept(.view) { toggle() }
    }

    public func enterTelevision() { requests.enter() }

    public func leaveTelevision() {
        requests.leave()
        preview.close()
        stopListeningAlong()
        pause()
        remote.clear()
        remotePress = TVPlayPause()
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
    #endif

    func toggleFromRemote() {
        #if os(tvOS)
        guard remotePress.accept(.system) else { return }
        #endif
        toggle()
    }

    @Published public private(set) var offlineHistory: OfflineListening?
    @Published public private(set) var downloads: SavedMusic?

    public init() {
        feed.changed = { [weak self] in self?.stationStatus = $0 }
        #if os(iOS)
        engine.allowsExternalPlayback = true
        #endif
        #if os(iOS) || os(tvOS)
        refreshOutput()
        // An interruption can happen during the very first lookup, before
        // there is a player item. Keep one subscription across replacements.
        watchAudioSession()
        #endif
        if let stored = UserDefaults.standard.object(forKey: "playback.volumePercent") as? Int {
            volume = min(100, max(0, stored))
        }
        applyVolume()
        let rate = UserDefaults.standard.float(forKey: "playback.speed")
        if Self.speeds.contains(rate) { speed = rate; engine.defaultRate = rate }
        if let storedDJ = UserDefaults.standard.string(forKey: Self.guestDJKey),
           let mode = GuestDJMode(rawValue: storedDJ) {
            guestDJ = mode
        }
        OtoHariIntentBridge.shared.attach(self)
    }

    private var downloadSession: DroppedNeedle.LibrarySession?

    /// Close the stream and any prefetched deck together. A later resume chooses the
    /// file again without replacing the queue, its cursor or the saved undo state.
    public func setOfflineOnly(_ enabled: Bool) {
        guard let session = downloadSession, let downloads, enabled != session.offlineOnly else { return }
        requests.cancel()
        if enabled {
            stopListeningAlong()
            loudness.cancelRequests()
        }
        preferences.setMode(session, offline: enabled)
        if enabled {
            shareOnPause()
            advanceIfNeeded()
            // Undo must not start a streaming item after switching to offline mode.
            previousQueue?.playing = false
            let offset = ended ? 0 : position
            cancelRefill()
            feed.restore(feed.snapshot)
            clearItem()
            showPaused(at: offset)
            checkpoint()
            publish()
        } else {
            declined = nil
            refreshSound()
            if playing { refill(); fillStation() }
        }
        offlineHistory?.routes.replay.policyChanged()
        downloads.networkPolicyChanged()
    }

    public func enableDownloads(_ session: DroppedNeedle.LibrarySession) {
        #if os(iOS)
        if downloads == nil {
            downloads = SavedMusic(session: session, network: preferences, inUse: { [weak self] in
                Set([self?.active?.source.track.id, self?.upcoming?.source.track.id].compactMap { $0 })
            }) { [weak self] in
                Set(self?.queue.map(\.id) ?? [])
            }
            if downloads != nil {
                downloadSession = session
                preferences.restoreMode(session)
                offlineHistory = OfflineListening(session: session)
            }
        }
        #endif
    }

    var queueRestore: Task<Void, Never>?
    #if os(iOS)
    weak var widgetSink: WidgetSink?

    public func attachWidget(_ sink: WidgetSink, owner: String) {
        widgetSink = sink
        sink.select(owner: owner, player: self)
        remote.widget = { song, art in sink.publish(owner: owner, song: song, artwork: art) }
    }

    public func refreshWidget() {
        if current != nil { publish() }
    }
    #endif

    public func awaitQueueRestore() async { await queueRestore?.value }


    struct Previous {
        let state: QueueSnapshot
        var label: QueueName?
        var playing: Bool
    }

    var previousQueue: Previous? {
        didSet {
            previousTitle = previousQueue.map {
                ($0.playing ? "Resume · " : "Paused · ") + ($0.label?.name ?? $0.state.tracks[$0.state.index].title)
            }
        }
    }
    @Published public private(set) var previousTitle: String?

    // A guest session temporarily uses this same player and reporter, without writing
    // the Jam's songs to either of the listener's queue recovery slots.
    struct Guest {
        let personal: Previous?
        let undo: Previous?
        let repeatSetting: Int
        let host: JamHost?
        var command = JamCommand.check
        var driving = false
        var song: Int64?
        var syncAgain = false
    }
    var guest: Guest?
    var followTask: Task<Void, Never>?
    var jamUpdates: JamUpdates?
    @Published public internal(set) var listeningAlong: JamPage?
    @Published public internal(set) var jamPaused = false


    var remoteOptions: RemoteQueueOptions? {
        RemoteQueueOptions(current: index, count: queue.count, preview: !preview.target.allowsQueueSettings || current == nil,
                           repeatMode: repeatMode, order: upcomingOrder)
    }

    func previewChanged() {
        if preview.target != .queue, guestDJTask != nil { cancelGuestDJ() }
        #if os(iOS) || os(tvOS)
        if preview.playing { remote.activate(self) }
        #endif
        publish()
    }

    func publish() {
        #if os(iOS) || os(tvOS)
        remote.update(self, running: transportRunning)
        #endif
    }

    private func activate() throws {
        #if os(iOS) || os(tvOS)
        let audio = AVAudioSession.sharedInstance()
        try audio.setCategory(.playback, mode: .default)
        try audio.setActive(true)
        #if os(iOS)
        if outputDisconnected { outputDisconnected = false }
        #endif
        refreshOutput()
        remote.activate(self)
        #endif
    }

    private func watchAudioSession() {
        #if os(iOS) || os(tvOS)
        let center = NotificationCenter.default
        center.publisher(for: AVAudioSession.interruptionNotification)
            .receive(on: DispatchQueue.main).sink { [weak self] note in
                guard let self, let raw = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
                      let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
                if type == .began {
                    let active = playing
                    var disconnected = false
                    #if os(iOS)
                    if #available(iOS 17.0, *) {
                        disconnected = note.userInfo?[AVAudioSessionInterruptionReasonKey] as? UInt ==
                            AVAudioSession.InterruptionReason.routeDisconnected.rawValue
                    }
                    #endif
                    interruptAudio()
                    interruption.begin(wasPlaying: active, routeDisconnected: disconnected)
                } else if type == .ended {
                    let options = note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
                    let allowed = AVAudioSession.InterruptionOptions(rawValue: options).contains(.shouldResume)
                    // The alarm task can still be suspended when the system wakes us.
                    checkSleep()
                    if interruption.end(permitted: allowed) { resume() }
                }
            }.store(in: &observers)
        center.publisher(for: AVAudioSession.routeChangeNotification)
            .receive(on: DispatchQueue.main).sink { [weak self] note in
                self?.refreshOutput()
                guard let reason = note.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt else { return }
                #if os(iOS)
                if reason == AVAudioSession.RouteChangeReason.newDeviceAvailable.rawValue { self?.outputDisconnected = false }
                #endif
                guard reason == AVAudioSession.RouteChangeReason.oldDeviceUnavailable.rawValue else { return }
                #if os(iOS)
                self?.outputDisconnected = true
                #endif
                self?.interruptAudio()
            }.store(in: &observers)
        #endif
    }

    public enum Refill { case loading, retry }
    @Published public internal(set) var queueRefill: Refill?


    @Published public internal(set) var queueName: QueueName?


    // Never persist write permission across a queue replacement, logout or restart.
    @Published public internal(set) var sharedQueue: AccountQueue?
    @Published public internal(set) var sharingStopped = false
    var pauseSave: Task<Void, Never>?


    #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
    // Only synthetic tests get transport diagnostics. Never include URLs or titles.
    var fixtureMixing: Bool { smart.mixing }
    var fixtureScans: Int { smart.fixtureScans }
    var fixtureHandoffs: Int { smart.fixtureHandoffs }
    var fixtureWaitingForNextRetry: Bool { declined?.status == .fadeWaiting && upcoming == nil }

    var fixtureSettledPosition: Double? {
        guard !seekState.pending, let item = active?.item, engine.currentItem === item else { return nil }
        let time = item.playbackSeconds
        return time.isFinite ? time : nil
    }

    var fixtureTransport: String {
        let item = engine.currentItem
        let wait = engine.reasonForWaitingToPlay?.rawValue ?? "none"
        let phase = smartFadeStatus?.text(.en) ?? "none"
        return "fade=\(phase) scans=\(smart.fixtureScans) handoffs=\(smart.fixtureHandoffs) " +
            "preroll=\(smart.fixturePreroll) standbyEmpty=\(smart.incoming?.item.isPlaybackBufferEmpty == true) " +
            "play=\(playing) rate=\(engine.rate) engine=\(engine.status.rawValue) " +
            "state=\(engine.timeControlStatus.rawValue) waiting=\(wait) item=\(item?.status.rawValue ?? -1) " +
            "clock=\(item?.playbackSeconds ?? -1) buffered=\(bufferedProgress) " +
            "seek=\(seekState.pending) recovery=\(reconnecting) sound=\(active?.sound.ready == true)"
    }
    #endif

    func startItem(stageOriginal: Bool = false, bypassCache: Bool = false) {
        guard let session else { return }
        // A failed AVPlayer cannot be revived by swapping its item. Rebuild
        // only the failed transport after clearItem has detached both decks.
        if engine.status == .failed {
            engine = AVQueuePlayer()
            #if os(iOS)
            engine.allowsExternalPlayback = true
            #endif
            engine.defaultRate = speed
            applyVolume()
        }
        let start = position
        refill()
        do { try activate() } catch { fail(.audioSession); return }
        do {
            let deck = try PlaybackItem(source(at: index, bypassCache: bypassCache), session: session, downloads: downloads,
                                        routeRevision: preferences.routeRevision, stageOriginal: stageOriginal)
            if let retryGain {
                deck.sound.restoreGain(retryGain)
                self.retryGain = nil
            }
            active = deck
            if start > 0 { seekState.set(start) }
            engine.insert(deck.item, after: nil)
            watch(deck)
            refreshSound()
            observeTransport()
            timer = Timer.publish(every: 0.5, on: .main, in: .common).autoconnect().sink { [weak self] _ in
                self?.tick()
            }
            playing = true
            if seekState.pending { applySeek() } else { playAfterInitialGain() }
        } catch { fail(.classify(error, fallback: .response)) }
    }

    private func playAfterInitialGain() {
        guard let deck = active else { return }
        deck.sound.startWhenPrepared { [weak self, weak deck] in
            guard let self, let deck, active === deck, engine.currentItem === deck.item,
                  playing, !failed, !ended, !seekState.pending else { return }
            engine.play()
        }
    }

    private func applySeek() {
        guard !failed, !ended, let item = active?.item, engine.currentItem === item,
              let target = seekState.begin(ready: item.status == .readyToPlay) else { return }
        item.seek(to: CMTime(seconds: target.seconds, preferredTimescale: 1000),
                  toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak item] finished in
            DispatchQueue.main.async {
                guard let self, let item, self.active?.item === item, self.engine.currentItem === item,
                      !self.failed, !self.ended else { return }
                switch self.seekState.complete(target.id, finished: finished, playing: self.playing,
                                               itemFailed: item.status == .failed || item.error != nil,
                                               landed: item.playbackSeconds) {
                case .ignore: return
                case .seekAgain: self.applySeek(); return
                case .failed: self.fail(); return
                case .resume: self.playAfterInitialGain()
                case .stayPaused: break
                }
                self.tick()
                self.checkpoint()
                self.publish()
            }
        }
    }

    private func updatePosition(_ item: AVPlayerItem, length: Double) {
        let seconds = seekState.awaitingMedia ? position : seekState.position(clock: item.playbackSeconds, previous: position)
        if seconds != position { position = seconds }
        let label = clock(seconds) + " / " + clock(length)
        if label != elapsed { elapsed = label }
        if seconds.isFinite && length.isFinite && length > 0 {
            let next = min(1, max(0, seconds / length))
            if next != progress { progress = next }
        }
    }

    private func skipSilenceIfNeeded(deck: PlaybackItem, length: Double) {
        let sound = preferences.sound
        guard sound.skipSilence, !usesExternalAudio, playing, !seekState.pending, !seekState.awaitingMedia,
              !smart.mixing, engine.timeControlStatus == .playing, canSeek,
              length.isFinite, length > 0, let spans = deck.sound.silenceSpans, !spans.isEmpty else { return }
        guard let action = SilenceScanner.skipAction(
            at: position,
            duration: length,
            spans: spans,
            minMs: sound.silenceMinMs,
            lastSkippedEnd: deck.sound.lastSkippedSilenceEnd
        ) else { return }
        switch action {
        case .seek(let target):
            guard target > position + 0.05 else { return }
            deck.sound.lastSkippedSilenceEnd = target
            seek(to: target)
        case .advanceToEnd(let target):
            deck.sound.lastSkippedSilenceEnd = length
            if target > position + 0.05 {
                seek(to: target)
            }
        }
    }

    private func tick() {
        advanceIfNeeded()
        guard let deck = active, !ended, !failed else { return }
        if !seekState.pending, deck.pendingEnd.takeIfOverdue() {
            // No automatic promotion followed the end notification. Recheck
            // the live queue, sleep timer and repeat policy exactly once.
            finishBoundary(deck)
            return
        }
        let item = deck.item
        guard engine.currentItem === item else { return }
        // A download may start before NWPathMonitor reports a usable path,
        // or the network can return with this item paused. Refresh metadata
        // without rebuilding the prepared queue or restarting playback.
        if wantsLoudness != loudness.lookupEnabled { refreshLoudness() }
        let length = trackLength(item)
        let available = length.isFinite && length > 0 && length <= 604800 && !item.seekableTimeRanges.isEmpty
        if canSeek != available { canSeek = available; publish() }
        if seekState.awaitingMedia {
            // Hold the requested time until the decoder has data. Otherwise
            // the advancing timebase itself looks like growing buffer coverage.
            seekState.checkMedia(stream: recoverableSource, empty: item.isPlaybackBufferEmpty,
                                 likely: item.isPlaybackLikelyToKeepUp, bufferedAhead: loadedBufferEnd - position,
                                 availableLocally: deck.availableLocally)
        }
        updatePosition(item, length: length)
        skipSilenceIfNeeded(deck: deck, length: length)
        if rendering != transportRunning {
            rendering = transportRunning
            publish()
        }
        observeListen(sampledPosition: position)
        if length.isFinite && length > 0 && duration != length {
            duration = length
            if (preferences.songFade(current?.id ?? "") ?? preferences.fades.defaults).enabled { applySound() }
            publish()
        }
        if playing && ProcessInfo.processInfo.systemUptime - lastSave >= 30 { checkpoint() }
        let bufferEnd = loadedBufferEnd
        let pendingStream = canRecoverStream && item.status == .readyToPlay && seekState.pending
        if recovery.seekStalled(pendingStream ? seekState.waitingFor : nil, buffered: bufferEnd) {
            if deck.retryable == false { fail() } else { recoverStream() }
            return
        }
        let watchClock = canRecoverStream && !seekState.pending && deck.sound.ready &&
            item.status == .readyToPlay
        if recovery.clockStalled(monitor: watchClock, position: position, buffered: bufferEnd) {
            if deck.retryable == false { fail() } else { recoverStream() }
            return
        }
        recovery.observed(position: position, rendering: transportRunning)
        if playing && !seekState.pending && item.status == .readyToPlay &&
            engine.timeControlStatus == .paused && item.isPlaybackLikelyToKeepUp && deck.sound.ready {
            // AVPlayer can drop to paused after a buffer underrun even once data recovers.
            engine.play()
        }
        let incomplete = !(length.isFinite && length > 0 && bufferEnd >= length - 0.5)
        let stalledWaiting = playing && !seekState.pending && (
            (seekState.awaitingMedia && deck.sound.ready) ||
            engine.timeControlStatus == .waitingToPlayAtSpecifiedRate ||
            (engine.timeControlStatus == .paused && item.status == .readyToPlay &&
             deck.sound.ready && !item.isPlaybackLikelyToKeepUp)
        )
        if recovery.stalled(waiting: stalledWaiting,
                            changedRoute: active?.routeRevision != preferences.routeRevision,
                            buffered: incomplete ? bufferEnd : nil),
           canRecoverStream {
            if active?.retryable == false { fail() }
            else { recoverStream() }
            return
        }
        if playing && !seekState.pending && !seekState.awaitingMedia { prepareNext(); prepareTransition(); fillStation() }
    }

    private func watch(_ deck: PlaybackItem) {
        itemObservers.removeAll()
        let item = deck.item
        item.publisher(for: \.status).receive(on: DispatchQueue.main)
            .sink { [weak self, weak deck] status in
                guard let self, let deck, active === deck else { return }
                if status == .failed { streamFailed(item.error) }
                else if status == .readyToPlay {
                    applySeek(); prepareNext(); applySound()
                    if playing && !seekState.pending && !seekState.awaitingMedia { prepareTransition() }
                }
            }.store(in: &itemObservers)
        NotificationCenter.default.publisher(for: .AVPlayerItemPlaybackStalled, object: item)
            .receive(on: DispatchQueue.main).sink { [weak self, weak deck] _ in
                guard let self, let deck, active === deck, !ended, !failed, playing, !seekState.pending else { return }
                recovery.notePlaybackStalled()
                if deck.item.isPlaybackLikelyToKeepUp && deck.sound.ready {
                    engine.play()
                }
            }.store(in: &itemObservers)
        item.publisher(for: \.isPlaybackLikelyToKeepUp).dropFirst().receive(on: DispatchQueue.main)
            .sink { [weak self, weak deck] likely in
                guard let self, let deck, active === deck, likely, !ended, !failed, playing, !seekState.pending,
                      engine.currentItem === deck.item, engine.timeControlStatus != .playing,
                      deck.sound.ready else { return }
                engine.play()
            }.store(in: &itemObservers)
        NotificationCenter.default.publisher(for: .AVPlayerItemFailedToPlayToEndTime, object: item)
            .receive(on: DispatchQueue.main).sink { [weak self, weak deck] note in
                guard let self, let deck, active === deck else { return }
                streamFailed(note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error ?? deck.item.error)
            }.store(in: &itemObservers)
        NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime, object: item)
            .receive(on: DispatchQueue.main).sink { [weak self, weak deck] _ in
                guard let self, let deck, active === deck else { return }
                if engine.currentItem === deck.item {
                    guard !seekState.pending else { return }
                    if upcoming != nil {
                        deck.pendingEnd.reported()
                        return
                    }
                }
                finishBoundary(deck)
            }.store(in: &itemObservers)
    }

    func advanceIfNeeded() {
        guard !ended, !failed, let active, let next = upcoming, engine.currentItem === next.item else { return }
        finishBoundary(active)
    }

    func finishBoundary(_ outgoing: PlaybackItem) {
        guard active === outgoing, !ended, !failed else { return }
        if outgoing.item.status == .failed { streamFailed(outgoing.item.error); return }
        if !smart.mixing { smart.cancel() }
        let wasPlaying = playing
        finishListen(ended: true)
        seekState = PlaybackSeek()
        let shouldPause = sleepTimer.check(playing: false) || sleepTimer.transition(automatic: true)
        sleepLabel = sleepTimer.label()
        let advanced = upcoming.flatMap { engine.currentItem === $0.item ? $0 : nil }
        switch PlaybackSource.boundary(index: index, queue: queue, repeatMode: repeatMode, advanced: advanced?.source,
                                       playing: wasPlaying, sleep: shouldPause) {
        case .promote:
            guard let next = advanced else { return }
            active = next
            recovery = StreamRecovery()
            upcoming = nil
            declined = nil
            stopWaveforms()
            smart.retire(outgoing)
            occurrence = UUID()
            index = next.source.index
            upcomingOrder.consume(through: index)
            current = queue[index]
            position = 0
            duration = 0
            progress = 0
            elapsed = "0:00 / –:––"
            canSeek = false
            watch(next)
            if engine.timeControlStatus == .playing { next.sound.started() }
            refreshSound()
            checkpoint()
            refill()
            publish()
            observeListen()
            scheduleGuestDJForCurrentTrack()
            return
        case .select(let destination):
            ended = true
            select(destination)
            return
        case .stop:
            ended = true
            // AVQueuePlayer may already have removed the item. Publish the
            // decoded end instead of leaving the final half-second tick onscreen.
            if let end = PlaybackEnd.finalTime(decodedDuration: outgoing.item.duration.seconds) {
                duration = end
                position = end
                elapsed = clock(end) + " / " + clock(end)
            }
        }
        if guest?.host != nil {
            if shouldPause { jamPaused = true }
            jamUpdates?.refresh()
        }
        pause()
        discardNext()
        progress = 1
        if wasPlaying && !shouldPause {
            resumeOnRefill = pending != nil || feed.waiting
            if !resumeOnRefill { continueRadio() }
        }
    }

    func trackLength(_ item: AVPlayerItem?) -> Double {
        if let seconds = item?.duration.seconds, seconds.isFinite, seconds > 0 { return seconds }
        return current?.durationSeconds ?? .nan
    }

    func milliseconds(_ seconds: Double?) -> Int64? {
        guard let seconds, seconds.isFinite, seconds >= 0, seconds < 1e9 else { return nil }
        return Int64(seconds * 1000)
    }

    private func observeListen(sampledPosition: Double? = nil) {
        guard !failed, !ended, let current, let item = engine.currentItem, item === active?.item else { return }
        let audible = transportRunning
        // Give the playing file priority, leaving time to prepare the next transition.
        var extend = audible && active?.availableLocally == false && preferences.canBufferCurrentSong
        #if os(iOS)
        extend = extend && !engine.isExternalPlaybackActive
        let deferUpcoming = extend && active?.deferUpcoming(remaining: duration - position) == true
        if audible && !engine.isExternalPlaybackActive && !deferUpcoming {
            downloads?.followQueue(queue, current: index, repeatMode: repeatMode, sleepTracks: sleepTimer.tracks)
        } else { downloads?.stopAhead() }
        #endif
        if let active, !active.availableLocally {
            active.updateBuffer(duration: duration, enabled: extend)
        }
        if audible {
            active?.beganPlaying(downloads: downloads)
            active?.sound.started()
        }
        let offset = sampledPosition ?? playbackPosition
        reporter?.observe(track: current, position: milliseconds(offset) ?? 0,
                          duration: milliseconds(trackLength(item)) ?? 0, playing: audible, speed: speed)
    }

    private func finishListen(ended: Bool = false) {
        guard let item = active?.item else { return }
        let offset = seekState.awaitingMedia ? position : seekState.position(clock: item.playbackSeconds, previous: position)
        reporter?.finish(position: milliseconds(offset),
                         duration: milliseconds(trackLength(item)), ended: ended)
    }

    private var canRecoverStream: Bool { playing && recoverableSource }

    private var recoverableSource: Bool {
        !ended && !failed && !reconnecting && guest == nil && session?.offlineOnly == false &&
            active != nil && active?.source.file == nil && preview.target == .queue
    }

    private func streamFailed(_ error: Error?) {
        if canRecoverStream && (active?.retryable ?? StreamFailure.transportError(error)) { recoverStream() }
        else if let problem = active?.problem { fail(problem) }
        else if active?.source.file != nil { fail(.localFile) }
        else { fail(.classify(error, fallback: .decoder)) }
    }

    private func recoverStream() {
        guard let current, recovery.begin() else { fail(active?.problem ?? .network); return }
        // Clear both decks and stop the history clock. Keep the same listen open
        // across attempts, even if AVFoundation has already reset its item time.
        let offset = position
        reporter?.interrupt(track: current, position: milliseconds(offset) ?? 0)
        clearItem(retrying: true)
        showPaused(at: offset)
        canSeek = false
        playing = true
        reconnecting = true
        checkpoint()
        publish()
        reconnectTask = Task { @MainActor [weak self] in
            while !Task.isCancelled {
                do { try await Task.sleep(nanoseconds: 500_000_000) } catch { return }
                guard let self, !Task.isCancelled, reconnecting else { return }
                checkSleep()
                guard reconnecting, playing, guest == nil, session?.offlineOnly == false else { return }
                switch recovery.step(online: preferences.online, position: position) {
                case .wait: continue
                case .stop: pause(); return
                case .reopen:
                    reconnecting = false
                    reconnectTask = nil
                    startItem()
                    return
                }
            }
        }
    }

    private func cancelRecovery() {
        reconnectTask?.cancel()
        reconnectTask = nil
        recovery = StreamRecovery()
        if reconnecting {
            reconnecting = false
            failed = true
        }
    }

    private func fail(_ reason: PlaybackProblem? = nil) {
        guard !failed, !ended else { return }
        playbackProblem = reason ?? active?.problem ?? .stopped
        canSeek = false
        failed = true
        // A failed item can already have a reset clock. Keep the last published
        // position for both the paused report and the replacement item's seek.
        if let current { reporter?.interrupt(track: current, position: milliseconds(position) ?? 0) }
        pause()
        discardNext()
    }

    public func previous() { skip(forward: false, allowRestart: true) }
    public func previousTrack() { skip(forward: false) }
    public func next() { skip(forward: true) }

    private func skip(forward: Bool, allowRestart: Bool = false) {
        if hostControl(forward ? .next : .previous) { return }
        requests.cancel()
        advanceIfNeeded()
        guard preview.target.allowsNavigation else { return }
        if preview.target == .sample { preview.select(preview.index + (forward ? 1 : -1)); return }
        if allowRestart && PlaybackSource.shouldRestart(index: index, count: queue.count, repeatMode: repeatMode,
                                                        position: canSeek && !failed ? playbackPosition : nil) {
            seek(to: 0)
            return
        }
        if forward && canPageForward && current != nil && index == queue.count - 1 {
            requests.requestNextPage(occurrence: occurrence)
            refill(manual: true)
            return
        }
        if forward && canRequestStationNext {
            // A queue has either a station or a page cursor. Join the station plan
            // using the same one-shot occurrence guard as a paged skip.
            requests.requestNextPage(occurrence: occurrence)
            fillStation(retry: true)
            return
        }
        if forward && canAutoplayNext {
            continueRadio(manual: true)
            return
        }
        guard let target = PlaybackSource.skip(index: index, count: queue.count, repeatMode: repeatMode,
                                               forward: forward) else { return }
        // Explicit queue selection starts playback. A transport skip preserves Pause.
        if target != index { manualChange() }
        select(target, play: playing)
    }

    public func seek(by seconds: Double) {
        advanceIfNeeded()
        seek(to: (preview.target == .sample ? preview.position : position) + seconds)
    }

    public func seek(to seconds: Double, for expected: UUID? = nil) {
        // The queue can advance before the notification reaches the UI.
        // Never apply a drag from the outgoing song to its successor.
        advanceIfNeeded()
        if let expected, expected != occurrence { return }
        requests.cancel()
        guard preview.target.allowsNavigation else { return }
        if preview.target == .sample { preview.seek(seconds); return }
        guard seconds.isFinite, current != nil, !failed else { return }
        if guestDJTask != nil { cancelGuestDJ() }
        if ended {
            // AVQueuePlayer may already have removed the final item.
            guard duration > 0 else { return }
            select(index, start: max(0, min(seconds, duration - 0.001)), play: false)
            return
        }
        if active == nil {
            guard let target = PausedTimeline(track: current, offset: position).seek(seconds) else { return }
            showPaused(at: target)
            checkpoint()
            publish()
            return
        }
        active?.pendingEnd.cancel()
        resetTransition()
        stopRadio()
        position = max(0, min(seconds, duration > 0 ? duration - 0.001 : 604800))
        if active?.albumIntro == true {
            active?.albumIntro = false
            applySound()
        }
        recovery.resetProgress()
        seekState.set(position)
        rendering = false
        hostControl(.reportSeek)
        engine.pause()
        observeListen()
        applySeek()
        progress = duration > 0 ? min(1, position / duration) : 0
        elapsed = clock(position) + " / " + clock(duration > 0 ? duration : .nan)
        checkpoint()
        publish()
    }

    public func toggle() {
        switch preview.target {
        case .unavailable: pause()
        case .sample: preview.toggle()
        case .queue: if playing || radioStatus == .finding { pause() } else { resume() }
        }
    }

    public func resume() {
        if guest != nil { pauseJam(false); return }
        resumeEngine(manual: true)
    }

    func resumeEngine(manual: Bool = false) {
        requests.cancel()
        switch preview.target {
        case .unavailable: return
        case .sample: preview.resume(); return
        case .queue: break
        }
        guard current != nil, !playing else { return }
        if radioStatus == .finding { stopRadio() }
        interruption.cancel()
        if failed {
            let onlineRetry = manual && preferences.online && session?.offlineOnly == false
            let metered = preferences.metered
            let stage = onlineRetry && active?.source.retryAsFile(problem: playbackProblem, position: position,
                                                                 metered: metered) == true
            let bypass = onlineRetry && !metered && playbackProblem == .localFile && active?.source.fromCache == true
            cancelRecovery()
            let offset = position
            clearItem(retrying: true)
            position = offset
            startItem(stageOriginal: stage, bypassCache: bypass)
            return
        }
        if ended { select(index); return }
        if engine.currentItem == nil { select(index, start: position); return }
        do {
            try activate()
            playing = true
            if seekState.pending { applySeek() } else { playAfterInitialGain() }
            refill()
        } catch { fail(.audioSession) }
    }

    private func interruptAudio() {
        if guest != nil { jamPaused = true; jamUpdates?.refresh() }
        requests.cancel()
        preview.close()
        pauseForPreview()
    }

    public func pause() {
        if guest != nil && !ended { jamPaused = true; jamUpdates?.refresh() }
        requests.cancel()
        let wasPlaying = playing
        preview.pause()
        pauseForPreview()
        if wasPlaying { sharePausedPosition() }
    }

    func pauseForPreview() {
        cancelRecovery()
        downloads?.stopAhead()
        advanceIfNeeded()
        // A terminal failure or queue end suppresses observeListen(). Stop
        // the current transfer here even if the engine was already paused.
        active?.updateBuffer(duration: duration, enabled: false)
        resetTransition()
        stopRadio()
        interruption.cancel()
        resumeOnRefill = false
        engine.pause()
        playing = false
        // Pause can land between half-second UI ticks. Save the stopped clock
        // without losing a pending seek or accepting a failed item's reset clock.
        if !failed, !ended, let item = engine.currentItem, item === active?.item, item.status == .readyToPlay {
            updatePosition(item, length: trackLength(item))
        }
        checkpoint()
        publish()
    }

    func clearItem(retrying: Bool = false) {
        if !retrying {
            cancelRecovery()
            retryGain = nil
        } else if let active {
            // Snapshot before close() resets the processor. A failed reopen
            // can leave no item at all, so keep the last snapshot in that case.
            retryGain = active.sound.gainForRetry
        }
        downloads?.stopAhead()
        stopWaveforms()
        smart.cancel()
        transportObservers.removeAll()
        rendering = false
        preview.close()
        if !ended && !retrying {
            // A second failure can occur before the new item exists.
            if failed { reporter?.finish(position: milliseconds(position), duration: nil, ended: false) }
            else { finishListen() }
        }
        seekState = PlaybackSeek()
        stopRadio()
        occurrence = UUID()
        canSeek = false
        itemObservers.removeAll()
        timer = nil
        interruption.cancel()
        resumeOnRefill = false
        playing = false
        duration = 0
        engine.pause()
        engine.removeAllItems()
        active?.close()
        active = nil
        upcoming?.close()
        upcoming = nil
        declined = nil
        playbackProblem = nil
        failed = false
        ended = false
        position = 0
        progress = 0
        elapsed = "0:00 / –:––"
    }

    public func stop(forget: Bool = false) {
        preferences.localLoudness.clear()
        handoff.close()
        stopListeningAlong()
        shareOnPause()
        requests.leave()
        observers.removeAll()
        artwork.clear()
        queueCovers.clear()
        albumCovers.clear()
        resetSleep()
        if forget, let downloadSession {
            UserDefaults.standard.removeObject(forKey: "offline." + downloadSession.offlineScope)
        }
        downloadSession = nil
        downloads?.close(forget: forget)
        downloads = nil
        if forget { cache?.save(nil) } else { checkpoint() }
        cache = nil
        detachStation()
        cancelRefill()
        cancelGuestDJ(resetInjected: true)
        guestDJSound = nil
        if forget {
            guestDJ = .off
            UserDefaults.standard.removeObject(forKey: Self.guestDJKey)
        }
        queueID = UUID()
        windowStart = 0
        continuation = nil
        #if os(iOS)
        // Ending a preview can synchronously publish the prior song.
        remote.widget = nil
        widgetSink = nil
        #endif
        clearItem()
        #if os(iOS) || os(tvOS)
        remote.clear()
        if session != nil { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        #endif
        upcomingOrder = UpcomingOrder(count: 0)
        queue = []
        previousQueue = nil
        queueName = nil
        peakCache.removeAll()
        loudness.clear()
        offlineHistory?.close(forget: forget)
        offlineHistory = nil
        reporter = nil
        session = nil
        current = nil
        if forget { OtoHariIntentBridge.shared.detach(self) }
    }
}
#endif
