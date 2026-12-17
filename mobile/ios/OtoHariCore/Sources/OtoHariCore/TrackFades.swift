import Foundation

public struct TrackFades: Equatable, Sendable {
    public static let durations = [0, 500, 2000, 4000, 8000]
    public let input, output: Int

    public init(_ input: Int = 0, _ output: Int = 0) {
        self.input = Self.durations.contains(input) ? input : 0
        self.output = Self.durations.contains(output) ? output : 0
    }
    public var enabled: Bool { input != 0 || output != 0 }
}

public struct FadeProfile: Equatable, Sendable {
    public var defaults = TrackFades()
    public var songs = [String: TrackFades]()
    public init() {}
    public func resolve(_ id: String) -> TrackFades { songs[id] ?? defaults }

    public mutating func set(_ pair: TrackFades?, for id: String?) {
        if let id { songs[id] = pair }
        else { defaults = pair ?? TrackFades() }
    }
}

extension Track {
    /// Require a real track position. Library album IDs also cover compilations with different artists.
    public func continuesAlbum(_ next: Track, shuffled: Bool) -> Bool {
        guard !shuffled, id != next.id, let from = trackNumber, let to = next.trackNumber,
              from > 0, to > 0 else { return false }
        if !albumId.isEmpty && !next.albumId.isEmpty {
            guard albumId == next.albumId else { return false }
        } else {
            guard !albumTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  !artistName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  albumTitle.lowercased() == next.albumTitle.lowercased(),
                  artistName.lowercased() == next.artistName.lowercased() else { return false }
        }
        let disc = discNumber ?? 1, following = next.discNumber ?? 1
        guard disc > 0 && following > 0 else { return false }
        return disc == following && from == to - 1 || disc == following - 1 && to == 1
    }
}
