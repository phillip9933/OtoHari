#if canImport(AVFoundation)
import AVFoundation
import CoreGraphics
import Combine
import OtoHariCore

extension LibraryPlayer {
    func stopWaveforms() {
        waveformPrefetchTask?.cancel()
        waveformPrefetchTask = nil
        waveformRequests.cancel()
        timelineReader.stop()
    }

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

    public func serverWaveform(for token: UUID) async -> [Float] {
        guard !Task.isCancelled, token == occurrence, let active, engine.currentItem === active.item,
              preferences.online, let session, !session.offlineOnly, !failed else { return [] }
        let track = active.source.track
        let key = track.waveformKey(duration: duration)
        guard !peakCache.contains(where: { $0.key == key }) else { return [] }
        let analysis = try? await session.audioAnalysis(track.id)
        guard !Task.isCancelled, token == occurrence, self.active === active, !failed else { return [] }
        return analysis?.waveform ?? []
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
            let capture = active.source.quality.codec == .original
                ? recording(active.source.track, file: localFile) : nil
            let result = await timelineReader.waveform(scan, duration: length, capture: capture) { prefix in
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

    private func recording(_ track: Track, file: URL?) -> LocalLoudness.Cache.Capture? {
        guard preferences.measureMissingLoudness, !usesExternalAudio, preview.target == .queue,
              let file, downloads?.playable(track.id)?.file == file else { return nil }
        return preferences.localLoudness.capture(file, track: track.id, tags: loudness.value(track.id).filling(track.loudness),
                                                enabled: true, mode: preferences.sound.gain)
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
                peaks = await self.timelineReader.prefetchWaveform(AVURLAsset(url: file), duration: nextDuration,
                                                                   capture: self.recording(nextTrack, file: file))
            }
            guard !Task.isCancelled, self.isNext(key, at: nextIndex, after: token), !peaks.isEmpty else { return }
            self.storePeakCache(key: key, peaks: peaks)
            disk?.store(key, peaks: peaks)
        }
    }

    func resetTransition() {
        smart.cancel()
        applySound()
    }

    public func setSmartFade(_ ms: Int) {
        preferences.setSmartFade(ms)
        resetTransition()
        refreshSound()
        if playing && !seekState.pending && !seekState.awaitingMedia { prepareTransition() }
    }

    var usesExternalAudio: Bool {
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

    func prepareTransition() {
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

    public func setFades(_ pair: TrackFades?, for id: String?) {
        preferences.setFades(pair, for: id)
        resetTransition()
    }

    public func setReplayGain(_ mode: ReplayGain) {
        smart.cancel()
        preferences.replay(mode)
        refreshSound()
    }

    public func setMeasureMissingLoudness(_ enabled: Bool) {
        preferences.setMeasureMissingLoudness(enabled)
        if !enabled { applySound() }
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

    public func setParametric(_ value: ParametricEQ?, enabled: Bool) {
        preferences.profile(value, enabled: enabled)
        resetTransition()
    }

    @discardableResult
    package func setHeadphoneEQ(_ output: OutputDevice, _ value: HeadphoneEQ?) -> Bool {
        refreshOutput()
        guard preferences.setCorrection(output, value) else { return false }
        resetTransition()
        return true
    }

    public func setMusicPreset(_ name: String?) {
        preferences.music(name)
        resetTransition()
    }

    package func saveOutput(_ row: OutputProfile) {
        refreshOutput()
        let before = preferences.sound
        preferences.saveOutput(row)
        if preferences.sound != before { resetTransition() }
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
        return StreamInfo.signalSettings(preferences.sound, decoder: streamInfo?.decoder)
    }

    // A failed request has a source and requested quality, but no confirmed
    // decoded format. Keep it out of the live quality badge.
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

    var following: Int? {
        PlaybackSource.next(index: index, count: queue.count, repeatMode: repeatMode, sleepTracks: sleepTimer.tracks)
    }

    func source(at index: Int, bypassCache: Bool = false) -> PlaybackSource {
        let track = queue[index]
        let selection = preferences.streamSelection
        let saved = downloads?.playable(track.id)
        return PlaybackSource(index: index, track: track, saved: bypassCache && saved?.cached == true ? nil : saved,
                              quality: selection.quality, wifi: selection.wifi)
    }

    var wantsLoudness: Bool {
        (preferences.sound.gain != .off || preferences.smartFade > 0) && preferences.online
    }

    func refreshLoudness() {
        guard wantsLoudness, let current, let session else {
            loudness.cancelRequests()
            return
        }
        let next = following.map { queue[$0].id }
        loudness.update(current: current.id, next: next,
                        fetch: session.loudness) { [weak self] in self?.applySound() }
    }

    func refreshSound() {
        guard current != nil, session != nil, let active, active.item === engine.currentItem, !ended, !failed else { return }
        refreshLoudness()
        prepareNext()
        applySound()
    }


    public func observeVisuals(bands: Bool = false) -> UUID {
        let token = UUID()
        visualObservers[token] = bands
        if visualObservers.count == 1 { applySound() }
        return token
    }

    public func stopVisuals(_ token: UUID) {
        guard let bands = visualObservers.removeValue(forKey: token) else { return }
        if visualObservers.isEmpty { applySound() }
        else if bands && !visualObservers.values.contains(true) {
            for deck in [active, upcoming, smart.incoming] { deck?.sound.stopSpectrum() }
        }
    }

    public func visualSample(bands: Bool) -> [Double]? {
        guard !visualObservers.isEmpty, engine.timeControlStatus == .playing,
              let active, active.item === engine.currentItem else { return nil }
        return active.sound.sample(bands: bands)
    }

    func applySound() {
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
            var local: LocalLoudness.Measurement?
            if preferences.measureMissingLoudness, preferences.sound.gain == .track, !external,
               let file = deck.source.file, let version = LocalLoudness.revision(of: file) {
                local = preferences.localLoudness.get(track: track.id, version: version)
            }
            deck.sound.apply(deck.item, preferences.sound, loudness.value(track.id).filling(track.loudness),
                             fades: fades, external: external, metering: !visualObservers.isEmpty, local: local)
        }
        if let active {
            let localFile = active.source.file ?? downloads?.playable(active.source.track.id)?.file ?? active.bufferedAudio?.url
            active.sound.updateSilenceScan(localURL: localFile, settings: preferences.sound, external: external)
        }
    }

    func discardNext() {
        guard let next = upcoming else { return }
        if !smart.mixing { smart.cancel() }
        upcoming = nil
        if engine.items().contains(where: { $0 === next.item }) { engine.remove(next.item) }
        next.close()
    }

    func prepareNext() {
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

    public func startStation(_ station: Station, tracks: [Track], session: DroppedNeedle.LibrarySession, index: Int = 0) {
        guard tracks.indices.contains(index) else { return }
        // A synchronous offline mix must see the station before replace schedules it.
        replace(QueueSnapshot(tracks: tracks, index: index, offsetMs: 0, repeatMode: 0, next: nil,
                              station: StationResume(station, exhausted: false)),
                label: nil, session: session, play: true)
        checkpoint()
        publish()
        fillStation()
    }

    public func finishStation() {
        detachStation()
        checkpoint()
        publish()
    }

    func detachStation() {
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

    func fillStation(_ vote: StationVote? = nil, retry: Bool = false) {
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

    public var availableGuestDJModes: [GuestDJMode] {
        GuestDJMode.allCases.filter { mode in
            !mode.serverOnly || (preferences.online && session?.offlineOnly == false && guestDJSound == true &&
                                 (mode != .scout || session?.libraryAccess?.restricted == false))
        }
    }

    // Status first shipped alongside Queue DJ. Never share a cached result across sessions.
    public func checkSoundMixes() async {
        guard guestDJSound == nil || ProcessInfo.processInfo.systemUptime - guestDJCheckedAt >= 300,
              let session, !session.offlineOnly, preferences.online else { return }
        let available = try? await session.soundStatus().enabled
        guard !Task.isCancelled, !session.offlineOnly, self.session?.policy === session.policy else { return }
        guestDJSound = available ?? false
        guestDJCheckedAt = ProcessInfo.processInfo.systemUptime
    }

    public func setGuestDJ(_ mode: GuestDJMode) {
        guard guestDJ != mode else { return }
        guestDJ = mode
        guestDJAnchor = nil
        UserDefaults.standard.set(mode.rawValue, forKey: Self.guestDJKey)
        guestDJTask?.cancel()
        guestDJTask = nil
        guestDJLastOccurrence = nil
        // Injected songs stay marked until the queue changes, even across Off and back on.
        if mode != .off { scheduleGuestDJForCurrentTrack() }
    }

    func cancelGuestDJ(resetInjected: Bool = false) {
        guestDJTask?.cancel()
        guestDJTask = nil
        guestDJLastOccurrence = nil
        if resetInjected {
            guestDJInjectedIDs.removeAll()
            guestDJAnchor = nil
        }
    }

    private func guestDJBoundary() -> GuestDJBoundary? {
        guard guest == nil, stationStatus == nil, radioStatus != .finding,
              preview.target == .queue, !ended, !failed, let session, let current,
              queue.indices.contains(index), current.id == queue[index].id else { return nil }
        return GuestDJBoundary(mode: guestDJ, queueID: queueID, occurrence: occurrence,
                               queue: queue, index: index, order: upcomingOrder,
                               injected: guestDJInjectedIDs, repeatMode: repeatMode,
                               canPageForward: canPageForward,
                               offlineOnly: session.offlineOnly || !preferences.online)
    }

    func scheduleGuestDJForCurrentTrack() {
        guard guestDJLastOccurrence != occurrence else { return }
        guestDJTask?.cancel()
        guestDJTask = nil
        if guestDJ == .freeze, guestDJAnchor == nil { guestDJAnchor = current?.id }
        guard let session, let current, let boundary = guestDJBoundary() else { return }
        let mode = guestDJ
        guestDJLastOccurrence = occurrence
        if !mode.requiresNetwork || boundary.offlineOnly {
            let candidates = GuestDJCandidates(localLibrary: downloads?.downloadedLibrary)
            applyGuestDJPicks(current: current, candidates: candidates, boundary: boundary)
            return
        }

        guestDJTask = Task { @MainActor [weak self] in
            guard let self else { return }
            defer { if !Task.isCancelled { self.guestDJTask = nil } }
            do {
                guard !Task.isCancelled, self.guestDJBoundary() == boundary else { return }
                var serverPicks: [Track]?
                if mode.serverMode != nil {
                    await self.checkSoundMixes()
                    guard !Task.isCancelled, self.session?.policy === session.policy,
                          self.guestDJBoundary() == boundary else { return }
                    if self.guestDJSound == true {
                        let upcoming = self.queue.dropFirst(self.index + 1).prefix(100)
                        let recent = self.queue.prefix(self.index + 1).suffix(100).reversed()
                        serverPicks = try await session.guestDJServerPicks(
                            mode: mode, current: current, next: upcoming.first, anchor: self.guestDJAnchor,
                            excluded: upcoming.map(\.id) + recent.map(\.id))
                    }
                }
                var candidates = GuestDJCandidates()
                if serverPicks == nil {
                    guard !mode.serverOnly else { return }
                    candidates = try await session.guestDJCandidates(for: current, mode: mode)
                }
                guard !Task.isCancelled else { return }
                self.advanceIfNeeded()
                guard !Task.isCancelled, self.session?.policy === session.policy,
                      self.guestDJBoundary() == boundary else { return }
                candidates.localLibrary = self.downloads?.downloadedLibrary
                self.applyGuestDJPicks(current: current, candidates: candidates, boundary: boundary, serverPicks: serverPicks)
            } catch {
                // Playback continues unchanged when the lookup fails or is cancelled.
            }
        }
    }

    private func applyGuestDJPicks(current: Track, candidates: GuestDJCandidates, boundary: GuestDJBoundary, serverPicks: [Track]? = nil) {
        let offlineOnly = boundary.offlineOnly || !guestDJ.requiresNetwork
        let context = GuestDJContext(
            mode: guestDJ,
            current: current,
            upcoming: Array(queue.dropFirst(index + 1)),
            historyIDs: Set(queue.prefix(index + 1).map(\.id)),
            injectedIDs: guestDJInjectedIDs,
            offlineOnly: offlineOnly
        )
        let planned = serverPicks ?? GuestDJPlanner.plan(context, candidates: candidates)
        guard !planned.isEmpty else { return }
        let picks = boundary.available(planned, in: queue).filter {
            !offlineOnly || downloads?.playable($0.id) != nil
        }
        guard !picks.isEmpty else { return }
        guestDJInjectedIDs.formUnion(picks.map(\.id))
        insertTracks(picks, position: index + 1, placement: .upNext)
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

    func stopRadio() {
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

    func continueRadio(manual: Bool = false) {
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
}
#endif
