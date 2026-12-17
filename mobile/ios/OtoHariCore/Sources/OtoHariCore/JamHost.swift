import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

struct JamAsk: Decodable, Sendable {
    let songId, atMs: Int64
    let does: String
    let positionMs: Int64?
}

public extension Jam {
    var canHostHere: Bool { host && clock != nil && upcoming.first?.track != nil }
}

public enum JamCommand: Sendable, Equatable {
    case check, next, previous, reportSeek, stop
    case select(from: Int64, song: Int64)
}
public struct JamFrame {
    public let page: JamPage
    public let move: JamMove
}

/// A fresh player ID per visit prevents a delayed update, including a final pause,
/// from steering a newer player on this same device.
public struct JamHost {
    let source: JamPage
    let player: String
    public init(_ page: JamPage) {
        self.init(page, player: UUID().uuidString)
    }

    init(_ page: JamPage, player: String) {
        source = page
        self.player = player
    }

    public func update(_ session: DroppedNeedle.LibrarySession, current: JamPage, song: Int64?,
                       position: Int64, paused: Bool, ended: Bool, sounding: Bool,
                       command: JamCommand) async throws -> JamFrame {
        let taking = song == nil && command != .stop
        guard current.session == source.session, current.session == session.sessionScope,
              !session.offlineOnly, let original = source.jam, original.canHostHere,
              let jam = current.jam, jam.canHostHere, jam.id == original.id,
              let clock = jam.clock, let first = jam.upcoming.first, let track = first.track else { throw JamError.changed }
        if taking {
            guard jam.revision == original.revision, jam.playerID == original.playerID, !paused else { throw JamError.changed }
        } else {
            guard jam.playerID == player, song == nil || song == first.id else { throw JamError.changed }
        }
        // A delayed selection must never acquire the player or skip a newer song.
        var selected: JamSong?
        if case let .select(from, id) = command {
            guard !taking else { throw JamError.changed }
            if from == first.id { selected = jam.upcoming.dropFirst().first { $0.id == id && $0.track != nil } }
        }
        let elapsed = jam.playing ? min(604800000, max(0, clock.now - clock.at)) : 0
        let expected = min(604800000, clock.position + elapsed)
        let request = jam.asked.flatMap { ask -> JamAsk? in
            guard !taking, !paused, jam.playing, ask.songId == song, ask.atMs > 0,
                  (0..<8000).contains(clock.now - ask.atMs) else { return nil }
            return ask
        }
        let next = jam.upcoming.dropFirst().first { $0.track != nil }
        let local = min(604800000, max(0, position))
        var target = first
        var spot = local
        var play = !paused
        var move = JamMove.stay
        let length = track.durationSeconds.map { Int64($0 * 1000) }
        if command == .stop || paused {
            if !jam.playing { return JamFrame(page: current, move: .wait) }
            play = false
            move = .wait
        } else if taking {
            spot = length.map { expected >= $0 - 250 } == true ? 0 : expected
            move = .start(track, spot)
        } else if let selected, let songTrack = selected.track {
            target = selected
            spot = 0
            move = .start(songTrack, 0)
        } else if command == .next || command == .previous || request?.does == "previous" || request?.does == "next" || ended {
            let back = command == .previous || (command != .next && request?.does == "previous")
            let destination = back ? (jam.previousSong ?? first) : next
            if let destination, let songTrack = destination.track {
                target = destination
                spot = 0
                move = .start(songTrack, 0)
            } else if ended {
                if !jam.playing { return JamFrame(page: current, move: .wait) }
                play = false
                move = .wait
            } else if request == nil { return JamFrame(page: current, move: .stay) }
        } else if request?.does == "seek", let offset = request?.positionMs, (0..<(length ?? 604800000)).contains(offset) {
            spot = offset
            move = .seek(spot)
        } else if !jam.playing {
            move = .start(track, local)
        } else if command != .reportSeek && request == nil && (!sounding || abs(expected - local) <= 1500) {
            return JamFrame(page: current, move: .stay)
        }
        var body: [String: Any] = ["player": player, "take": taking, "song_id": target.id,
                                   "position_ms": spot, "is_playing": play]
        if let request { body["answered_at_ms"] = request.atMs }
        var call = session.request("jam/playing")
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        try Task.checkCancellation()
        let reply = try await session.client.fetch(call, 8_388_608)
        try Task.checkCancellation()
        guard reply.status == 200, let after = try await session.jams(following: current),
              let confirmed = after.jam, confirmed.canHostHere, confirmed.id == jam.id,
              confirmed.revision > jam.revision, confirmed.playerID == player,
              confirmed.upcoming.first?.id == target.id, confirmed.playing == play else { throw JamError.changed }
        return JamFrame(page: after, move: move)
    }

    public func release(_ session: DroppedNeedle.LibrarySession) async throws {
        guard !session.offlineOnly, let fresh = try await session.jams(following: source),
              let jam = fresh.jam, let clock = jam.clock, jam.playerID == player, jam.playing else { return }
        _ = try await update(session, current: fresh, song: nil,
                             position: clock.position + min(604800000, max(0, clock.now - clock.at)),
                             paused: true, ended: false, sounding: false, command: .stop)
    }
}
