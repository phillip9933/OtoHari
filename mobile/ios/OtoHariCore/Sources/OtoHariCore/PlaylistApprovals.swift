import Foundation

public struct ApprovalAlbum: Sendable, Equatable, Identifiable {
    public let id, title, artist: String
    public let songs: Int?
    fileprivate var askedAt: String? = nil
}

public struct PlaylistApproval: Sendable, Equatable, Identifiable {
    public let id, title, requester: String
    public let albums: [ApprovalAlbum]
    fileprivate let created, viewer: String
    fileprivate var libraryUser: String? = nil
}

public extension DroppedNeedle.LibrarySession {
    func playlistApprovals() async throws -> [PlaylistApproval] {
        guard let viewer = try await requestViewer(), viewer.admin else { throw DNError.denied }
        let reply = try await read("requests/approvals/batches")
        guard let cards = reply["cards"] as? [Row] else { throw DNError.invalidResponse }
        var seen = Set<UUID>()
        let playlists = try cards.map { card in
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
        var users = Set<String>()
        let adds = try (reply["library_adds"] as? [Row] ?? []).map { card -> PlaylistApproval in
            let user = card.text("user_id")
            guard validID(user), card.text("id") == "adds:" + user, users.insert(user).inserted,
                  let items = card["items"] as? [Row], !items.isEmpty,
                  items.count == requestCount(card["waiting"]) else { throw DNError.invalidResponse }
            var seen = Set<String>()
            let albums = try items.map { row -> ApprovalAlbum in
                guard let id = row.local("album_id"), seen.insert(id).inserted, !row.text("asked_at").isEmpty
                else { throw DNError.invalidResponse }
                return ApprovalAlbum(id: id, title: row.text("title"), artist: row.text("artist_name"),
                                     songs: nil, askedAt: row.text("asked_at"))
            }
            return PlaylistApproval(id: card.text("id"), title: "Add from the server", requester: card.text("requester_name"),
                                    albums: albums, created: card.text("created_at"), viewer: viewer.id, libraryUser: user)
        }
        return playlists + adds
    }

    // Omitted IDs are declined. Revalidate the entire pending set before submitting any selection.
    func decidePlaylist(_ card: PlaylistApproval, approved: Set<String>) async throws {
        let ids = card.albums.map(\.id).filter { approved.contains($0) }
        guard ids.count == approved.count else { throw DNError.invalidResponse }
        let cards = try await playlistApprovals()
        guard cards.contains(card) else { throw RequestChanged() }
        let reply: Row
        if let user = card.libraryUser {
            let rejected = card.albums.map(\.id).filter { !approved.contains($0) }
            let body = try JSONEncoder().encode(["approve_ids": ids, "reject_ids": rejected])
            reply = try await submitRequest("requests/approvals/library-adds/\(user)/decide", body: body)
        } else {
            let body = try JSONEncoder().encode(["approve": ids])
            reply = try await submitRequest("requests/approvals/batches/\(card.id)/decide", body: body)
        }
        guard requestCount(reply["approved"]) == ids.count, requestCount(reply["rejected"]) == card.albums.count - ids.count,
              requestCount(reply["skipped"]) == 0 else { throw RequestChanged() }
    }
}
