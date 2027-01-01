import Foundation
import OtoHariCore

/// One background analysis per complete local decode. No output tap or network reader.
final class LocalLoudness {
    /// OfflineLibrary installs each completed file once under a fresh UUID. A replacement
    /// never inherits its old revision. Converted tracks and temporary files are ineligible.
    static func revision(of url: URL) -> String? {
        let folder = url.deletingLastPathComponent().lastPathComponent
        guard url.isFileURL, ["audio.flac", "audio.wav", "audio.aiff", "audio.caf"].contains(url.lastPathComponent),
              folder.hasPrefix("song-"), let id = UUID(uuidString: String(folder.dropFirst(5))) else { return nil }
        return id.uuidString
    }

    /// Time range and timestamps must be expressed in source frames. Reject a
    /// single ambiguous packet without invalidating the ordinary waveform.
    final class Recording {
        private let rate: Int32
        private let expected: Int
        private var meter: LocalLoudness?

        init?(duration: Int64, timescale: Int32, rate: Double, channels: Int) {
            guard rate == Double(timescale), duration > 0, duration <= Int64(timescale) * 7200,
                  let meter = LocalLoudness(rate: Int(timescale), channels: channels) else { return nil }
            self.rate = timescale
            self.expected = Int(duration)
            self.meter = meter
        }

        func reject() { meter = nil }

        func add(_ pcm: UnsafeBufferPointer<Int16>, rate: Double, channels: Int,
                 timestamp: Int64, timescale: Int32, frames: Int) {
            guard let meter, self.rate == timescale, timestamp >= 0, timestamp < expected,
                  channels > 0, frames == pcm.count / channels, frames <= expected - Int(timestamp),
                  meter.append(pcm, rate: rate, channels: channels, firstFrame: Int(timestamp))
            else { reject(); return }
        }

        func finish(complete: Bool) -> Measurement? {
            meter?.finish(complete: complete, expectedFrames: expected)
        }
    }
    private let rate: Int
    private let channels: Int
    private var shelf: [Filter]
    private var highpass: [Filter]
    private var steps = [Double](repeating: 0, count: 4)
    private var blocks: [Double] = []
    private var step = 0, inStep = 0, frames = 0
    private var rejected = false
    private var peak = 0.0

    /// K-weighting at the native source rate. Each channel keeps its own filter history.
    private struct Filter {
        let b0, b1, b2, a1, a2: Double
        private var z1 = 0.0, z2 = 0.0

        init(rate: Int, shelf: Bool) {
            let k = tan(.pi * (shelf ? 1681.974450955533 : 38.13547087602444) / Double(rate))
            let q = shelf ? 0.7071752369554196 : 0.5003270373238773
            let d = 1 + k / q + k * k
            let h = pow(10.0, 3.999843853973347 / 20)
            let b = pow(h, 0.4996667741545416)
            b0 = shelf ? (h + b * k / q + k * k) / d : 1
            b1 = shelf ? 2 * (k * k - h) / d : -2
            b2 = shelf ? (h - b * k / q + k * k) / d : 1
            a1 = 2 * (k * k - 1) / d
            a2 = (1 - k / q + k * k) / d
        }

        mutating func next(_ x: Double) -> Double {
            let y = b0 * x + z1
            z1 = b1 * x - a1 * y + z2
            z2 = b2 * x - a2 * y
            return y
        }
    }

    init?(rate: Int, channels: Int) {
        guard (32_000...192_000).contains(rate), rate % 10 == 0, (1...2).contains(channels) else { return nil }
        self.rate = rate
        self.channels = channels
        shelf = Array(repeating: Filter(rate: rate, shelf: true), count: channels)
        highpass = Array(repeating: Filter(rate: rate, shelf: false), count: channels)
    }

    /// Accept EdgeReader's interleaved original PCM, never rescaled waveform bins.
    func append(_ pcm: UnsafeBufferPointer<Int16>, rate: Double, channels: Int, firstFrame: Int) -> Bool {
        guard !rejected, rate == Double(self.rate), channels == self.channels,
              firstFrame == frames, pcm.count % channels == 0,
              pcm.count / channels <= 7200 * self.rate - frames else {
            rejected = true
            return false
        }
        for i in stride(from: 0, to: pcm.count, by: channels) {
            for c in 0..<channels {
                let x = Double(pcm[i + c]) / 32768
                peak = max(peak, abs(x))
                let y = highpass[c].next(shelf[c].next(x))
                steps[step % 4] += y * y
            }
            frames += 1
            inStep += 1
            if inStep == self.rate / 10 {
                step += 1
                if step >= 4 {
                    blocks.append((steps[0] + steps[1] + steps[2] + steps[3]) / (4 * Double(inStep)))
                }
                steps[step % 4] = 0
                inStep = 0
            }
        }
        return true
    }

    private func meanAbove(_ gate: Double) -> Double {
        var total = 0.0, count = 0
        for energy in blocks where energy > gate {
            total += energy
            count += 1
        }
        return count > 0 ? total / Double(count) : 0
    }

    struct Measurement: Equatable, Sendable {
        let lufs, samplePeak: Double

        fileprivate init(lufs: Double, samplePeak: Double) {
            self.lufs = lufs
            self.samplePeak = samplePeak
        }

        /// Nil retains the existing gain and preamp path. The sample-peak ceiling
        /// is compulsory for inferred gain, including when preamp is positive.
        func scale(enabled: Bool, mode: ReplayGain, tags: Loudness, preampDB: Double) -> Double? {
            guard enabled, mode == .track, tags.trackGain == nil, tags.albumGain == nil,
                  preampDB.isFinite, abs(preampDB) <= 12 else { return nil }
            let bound = max(samplePeak, tags.trackPeak ?? 0, tags.albumPeak ?? 0)
            let db = max(-24, min(6, -18 - lufs + preampDB))
            return min(pow(10.0, db / 20), pow(10.0, -1.0 / 20) / bound)
        }
    }

    /// Resolve after merging server, library and embedded tags. Never multiply two preamps.
    static func factor(enabled: Bool, settings: SoundSettings, tags: Loudness, local: Measurement?) -> Double {
        local?.scale(enabled: enabled, mode: settings.gain, tags: tags, preampDB: settings.replayGainPreampDB)
            ?? settings.gainFactor(for: tags)
    }

    func finish(complete: Bool, expectedFrames: Int) -> Measurement? {
        guard !rejected, complete, frames == expectedFrames, peak > 0 else { return nil }
        let absolute = pow(10.0, (-70.0 + 0.691) / 10)
        let relative = meanAbove(absolute) / 10
        let gated = meanAbove(max(absolute, relative))
        guard gated.isFinite, gated > 0 else { return nil }
        return Measurement(lufs: -0.691 + 10 * log10(gated), samplePeak: peak)
    }

    /// Owned by a player session. A stale decoder cannot repopulate it after logout.
    @MainActor final class Cache {
        struct Capture {
            let file: URL
            let cache: Cache
            let ticket: Ticket

            @MainActor func finish(_ result: Measurement?) {
                cache.put(ticket: ticket, result: result)
            }
        }
        private struct Key: Hashable { let track, version: String }
        private var values: [Key: Measurement] = [:]
        private var order: [Key] = []
        private var generation = UUID()
        enum Source { case originalDownload, completeOriginalSpool, other }
        struct Ticket: Sendable {
            fileprivate let generation: UUID
            fileprivate let track, version: String
        }

        func capture(_ file: URL, track: String, tags: Loudness, enabled: Bool, mode: ReplayGain) -> Capture? {
            guard enabled, let version = LocalLoudness.revision(of: file),
                  let ticket = begin(enabled: enabled, mode: mode, tags: tags, source: .originalDownload,
                                     track: track, version: version) else { return nil }
            return Capture(file: file, cache: self, ticket: ticket)
        }

        // Hand a value token to an existing decoder. The mutable analyzer stays on the worker.
        func begin(enabled: Bool, mode: ReplayGain, tags: Loudness, source: Source,
                   track: String, version: String) -> Ticket? {
            guard enabled, mode == .track, tags.trackGain == nil, tags.albumGain == nil,
                  source == .originalDownload || source == .completeOriginalSpool,
                  !track.isEmpty, !version.isEmpty, get(track: track, version: version) == nil else { return nil }
            return Ticket(generation: generation, track: track, version: version)
        }

        func clear() {
            generation = UUID()
            values.removeAll()
            order.removeAll()
        }

        func get(track: String, version: String) -> Measurement? {
            let key = Key(track: track, version: version)
            guard let value = values[key] else { return nil }
            order.removeAll { $0 == key }
            order.append(key)
            return value
        }

        func put(ticket: Ticket?, result: Measurement?) {
            guard let ticket, ticket.generation == generation, let result else { return }
            let key = Key(track: ticket.track, version: ticket.version)
            values[key] = result
            order.removeAll { $0 == key }
            order.append(key)
            if order.count > 128 { values[order.removeFirst()] = nil }
        }
    }
}
