import Foundation

/// Decoder timestamps are relative to the requested excerpt. Missing or repeated
/// buffers must not be interpreted as a quiet edge.
struct EdgeSamples {
    private var sums, peaks: [Double]
    private var counts, tickCount: [Int]
    private var ticks: [Double]
    private var hz = 0.0
    private var width = 0
    private var previousOffset: Double?
    private var repeatedBuffer = false

    init(bins: Int) {
        sums = Array(repeating: 0, count: bins)
        peaks = sums
        counts = Array(repeating: 0, count: bins)
        ticks = Array(repeating: 0, count: bins * 10)
        tickCount = Array(repeating: 0, count: bins * 10)
    }

    mutating func add(_ pcm: [Int16], rate: Double, channels: Int, offset: Double) -> Bool {
        pcm.withUnsafeBufferPointer { add($0, rate: rate, channels: channels, offset: offset) }
    }

    mutating func add(_ pcm: UnsafeBufferPointer<Int16>, rate: Double, channels: Int, offset: Double) -> Bool {
        guard offset.isFinite, (8000...192000).contains(rate), (1...8).contains(channels),
              pcm.count.isMultiple(of: channels), hz == 0 || (hz == rate && width == channels) else { return false }
        hz = rate
        width = channels
        let frames = pcm.count / channels
        // A repeated 20 ms packet still fits inside the per-bin tolerance.
        if frames > 0, offset < Double(counts.count) / 10, offset + Double(frames) / rate > 0 {
            if let previousOffset, offset <= previousOffset { repeatedBuffer = true }
            previousOffset = offset
        }
        // Keep the original 100 ms cut points even when a decoder timestamp
        // lies within a rounding error of the boundary.
        func position(_ frame: Int) -> Double { (offset + Double(frame) / rate) * 10 * 10 }
        var frame = 0
        while frame < frames {
            let relative = position(frame)
            guard relative < Double(ticks.count) else { break }
            let tick = relative < 0 ? -1 : Int(relative)
            let bin = tick < 0 ? -1 : tick / 10
            // Locate the first frame of the next 10 ms bin with the same
            // timestamp calculation as the decoder, including negative pre-roll.
            let boundary = Double(tick + 1)
            var end = frames
            if position(frames - 1) >= boundary {
                var low = frame + 1
                while low < end {
                    let mid = low + (end - low) / 2
                    if position(mid) < boundary { low = mid + 1 } else { end = mid }
                }
            }
            if bin >= 0 {
                // At 192 kHz and eight channels even a full bin of Int16.min
                // needs only 48 bits. Normalize once per run of samples.
                var energy: Int64 = 0
                var peak: Int32 = 0
                for index in (frame * channels)..<(end * channels) {
                    let sample = Int32(pcm[index])
                    energy &+= Int64(sample &* sample)
                    peak = max(peak, abs(sample))
                }
                let normalized = Double(energy) / (32768.0 * 32768.0)
                sums[bin] += normalized
                ticks[tick] += normalized
                tickCount[tick] += (end - frame) * channels
                peaks[bin] = max(peaks[bin], Double(peak) / 32768.0)
                counts[bin] += (end - frame) * channels
            }
            frame = end
        }
        return true
    }

    func finish(tail: Bool, duration: Double) -> SmartFade.Edge? {
        let expected = hz * Double(width) / 10
        guard expected > 0, !repeatedBuffer else { return nil }
        // Real-world MP3/AAC/Opus/FLAC containers often report a header duration
        // 20-180 ms longer than the final decoded PCM sample (frame padding / priming).
        // On full analysis windows (>= 1 s), allow up to 2 outermost physical-EOF bins
        // on the tail (and 1 priming bin on the head) to be partial/empty while still
        // rejecting interior gaps or duplicate buffers.
        let tailSlack = (tail && counts.count >= 10) ? 2 : 0
        let headSlack = (!tail && counts.count >= 10) ? 1 : 0
        var levels = [Double]()
        levels.reserveCapacity(counts.count)
        for index in counts.indices {
            let count = Double(counts[index])
            guard count <= expected * 1.25 else { return nil }
            if count < expected * 0.75 {
                let atOuterBoundary = (tail && index >= counts.count - tailSlack) || (!tail && index < headSlack)
                // A short penultimate bin followed by PCM is a gap, not EOF padding.
                guard atOuterBoundary, !tail || index == counts.count - 1 || counts.last == 0 else { return nil }
                levels.append(count > 0 ? sqrt(sums[index] / expected) : 0)
            } else {
                levels.append(sqrt(sums[index] / count))
            }
        }
        let pulse = ticks.indices.map { sqrt(ticks[$0] / Double(max(1, tickCount[$0]))) }
        return SmartFade.Edge(levels: tail ? Array(levels.reversed()) : levels,
                              peaks: tail ? Array(peaks.reversed()) : peaks, duration: duration, pulse: pulse)
    }
}
