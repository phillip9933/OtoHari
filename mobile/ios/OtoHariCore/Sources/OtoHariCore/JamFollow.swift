import Foundation

// Only subtract timestamps from DN. The listener's wall clock can be hours off.
struct JamClock: Sendable {
    let now, at, position: Int64
}

public extension Jam {
    var canListenAlong: Bool { !host && clock != nil }
}

public enum JamMove: Equatable, Sendable {
    case stop, wait, stay
    case start(Track, Int64)
    case seek(Int64)
}

/// One follower per explicit opt-in. DN occurrence IDs distinguish back-to-back copies.
public struct JamFollow {
    private let id: String
    private var occurrence: Int64?
    private var revision: Int64 = 0
    private var anchor: Int64?
    private var corrections = 0
    private var lastMove: Int64 = 0

    public init(id: String) { self.id = id }

    // Rejoining needs a new clock target but must still reject stale snapshots.
    public mutating func rejoin() { occurrence = nil }

    public mutating func next(_ jam: Jam?, now: Int64, roundTrip: Int64, position: Int64,
                              running: Bool, converted: Bool, ended: Bool) -> JamMove {
        guard let jam, jam.id == id, jam.canListenAlong, jam.revision >= revision,
              let clock = jam.clock, let song = jam.upcoming.first else { return .stop }
        revision = jam.revision
        let age = max(0, clock.now - clock.at)
        guard jam.playing, let track = song.track, age <= 604800000, (0...5000).contains(roundTrip) else {
            occurrence = nil
            return .wait
        }
        let target = clock.position + age + roundTrip / 2
        let length = track.durationSeconds.map { Int64($0 * 1000) } ?? 604800000
        guard target < length else { occurrence = nil; return .wait }
        let changed = anchor != clock.at
        if changed {
            anchor = clock.at
            corrections = 0
        }
        if occurrence != song.id || (ended && changed) {
            occurrence = song.id
            lastMove = now
            corrections = 0
            return .start(track, target)
        }
        // Never loop on an ended file or repeatedly restart a transcoder to chase small drift.
        guard running, !ended, length - target >= 2000, corrections < 3,
              abs(target - position) > (converted ? 2000 : 250),
              changed || now - lastMove >= (converted ? 10000 : 1500) else { return .stay }
        lastMove = now
        corrections += 1
        return .seek(target)
    }
}
