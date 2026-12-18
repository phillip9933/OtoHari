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
    private var armed = false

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
        candidate = nil
        armed = false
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

    func prepare(player: AVQueuePlayer, active: PlaybackItem, next: PlaybackItem, limit: Int,
                 profile: FadeProfile, shuffled: Bool,
                 changed: @escaping @MainActor () -> Void,
                 promote: @escaping @MainActor (AVQueuePlayer, PlaybackItem) -> Void) {
        guard !mixing, candidate !== next, limit > 0, player.timeControlStatus == .playing,
              active.source.index + 1 == next.source.index,
              SmartFade.eligible(active.source.track, next.source.track, shuffled: shuffled, profile: profile)
        else { return }
        let remaining = active.item.duration.seconds - active.item.playbackSeconds
        guard remaining.isFinite, remaining <= 48, remaining > 1.4 else { return }
        cancel()
        candidate = next
        guard let tailScan = active.independentAsset(), let headScan = next.independentAsset() else { return }
        reader.overlap(tailScan, headScan, limit: limit) { [weak self, weak active, weak next, weak player] edges in
            guard let self, let (a, b) = edges, let active, let next, let player, candidate === next,
                  let plan = SmartFade(tail: a, head: b, maximum: limit,
                                       outgoing: active.sound.fadeReference, incoming: next.sound.fadeReference),
                  player.currentItem === active.item, player.timeControlStatus == .playing,
                  plan.inTime(duration: active.item.duration.seconds,
                              remaining: active.item.duration.seconds - active.item.playbackSeconds,
                              manual: profile.defaults.output) else { return }
            guard let copy = PlaybackItem(shadowing: next) else { return }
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
                            self.abandon(next, changed: changed)
                            return
                        }
                        fade = refreshed
                        if fade.headStart > 0 {
                            let start = CMTime(value: Int64(fade.headStart), timescale: 1000)
                            let ok = await second.seek(to: start, toleranceBefore: .zero, toleranceAfter: .zero)
                            guard !Task.isCancelled, self.incoming === copy else { return }
                            guard ok, abs(copy.item.playbackSeconds - start.seconds) <= 0.01 else {
                                self.abandon(next, changed: changed)
                                return
                            }
                        }
                        positioned = true
                    }
                    let wait = self.step(player, active, next, plan: &fade, positioned: positioned,
                                         manual: profile.defaults.output, changed: changed, promote: promote)
                    if wait == 0 {
                        self.abandon(next, changed: changed)
                        return
                    }
                    do { try await Task.sleep(nanoseconds: wait * 1_000_000) } catch { return }
                }
            }
        }
    }

    private func abandon(_ next: PlaybackItem, changed: () -> Void) {
        let missed = !mixing
        cancel()
        // Re-reading the assets cannot improve a missed deadline. A new item
        // or explicit seek/cancellation allows a retry.
        if missed { candidate = next }
        changed()
    }

    /// All deadlines follow the outgoing media clock, even at non-default speed.
    private func step(_ player: AVQueuePlayer, _ active: PlaybackItem, _ next: PlaybackItem,
                      plan: inout SmartFade, positioned: Bool, manual: Int, changed: () -> Void,
                      promote: (AVQueuePlayer, PlaybackItem) -> Void) -> UInt64 {
        let remaining = active.item.duration.seconds - active.item.playbackSeconds
        guard remaining.isFinite, remaining > 0, remaining < 3601, player.currentItem === active.item,
              player.timeControlStatus == .playing else { return 0 }
        let elapsed = plan.startBeforeEnd - Int(remaining * 1000)
        if !mixing {
            guard let standby, let incoming, candidate === next,
                  next.item.status != .failed, incoming.item.status != .failed else { return 0 }
            // Preserve both ordinary ramps while the second decoder and its mix
            // are loading. Never lift the current song out of a fade already underway.
            if !armed {
                switch plan.preparation(duration: active.item.duration.seconds, remaining: remaining, manual: manual,
                                        decoderReady: positioned && incoming.item.status == .readyToPlay,
                                        mixReady: active.sound.ready && incoming.sound.ready) {
                case .wait: return 50
                case .skip: return 0
                case .arm:
                    armed = true
                    changed()
                }
            }
            if elapsed < 0 { return SmartFade.countdownDelay(remainingMs: -elapsed, speed: player.rate) }
            guard elapsed <= SmartFade.overshoot(speed: player.rate), elapsed < plan.overlap,
                  incoming.item.status == .readyToPlay, active.sound.ready, incoming.sound.ready,
                  standby.currentItem === incoming.item, player.items().last === next.item else { return 0 }
            // Commit only with a ready replacement. The same metadata and loader
            // transfer to the promoted item. The old queue can no longer auto-advance.
            player.remove(next.item)
            incoming.takeStream(from: next)
            next.close()
            promoted = incoming
            previous = active
            tail = player
            primary = standby
            applyMix(.outgoing)
            armed = false
            self.incoming = nil
            self.standby = nil
            standby.play()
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
