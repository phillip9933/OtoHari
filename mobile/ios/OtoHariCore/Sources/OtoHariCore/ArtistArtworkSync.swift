import Foundation

public struct ArtistArtworkProgress: Equatable, Sendable {
    public internal(set) var checked = 0
    public internal(set) var total = 0
    public internal(set) var updated = 0
    public init() {}
}

public enum ArtistArtworkError: Error {
    case cacheDisabled, cacheChanged, offline, repeatedPage
}

private struct ArtworkPage: Decodable {
    struct Artist: Decodable {
        let id: String
        let artistMbid: String?
        let artMissing: Bool?

        var paths: [String] {
            let mosaic = "library/artists/" + id + "/artwork"
            guard let mbid = artistMbid.flatMap(UUID.init(uuidString:)) else {
                return artMissing == true ? [] : [mosaic]
            }
            return artMissing == true ? [mosaic] : ["covers/artist/" + mbid.uuidString.lowercased(), mosaic]
        }
    }
    let items: [Artist]
    let total: Int
    let next: String?
}

private extension ViewedMedia {
    func verifySync(_ policy: DroppedNeedle.NetworkPolicy, _ revision: UUID) throws {
        try Task.checkCancellation()
        guard policy.viewedMedia === self, artworkRevision() == revision else { throw ArtistArtworkError.cacheChanged }
        guard !policy.offlineOnly else { throw ArtistArtworkError.offline }
    }

    // The actor verifies the run and commits the ticket without yielding between them.
    func storeArtist(_ ticket: Ticket, _ data: Data?, policy: DroppedNeedle.NetworkPolicy, revision: UUID) throws -> Bool {
        try verifySync(policy, revision)
        return store(ticket, data)
    }
}

public extension DroppedNeedle.LibrarySession {
    /// Explicit refresh. Use the same cache keys as artistImage and cachedArtwork.
    func syncArtistArtwork(cache: ViewedMedia, progress: @MainActor (ArtistArtworkProgress) -> Void) async throws -> ArtistArtworkProgress {
        try Task.checkCancellation()
        guard viewedMedia === cache else { throw ArtistArtworkError.cacheChanged }
        guard let revision = await cache.artworkRevision() else { throw ArtistArtworkError.cacheDisabled }
        var after: String?
        var cursors = Set<String>()
        var counts = ArtistArtworkProgress()
        repeat {
            try await cache.verifySync(policy, revision)
            var query = [URLQueryItem(name: "limit", value: "100")]
            if let after { query.append(URLQueryItem(name: "after", value: after)) }
            let response = try await client.fetch(request("library/artists", query: query), 8_388_608)
            try await cache.verifySync(policy, revision)
            if response.status == 401 { throw DNError.signedOut }
            guard response.status == 200 else { throw DNError.invalidResponse }
            let page = try response.decode(ArtworkPage.self)
            guard page.total >= 0, page.items.count <= 100, page.total >= counts.checked,
                  page.items.count <= page.total - counts.checked else { throw DNError.invalidResponse }
            after = page.next.flatMap { $0.isEmpty ? nil : $0 }
            if let after {
                guard after.utf8.count <= 4096 else { throw DNError.invalidResponse }
                guard cursors.insert(after).inserted else { throw ArtistArtworkError.repeatedPage }
                guard !page.items.isEmpty else { throw DNError.invalidResponse }
            }
            counts.total = page.total
            await progress(counts)
            for artist in page.items {
                try await cache.verifySync(policy, revision)
                guard validID(artist.id), artist.id.utf8.count <= 256 else { throw DNError.invalidResponse }
                for path in artist.paths {
                    guard let ticket = await cache.lookup(.artwork, path, readExisting: false) else {
                        throw ArtistArtworkError.cacheChanged
                    }
                    try await cache.verifySync(policy, revision)
                    let reply = try await image(path, cache: false, refresh: true)
                    try await cache.verifySync(policy, revision)
                    if reply.status == 401 { throw DNError.signedOut }
                    if reply.status == 202 { continue }
                    if reply.status == 404 {
                        _ = try await cache.storeArtist(ticket, nil, policy: policy, revision: revision)
                        continue
                    }
                    guard reply.status == 200, ViewedKind.artwork.accepts(reply.data) else { throw DNError.invalidResponse }
                    if try await cache.storeArtist(ticket, reply.data, policy: policy, revision: revision) {
                        counts.updated += 1
                    }
                    break
                }
                counts.checked += 1
                await progress(counts)
            }
        } while after != nil
        try await cache.verifySync(policy, revision)
        return counts
    }
}
