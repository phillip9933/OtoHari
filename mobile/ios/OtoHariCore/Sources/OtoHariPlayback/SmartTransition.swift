#if canImport(AVFoundation)
import AVFoundation
import OtoHariCore

/// The original queue remains playable throughout preparation. A second player
/// reads the authenticated incoming source through its own asset.
@MainActor
final class SmartTransition {
    private let reader = EdgeReader()
    private var timer: Task<Void, Never>?
    private weak var candidate: PlaybackItem?
    private weak var activeDeck: PlaybackItem?
    private var candidateSource: PlaybackSource?
    private var candidateStartedAt: TimeInterval?
    private var earlyHeadClose: (@MainActor () -> Void)?
    private var standby: AVQueuePlayer?
    private(set) var incoming: PlaybackItem?
    private weak var primary: AVQueuePlayer?
    private var tail: AVQueuePlayer?
    private var previous: PlaybackItem?
    private var level = PlayerLevel()

    func adjust(_ percent: Int, player: AVQueuePlayer) {
        level.adjust(percent)
        if mixing { applyMix(level.mix) }
        else { player.volume = level.gain }
    }

    private func applyMix(_ mix: SmartFade.Levels) {
        level.mix = mix
        tail?.volume = level.tail
        primary?.volume = level.head
    }

    private weak var promoted: PlaybackItem?

    var mixing: Bool { tail != nil }
    private(set) var status: InterfaceLabel?
    private(set) var summary: SmartFadeSummary?
    private var armed = false
    private var awaitingStandby = false
    private var bufferedOnly = false
    private var scanned = false
    private var scanStartedWithLocal = false
    private var localRetryUsed = false
    private var clock = SmartFade.OutgoingClock()
    private var preroll = SmartFade.Preroll()
    private var scanRetry = SmartFade.ScanRetry()
    private var measurement: SmartFade.Measurement<PlaybackItem>?
    private var earlyMeasurement: EarlyMeasurement?

    private struct EarlyMeasurement {
        weak var active: PlaybackItem?
        let nextIndex: Int
        let nextTrack: Track
        let nextQuality: StreamQuality
        let limit: Int
        let tail, head: SmartFade.Edge

        func matches(_ source: PlaybackSource) -> Bool {
            nextIndex == source.index && nextTrack == source.track && nextQuality == source.quality
        }

        func reuse(_ from: PlaybackItem, source: PlaybackSource, limit: Int, duration: Double?) -> (SmartFade.Edge, SmartFade.Edge)? {
            guard active === from, matches(source), self.limit == limit else { return nil }
            if let duration {
                guard duration.isFinite, abs(duration - tail.duration) <= 0.001 else { return nil }
            }
            return (tail, head)
        }
    }
    #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
    private(set) var fixtureScans = 0
    private(set) var fixtureHandoffs = 0
    var fixturePreroll: Bool { preroll.requested }
    #endif

    func protects(_ next: PlaybackItem?) -> Bool {
        armed && candidate === next
    }

    func retire(_ item: PlaybackItem) {
        if previous !== item { item.close() }
    }

    func cancel() {
        timer?.cancel()
        timer = nil
        reader.stop()
        earlyHeadClose?()
        earlyHeadClose = nil
        candidate = nil
        activeDeck = nil
        candidateSource = nil
        candidateStartedAt = nil
        scanned = false
        scanStartedWithLocal = false
        localRetryUsed = false
        status = nil
        summary = nil
        scanRetry = SmartFade.ScanRetry()
        armed = false
        awaitingStandby = false
        bufferedOnly = false
        clock = SmartFade.OutgoingClock()
        if preroll.requested { standby?.cancelPendingPrerolls() }
        preroll = SmartFade.Preroll()
        standby?.pause()
        standby?.removeAllItems()
        standby = nil
        incoming?.close()
        incoming = nil
        tail?.pause()
        tail?.removeAllItems()
        tail = nil
        previous?.close()
        previous = nil
        applyMix(.incoming)
        primary = nil
        promoted = nil
    }

    func prepare(player: AVQueuePlayer, active: PlaybackItem, next: PlaybackItem?, nextSource: PlaybackSource,
                 fallbackPosition: Double, localTail: URL?, localHead: URL?,
                 headAsset: @escaping @MainActor () -> (analysis: AVAsset, precise: AVAsset, close: @MainActor () -> Void)?,
                 limit: Int, profile: FadeProfile, shuffled: Bool,
                 changed: @escaping @MainActor () -> Void,
                 promote: @escaping @MainActor (AVQueuePlayer, PlaybackItem) -> Void) {
        guard !mixing, limit > 0, player.timeControlStatus == .playing,
              active.source.index + 1 == nextSource.index,
              next == nil || next?.source.index == nextSource.index,
              SmartFade.eligible(active.source.track, nextSource.track, shuffled: shuffled, profile: profile)
        else { return }
        let now = ProcessInfo.processInfo.systemUptime
        let sameSource = candidateSource.map {
            $0.index == nextSource.index && $0.track == nextSource.track && $0.quality == nextSource.quality
        } ?? false
        let sameQueued = next == nil || candidate == nil || candidate === next
        let samePair = sameSource && activeDeck === active && sameQueued
        if samePair {
            if let next { candidate = next }
            candidateSource = nextSource
        } else {
            cancel()
            candidate = next
            activeDeck = active
            candidateSource = nextSource
            candidateStartedAt = now
        }
        let fromTrack = active.source.track
        let toTrack = nextSource.track
        func makeStatusSummary(_ kind: SmartFadeKind, detail: String? = nil, criteria: String? = nil) -> SmartFadeSummary {
            SmartFadeSummary(
                kind: kind,
                fromTitle: fromTrack.title, fromArtist: fromTrack.artistName,
                toTitle: toTrack.title, toArtist: toTrack.artistName,
                limitMs: limit, detail: detail, criteria: criteria
            )
        }
        let time = SmartFade.remainingTime(
            itemDuration: active.item.duration.seconds,
            catalogDuration: active.source.track.durationSeconds,
            playbackSeconds: active.item.playbackSeconds,
            fallbackPosition: fallbackPosition
        )
        let hasLocalNow = (localTail != nil || active.bufferedAudio != nil) &&
            (localHead != nil || next?.bufferedAudio != nil)
        if samePair {
            if reader.isScanning { return }
            if awaitingStandby {
                // Early edge analysis already completed; wait until <= 48 s left (and next queued) to allocate the standby AVQueuePlayer.
                guard let remaining = time?.remaining, remaining <= 48, next != nil else { return }
                awaitingStandby = false
            } else if scanned {
                if status == .fadeNoMatch || status == .fadeMissed { return }
                let localUpgrade = status == .fadeReadFailed && !localRetryUsed && !scanStartedWithLocal && hasLocalNow
                if localUpgrade {
                    localRetryUsed = true
                } else {
                    guard let remaining = time?.remaining,
                          scanRetry.startIfDue(now: now, remaining: remaining,
                                               speed: player.rate, limit: max(limit, profile.defaults.output))
                    else { return }
                }
            }
        }
        if time?.exact != true {
            guard active.item.status == .readyToPlay else { return }
            if let started = candidateStartedAt, now - started < 1.5 {
                if summary == nil {
                    status = .fadeWaiting
                    summary = makeStatusSummary(
                        .waiting,
                        detail: "Waiting for track duration metadata before scanning transition edges.",
                        criteria: "Waiting briefly for exact media duration on \"\(fromTrack.title)\" before scanning."
                    )
                    changed()
                }
                return
            }
        }
        if let remaining = time?.remaining, remaining <= 1.4 {
            if summary?.hasPlan != true {
                status = .fadeMissed
                summary = makeStatusSummary(
                    .failed,
                    detail: "Too close to the end of the track to analyze and cue a transition.",
                    criteria: "Remaining time (\(String(format: "%.1f", max(0, remaining)))s) is under the 1.4s minimum cue lead time."
                )
                scanned = true
                changed()
            }
            return
        }
        if !awaitingStandby && summary?.hasPlan != true {
            status = .fadeChecking
            summary = makeStatusSummary(
                .checking,
                criteria: "Scanning \(SmartFade.analysisWindow(limit) / 1000)s at the end of \"\(fromTrack.title)\" and start of \"\(toTrack.title)\"."
            )
            changed()
        }
        let finish: @MainActor ((SmartFade.Edge, SmartFade.Edge)?, String?) -> Void = {
            [weak self, weak active, weak player] edges, failureReason in
            guard let self else { return }
            earlyHeadClose?()
            earlyHeadClose = nil
            guard let active, let player, activeDeck === active,
                  let currentSource = candidateSource,
                  currentSource.index == nextSource.index,
                  currentSource.track == nextSource.track,
                  currentSource.quality == nextSource.quality,
                  player.currentItem === active.item else { return }
            scanned = true
            let currentNext = candidate
            guard let (a, b) = edges else {
                let remainingNow = SmartFade.remainingTime(
                    itemDuration: active.item.duration.seconds,
                    catalogDuration: active.source.track.durationSeconds,
                    playbackSeconds: active.item.playbackSeconds,
                    fallbackPosition: fallbackPosition
                )?.remaining
                let retryAllowed = active.retryable != false && (currentNext?.retryable != false) &&
                    !scanRetry.retried && SmartFade.canRetryRead(remaining: remainingNow, speed: player.rate,
                                                                 limit: max(limit, profile.defaults.output))
                if retryAllowed {
                    scanRetry.readFailed(now: ProcessInfo.processInfo.systemUptime)
                    status = .fadeChecking
                    let reasonNote = failureReason.map { "Initial scan failed (\($0)). " } ?? ""
                    summary = makeStatusSummary(
                        .checking,
                        detail: "Retrying audio edge analysis…",
                        criteria: "\(reasonNote)Scheduling automatic retry with precise timing."
                    )
                } else {
                    status = .fadeReadFailed
                    summary = makeStatusSummary(.failed, detail: failureReason, criteria: failureReason)
                }
                changed()
                return
            }
            earlyMeasurement = EarlyMeasurement(
                active: active, nextIndex: nextSource.index, nextTrack: nextSource.track,
                nextQuality: nextSource.quality, limit: limit, tail: a, head: b
            )
            if let currentNext {
                measurement = SmartFade.Measurement(active: active, next: currentNext, limit: limit, tail: a, head: b)
            }
            let incomingRef = currentNext?.sound.fadeReference ?? SmartFade.Reference()
            guard let plan = SmartFade(tail: a, head: b, maximum: limit,
                                       outgoing: active.sound.fadeReference, incoming: incomingRef),
                  plan.fits(profile.defaults) else {
                let fitsFailure = SmartFade(tail: a, head: b, maximum: limit,
                                            outgoing: active.sound.fadeReference, incoming: incomingRef) != nil
                status = .fadeNoMatch
                summary = SmartFade.noMatchSummary(
                    from: active.source.track, to: nextSource.track, limit: limit,
                    tail: a, head: b, outgoing: active.sound.fadeReference, incoming: incomingRef,
                    reason: fitsFailure ? "Measured tracks are shorter than twice the configured fallback fade duration." : nil
                )
                changed()
                return
            }
            summary = plan.makeSummary(from: active.source.track, to: nextSource.track, limit: limit)
            // A buffering item's clock may not yet be available. The timer
            // checks the real deadline again before arming either deck.
            let duration = SmartFade.validDuration(active.item.duration.seconds) ?? a.duration
            let pos = active.item.playbackSeconds.isFinite && active.item.playbackSeconds >= 0
                ? active.item.playbackSeconds
                : (fallbackPosition.isFinite && fallbackPosition >= 0 ? fallbackPosition : 0)
            let remaining = duration - pos
            if remaining.isFinite && (remaining > 48 || currentNext == nil) {
                // Plan is ready early! Publish it to Signal Path and defer creating the standby player until <= 48 s (and next is queued).
                status = .fadePrepared
                awaitingStandby = true
                changed()
                return
            }
            guard let currentNext else {
                status = .fadePrepared
                awaitingStandby = true
                changed()
                return
            }
            if player.timeControlStatus == .playing, remaining.isFinite,
               !plan.inTime(duration: duration, remaining: remaining, manual: profile.defaults.output),
               !plan.canPrepareBufferedCue(duration: duration, remaining: remaining, speed: player.rate,
                                           defaults: profile.defaults),
               !plan.canWaitForSilence(duration: duration, remaining: remaining, manual: profile.defaults.output,
                                       speed: player.rate, gain: active.sound.gain) {
                status = .fadeMissed
                let detail = "Too close to the end of the track to cue the crossfade."
                summary = makeStatusSummary(.failed, detail: detail, criteria: detail)
                changed()
                return
            }
            guard let copy = PlaybackItem(shadowing: currentNext) else {
                status = .fadeReadFailed
                let detail = "Couldn't prepare a secondary player for the upcoming track."
                summary = makeStatusSummary(.failed, detail: detail, criteria: detail)
                changed()
                return
            }
            copy.albumIntro = true
            let second = AVQueuePlayer(items: [copy.item])
            second.defaultRate = player.defaultRate
            second.volume = 0
            incoming = copy
            standby = second
            changed()
            timer = Task { [weak self] in
                var fade = plan
                var positioned = false
                while !Task.isCancelled {
                    guard let self else { return }
                    if !positioned, copy.item.status == .readyToPlay, copy.sound.ready, active.sound.ready {
                        // Metadata can arrive while the assets decode. Resolve against
                        // the actual two processors before suppressing the manual ramps.
                        guard let refreshed = SmartFade(tail: a, head: b, maximum: limit,
                                                        outgoing: active.sound.fadeReference,
                                                        incoming: copy.sound.fadeReference) else {
                            self.abandon(currentNext, changed: changed)
                            return
                        }
                        fade = refreshed
                        self.summary = refreshed.makeSummary(from: active.source.track, to: currentNext.source.track, limit: limit)
                        if fade.headStart > 0 {
                            let start = CMTime(value: Int64(fade.headStart), timescale: 1000)
                            let ok = await second.seek(to: start, toleranceBefore: .zero, toleranceAfter: .zero)
                            let confirmed = ok ? await SmartFade.confirmIntro(start.seconds) {
                                guard self.incoming === copy, second.currentItem === copy.item,
                                      copy.item.status != .failed else { return nil }
                                return copy.item.playbackSeconds
                            } : false
                            guard !Task.isCancelled, self.incoming === copy else { return }
                            guard confirmed else {
                                self.abandon(currentNext, changed: changed)
                                return
                            }
                        }
                        positioned = true
                    }
                    let wait = self.step(player, active, currentNext, plan: &fade, positioned: positioned,
                                         defaults: profile.defaults, changed: changed, promote: promote)
                    if wait == 0 {
                        self.abandon(currentNext, changed: changed)
                        return
                    }
                    do { try await Task.sleep(nanoseconds: wait * 1_000_000) } catch { return }
                }
            }
        }
        let duration = active.item.duration.seconds
        if let next, let cached = measurement?.reuse(active, next, limit: limit, duration: duration) {
            finish(cached, nil)
            return
        }
        let reuseDuration = SmartFade.validDuration(duration)
        if let cached = earlyMeasurement?.reuse(active, source: nextSource, limit: limit, duration: reuseDuration) {
            finish(cached, nil)
            return
        }
        measurement = nil
        earlyMeasurement = nil
        // Retrying the same quick VBR estimate can miss exactly the same bins.
        // Only the tail needs an accurate end position. Keep the next track's
        // head read cheap and leave both playback cursors untouched.
        let timing: AudioAssetUse = scanRetry.retried ? .preciseTail : .analysis
        let tailScan = localTail.map { timing.asset(at: $0) } ?? active.independentAsset(for: timing)
        let preciseTail = localTail.map { AudioAssetUse.preciseTail.asset(at: $0) } ?? active.independentAsset(for: .preciseTail)
        let headScan: AVAsset?
        let preciseHead: AVAsset?
        if let next {
            headScan = localHead.map { AudioAssetUse.analysis.asset(at: $0) } ?? next.independentAsset()
            preciseHead = localHead.map { AudioAssetUse.preciseTail.asset(at: $0) } ?? next.independentAsset(for: .preciseTail)
        } else if let localHead {
            headScan = AudioAssetUse.analysis.asset(at: localHead)
            preciseHead = AudioAssetUse.preciseTail.asset(at: localHead)
        } else if let opened = headAsset() {
            earlyHeadClose = opened.close
            headScan = opened.analysis
            preciseHead = opened.precise
        } else {
            headScan = nil
            preciseHead = nil
        }
        guard let tailScan, let headScan else {
            earlyHeadClose?()
            earlyHeadClose = nil
            status = .fadeReadFailed
            let detail = "Couldn't open one of the audio streams for edge analysis."
            summary = makeStatusSummary(.failed, detail: detail, criteria: detail)
            scanned = true
            changed()
            return
        }
        scanStartedWithLocal = hasLocalNow
        #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
        fixtureScans += 1
        #endif
        let queuedDuration = next.flatMap { $0.item.status == .readyToPlay ? SmartFade.validDuration($0.item.duration.seconds) : nil }
        reader.overlap(tailScan, headScan, duration: duration, queuedDuration: queuedDuration,
                       limit: limit, bufferedTail: active.bufferedAudio, bufferedHead: next?.bufferedAudio,
                       timing: timing, preciseTail: preciseTail, preciseHead: preciseHead,
                       localTail: localTail, localHead: localHead, complete: finish)
    }

    private func abandon(_ next: PlaybackItem, changed: () -> Void) {
        let missed = !mixing
        let previousSummary = summary
        cancel()
        // Re-reading the assets cannot improve a missed deadline. A new item
        // or explicit seek/cancellation allows a retry.
        if missed {
            candidate = next
            status = .fadeMissed
            if let prev = previousSummary {
                let detail = "Transition wasn't ready in time before the track ended."
                summary = SmartFadeSummary(
                    kind: .failed,
                    fromTitle: prev.fromTitle, fromArtist: prev.fromArtist,
                    toTitle: prev.toTitle, toArtist: prev.toArtist,
                    limitMs: prev.limitMs,
                    detail: detail,
                    criteria: detail
                )
            }
        }
        changed()
    }

    // The buffer flag alone can describe samples left behind by an intro
    // seek. Use the actual cut for both preroll and the final handoff.
    private static func standbyBuffer(_ incoming: PlaybackItem, plan: SmartFade, rate: Float) -> SmartFade.CueBuffer {
        guard !incoming.item.isPlaybackBufferEmpty else { return .empty }
        let ranges = incoming.item.loadedTimeRanges.lazy.map { value in
            let range = value.timeRangeValue
            return (start: range.start.seconds, end: range.end.seconds)
        }
        return plan.cueBuffer(empty: false, ranges: ranges, speed: rate,
                              position: incoming.item.playbackSeconds)
    }

    /// All deadlines follow the outgoing media clock, even at non-default speed.
    private func step(_ player: AVQueuePlayer, _ active: PlaybackItem, _ next: PlaybackItem,
                      plan: inout SmartFade, positioned: Bool, defaults: TrackFades, changed: () -> Void,
                      promote: (AVQueuePlayer, PlaybackItem) -> Void) -> UInt64 {
        guard player.currentItem === active.item, active.item.status != .failed else { return 0 }
        // Rebuffering while the scanner finishes must not permanently veto
        // this pair. Pause, skip, stop, and a new seek explicitly cancel us.
        if player.timeControlStatus != .playing { return mixing ? 0 : 100 }
        let duration = active.item.duration.seconds
        let remaining: Double
        switch clock.read(duration: duration, position: active.item.playbackSeconds,
                          mixing: mixing, now: ProcessInfo.processInfo.systemUptime) {
        case .stop: return 0
        case .wait:
            status = .fadeChecking
            return 20
        case .remaining(let value): remaining = value
        }
        let manual = defaults.output
        let elapsed = plan.startBeforeEnd - Int(remaining * 1000)
        if !mixing {
            guard let standby, let incoming, candidate === next,
                  next.item.status != .failed, incoming.item.status != .failed else { return 0 }
            // Preserve both ordinary ramps while the second decoder and its mix
            // are loading. Never lift the current song out of a fade already underway.
            if !armed {
                switch plan.preparation(duration: duration, remaining: remaining, manual: manual,
                                        decoderReady: positioned && incoming.item.status == .readyToPlay,
                                        mixReady: active.sound.ready && incoming.sound.ready) {
                case .wait: return 50
                case .skip:
                    // Inside the usual setup margin, keep checking until the
                    // last safe preparation tick. Do not seek either deck here.
                    if plan.canPrepareBufferedCue(duration: duration, remaining: remaining,
                                                  speed: player.rate, defaults: defaults) {
                        guard positioned, standby.status == .readyToPlay, standby.rate == 0,
                              incoming.item.status == .readyToPlay, active.sound.ready, incoming.sound.ready,
                              standby.currentItem === incoming.item, player.items().last === next.item
                        else { return 20 }
                        let speed = player.rate
                        let buffer = Self.standbyBuffer(incoming, plan: plan, rate: speed)
                        switch preroll.bufferedCue(untilCueMs: -elapsed, speed: speed, buffer: buffer) {
                        case .prime:
                            status = .buffering
                            standby.preroll(atRate: speed, completionHandler: nil)
                            return 20
                        case .wait: return 20
                        case .arm:
                            bufferedOnly = true
                            armed = true
                        }
                        break
                    }
                    // Once the cue is missed only verified silence may be skipped.
                    guard plan.canWaitForSilence(duration: duration, remaining: remaining,
                                                 manual: manual, speed: player.rate, gain: active.sound.gain)
                    else { return 0 }
                    guard elapsed >= plan.overlap, positioned, incoming.item.status == .readyToPlay,
                          active.sound.ready, incoming.sound.ready else { return 50 }
                case .arm:
                    armed = true
                    status = .fadePrepared
                    changed()
                }
            }
            if elapsed < 0 {
                // Prime only the paused copy, after any intro seek. AVPlayer
                // requires the player itself to be ready as well as its item.
                let speed = player.rate
                if armed, !preroll.requested, standby.currentItem === incoming.item, player.items().last === next.item,
                   preroll.startIfDue(untilCueMs: -elapsed, speed: speed, rate: standby.rate,
                                      ready: standby.status == .readyToPlay && incoming.item.status == .readyToPlay,
                                      buffer: Self.standbyBuffer(incoming, plan: plan, rate: speed)) {
                    standby.preroll(atRate: speed, completionHandler: nil)
                }
                if armed { status = .fadePrepared }
                return SmartFade.countdownDelay(remainingMs: -elapsed, speed: player.rate)
            }
            let rate = player.rate
            let buffer = Self.standbyBuffer(incoming, plan: plan, rate: rate)
            guard standby.currentItem === incoming.item, player.items().last === next.item else { return 0 }
            let ready = incoming.item.status == .readyToPlay && active.sound.ready && incoming.sound.ready
            switch plan.handoff(duration: duration, remaining: remaining, elapsed: elapsed,
                                speed: rate, gain: active.sound.gain, manual: manual, armed: armed,
                                ready: ready && (!bufferedOnly || (standby.status == .readyToPlay && buffer == .primed)),
                                buffer: buffer) {
            case .skip: return 0
            case .wait:
                // Signal path should no longer claim a transition is ready
                // while the standby is starved or rebuilding its mix.
                status = buffer == .primed ? .fadeChecking : .buffering
                // A late scan or intro seek can miss the entire preroll
                // window. A paused player may not refill by itself. Leave
                // the original queue intact and recheck on the next tick.
                if preroll.recover(plan, duration: duration, remaining: remaining, manual: manual,
                                   speed: rate, gain: active.sound.gain, rate: standby.rate,
                                   ready: ready && standby.status == .readyToPlay, buffer: buffer) {
                    standby.preroll(atRate: rate, completionHandler: nil)
                }
                return elapsed < SmartFade.overshoot(speed: rate) ? 10 : 50
            case .start: break
            }
            // Commit only with a ready replacement. The same metadata and loader
            // transfer to the promoted item. The old queue can no longer auto-advance.
            if preroll.requested { standby.cancelPendingPrerolls() }
            player.remove(next.item)
            incoming.takeStream(from: next)
            next.close()
            promoted = incoming
            previous = active
            tail = player
            primary = standby
            // A missed transition can land inside an already silent tail.
            // In that case start at normal level, even on the first tick.
            applyMix(elapsed < plan.overlap ? .outgoing : .incoming)
            armed = false
            self.incoming = nil
            self.standby = nil
            // Like 1.8, start a primed decoder on the media deadline.
            // Keep AVPlayer's normal stall recovery for uncertain buffers.
            if buffer == .primed {
                standby.playImmediately(atRate: rate)
            } else {
                standby.play()
            }
            #if OTOHARI_LOOPBACK_TEST && targetEnvironment(simulator)
            fixtureHandoffs += 1
            #endif
            promote(standby, incoming)
        }
        guard let primary, let promoted, primary.currentItem === promoted.item,
              promoted.item.status != .failed, !Task.isCancelled else { return 0 }
        let position = promoted.item.playbackSeconds
        // The timebase may still be unavailable on the first tick after promotion.
        // Let the outgoing track continue until the new clock moves or the tail ends.
        let headMs = position.isFinite && position > 0 && position < 3601 ? Int(position * 1000) : 0
        let levels = plan.blend(elapsed: elapsed, headElapsed: headMs - plan.headStart,
                                uptimeMs: Int(ProcessInfo.processInfo.systemUptime * 1000),
                                available: true, playing: primary.timeControlStatus == .playing,
                                outgoingGain: active.sound.gain, incomingGain: promoted.sound.gain)
        if levels == .incoming { return 0 }
        applyMix(levels)
        return plan.mixDelay(elapsed: elapsed, speed: player.rate)
    }
}
#endif
