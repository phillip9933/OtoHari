import Foundation

private extension Track {
    var artworkPaths: [String] {
        var result = [String]()
        if let key = coverTile, let path = CollectionArt.path(key) { result.append(path) }
        if validID(albumId) {
            let album = "covers/album/" + albumId
            if result.first != album { result.append(album) }
        }
        return result
    }

    /// A local cache alias only. Never sent to the server.
    var resolvedCoverKey: String { "track-artwork/" + id }
}

public extension DroppedNeedle.LibrarySession {
    func cachedArtwork(_ track: Track) async -> Data? {
        guard let cache = viewedMedia else { return nil }
        for key in track.artworkPaths + [track.resolvedCoverKey] {
            guard !Task.isCancelled else { return nil }
            if let data = await cache.lookup(.artwork, key)?.data { return data }
        }
        return nil
    }

    func cover(_ track: Track, cache: Bool = true) async throws -> Data? {
        try Task.checkCancellation()
        if offlineOnly { return cache ? await cachedArtwork(track) : nil }
        let paths = track.artworkPaths
        for path in paths {
            let group = path == "covers/album/" + track.albumId ? track.seed?.album : nil
            let reply = try await coverImage(path, cache: cache, group: group)
            if reply.status != 404 { return reply.status == 200 ? reply.data : nil }
        }

        // Older playlists can have no art or stale album references. Resolve only
        // on demand, with a single bounded title query and an exact file ID match.
        guard validID(track.id), !track.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        func resolve() async throws -> Reply {
            try Task.checkCancellation()
            guard let row = try await trackDetails(track, constrainAlbum: false) else {
                return Reply(status: 404, data: Data())
            }
            let tile = CollectionArt.trackCover(row.text("cover_url"))
            let album = row.local("album_id").map { "covers/album/" + $0 }
            for case let path? in [tile.flatMap(CollectionArt.path), album] where !paths.contains(path) {
                let reply = try await coverImage(path, cache: false, group: path == album ? RadioSeed(row)?.album : nil)
                if reply.status != 404 { return reply }
            }
            return Reply(status: 404, data: Data())
        }
        let reply = cache ? try await viewed(.artwork, track.resolvedCoverKey, fetch: resolve) : try await resolve()
        return reply.status == 200 ? reply.data : nil
    }

    internal func coverImage(_ path: String, cache: Bool = true, group: String? = nil) async throws -> Reply {
        try Task.checkCancellation()
        let reply = try await image(path, cache: cache, group: group)
        guard reply.status == 202 else { return reply }
        // DN is warming this cover. Retry once without polling the library.
        try await Task.sleep(nanoseconds: 450_000_000)
        try Task.checkCancellation()
        return try await image(path, cache: cache, refresh: true, group: group)
    }
}
