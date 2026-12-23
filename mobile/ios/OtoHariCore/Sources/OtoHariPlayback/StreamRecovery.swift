import Foundation

/// Only bounded, local descriptions may be shown in Signal Path. Never
/// surface the underlying request, its URL, headers or server response text.
enum PlaybackProblem: Equatable, Sendable {
    case network, secureConnection, audioSession, localFile, decoder, range, response, conversion, stopped
    case http(Int)

    var description: String {
        switch self {
        case .network: return "Connection to the music server was interrupted."
        case .secureConnection: return "Couldn’t establish a secure connection."
        case .audioSession: return "Couldn’t activate audio output on this device."
        case .localFile: return "Couldn’t play the saved audio file."
        case .decoder: return "The player couldn’t open or decode this audio."
        case .range: return "The server returned an invalid or incomplete audio range."
        case .response: return "The server didn’t return a supported audio response."
        case .conversion: return "Couldn’t prepare the converted audio."
        case .stopped: return "Playback stopped."
        case .http(let code): return "Audio request failed (HTTP \(code))."
        }
    }

    static func classify(_ error: Error?, fallback: Self) -> Self {
        if StreamFailure.transportError(error) { return .network }
        var cause = error as NSError?
        for _ in 0..<5 {
            guard let current = cause else { break }
            if current.domain == NSURLErrorDomain {
                switch URLError.Code(rawValue: current.code) {
                case .secureConnectionFailed, .serverCertificateHasBadDate, .serverCertificateUntrusted,
                     .serverCertificateHasUnknownRoot, .serverCertificateNotYetValid,
                     .appTransportSecurityRequiresSecureConnection: return .secureConnection
                default: return fallback
                }
            }
            cause = current.userInfo[NSUnderlyingErrorKey] as? NSError
        }
        return fallback
    }
}

/// Keep the loader's failure category even if AVFoundation replaces the original
/// error. Direct reads and staged conversions finish on different queues.
final class StreamFailure: @unchecked Sendable {
    private let lock = NSLock()
    private var network: Bool?
    private var reason: PlaybackProblem?

    var problem: PlaybackProblem? {
        lock.withLock { reason }
    }

    func record(_ error: Error?, problem: PlaybackProblem? = nil) {
        guard let error else { return }
        let underlying = error as NSError
        if underlying.domain == NSURLErrorDomain && underlying.code == URLError.cancelled.rawValue { return }
        let recoverable = Self.transportError(error)
        let detail = problem ?? PlaybackProblem.classify(error, fallback: .response)
        lock.lock()
        if network != false { reason = detail }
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
    private var frozenSince: ContinuousClock.Instant?
    private var frozenBuffer: Double?
    private var playbackStalled = false

    // Some stalled players stay in .playing or immediately drop back to
    // .paused on every play(). Require both the clock and buffer to be
    // stationary, even when the whole song is reported as loaded.
    private var lastProgress: (position: Double, buffer: Double, since: ContinuousClock.Instant)?
    mutating func clockStalled(monitor: Bool, position: Double, buffered: Double,
                               now: ContinuousClock.Instant = .now) -> Bool {
        guard monitor, position.isFinite, buffered.isFinite else {
            lastProgress = nil
            return false
        }
        guard let last = lastProgress, abs(last.position - position) < 0.05,
              buffered <= last.buffer + 0.05 else {
            lastProgress = (position, buffered, now)
            return false
        }
        return now >= last.since.advanced(by: .seconds(8))
    }

    mutating func resetProgress() {
        lastProgress = nil
        seekWait = nil
        frozenBuffer = nil
        stalledSince = nil
        frozenSince = nil
        playbackStalled = false
    }

    // A seek on a ready stream pauses AVPlayer until its completion handler.
    // While it is outstanding, neither a waiting state nor a stall notification
    // is guaranteed. Count only time without new media, separately per target.
    private var seekWait: (id: UUID, buffer: Double, since: ContinuousClock.Instant)?

    mutating func seekStalled(_ request: UUID?, buffered: Double,
                              now: ContinuousClock.Instant = .now) -> Bool {
        guard let request, buffered.isFinite else { seekWait = nil; return false }
        guard let wait = seekWait, request == wait.id, buffered <= wait.buffer + 0.05 else {
            seekWait = (request, buffered, now)
            return false
        }
        return now >= wait.since.advanced(by: .seconds(8))
    }

    mutating func observed(position: Double, rendering: Bool) {
        if rendering {
            stalledSince = nil
            frozenSince = nil
            frozenBuffer = nil
            playbackStalled = false
            deadline = nil
            if let resumedAt, position >= resumedAt + 10 { self = Self() }
        }
    }

    mutating func notePlaybackStalled(now: ContinuousClock.Instant = .now) {
        playbackStalled = true
        if frozenSince == nil { frozenSince = now }
    }

    mutating func stalled(waiting: Bool, changedRoute: Bool, buffered: Double? = nil,
                          now: ContinuousClock.Instant = .now) -> Bool {
        guard waiting else {
            stalledSince = nil
            frozenSince = nil
            frozenBuffer = nil
            playbackStalled = false
            return false
        }
        if changedRoute {
            if let since = stalledSince {
                if now >= since.advanced(by: .seconds(3)) { return true }
            } else {
                stalledSince = now
            }
        } else {
            stalledSince = nil
        }
        // Same-route stall recovery: only trigger if the loaded buffer has completely
        // stopped advancing (as happens when AVPlayer exhausts its buffer after a dropped
        // resource-loader request on Wi-Fi/LAN). A slow connection whose buffer keeps
        // growing resets the clock and is left alone.
        guard let buffered, buffered.isFinite else { return false }
        if let previous = frozenBuffer, buffered > previous + 0.05 {
            frozenBuffer = buffered
            frozenSince = now
            playbackStalled = false
            return false
        }
        if frozenBuffer == nil { frozenBuffer = buffered }
        guard let since = frozenSince else { frozenSince = now; return false }
        let threshold: Duration = playbackStalled ? .seconds(4) : .seconds(6)
        return now >= since.advanced(by: threshold)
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
        resetProgress()
        return .reopen
    }
}
