import Foundation

/// Radii in the faceplate's 1000-unit coordinate system. Tape area is conserved
/// as it transfers between hubs. Both reels move the same length of tape per second.
public struct TapeWind: Sendable {
    public let supply, takeup: Double
    public init(_ progress: Double) {
        let fraction = progress.isFinite ? min(1, max(0, progress)) : 0
        let area = 115.0 * 115 - 69.0 * 69
        supply = sqrt(69.0 * 69 + area * (1 - fraction))
        takeup = sqrt(69.0 * 69 + area * fraction)
    }
}

public struct DeckMotion: Equatable, Sendable {
    public let first, second: Double
    public init() { self.init(0, 0) }
    private init(_ a: Double, _ b: Double) {
        first = a.truncatingRemainder(dividingBy: 360)
        second = b.truncatingRemainder(dividingBy: 360)
    }

    /// Advance only during active playback. Ignore stale elapsed time after suspension.
    public func advance(_ seconds: Double, tape: TapeWind? = nil) -> DeckMotion {
        guard seconds.isFinite, seconds > 0, seconds <= 0.25 else { return self }
        guard let tape else { return DeckMotion(first + seconds * 360 / 2.2, 0) }
        let length = seconds * 360 * 92 / 3.7
        return DeckMotion(first + length / tape.supply, second + length / tape.takeup)
    }
}
