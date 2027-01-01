import Foundation
import OtoHariCore

public enum SmartFadeKind: String, Equatable, Sendable {
    case smoothOverlap
    case silenceTrim
    case beatMatch
    case noMatch
    case waiting
    case checking
    case excluded
    case failed
}

public struct SmartFadeSummary: Equatable, Sendable {
    public let kind: SmartFadeKind
    public let fromTitle: String
    public let fromArtist: String
    public let toTitle: String
    public let toArtist: String
    public let limitMs: Int
    public let overlapMs: Int
    public let tailSilenceMs: Int
    public let headSilenceMs: Int
    public let tailSoftMs: Int
    public let headSoftMs: Int
    public let fadeOutMs: Int
    public let fadeInMs: Int
    public let tailGainDb: Double?
    public let headGainDb: Double?
    public let tailBins: [Float]
    public let headBins: [Float]
    public let binMs: Int
    public let detail: String?
    public let criteria: String?

    public init(
        kind: SmartFadeKind,
        fromTitle: String,
        fromArtist: String,
        toTitle: String,
        toArtist: String,
        limitMs: Int,
        overlapMs: Int = 0,
        tailSilenceMs: Int = 0,
        headSilenceMs: Int = 0,
        tailSoftMs: Int = 0,
        headSoftMs: Int = 0,
        fadeOutMs: Int = 0,
        fadeInMs: Int = 0,
        tailGainDb: Double? = nil,
        headGainDb: Double? = nil,
        tailBins: [Float] = [],
        headBins: [Float] = [],
        binMs: Int = 100,
        detail: String? = nil,
        criteria: String? = nil
    ) {
        self.kind = kind
        self.fromTitle = fromTitle
        self.fromArtist = fromArtist
        self.toTitle = toTitle
        self.toArtist = toArtist
        self.limitMs = limitMs
        self.overlapMs = overlapMs
        self.tailSilenceMs = tailSilenceMs
        self.headSilenceMs = headSilenceMs
        self.tailSoftMs = tailSoftMs
        self.headSoftMs = headSoftMs
        self.fadeOutMs = fadeOutMs
        self.fadeInMs = fadeInMs
        self.tailGainDb = tailGainDb
        self.headGainDb = headGainDb
        self.tailBins = tailBins
        self.headBins = headBins
        self.binMs = binMs
        self.detail = detail
        self.criteria = criteria
    }

    public var hasPlan: Bool {
        kind == .smoothOverlap || kind == .silenceTrim || kind == .beatMatch
    }

    public var transitionLabel: String {
        switch kind {
        case .beatMatch: return "Beat-matched crossfade"
        case .smoothOverlap: return "Smooth overlap crossfade"
        case .silenceTrim: return "Silence trim + micro-splice"
        case .noMatch: return "Gapless clean cut"
        case .waiting: return "Waiting"
        case .checking: return "Analyzing"
        case .excluded: return "Preserved"
        case .failed: return "Fallback"
        }
    }

    public var decisionDetail: String {
        criteria ?? detail ?? explanation
    }

    public var headline: String {
        switch kind {
        case .beatMatch:
            return "Beat-matched \(Self.formatMs(overlapMs)) overlap"
        case .smoothOverlap:
            let trimmed = tailSilenceMs + headSilenceMs
            if trimmed >= 200 {
                return "\(Self.formatMs(overlapMs)) overlap · trims \(Self.formatMs(trimmed)) silence"
            }
            return "\(Self.formatMs(overlapMs)) overlap"
        case .silenceTrim:
            return "Clean splice · trims \(Self.formatMs(tailSilenceMs + headSilenceMs)) silence"
        case .noMatch:
            return "Clean cut · no soft edge or beat match"
        case .waiting:
            return detail ?? "Waiting to analyze tracks"
        case .checking:
            return "Analyzing both tracks…"
        case .excluded:
            return detail ?? "Preserved as-is"
        case .failed:
            return detail ?? "Couldn't analyze audio"
        }
    }

    public var explanation: String {
        switch kind {
        case .beatMatch:
            return "Detected matching rhythmic pulses at the end of \"\(fromTitle)\" and start of \"\(toTitle)\". Both tracks will overlap for \(Self.formatMs(overlapMs)) in time with the beat."
        case .smoothOverlap:
            var text = "Measured the outro of \"\(fromTitle)\" and intro of \"\(toTitle)\" and planned a \(Self.formatMs(overlapMs)) crossfade"
            if tailSilenceMs >= 200 && headSilenceMs >= 200 {
                text += ", trimming \(Self.formatMs(tailSilenceMs)) of trailing silence and skipping \(Self.formatMs(headSilenceMs)) of leading silence"
            } else if tailSilenceMs >= 200 {
                text += ", trimming \(Self.formatMs(tailSilenceMs)) of trailing silence"
            } else if headSilenceMs >= 200 {
                text += ", skipping \(Self.formatMs(headSilenceMs)) of leading silence"
            }
            text += ". Outgoing tapers over \(Self.formatMs(fadeOutMs)) while incoming enters over \(Self.formatMs(fadeInMs)) with peak protection."
            return text
        case .silenceTrim:
            return "Both tracks start and end strongly without a soft outro or intro, so Smart Fade skips \(Self.formatMs(tailSilenceMs + headSilenceMs)) of dead air with a \(overlapMs) ms micro-splice to avoid clicks."
        case .noMatch:
            return "Neither track has a quiet edge, trailing silence, or matching beat pattern, so OtoHari plays a clean gapless transition without cutting into the music."
        case .waiting:
            return detail ?? "Waiting for the current track to buffer before scanning the transition edges."
        case .checking:
            return "Decoding the outro of \"\(fromTitle)\" and intro of \"\(toTitle)\" to find the cleanest transition point."
        case .excluded:
            return detail ?? "Smart Fade is intentionally bypassed for this track pair."
        case .failed:
            return detail ?? "Smart Fade couldn't read enough audio from one of the tracks in time, so standard playback will continue cleanly."
        }
    }

    public static func formatMs(_ ms: Int) -> String {
        if ms < 1000 { return "\(ms) ms" }
        if ms % 1000 == 0 { return "\(ms / 1000)s" }
        return String(format: "%.1fs", Double(ms) / 1000.0)
    }
}

/// Edge arrays start at the cut and run inward in 100 ms bins, on both platforms.
struct SmartFade {
    static let choices = [0, 2000, 4000, 6000, 8000, 10000, 12000]

    // Overlap is not the scan length. A 2 s fade can follow 3 s of
    // silence. Look far enough inward to find the body without exceeding
    // the existing 12 s analysis budget or half of either song.
    static func analysisWindow(_ limit: Int) -> Int {
        guard choices.contains(limit), limit > 0 else { return 0 }
        return min(12_000, max(6_000, limit + 2_000))
    }

    static func validDuration(_ seconds: Double?) -> Double? {
        guard let seconds, seconds.isFinite, (0.8...3600).contains(seconds) else { return nil }
        return seconds
    }

    static func remainingTime(itemDuration: Double, catalogDuration: Double?,
                              playbackSeconds: Double, fallbackPosition: Double) -> (duration: Double, remaining: Double, exact: Bool)? {
        let pos: Double
        if playbackSeconds.isFinite && playbackSeconds >= 0 {
            pos = playbackSeconds
        } else if fallbackPosition.isFinite && fallbackPosition >= 0 {
            pos = fallbackPosition
        } else {
            pos = 0
        }
        if let exact = validDuration(itemDuration) {
            return (exact, exact - pos, true)
        }
        if let catalog = validDuration(catalogDuration) {
            return (catalog, catalog - pos, false)
        }
        return nil
    }

    static func canRetryRead(remaining: Double?, speed: Float, limit: Int) -> Bool {
        guard let remaining, remaining.isFinite, speed.isFinite, speed > 0 else { return false }
        return remaining > max(8, Double(limit) / 1000 + 3) * max(1, Double(speed)) + 2.5
    }

    // Analysis assets can use a quick duration estimate. Locate the tail
    // on the audible item's timeline, but reject incompatible assets. A
    // complete set of decoded bins is still required before trimming.
    static func scanDuration(estimate: Double, playback: Double?) -> Double? {
        guard (0.8...3600).contains(estimate) else { return nil }
        guard let playback else { return estimate }
        let tolerance = min(0.5, max(0.1, playback * 0.01))
        guard (0.8...3600).contains(playback), abs(estimate - playback) <= tolerance else { return nil }
        return playback
    }

    // The intro always starts at zero. If the separate scan asset has
    // no duration yet, the queued item can bound the excerpt instead.
    // Never use a catalog estimate, relax the tail check or accept live
    // audio. EdgeSamples still requires the full requested PCM window.
    static func introDuration(estimate: Double, queued: Double?) -> Double? {
        if (estimate.isNaN || estimate == 0), let queued {
            return scanDuration(estimate: queued, playback: nil)
        }
        return scanDuration(estimate: estimate, playback: nil)
    }

    // Only retain the last pair of RMS and peak bins. A seek resets the
    // decoder clocks, while measurements belong to the same two assets.
    // Never retain the decks, audio data, gain settings or a scheduled cue.
    struct Measurement<Deck: AnyObject> {
        weak var active: Deck?
        weak var next: Deck?
        let limit: Int
        let tail, head: Edge

        func reuse(_ from: Deck, _ to: Deck, limit: Int, duration: Double) -> (Edge, Edge)? {
            guard active === from, next === to, self.limit == limit,
                  duration.isFinite, abs(duration - tail.duration) <= 0.001 else { return nil }
            return (tail, head)
        }
    }

    // Reuse the player tick. Only a failed read can schedule a second
    // scan, never a complete analysis that found no usable transition.
    struct ScanRetry {
        private var earliest: TimeInterval?
        private(set) var retried = false

        mutating func readFailed(now: TimeInterval) {
            if !retried { earliest = now + 2 }
        }

        mutating func startIfDue(now: TimeInterval, remaining: Double, speed: Float, limit: Int) -> Bool {
            guard let earliest, now >= earliest, remaining.isFinite, speed.isFinite,
                  remaining > max(8, Double(limit) / 1000 + 3) * max(1, Double(speed)) else { return false }
            self.earliest = nil
            retried = true
            return true
        }
    }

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
        let silentWindow: Bool
    }

    struct Edge {
        let levels, peaks: [Double]
        let duration: Double
        var pulse: [Double] = []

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
            // Compression can leave tiny residuals across an otherwise silent
            // window. Reserve one decoded bin for the splice only if even
            // the peaks stay below the existing gain-adjusted cutoff.
            let quiet = levels.prefix { $0 * gain <= silence }.count
            // With no tag, an entire window of dither becomes its own loudness
            // reference. Only accept two 16-bit steps, before AND after gain,
            // across every bin. Never raise the cutoff for a partial window.
            let floor = (2.0 / 32768) / max(1, gain)
            let dither = reference.trackGainDB?.isFinite != true && levels.allSatisfy { $0 <= floor }
                && peaks.allSatisfy { $0 <= floor }
            let silentWindow = levels.count >= 4 && peaks.count == levels.count
                && (dither || (quiet == levels.count && peaks.allSatisfy { $0 * gain <= silence }))
            let available = silentWindow ? levels.count - 1 : quiet
            let bins = min(available, (Int(duration * 1000) - 1) / 400)
            // Allow for rounding in the server's dB tags at the -14 dB boundary.
            let soft = min(0.126, max(0.0056, body * 0.201))
            return Cue(body: body, silence: bins * 100, soft: run(after: bins, gain: gain, below: soft),
                       silentWindow: silentWindow)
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
        exclusion(from, to, shuffled: shuffled, profile: profile) == nil
    }

    static func exclusion(_ from: Track, _ to: Track, shuffled: Bool, profile: FadeProfile) -> InterfaceLabel? {
        if from.continuesAlbum(to, shuffled: shuffled) { return .fadeOrdered }
        if profile.songs[from.id] != nil || profile.songs[to.id] != nil { return .fadeOverride }
        if from.id == to.id { return .fadeUnsupported }
        let minimum = Double(max(400, profile.defaults.input, profile.defaults.output)) * 0.002
        let valid = [from, to].allSatisfy { track in
            // Some playlist rows omit duration. The two decoded durations
            // are independently validated before scheduling the transition.
            return track.durationSeconds.map { (minimum...3600).contains($0) } ?? true
        }
        return valid ? nil : .fadeUnsupported
    }

    // The 1.8 pulse fallback is for two full-level edges only. Detect rises
    // in playback order, then count 100 ms bins from the cut on each side.
    private struct Pulses {
        let offsets: [Int]
        let period: Double

        init?(_ edge: Edge, tail: Bool) {
            let bins = edge.levels
            var hits: [Int] = []
            for i in bins.indices.dropFirst() {
                let index = tail ? bins.count - 1 - i : i
                let value = bins[index], prior = bins[index + (tail ? 1 : -1)]
                if value >= 0.09, value - prior >= 0.035, value >= 1.45 * prior,
                   hits.last.map({ i - $0 >= 3 }) ?? true { hits.append(i) }
            }
            guard hits.count >= 5, let first = hits.first, let last = hits.last else { return nil }
            let interval = Double(last - first) / Double(hits.count - 1)
            guard (3...10).contains(interval),
                  zip(hits, hits.dropFirst()).allSatisfy({ abs(Double($0.1 - $0.0) - interval) <= 1 })
            else { return nil }
            offsets = tail ? hits.reversed().map { bins.count - $0 } : hits
            guard Double(offsets[0]) <= interval + 1 else { return nil }
            period = interval
        }
    }

    private static func rhythmicOverlap(_ tail: Edge, _ head: Edge, limit: Int) -> Int {
        guard limit >= 400, let a = Pulses(tail, tail: true), let b = Pulses(head, tail: false),
              abs(a.period - b.period) <= 0.06 * min(a.period, b.period) else { return 0 }
        // Never truncate to the cap or stretch audio. Shorten by a whole
        // pulse until every pair of hits lands in the same measured bin.
        for count in (2...4).reversed() {
            let bins = a.offsets[count - 1] + b.offsets[0]
            if bins >= 4, bins * 100 <= limit,
               (1..<count).allSatisfy({ a.offsets[count - 1 - $0] + b.offsets[$0] == bins }) {
                return bins * 100
            }
        }
        return 0
    }

    private let tail, head: Edge
    let tailSilence, headStart, overlap: Int
    let fadeIn, fadeOut: Int
    let rhythmic: Bool
    private(set) var downbeat = false
    let tailSoft, headSoft: Int
    let tailBody, headBody: Double
    let tailReference, headReference: Reference

    // Tail bins count backwards from the physical end, including any dead air.
    var startBeforeEnd: Int { tailSilence + overlap }

    init?(tail: Edge, head: Edge, maximum: Int,
          outgoing: Reference = Reference(), incoming: Reference = Reference()) {
        guard Self.choices.contains(maximum), maximum > 0, tail.valid, head.valid,
              [outgoing, incoming].allSatisfy({ $0.gain.isFinite && $0.gain > 0 }) else { return nil }
        let a = tail.cue(outgoing), b = head.cue(incoming)
        guard !a.silentWindow || !b.silentWindow else { return nil }
        let limit = min(maximum, Int(min(tail.duration, head.duration) * 500),
                        tail.levels.count * 100 - a.silence, head.levels.count * 100 - b.silence)
        self.tail = tail
        self.head = head
        tailSilence = a.silence
        headStart = b.silence
        tailSoft = a.soft
        headSoft = b.soft
        tailBody = a.body
        headBody = b.body
        tailReference = outgoing
        headReference = incoming

        if a.soft == 0, b.soft == 0, a.silence == 0, b.silence == 0 {
            let bar = BarAlignment.overlap(tail.pulse, head.pulse, cap: limit)
            downbeat = bar > 0
            let aligned = bar > 0 ? bar : Self.rhythmicOverlap(tail, head, limit: limit)
            guard aligned > 0 else { return nil }
            overlap = aligned
            fadeIn = aligned
            fadeOut = aligned
            rhythmic = true
            return
        }
        rhythmic = false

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

    private static func normalizedWaveforms(tail: Edge, head: Edge, tailGain: Double, headGain: Double,
                                            tailBody: Double, headBody: Double) -> ([Float], [Float]) {
        let tGain = tailGain.isFinite && tailGain > 0 ? tailGain : 1
        let hGain = headGain.isFinite && headGain > 0 ? headGain : 1
        var ceiling = max(tailBody, headBody, 0.02)
        for v in tail.levels where v.isFinite { ceiling = max(ceiling, v * tGain) }
        for v in head.levels where v.isFinite { ceiling = max(ceiling, v * hGain) }
        let tailBins = tail.levels.reversed().map { v -> Float in
            v.isFinite ? Float(min(1, max(0, (v * tGain) / ceiling))) : 0
        }
        let headBins = head.levels.map { v -> Float in
            v.isFinite ? Float(min(1, max(0, (v * hGain) / ceiling))) : 0
        }
        return (tailBins, headBins)
    }

    func makeSummary(from: Track, to: Track, limit: Int) -> SmartFadeSummary {
        let kind: SmartFadeKind
        let criteria: String
        let trimNote = (tailSilence > 0 || headStart > 0)
            ? " with \(tailSilence) ms tail and \(headStart) ms head silence trimmed"
            : ""
        if rhythmic {
            kind = .beatMatch
            criteria = downbeat ? "Aligned the first beat of each bar across at least four matching beats. Playback speed stays the same." :
                "No soft edges or silence detected (0 ms tail, 0 ms head), and rhythmic pulses aligned within the \(SmartFadeSummary.formatMs(limit)) cap for a \(overlap) ms beat-matched crossfade."
        } else if overlap <= 50 && (tailSilence + headStart) >= 200 {
            kind = .silenceTrim
            criteria = "Soft edges were under 400 ms (\(tailSoft) ms outro, \(headSoft) ms intro), while measured dead air totaled \(tailSilence + headStart) ms (\(tailSilence) ms tail + \(headStart) ms head ≥ 200 ms). Trimming silence with a \(overlap) ms micro-splice."
        } else {
            kind = .smoothOverlap
            if tailSoft > 0 && headSoft > 0 {
                criteria = "Measured \(tailSoft) ms soft outro and \(headSoft) ms soft intro (cap \(limit) ms) → \(overlap) ms overlap (fade-out \(fadeOut) ms, fade-in \(fadeIn) ms)\(trimNote)."
            } else if tailSoft > 0 {
                criteria = "Measured \(tailSoft) ms soft outro against a strong intro (cap \(limit) ms) → \(overlap) ms overlap (fade-out \(fadeOut) ms, fade-in \(fadeIn) ms)\(trimNote)."
            } else {
                criteria = "Measured \(headSoft) ms soft intro after a strong outro (cap \(limit) ms) → \(overlap) ms overlap (fade-out \(fadeOut) ms, fade-in \(fadeIn) ms)\(trimNote)."
            }
        }
        let (tailBins, headBins) = Self.normalizedWaveforms(
            tail: tail, head: head,
            tailGain: tailReference.gain, headGain: headReference.gain,
            tailBody: tailBody, headBody: headBody
        )
        return SmartFadeSummary(
            kind: kind,
            fromTitle: from.title,
            fromArtist: from.artistName,
            toTitle: to.title,
            toArtist: to.artistName,
            limitMs: limit,
            overlapMs: overlap,
            tailSilenceMs: tailSilence,
            headSilenceMs: headStart,
            tailSoftMs: tailSoft,
            headSoftMs: headSoft,
            fadeOutMs: fadeOut,
            fadeInMs: fadeIn,
            tailGainDb: tailReference.trackGainDB?.isFinite == true ? tailReference.trackGainDB : nil,
            headGainDb: headReference.trackGainDB?.isFinite == true ? headReference.trackGainDB : nil,
            tailBins: tailBins,
            headBins: headBins,
            binMs: 100,
            criteria: criteria
        )
    }

    static func noMatchSummary(from: Track, to: Track, limit: Int, tail: Edge, head: Edge,
                               outgoing: Reference, incoming: Reference, reason: String? = nil) -> SmartFadeSummary {
        let a = tail.cue(outgoing), b = head.cue(incoming)
        let (tailBins, headBins) = normalizedWaveforms(
            tail: tail, head: head,
            tailGain: outgoing.gain, headGain: incoming.gain,
            tailBody: a.body, headBody: b.body
        )
        let criteria: String
        if let reason {
            criteria = reason
        } else if a.silentWindow && b.silentWindow {
            criteria = "Both edges were silent across the \(analysisWindow(limit) / 1000)s analysis window, so Smart Fade keeps a clean gapless cut rather than trimming into uncertain silence."
        } else {
            criteria = "Measured \(a.soft) ms soft outro, \(b.soft) ms soft intro (need ≥ 400 ms), \(a.silence) ms tail silence, and \(b.silence) ms head silence (total \(a.silence + b.silence) ms, need ≥ 200 ms to splice) with no rhythmic beat match — playing a clean gapless cut."
        }
        return SmartFadeSummary(
            kind: .noMatch,
            fromTitle: from.title,
            fromArtist: from.artistName,
            toTitle: to.title,
            toArtist: to.artistName,
            limitMs: limit,
            tailSilenceMs: a.silence,
            headSilenceMs: b.silence,
            tailSoftMs: a.soft,
            headSoftMs: b.soft,
            tailGainDb: outgoing.trackGainDB?.isFinite == true ? outgoing.trackGainDB : nil,
            headGainDb: incoming.trackGainDB?.isFinite == true ? incoming.trackGainDB : nil,
            tailBins: tailBins,
            headBins: headBins,
            binMs: 100,
            criteria: criteria
        )
    }

    // A 15 ms tick could skip an entire 20 ms segue at double speed.
    func mixDelay(elapsed: Int, speed: Float) -> UInt64 {
        guard elapsed < fadeIn || overlap - elapsed <= fadeOut else { return 15 }
        let rate = speed.isFinite ? max(1, Double(speed)) : 1
        let ramp = elapsed < fadeIn ? fadeIn : fadeOut
        return UInt64(min(15, max(3, Double(ramp) / (4 * rate))))
    }

    func fits(_ defaults: TrackFades) -> Bool {
        let minimum = Double(max(400, defaults.input, defaults.output)) * 0.002
        return tail.duration >= minimum && head.duration >= minimum
    }

    // The current item can briefly lose its timebase during a refill.
    // Never extrapolate through the gap. Only a new, valid media reading
    // can authorize the handoff, subject to the original cue deadline.
    struct OutgoingClock {
        enum Reading: Equatable { case wait, stop, remaining(Double) }
        private var missingSince: TimeInterval?

        mutating func read(duration: Double, position: Double, mixing: Bool, now: TimeInterval) -> Reading {
            guard duration.isFinite, position.isFinite else {
                if mixing { return .stop }
                let start = missingSince ?? now
                missingSince = start
                return now - start < 0.24 ? .wait : .stop
            }
            missingSince = nil
            guard (0.8...3600).contains(duration), position >= 0, position < duration else { return .stop }
            return .remaining(duration - position)
        }
    }

    // A paused decoder can be ready without loading the samples at the
    // cue. Request data once per standby, before the cut or while waiting
    // for a verified silent tail. Only handoff() may authorize playback.
    struct Preroll {
        private(set) var requested = false

        mutating func startIfDue(untilCueMs: Int, speed: Float, rate: Float,
                                 ready: Bool, buffer: @autoclosure () -> CueBuffer) -> Bool {
            guard untilCueMs > 0, Double(untilCueMs) <= 5000 * Double(speed) else { return false }
            return request(speed: speed, rate: rate, ready: ready, buffer: buffer())
        }

        enum BufferedCue { case prime, wait, arm }

        // A late scan can leave a paused decoder waiting for a request
        // before it loads the intro. A request alone never makes it safe
        // to replace the queue. Require fresh coverage on a later tick.
        mutating func bufferedCue(untilCueMs: Int, speed: Float, buffer: CueBuffer) -> BufferedCue {
            if buffer == .primed { return .arm }
            return startIfDue(untilCueMs: untilCueMs, speed: speed, rate: 0, ready: true,
                              buffer: buffer) ? .prime : .wait
        }

        mutating func recover(_ plan: SmartFade, duration: Double, remaining: Double, manual: Int,
                              speed: Float, gain: Double, rate: Float, ready: Bool, buffer: CueBuffer) -> Bool {
            guard !requested, buffer.needsPreroll,
                  plan.canWaitForSilence(duration: duration, remaining: remaining, manual: manual,
                                         speed: speed, gain: gain) else { return false }
            return request(speed: speed, rate: rate, ready: ready, buffer: buffer)
        }

        private mutating func request(speed: Float, rate: Float, ready: Bool,
                                      buffer: @autoclosure () -> CueBuffer) -> Bool {
            guard !requested, ready, rate == 0, speed.isFinite, speed > 0, buffer().needsPreroll else { return false }
            requested = true
            return true
        }
    }

    // A successful AVPlayer seek can precede a readable item timebase.
    // Keep the original queue untouched and poll only the paused standby.
    // The caller checks the media deadline again before arming the mix.
    private static let introTolerance = 0.01

    @MainActor static func confirmIntro(_ cue: Double, read: () -> Double?) async -> Bool {
        for attempt in 0...12 {
            guard !Task.isCancelled, let position = read() else { return false }
            if abs(position - cue) <= introTolerance { return true }
            if attempt == 12 { break }
            do { try await Task.sleep(nanoseconds: 20_000_000) } catch { return false }
        }
        return false
    }

    // Immediate start can stall without a notification when no data is
    // available. Require the actual cue and a full second of playback in
    // the same buffered range. A range before an intro seek is not enough.
    func bufferedAtCue(start: Double, end: Double, speed: Float) -> Bool {
        buffered(start: start, end: end, cue: Double(headStart) / 1000, speed: speed)
    }

    private func buffered(start: Double, end: Double, cue: Double, speed: Float) -> Bool {
        guard start.isFinite, end.isFinite, speed.isFinite, speed > 0 else { return false }
        return start <= cue && end >= cue + Double(speed)
    }

    func canStart(elapsed: Int, speed: Float) -> Bool {
        // A 20 ms splice is easy to miss on a busy main thread. If we
        // are already in measured dead air there is no outro left to cut.
        elapsed >= 0 && elapsed <= Self.overshoot(speed: speed) && elapsed < startBeforeEnd
    }

    // Never restart a missed overlap. After a natural decay, wait another
    // bin for timeline uncertainty before switching directly at full level.
    // Leave a manual ramp and the last second of auto-advance alone.
    func canRecoverSplice(elapsed: Int, speed: Float, duration: Double, gain: Double, manual: Int = 0) -> Bool {
        guard overlap == 20 || (manual == 0 && elapsed >= overlap + 100),
              elapsed >= overlap, speed.isFinite, speed > 0,
              gain.isFinite, gain > 0, abs(duration - tail.duration) <= 0.1,
              Double(startBeforeEnd - elapsed) > 1000 * max(1, Double(speed)) else { return false }
        let floor = (2.0 / 32768) / max(1, gain)
        // Bins run backwards from EOF. Check all remaining audio plus
        // 100 ms of timeline tolerance. Codec ringing at the start of the
        // quiet section cannot be cut once it has already played.
        let remaining = startBeforeEnd - elapsed
        let bins = min(tailSilence / 100, (remaining + 200) / 100)
        return tail.peaks.prefix(bins).allSatisfy { $0 <= floor }
    }

    // A late analysis or seek can miss the normal pre-roll deadline. Leave
    // the ordinary player untouched until *after* the measured splice, and
    // allow the standby to wait only while a silent handoff is still possible.
    func canWaitForSilence(duration: Double, remaining: Double, manual: Int, speed: Float, gain: Double) -> Bool {
        guard manual == 0, (0...3601).contains(remaining), speed.isFinite, speed > 0 else { return false }
        // The first quiet bin may still contain codec ringing. As the
        // playhead advances the unplayed prefix can only shrink. Check if
        // even the last safe tick is quiet before keeping a decoder alive.
        // This is permission to wait only. Recheck the actual cue at commit.
        let reserve = 1000 * max(1, Double(speed))
        guard reserve < Double(tailSilence), Int(remaining * 1000) > Int(reserve) else { return false }
        let latest = startBeforeEnd - Int(reserve) - 1
        return canRecoverSplice(elapsed: latest, speed: speed, duration: duration, gain: gain)
    }

    // Missing range information is common for local assets. A decoder
    // explicitly reporting an empty buffer must never replace the queue.
    enum CueBuffer {
        case empty, unconfirmed, partial, primed

        // A paused player with just a short packet at the cue can stall
        // there indefinitely. Never infer starvation from absent ranges.
        var needsPreroll: Bool { self == .empty || self == .partial }
    }

    // A missing range list is normal for some local files. A nonempty list
    // entirely before or after the intro seek is evidence of a real gap.
    func cueBuffer<R: Sequence>(empty: Bool, ranges: R, speed: Float, position: Double) -> CueBuffer
        where R.Element == (start: Double, end: Double) {
        guard !empty else { return .empty }
        let target = Double(headStart) / 1000
        // The first playable sample can also be just past zero without a
        // seek. Check the paused clock itself, never round across a gap.
        // Only a fresh, untrimmed item can use zero before its clock exists.
        let cue = headStart == 0 && position.isNaN ? 0 : position
        guard cue.isFinite, cue >= 0, abs(cue - target) <= Self.introTolerance else { return .empty }
        var reported = false, containsCue = false
        for range in ranges {
            reported = true
            guard range.start.isFinite, range.end.isFinite, range.start <= cue, range.end > cue else { continue }
            if buffered(start: range.start, end: range.end, cue: cue, speed: speed) { return .primed }
            containsCue = true
        }
        if !reported { return .unconfirmed }
        return containsCue ? .partial : .empty
    }

    enum Handoff { case start, wait, skip }

    // Metadata or a change in audio processing can briefly rebuild a mix
    // after arming. Keep the original queue playing through that tick.
    // A delayed start still needs a buffered cue and measured silence.
    func handoff(duration: Double, remaining: Double, elapsed: Int, speed: Float,
                 gain: Double, manual: Int, armed: Bool, ready: Bool, buffer: CueBuffer) -> Handoff {
        guard abs(duration - tail.duration) <= 0.1 else { return .skip }
        if ready && buffer != .empty {
            if armed && canStart(elapsed: elapsed, speed: speed) { return .start }
            if buffer == .primed && canRecoverSplice(elapsed: elapsed, speed: speed, duration: duration,
                                             gain: gain, manual: manual) { return .start }
        }
        // The first tick can coincide with a short refill or mix refresh.
        // Retry inside the existing cue tolerance even for a subsecond gap.
        // Once it expires only verified silence can permit a late switch.
        if armed, manual == 0, speed.isFinite, speed > 0, remaining > 0,
           canStart(elapsed: elapsed, speed: speed), elapsed < Self.overshoot(speed: speed) {
            return .wait
        }
        return canWaitForSilence(duration: duration, remaining: remaining, manual: manual,
                                 speed: speed, gain: gain) ? .wait : .skip
    }

    func inTime(duration: Double, remaining: Double, manual: Int) -> Bool {
        abs(duration - tail.duration) <= 0.1 && remaining * 1000 > Double(max(manual, startBeforeEnd) + 1000)
    }

    // A seek or slow scan may leave less than the usual second of lead.
    // If no manual ramps need replacing, a fully buffered deck can still
    // make the original cue. Keep a quarter second of real setup time and
    // a full second of quiet tail before the queue could advance on its own.
    // This never authorizes a late cut into low-level music.
    func canPrepareBufferedCue(duration: Double, remaining: Double, speed: Float, defaults: TrackFades) -> Bool {
        guard !defaults.enabled, speed.isFinite, speed > 0, remaining.isFinite,
              remaining <= duration, abs(duration - tail.duration) <= 0.1,
              Double(tailSilence) > 1000 * max(1, Double(speed)) else { return false }
        return remaining * 1000 - Double(startBeforeEnd) >= 250 * Double(speed)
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
