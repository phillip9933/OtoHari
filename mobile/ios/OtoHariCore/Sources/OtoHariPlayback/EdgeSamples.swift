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
        pcm.withUnsafeBufferPointer { add($0, rate: rate, channels: channels, offset: offset) }
    }

    mutating func add(_ pcm: UnsafeBufferPointer<Int16>, rate: Double, channels: Int, offset: Double) -> Bool {
        guard offset.isFinite, (8000...192000).contains(rate), (1...8).contains(channels),
              pcm.count.isMultiple(of: channels), hz == 0 || (hz == rate && width == channels) else { return false }
        hz = rate
        width = channels
        let frames = pcm.count / channels
        func position(_ frame: Int) -> Double { (offset + Double(frame) / rate) * 10 }
        var frame = 0
        while frame < frames {
            let relative = position(frame)
            guard relative < Double(counts.count) else { break }
            let bin = relative < 0 ? -1 : Int(relative)
            // Locate the first frame of the next 100 ms bin with the same
            // timestamp calculation as the decoder, including negative pre-roll.
            let boundary = Double(bin + 1)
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
                sums[bin] += Double(energy) / (32768.0 * 32768.0)
                peaks[bin] = max(peaks[bin], Double(peak) / 32768.0)
                counts[bin] += (end - frame) * channels
            }
            frame = end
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
