import Foundation

/// Keep the loader's failure category even if AVFoundation replaces the original
/// error. Direct reads and staged conversions finish on different queues.
final class StreamFailure: @unchecked Sendable {
    private let lock = NSLock()
    private var network: Bool?

    func record(_ error: Error?) {
        guard let error else { return }
        let reason = error as NSError
        if reason.domain == NSURLErrorDomain && reason.code == URLError.cancelled.rawValue { return }
        let recoverable = Self.transportError(error)
        lock.lock()
        // A failed authentication, certificate or representation check takes
        // precedence over a concurrent network failure for the same asset.
        network = (network ?? true) && recoverable
        lock.unlock()
    }

    var retryable: Bool? {
        lock.lock()
        defer { lock.unlock() }
        return network
    }

    static func transportError(_ error: Error?) -> Bool {
        var cause = error as NSError?
        for _ in 0..<5 {
            guard let current = cause else { return false }
            if current.domain == NSURLErrorDomain {
                switch URLError.Code(rawValue: current.code) {
                case .networkConnectionLost, .notConnectedToInternet, .timedOut, .cannotFindHost,
                     .cannotConnectToHost, .dnsLookupFailed: return true
                default: return false
                }
            }
            cause = (current.userInfo[NSUnderlyingErrorKey] as? Error) as NSError?
        }
        return false
    }
}

/// Retry only the current queue occurrence. Don't start playing long after the
/// listener has gone away, even when the device slept during a network outage.
struct StreamRecovery {
    enum Route { case wifi, ethernet, cellular, other }
    enum Step { case wait, reopen, stop }

    /// A replacement Wi-Fi path can have the same quality and interface type.
    /// Capture the revision when opening a deck, even for gapless playback.
    struct PathHistory<Gateway: Equatable> {
        private var route: Route?
        private var gateways: [Gateway] = []
        private(set) var revision: UInt64 = 0

        mutating func observe(_ route: Route?, gateways: [Gateway]) {
            guard self.route != route || self.gateways != gateways else { return }
            self.route = route
            self.gateways = gateways
            revision &+= 1
        }
    }
    private var deadline: ContinuousClock.Instant?
    private var next: ContinuousClock.Instant?
    private var attempts = 0
    private var resumedAt: Double?
    private var stalledSince: ContinuousClock.Instant?

    mutating func observed(position: Double, rendering: Bool) {
        if rendering {
            stalledSince = nil
            deadline = nil
            if let resumedAt, position >= resumedAt + 10 { self = Self() }
        }
    }

    mutating func stalled(waiting: Bool, changedRoute: Bool, now: ContinuousClock.Instant = .now) -> Bool {
        guard waiting && changedRoute else { stalledSince = nil; return false }
        guard let since = stalledSince else { stalledSince = now; return false }
        return now >= since.advanced(by: .seconds(3))
    }

    mutating func begin(now: ContinuousClock.Instant = .now) -> Bool {
        guard next == nil, attempts < 3 else { return false }
        if deadline == nil { deadline = now.advanced(by: .seconds(120)) }
        next = now.advanced(by: .seconds(1 << attempts))
        return true
    }

    mutating func step(online: Bool, position: Double, now: ContinuousClock.Instant = .now) -> Step {
        guard let deadline, let next, now < deadline else { self.next = nil; return .stop }
        guard online, now >= next else { return .wait }
        self.next = nil
        attempts += 1
        resumedAt = position
        stalledSince = nil
        return .reopen
    }
}
