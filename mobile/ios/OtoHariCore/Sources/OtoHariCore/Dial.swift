import Foundation

/// Relative turns avoid jumps on touch-down. Ignore the centre and re-anchor on exit.
public struct Dial: Sendable {
    private var angle: Double?
    public let start: Double
    public private(set) var value: Double

    public init(_ initial: Double) {
        start = initial.isFinite ? min(1, max(0, initial)) : 0
        value = start
    }

    public mutating func turn(x: Double, y: Double) {
        guard x.isFinite, y.isFinite, hypot(x, y) >= 3 else { angle = nil; return }
        let at = atan2(x, -y) * 180 / Double.pi
        if let last = angle {
            let delta = (at - last + 540).truncatingRemainder(dividingBy: 360) - 180
            value = min(1, max(0, value + delta / 270))
        }
        angle = at
    }
}
