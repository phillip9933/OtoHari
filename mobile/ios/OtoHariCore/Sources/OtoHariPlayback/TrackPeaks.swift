/// Measure the largest absolute PCM sample across all channels in each time bin.
struct TrackPeaks {
    private let duration: Double
    private var values = [Float](repeating: 0, count: 112)
    private var sampled = false

    init?(duration: Double) {
        guard duration.isFinite, duration > 0, duration <= 3600 else { return nil }
        self.duration = duration
    }

    mutating func add(_ pcm: [Int16], rate: Double, channels: Int, offset: Double) -> Bool {
        guard offset.isFinite, abs(offset) <= 3601, (8000...192000).contains(rate),
              (1...8).contains(channels), pcm.count.isMultiple(of: channels), pcm.count <= 2097152 else { return false }
        for frame in 0..<(pcm.count / channels) {
            let time = offset + Double(frame) / rate
            if time < 0 { continue }
            if time >= duration { break }
            let index = min(values.count - 1, Int(time / duration * Double(values.count)))
            for channel in 0..<channels {
                let magnitude = abs(Float(pcm[frame * channels + channel])) / 32768
                values[index] = max(values[index], magnitude)
            }
            sampled = true
        }
        return true
    }

    func finish() -> [Float] { sampled ? values : [] }
}
