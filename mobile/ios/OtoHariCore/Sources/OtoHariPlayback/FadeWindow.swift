import OtoHariCore

/// Use one common scale so the two ramps meet at unity even on very short tracks.
/// Unknown duration allows an intro, but never guesses when to mute the tail.
struct FadeWindow: Equatable {
    let introEnd, tailStart, end: Int64

    init(_ requested: TrackFades, duration: Double, keepIntro: Bool = false, keepTail: Bool = false) {
        let pair = TrackFades(keepIntro ? 0 : requested.input, keepTail ? 0 : requested.output)
        let total = Int64(pair.input + pair.output) * 1000
        let length = duration.isFinite && duration > 0 && duration <= 604800 ? Int64((duration * 1e6).rounded()) : 0
        let input = Int64(pair.input) * 1000
        end = length
        if length > 0 && total > length {
            introEnd = (input * length + total / 2) / total
            tailStart = introEnd
        } else {
            introEnd = input
            tailStart = max(0, length - Int64(pair.output) * 1000)
        }
    }

    /// AVAudioMix only accepts linear segments. Approximate a smoothstep
    /// with bounded work per preparation and exact endpoints on short songs.
    func ramps(_ emit: (Int64, Int64, Float, Float) -> Void) {
        func ramp(_ start: Int64, _ stop: Int64, rising: Bool) {
            let length = stop - start
            guard length > 0 else { return }
            let count = min(32, length)
            var previous = start
            var level: Float = rising ? 0 : 1
            for step in 1...count {
                let time = start + step * length / count
                let u = Float(time - start) / Float(length)
                let s = u * u * (3 - 2 * u)
                let next = rising ? s : 1 - s
                emit(previous, time, level, next)
                previous = time
                level = next
            }
        }
        ramp(0, introEnd, rising: true)
        ramp(tailStart, end, rising: false)
    }

    // Duration corrections do not change the mix when there is no outro.
    func sameRamps(as other: FadeWindow) -> Bool {
        introEnd == other.introEnd && ((tailStart == end && other.tailStart == other.end) ||
            (tailStart == other.tailStart && end == other.end))
    }

    var enabled: Bool { introEnd > 0 || tailStart < end }
}
