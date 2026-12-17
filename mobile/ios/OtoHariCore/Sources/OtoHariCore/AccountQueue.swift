import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// DN has one resume slot per account. Names, playback policy and shuffle history remain local.
public struct AccountQueue: Equatable, Sendable {
    fileprivate let session: UUID
    public let snapshot: QueueSnapshot?
    public let changedAt: Int64
    fileprivate let changedBy: String
}

public enum AccountQueueError: Error { case changed, unconfirmed }

private func queueID(_ value: String) -> Bool {
    validID(value) && !value.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
        value.rangeOfCharacter(from: .controlCharacters) == nil
}

public extension QueueSnapshot {
    var canShareOnDN: Bool {
        windowStart == 0 && next == nil && station == nil && (1...500).contains(tracks.count) && tracks.indices.contains(index) &&
            (0...604800000).contains(offsetMs) && tracks.allSatisfy { queueID($0.id) }
    }
}

public extension DroppedNeedle.LibrarySession {
    func accountQueue() async throws -> AccountQueue? {
        struct Document: Decodable {
            let changedAt, positionMs: Int64
            let changedBy: String
            let currentIndex: Int?
            let tracks: [Track]
        }
        let reply = try await client.fetch(request("me/play-queue"), 8_388_608)
        if [404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let doc = try reply.decode(Document.self)
        guard doc.changedAt >= 0 else { throw DNError.invalidResponse }
        let state: QueueSnapshot?
        if doc.tracks.isEmpty {
            guard doc.currentIndex == nil, doc.positionMs == 0 else { throw DNError.invalidResponse }
            state = nil
        } else {
            guard let index = doc.currentIndex else { throw DNError.invalidResponse }
            let queue = QueueSnapshot(tracks: doc.tracks, index: index, offsetMs: doc.positionMs, repeatMode: 0, next: nil)
            guard queue.canShareOnDN, doc.tracks.allSatisfy({ queueID($0.albumId) }) else { throw DNError.invalidResponse }
            state = queue
        }
        return AccountQueue(session: sessionScope, snapshot: state, changedAt: doc.changedAt, changedBy: doc.changedBy)
    }

    func recheckQueue(_ before: AccountQueue) async throws -> AccountQueue {
        guard before.session == sessionScope, let latest = try await accountQueue(), latest == before else {
            throw AccountQueueError.changed
        }
        return latest
    }

    /// No conditional PUT is available. Recheck first, then verify the receipt and each
    /// occurrence. An uncertain result must never trigger an automatic second save.
    func saveAccountQueue(_ before: AccountQueue, source: QueueSnapshot) async throws -> AccountQueue {
        struct Receipt: Decodable { let changedAt: Int64 }
        guard source.canShareOnDN else { throw DNError.invalidResponse }
        let ids = source.tracks.map(\.id)
        var call = request("me/play-queue")
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: [
            "track_ids": ids, "current_index": source.index, "position_ms": source.offsetMs
        ])
        _ = try await recheckQueue(before)
        try Task.checkCancellation()
        let receipt = try await client.fetch(call, 65536)
        if receipt.status == 409 || receipt.status == 412 { throw AccountQueueError.changed }
        try Task.checkCancellation()
        guard receipt.status == 200, let timestamp = try? receipt.decode(Receipt.self).changedAt, timestamp > 0,
              let latest = try await accountQueue(), latest.changedAt == timestamp, let saved = latest.snapshot,
              saved.index == source.index, saved.offsetMs == source.offsetMs, saved.tracks.map(\.id) == ids else {
            throw AccountQueueError.unconfirmed
        }
        return latest
    }
}
