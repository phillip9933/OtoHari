import Foundation

/// Match an occurrence, including repeated songs. Search never changes playback or queue order.
public struct QueueHit: Equatable, Sendable {
    public let position: Int
    private let id: String
    private let windowStart: Int

    public init(_ position: Int, _ track: Track, windowStart: Int = 0) {
        self.windowStart = windowStart
        self.position = position
        self.id = track.id
    }

    // An identical track can occupy this slot after history is trimmed.
    public func matches(_ tracks: [Track], windowStart: Int = 0) -> Bool {
        self.windowStart == windowStart && tracks.indices.contains(position) && tracks[position].id == id
    }
}

public func searchQueue(_ queue: [Track], query: String, windowStart: Int = 0) async throws -> [QueueHit] {
    let text = query.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !text.isEmpty else { return [] }
    if text.first == "#", text.count > 1, text.dropFirst().allSatisfy({ $0.isASCII && $0.isNumber }) {
        guard let absolute = Int(text.dropFirst()), windowStart >= 0, absolute > windowStart else { return [] }
        let number = absolute - windowStart
        guard number <= queue.count else { return [] }
        return [QueueHit(number - 1, queue[number - 1], windowStart: windowStart)]
    }
    let terms = Set(text.split(whereSeparator: { $0.isWhitespace }).map(String.init))
    var hits = [QueueHit]()
    for (i, track) in queue.enumerated() {
        if i % 64 == 0 { try Task.checkCancellation() }
        if terms.allSatisfy({ word in
            track.title.localizedCaseInsensitiveContains(word) || track.artistName.localizedCaseInsensitiveContains(word)
                || track.albumTitle.localizedCaseInsensitiveContains(word) || track.albumArtistName?.localizedCaseInsensitiveContains(word) == true
        }) { hits.append(QueueHit(i, track, windowStart: windowStart)) }
    }
    return hits
}
