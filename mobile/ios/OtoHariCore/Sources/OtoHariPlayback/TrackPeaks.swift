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
        guard peaks.count == WaveformEnvelope.bins,
              peaks.allSatisfy({ $0.isFinite && (0...1).contains($0) }) else { return }
        lock.lock(); defer { lock.unlock() }
        try? FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let url = fileURL(for: trackID)
        let data = Data(peaks.map { UInt8(min(255, max(0, ($0 * 255).rounded()))) })
        try? data.write(to: url, options: .atomic)
        trimIfNeededLocked()
    }

    private func trimIfNeededLocked() {
        guard let items = try? FileManager.default.contentsOfDirectory(
            at: directory,
            includingPropertiesForKeys: [.contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else { return }
        let entries = items.filter { $0.pathExtension == "w2" }
        guard entries.count > maxEntries else { return }
        let sorted = entries.sorted { a, b in
            let da = (try? a.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            let db = (try? b.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast
            return da < db
        }
        for url in sorted.prefix(entries.count - maxEntries) {
            try? FileManager.default.removeItem(at: url)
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
        func frameAt(_ seconds: Double) -> Int {
            let raw = ceil((seconds - offset) * rate)
            if raw <= 0 { return 0 }
            if raw >= Double(frames) { return frames }
            return Int(raw)
        }
        var frame = frameAt(0)
        while frame < frames {
            let at = offset + Double(frame) / rate
            if at >= duration { break }
            let bin = min(WaveformEnvelope.bins - 1, Int(at / duration * Double(WaveformEnvelope.bins)))
            if let report, bin >= published + 4 || (published == 0 && bin > 0) {
                published = bin
                report((0..<bin).map { WaveformEnvelope.shapeProvisional(binRms($0)) })
            }
            let nextBoundary = Double(bin + 1) * duration / Double(WaveformEnvelope.bins)
            let end = max(frame + 1, frameAt(nextBoundary))
            let startSample = frame * channels
            let endSample = end * channels
            var acc = 0.0
            for idx in startSample..<endSample {
                let s = Double(pcm[idx]) / 32768.0
                acc += s * s
            }
            sumSq[bin] += acc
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
