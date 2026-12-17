import Foundation
import OtoHariCore

/// Keep heartbeats on real time. Only the history clock follows media speed.
/// Clock samples are independent of position, so a seek cannot add listening credit.
struct ListenClock {
    private var last: Int64?
    private var rate = 1.0
    private var elapsed = 0.0

    mutating func sample(_ now: Int64, speed: Float = 1) -> Int64 {
        if let last { elapsed += Double(max(0, now - last)) * rate }
        last = now
        rate = (0.5...2).contains(speed) ? Double(speed) : 1
        return Int64(elapsed)
    }
}

/// A listen belongs to a queue occurrence. Retry can replace the AVPlayerItem
/// without replacing the occurrence or changing its original reporting route.
struct ListenTimeline {
    private var history = PlaybackHistory()
    private var clock = ListenClock()
    private var occurrence = UUID()
    private var lastHeartbeat: Int64 = 0

    mutating func observe(track: Track, position: Int64, duration: Int64, playing: Bool, speed: Float,
                          now: Int64, route: @autoclosure () -> PlaybackHistory.Route = .live) -> [PlaybackHistory.Event] {
        let heartbeat = playing && now - lastHeartbeat >= 5000
        if heartbeat || history.occurrence == nil { lastHeartbeat = now }
        return history.observe(occurrence, id: track.id, position: position, length: duration,
                               playing: playing, now: clock.sample(now, speed: speed),
                               heartbeat: heartbeat, route: route())
    }

    mutating func interrupt(track: Track, position: Int64, now: Int64) -> [PlaybackHistory.Event] {
        guard history.occurrence != nil else { return [] }
        return observe(track: track, position: position, duration: 0, playing: false, speed: 1, now: now)
    }

    mutating func finish(position: Int64?, duration: Int64?, ended: Bool, now: Int64) -> [PlaybackHistory.Event] {
        defer { occurrence = UUID() }
        return history.finish(occurrence, position: position, length: duration, now: clock.sample(now),
                              reason: ended ? .ended : .stopped)
    }
}

/// While a request is in flight, retain the newest progress for each playback
/// occurrence. Make room for start and stop before dropping a lifecycle event.
struct LiveReports {
    private var events = [PlaybackHistory.Event]()
    var isEmpty: Bool { events.isEmpty }

    mutating func append(_ event: PlaybackHistory.Event) {
        if event.operation == "progress", let last = events.last, last.operation == "progress",
           last.occurrence == event.occurrence {
            events[events.count - 1] = event
            return
        }
        if events.count >= 64 {
            guard event.operation != "progress" else { return }
            if let index = events.firstIndex(where: { $0.operation == "progress" }) {
                events.remove(at: index)
            } else {
                // Never evict a stop whose start is already on the wire. Prefer
                // dropping a skipped pair to losing a completed listen.
                let pairs = events.indices.dropFirst().filter { i in
                    events[i].operation == "stop" && events[i - 1].operation == "start" &&
                        events[i - 1].occurrence == events[i].occurrence
                }
                guard let end = pairs.first(where: { events[$0].ignoreScrobble == true }) ?? pairs.first else { return }
                events.removeSubrange((end - 1)...end)
            }
        }
        events.append(event)
    }

    mutating func next() -> PlaybackHistory.Event? { events.isEmpty ? nil : events.removeFirst() }
}

/// PlaybackHistory is shared with iPhone. Events stay with the session that started playback.
@MainActor
final class ListenReporter {
    private let session: DroppedNeedle.LibrarySession
    private var timeline = ListenTimeline()
    private var pending = LiveReports()
    private var sending = false

    private let routes: ListenRoutes?

    private let recorded: @MainActor () -> Void

    init(session: DroppedNeedle.LibrarySession, routes: ListenRoutes?, recorded: @escaping @MainActor () -> Void) {
        self.recorded = recorded
        self.session = session
        self.routes = routes
    }

    private var now: Int64 { Int64(ProcessInfo.processInfo.systemUptime * 1000) }

    func observe(track: Track, position: Int64, duration: Int64, playing: Bool, speed: Float) {
        send(timeline.observe(track: track, position: position, duration: duration, playing: playing, speed: speed,
                              now: now, route: routes?.route(track) ?? .live))
    }

    func interrupt(track: Track, position: Int64) {
        send(timeline.interrupt(track: track, position: position, now: now))
    }

    func finish(position: Int64?, duration: Int64?, ended: Bool) {
        send(timeline.finish(position: position, duration: duration, ended: ended, now: now))
    }

    private func send(_ events: [PlaybackHistory.Event]) {
        for event in events {
            switch event.route {
            case .offline: routes?.record(event)
            case .live: pending.append(event)
            default: break
            }
        }
        guard !pending.isEmpty, !sending else { return }
        sending = true
        Task {
            while let event = pending.next() {
                guard routes?.live != false else { continue }
                guard let body = try? JSONSerialization.data(withJSONObject: event.body(device: session.device)) else { continue }
                // Never retry a report that could already have reached DN.
                if (try? await session.report(event.operation, payload: body)) == true { recorded() }
            }
            sending = false
        }
    }
}
