import Foundation
import CoreFoundation

public extension Pin {
    var hasCoverEditor: Bool { kind == .playlist || kind == .smart || kind == .localSmart }
}

public struct PlaylistArtwork: Sendable {
    public static let maxBytes = 5 * 1024 * 1024
    public let pin: Pin
    public let owned: Bool
    public let art: CollectionArt
    public let photo: Data?
    fileprivate let version: Int64
    fileprivate let session: UUID

    public static func identity(owner: String?, pin: Pin?) -> String? {
        guard let owner, !owner.isEmpty, let pin, pin.hasCoverEditor, !pin.key.isEmpty else { return nil }
        return owner + "\0cover:" + pin.id
    }
}

public extension DroppedNeedle.LibrarySession {
    func playlistArtwork(_ pin: Pin) async throws -> PlaylistArtwork {
        let id = pin.key, tile = "playlist:" + pin.key
        guard pin.kind == .playlist, validID(id), CollectionArt.path(tile) != nil else { throw DNError.invalidResponse }
        let data = try await read("playlists/" + id)
        guard data.text("id") == id, let redacted = data["is_redacted"] as? NSNumber,
              CFGetTypeID(redacted) == CFBooleanGetTypeID(), !redacted.boolValue,
              let owner = data["is_owner"] as? NSNumber, CFGetTypeID(owner) == CFBooleanGetTypeID(),
              let version = data["updated_at"] as? NSNumber, CFGetTypeID(version) != CFBooleanGetTypeID(),
              let stamp = Int64(version.stringValue), stamp >= 0,
              !data.text("name").trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let path = data["custom_cover_url"] else { throw DNError.invalidResponse }
        var photo: Data?
        if !(path is NSNull) {
            guard path as? String == "/api/v3/playlists/" + id + "/cover",
                  let bytes = try await artwork(tile), (1...PlaylistArtwork.maxBytes).contains(bytes.count)
            else { throw PlaylistChanged() }
            photo = bytes
        }
        return PlaylistArtwork(pin: Pin(.playlist, id, data.text("name"), pin.detail), owned: owner.boolValue,
                               art: CollectionArt(playlist: data, id: id), photo: photo, version: stamp, session: sessionScope)
    }

    /// The endpoint has no conditional write. Recheck the actual bytes as replacements reuse the URL.
    /// Never repeat an uncertain mutation, even when the subsequent read fails.
    func setPlaylistArtwork(_ before: PlaylistArtwork, png: Data?) async throws -> PlaylistArtwork {
        guard before.session == sessionScope, before.owned,
              png.map({ (1...PlaylistArtwork.maxBytes).contains($0.count) }) ?? (before.photo != nil)
        else { throw DNError.invalidResponse }
        let current = try await playlistArtwork(before.pin)
        guard current.owned, current.version == before.version, current.pin == before.pin,
              current.photo == before.photo else { throw PlaylistChanged() }
        let id = before.pin.key
        let body: Row? = png.map { ["content_type": "image/png", "image_base64": $0.base64EncodedString()] }
        try Task.checkCancellation()
        let result = try await playlistRequest(png == nil ? "DELETE" : "POST", [id, "cover"], body)
        guard result.status == 200, let receipt = try JSONSerialization.jsonObject(with: result.data) as? Row,
              png == nil ? receipt.text("status") == "ok" : receipt.text("cover_url") == "/api/v3/playlists/" + id + "/cover"
        else { throw PlaylistChanged() }
        let verified = try await playlistArtwork(before.pin)
        guard verified.owned, verified.photo == png else { throw PlaylistChanged() }
        return verified
    }
}
