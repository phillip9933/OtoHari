/// Match the page or play occurrence again at the end of a swipe animation.
public struct SwipePage: Equatable, Sendable {
    public let id: String
    public let label: String
    public let previous: Bool
    public let next: Bool

    public init(id: String, label: String, previous: Bool, next: Bool) {
        self.id = id
        self.label = label
        self.previous = previous
        self.next = next
    }

    public func allows(_ step: Int) -> Bool {
        (step == -1 && previous) || (step == 1 && next)
    }

    public func accepts(origin: String, step: Int) -> Bool { origin == id && allows(step) }

    /// Deltas in points and velocity in points per second.
    public static func swipe(dx: Double, dy: Double, velocity: Double) -> Int {
        guard dx.isFinite, dy.isFinite, velocity.isFinite, abs(dx) >= 1.2 * abs(dy), abs(dx) >= 32 else { return 0 }
        guard abs(dx) >= 52 || (abs(velocity) >= 450 && velocity * dx > 0) else { return 0 }
        return dx < 0 ? 1 : -1
    }
}

/// A tap seeks on release. A vertical drag over the rail belongs to the player
/// or its scroll view, even if the finger later drifts sideways.
package enum SeekGesture: Equatable {
    case undecided, scrub, ignore

    package mutating func accepts(dx: Double, dy: Double, ended: Bool) -> Bool {
        guard dx.isFinite, dy.isFinite else { self = .ignore; return false }
        if self == .undecided {
            guard dx * dx + dy * dy >= SwipeOrigin.threshold * SwipeOrigin.threshold else { return ended }
            self = abs(dx) > abs(dy) ? .scrub : .ignore
        }
        return self == .scrub
    }
}

/// Player navigation is independent of the current library destination and song.
public enum PlayerPane: Sendable {
    case mini, playing, queue

    public var up: Self? {
        switch self {
        case .mini: return .playing
        case .playing: return .queue
        case .queue: return nil
        }
    }

    public var down: Self? {
        switch self {
        case .mini: return nil
        case .playing: return .mini
        case .queue: return .playing
        }
    }

    public func swipe(dx: Double, dy: Double) -> Self? {
        guard dx.isFinite, dy.isFinite, abs(dy) >= 56, abs(dy) >= 1.5 * abs(dx) else { return nil }
        return dy < 0 ? up : down
    }
}

/// When the player needs scrolling, reserve downward drags for scrolling
/// back to the artwork. At the bottom a fresh upward drag can open the queue.
package enum PlayerScroll: Equatable {
    case fits, scrolling, bottom

    package init(height: Double, bottom: Double, viewport: Double) {
        guard viewport > 0, height > 0, viewport.isFinite, height.isFinite, bottom.isFinite else {
            self = .scrolling
            return
        }
        if height <= viewport + 1 { self = .fits }
        else { self = bottom <= viewport + 1 ? .bottom : .scrolling }
    }

    package func allows(_ step: Int) -> Bool {
        self == .fits || (self == .bottom && step == 1)
    }
}

/// Latch the axis and direction on the first meaningful movement. A scroll that
/// later bends sideways must never turn into a page change.
public enum SwipeOrigin: Equatable, Sendable {
    package static let threshold: Double = 12
    case browsing, settings, section(SwipePage), page(SwipePage), player(PlayerPane)

    public var vertical: Bool {
        if case .player = self { return true }
        return false
    }

    package var avoidsInteractiveControls: Bool {
        switch self {
        case .browsing, .settings, .section: return true
        case .page, .player: return false
        }
    }

    // UIKit may report a zero translation when recognition begins. Use
    // one unit for both axes, even on a nearly straight swipe.
    package static func vector(x: Double, y: Double, vx: Double, vy: Double) -> (Double, Double) {
        max(abs(x), abs(y)) > 1 ? (x, y) : (vx, vy)
    }

    package static func leadingEdge(x: Double, width: Double, rtl: Bool) -> Bool {
        guard x.isFinite, width.isFinite, width > 0, x >= 0, x <= width else { return false }
        return (rtl ? width - x : x) <= 24
    }

    public func step(dx: Double, dy: Double) -> Int? {
        guard dx.isFinite, dy.isFinite else { return nil }
        if case let .player(pane) = self {
            guard dy != 0, abs(dy) >= abs(dx) * 1.5 else { return nil }
            if dy < 0 { return pane.up == nil ? nil : 1 }
            return pane.down == nil ? nil : -1
        }
        guard dx != 0, abs(dx) >= abs(dy) * 1.2 else { return nil }
        let direction = dx < 0 ? 1 : -1
        switch self {
        case .browsing: return direction == 1 ? direction : nil
        case .settings: return direction == -1 ? direction : nil
        case .section(let page), .page(let page): return page.allows(direction) ? direction : nil
        case .player: return nil
        }
    }

    // A page refill may change the opposite edge without invalidating a turn.
    public func accepts(_ origin: Self?, step: Int) -> Bool {
        if case .page(let current) = self, case .page(let start)? = origin {
            return current.accepts(origin: start.id, step: step) && start.allows(step)
        }
        if case .section(let current) = self, case .section(let start)? = origin {
            return current.accepts(origin: start.id, step: step) && start.allows(step)
        }
        return origin == self
    }

    public func commits(_ direction: Int, dx: Double, dy: Double, velocity: Double) -> Bool {
        guard step(dx: dx, dy: dy) == direction else { return false }
        if case let .player(pane) = self { return pane.swipe(dx: dx, dy: dy) != nil }
        return SwipePage.swipe(dx: dx, dy: dy, velocity: velocity) == direction
    }
}
