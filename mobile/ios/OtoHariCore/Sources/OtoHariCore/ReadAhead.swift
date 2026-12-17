import Foundation

public struct ReadAhead: Codable, Equatable, Sendable {
    public static let counts = [0, 1, 2, 3, 5, 10, 20]
    public static let rates = [0, 64, 128, 256, 512, 1024, 2048, 4096, 8192]
    public var count = 0
    public var rateKiBps = 0
    public init() {}
    public var valid: Bool { Self.counts.contains(count) && Self.rates.contains(rateKiBps) }

    package func delay(bytes: Int64, elapsed: TimeInterval) -> TimeInterval {
        guard valid, rateKiBps > 0, bytes > 0 else { return 0 }
        return max(0, Double(bytes) / (1024 * Double(rateKiBps)) - max(0, elapsed))
    }

    // Read at most the configured number of positions, even in queues full of duplicates.
    package func upcoming(_ queue: [Track], index: Int, repeatMode: Int, sleepTracks: Int) -> [Track] {
        guard valid, count > 0, queue.indices.contains(index), repeatMode != 1 else { return [] }
        let end = repeatMode == 2 ? queue.count - 1 : queue.count - 1 - index
        let window = min(count, end, sleepTracks > 0 ? sleepTracks - 1 : count)
        var seen: Set<String> = [queue[index].id]
        return (0..<window).compactMap { offset in
            let track = queue[(index + offset + 1) % queue.count]
            return seen.insert(track.id).inserted ? track : nil
        }
    }
}

package struct AheadProfile: Equatable, Sendable {
    package let cellular: Bool
    package let quality: StreamQuality
    package let settings: ReadAhead
    package init(cellular: Bool, quality: StreamQuality, settings: ReadAhead) {
        self.cellular = cellular
        self.quality = quality
        self.settings = settings
    }
}
