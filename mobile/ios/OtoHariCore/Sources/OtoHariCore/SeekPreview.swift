import Foundation

/// Keep the finger, preview label and released target on one time scale,
/// even if AVFoundation refines a duration estimate during the drag.
package struct RailScrub {
    // The largest thumb is the 12-point fader. Canvas and touch
    // coordinates must use the same travel at both ends.
    package static let inset: Double = 6
    package init?(touch: Double, railWidth: Double, length: Double) {
        self.init(x: touch - Self.inset, width: railWidth - 2 * Self.inset, length: length)
    }

    package let length: Double
    package let fraction: Double
    package var seconds: Double { min(length - 0.001, fraction * length) }

    package init?(x: Double, width: Double, length: Double) {
        guard x.isFinite, width.isFinite, width > 0, (0.001...604800).contains(length) else { return nil }
        self.length = length
        fraction = min(1, max(0, x / width))
    }
}

/// Bind a pending seek to the occurrence, including repeats of the same file.
public struct SeekPreview: Identifiable, Sendable {
    public let id: UUID
    public let initial: Double
    public let length: Double

    public init?(id: UUID, start: Double, length: Double) {
        guard start.isFinite, length > 0, length <= 604800 else { return nil }
        self.id = id
        self.length = length
        initial = min(max(0, start), max(0, length - 0.001))
    }

    public func move(_ from: Double, forward: Bool, large: Bool) -> Double {
        let step = large ? 30.0 : 5.0
        return max(0, min(length - 0.001, from + (forward ? step : -step)))
    }

    public func commit(_ target: Double, current: UUID, length currentLength: Double) -> Double? {
        guard current == id, target != initial, target >= 0, target < length, target < currentLength else { return nil }
        return target
    }
}
