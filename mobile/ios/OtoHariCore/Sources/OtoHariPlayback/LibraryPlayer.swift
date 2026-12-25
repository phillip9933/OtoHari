#if canImport(AVFoundation)
import AVFoundation
import CoreGraphics
import Combine
import OtoHariCore

@MainActor
public final class LibraryPlayer: ObservableObject {
    private var engine = AVQueuePlayer()
    private var transportObservers = Set<AnyCancellable>()
    private let smart = SmartTransition()
    private let timelineReader = EdgeReader()
    private let waveformRequests = WaveformRequests()

    private func stopWaveforms() {
        waveformPrefetchTask?.cancel()
        waveformPrefetchTask = nil
        waveformRequests.cancel()
        timelineReader.stop()
    }
    private var peakCache = [(key: String, peaks: [Float])]()
    private var waveformPrefetchTask: Task<Void, Never>?

    private func waveformDiskCache() -> WaveformDiskCache? {
        guard let session else { return nil }
        return WaveformDiskCache(scopeKey: session.offlineScope)
    }

    public var isWaveformReady: Bool {
        guard let active else { return false }
        return engine.currentItem === active.item
    }

    // The same song may finish downloading after the first streaming scan
    // failed. A disk-only retry can use either copy without opening a stream.
    public var hasLocalWaveformSource: Bool {
        guard let active, engine.currentItem === active.item else { return false }
        return active.bufferedAudio != nil || active.source.file != nil ||
            downloads?.playable(active.source.track.id) != nil
    }

    public func waveform(for token: UUID, bufferOnly: Bool = false, onProgress: (@MainActor ([Float]) -> Void)? = nil) async -> [Float] {
        guard !Task.isCancelled, token == occurrence, let active, engine.currentItem === active.item,
              duration > 0, duration <= 3600, !failed else { return [] }
        let key = active.source.track.waveformKey(duration: duration)
        if let cached = peakCache.first(where: { $0.key == key }) {
            scheduleNextWaveformPrefetch()
            return cached.peaks
        }
        return await waveformRequests.read(token, progress: onProgress) { [weak self] report in
            guard let self, self.occurrence == token, self.active === active else { return [] }
            return await self.analyzeWaveform(active, token: token, bufferOnly: bufferOnly, onProgress: report)
        }
    }

    private func analyzeWaveform(_ active: PlaybackItem, token: UUID, bufferOnly: Bool,
                                 onProgress: @escaping WaveformRequests.Progress) async -> [Float] {
        let id = active.source.track.id
        let length = duration
        let key = active.source.track.waveformKey(duration: length)
        waveformPrefetchTask?.cancel()
        waveformPrefetchTask = nil
        let disk = waveformDiskCache()
        let restored = await disk?.lookup(key)
        guard !Task.isCancelled, occurrence == token, self.active === active else { return [] }
        if let restored {
            storePeakCache(key: key, peaks: restored)
            scheduleNextWaveformPrefetch()
            return restored
        }
        // A playback-cache save may have finished since the deck opened.
        // The retry must never create a new network asset, including if
        // the original player item was retired while we read the cache.
        // Even the first scan can start after the original or conversion finished buffering.
        // Decode its file directly instead of routing each read through the loader.
        let buffered = active.bufferedAudio
        defer { withExtendedLifetime(buffered) {} }
        let localFile = active.source.file ?? downloads?.playable(id)?.file ?? buffered?.url
        guard !bufferOnly || localFile != nil else { return [] }
        guard localFile != nil || preferences.online else { return [] }
        let peaks: [Float]
        if let file = localFile, let saved = await downloads?.waveform(id, file: file) {
            peaks = saved
        } else {
            guard !Task.isCancelled, occurrence == token, self.active === active,
                  let scan = localFile.map({ AudioAssetUse.analysis.asset(at: $0) }) ?? active.independentAsset()
            else { return [] }
            let result = await timelineReader.waveform(scan, duration: length) { prefix in
                Task { @MainActor in onProgress(prefix) }
            }
            // Some temporary files have no extension. If a codec needs the original
            // MIME type, the item loader can serve the same bytes with that type.
            if result.isEmpty, !bufferOnly, let buffered, localFile == buffered.url,
               !Task.isCancelled, occurrence == token, self.active === active,
               active.bufferedAudio?.url == buffered.url, preferences.online,
               let typed = active.independentAsset() {
                peaks = await timelineReader.waveform(typed, duration: length) { prefix in
                    Task { @MainActor in onProgress(prefix) }
                }
            } else { peaks = result }
        }
        guard !Task.isCancelled, occurrence == token, self.active === active, !peaks.isEmpty else { return [] }
        storePeakCache(key: key, peaks: peaks)
        disk?.store(key, peaks: peaks)
        scheduleNextWaveformPrefetch()
        return peaks
    }

    private func storePeakCache(key: String, peaks: [Float]) {
        peakCache.removeAll { $0.key == key }
        peakCache.append((key, peaks))
        if peakCache.count > 64 { peakCache.removeFirst() }
        let length = duration > 0 ? duration : (current?.durationSeconds ?? 0)
        if let current, length > 0, current.waveformKey(duration: length) == key {
            publish()
        }
    }

    var cachedMiniWaveform: [Double] {
        let length = duration > 0 ? duration : (current?.durationSeconds ?? 0)
        guard let current, length > 0 else { return [] }
        let key = current.waveformKey(duration: length)
        guard let cached = peakCache.first(where: { $0.key == key }) else { return [] }
        return MiniWaveform.downsample(cached.peaks)
    }

    private func isNext(_ key: String, at position: Int, after token: UUID) -> Bool {
        guard occurrence == token, position == following, queue.indices.contains(position),
              let length = queue[position].durationSeconds else { return false }
        return queue[position].waveformKey(duration: length) == key
    }

    private func scheduleNextWaveformPrefetch() {
        guard let nextIndex = following, session != nil else { return }
        let nextTrack = queue[nextIndex]
        guard let nextDuration = nextTrack.durationSeconds, nextDuration > 0, nextDuration <= 3600 else { return }
        let key = nextTrack.waveformKey(duration: nextDuration)
        guard !peakCache.contains(where: { $0.key == key }) else { return }
        let token = occurrence
        waveformPrefetchTask?.cancel()
        waveformPrefetchTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard !Task.isCancelled, self?.isNext(key, at: nextIndex, after: token) == true else { return }
            let disk = self?.waveformDiskCache()
            if let restored = await disk?.lookup(key) {
                if !Task.isCancelled, let self, self.isNext(key, at: nextIndex, after: token) {
                    self.storePeakCache(key: key, peaks: restored)
                }
                return
            }
            // A queue download may finish after the delay. Never hold the player
            // alive while waiting or open a stream to prepare an unseen graph.
            guard !Task.isCancelled, let file = await self?.downloads?.upcomingWaveformFile(nextTrack.id),
                  !Task.isCancelled, let self, self.isNext(key, at: nextIndex, after: token) else { return }
            let peaks: [Float]
            if let saved = await self.downloads?.waveform(nextTrack.id, file: file) {
                peaks = saved
            } else {
                guard !Task.isCancelled else { return }
                peaks = await self.timelineReader.prefetchWaveform(AVURLAsset(url: file), duration: nextDuration)
            }
            guard !Task.isCancelled, self.isNext(key, at: nextIndex, after: token), !peaks.isEmpty else { return }
            self.storePeakCache(key: key, peaks: peaks)
            disk?.store(key, peaks: peaks)
        }
    }

    private var transportRunning: Bool {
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

    private func observeTransport() {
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

    private func resetTransition() {
        smart.cancel()
        applySound()
    }

    public func setSmartFade(_ ms: Int) {
        preferences.setSmartFade(ms)
        resetTransition()
        refreshSound()
        if playing && !seekState.pending && !seekState.awaitingMedia { prepareTransition() }
    }

    private var usesExternalAudio: Bool {
        #if os(iOS)
        if engine.isExternalPlaybackActive { return true }
        #endif
        return preferences.equalizer.output?.external == true
    }

    // Read only from the current track’s signal report. Never expose file
    // URLs, session information, or raw decoder errors.
    public var smartFadeStatus: InterfaceLabel? {
        guard preferences.smartFade > 0, !smart.mixing, let current, let following,
              following == index + 1, queue.indices.contains(following) else { return nil }
        guard !usesExternalAudio else { return .fadeExternal }
        let next = queue[following]
        let profile = preferences.transitionProfile(current.id, next.id)
        if let reason = SmartFade.exclusion(current, next, shuffled: upcomingOrder.shuffled, profile: profile) {
            return reason
        }
        if upcoming == nil, let declined, declined.source == source(at: following) { return declined.status }
        return smart.status ?? .fadeWaiting
    }

    public var smartFadeSummary: SmartFadeSummary? {
        guard preferences.smartFade > 0, !smart.mixing, let current, let following,
              following == index + 1, queue.indices.contains(following) else { return nil }
        let next = queue[following]
        if usesExternalAudio {
            let reason = "Smart Fade is paused while playing over external AirPlay or Cast output."
            return SmartFadeSummary(
                kind: .excluded,
                fromTitle: current.title, fromArtist: current.artistName,
                toTitle: next.title, toArtist: next.artistName,
                limitMs: preferences.smartFade,
                detail: reason,
                criteria: reason
            )
        }
        let profile = preferences.transitionProfile(current.id, next.id)
        if let reason = SmartFade.exclusion(current, next, shuffled: upcomingOrder.shuffled, profile: profile) {
            let detail: String
            switch reason {
            case .fadeOrdered:
                detail = "Consecutive tracks from the same album keep their original gapless mastering."
            case .fadeOverride:
                detail = "One of these songs has a per-song fade override in your fade settings."
            default:
                detail = "Smart Fade is skipped when tracks repeat back-to-back or fall outside duration limits."
            }
            return SmartFadeSummary(
                kind: .excluded,
                fromTitle: current.title, fromArtist: current.artistName,
                toTitle: next.title, toArtist: next.artistName,
                limitMs: preferences.smartFade,
                detail: detail,
                criteria: detail
            )
        }
        let nextSource = source(at: following)
        if upcoming == nil, let declined, declined.source == nextSource {
            if declined.status == .fadeWaiting {
                let detail = "Waiting briefly to retry queuing \"\(next.title)\" before scanning its intro."
                return SmartFadeSummary(
                    kind: .waiting,
                    fromTitle: current.title, fromArtist: current.artistName,
                    toTitle: next.title, toArtist: next.artistName,
                    limitMs: preferences.smartFade,
                    detail: detail,
                    criteria: detail
                )
            }
            let detail = "The next track couldn't be queued for playback."
            return SmartFadeSummary(
                kind: .failed,
                fromTitle: current.title, fromArtist: current.artistName,
                toTitle: next.title, toArtist: next.artistName,
                limitMs: preferences.smartFade,
                detail: detail,
                criteria: detail
            )
        }
        if let live = smart.summary { return live }
        let localTailReady = active?.source.file != nil || active?.bufferedAudio != nil ||
            downloads?.playable(current.id) != nil
        let localHeadReady = nextSource.file != nil || upcoming?.bufferedAudio != nil ||
            downloads?.playable(next.id) != nil
        let waitingReason: String
        if !preferences.online && (!localTailReady || !localHeadReady) {
            waitingReason = "Offline mode is active and one or both tracks aren't downloaded locally yet."
        } else if !playing {
            waitingReason = "Playback is paused — edge analysis will resume when playback continues."
        } else if active?.item.status != .readyToPlay {
            waitingReason = "Waiting for \"\(current.title)\" to finish loading before scanning transition edges."
        } else {
            waitingReason = "Preparing edge analysis for \"\(current.title)\" → \"\(next.title)\"."
        }
        return SmartFadeSummary(
            kind: .waiting,
            fromTitle: current.title, fromArtist: current.artistName,
            toTitle: next.title, toArtist: next.artistName,
            limitMs: preferences.smartFade,
            detail: waitingReason,
            criteria: waitingReason
        )
    }

    private func prepareTransition() {
        guard preferences.smartFade > 0, !usesExternalAudio, let active,
              active.item === engine.currentItem, !ended, !failed, playing,
              let following, following == index + 1, queue.indices.contains(following) else { return }
        if let upcoming, upcoming.source.index != following { return }
        let nextSource = source(at: following)
        if upcoming == nil, let declined, declined.blocks(nextSource) { return }
        let localTail = active.source.file ?? downloads?.playable(active.source.track.id)?.file ?? active.bufferedAudio?.url
        let localHead = nextSource.file ?? downloads?.playable(nextSource.track.id)?.file ?? upcoming?.bufferedAudio?.url
        if upcoming == nil && localHead == nil && (!preferences.online || session == nil) { return }
        smart.prepare(
            player: engine,
            active: active,
            next: upcoming,
            nextSource: nextSource,
            fallbackPosition: position,
            localTail: localTail,
            localHead: localHead,
            headAsset: { [weak self] in
                guard let self, let session = self.session, self.preferences.online else { return nil }
                let opus = AVURLAsset.isPlayableExtendedMIMEType("audio/ogg; codecs=\"opus\"")
                let converted = nextSource.quality.codec == .original ? nil :
                    try? session.stream(nextSource.track, quality: nextSource.quality, opusSupported: opus)
                guard let request = try? session.stream(nextSource.track) else { return nil }
                let loader = LibraryStream(request: request, converted: converted, opusSupported: opus,
                                           capture: nil, originalFormat: nextSource.track.format, stageOriginal: false)
                return (analysis: loader.makeAsset(for: .analysis),
                        precise: loader.makeAsset(for: .preciseTail),
                        close: { loader.close() })
            },
            limit: preferences.smartFade,
            profile: preferences.transitionProfile(active.source.track.id, nextSource.track.id),
            shuffled: upcomingOrder.shuffled,
            changed: { [weak self] in
                self?.objectWillChange.send()
                self?.applySound()
            }
        ) { [weak self, weak active] player, head in
            guard let self, let active else { return }
            engine = player
            self.upcoming = head
            observeTransport()
            finishBoundary(active)
        }
    }
    public let preview = PreviewPlayer()
    public let handoff = PlayerHandoff()

    // Only operate on this signed-in player's local engine. Never steer an AirPlay
    // session, a Jam, a sample, or a different account's player via DN commands.
    func allowsHandoff(_ account: DroppedNeedle.LibrarySession) -> Bool {
        guard session == nil || session?.sessionScope == account.sessionScope else { return false }
        return guest == nil && preview.item == nil && !usesExternalAudio && queueRestore == nil
    }

    func handoffSnapshot() -> QueueSnapshot? {
        guard queue.count <= 2_000, !partialQueue, guest == nil, stationStatus == nil,
              radioStatus != .finding else { return nil }
        return capture()
    }

    func receiveHandoff(_ incoming: HandoffQueue, session: DroppedNeedle.LibrarySession) -> Bool {
        guard allowsHandoff(session), !session.offlineOnly, preferences.online else { return false }
        resetSleep()
        replace(incoming.snapshot, label: nil, session: session, play: incoming.playing)
        return current != nil && !failed
    }
    public static let speeds: [Float] = [0.5, 0.75, 1, 1.25, 1.5, 1.75, 2]
    @Published public private(set) var speed: Float = 1

    @Published public private(set) var volume = 100
    @Published public private(set) var volumePolicy = OutputVolumePolicy(output: nil, externalPlayback: false)
    public var adjustableVolume: Bool { volumePolicy.playerGain }

    #if os(iOS)
    private var currentVolumePolicy: OutputVolumePolicy {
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

    private func applyVolume() {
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
    private var sleepTimer = SleepTimer()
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

    private func resetSleep() {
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

    private func manualChange() {
        if sleepTimer.tracks > 0 { resetSleep() }
    }

    public let preferences = PlaybackPreferences()
    private let loudness = LoudnessCache()
    private var active: PlaybackItem?
    private var upcoming: PlaybackItem?
    private var declined: NextPreparationFailure?
    private var itemObservers = Set<AnyCancellable>()

    public func setFades(_ pair: TrackFades?, for id: String?) {
        preferences.setFades(pair, for: id)
        resetTransition()
    }

    public func setReplayGain(_ mode: ReplayGain) {
        smart.cancel()
        preferences.replay(mode)
        refreshSound()
    }

    public func setCrossfeed(_ mode: CrossfeedMode) {
        preferences.setCrossfeed(mode)
        applySound()
    }

    public func setMonoDownmix(_ enabled: Bool) {
        preferences.setMonoDownmix(enabled)
        applySound()
    }

    public func setBalance(_ value: Double) {
        preferences.setBalance(value)
        applySound()
    }

    public func setReplayGainPreamp(_ db: Double) {
        smart.cancel()
        preferences.setReplayGainPreamp(db)
        refreshSound()
    }

    public func setUntaggedPreamp(_ db: Double) {
        smart.cancel()
        preferences.setUntaggedPreamp(db)
        refreshSound()
    }

    public func setPreventClipping(_ enabled: Bool) {
        smart.cancel()
        preferences.setPreventClipping(enabled)
        refreshSound()
    }

    public func setSkipSilence(_ enabled: Bool) {
        preferences.setSkipSilence(enabled)
        applySound()
    }

    public func setSilenceThreshold(_ db: Double) {
        preferences.setSilenceThreshold(db)
        applySound()
    }

    public func setSilenceMinMs(_ ms: Int) {
        preferences.setSilenceMinMs(ms)
        applySound()
    }

    public func resetAudioDsp() {
        smart.cancel()
        preferences.resetDsp()
        refreshSound()
    }

    public func setMusicPreset(_ name: String?) {
        preferences.music(name)
        resetTransition()
    }

    public func setOutputProfile(_ device: OutputDevice, enabled: Bool) {
        refreshOutput()
        preferences.assign(device, enabled: enabled)
        resetTransition()
    }

    public func setOutputCurve(_ expected: Equalization, _ settings: SoundSettings) {
        refreshOutput()
        preferences.edit(expected, settings: settings)
        resetTransition()
    }

    public func refreshOutput() {
        #if os(iOS) || os(tvOS)
        let output = OutputDevice.connected()
        let old = preferences.equalizer.output
        preferences.output(output)
        #if os(iOS)
        if volumePolicy != currentVolumePolicy { applyVolume() }
        #endif
        if old?.key != output?.key || old?.external != output?.external { resetTransition() }
        #endif
    }

    public var signalProcessing: SoundSettings? {
        #if os(iOS)
        let external = engine.isExternalPlaybackActive
        #else
        let external = false
        #endif
        guard !external, preferences.equalizer.output?.external != true else { return nil }
        return preferences.sound
    }

    // A failed request has a source and requested quality, but no confirmed
    // decoded format. Keep it out of the live quality badge.
    private var playbackProblem: PlaybackProblem?
    public var failedAttempt: StreamInfo? { failed ? active?.attemptedSignal : nil }
    public var playbackFailure: String? { failed ? (playbackProblem ?? .stopped).description : nil }

    public var streamInfo: StreamInfo? {
        guard let active, !failed, engine.currentItem === active.item, active.item.status == .readyToPlay else { return nil }
        return active.signal
    }

    public var upcomingPositions: [Int] {
        PlaybackSource.upcoming(index: index, count: queue.count, repeatMode: repeatMode, sleepTracks: sleepTimer.tracks)
    }

    public var stoppingAfterSong: Bool { sleepTimer.tracks == 1 }

    private var following: Int? {
        PlaybackSource.next(index: index, count: queue.count, repeatMode: repeatMode, sleepTracks: sleepTimer.tracks)
    }

    private func source(at index: Int, bypassCache: Bool = false) -> PlaybackSource {
        let track = queue[index]
        let selection = preferences.streamSelection
        let saved = downloads?.playable(track.id)
        return PlaybackSource(index: index, track: track, saved: bypassCache && saved?.cached == true ? nil : saved,
                              quality: selection.quality, wifi: selection.wifi)
    }

    private var wantsLoudness: Bool {
        (preferences.sound.gain != .off || preferences.smartFade > 0) && preferences.online
    }

    private func refreshLoudness() {
        guard wantsLoudness, let current, let session else {
            loudness.cancelRequests()
            return
        }
        let next = following.map { queue[$0].id }
        loudness.update(current: current.id, next: next,
                        fetch: session.loudness) { [weak self] in self?.applySound() }
    }

    private func refreshSound() {
        guard current != nil, session != nil, let active, active.item === engine.currentItem, !ended, !failed else { return }
        refreshLoudness()
        prepareNext()
        applySound()
    }

    // A full-screen artwork view can overlap its presenter during a transition.
    private var visualObservers = Set<UUID>()

    public func observeVisuals() -> UUID {
        let token = UUID()
        visualObservers.insert(token)
        if visualObservers.count == 1 { applySound() }
        return token
    }

    public func stopVisuals(_ token: UUID) {
        if visualObservers.remove(token) != nil && visualObservers.isEmpty { applySound() }
    }

    public func visualSample(bands: Bool) -> [Double]? {
        guard !visualObservers.isEmpty, engine.timeControlStatus == .playing,
              let active, active.item === engine.currentItem else { return nil }
        return active.sound.sample(bands: bands)
    }

    private func applySound() {
        let external = usesExternalAudio
        let join: Bool
        if let active, let upcoming, upcoming.item.status != .failed,
           upcoming.source.index == active.source.index + 1, following == upcoming.source.index {
            join = smart.protects(upcoming) || active.source.track.continuesAlbum(upcoming.source.track, shuffled: upcomingOrder.shuffled)
        } else { join = false }
        // The prepared item's intro stays protected when AVQueuePlayer promotes it.
        upcoming?.albumIntro = join
        // The standby uses its own AVPlayerItem. Give it the same live ReplayGain
        // prefetch and meter updates as the queue until it becomes the active item.
        for deck in [active, upcoming, smart.incoming].compactMap({ $0 }) {
            let track = deck.source.track
            let length = deck.item.duration.seconds
            let fades = FadeWindow(preferences.songFade(track.id) ?? preferences.fades.defaults,
                                   duration: length.isFinite && length > 0 ? length : track.durationSeconds ?? 0,
                                   keepIntro: deck.albumIntro, keepTail: deck === active && join)
            deck.sound.apply(deck.item, preferences.sound, loudness.value(track.id).filling(track.loudness),
                             fades: fades, external: external, metering: !visualObservers.isEmpty)
        }
        if let active {
            let localFile = active.source.file ?? downloads?.playable(active.source.track.id)?.file ?? active.bufferedAudio?.url
            active.sound.updateSilenceScan(localURL: localFile, settings: preferences.sound, external: external)
        }
    }

    private func discardNext() {
        guard let next = upcoming else { return }
        if !smart.mixing { smart.cancel() }
        upcoming = nil
        if engine.items().contains(where: { $0 === next.item }) { engine.remove(next.item) }
        next.close()
    }

    private func prepareNext() {
        guard let session, let active, active.item === engine.currentItem, !ended, !failed else { return }
        guard let following else { discardNext(); declined = nil; return }
        let source = source(at: following)
        // A late cache write must not tear down a working gapless or Smart Fade handoff.
        if let next = upcoming, next.item.status == .readyToPlay, next.source.canKeepPrepared(for: source) { return }
        if let next = upcoming, next.source == source {
            if next.item.status == .failed {
                declined = NextPreparationFailure(source, transportFailure: next.retryable == true, previous: declined)
                discardNext()
                applySound()
            }
            return
        }
        discardNext()
        guard declined?.blocks(source) != true, active.item.status == .readyToPlay,
              source.shouldPrepare(playing: playing, duration: trackLength(active.item), position: position,
                                   speed: speed, metered: preferences.metered,
                                   readingAhead: downloads?.willReadAhead(source.track) == true) else { return }
        guard let next = try? PlaybackItem(source, session: session, downloads: downloads,
                                           routeRevision: preferences.routeRevision) else { declined = NextPreparationFailure(source); return }
        guard engine.canInsert(next.item, after: active.item) else {
            next.close()
            declined = NextPreparationFailure(source)
            return
        }
        upcoming = next
        engine.insert(next.item, after: active.item)
        applySound()
    }

    private let feed = StationFeed()
    @Published public private(set) var stationStatus: StationStatus?

    public func startStation(_ station: Station, tracks: [Track], session: DroppedNeedle.LibrarySession, index: Int = 0) {
        guard tracks.indices.contains(index) else { return }
        replace(QueueSnapshot(tracks: tracks, index: index, offsetMs: 0, repeatMode: 0, next: nil),
                label: nil, session: session, play: true)
        feed.attach(station)
        checkpoint()
        publish()
        fillStation()
    }

    public func finishStation() {
        detachStation()
        checkpoint()
        publish()
    }

    private func detachStation() {
        if stationStatus != nil { requests.cancelNextPage() }
        if feed.waiting && ended { resumeOnRefill = false }
        feed.attach(nil)
    }

    public var canRequestStationNext: Bool {
        stationStatus != nil && guest == nil && session?.offlineOnly == false && repeatMode == 0 &&
            current != nil && index == queue.count - 1 && queue.count < StationFeed.maximumTracks && preview.target == .queue
    }

    public func steer(_ vote: StationVote? = nil) {
        if stationStatus != nil && vote != nil { requests.cancelNextPage() }
        fillStation(vote, retry: true)
    }

    private func fillStation(_ vote: StationVote? = nil, retry: Bool = false) {
        guard let session, !session.offlineOnly, stationStatus != nil, repeatMode == 0, retry || playing && !failed else { return }
        feed.request(queue, index: index, vote: vote, retry: retry, plan: { station, songs in
            try await station.next(session, queue: songs)
        }, currentIndex: { [weak self] in
            guard let self else { return -1 }
            self.advanceIfNeeded()
            return self.index
        }) { [weak self] songs, choice in
            self?.deliverStation(songs, choice)
        }
    }

    private func deliverStation(_ songs: [Track]?, _ vote: StationVote?) {
        let advance = requests.takeNextPage(occurrence: occurrence, stillLast: canRequestStationNext)
        let resume = ended && resumeOnRefill
        resumeOnRefill = false
        guard let songs else {
            if resume { resetSleep() }
            return
        }
        if !songs.isEmpty {
            let start = vote == nil ? queue.count : index + 1
            upcomingOrder.insert(at: start, count: songs.count, playNext: false)
            queue.insert(contentsOf: songs, at: start)
        }
        if advance && !ended && !songs.isEmpty { manualChange() }
        switch StationHandoff.decide(ended: ended, resumeOnRefill: resume, skip: vote == .less && playing,
                                     hasNext: queue.indices.contains(index + 1), manualNext: advance, playing: playing) {
        case .cue: select(index + 1, play: false)
        case .play: select(index + 1)
        case .stop:
            pause()
            resetSleep()
        case .stay:
            if !songs.isEmpty {
                refreshSound()
                publish()
            }
            checkpoint()
        }
    }

    private let radio = QueueRadio()
    @Published public private(set) var radioStatus: RadioStatus?

    private static let guestDJKey = "playback.guestDJ"
    @Published public private(set) var guestDJ: GuestDJMode = .off
    private var guestDJTask: Task<Void, Never>?
    private var guestDJInjectedIDs = Set<String>()
    private var guestDJLastOccurrence: UUID?

    public func setGuestDJ(_ mode: GuestDJMode) {
        guard guestDJ != mode else { return }
        guestDJ = mode
        UserDefaults.standard.set(mode.rawValue, forKey: Self.guestDJKey)
        guestDJTask?.cancel()
        guestDJTask = nil
        guestDJLastOccurrence = nil
        if mode == .off {
            guestDJInjectedIDs.removeAll()
        } else {
            scheduleGuestDJForCurrentTrack()
        }
    }

    private func cancelGuestDJ(resetInjected: Bool = false) {
        guestDJTask?.cancel()
        guestDJTask = nil
        guestDJLastOccurrence = nil
        if resetInjected { guestDJInjectedIDs.removeAll() }
    }

    private func scheduleGuestDJForCurrentTrack() {
        let mode = guestDJ
        guard mode != .off, guest == nil, stationStatus == nil, radioStatus != .finding,
              preview.target == .queue, let session, let current, queue.indices.contains(index),
              guestDJLastOccurrence != occurrence else { return }
        guestDJLastOccurrence = occurrence
        guestDJTask?.cancel()
        guestDJTask = nil

        let generation = queueID
        let token = occurrence
        let seedTrack = current
        let offlineOnly = !mode.requiresNetwork || session.offlineOnly || !preferences.online
        if offlineOnly {
            let candidates = GuestDJCandidates(localLibrary: downloads?.downloadedLibrary)
            applyGuestDJPicks(mode: mode, current: seedTrack, candidates: candidates, offlineOnly: true)
            return
        }

        guestDJTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer { if self.guestDJTask != nil && self.occurrence == token { self.guestDJTask = nil } }
            do {
                var candidates = try await session.guestDJCandidates(for: seedTrack, mode: mode)
                guard !Task.isCancelled else { return }
                guard self.guestDJ == mode, self.guest == nil, self.stationStatus == nil,
                      self.radioStatus != .finding, self.queueID == generation, self.occurrence == token,
                      self.queue.indices.contains(self.index), self.queue[self.index].id == seedTrack.id else { return }
                candidates.localLibrary = self.downloads?.downloadedLibrary
                let nowOffline = !mode.requiresNetwork || session.offlineOnly || !self.preferences.online
                self.applyGuestDJPicks(mode: mode, current: seedTrack, candidates: candidates, offlineOnly: nowOffline)
            } catch {
                // Keep playback uninterrupted if a Guest DJ lookup fails or is cancelled.
            }
        }
    }

    private func applyGuestDJPicks(mode: GuestDJMode, current: Track, candidates: GuestDJCandidates, offlineOnly: Bool) {
        guard guest == nil, stationStatus == nil, radioStatus != .finding,
              queue.indices.contains(index), queue[index].id == current.id else { return }
        let historyIDs = Set(queue.prefix(index + 1).map(\.id))
        let upcoming = Array(queue.dropFirst(index + 1))
        let context = GuestDJContext(
            mode: mode,
            current: current,
            upcoming: upcoming,
            historyIDs: historyIDs,
            injectedIDs: guestDJInjectedIDs,
            offlineOnly: offlineOnly
        )
        let picks = GuestDJPlanner.plan(context, candidates: candidates)
        guard !picks.isEmpty, queue.count + picks.count <= 10_000,
              let slot = upcomingOrder.insertion(current: index, placement: .upNext) else { return }
        guestDJInjectedIDs.formUnion(picks.map(\.id))
        insertTracks(picks, position: slot, placement: .upNext)
    }

    public func setAutoplay(_ enabled: Bool) {
        preferences.setAutoplay(enabled)
        if !enabled { stopRadio() }
        publish()
    }

    public var canAutoplayNext: Bool {
        guest == nil && session?.offlineOnly == false && stationStatus == nil && preferences.autoplay &&
            continuation == nil && repeatMode == 0 && current != nil && index == queue.count - 1 && preview.item == nil
    }

    private func stopRadio() {
        radio.cancel()
        if radioStatus == .finding && ended {
            playing = false
            resetSleep()
        }
        radioStatus = nil
    }

    public func retryAutoplay(origin: UUID, token: UUID) {
        guard origin == queueID, token == occurrence, radioStatus?.canRetry == true, canAutoplayNext else { return }
        // Natural completion stops the engine. A paused skip must stay paused.
        continueRadio(manual: !ended)
    }

    private func continueRadio(manual: Bool = false) {
        guard radioStatus != .finding else { return }
        guard let session, canAutoplayNext, manual || ended else {
            if !manual { resetSleep() }
            return
        }
        // A manual skip does not mark the outgoing song as finished or force Play.
        let advance = RadioAdvance(queue: queueID, occurrence: occurrence, manual: manual)
        radioStatus = .finding
        if !manual { playing = true }
        radio.start(queue, plan: session.autoplay) { [weak self] songs, status in
            guard let self, radioStatus == .finding else { return }
            let resume = advance.resume(queue: queueID, occurrence: occurrence, playing: playing, ended: ended)
            radioStatus = status
            if !manual { playing = false }
            guard let resume, let songs, canAutoplayNext else {
                if !manual { resetSleep() }
                return
            }
            if sleepTimer.check(playing: manual && engine.timeControlStatus == .playing) {
                resetSleep()
                pause()
                return
            }
            if manual { manualChange() }
            let start = queue.count
            upcomingOrder.insert(at: start, count: songs.count, playNext: false)
            queue.append(contentsOf: songs)
            select(start, play: resume)
        }
    }

    @Published public private(set) var historyRevision = 0
    private var reporter: ListenReporter?

    private func makeReporter(_ session: DroppedNeedle.LibrarySession) -> ListenReporter {
        ListenReporter(session: session, routes: offlineHistory?.routes) { [weak self] in
            self?.historyRevision += 1
        }
    }
    private var session: DroppedNeedle.LibrarySession?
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
    @Published public private(set) var queue = [Track]() {
        didSet { queueRevision = UUID() }
    }
    public private(set) var queueRevision = UUID()

    public func carQueue(limit: Int) -> [CarQueueRow] {
        CarQueueRow.rows(queue, index: index, playing: playing, revision: queueRevision,
                         occurrence: occurrence, limit: limit)
    }

    public func playFromCar(_ row: CarQueueRow) -> Bool {
        advanceIfNeeded()
        guard let target = row.target(in: queue, current: index, revision: queueRevision,
                                      occurrence: occurrence) else { return false }
        preview.close()
        if target == index { resume() }
        else { jump(to: target) }
        return !failed
    }
    @Published public private(set) var upcomingOrder = UpcomingOrder(count: 0)
    @Published public private(set) var index = 0
    @Published public var repeatMode = 0 {
        didSet { if repeatMode != 0 { stopRadio(); detachStation() }; checkpoint(); refreshSound(); publish() }
    }
    @Published public private(set) var occurrence = UUID()
    @Published public private(set) var canSeek = false
    @Published public private(set) var duration: Double = 0
    @Published public private(set) var position: Double = 0

    /// Only the visible lyrics view needs a clock finer than the normal UI updates.
    public var lyricSpeed: Double {
        transportRunning ? Double(engine.rate) : 0
    }

    public var lyricPosition: Double { playbackPosition }

    var currentPlaybackPosition: Double { playbackPosition }

    private var playbackPosition: Double {
        guard let active, engine.currentItem === active.item, !seekState.awaitingMedia else { return position }
        let seconds = active.item.playbackSeconds
        return seekState.position(clock: seconds, previous: position)
    }
    @Published public private(set) var elapsed = "0:00 / –:––"

    private func clock(_ seconds: Double) -> String {
        guard seconds.isFinite, seconds >= 0, seconds < 1e9 else { return "–:––" }
        return String(format: "%d:%02d", Int(seconds) / 60, Int(seconds) % 60)
    }
    private var ended = false
    private var resumeOnRefill = false
    private var observers = Set<AnyCancellable>()
    private var timer: AnyCancellable?
    @Published public private(set) var current: Track?
    @Published public private(set) var playing = false
    @Published public private(set) var rendering = false
    public var buffering: Bool {
        playing && !rendering && !failed && !ended && !reconnecting && active != nil
    }
    @Published public private(set) var failed = false
    @Published public private(set) var reconnecting = false
    private var recovery = StreamRecovery()
    private var retryGain: PlaybackGain?
    private var reconnectTask: Task<Void, Never>?
    @Published public private(set) var progress: Double = 0

    @Published private var continuation: QueueContinuation?
    @Published public private(set) var windowStart = 0
    public var partialQueue: Bool { hasMoreSongs || windowStart > 0 }
    public var hasMoreSongs: Bool { continuation != nil }
    public var queueCount: QueueCount {
        QueueCount(windowStart: windowStart, loaded: queue.count, next: continuation)
    }
    public var canPageForward: Bool { hasMoreSongs && session?.offlineOnly == false }
    private var pending: Task<Void, Never>?
    public private(set) var queueID = UUID()

    private var requests = PlaybackRequests()
    private var seekState = PlaybackSeek()

    public func requestPlay() -> UUID { requests.begin() }
    public func acceptPlay(_ request: UUID) -> Bool { requests.accept(request) }
    func cancelPlayRequest() { requests.cancel() }
    var canStartPreview: Bool {
        #if os(tvOS)
        if requests.away { return false }
        #endif
        return listeningAlong == nil
    }

    private var cache: QueueCache?
    private var lastSave: TimeInterval = 0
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

    private var queueRestore: Task<Void, Never>?
    #if os(iOS)
    private weak var widgetSink: WidgetSink?

    public func attachWidget(_ sink: WidgetSink, owner: String) {
        widgetSink = sink
        sink.select(owner: owner)
        remote.widget = { song, art in sink.publish(owner: owner, song: song, artwork: art) }
    }

    public func refreshWidget() {
        if current != nil { publish() }
    }
    #endif

    public func awaitQueueRestore() async { await queueRestore?.value }

    public func connectQueue(owner: String, session: DroppedNeedle.LibrarySession, names: SavedQueues?) {
        guard cache == nil, let store = QueueCache(owner: owner) else { return }
        cache = store
        let openingQueue = queueID
        queueRestore = Task { [weak self] in
            defer { self?.queueRestore = nil }
            guard let recovery = await store.load() else { return }
            let saved = recovery.current
            var header: QueueName?
            if let id = saved.savedID { header = try? await names?.info(id) }
            var prior: QueueName?
            if let id = recovery.previous?.savedID { prior = try? await names?.info(id) }
            guard let self, cache === store, queueID == openingQueue, queue.isEmpty else { return }
            self.session = session
            previousQueue = recovery.previous.map { Previous(state: $0, label: prior, playing: false) }
            reporter = makeReporter(session)
            queue = saved.tracks
            upcomingOrder = saved.order ?? UpcomingOrder(count: queue.count)
            index = saved.index
            current = queue[index]
            showPaused(at: Double(saved.offsetMs) / 1000)
            windowStart = saved.windowStart
            continuation = saved.next
            queueName = header
            feed.restore(saved.station)
            repeatMode = saved.repeatMode
            if OtoHariIntentBridge.shared.pendingCommand != nil {
                Task { @MainActor in _ = await OtoHariIntentBridge.shared.drainPendingCommand() }
            }
        }
    }

    private struct Previous {
        let state: QueueSnapshot
        var label: QueueName?
        var playing: Bool
    }

    private var previousQueue: Previous? {
        didSet {
            previousTitle = previousQueue.map {
                ($0.playing ? "Resume · " : "Paused · ") + ($0.label?.name ?? $0.state.tracks[$0.state.index].title)
            }
        }
    }
    @Published public private(set) var previousTitle: String?

    // A guest session temporarily uses this same player and reporter, without writing
    // the Jam's songs to either of the listener's queue recovery slots.
    private struct Guest {
        let personal: Previous?
        let undo: Previous?
        let repeatSetting: Int
        let host: JamHost?
        var command = JamCommand.check
        var driving = false
        var song: Int64?
        var syncAgain = false
    }
    private var guest: Guest?
    private var followTask: Task<Void, Never>?
    private var jamUpdates: JamUpdates?
    @Published public private(set) var listeningAlong: JamPage?
    @Published public private(set) var jamPaused = false

    @discardableResult
    public func listenAlong(_ page: JamPage, session: DroppedNeedle.LibrarySession, hosting: Bool = false) -> Bool {
        guard let jam = page.jam, (hosting ? jam.canHostHere : jam.canListenAlong), guest == nil, speed == 1,
              !session.offlineOnly, queueRestore == nil else { return false }
        shareOnPause()
        preview.close()
        cancelGuestDJ()
        pauseForPreview()
        checkpoint()
        let host = hosting ? JamHost(page) : nil
        guest = Guest(personal: capture().map { Previous(state: forStorage($0), label: queueName, playing: false) },
                      undo: previousQueue, repeatSetting: repeatMode, host: host)
        listeningAlong = page
        let updates = JamUpdates(session: session)
        jamUpdates = updates
        followTask = Task { @MainActor [weak self] in
            var sync = JamFollow(id: jam.id)
            defer {
                updates.close()
                if !Task.isCancelled { self?.stopListeningAlong() }
                // Cleanup verifies our unique player ID. Never pause a later owner.
                if let host, !session.offlineOnly { Task { try? await host.release(session) } }
            }
            do {
                for await _ in updates.ticks {
                    try Task.checkCancellation()
                    let started = ProcessInfo.processInfo.systemUptime
                    guard let remote = try await session.jams(following: page), remote.jam?.id == jam.id,
                          remote.jam?.host == hosting, !Task.isCancelled, !session.offlineOnly,
                          self?.speed == 1, self?.guest != nil else { return }
                    var frame: JamFrame?
                    if let host, let owner = self {
                        let command = owner.guest?.command ?? .check
                        owner.guest?.command = .check
                        frame = try await host.update(session, current: remote, song: owner.guest?.song,
                            position: owner.milliseconds(owner.playbackPosition) ?? 0,
                            paused: owner.jamPaused, ended: owner.ended,
                            sounding: owner.transportRunning,
                            command: command)
                    }
                    let fresh = frame?.page ?? remote
                    let now = ProcessInfo.processInfo.systemUptime
                    guard !Task.isCancelled, !session.offlineOnly,
                          self?.follow(fresh, hostMove: frame?.move, session: session, sync: &sync, now: Int64(now * 1000),
                                       roundTrip: Int64((now - started) * 1000)) == true else { return }
                    updates.schedule()
                    try await Task.sleep(nanoseconds: 100_000_000)
                }
            } catch { /* A failed read cannot authorize another song. */ }
        }
        return true
    }

    private func follow(_ fresh: JamPage, hostMove: JamMove?, session: DroppedNeedle.LibrarySession, sync: inout JamFollow,
                        now: Int64, roundTrip: Int64) -> Bool {
        guard let jam = fresh.jam, let id = jam.upcoming.first?.id, guest != nil, speed == 1 else { return false }
        listeningAlong = fresh
        if jamPaused { return hostMove == nil || guest?.song == id }
        guest?.driving = true
        defer { guest?.driving = false }
        let rejoin = guest?.syncAgain == true
        if rejoin {
            sync.rejoin()
            guest?.syncAgain = false
        }
        let move = hostMove ?? sync.next(jam, now: now, roundTrip: roundTrip, position: milliseconds(playbackPosition) ?? 0,
                             running: canSeek && transportRunning,
                             converted: preferences.selected.codec != .original, ended: ended)
        switch move {
        case .stop: return false
        case .wait:
            if hostMove != nil && ended { return false }
            if playing { pauseForPreview() }
        case .start(let track, let target):
            jamUpdates?.settle()
            if guest?.song == id && !failed && !ended && canSeek && active != nil {
                seek(to: Double(target) / 1000)
                resumeEngine()
            } else {
                guest?.song = id
                replace(QueueSnapshot(tracks: [track], index: 0, offsetMs: target, repeatMode: 0, next: nil),
                        label: nil, session: session, play: true, temporary: true)
            }
        case .seek(let target):
            seek(to: Double(target) / 1000)
            if hostMove != nil && rejoin { resumeEngine() }
        case .stay:
            if hostMove != nil && rejoin && jam.playing { resumeEngine() }
        }
        return true
    }

    @discardableResult
    private func hostControl(_ command: JamCommand) -> Bool {
        guard guest?.host != nil else { return false }
        if !jamPaused, guest?.driving == false, guest?.song != nil {
            guest?.command = command
            jamUpdates?.refresh()
        }
        return true
    }

    public func playJamSong(_ jam: String, from: Int64, song: Int64) {
        guard listeningAlong?.jam?.id == jam, guest?.song == from else { return }
        hostControl(.select(from: from, song: song))
    }

    public func pauseJam(_ paused: Bool) {
        guard guest != nil else { return }
        jamPaused = paused
        if paused {
            pauseForPreview()
            if guest?.host != nil { jamUpdates?.refresh() }
        } else {
            guest?.syncAgain = true
            jamUpdates?.refresh()
        }
    }

    public func stopListeningAlong() {
        guard let visit = guest else { return }
        jamUpdates?.close()
        jamUpdates = nil
        followTask?.cancel()
        followTask = nil
        jamPaused = false
        listeningAlong = nil
        defer { guest = nil; checkpoint() }
        guard visit.song != nil else { return }
        if let personal = visit.personal, let session {
            replace(personal.state, label: personal.label, session: session, play: false, temporary: true)
        } else {
            clearItem()
            queueID = UUID()
            queue = []
            index = 0
            current = nil
            upcomingOrder = UpcomingOrder(count: 0)
            repeatMode = visit.repeatSetting
            #if os(iOS)
            widgetSink?.clear()
            #endif
            publish()
        }
        previousQueue = visit.undo
    }

    public func restorePrevious() {
        stopListeningAlong()
        guard let previousQueue, let session else { return }
        resetSleep()
        replace(previousQueue.state, label: previousQueue.label, session: session, play: previousQueue.playing)
    }

    private func forStorage(_ state: QueueSnapshot) -> QueueSnapshot {
        guard let active, !failed, active.source.index == state.index,
              engine.currentItem === active.item, active.item.status == .readyToPlay else { return state }
        return state.withPlaybackDuration(trackID: active.source.track.id, seconds: active.item.duration.seconds)
    }

    private func capture() -> QueueSnapshot? {
        guard queue.indices.contains(index) else { return nil }
        return QueueSnapshot(tracks: queue, index: index, offsetMs: ended ? 0 : milliseconds(position) ?? 0,
                             repeatMode: repeatMode, next: continuation, order: upcomingOrder.snapshot,
                             station: feed.snapshot, savedID: queueName?.id, windowStart: windowStart)
    }

    public func checkpoint() {
        guard guest == nil, let cache, let state = capture() else { return }
        lastSave = ProcessInfo.processInfo.systemUptime
        cache.save(forStorage(state), previous: previousQueue?.state)
    }

    var remoteOptions: RemoteQueueOptions? {
        RemoteQueueOptions(current: index, count: queue.count, preview: !preview.target.allowsQueueSettings || current == nil,
                           repeatMode: repeatMode, order: upcomingOrder)
    }

    func previewChanged() {
        #if os(iOS) || os(tvOS)
        if preview.playing { remote.activate(self) }
        #endif
        publish()
    }

    private func publish() {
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
    @Published public private(set) var queueRefill: Refill?

    private func cancelRefill() {
        requests.cancelNextPage()
        pending?.cancel()
        pending = nil
        queueRefill = nil
        resumeOnRefill = false
    }

    public func loadMoreSongs(origin: UUID) {
        if origin == queueID && queueRefill == nil { refill(manual: true) }
    }

    public func retryRefill() {
        if queueRefill == .retry { refill(manual: true) }
    }

    private func refill(manual: Bool = false) {
        let threshold = windowStart > 0 || queue.count >= 2_000 ? 25 : 5
        guard let next = continuation, let session, !session.offlineOnly,
              manual || queue.count - index <= threshold, pending == nil else { return }
        let generation = queueID
        queueRefill = .loading
        pending = Task { [weak self] in
            let page: QueuePage
            do {
                page = try await next.upcomingPage(current: {
                    guard let self, generation == self.queueID else { throw CancellationError() }
                    return self.queue
                }, load: { try await $0.load(session, limit: 100) })
            } catch {
                guard !Task.isCancelled, let self, generation == queueID else { return }
                pending = nil
                resumeOnRefill = false
                requests.cancelNextPage()
                queueRefill = .retry
                return
            }
            guard !Task.isCancelled, let self, generation == queueID, !session.offlineOnly else { return }
            advanceIfNeeded()
            guard generation == queueID, !Task.isCancelled else { return }
            pending = nil
            let resume = ended && resumeOnRefill
            resumeOnRefill = false
            let skip = requests.takeNextPage(occurrence: occurrence,
                stillLast: index == queue.count - 1 && preview.target == .queue)
            continuation = page.next
            let additions = page.additions
            guard !additions.isEmpty else {
                queueRefill = page.next == nil ? nil : .retry
                if skip && page.next == nil && repeatMode == 2 && !ended {
                    manualChange()
                    select(0, play: playing)
                    return
                }
                checkpoint()
                publish()
                if resume && page.next == nil { continueRadio() }
                return
            }
            queueRefill = nil
            let trim = upcomingOrder.trimHistory(current: index, adding: additions.count,
                                                 windowStart: windowStart, repeatAll: repeatMode == 2)
            if trim > 0 {
                // Adjust the prepared items in place, without seeking, reloading or reporting another play.
                active?.reindex(index - trim)
                if let upcoming {
                    let next = upcoming.source.index - trim
                    upcoming.reindex(next)
                    smart.incoming?.reindex(next)
                }
                declined = nil
                windowStart += trim
                index -= trim
                queue.removeFirst(trim)
            }
            let start = queue.count
            let indices = upcomingOrder.page(additions.count)
            queue.append(contentsOf: indices.map { additions[$0] })
            if ended && index == start - 1 {
                select(start, play: resume)
            } else if skip {
                manualChange()
                select(start, play: playing)
            } else {
                refreshSound()
                checkpoint()
                publish()
            }
        }
    }

    @Published public private(set) var queueName: QueueName?

    // Only an explicit local save may take a partial queue. Account saves require the complete selection.
    public func snapshot() -> QueueSnapshot? {
        partialQueue ? nil : loadedSnapshot()
    }

    public func loadedSnapshot() -> QueueSnapshot? {
        guard current != nil, let copy = capture()?.loadedCopy() else { return nil }
        return forStorage(copy)
    }

    private func offlineIDs() -> Set<String>? {
        guard session?.offlineOnly == true, stationStatus == nil, radioStatus != .finding,
              let downloads, downloads.ready else { return nil }
        return Set(downloads.songs.map { $0.track.id })
    }

    public func reviewOfflineQueue() -> OfflineQueueReview? {
        guard let ids = offlineIDs(), let state = capture() else { return nil }
        return OfflineQueueReview(state, queueID: queueID, token: occurrence, ids: ids)
    }

    public func keepDownloads(_ review: OfflineQueueReview) -> Bool {
        advanceIfNeeded()
        guard let session, let ids = offlineIDs(), let current = capture(),
              let state = review.confirm(current, queueID: queueID, token: occurrence, ids: ids) else { return false }
        resetSleep()
        replace(state, label: nil, session: session, play: false)
        return true
    }

    public func accountSnapshot() -> QueueSnapshot? {
        guard guest == nil, stationStatus == nil, radioStatus != .finding, let queue = snapshot(), queue.canShareOnDN else { return nil }
        return queue
    }

    // Never persist write permission across a queue replacement, logout or restart.
    @Published public private(set) var sharedQueue: AccountQueue?
    @Published public private(set) var sharingStopped = false
    private var pauseSave: Task<Void, Never>?

    public func shareOnPause(_ remote: AccountQueue? = nil) {
        pauseSave?.cancel()
        pauseSave = nil
        sharedQueue = remote
        sharingStopped = false
    }

    private func sharePausedPosition() {
        guard let baseline = sharedQueue, let session, !session.offlineOnly, !failed, !ended,
              let snapshot = accountSnapshot() else { return }
        guard pauseSave == nil else {
            shareOnPause()
            sharingStopped = true
            return
        }
        pauseSave = Task { @MainActor [weak self] in
            do {
                let saved = try await session.saveAccountQueue(baseline, source: snapshot)
                try Task.checkCancellation()
                self?.sharedQueue = saved
            } catch {
                guard !Task.isCancelled else { return }
                self?.sharedQueue = nil
                self?.sharingStopped = true
            }
            self?.pauseSave = nil
        }
    }

    public func resumeAccountQueue(_ before: AccountQueue, session: DroppedNeedle.LibrarySession) async throws {
        try await loadCheckedQueue(session) { try await session.recheckQueue(before).snapshot }
    }

    // Rechecking the source can take a network round trip. Do not replace a newer selection.
    private func loadCheckedQueue(_ session: DroppedNeedle.LibrarySession,
                                  read: @MainActor () async throws -> QueueSnapshot?) async throws {
        let revision = queueRevision, occurrence = index
        let latest = try await read()
        try Task.checkCancellation()
        advanceIfNeeded()
        guard !session.offlineOnly, queueRevision == revision, index == occurrence, let state = latest
        else { throw AccountQueueError.changed }
        resetSleep()
        replace(state, label: nil, session: session, play: false)
    }

    public func nameIfCurrent(_ value: QueueName, revision: UUID) {
        if queueRevision == revision { queueName = value; checkpoint() }
    }

    public func updateName(_ old: QueueName, updated: QueueName?) {
        if previousQueue?.label?.id == old.id { previousQueue?.label = updated }
        if queueName?.id == old.id { queueName = updated; checkpoint() }
    }

    public func load(_ value: QueueName, state: QueueSnapshot, session: DroppedNeedle.LibrarySession) {
        replace(state, label: value, session: session, play: false)
    }

    public func play(_ tracks: [Track], at index: Int, session: DroppedNeedle.LibrarySession, next: QueueContinuation? = nil, start: Double = 0) {
        replace(QueueSnapshot(tracks: tracks, index: index, offsetMs: milliseconds(start) ?? 0,
                              repeatMode: guest?.repeatSetting ?? repeatMode, next: next), label: nil, session: session, play: true)
    }

    private func replace(_ state: QueueSnapshot, label: QueueName?, session: DroppedNeedle.LibrarySession,
                         play: Bool, temporary: Bool = false) {
        if !temporary { stopListeningAlong() }
        guard state.tracks.indices.contains(state.index) else { return }
        advanceIfNeeded()
        requests.cancel()
        if !temporary {
            previousQueue = capture().map { Previous(state: forStorage($0), label: queueName,
                                                      playing: !session.offlineOnly && playing && !ended && !failed) }
        }
        detachStation()
        cancelRefill()
        cancelGuestDJ(resetInjected: !temporary)
        shareOnPause()
        queueID = UUID()
        clearItem()
        if self.session == nil { reporter = makeReporter(session) }
        self.session = session
        manualChange()
        windowStart = state.windowStart
        continuation = state.next
        queueName = label
        queue = state.tracks
        upcomingOrder = state.order ?? UpcomingOrder(count: queue.count)
        index = state.index
        current = queue[index]
        position = Double(state.offsetMs) / 1000
        if !play { showPaused(at: position) }
        feed.restore(state.station)
        repeatMode = state.repeatMode
        if play { startItem() } else { publish() }
        scheduleGuestDJForCurrentTrack()
    }

    private func showPaused(at offset: Double) {
        let timeline = PausedTimeline(track: current, offset: offset)
        position = timeline.position
        duration = timeline.duration
        progress = timeline.progress
        canSeek = duration > 0
        elapsed = clock(position) + " / " + clock(canSeek ? duration : .nan)
    }

    private func select(_ selected: Int, start: Double = 0, play: Bool = true) {
        guard session != nil, queue.indices.contains(selected) else { return }
        clearItem()
        index = selected
        upcomingOrder.consume(through: index)
        current = queue[index]
        position = start
        if !play { showPaused(at: start) }
        checkpoint()
        if play { startItem() } else { publish() }
        scheduleGuestDJForCurrentTrack()
    }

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

    private func startItem(stageOriginal: Bool = false, bypassCache: Bool = false) {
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

    private func advanceIfNeeded() {
        guard !ended, !failed, let active, let next = upcoming, engine.currentItem === next.item else { return }
        finishBoundary(active)
    }

    private func finishBoundary(_ outgoing: PlaybackItem) {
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

    private func trackLength(_ item: AVPlayerItem?) -> Double {
        if let seconds = item?.duration.seconds, seconds.isFinite, seconds > 0 { return seconds }
        return current?.durationSeconds ?? .nan
    }

    private func milliseconds(_ seconds: Double?) -> Int64? {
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

    /// Capture on presentation. enqueueQuick rechecks the live session before inserting.
    public var manualQueueID: UUID? {
        guard current != nil, session != nil, guest == nil, stationStatus == nil, radioStatus != .finding else { return nil }
        return queueID
    }

    /// Manual picks may repeat a song. Suggestions cannot.
    public func enqueueQuick(origin: UUID, song: Track, placement: QueuePlacement) -> Bool {
        enqueueQuick(origin: origin, tracks: [song], placement: placement)
    }

    public func enqueueQuick(origin: UUID, tracks: [Track], placement: QueuePlacement) -> Bool {
        advanceIfNeeded()
        return insertPick(origin: origin, tracks: tracks, placement: placement)
    }

    private func insertPick(origin: UUID, tracks: [Track], placement: QueuePlacement) -> Bool {
        guard guest == nil, !tracks.isEmpty, session != nil, let position = upcomingOrder.pickPosition(origin: origin, queueID: queueID,
            size: queue.count, current: index, streamingRadio: stationStatus != nil || radioStatus == .finding,
            placement: placement) else { return false }
        insertTracks(tracks, position: position, placement: placement)
        return true
    }

    public func enqueueSuggestion(origin: UUID, song: Track) -> Bool {
        advanceIfNeeded()
        guard !QueueSuggestions([song]).available(in: queue).isEmpty else { return false }
        return insertPick(origin: origin, tracks: [song], placement: .upNext)
    }

    public func enqueue(_ tracks: [Track], placement: QueuePlacement, session: DroppedNeedle.LibrarySession) {
        advanceIfNeeded()
        guard !tracks.isEmpty else { return }
        stopListeningAlong()
        guard let position = upcomingOrder.insertion(current: index, placement: placement) else {
            play(tracks, at: 0, session: session)
            return
        }
        insertTracks(tracks, position: position, placement: placement)
    }

    private func insertTracks(_ tracks: [Track], position: Int, placement: QueuePlacement) {
        stopRadio()
        detachStation()
        upcomingOrder.insert(at: position, count: tracks.count, playNext: placement != .end)
        queue.insert(contentsOf: tracks, at: position)
        refreshSound()
        checkpoint()
        publish()
    }

    public func playShuffled(_ tracks: [Track], session: DroppedNeedle.LibrarySession,
                             next: QueueContinuation? = nil, server: Bool = false) {
        let plan = preferences.shuffle.draw(tracks, server: server)
        play(plan.map { tracks[$0] }, at: 0, session: session, next: next)
    }

    public func toggleShuffle() {
        advanceIfNeeded()
        let songs = queue
        let history = preferences.shuffle
        guard let plan = upcomingOrder.toggle(index, draw: {
            history.draw(songs, positions: $0, upcoming: true)
        }) else { return }
        if !smart.mixing { smart.cancel() }
        detachStation()
        queue = plan.map { queue[$0] }
        refreshSound()
        checkpoint()
        publish()
    }

    public func moveUpcoming(from: Int, to: Int, prioritize: Bool = false) {
        guard let target = UpcomingEdit(from, current: index, occurrence: occurrence, queue: queue,
                                        order: upcomingOrder, windowStart: windowStart) else { return }
        editQueue(target, to: to, prioritize: prioritize)
    }

    @discardableResult
    public func editQueue(_ target: UpcomingEdit, to: Int?, prioritize: Bool = false) -> Bool {
        // An AVQueuePlayer boundary may already have passed before the UI receives the event.
        advanceIfNeeded()
        guard guest == nil, target.matches(now: index, token: occurrence, songs: queue,
                                          latest: upcomingOrder, windowStart: windowStart),
              let change = target.change(to: to, prioritize: prioritize),
              change.index != nil || continuation == nil else { return false }
        detachStation()
        stopRadio()
        guard let selected = change.index else {
            requests.cancel()
            cancelRefill()
            resetSleep()
            clearItem()
            queueID = UUID()
            previousQueue = nil
            queueName = nil
            windowStart = 0
            current = nil
            index = 0
            queue = []
            upcomingOrder = UpcomingOrder(count: 0)
            cache?.save(nil)
            #if os(iOS)
            widgetSink?.clear()
            #endif
            publish()
            return true
        }
        let play = playing && !ended && !failed
        if change.replaceCurrent {
            requests.cancel()
            manualChange()
        } else {
            // Preserve an in-flight mix. A changed index alone does not invalidate the prepared
            // occurrence. Rebase both the gapless item and its Smart Fade standby together.
            active?.reindex(selected)
            if let next = upcoming {
                if let slot = target.relocated(next.source.index, to: to) {
                    next.reindex(slot)
                    smart.incoming?.reindex(slot)
                } else { discardNext() }
            }
            declined = nil
        }
        queue = change.queue
        upcomingOrder = change.order
        if change.replaceCurrent {
            select(selected, play: play)
        } else {
            index = selected
            refreshSound()
            checkpoint()
            publish()
        }
        refill()
        return true
    }

    public func jump(to index: Int) {
        requests.cancel()
        guard queue.indices.contains(index) else { return }
        if index != self.index { manualChange() }
        select(index)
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

    private func resumeEngine(manual: Bool = false) {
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

    private func clearItem(retrying: Bool = false) {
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
