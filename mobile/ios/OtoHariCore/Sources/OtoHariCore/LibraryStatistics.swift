import Foundation

/// DN totals cover the library. Favorites and play counts belong to the caller.
public struct LibraryStatistics: Decodable, Sendable {
    public let totalArtists, totalAlbums, totalTracks, totalSizeBytes: Int64
    public let favoriteArtists, favoriteAlbums, favoriteTracks: Int64
    public let formatBreakdown: [String: Int64]
    public let yourPlays, losslessTracks: Int64?
}

extension DroppedNeedle.LibrarySession {
    public func libraryStatistics() async throws -> LibraryStatistics {
        guard !offlineOnly else { throw DNError.invalidResponse }
        let reply = try await client.fetch(request("library/stats"), 8_388_608)
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let row = try reply.decode(LibraryStatistics.self)
        let totals: [Int64] = [row.totalArtists, row.totalAlbums, row.totalTracks, row.totalSizeBytes,
                      row.favoriteArtists, row.favoriteAlbums, row.favoriteTracks,
                      row.yourPlays ?? 0, row.losslessTracks ?? 0]
        guard totals.allSatisfy({ $0 >= 0 }), row.formatBreakdown.values.allSatisfy({ $0 >= 0 })
        else { throw DNError.invalidResponse }
        return row
    }
}
