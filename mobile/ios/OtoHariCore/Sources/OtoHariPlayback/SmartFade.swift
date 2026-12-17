import Foundation
import OtoHariCore

/// Edge arrays start at the cut and run inward in 100 ms bins, on both platforms.
struct SmartFade {
    static let choices = [0, 2000, 4000, 6000, 8000, 10000, 12000]

    // The countdown is measured on the media timeline, while Task.sleep uses real time.
    static func countdownDelay(remainingMs: Int, speed: Float) -> UInt64 {
        let rate = speed.isFinite ? max(1, Double(speed)) : 1
        return UInt64(min(500, max(5, Double(remainingMs) / (2 * rate))))
    }

    static func overshoot(speed: Float) -> Int {
        max(80, Int(ceil(50 * Double(speed.isFinite ? min(4, speed) : 1))))
    }

    struct Reference {
        var gain = 1.0
        var trackGainDB: Double?
    }

    struct Cue {
        let body: Double
        let silence, soft: Int
    }

    struct Edge {
        let levels, peaks: [Double]
        let duration: Double

        var valid: Bool {
            (0.8...3600).contains(duration) && !levels.isEmpty && levels.count == peaks.count
                && levels.allSatisfy { (0...1).contains($0) } && peaks.allSatisfy { (0...1).contains($0) }
        }

        func cue(_ reference: Reference) -> Cue {
            let gain = reference.gain
            let body: Double
            if let db = reference.trackGainDB, db.isFinite {
                body = min(0.5, max(0.005, pow(10, (-18 - db) / 20) * gain))
            } else {
                body = (levels.max() ?? 0) * gain
            }
            let silence = min(0.0018, body * 0.01)
            // Keep trims strictly below a quarter, even at an exact bin boundary.
            let bins = levels.prefix((Int(duration * 1000) - 1) / 400).prefix { $0 * gain <= silence }.count
            // Allow for rounding in the server's dB tags at the -14 dB boundary.
            let soft = min(0.126, max(0.0056, body * 0.201))
            return Cue(body: body, silence: bins * 100, soft: run(after: bins, gain: gain, below: soft))
        }

        func run(after bins: Int, gain: Double, below threshold: Double) -> Int {
            let count = levels.dropFirst(bins).prefix { $0 * gain <= threshold }.count
            return count >= 2 ? count * 100 : 0
        }

        func peak(at ms: Int, gain: Double) -> Double {
            guard gain.isFinite, gain > 0 else { return 1 }
            let bin = min(peaks.count - 1, max(0, ms / 100))
            return min(1, (peaks[max(0, bin - 1)...min(peaks.count - 1, bin + 1)].max() ?? 1) * gain)
        }
    }

    static func eligible(_ from: Track, _ to: Track, shuffled: Bool, profile: FadeProfile) -> Bool {
        guard from.id != to.id, !from.continuesAlbum(to, shuffled: shuffled) else { return false }
        let minimum = Double(max(400, profile.defaults.input, profile.defaults.output)) * 0.002
        return [from, to].allSatisfy {
            profile.songs[$0.id] == nil && (minimum...3600).contains($0.durationSeconds ?? 0)
        }
    }

    private let tail, head: Edge
    let tailSilence, headStart, overlap: Int
    private let fadeIn, fadeOut: Int

    // Tail bins count backwards from the physical end, including any dead air.
    var startBeforeEnd: Int { tailSilence + overlap }

    init?(tail: Edge, head: Edge, maximum: Int,
          outgoing: Reference = Reference(), incoming: Reference = Reference()) {
        guard Self.choices.contains(maximum), maximum > 0, tail.valid, head.valid,
              [outgoing, incoming].allSatisfy({ $0.gain.isFinite && $0.gain > 0 }) else { return nil }
        let a = tail.cue(outgoing), b = head.cue(incoming)
        let limit = min(maximum, Int(min(tail.duration, head.duration) * 500),
                        tail.levels.count * 100 - a.silence, head.levels.count * 100 - b.silence)
        self.tail = tail
        self.head = head
        tailSilence = a.silence
        headStart = b.silence

        // Don't treat soft music as disposable silence. Bring the incoming
        // track up promptly and let its natural intro play over the decay.
        let span: Int
        if a.soft > 0, b.soft > 0 {
            span = min(limit, a.soft + b.soft)
        } else if a.soft > 0 {
            let drop = tail.run(after: a.silence / 100, gain: outgoing.gain, below: b.body * 0.16)
            span = min(limit, a.soft, max(1500, drop), 3500)
        } else {
            span = min(limit, b.soft, 3500)
        }
        if span < 400 {
            guard a.silence + b.silence >= 200, limit >= 20 else { return nil }
            overlap = 20
            fadeIn = 20
            fadeOut = 20
        } else {
            overlap = span
            if a.soft > 0, b.soft > 0 {
                fadeIn = min(150, max(60, b.soft / 4), span / 4)
                fadeOut = min(1500, max(300, a.soft / 2), span)
            } else if a.soft > 0 {
                fadeIn = 40
                fadeOut = span
            } else {
                fadeIn = 120
                fadeOut = min(250, span / 3)
            }
        }
    }

    // A 15 ms tick could skip an entire 20 ms segue at double speed.
    func mixDelay(elapsed: Int, speed: Float) -> UInt64 {
        guard elapsed < fadeIn || overlap - elapsed <= fadeOut else { return 15 }
        let rate = speed.isFinite ? max(1, Double(speed)) : 1
        let ramp = elapsed < fadeIn ? fadeIn : fadeOut
        return UInt64(min(15, max(3, Double(ramp) / (4 * rate))))
    }

    func inTime(duration: Double, remaining: Double, manual: Int) -> Bool {
        abs(duration - tail.duration) <= 0.1 && remaining * 1000 > Double(max(manual, startBeforeEnd) + 1000)
    }

    enum Preparation { case wait, arm, skip }

    func preparation(duration: Double, remaining: Double, manual: Int, decoderReady: Bool, mixReady: Bool) -> Preparation {
        guard inTime(duration: duration, remaining: remaining, manual: manual) else { return .skip }
        return decoderReady && mixReady ? .arm : .wait
    }

    struct Levels: Equatable {
        // Keep unscaled envelope weights so a live volume change can reapply
        // the peak ceiling immediately without advancing the mix.
        let tail, head, ceiling: Float
        static let outgoing = Levels(tail: 1, head: 0, ceiling: 1)
        static let incoming = Levels(tail: 0, head: 1, ceiling: 1)
    }

    struct Limiter {
        private var smoothed = 1.0
        private var applied = 1.0
        private var last: Int?

        mutating func ceiling(peak: Double, uptimeMs: Int) -> Float {
            let target = 1 / max(1, peak)
            let delta = last.map { max(0, uptimeMs - $0) } ?? 15
            last = uptimeMs
            let time = target < smoothed ? 15.0 : 150.0
            smoothed += (target - smoothed) * (1 - exp(-Double(delta) / time))
            // Enforce the hard cap immediately. The next tick must release
            // from the actual applied level, even after a one-tick transient.
            let release = applied + (target - applied) * (1 - exp(-Double(delta) / 150))
            applied = min(target, smoothed, release)
            return Float(applied)
        }
    }

    private var limiter = Limiter()
    private var anchor: Int?
    private var furthestHead = 0
    private var furthest = -1
    private var lastAdvance = 0
    private var finished = false

    private mutating func finish() -> Levels {
        finished = true
        return .incoming
    }

    func envelope(played: Int, anchor: Int) -> Levels {
        let length = overlap - anchor
        guard length > 0, played < length else { return .incoming }
        guard played > 0 else { return .outgoing }
        func ease(_ ms: Int, _ span: Int) -> Double {
            let u = Double(min(ms, span)) / Double(span)
            return sin(u * u * (3 - 2 * u) * .pi / 2)
        }
        return Levels(tail: Float(ease(length - played, min(length, fadeOut))),
                      head: Float(ease(played, min(length, fadeIn))), ceiling: 1)
    }

    /// Uptime only bounds an unresponsive tail and smooths headroom. Both
    /// media clocks must advance for the envelope to move, at any speed.
    mutating func blend(elapsed: Int, headElapsed: Int, uptimeMs: Int, available: Bool, playing: Bool,
                        outgoingGain: Double, incomingGain: Double) -> Levels {
        guard !finished, available, elapsed < overlap else { return finish() }
        let now = max(0, elapsed)
        if now > furthest {
            furthest = now
            lastAdvance = uptimeMs
        } else if uptimeMs - lastAdvance >= 500 { return finish() }

        if playing { furthestHead = max(furthestHead, headElapsed) }
        guard furthestHead > 0 else { return .outgoing }
        if anchor == nil { anchor = max(0, furthest - furthestHead) }
        let first = anchor ?? 0
        guard furthestHead <= furthest - first + 100 else { return finish() }
        let weights = envelope(played: min(furthest - first, furthestHead), anchor: first)
        // Use actual deck positions, not estimated envelope progress. A decoder
        // can start late or buffer even while the outgoing audio keeps moving.
        let peakA = tail.peak(at: startBeforeEnd - furthest, gain: outgoingGain)
        let peakB = head.peak(at: headStart + furthestHead, gain: incomingGain)
        let sum = Double(weights.tail) * peakA + Double(weights.head) * peakB
        return Levels(tail: weights.tail, head: weights.head, ceiling: limiter.ceiling(peak: sum, uptimeMs: uptimeMs))
    }
}
