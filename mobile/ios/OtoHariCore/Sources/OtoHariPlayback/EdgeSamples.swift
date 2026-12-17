import Foundation

/// Decoder timestamps are relative to the requested excerpt. Missing or repeated
/// buffers must not be interpreted as a quiet edge.
struct EdgeSamples {
    private var sums, peaks: [Double]
    private var counts: [Int]
    private var hz = 0.0
    private var width = 0

    init(bins: Int) {
        sums = Array(repeating: 0, count: bins)
        peaks = sums
        counts = Array(repeating: 0, count: bins)
    }

    mutating func add(_ pcm: [Int16], rate: Double, channels: Int, offset: Double) -> Bool {
        guard offset.isFinite, (8000...192000).contains(rate), (1...8).contains(channels),
              pcm.count.isMultiple(of: channels), hz == 0 || (hz == rate && width == channels) else { return false }
        hz = rate
        width = channels
        for frame in 0..<(pcm.count / channels) {
            let relative = (offset + Double(frame) / rate) * 10
            guard relative >= 0, relative < Double(counts.count) else { continue }
            let bin = Int(relative)
            for channel in 0..<channels {
                let value = Double(pcm[frame * channels + channel]) / 32768
                sums[bin] += value * value
                peaks[bin] = max(peaks[bin], abs(value))
            }
            counts[bin] += channels
        }
        return true
    }

    func finish(tail: Bool, duration: Double) -> SmartFade.Edge? {
        let expected = hz * Double(width) / 10
        guard expected > 0, counts.allSatisfy({ abs(Double($0) - expected) <= expected * 0.1 }) else { return nil }
        let levels = zip(sums, counts).map { sqrt($0.0 / Double($0.1)) }
        return SmartFade.Edge(levels: tail ? Array(levels.reversed()) : levels,
                              peaks: tail ? Array(peaks.reversed()) : peaks, duration: duration)
    }
}
