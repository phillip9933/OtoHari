import Foundation

public struct ApprovalItem: Sendable, Equatable, Identifiable {
    public let id, title, artist: String
    public let songs: Int?
    public var partialAdd: Bool { askedAt != nil && songs != nil }
    fileprivate var askedAt: String? = nil
    public fileprivate(set) var albumTitle: String? = nil
    fileprivate var releaseGroup: String? = nil
}

public struct PlaylistApproval: Sendable, Equatable, Identifiable {
    public let id, title, requester: String
    public let items: [ApprovalItem]
    fileprivate let created, viewer: String
    fileprivate var libraryUser: String? = nil
    public fileprivate(set) var tracks = false
    fileprivate var source = "playlist"
}

public extension DroppedNeedle.LibrarySession {
    func playlistApprovals() async throws -> [PlaylistApproval] {
        guard let viewer = try await requestViewer(), viewer.admin else { throw DNError.denied }
        return try await playlistApprovalCards(for: viewer)
    }

    internal func playlistApprovalCards(for viewer: RequestViewer) async throws -> [PlaylistApproval] {
        guard viewer.admin else { throw DNError.denied }
        let reply = try await read("requests/approvals/batches")
        guard let cards = reply["cards"] as? [Row] else { throw DNError.invalidResponse }
        var seen = Set<UUID>()
        let playlists = try cards.map { card in
            let source = card.text("source")
            // Before DN added song cards, every batch was for albums.
            let kind = card["request_kind"] == nil ? "album" : card.text("request_kind")
            guard ["playlist", "import", "discover"].contains(source), ["album", "track"].contains(kind),
                  let uuid = UUID(uuidString: card.text("id")),
                  seen.insert(uuid).inserted, let items = card["items"] as? [Row], !items.isEmpty,
                  requestCount(card["waiting"]) == items.count,
                  let title = card["name"] as? String, let requester = card["requester_name"] as? String,
                  !card.text("created_at").isEmpty else { throw DNError.invalidResponse }
            var decisions = Set<UUID>()
            let pending = try items.map { row in
                guard let key = UUID(uuidString: row.text("musicbrainz_id")), decisions.insert(key).inserted,
                      let name = row["title"] as? String, let artist = row["artist_name"] as? String
                else { throw DNError.invalidResponse }
                // The group is only context. A song decision always sends the recording ID.
                let group = row["release_group_mbid"] as? String
                if kind == "track" {
                    guard let group, UUID(uuidString: group) != nil else { throw DNError.invalidResponse }
                } else {
                    guard (row["release_group_mbid"] == nil || UUID(uuidString: group ?? "") == key),
                          row["album_title"] == nil || row["album_title"] is NSNull else { throw DNError.invalidResponse }
                }
                let count = kind == "track" ? nil : requestCount(row["song_count"])
                let album = row.text("album_title")
                return ApprovalItem(id: row.text("musicbrainz_id"), title: name, artist: artist,
                                    songs: count == 0 ? nil : count, albumTitle: album.isEmpty ? nil : album,
                                    releaseGroup: group)
            }
            return PlaylistApproval(id: card.text("id"), title: title, requester: requester, items: pending,
                                    created: card.text("created_at"), viewer: viewer.id, tracks: kind == "track", source: source)
        }
        var users = Set<String>()
        let adds = try (reply["library_adds"] as? [Row] ?? []).map { card -> PlaylistApproval in
            let user = card.text("user_id")
            guard validID(user), card.text("id") == "adds:" + user, users.insert(user).inserted,
                  let items = card["items"] as? [Row], !items.isEmpty,
                  items.count == requestCount(card["waiting"]) else { throw DNError.invalidResponse }
            var seen = Set<String>()
            let albums = try items.map { row -> ApprovalItem in
                let count = requestCount(row["songs"])
                guard row["songs"] == nil || row["songs"] is NSNull || (count ?? 0) > 0,
                      let id = row.local("album_id"), seen.insert(id).inserted, !row.text("asked_at").isEmpty
                else { throw DNError.invalidResponse }
                return ApprovalItem(id: id, title: row.text("title"), artist: row.text("artist_name"),
                                     songs: count, askedAt: row.text("asked_at"))
            }
            return PlaylistApproval(id: card.text("id"), title: "Add from the server", requester: card.text("requester_name"),
                                    items: albums, created: card.text("created_at"), viewer: viewer.id, libraryUser: user)
        }
        return playlists + adds
    }

    // Omitted IDs are declined. Revalidate the entire pending set before submitting any selection.
    func decidePlaylist(_ card: PlaylistApproval, approved: Set<String>) async throws {
        let ids = card.items.map(\.id).filter { approved.contains($0) }
        guard ids.count == approved.count else { throw DNError.invalidResponse }
        let cards = try await playlistApprovals()
        guard cards.contains(card) else { throw RequestChanged() }
        let reply: Row
        if let user = card.libraryUser {
            let rejected = card.items.map(\.id).filter { !approved.contains($0) }
            let body = try JSONEncoder().encode(["approve_ids": ids, "reject_ids": rejected])
            reply = try await submitRequest("requests/approvals/library-adds/\(user)/decide", body: body)
        } else {
            let body = try JSONEncoder().encode(["approve": ids])
            reply = try await submitRequest("requests/approvals/batches/\(card.id)/decide", body: body)
        }
        guard requestCount(reply["approved"]) == ids.count, requestCount(reply["rejected"]) == card.items.count - ids.count,
              requestCount(reply["skipped"]) == 0 else { throw RequestChanged() }
    }
}

// A pending batch counts as one approval. Its tracks/albums also appear in the
// flat list on some servers. Library additions are independent album decisions.
func approvalAlertKeys(_ cards: [PlaylistApproval], singles: [AlertRow]) -> Set<String> {
    var grouped = Set<String>(), keys = Set<String>()
    for card in cards {
        if let user = card.libraryUser {
            for item in card.items {
                if let asked = item.askedAt { keys.insert("add:\(user):\(item.id):\(asked)") }
            }
        } else {
            keys.insert("card:" + card.id.lowercased())
            for item in card.items { grouped.insert((card.tracks ? "track:" : "album:") + item.id.lowercased()) }
        }
    }
    for row in singles where !grouped.contains(row.key) { keys.insert(row.key + ":\(row.requested_at)") }
    return keys
}
