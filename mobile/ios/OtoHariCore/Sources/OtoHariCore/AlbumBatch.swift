import Foundation

// Shared by every copy of the same confirmation, including a recreated sheet.
actor AlbumConfirmation {
    private var consumed = false
    func claim() -> Bool {
        guard !consumed else { return false }
        consumed = true
        return true
    }
}

/// A review belongs to one login, even if two servers use identical album IDs.
public struct AlbumBatch: Sendable {
    fileprivate let confirmation = AlbumConfirmation()
    let policy: DroppedNeedle.NetworkPolicy
    let access: LibraryAccess
    public let selected: Int
    public let before: AlbumPlace
    public let rows: [Entry]
    public struct Entry: Equatable, Identifiable, Sendable {
        public let id, title, artist: String
        public let place: AlbumPlace
        public let tracks, expected, mine: Int?
        let revision: Int64?
        public var partial: Bool {
            guard let expected, let tracks else { return false }
            return expected > tracks
        }
    }
    public var needsApproval: Bool { access.restricted }
}

public struct AlbumChanges: Equatable, Sendable {
    public let added, waiting, unavailable, removalRequested: Int
    public internal(set) var undo: AlbumUndo? = nil
}

extension DroppedNeedle.LibrarySession {
    private func albumEntries(_ ids: [String]) async throws -> [AlbumBatch.Entry] {
        // Keep display order even if the server finishes reads out of order.
        var rows = [AlbumBatch.Entry]()
        for start in stride(from: 0, to: ids.count, by: 4) {
            try Task.checkCancellation()
            let part = try await withThrowingTaskGroup(of: (Int, AlbumBatch.Entry?).self) { group in
                for index in start..<min(start + 4, ids.count) {
                    let key = ids[index]
                    group.addTask {
                        let row = try await read("library/albums", component: key)
                        guard row.text("id") == key, let place = row.albumPlace else { throw DNError.invalidResponse }
                        guard place != .missing else { return (index, nil) }
                        guard !row.text("title").isEmpty else { throw DNError.invalidResponse }
                        return (index, AlbumBatch.Entry(id: key, title: row.text("title"), artist: row.text("artist_name"), place: place,
                            tracks: row["track_count"] as? Int, expected: row["expected_track_count"] as? Int,
                            mine: row["mine_track_count"] as? Int, revision: row["listing_revision"] as? Int64))
                    }
                }
                var ordered = [(Int, AlbumBatch.Entry?)]()
                for try await pair in group { ordered.append(pair) }
                return ordered.sorted { $0.0 < $1.0 }.compactMap { $0.1 }
            }
            rows += part
        }
        return rows
    }

    public func reviewAlbums(_ selected: [Pin]) async throws -> [AlbumBatch] {
        let ids = selected.map(\.key)
        guard !offlineOnly, (1...100).contains(ids.count),
              selected.allSatisfy({ $0.kind == .album && validID($0.key) }),
              Set(ids.map { $0.lowercased() }).count == ids.count else { throw DNError.invalidResponse }
        guard let access = libraryAccess, try await refreshAccess() == access else { throw RequestChanged() }
        let entries = try await albumEntries(ids)
        return [AlbumPlace.server, .yours, .waiting].compactMap { place in
            let group = entries.filter { $0.place == place }
            guard !group.isEmpty else { return nil }
            return AlbumBatch(policy: policy, access: access, selected: ids.count, before: place, rows: group)
        }
    }

    public func applyAlbums(_ review: AlbumBatch) async throws -> AlbumChanges {
        let ids = review.rows.map(\.id)
        guard policy === review.policy, !offlineOnly, (1...100).contains(ids.count),
              try await refreshAccess() == review.access, try await albumEntries(ids) == review.rows,
              await review.confirmation.claim(), !offlineOnly, libraryAccess == review.access else { throw RequestChanged() }
        let add = review.before == .server
        var call = request("me/library/albums")
        call.httpMethod = add ? "POST" : "DELETE"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["album_ids": ids])
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if !add { return try removalResult(reply, ids: ids, access: review.access, before: review.before) }
        guard reply.status == 200, let result = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let items = result["albums"] as? [Row], items.count == ids.count else { throw DNError.invalidResponse }
        let places = try zip(ids, items).map { key, item -> AlbumPlace in
            guard item.text("id").lowercased() == key.lowercased(), let place = item.albumPlace,
                  place != .server else { throw DNError.invalidResponse }
            return place
        }
        return AlbumChanges(added: places.filter { $0 == .yours }.count, waiting: places.filter { $0 == .waiting }.count,
                            unavailable: places.filter { $0 == .missing }.count, removalRequested: 0)
    }
}

// For a whole album track_ids are exclusions. For a partial one they are inclusions.
private struct RemovedAlbum: Codable, Sendable {
    let album_id: String
    let whole: Bool
    let track_ids: [String]
}

public final class AlbumUndo: Sendable, Equatable {
    fileprivate let policy: DroppedNeedle.NetworkPolicy
    fileprivate let access: LibraryAccess
    fileprivate let ids: [String]
    fileprivate let body: Data
    fileprivate let confirmation = AlbumConfirmation()
    public static func == (lhs: AlbumUndo, rhs: AlbumUndo) -> Bool { lhs === rhs }

    fileprivate init(_ policy: DroppedNeedle.NetworkPolicy, access: LibraryAccess, albums: [RemovedAlbum]) throws {
        self.policy = policy
        self.access = access
        ids = albums.map(\.album_id)
        body = try JSONEncoder().encode(["albums": albums])
    }
}

extension DroppedNeedle.LibrarySession {
    func removalResult(_ reply: Reply, ids: [String], access: LibraryAccess, before: AlbumPlace) throws -> AlbumChanges {
        let accepted = AlbumChanges(added: 0, waiting: 0, unavailable: 0, removalRequested: ids.count)
        if reply.status == 204 { return accepted }
        struct Receipt: Decodable { let removed: [RemovedAlbum] }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let removed = try JSONDecoder().decode(Receipt.self, from: reply.data).removed
        let known = Set(ids.map { $0.lowercased() })
        var seen = Set<String>()
        for row in removed {
            let id = row.album_id.lowercased()
            guard known.contains(id), seen.insert(id).inserted,
                  row.track_ids.allSatisfy(validID), Set(row.track_ids).count == row.track_ids.count
            else { throw DNError.invalidResponse }
        }
        // Cancelling an ask can legitimately return no holdings.
        if before == .waiting { return accepted }
        guard !removed.isEmpty else { throw RequestChanged() }
        var result = AlbumChanges(added: 0, waiting: 0, unavailable: ids.count - removed.count, removalRequested: removed.count)
        if !access.restricted { result.undo = try AlbumUndo(policy, access: access, albums: removed) }
        return result
    }

    public func restoreAlbums(_ undo: AlbumUndo) async throws {
        guard policy === undo.policy, !offlineOnly, try await refreshAccess() == undo.access else { throw RequestChanged() }
        let check = try await albumEntries(undo.ids)
        guard check.count == undo.ids.count, check.allSatisfy({ $0.place == .server }),
              !offlineOnly, libraryAccess == undo.access, await undo.confirmation.claim() else { throw RequestChanged() }
        var call = request("me/library/restore")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = undo.body
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        guard reply.status == 200, let result = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let items = result["albums"] as? [Row], items.count == undo.ids.count,
              zip(undo.ids, items).allSatisfy({ $0.1.text("id") == $0.0 && $0.1.albumPlace == .yours })
        else { throw RequestChanged() }
    }
}
