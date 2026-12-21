import Foundation
#if canImport(CryptoKit)
import CryptoKit
#endif

/// Perceptual RMS-to-bar shaping so modern loud masters retain clear verse/chorus peaks and valleys.
public enum WaveformEnvelope {
    public static let bins = 112
    private static let silenceRms: Float = 0.002
    private static let provisionalRef: Float = 0.35
    private static let gamma: Double = 1.35

    public static func shapeProvisional(_ rms: Float) -> Float {
        guard rms.isFinite, rms >= silenceRms else { return 0 }
        let norm = min(1, max(0, Double(rms / provisionalRef)))
        return Float(pow(norm, gamma))
    }

    public static func shape(_ rawRms: [Float]) -> [Float] {
        guard !rawRms.isEmpty else { return [] }
        var active = [Float]()
        active.reserveCapacity(rawRms.count)
        for v in rawRms where v.isFinite && v >= silenceRms {
            active.append(v)
        }
        guard !active.isEmpty else { return [Float](repeating: 0, count: rawRms.count) }
        active.sort()
        let hi = percentile(active, 0.95)
        guard hi >= 1e-4 else { return [Float](repeating: 0, count: rawRms.count) }
        let p5 = percentile(active, 0.05)
        let lo = min(p5 * 0.85, hi * 0.60)
        let span = max(hi - lo, 1e-5)
        let expanded: [Float] = rawRms.map { v in
            guard v.isFinite, v >= silenceRms else { return 0 }
            let u = min(1, max(0, Double((v - lo) / span)))
            return Float(pow(u, gamma))
        }
        guard expanded.count >= 3 else { return expanded }
        return (0..<expanded.count).map { i in
            let cur = expanded[i]
            guard cur > 0, i > 0, i < expanded.count - 1 else { return cur }
            let blended = 0.15 * expanded[i - 1] + 0.70 * cur + 0.15 * expanded[i + 1]
            return min(1, max(0, blended))
        }
    }

    private static func percentile(_ sorted: [Float], _ q: Double) -> Float {
        if sorted.count == 1 { return sorted[0] }
        let pos = min(1, max(0, q)) * Double(sorted.count - 1)
        let low = Int(pos)
        let high = min(sorted.count - 1, low + 1)
        let frac = Float(pos - Double(low))
        return sorted[low] + (sorted[high] - sorted[low]) * frac
    }
}

/// Persistent on-disk LRU cache (112 bytes per track) so streamed waveforms load instantly on repeat plays.
final class WaveformDiskCache: @unchecked Sendable {
    private let directory: URL
    private let scopeKey: String
    private let maxEntries: Int
    private let lock = NSLock()
    private static let io = DispatchQueue(label: "app.otohari.waveform-cache", qos: .utility)

    // Serialize across short-lived cache handles. Never enumerate and evict
    // thousands of files while the main actor waits to display a finished rail.
    func lookup(_ id: String) async -> [Float]? {
        await withCheckedContinuation { continuation in
            Self.io.async { continuation.resume(returning: self.get(id)) }
        }
    }

    func store(_ id: String, peaks: [Float]) {
        Self.io.async { self.put(id, peaks: peaks) }
    }


    init(directory: URL? = nil, scopeKey: String, maxEntries: Int = 2048) {
        self.directory = directory ?? Self.defaultDirectory()
        self.scopeKey = scopeKey
        self.maxEntries = maxEntries
    }

    static func defaultDirectory() -> URL {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        return base.appendingPathComponent("waveforms-v2", isDirectory: true)
    }

    private func fileURL(for trackID: String) -> URL {
        let input = Data((scopeKey + "|" + trackID).utf8)
        let name: String
        #if canImport(CryptoKit)
        name = SHA256.hash(data: input).prefix(16).map { String(format: "%02x", $0) }.joined()
        #else
        var hash: UInt64 = 14695981039346656037
        for byte in input {
            hash ^= UInt64(byte)
            hash &*= 1099511628211
        }
        name = String(format: "%016llx", hash)
        #endif
        return directory.appendingPathComponent(name + ".w2", isDirectory: false)
    }

    func get(_ trackID: String) -> [Float]? {
        lock.lock(); defer { lock.unlock() }
        let url = fileURL(for: trackID)
        guard let data = try? Data(contentsOf: url), data.count == WaveformEnvelope.bins else { return nil }
        try? FileManager.default.setAttributes([.modificationDate: Date()], ofItemAtPath: url.path)
        return data.map { Float($0) / 255 }
    }

    func put(_ trackID: String, peaks: [Float]) {
        guard maxEntries > 0, peaks.count == WaveformEnvelope.bins,
              peaks.allSatisfy({ $0.isFinite && (0...1).contains($0) }) else { return }
        lock.lock(); defer { lock.unlock() }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = fileURL(for: trackID)
        let data = Data(peaks.map { UInt8(min(255, max(0, ($0 * 255).rounded()))) })
        do { try data.write(to: url, options: .atomic) } catch { return }
        trimIfNeededLocked(keeping: url.lastPathComponent)
    }

    private func trimIfNeededLocked(keeping current: String) {
        // Don't fetch metadata for the entire library on every write. At capacity
        // remove a small batch so the next playback lookups won't queue behind a sort.
        let fm = FileManager.default
        guard let names = try? fm.contentsOfDirectory(atPath: directory.path) else { return }
        let entries = names.filter { $0.hasSuffix(".w2") && !$0.hasPrefix(".") }
        guard entries.count > maxEntries else { return }
        let target = maxEntries - maxEntries / 32
        let root = directory.path
        let oldest = entries.compactMap { name -> (String, Date)? in
            guard name != current else { return nil }
            let path = root + "/" + name
            guard let info = try? fm.attributesOfItem(atPath: path),
                  info[.type] as? FileAttributeType == .typeRegular else { return nil }
            return (path, info[.modificationDate] as? Date ?? .distantPast)
        }.sorted { $0.1 < $1.1 }
        for (path, _) in oldest.prefix(entries.count - target) {
            try? fm.removeItem(atPath: path)
        }
    }
}

/// Measure RMS energy across all channels in each time bin with fast per-bin boundary stepping.
struct TrackPeaks {
    private let duration: Double
    private var sumSq = [Double](repeating: 0, count: WaveformEnvelope.bins)
    private var counts = [Int](repeating: 0, count: WaveformEnvelope.bins)
    private var published = 0
    private var sampled = false
    private let report: ((_ prefix: [Float]) -> Void)?

    init?(duration: Double, report: ((_ prefix: [Float]) -> Void)? = nil) {
        guard duration.isFinite, duration > 0, duration <= 3600 else { return nil }
        self.duration = duration
        self.report = report
    }

    private func binRms(_ bin: Int) -> Float {
        let count = counts[bin]
        guard count > 0 else { return 0 }
        return min(1, max(0, Float(sqrt(sumSq[bin] / Double(count)))))
    }

    mutating func add(_ pcm: UnsafeBufferPointer<Int16>, rate: Double, channels: Int, offset: Double) -> Bool {
        guard offset.isFinite, abs(offset) <= 3601, (8000...192000).contains(rate),
              (1...8).contains(channels), pcm.count.isMultiple(of: channels), pcm.count <= 2097152 else { return false }
        let frames = pcm.count / channels
        // Work in frames. Timestamps exactly on an edge can round just below
        // it (e.g. 61/112*112). A millionth of a frame covers Double roundoff
        // at the one-hour limit. Use the same origin for both directions.
        let length = duration * rate
        let framesPerBin = length / Double(WaveformEnvelope.bins)
        let origin = offset * rate + min(1e-6, framesPerBin * 1e-8)
        func frameAt(_ bin: Int) -> Int {
            let raw = ceil(Double(bin) * framesPerBin - origin)
            if raw <= 0 { return 0 }
            if raw >= Double(frames) { return frames }
            return Int(raw)
        }
        var frame = frameAt(0)
        while frame < frames {
            let at = max(0, origin + Double(frame))
            if at >= length { break }
            let bin = min(WaveformEnvelope.bins - 1, Int(at / framesPerBin))
            if let report, bin >= published + 4 || (published == 0 && bin > 0) {
                published = bin
                report((0..<bin).map { WaveformEnvelope.shapeProvisional(binRms($0)) })
            }
            let end = max(frame + 1, frameAt(bin + 1))
            let startSample = frame * channels
            let endSample = end * channels
            // At most 2^21 Int16 samples, each square <= 2^30 < Int32.max.
            // Square 8 lanes at a time in SIMD8<Int32> and widen to SIMD4<Int64>
            // so ARM64 compiles straight to NEON with bit-exact integer energy.
            var energy: Int64 = 0
            var idx = startSample
            let vectorEnd = endSample - ((endSample - startSample) & 7)
            if idx < vectorEnd {
                var accLo = SIMD4<Int64>.zero
                var accHi = SIMD4<Int64>.zero
                while idx < vectorEnd {
                    let v = SIMD8<Int32>(
                        Int32(pcm[idx]), Int32(pcm[idx + 1]), Int32(pcm[idx + 2]), Int32(pcm[idx + 3]),
                        Int32(pcm[idx + 4]), Int32(pcm[idx + 5]), Int32(pcm[idx + 6]), Int32(pcm[idx + 7])
                    )
                    let sq = v &* v
                    accLo &+= SIMD4<Int64>(Int64(sq[0]), Int64(sq[1]), Int64(sq[2]), Int64(sq[3]))
                    accHi &+= SIMD4<Int64>(Int64(sq[4]), Int64(sq[5]), Int64(sq[6]), Int64(sq[7]))
                    idx += 8
                }
                let summed = accLo &+ accHi
                energy &+= summed[0] &+ summed[1] &+ summed[2] &+ summed[3]
            }
            while idx < endSample {
                let sample = Int32(pcm[idx])
                energy &+= Int64(sample &* sample)
                idx += 1
            }
            sumSq[bin] += Double(energy) / (32768.0 * 32768.0)
            counts[bin] += endSample - startSample
            sampled = true
            frame = end
        }
        return true
    }

    mutating func add(_ pcm: [Int16], rate: Double, channels: Int, offset: Double) -> Bool {
        pcm.withUnsafeBufferPointer { add($0, rate: rate, channels: channels, offset: offset) }
    }

    func rawRms() -> [Float] {
        (0..<WaveformEnvelope.bins).map { binRms($0) }
    }

    func finish() -> [Float] {
        sampled ? WaveformEnvelope.shape(rawRms()) : []
    }
}
