import Foundation
import OtoHariCore

public enum StationPhase: Sendable { case ready, loading, failed, exhausted }
public struct StationStatus: Sendable {
    public let station: Station
    public let phase: StationPhase
}

/// Only a refill that was in flight at the end of playback can continue automatically.
enum StationHandoff: Equatable {
    case stay, cue, play, stop

    static func decide(ended: Bool, resumeOnRefill: Bool, skip: Bool, hasNext: Bool,
                       manualNext: Bool = false, playing: Bool = false) -> Self {
        if ended {
            if hasNext { return resumeOnRefill ? .play : .cue }
            return resumeOnRefill ? .stop : .stay
        }
        if manualNext && hasNext { return playing ? .play : .cue }
        if skip { return hasNext ? .play : .stop }
        return .stay
    }
}

/// Keep planning separate from audio. Changing the queue invalidates every pending response.
@MainActor
final class StationFeed {
    static let maximumTracks = 10_000
    private var task: Task<Void, Never>?
    private(set) var status: StationStatus? { didSet { changed?(status) } }
    var changed: ((StationStatus?) -> Void)?
    var waiting: Bool { task != nil }

    private let now: () -> TimeInterval
    private var retryAt: TimeInterval = 0
    private(set) var snapshot: StationResume?

    init(now: @escaping () -> TimeInterval = { ProcessInfo.processInfo.systemUptime }) {
        self.now = now
    }

    func restore(_ saved: StationResume?) {
        task?.cancel()
        task = nil
        snapshot = saved
        status = saved.map { StationStatus(station: $0.station, phase: $0.exhausted ? .exhausted : .ready) }
    }

    func attach(_ station: Station?) {
        restore(station.map { StationResume($0, exhausted: false) })
    }

    func request(_ queue: [Track], index: Int, vote: StationVote?, retry: Bool,
                 plan: @escaping (Station, [Track]) async throws -> [Track],
                 currentIndex: @escaping () -> Int, deliver: @escaping ([Track]?, StationVote?) -> Void) {
        guard let current = status, queue.indices.contains(index) else { return }
        let ready = current.phase == .ready || current.phase == .failed && now() >= retryAt
        if vote == nil && (waiting || !retry && (!ready || queue.count - index > 6)) { return }
        if vote != nil && current.station.pattern != nil { return }
        task?.cancel()
        let proposed = vote.map { current.station.voting(queue[index].id, $0) } ?? current.station
        status = StationStatus(station: current.station, phase: .loading)
        task = Task { [weak self] in
            let additions: [Track]?
            do {
                if queue.count >= Self.maximumTracks { additions = [] }
                else {
                    let songs = try await plan(proposed, queue)
                    additions = Array(songs.prefix(Self.maximumTracks - queue.count))
                }
            } catch { additions = nil }
            guard let self, !Task.isCancelled else { return }
            task = nil
            if vote != nil && currentIndex() != index {
                restore(snapshot)
                deliver(nil, nil)
                return
            }
            if let additions {
                snapshot = StationResume(proposed, exhausted: additions.isEmpty)
                status = StationStatus(station: proposed, phase: additions.isEmpty ? .exhausted : .ready)
            } else {
                retryAt = now() + 60
                status = StationStatus(station: current.station, phase: .failed)
            }
            deliver(additions, vote)
        }
    }
}
