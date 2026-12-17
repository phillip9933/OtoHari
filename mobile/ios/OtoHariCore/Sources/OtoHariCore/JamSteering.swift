import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public extension Jam {
    // DN accepts another request after five seconds. Only compare DN timestamps.
    var steeringWaitMs: Int64? {
        guard canSteer, let asked, asked.atMs > 0, let clock, asked.songId == upcoming.first?.id else { return nil }
        return 5000 - min(5000, max(0, clock.now - asked.atMs))
    }

    func seekTarget(forward: Bool) -> Int64? {
        guard canSteer, (steeringWaitMs ?? 0) == 0, let clock,
              let seconds = upcoming.first?.track?.durationSeconds, seconds > 0, seconds <= 604800 else { return nil }
        let length = Int64(seconds * 1000)
        let position = clock.position + min(604800000, max(0, clock.now - clock.at))
        guard position < length else { return nil }
        if forward { return position + 15000 < length ? position + 15000 : nil }
        return position > 0 ? max(0, position - 15000) : nil
    }
}

private struct SteeringReceipt: Decodable {
    struct Line: Decodable {
        let player: String
        let songId: Int64
        let asked: JamAsk?
    }
    let id: String
    let revision: Int64
    let playing: Line
}

extension DroppedNeedle.LibrarySession {
    // A concurrent request can win the lock even on HTTP 200. Check the receipt,
    // then read back once. The host may already have acted by the second read.
    func steerJam(_ page: JamPage, shown: Jam, jam: Jam, action: JamAction) async throws -> JamPage {
        guard jam.canSteer, shown.canSteer, jam.playerID == shown.playerID,
              let song = jam.upcoming.first?.id, song == shown.upcoming.first?.id,
              (jam.steeringWaitMs ?? 0) == 0 else { throw JamError.changed }
        let command: String
        var target: Int64?
        switch action {
        case .skip(let forward): command = forward ? "next" : "previous"
        case .seek(let forward):
            command = "seek"
            guard let spot = jam.seekTarget(forward: forward) else { throw JamError.changed }
            target = spot
        default: throw JamError.changed
        }
        var body: [String: Any] = ["song_id": song, "does": command]
        if let target { body["position_ms"] = target }
        var call = request("jam/playing/ask")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: body)
        try Task.checkCancellation()
        let response = try await client.fetch(call, 8_388_608)
        try Task.checkCancellation()
        guard response.status == 200, let receipt = try? response.decode(SteeringReceipt.self),
              receipt.id == jam.id, receipt.revision > jam.revision,
              receipt.playing.player == jam.playerID, receipt.playing.songId == song,
              let ask = receipt.playing.asked, ask.songId == song, ask.does == command,
              ask.atMs > (jam.asked?.atMs ?? 0), ask.positionMs == target,
              let result = try await jams(following: page), let next = result.jam,
              next.id == jam.id, next.revision >= receipt.revision else { throw JamError.changed }
        return result
    }
}
