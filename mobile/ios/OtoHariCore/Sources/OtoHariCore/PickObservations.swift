import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public extension WeeklyAlbum {
    func isShown(active: Bool, area: Double, visibleArea: Double) -> Bool {
        weekly && group != nil && active && area.isFinite && area > 0 && visibleArea >= area * 0.5
    }
}

enum PickEvent: String { case shown, opened, sampled }

/// Keep a single probe in flight even across actor suspension. Forget runs after any active write.
actor PickObservations {
    private var unavailable = false
    private var day: Int?
    private var seen = Set<String>()
    private var epoch = 0
    private var busy = false
    private var waiting = [CheckedContinuation<Void, Never>]()

    private func enter() async {
        if busy { await withCheckedContinuation { waiting.append($0) } }
        else { busy = true }
    }

    private func leave() {
        if waiting.isEmpty { busy = false }
        else { waiting.removeFirst().resume() }
    }

    func send(_ id: String, event: PickEvent, today: Int, post: () async throws -> Int) async throws {
        let generation = epoch
        await enter()
        defer { leave() }
        guard !unavailable, generation == epoch, !Task.isCancelled else { return }
        if event == .shown && day == today && seen.contains(id) { return }
        switch try await post() {
        case 404, 405, 501: unavailable = true
        case 200...299 where event == .shown:
            if today != day { seen.removeAll() }
            day = today
            seen.insert(id)
        default: break
        }
    }

    func forget(_ delete: () async throws -> Reply) async throws -> Reply {
        await enter()
        defer { leave() }
        try Task.checkCancellation()
        let reply = try await delete()
        if reply.status == 204 { epoch += 1; seen.removeAll() }
        return reply
    }
}

extension DroppedNeedle.LibrarySession {
    func reportPick(_ album: WeeklyAlbum, event: PickEvent,
                    today: Int = Int(Date().timeIntervalSince1970 / 86400)) async throws {
        guard album.weekly, let id = album.group else { return }
        try await observations.send(id, event: event, today: today) {
            var call = request("discover/picks/events")
            call.httpMethod = "POST"
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONSerialization.data(withJSONObject: ["release_group_mbid": id, "event": event.rawValue])
            return try await client.fetch(call, 65536).status
        }
    }

    public func reportShown(_ album: WeeklyAlbum) async { try? await reportPick(album, event: .shown) }
    public func reportOpened(_ album: WeeklyAlbum) async { try? await reportPick(album, event: .opened) }
    public func reportSample(_ album: WeeklyAlbum) async throws { try await reportPick(album, event: .sampled) }
}
