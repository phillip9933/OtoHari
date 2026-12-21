import Foundation

/// Resolve duplicates against the live queue when placement is confirmed.
public func unqueuedMixTracks(_ batch: [Track], queue: [Track], limit: Int? = nil) -> [Track] {
    var queued = Set(queue.map(\.id))
    var fresh = [Track]()
    for track in batch {
        if let limit, fresh.count >= limit { break }
        if queued.insert(track.id).inserted { fresh.append(track) }
    }
    return fresh
}

public enum SoundPattern: String, CaseIterable, Sendable {
    // Raw values are persistent station identifiers, independent of the display language.
    case close, trail, drift, artists, twofer, albums, detour, deepCuts, contrast

    var followsLastTrack: Bool { self == .trail || self == .drift }

    public var label: String {
        switch self {
        case .close: return "Stay close"
        case .trail: return "Sound trail"
        case .drift: return "Slow drift"
        case .artists: return "Artist rotation"
        case .twofer: return "Artist twofers"
        case .albums: return "Album tour"
        case .detour: return "Artist detour"
        case .deepCuts: return "Deep cuts"
        case .contrast: return "Near and far"
        }
    }

    public var hint: String {
        switch self {
        case .close: return "Start with the closest matches."
        case .trail: return "Follow the last song’s sound every three tracks."
        case .drift: return "Follow each song’s sound one step at a time for a gradual mood shift."
        case .artists: return "Take one match per artist before returning to the same artist."
        case .twofer: return "Play two matching songs from each artist before rotating."
        case .albums: return "Pick one song from each album."
        case .detour: return "Explore other artists with a similar sound."
        case .deepCuts: return "Skip the most obvious matches and dig deeper into the sound."
        case .contrast: return "Alternate close matches with more distant ones."
        }
    }
}

private extension String {
    var normalName: String {
        precomposedStringWithCompatibilityMapping.split(whereSeparator: { $0.isWhitespace }).joined(separator: " ").lowercased()
    }
}

// A missing edition ID can match by artist and title, but two known editions stay distinct.
private struct AlbumTour {
    var ids = Set<String>(), names = Set<[String]>(), unknown = Set<[String]>()

    mutating func visit(_ track: Track) -> Bool {
        let id = track.albumId.trimmingCharacters(in: .whitespacesAndNewlines)
        let name = [track.artistName.normalName, track.albumTitle.normalName]
        let firstName = !name.contains("") && names.insert(name).inserted
        if !id.isEmpty { return ids.insert(id).inserted && !unknown.contains(name) }
        if firstName { unknown.insert(name) }
        return firstName
    }
}

func neighbours(_ pattern: SoundPattern, seed: Track, queue: [Track],
                find: (String) async throws -> [Track]) async throws -> [Track] {
    let artist = seed.artistName.normalName
    if pattern == .detour && artist.isEmpty { return [] }
    var seen = Set(queue.map { $0.id })
    seen.insert(seed.id)
    var batch = [Track]()
    var anchor = seed
    let hops: Int
    switch pattern {
    case .trail: hops = 4
    case .drift: hops = 6
    default: hops = 1
    }
    for _ in 0..<hops {
        try Task.checkCancellation()
        let matches = try await find(anchor.id)
        try Task.checkCancellation()
        var distinct = Set<String>()
        let fresh = matches.filter { !seen.contains($0.id) && distinct.insert($0.id).inserted }
        switch pattern {
        case .close: return Array(fresh.prefix(12))
        case .trail:
            let leg = fresh.prefix(3)
            guard let last = leg.last else { return batch }
            anchor = last
            batch += leg
            seen.formUnion(leg.map { $0.id })
        case .drift:
            guard let next = fresh.first else { return batch }
            anchor = next
            batch.append(next)
            seen.insert(next.id)
        case .artists:
            var turns = [String: Int]()
            let ranked = fresh.map { song -> (Int, Track) in
                let key = song.artistName.normalName
                let turn = turns[key, default: 0]
                turns[key] = turn + 1
                return (turn, song)
            }
            return ranked.sorted { $0.0 < $1.0 }.prefix(12).map { $0.1 }
        case .twofer:
            var turns = [String: Int]()
            var firstSeen = [String: Int]()
            let ranked = fresh.enumerated().map { idx, song -> ((Int, Int, Int), Track) in
                let key = song.artistName.normalName
                let first = firstSeen[key] ?? { firstSeen[key] = idx; return idx }()
                let turn = turns[key, default: 0]
                turns[key] = turn + 1
                return ((turn / 2, first, turn), song)
            }
            return ranked.sorted { $0.0 < $1.0 }.prefix(12).map { $0.1 }
        case .albums:
            var tour = AlbumTour()
            _ = tour.visit(seed)
            for song in queue { _ = tour.visit(song) }
            return Array(fresh.filter { tour.visit($0) }.prefix(12))
        case .detour:
            return Array(fresh.filter {
                let name = $0.artistName.normalName
                return !name.isEmpty && name != artist
            }.prefix(12))
        case .deepCuts:
            let skip = fresh.count > 4 ? min(fresh.count / 3, fresh.count - 4) : 0
            return Array(fresh.dropFirst(skip).prefix(12))
        case .contrast:
            var left = 0, right = fresh.count - 1
            while left <= right && batch.count < 12 {
                if (seen.count + batch.count) % 2 == 1 { batch.append(fresh[left]); left += 1 }
                else { batch.append(fresh[right]); right -= 1 }
            }
            return batch
        }
    }
    return batch
}
