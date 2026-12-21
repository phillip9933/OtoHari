import Foundation
import CoreFoundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// A recording can be requested or stored as an unresolved row. Only DN can assign a local file.
public struct CatalogRecording: Sendable {
    let owner: UUID
    public let id: String
    public let title, artist: String
    public let canRequest: Bool
    private let album, group, release, credit: String?
    private let seconds: Int?

    // A new Daily Mix recording carries a release group, never a specific edition or file duration.
    init(mixOwner: UUID, recording: UUID, title: String, artist: String, album: String, group: String?, credit: UUID?) {
        owner = mixOwner
        id = recording.uuidString.lowercased()
        self.title = title
        self.artist = artist
        self.album = album.isEmpty ? nil : album
        self.group = group
        self.credit = credit?.uuidString.lowercased()
        release = nil
        seconds = nil
        canRequest = true
    }

    // Edition tracks identify an exact recording. DN checks ownership and request permissions on intake.
    init?(song: EditionSong, release: String, title: String, artist: String, album: String) {
        guard let source = song.source, source.release == release, let recording = song.recording else { return nil }
        owner = source.owner
        id = recording
        self.title = title
        self.artist = artist
        self.album = album.isEmpty ? nil : album
        group = source.group
        self.release = release
        credit = nil
        seconds = source.seconds
        canRequest = true
    }

    init?(_ row: Row, owner: UUID, title: String, artist: String) {
        guard row.text("kind") == "track", row["track"] == nil || row["track"] is NSNull,
              row["id"] == nil || row["id"] is NSNull,
              let local = row["in_library"] as? NSNumber, CFGetTypeID(local) == CFBooleanGetTypeID(), !local.boolValue,
              let info = row["remote_track"] as? Row, let recording = UUID(uuidString: row.text("musicbrainz_id"))
        else { return nil }
        self.owner = owner
        id = recording.uuidString.lowercased()
        self.title = title
        self.artist = artist
        let requested = row["requested"] as? NSNumber
        canRequest = requested.map { CFGetTypeID($0) == CFBooleanGetTypeID() && !$0.boolValue } ?? false
        let name = info.text("album_title").trimmingCharacters(in: .whitespacesAndNewlines)
        album = name.isEmpty ? nil : name
        group = UUID(uuidString: info.text("release_group_mbid"))?.uuidString.lowercased()
        release = UUID(uuidString: info.text("release_mbid"))?.uuidString.lowercased()
        credit = UUID(uuidString: info.text("artist_mbid"))?.uuidString.lowercased()
        seconds = (info["duration_seconds"] as? Int).flatMap { (1...604800).contains($0) ? $0 : nil }
    }

    var intake: Row {
        var value: Row = ["recording_mbid": id, "track_title": title, "artist_name": artist]
        value["album_title"] = album
        value["release_group_mbid"] = group
        value["release_mbid"] = release
        value["artist_mbid"] = credit
        value["duration_seconds"] = seconds
        return value
    }

    var playlistInput: Row {
        var value: Row = ["recording_mbid": id, "track_name": title, "artist_name": artist,
                          "album_name": album ?? "Unknown Album", "source_type": ""]
        value["album_id"] = group
        value["duration"] = seconds
        return value
    }
}

public extension DroppedNeedle.LibrarySession {
    func requestRecording(_ song: CatalogRecording) async throws -> String {
        guard song.owner == sessionScope, song.canRequest else { throw DNError.denied }
        var call = request("requests/tracks")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONSerialization.data(withJSONObject: song.intake)
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        switch reply.status {
        case 401: throw DNError.signedOut
        case 409: return "Already in your library. Refresh to check."
        case 403: return "This account can’t request songs."
        case 404, 405, 501: return "This server doesn’t support song requests."
        case 202:
            struct Receipt: Decodable { let status: String; let place: String? }
            let receipt = try reply.decode(Receipt.self)
            switch receipt.status {
            case "imported": return AlbumPlace(rawValue: receipt.place ?? "")?.receipt("Requested") ?? "Requested"
            case "awaiting_approval": return "Awaiting approval"
            case "queued", "pending", "downloading": return "Requested"
            default: throw DNError.invalidResponse
            }
        default: throw DNError.invalidResponse
        }
    }
}
