import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public extension Array where Element == Pin {
    func playlistDestinations(recent: String?) -> [Pin] {
        sorted { left, right in
            if (left.key == recent) != (right.key == recent) { return left.key == recent }
            let order = left.title.localizedStandardCompare(right.title)
            return order == .orderedSame ? left.key < right.key : order == .orderedAscending
        }
    }
}

/// Row IDs (not file IDs) identify occurrences, including songs unavailable on this device.
public struct PlaylistEntry: Decodable, Equatable, Sendable, Identifiable {
    public let id, trackName, artistName, albumName, sourceType: String
    public let position: Int
    let trackSourceId, libraryFileId, albumId, recordingMbid: String?
}

public struct PlaylistDocument: Equatable, Sendable {
    public let pin: Pin
    public let entries: [PlaylistEntry]
    public let canEdit, canRename, canDelete, canShare, canLeave: Bool
    private let updated: Int64?
    private let kind, origin: String?

    fileprivate init(_ reply: Reply) throws {
        let value = try reply.decode(PlaylistResponse.self)
        let header = value.header
        guard !header.isRedacted, let p = header.pin, value.trackCount == value.tracks.count else { throw DNError.invalidResponse }
        var ids = Set<String>()
        for (position, row) in value.tracks.enumerated() {
            guard row.position == position, validID(row.id), ids.insert(row.id).inserted else { throw DNError.invalidResponse }
        }
        pin = p
        entries = value.tracks
        updated = header.updatedAt
        kind = header.kind
        origin = header.sourceRef
        let allowed = header.ordinary && (header.updatedAt ?? -1) >= 0 && header.isOwner != nil
        canEdit = allowed && header.canEdit == true
        canRename = allowed && header.isOwner == true
        canDelete = allowed && header.canDelete == true
        canShare = header.isOwner == true && header.isPublic != nil
        canLeave = header.isOwner == false && header.isPublic == false && header.canDelete == false
    }
}

private struct PlaylistHeader: Decodable {
    let id: String
    let name, ownerName, kind, sourceRef: String?
    let isRedacted: Bool
    let canEdit, canDelete, isOwner, isPublic: Bool?
    let updatedAt: Int64?
    private struct Rotation: Decodable {}
    private let rotation: Rotation?
    var pin: Pin? {
        guard !isRedacted, validID(id), let name, !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return nil }
        return Pin(.playlist, id, name, ownerName ?? "")
    }
    var ordinary: Bool {
        (kind == "own" || kind == "imported") && rotation == nil &&
            !["personal-mix:", "discover-list:", "otohari-year:"].contains { sourceRef?.hasPrefix($0) == true }
    }
}

private struct PlaylistResponse: Decodable {
    let header: PlaylistHeader
    let tracks: [PlaylistEntry]
    let trackCount: Int
    enum Keys: String, CodingKey { case tracks, trackCount }
    init(from decoder: Decoder) throws {
        header = try PlaylistHeader(from: decoder)
        let values = try decoder.container(keyedBy: Keys.self)
        tracks = try values.decode([PlaylistEntry].self, forKey: .tracks)
        trackCount = try values.decode(Int.self, forKey: .trackCount)
    }
}

public extension PlaylistDocument {
    /// Availability filters hide every copy of a file together. Only offer removal
    /// for an exact match with the document's playable occurrences.
    func visibleEntries(order: [PlaylistSlot]?, tracks: [Track], visible: [Track]) -> [String]? {
        guard canEdit, !visible.isEmpty, order == nil || order?.count == entries.count else { return nil }
        let ids = Set(visible.map(\.id))
        var result = [String]()
        var index = 0
        for (position, row) in entries.enumerated() {
            if let slot = order?[position] {
                guard case let .playable(queueIndex) = slot else { continue }
                guard queueIndex == index else { return nil }
            }
            guard tracks.indices.contains(index) else { return nil }
            let file = tracks[index].id
            index += 1
            if ids.contains(file) {
                guard visible.indices.contains(result.count), visible[result.count].id == file else { return nil }
                result.append(row.id)
            }
        }
        return index == tracks.count && result.count == visible.count ? result : nil
    }
}

public struct PlaylistChanged: Error {
    public init() {}
}
public enum PlaylistChange: Sendable {
    case addRecording(CatalogRecording)
    case removeRows([String])
    case move(String, to: Int), remove(String), append([Track]), rename(String), delete
}

private func playlistName(_ name: String) throws -> String {
    let value = name.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !value.isEmpty, value.rangeOfCharacter(from: .controlCharacters) == nil else { throw DNError.invalidResponse }
    return value
}

internal extension Track {
    func playlistInput() throws -> Row {
        guard validID(id), albumId.isEmpty || validID(albumId) else { throw DNError.invalidResponse }
        func text(_ field: String, _ fallback: String) -> String {
            let value = field.trimmingCharacters(in: .whitespacesAndNewlines)
            return value.isEmpty ? fallback : value
        }
        var row: Row = ["track_name": text(title, "Untitled track"), "artist_name": text(artistName, "Unknown artist"),
                        "album_name": text(albumTitle, "Unknown album"), "track_source_id": id,
                        "source_type": "local", "available_sources": ["local"]]
        if !albumId.isEmpty { row["album_id"] = albumId }
        if let path = CollectionArt.path(artworkKey) { row["cover_url"] = "/api/v3/" + path }
        if let durationSeconds { row["duration"] = durationSeconds }
        if let trackNumber, trackNumber > 0, trackNumber <= Int32.max { row["track_number"] = trackNumber }
        if let discNumber, discNumber > 0, discNumber <= Int32.max { row["disc_number"] = discNumber }
        return row
    }
}

public extension DroppedNeedle.LibrarySession {
    internal func playlistRequest(_ method: String, _ parts: [String], _ body: Row? = nil) async throws -> Reply {
        guard parts.allSatisfy(validID) else { throw DNError.invalidResponse }
        var call = request((["playlists"] + parts).joined(separator: "/"))
        call.httpMethod = method
        if let body {
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        if [409, 412].contains(reply.status) { throw PlaylistChanged() }
        guard [200, 201].contains(reply.status) else { throw DNError.invalidResponse }
        return reply
    }

    func editablePlaylists() async throws -> [Pin] {
        struct ListResponse: Decodable { let playlists: [PlaylistHeader] }
        let result = try await playlistRequest("GET", []).decode(ListResponse.self)
        return result.playlists.compactMap { $0.canEdit == true && $0.ordinary ? $0.pin : nil }
    }

    func playlistDetail(_ id: String) async throws -> PlaylistDocument {
        try await checkedPlaylist(id).document
    }

    private func checkedPlaylist(_ id: String) async throws -> (document: PlaylistDocument, reply: Reply) {
        let reply = try await playlistRequest("GET", [id])
        let model = try PlaylistDocument(reply)
        guard model.pin.key == id else { throw DNError.invalidResponse }
        return (model, reply)
    }

    func createPlaylist(_ name: String) async throws -> PlaylistDocument {
        let title = try playlistName(name)
        let model = try await PlaylistDocument(playlistRequest("POST", [], ["name": title]))
        guard model.pin.title == title, model.canRename, model.entries.isEmpty else { throw DNError.invalidResponse }
        return model
    }

    /// Check row identity and order as well as whole-second timestamps. v3 has no atomic
    /// revision condition. Only send a targeted edit, then reconcile it without resending.
    func changePlaylist(_ before: PlaylistDocument, change: PlaylistChange) async throws -> PlaylistDocument? {
        try await applyPlaylistChange(before, change: change)?.document
    }

    /// Rebuild playable rows and editing handles from the same confirmed DN response.
    /// A second load here could resolve sources or race another edit.
    func changePlaylistPage(_ before: PlaylistDocument, change: PlaylistChange) async throws -> BrowsePage? {
        guard !offlineOnly else { throw DNError.denied }
        guard let result = try await applyPlaylistChange(before, change: change) else { return nil }
        guard let row = try JSONSerialization.jsonObject(with: result.reply.data) as? Row else { throw DNError.invalidResponse }
        return BrowsePage(playlistPage(row), playlistDocument: result.document)
    }

    private func applyPlaylistChange(_ before: PlaylistDocument, change: PlaylistChange) async throws
        -> (document: PlaylistDocument, reply: Reply)? {
        struct Status: Decodable { let status: String; let actualPosition: Int?; let removed: Int? }
        let id = before.pin.key
        var expected = before.entries.map { $0.id }
        guard try await playlistDetail(id) == before else { throw PlaylistChanged() }
        switch change {
        case .delete:
            guard before.canDelete else { throw DNError.denied }
            let result = try await playlistRequest("DELETE", [id]).decode(Status.self)
            guard result.status == "ok" else { throw DNError.invalidResponse }
            return nil
        case let .rename(name):
            guard before.canRename else { throw DNError.denied }
            let title = try playlistName(name)
            let reply = try await playlistRequest("PUT", [id], ["name": title])
            let renamed = try PlaylistDocument(reply)
            guard renamed.pin.key == id, renamed.pin.title == title, renamed.entries == before.entries else { throw PlaylistChanged() }
            return (renamed, reply)
        case let .move(row, to):
            guard before.canEdit, let index = expected.firstIndex(of: row), expected.indices.contains(to) else { throw DNError.denied }
            expected.remove(at: index)
            expected.insert(row, at: to)
            let result = try await playlistRequest("PATCH", [id, "tracks", "reorder"], ["track_id": row, "new_position": to]).decode(Status.self)
            guard result.status == "ok", result.actualPosition == to else { throw PlaylistChanged() }
        case let .remove(row):
            guard before.canEdit, let index = expected.firstIndex(of: row) else { throw DNError.denied }
            expected.remove(at: index)
            let result = try await playlistRequest("DELETE", [id, "tracks", row]).decode(Status.self)
            guard result.status == "ok" else { throw DNError.invalidResponse }
        case let .removeRows(rows):
            let ids = Set(rows)
            guard before.canEdit, !rows.isEmpty, ids.count == rows.count, ids.isSubset(of: Set(expected)) else {
                throw DNError.denied
            }
            expected.removeAll { ids.contains($0) }
            let reply = try await playlistRequest("POST", [id, "tracks", "remove"], ["track_ids": rows])
            let result = try reply.decode(Status.self)
            guard result.status == "ok", result.removed == rows.count else { throw PlaylistChanged() }
        case let .addRecording(song):
            struct AddedRecording: Decodable {
                struct Item: Decodable { let id, recordingMbid: String }
                let tracks: [Item]
            }
            guard before.canEdit, song.owner == sessionScope else { throw DNError.denied }
            let reply = try await playlistRequest("POST", [id, "tracks"], ["tracks": [song.playlistInput]])
            let rows = try reply.decode(AddedRecording.self).tracks
            guard rows.count == 1, let row = rows.first, row.recordingMbid.lowercased() == song.id,
                  validID(row.id) else { throw PlaylistChanged() }
            expected.append(row.id)
        case let .append(songs):
            struct Added: Decodable { let tracks: [PlaylistEntry] }
            guard before.canEdit, !songs.isEmpty else { throw DNError.denied }
            let result = try await playlistRequest("POST", [id, "tracks"], ["tracks": try songs.map { try $0.playlistInput() }]).decode(Added.self)
            guard result.tracks.count == songs.count else { throw PlaylistChanged() }
            for (row, song) in zip(result.tracks, songs) {
                guard row.sourceType == "local", row.trackSourceId == song.id else { throw PlaylistChanged() }
                expected.append(row.id)
            }
        }
        let actual = try await checkedPlaylist(id)
        guard actual.document.entries.map({ $0.id }) == expected else { throw PlaylistChanged() }
        return actual
    }
}

extension DroppedNeedle.LibrarySession {
    /// DN can link an imported row after its album arrives. Only play IDs from the refreshed document.
    func playablePlaylist(_ id: String, automatic: Bool = false) async throws -> TrackPage {
        try await playlistContent(id, automatic: automatic, editing: false).tracks
    }

    func playlistForDisplay(_ id: String) async throws -> BrowsePage {
        let result = try await playlistContent(id, automatic: false, editing: !offlineOnly)
        return BrowsePage(result.tracks, playlistDocument: result.document)
    }

    private func playlistContent(_ id: String, automatic: Bool, editing: Bool) async throws
        -> (tracks: TrackPage, document: PlaylistDocument?) {
        func load() async throws -> (Row, Reply) {
            let reply = try await playlistRequest("GET", [id])
            guard let row = try JSONSerialization.jsonObject(with: reply.data) as? Row,
                  row.text("id") == id, row["is_redacted"] as? Bool != true else { throw DNError.invalidResponse }
            if automatic {
                guard row["is_owner"] is Bool, try PlaylistDocument(reply).pin.key == id else { throw DNError.invalidResponse }
            }
            return (row, reply)
        }
        let (original, reply) = try await load()
        var detail = original
        // Older servers can still play rows without stable IDs. Never offer edits on a partial document.
        var document = editing ? try? PlaylistDocument(reply) : nil
        let unresolved = original.rows("tracks").contains {
            $0.albumPlace != .waiting && $0.text("source_type").isEmpty && $0.text("library_file_id").isEmpty && !$0.text("album_id").isEmpty
        }
        if original["is_owner"] as? Bool == true, unresolved {
            do {
                let before = try document ?? PlaylistDocument(reply)
                let response = try await playlistRequest("POST", [id, "resolve-sources"], [:])
                guard let data = try JSONSerialization.jsonObject(with: response.data) as? Row,
                      let sources = data["sources"] as? [String: [String]],
                      before.entries.allSatisfy({ sources[$0.id] != nil }) else { throw DNError.invalidResponse }
                let linked = Set(before.entries.filter {
                    $0.sourceType.isEmpty && sources[$0.id]?.contains("local") == true
                }.map(\.id))
                if !linked.isEmpty {
                    let (fresh, refreshed) = try await load()
                    let after = try PlaylistDocument(refreshed)
                    let confirmed = fresh.rows("tracks").filter { linked.contains($0.text("id")) }
                    let playable = confirmed.filter { $0.albumPlace != .waiting }
                    guard fresh["is_owner"] as? Bool == true, before.entries.map(\.id) == after.entries.map(\.id),
                          confirmed.count == linked.count, playlistTracks(["tracks": playable]).count == playable.count else { throw PlaylistChanged() }
                    detail = fresh
                    if editing { document = after }
                }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch { try Task.checkCancellation(); if automatic { throw error } }
        }
        return (playlistPage(detail), document)
    }
}
