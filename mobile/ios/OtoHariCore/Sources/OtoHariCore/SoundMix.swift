import Foundation

/// Resolve duplicates against the live queue when placement is confirmed.
public func unqueuedMixTracks(_ batch: [Track], queue: [Track]) -> [Track] {
    var queued = Set(queue.map(\.id))
    return batch.filter { queued.insert($0.id).inserted }
}

public enum SoundPattern: String, CaseIterable, Sendable {
    // Raw values are persistent station identifiers, independent of the display language.
    case close, trail, artists, albums, detour, contrast

    public var label: String {
        switch self {
        case .close: return "Stay close"
        case .trail: return "Sound trail"
        case .artists: return "Artist rotation"
        case .albums: return "Album tour"
        case .detour: return "Artist detour"
        case .contrast: return "Near and far"
        }
    }

    public var hint: String {
        switch self {
        case .close: return "Start with the closest matches."
        case .trail: return "Follow the last song’s sound every three tracks."
        case .artists: return "Take one match per artist before returning to the same artist."
        case .albums: return "Pick one song from each album."
        case .detour: return "Explore other artists with a similar sound."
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
    for _ in 0..<(pattern == .trail ? 4 : 1) {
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
        case .artists:
            var turns = [String: Int]()
            let ranked = fresh.map { song -> (Int, Track) in
                let key = song.artistName.normalName
                let turn = turns[key, default: 0]
                turns[key] = turn + 1
                return (turn, song)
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
