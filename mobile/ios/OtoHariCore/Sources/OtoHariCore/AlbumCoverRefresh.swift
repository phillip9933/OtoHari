import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct AlbumCoverTarget: Sendable {
    fileprivate let scope: UUID
    fileprivate let admin: String
    fileprivate let pin: Pin
    fileprivate let profile: AlbumProfile
}

private struct CoverOutcome: Decodable {
    let outcome: String
    let coverHash: String?
    let hasLocalArt, preferLocalCoverArt: Bool
}

public extension DroppedNeedle.LibrarySession {
    func albumCoverTarget(_ pin: Pin, profile: AlbumProfile) async throws -> AlbumCoverTarget? {
        guard pin.kind == .album, profile.group != nil || profile.release != nil, !offlineOnly else { return nil }
        let user = try await read("me")
        guard user.text("role") == "admin", !user.text("id").isEmpty else { return nil }
        return AlbumCoverTarget(scope: sessionScope, admin: user.text("id"), pin: pin, profile: profile)
    }

    func refreshAlbumCover(_ target: AlbumCoverTarget) async throws -> String {
        guard sessionScope == target.scope, try await albumCoverTarget(target.pin, profile: target.profile)?.admin == target.admin
        else { throw RequestChanged() }
        let latest = try await albumProfile(target.pin)
        guard latest.group == target.profile.group, latest.release == target.profile.release else { throw RequestChanged() }
        var call = request("covers/refresh")
        call.httpMethod = "POST"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["local_album_id": target.pin.key])
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 65536)
        if [404, 405, 501].contains(reply.status) { return "DN couldn’t find this album or doesn’t support cover refresh." }
        guard reply.status == 200 else { throw RequestChanged() }
        let result = try reply.decode(CoverOutcome.self)
        switch result.outcome {
        case "unlinked": return "This album isn’t linked to MusicBrainz."
        case "missing": return "No front cover found in Cover Art Archive."
        case "unavailable": return "Cover Art Archive is unavailable. Try again later."
        case "found":
            guard let hash = result.coverHash, hash.utf8.count == 64, hash.allSatisfy({ $0.isHexDigit })
            else { throw DNError.invalidResponse }
            // Fetch DN’s preferred image, which may still be local, into this account’s cache.
            let cover = try await image("covers/album/" + target.pin.key, refresh: true)
            if cover.status != 200 { return "DN refreshed the cover but the image couldn’t be loaded." }
            if result.hasLocalArt && result.preferLocalCoverArt { return "Archive cover refreshed. DN still prefers local artwork." }
            return "Album cover refreshed."
        default: throw DNError.invalidResponse
        }
    }
}
