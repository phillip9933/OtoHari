import Foundation

/// Downsamples full 112-bin track peaks into a compact 16-bar preview for Live Activities.
public enum MiniWaveform {
    public static let barCount = 16

    public static func downsample(_ peaks: [Float], count: Int = barCount) -> [Double] {
        guard count > 0 else { return [] }
        guard !peaks.isEmpty else { return [Double](repeating: 0, count: count) }

        let sanitized = peaks.map { value -> Double in
            guard value.isFinite else { return 0 }
            return min(1, max(0, Double(value)))
        }

        if sanitized.count == count {
            return sanitized.map(roundBar)
        }

        if sanitized.count < count {
            guard sanitized.count > 1 else {
                return [Double](repeating: roundBar(sanitized[0]), count: count)
            }
            return (0..<count).map { index in
                let position = Double(index) * Double(sanitized.count - 1) / Double(count - 1)
                let low = Int(position)
                let high = min(sanitized.count - 1, low + 1)
                let frac = position - Double(low)
                let interpolated = sanitized[low] + (sanitized[high] - sanitized[low]) * frac
                return roundBar(interpolated)
            }
        }

        return (0..<count).map { bucket in
            let start = bucket * sanitized.count / count
            let end = max(start + 1, (bucket + 1) * sanitized.count / count)
            let slice = sanitized[start..<min(end, sanitized.count)]
            guard !slice.isEmpty else { return 0 }
            let peak = slice.max() ?? 0
            let mean = slice.reduce(0, +) / Double(slice.count)
            return roundBar(0.65 * peak + 0.35 * mean)
        }
    }

    public static func normalize(_ bars: [Double], count: Int = barCount) -> [Double] {
        guard count > 0 else { return [] }
        guard !bars.isEmpty else { return [Double](repeating: 0, count: count) }
        if bars.count == count {
            return bars.map { roundBar($0.isFinite ? min(1, max(0, $0)) : 0) }
        }
        return downsample(bars.map { Float($0) }, count: count)
    }

    private static func roundBar(_ value: Double) -> Double {
        let clamped = value.isFinite ? min(1, max(0, value)) : 0
        return (clamped * 1000).rounded() / 1000
    }
}

/// Portable representation of the Lock Screen / Dynamic Island Live Activity playback state.
public struct LiveActivityPlaybackSnapshot: Codable, Equatable, Sendable {
    public let trackID: String
    public let occurrence: String
    public let title: String
    public let artist: String
    public let album: String
    public let playing: Bool
    public let canNext: Bool
    public let position: Double
    public let duration: Double
    public let recordedAt: Date
    public let miniWaveform: [Double]
    public let artworkPath: String?

    public init(
        trackID: String,
        occurrence: String,
        title: String,
        artist: String,
        album: String,
        playing: Bool,
        canNext: Bool,
        position: Double,
        duration: Double,
        recordedAt: Date = Date(),
        miniWaveform: [Double] = [],
        artworkPath: String? = nil
    ) {
        self.trackID = trackID
        self.occurrence = occurrence
        self.title = String(title.prefix(256))
        self.artist = String(artist.prefix(256))
        self.album = String(album.prefix(256))
        self.playing = playing
        self.canNext = canNext
        self.position = position.isFinite ? max(0, position) : 0
        self.duration = duration.isFinite ? max(0, duration) : 0
        self.recordedAt = recordedAt
        self.miniWaveform = miniWaveform.isEmpty ? [] : MiniWaveform.normalize(miniWaveform)
        self.artworkPath = artworkPath
    }

    public func projectedPosition(at date: Date = Date()) -> Double {
        let base = duration > 0 ? min(position, duration) : position
        guard playing else { return max(0, base) }
        let elapsed = max(0, date.timeIntervalSince(recordedAt))
        let advanced = base + elapsed
        return duration > 0 ? min(duration, advanced) : advanced
    }

    public func progress(at date: Date = Date()) -> Double {
        guard duration > 0 else { return 0 }
        return min(1, max(0, projectedPosition(at: date) / duration))
    }

    public func timerRange(at date: Date = Date()) -> ClosedRange<Date>? {
        guard playing, duration > 0 else { return nil }
        let current = projectedPosition(at: date)
        let start = date.addingTimeInterval(-current)
        let end = start.addingTimeInterval(duration)
        guard end > start else { return nil }
        return start...end
    }
}

/// Manages safe shared App Group file naming for Live Activity artwork thumbnails.
public enum LiveActivityArtworkStore {
    public static let folderName = "live-activity-artwork"

    public static func fileName(for occurrence: String) -> String {
        let filtered = occurrence.unicodeScalars.filter {
            ($0 >= "0" && $0 <= "9") || ($0 >= "a" && $0 <= "z") || ($0 >= "A" && $0 <= "Z") || $0 == "-" || $0 == "_"
        }
        let clean = String(String.UnicodeScalarView(filtered)).prefix(64)
        let stem = clean.isEmpty ? "current" : String(clean)
        return stem + ".jpg"
    }

    public static func artworkURL(in containerURL: URL, occurrence: String) -> URL {
        containerURL
            .appendingPathComponent(folderName, isDirectory: true)
            .appendingPathComponent(fileName(for: occurrence), isDirectory: false)
    }
}
