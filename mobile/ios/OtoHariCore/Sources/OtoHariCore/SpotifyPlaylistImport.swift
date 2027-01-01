import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// The only source of import targets is this listener's DN connection.
/// OtoHari never follows Spotify cover URLs or needs the Spotify token.
package struct SpotifyPlaylistChoice: Identifiable, Equatable, Sendable {
    package enum Operation: Sendable { case create, replace, sync, reconnect }
    fileprivate let session: UUID
    package let id: String
    package let name: String
    package let owner: String?
    package let trackCount: Int?
    package let operation: Operation
    fileprivate let importedID: String?

    package var liked: Bool { id == "liked" }
    package var title: String { name.isEmpty ? "Spotify Playlist" : name }
}

package enum SpotifyImportProblem: Error {
    case notLinked, unavailable, busy, changed, reconnect, unconfirmed
}

private struct SpotifySources: Decodable {
    let playlists: [Entry]
    let likedSongs: Entry

    struct Entry: Decodable {
        let id: String?
        let name: String?
        let owner: String?
        let access: String?
        let trackCount: Int?
        let importedPlaylistId: String?
        let synced: Bool

        private enum CodingKeys: String, CodingKey {
            case id, name, owner, access, trackCount, importedPlaylistId, synced
        }

        init(from decoder: Decoder) throws {
            let fields = try decoder.container(keyedBy: CodingKeys.self)
            id = try fields.decodeIfPresent(String.self, forKey: .id)
            name = try fields.decodeIfPresent(String.self, forKey: .name)
            owner = try fields.decodeIfPresent(String.self, forKey: .owner)
            access = try fields.decodeIfPresent(String.self, forKey: .access)
            trackCount = try fields.decodeIfPresent(Int.self, forKey: .trackCount)
            // An older response omitting the import mapping isn't permission to
            // offer a new import. It could replace an existing hand-edited copy.
            importedPlaylistId = try fields.decode(String?.self, forKey: .importedPlaylistId)
            synced = try fields.decode(Bool.self, forKey: .synced)
        }

        func choice(session: UUID, liked: Bool) throws -> SpotifyPlaylistChoice {
            guard importedPlaylistId.map(validID) ?? true, !synced || importedPlaylistId != nil,
                  (trackCount ?? 0) >= 0 else { throw SpotifyImportProblem.unavailable }
            let sourceID: String
            let sourceName: String
            if liked {
                guard access == "ready" || access == "needs_reconnect" else { throw SpotifyImportProblem.unavailable }
                sourceID = "liked"
                sourceName = "Liked Songs"
            } else {
                guard let id, id != "liked", id.range(of: #"^[A-Za-z0-9_-]{1,64}\z"#, options: .regularExpression) != nil,
                      let name, !name.unicodeScalars.contains(where: { $0.properties.generalCategory == .control }),
                      trackCount != nil
                else { throw SpotifyImportProblem.unavailable }
                sourceID = id
                sourceName = name
            }
            let operation: SpotifyPlaylistChoice.Operation
            if liked && access != "ready" { operation = .reconnect }
            else if synced { operation = .sync }
            else { operation = importedPlaylistId == nil ? .create : .replace }
            return SpotifyPlaylistChoice(session: session, id: sourceID, name: sourceName, owner: owner,
                                         trackCount: trackCount, operation: operation, importedID: importedPlaylistId)
        }
    }
}

extension DroppedNeedle.LibrarySession {
    package func spotifyPlaylistChoices() async throws -> [SpotifyPlaylistChoice] {
        guard !offlineOnly else { throw SpotifyImportProblem.unavailable }
        try Task.checkCancellation()
        let reply = try await client.fetch(request("acquire/spotify/playlists"), 8_388_608)
        try Task.checkCancellation()
        switch reply.status {
        case 401: throw DNError.signedOut
        case 400: throw SpotifyImportProblem.notLinked
        case 429, 502, 503: throw SpotifyImportProblem.busy
        case 200: break
        default: throw SpotifyImportProblem.unavailable
        }
        guard let sources = try? reply.decode(SpotifySources.self) else { throw SpotifyImportProblem.unavailable }
        var rows = [try sources.likedSongs.choice(session: sessionScope, liked: true)]
        var seen = Set<String>()
        for entry in sources.playlists {
            let row = try entry.choice(session: sessionScope, liked: false)
            guard seen.insert(row.id).inserted else { throw SpotifyImportProblem.unavailable }
            rows.append(row)
        }
        return rows
    }

    /// The reply acknowledges a queued job, never that all songs have arrived.
    @discardableResult
    package func queueSpotifyImport(_ choice: SpotifyPlaylistChoice) async throws -> String {
        guard choice.session == sessionScope, !offlineOnly else { throw SpotifyImportProblem.changed }
        guard choice.operation != .reconnect else { throw SpotifyImportProblem.reconnect }
        let current = try await spotifyPlaylistChoices()
        guard current.contains(choice) else { throw SpotifyImportProblem.changed }
        var call: URLRequest
        if choice.liked {
            call = request("acquire/spotify/liked-songs/import")
        } else {
            call = request("acquire/spotify/playlists/\(choice.id)/import")
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONEncoder().encode(["name": choice.name])
        }
        call.httpMethod = "POST"
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65_536)
        try Task.checkCancellation()
        switch reply.status {
        case 401: throw DNError.signedOut
        case 400: throw SpotifyImportProblem.notLinked
        case 403, 404, 405, 501: throw SpotifyImportProblem.unavailable
        case 409 where choice.liked: throw SpotifyImportProblem.reconnect
        case 200: break
        default: throw SpotifyImportProblem.unconfirmed
        }
        struct Receipt: Decodable { let playlistId: String }
        guard let result = try? reply.decode(Receipt.self), validID(result.playlistId),
              choice.importedID == nil || choice.importedID == result.playlistId else {
            throw SpotifyImportProblem.unconfirmed
        }
        return result.playlistId
    }
}
