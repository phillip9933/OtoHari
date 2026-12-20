import Foundation
import OtoHariCore

/// A bounded slice, never the full library or the earlier listening history.
public struct CarQueueRow: Equatable {
    public let title, artist: String
    public let albumId: String
    public let playing: Bool
    private let revision, occurrence: UUID
    private let position: Int
    private let song: String

    public static func rows(_ songs: [Track], index: Int, playing: Bool, revision: UUID,
                            occurrence: UUID, limit: Int) -> [Self] {
        guard songs.indices.contains(index) else { return [] }
        return songs.indices.dropFirst(index).prefix(min(50, max(0, limit))).map { offset in
            let song = songs[offset]
            return Self(title: String(song.title.prefix(256)), artist: String(song.artistName.prefix(256)),
                        albumId: song.albumId, playing: playing && index == offset, revision: revision,
                        occurrence: occurrence, position: offset, song: song.id)
        }
    }

    public func target(in songs: [Track], current: Int, revision: UUID, occurrence: UUID) -> Int? {
        guard self.revision == revision, self.occurrence == occurrence,
              songs.indices.contains(current), position >= current,
              songs.indices.contains(position), songs[position].id == song else { return nil }
        return position
    }
}
