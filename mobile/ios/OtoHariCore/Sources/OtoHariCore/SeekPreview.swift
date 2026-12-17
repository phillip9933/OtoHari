import Foundation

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
