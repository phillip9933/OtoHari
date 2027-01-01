import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// A confirmation belongs to one listener and a reviewed snapshot of the playlist.
public struct MissingPlaylistReview: Sendable {
    let owner: UUID
    let document: PlaylistDocument
    public let albums: Int
    public let rows: [Entry]
    public let songs: Int
    public let checkingSongs: Bool
    public let songNotice: String?

    public struct Entry: Equatable, Sendable, Identifiable {
        public let entry: PlaylistEntry
        let status: String
        public var id: String { entry.id }
        public var canAskAlbum: Bool { status == "requestable" }
        public var canAskSong: Bool { canAskAlbum || status == "album_in_library" }
        public var label: String {
            switch status {
            case "requestable": return "Available to request"
            case "album_in_library": return "Album in library"
            case "no_album_yet": return "No album found"
            case "finding_album": return "Finding album…"
            case "awaiting_approval": return "Awaiting approval"
            case "downloading": return "Downloading"
            case "awaiting_review": return "Awaiting review"
            case "rejected": return "Rejected"
            case "queued": return "Queued"
            default: return "Unavailable"
            }
        }
    }
}

public struct PlaylistAsk: Sendable {
    let review: MissingPlaylistReview
    public let row: MissingPlaylistReview.Entry?
    public let song: Bool
    let key = UUID().uuidString
    public var bulkSongs: Bool { song && row == nil }
    public var songCount: Int { review.songs }

    public init?(_ review: MissingPlaylistReview, row: MissingPlaylistReview.Entry? = nil, song: Bool = false) {
        guard !review.checkingSongs else { return nil }
        if let row {
            guard review.rows.contains(row), (song ? row.canAskSong : row.canAskAlbum) else { return nil }
        } else if (song ? review.songs : review.albums) < 1 { return nil }
        self.review = review
        self.row = row
        self.song = song
    }
}

private struct PlaylistRequestState: Decodable {
    struct Entry: Decodable { let entryId, state: String }
    let entries: [Entry]
    let requestableAlbums: Int
    let requestableSongs: Int?
    struct SongJob: Decodable {
        let state: String
        let reason: String?
        let resolved, total: Int?
    }
    let trackRequestJob: SongJob?
}

private struct PlaylistReceipt: Decodable {
    let unresolved: Int?
    let added: Int?
    let requested, inLibrary, alreadyRequested, rejectedBefore, overQuota, overCap: Int
    let needsApproval: Bool
}

public extension DroppedNeedle.LibrarySession {
    func reviewPlaylistRequests(_ id: String) async throws -> MissingPlaylistReview? {
        let doc = try await playlistDetail(id)
        guard doc.canEdit || doc.canRename else { return nil }
        try Task.checkCancellation()
        let reply = try await client.fetch(request("playlists/\(id)/request-state"), 8_388_608)
        if [403, 404, 405, 501].contains(reply.status) { return nil }
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let state = try reply.decode(PlaylistRequestState.self)
        var states = [String: String]()
        for row in state.entries {
            guard validID(row.entryId), states.updateValue(row.state, forKey: row.entryId) == nil
            else { throw PlaylistChanged() }
        }
        let rows = try doc.entries.compactMap { entry -> MissingPlaylistReview.Entry? in
            guard let status = states[entry.id] else { return nil }
            guard entry.sourceType.isEmpty, (entry.libraryFileId ?? "").isEmpty else { throw PlaylistChanged() }
            return MissingPlaylistReview.Entry(entry: entry, status: status)
        }
        guard rows.count == states.count, (0...rows.filter(\.canAskAlbum).count).contains(state.requestableAlbums)
        else { throw PlaylistChanged() }
        // Older DN servers only advertise album batches and individual songs.
        let songs = state.requestableSongs ?? 0
        guard (0...rows.filter(\.canAskSong).count).contains(songs) else { throw PlaylistChanged() }
        var notice: String?
        if let job = state.trackRequestJob {
            switch job.state {
            case "running":
                guard let total = job.total, let resolved = job.resolved, resolved >= 0, resolved <= total
                else { throw PlaylistChanged() }
                notice = "Checked \(resolved) of \(total) songs. Refresh to see progress."
            case "failed":
                switch job.reason {
                case "unavailable": notice = "Couldn’t reach MusicBrainz to check the songs. Try later."
                case "storage_full": notice = "Not enough storage for the requested songs."
                case "quota_exceeded": notice = "Your request quota is full."
                default: notice = "Couldn’t finish checking the songs."
                }
            default: throw PlaylistChanged()
            }
        }
        return MissingPlaylistReview(owner: sessionScope, document: doc, albums: state.requestableAlbums, rows: rows,
                                     songs: songs, checkingSongs: state.trackRequestJob?.state == "running", songNotice: notice)
    }

    func requestMissing(_ ask: PlaylistAsk) async throws -> String {
        let before = ask.review
        let id = before.document.pin.key
        guard sessionScope == before.owner, let now = try await reviewPlaylistRequests(id),
              now.document == before.document, now.albums == before.albums, now.rows == before.rows,
              !now.checkingSongs, now.songs == before.songs, now.songNotice == before.songNotice
        else { throw PlaylistChanged() }
        var call: URLRequest
        if ask.song, let entry = ask.row?.id {
            call = request("playlists/\(id)/tracks/\(entry)/request-song")
        } else {
            let route = ask.bulkSongs ? "request-tracks" : "request-missing"
            call = request("playlists/\(id)/\(route)")
            var body = ["idempotency_key": ask.key]
            body["entry_id"] = ask.row?.id
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        call.httpMethod = "POST"
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        switch reply.status {
        case 403: return "DN could not accept the request. Check permissions and storage."
        case 409 where ask.bulkSongs: return "DN is already checking songs for this playlist. Refresh to see progress."
        case 400, 404, 409: throw PlaylistChanged()
        case 429: return "Your request quota is full."
        case 202: break
        default: throw DNError.invalidResponse
        }
        if ask.song && !ask.bulkSongs {
            struct Song: Decodable { let status: String; let place: String? }
            let receipt = try reply.decode(Song.self)
            switch receipt.status {
            case "imported": return AlbumPlace(rawValue: receipt.place ?? "")?.receipt("Song requested") ?? "Song requested"
            case "awaiting_approval": return "Song awaiting approval"
            case "queued", "pending", "downloading": return "Song requested"
            default: throw DNError.invalidResponse
            }
        }
        if ask.bulkSongs {
            struct Batch: Decodable { let state: String; let total: Int? }
            let batch = try reply.decode(Batch.self)
            switch batch.state {
            case "queued":
                guard let total = batch.total, total >= 0 else { throw DNError.invalidResponse }
                return "DN is checking songs (\(total)). Refresh to see progress."
            case "completed": break
            default: throw DNError.invalidResponse
            }
        }
        let result = try reply.decode(PlaylistReceipt.self)
        guard result.requested >= 0 else { throw DNError.invalidResponse }
        let unit = ask.bulkSongs ? "song" : "album"
        var messages = [result.requested == 1 ? "1 \(unit) requested" : "\(result.requested) \(unit)s requested"]
        if ask.bulkSongs {
            guard let unresolved = result.unresolved, unresolved >= 0 else { throw DNError.invalidResponse }
            if unresolved > 0 { messages.append("\(unresolved) unmatched") }
        }
        if let added = result.added, added > 0 { messages.append("\(added) added") }
        if result.requested > 0 && result.needsApproval { messages.append("Awaiting approval") }
        for (count, label) in [(result.inLibrary, "in library"), (result.alreadyRequested, "already requested"),
                               (result.rejectedBefore, "previously rejected"), (result.overQuota, "over quota"),
                               (result.overCap, "over the 200-\(unit) limit")] {
            guard count >= 0 else { throw DNError.invalidResponse }
            if count > 0 { messages.append("\(count) \(label)") }
        }
        return messages.joined(separator: " · ")
    }
}
