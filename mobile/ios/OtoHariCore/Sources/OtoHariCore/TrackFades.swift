import Foundation

public struct TrackFades: Equatable, Sendable {
    public static let durations = [0, 500, 2000, 4000, 8000]
    public let input, output: Int
    /// Keep the time pickers visible even when both custom times are zero.
    public let custom: Bool

    public init(_ input: Int = 0, _ output: Int = 0, custom: Bool = false) {
        self.input = Self.durations.contains(input) ? input : 0
        self.output = Self.durations.contains(output) ? output : 0
        self.custom = custom || self.input != 0 || self.output != 0
    }
    public var enabled: Bool { input != 0 || output != 0 }
}

public enum SongTransition: CaseIterable, Hashable, Sendable {
    case inherit, off, custom

    public init(_ rule: TrackFades?) {
        guard let rule else { self = .inherit; return }
        self = rule.custom ? .custom : .off
    }

    public func rule(_ current: TrackFades) -> TrackFades? {
        switch self {
        case .inherit: return nil
        case .off: return TrackFades()
        case .custom: return TrackFades(current.input, current.output, custom: true)
        }
    }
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
        if !albumId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !next.albumId.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            guard albumId == next.albumId else { return false }
        } else {
            // Different release groups can share both title and artist.
            if let group = seed?.album, let other = next.seed?.album,
               group.lowercased() != other.lowercased() { return false }
            // As in 1.8, a guest credit does not break a continuous album.
            func credit(_ track: Track) -> String {
                let name = track.albumArtistName?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
                return name.isEmpty ? track.artistName.trimmingCharacters(in: .whitespacesAndNewlines) : name
            }
            let artist = credit(self)
            guard !albumTitle.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, !artist.isEmpty,
                  albumTitle.lowercased() == next.albumTitle.lowercased(),
                  artist.lowercased() == credit(next).lowercased() else { return false }
        }
        let disc = discNumber ?? 1, following = next.discNumber ?? 1
        guard disc > 0 && following > 0 else { return false }
        return disc == following && from == to - 1 || disc == following - 1 && to == 1
    }
}
