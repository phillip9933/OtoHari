import Foundation

public enum TrackLink: String, Sendable {
    case artist = "View artist", album = "View album"

    public func target(_ track: Track) -> Pin? {
        if self == .album { return validID(track.albumId) ? track.albumPin : nil }
        let name = track.artistName.trimmingCharacters(in: .whitespacesAndNewlines)
        // Do not send guest tracks to a compilation artist.
        let fallback = track.albumArtistName?.trimmingCharacters(in: .whitespacesAndNewlines) == name ? track.albumArtistId : nil
        guard !name.isEmpty, let id = track.artistId ?? fallback, validID(id),
              !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return Pin(.artist, id, name, radioID: track.seed?.artist)
    }
}

public extension DroppedNeedle.LibrarySession {
    func resolveLink(_ track: Track, link: TrackLink) async throws -> Pin? {
        if let target = link.target(track) { return target }
        // Playlist and station entries can lack library IDs. Require the same file and known album.
        guard let row = try await trackDetails(track), track.albumId.isEmpty || row.local("album_id") == track.albumId,
              row.local("album_id") != nil else { return nil }
        let decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        return link.target(try decoder.decode(Track.self, from: JSONSerialization.data(withJSONObject: row)))
    }
}
