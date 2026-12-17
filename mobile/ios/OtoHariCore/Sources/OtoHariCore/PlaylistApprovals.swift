import Foundation

public struct ApprovalAlbum: Sendable, Equatable, Identifiable {
    public let id, title, artist: String
    public let songs: Int?
}

public struct PlaylistApproval: Sendable, Equatable, Identifiable {
    public let id, title, requester: String
    public let albums: [ApprovalAlbum]
    fileprivate let created, viewer: String
}

public extension DroppedNeedle.LibrarySession {
    func playlistApprovals() async throws -> [PlaylistApproval] {
        guard let viewer = try await requestViewer(), viewer.admin else { throw DNError.denied }
        let reply = try await read("requests/approvals/batches")
        guard let cards = reply["cards"] as? [Row] else { throw DNError.invalidResponse }
        var seen = Set<UUID>()
        return try cards.map { card in
            guard card.text("source") == "playlist", let uuid = UUID(uuidString: card.text("id")),
                  seen.insert(uuid).inserted, let items = card["items"] as? [Row], !items.isEmpty,
                  requestCount(card["waiting"]) == items.count,
                  let title = card["name"] as? String, let requester = card["requester_name"] as? String,
                  !card.text("created_at").isEmpty else { throw DNError.invalidResponse }
            var groups = Set<UUID>()
            let albums = try items.map { row in
                guard let group = UUID(uuidString: row.text("musicbrainz_id")), groups.insert(group).inserted,
                      let name = row["title"] as? String, let artist = row["artist_name"] as? String
                else { throw DNError.invalidResponse }
                let count = requestCount(row["song_count"])
                return ApprovalAlbum(id: row.text("musicbrainz_id"), title: name, artist: artist,
                                     songs: count == 0 ? nil : count)
            }
            return PlaylistApproval(id: card.text("id"), title: title, requester: requester, albums: albums,
                                    created: card.text("created_at"), viewer: viewer.id)
        }
    }

    // Omitted IDs are declined. Revalidate the entire pending set before submitting any selection.
    func decidePlaylist(_ card: PlaylistApproval, approved: Set<String>) async throws {
        let ids = card.albums.map(\.id).filter { approved.contains($0) }
        guard ids.count == approved.count else { throw DNError.invalidResponse }
        let cards = try await playlistApprovals()
        guard cards.contains(card) else { throw RequestChanged() }
        let body = try JSONEncoder().encode(["approve": ids])
        let reply = try await submitRequest("requests/approvals/batches/\(card.id)/decide", body: body)
        guard requestCount(reply["approved"]) == ids.count, requestCount(reply["rejected"]) == card.albums.count - ids.count,
              requestCount(reply["skipped"]) == 0 else { throw RequestChanged() }
    }
}
