import Foundation

/// A listener-confirmed edit of a complete, mixed queue. Playback may tick while the prompt is open.
public struct OfflineQueueReview: Sendable {
    private let source: QueueSnapshot
    private let generation, occurrence: UUID
    public let result: QueueSnapshot
    public var total: Int { source.tracks.count }

    public init?(_ source: QueueSnapshot, queueID: UUID, token: UUID, ids: Set<String>) {
        guard source.station == nil, source.next == nil, source.windowStart == 0, source.tracks.indices.contains(source.index),
              source.tracks.count <= QueueSnapshot.restoreLimit,
              let subset = source.downloaded(ids), subset.tracks.count < source.tracks.count else { return nil }
        self.source = source
        generation = queueID
        occurrence = token
        result = subset
    }

    public func confirm(_ current: QueueSnapshot, queueID: UUID, token: UUID, ids: Set<String>) -> QueueSnapshot? {
        guard generation == queueID, token == occurrence, current.sameQueue(as: source),
              let subset = current.downloaded(ids), subset.sameQueue(as: result) else { return nil }
        return subset
    }
}

private extension QueueSnapshot {
    func sameQueue(as other: Self) -> Bool {
        index == other.index && repeatMode == other.repeatMode && next == other.next && station == other.station &&
            windowStart == other.windowStart && savedID == other.savedID && order == other.order && tracks == other.tracks
    }
}

/// Persist library metadata and paging state, never a signed request or an AVPlayerItem.
public struct QueueSnapshot: Codable, Equatable, Sendable {
    public static let restoreLimit = 10_000
    public static let maxBytes = 8 * 1024 * 1024
    public static let stationLimit = 5_000
    private static let stationBytes = 2 * 1024 * 1024
    private let version: Int
    public let tracks: [Track]
    public let index, repeatMode, windowStart: Int
    public let offsetMs: Int64
    public let next: QueueContinuation?
    public let order: UpcomingOrder?
    public let station: StationResume?
    public let savedID: UUID?

    public init(tracks: [Track], index: Int, offsetMs: Int64, repeatMode: Int, next: QueueContinuation?, order: UpcomingOrder? = nil,
                station: StationResume? = nil, savedID: UUID? = nil, windowStart: Int = 0) {
        version = 1
        self.tracks = tracks
        self.index = index
        self.offsetMs = offsetMs
        self.repeatMode = repeatMode
        self.next = next
        self.order = order
        self.station = station
        self.savedID = savedID
        self.windowStart = windowStart
    }

    /// Freeze the loaded occurrences for a new local save. Leave live paging and recovery intact.
    public func loadedCopy() -> Self? {
        guard tracks.indices.contains(index), tracks.count <= Self.restoreLimit else { return nil }
        return Self(tracks: tracks, index: index, offsetMs: offsetMs, repeatMode: repeatMode, next: nil, order: order)
    }

    /// Fill only the playing occurrence. The source queue stays unchanged for pending edits and saves.
    public func withPlaybackDuration(trackID: String, seconds: Double) -> Self {
        guard tracks.indices.contains(index), tracks[index].id == trackID,
              tracks[index].durationSeconds == nil, seconds >= 0.001, validDuration(seconds) != nil else { return self }
        var updated = tracks
        updated[index].durationSeconds = seconds
        return Self(tracks: updated, index: index, offsetMs: offsetMs, repeatMode: repeatMode, next: next,
                    order: order, station: station, savedID: savedID, windowStart: windowStart)
    }

    public init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        version = try values.decode(Int.self, forKey: .version)
        tracks = try values.decode([Track].self, forKey: .tracks)
        index = try values.decode(Int.self, forKey: .index)
        offsetMs = try values.decode(Int64.self, forKey: .offsetMs)
        repeatMode = try values.decode(Int.self, forKey: .repeatMode)
        next = try values.decodeIfPresent(QueueContinuation.self, forKey: .next)
        order = try values.decodeIfPresent(UpcomingOrder.self, forKey: .order)
        // A malformed optional station must never discard playable songs or start another feed.
        station = repeatMode == 0 && next == nil && order == nil ? try? values.decode(StationResume.self, forKey: .station) : nil
        savedID = try? values.decode(UUID.self, forKey: .savedID)
        windowStart = try values.decodeIfPresent(Int.self, forKey: .windowStart) ?? 0
    }

    /// Keep the exact occurrence and offset or advance to the next download.
    /// At the end, 1.8 saved queues resume at the last available occurrence.
    /// Filtering a live queue instead wraps to the first remaining song.
    public func downloaded(_ ids: Set<String>, restoringSavedQueue: Bool = false) -> Self? {
        let kept = tracks.indices.filter { ids.contains(tracks[$0].id) }
        guard !kept.isEmpty else { return nil }
        let resume = kept.firstIndex { $0 >= index } ?? (restoringSavedQueue ? kept.count - 1 : 0)
        var subset = order?.kept(kept)
        subset?.consume(through: resume)
        return Self(tracks: kept.map { tracks[$0] }, index: resume, offsetMs: kept[resume] == index ? offsetMs : 0,
                    repeatMode: repeatMode, next: nil, order: subset)
    }

    /// Start a saved queue at an exact occurrence. Reject a stale offline preview instead of silently streaming.
    public func savedStart(_ hit: QueueHit, downloads: Set<String>? = nil) -> Self? {
        guard windowStart == 0, station == nil, next == nil, hit.matches(tracks) else { return nil }
        if let downloads, !tracks.allSatisfy({ downloads.contains($0.id) }) { return nil }
        var ranks = order
        ranks?.consume(through: hit.position)
        return Self(tracks: tracks, index: hit.position, offsetMs: index == hit.position ? offsetMs : 0,
                    repeatMode: repeatMode, next: nil, order: ranks, savedID: savedID)
    }

    private var byteLimit: Int { station == nil ? Self.maxBytes : Self.stationBytes }

    private func valid(named: Bool) -> Bool {
        guard (0...1_000_000_000).contains(windowStart), windowStart == 0 || (!named && station == nil) else { return false }
        return version == 1 && (order?.valid(tracks.count) ?? true) && (!named || next == nil && station == nil && savedID == nil)
            && (station == nil || next == nil && repeatMode == 0 && order == nil)
            && tracks.count <= (station == nil ? Self.restoreLimit : Self.stationLimit) && tracks.indices.contains(index)
            && (0...604800000).contains(offsetMs) && (0...2).contains(repeatMode)
            && (next.map { $0.source?.catalogOnly != true && (1...8192).contains($0.cursor.count) && (0...5).contains($0.filter?.rating ?? 0)
                && ($0.view == nil || (!$0.favorites && !$0.recent && $0.source == nil))
                && ($0.serverOrder == nil || (!$0.shuffle && !$0.recent && $0.source == nil))
                && ($0.account == nil || ($0.account?.valid == true && $0.account?.limit == nil && $0.account?.playlistOrder == nil)) } ?? true)
            && tracks.allSatisfy { validID($0.id) && ($0.albumId.isEmpty || validID($0.albumId)) }
    }

    // The live station may have more played history than the cache can hold.
    // Recovery must preserve the current occurrence and the entire unplayed suffix.
    public func recoveryData() -> Data? {
        guard station != nil, tracks.indices.contains(index) else { return encoded() }
        var history = min(index, Self.stationLimit - (tracks.count - index))
        while history >= 0 {
            let start = index - history
            let state = start == 0 ? self : Self(tracks: Array(tracks.dropFirst(start)), index: history,
                offsetMs: offsetMs, repeatMode: repeatMode, next: next, order: order, station: station, savedID: savedID, windowStart: windowStart)
            if let data = state.encoded() { return data }
            if history == 0 { break }
            history = min(history / 2, 500)
        }
        return nil
    }

    public func encoded() -> Data? { encoded(named: false) }

    func encoded(named: Bool) -> Data? {
        guard valid(named: named) else { return nil }
        if let data = try? JSONEncoder().encode(self), data.count <= byteLimit { return data }
        // File measurements are optional. Preserve the entire queue, including
        // played station history, when the extra tags alone exceed the limit.
        guard tracks.contains(where: { $0.sourceAudio != nil }) else { return nil }
        var original = tracks
        for index in original.indices { original[index].sourceAudio = nil }
        let compact = Self(tracks: original, index: index, offsetMs: offsetMs, repeatMode: repeatMode,
                           next: next, order: order, station: station, savedID: savedID, windowStart: windowStart)
        guard let data = try? JSONEncoder().encode(compact), data.count <= byteLimit else { return nil }
        return data
    }

    public static func decode(_ data: Data) -> Self? { decode(data, named: false) }

    static func decode(_ data: Data, named: Bool) -> Self? {
        guard data.count <= maxBytes, let result = try? JSONDecoder().decode(Self.self, from: data),
              data.count <= result.byteLimit, result.valid(named: named) else { return nil }
        return result
    }
}
