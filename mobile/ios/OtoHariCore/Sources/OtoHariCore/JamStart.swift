import Foundation

/// Explain a rejected share. Only the account snapshot authorizes starting a Jam.
public func jamQueueHint(songs: Int, radio: Bool, partial: Bool) -> InterfaceLabel {
    if radio { return .jamQueueRadio }
    if songs > 500 { return .jamQueueLarge }
    if partial { return .jamQueuePartial }
    if songs == 0 { return .jamQueueEmpty }
    return .jamQueueUnavailable
}

/// A review never loads the player's queue. DN receives the current occurrence
/// and the remaining songs when changeJam(.start) is explicitly confirmed.
public struct JamStart: Sendable {
    public let name: String
    public let queue: QueueSnapshot
    public let unavailable: Int
    public let truncated: Bool
    public var count: Int { queue.tracks.count - queue.index }
    public var first: Track { queue.tracks[queue.index] }

    public init?(name: String, queue: QueueSnapshot, unavailable: Int = 0, truncated: Bool = false) {
        guard queue.canShareOnDN else { return nil }
        self.name = name
        self.queue = queue
        self.unavailable = unavailable
        self.truncated = truncated
    }

    /// Normal playback can advance the clock while the confirmation is visible.
    public func matches(_ current: QueueSnapshot?) -> Bool {
        guard let current, current.canShareOnDN else { return false }
        return current.index == queue.index && current.tracks.map(\.id) == queue.tracks.map(\.id)
    }
}

public enum JamSourceError: Error { case empty, invalidQueue }

public extension SavedQueues {
    func jamSource(_ item: QueueName) throws -> JamStart {
        guard try info(item.id) == item, let source = JamStart(name: item.name, queue: try load(item.id))
        else { throw JamSourceError.invalidQueue }
        return source
    }
}

public extension DroppedNeedle.LibrarySession {
    func jamSource(_ pin: Pin, layout: HomeLayout = HomeLayout()) async throws -> JamStart {
        guard !offlineOnly else { throw DNError.denied }
        let tracks: [Track]
        let unavailable: Int
        switch pin.kind {
        case .playlist:
            // playablePlaylist may run resolve-sources for the owner. A review is GET-only.
            let reply = try await playlistRequest("GET", [pin.key])
            guard let document = try JSONSerialization.jsonObject(with: reply.data) as? Row,
                  document.text("id") == pin.key, document["is_redacted"] as? Bool != true,
                  let entries = document["tracks"] as? [Row] else { throw DNError.invalidResponse }
            tracks = playlistTracks(document)
            unavailable = entries.count - tracks.count
        case .smart:
            // One extra result distinguishes exactly 500 from a truncated list.
            tracks = try await resolveSmart(id: pin.key, prefixCount: 501)
            unavailable = 0
        case .localSmart:
            guard let list = layout.smart.first(where: { $0.pin.id == pin.id }) else { throw DNError.invalidResponse }
            tracks = try await resolveSmart(rules: list.rules)
            unavailable = 0
        default: throw DNError.invalidResponse
        }
        try Task.checkCancellation()
        guard !tracks.isEmpty else { throw JamSourceError.empty }
        let queue = QueueSnapshot(tracks: Array(tracks.prefix(500)), index: 0, offsetMs: 0, repeatMode: 0, next: nil)
        guard let source = JamStart(name: pin.title, queue: queue, unavailable: unavailable, truncated: tracks.count > 500)
        else { throw JamSourceError.invalidQueue }
        return source
    }
}
