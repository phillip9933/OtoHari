import Foundation

/// Granular artist download modes for choosing how much of an artist's catalog to save offline.
public enum ArtistDownloadMode: Equatable, Hashable, Codable, Sendable {
    case fullDiscography
    case topTracks(limit: Int)
    case shuffledMix(limit: Int)

    public static let defaultTopTracksLimit = 20
    public static let defaultShuffledMixLimit = 25

    public static let allPresets: [ArtistDownloadMode] = [
        .fullDiscography,
        .topTracks(limit: defaultTopTracksLimit),
        .shuffledMix(limit: defaultShuffledMixLimit)
    ]

    public var title: String {
        switch self {
        case .fullDiscography:
            return "Full discography"
        case .topTracks(let limit):
            let count = max(0, limit)
            return count == 1 ? "Top 1 track" : "Top \(count) tracks"
        case .shuffledMix(let limit):
            let count = max(0, limit)
            return count == 1 ? "Shuffled 1-track mix" : "Shuffled \(count)-track mix"
        }
    }

    public var subtitle: String {
        switch self {
        case .fullDiscography:
            return "All available library tracks by this artist"
        case .topTracks(let limit):
            let count = max(0, limit)
            return "Most popular \(count == 1 ? "track" : "\(count) tracks") in ranked order"
        case .shuffledMix(let limit):
            let count = max(0, limit)
            return "Randomized \(count == 1 ? "track" : "\(count)-track") mix from this artist"
        }
    }
}

/// Deterministic selector for granular artist offline downloads.
public enum ArtistDownloadPlan {
    /// Selects tracks for `mode`, deduplicating by `Track.id` while preserving
    /// first-seen order for full/top modes and using a seeded SplitMix64 shuffle
    /// for `.shuffledMix`.
    public static func select(
        tracks: [Track],
        mode: ArtistDownloadMode,
        seed: UInt64 = UInt64.random(in: 0 ... .max)
    ) -> [Track] {
        var seen = Set<String>()
        let unique = tracks.filter { seen.insert($0.id).inserted }
        switch mode {
        case .fullDiscography:
            return unique
        case .topTracks(let limit):
            guard limit > 0 else { return [] }
            return Array(unique.prefix(limit))
        case .shuffledMix(let limit):
            guard limit > 0, !unique.isEmpty else { return [] }
            var rng = SplitMix64(state: seed)
            return Array(unique.shuffled(using: &rng).prefix(limit))
        }
    }
}

private struct SplitMix64: RandomNumberGenerator {
    var state: UInt64

    mutating func next() -> UInt64 {
        state &+= 0x9E3779B97F4A7C15
        var value = state
        value = (value ^ (value >> 30)) &* 0xBF58476D1CE4E5B9
        value = (value ^ (value >> 27)) &* 0x94D049BB133111EB
        return value ^ (value >> 31)
    }
}
