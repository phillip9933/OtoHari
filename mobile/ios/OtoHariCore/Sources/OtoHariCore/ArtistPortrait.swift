import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum ArtistPortrait {
    public static let maxBytes = 12 * 1024 * 1024
    public static let side = 1024

    public static func valid(width: Int, height: Int) -> Bool {
        (1...8192).contains(width) && (1...8192).contains(height) && width * height <= 20_000_000
    }

    /// The listener profile is already server-scoped. Hash the complete value before using it on disk.
    public static func identity(owner: String?, artist: Pin?, tile: String?) -> String? {
        guard let owner, !owner.isEmpty else { return nil }
        let local = artist?.kind == .artist ? artist : nil
        let remote = local?.radioID ?? tile.flatMap { $0.hasPrefix("artist:") ? String($0.dropFirst(7)) : nil }
        if let remote, let id = UUID(uuidString: remote) {
            return owner + "\0mb:" + id.uuidString.lowercased()
        }
        guard let local, !local.key.isEmpty else { return nil }
        return owner + "\0local:" + local.key
    }
}

public extension Pick {
    /// A name-only download group does not identify a particular artist.
    var savedArtist: Pin? {
        guard pin.kind == .artist, !pin.key.hasPrefix("name:") else { return nil }
        let id = pin.key.hasPrefix("id:") ? String(pin.key.dropFirst(3)) : pin.key
        guard !id.isEmpty else { return nil }
        let credit = tracks.first { $0.artistId == id && $0.seed?.artist != nil }
        return Pin(.artist, id, pin.title, radioID: pin.radioID ?? credit?.seed?.artist)
    }
}

public struct PortraitLink: Sendable {
    let url: URL

    init?(_ raw: String) {
        guard raw.utf8.count <= 4096, raw.hasPrefix("https://upload.wikimedia.org/"),
              !raw.contains("\\"), raw.rangeOfCharacter(from: .controlCharacters) == nil,
              let url = URL(string: raw), url.scheme == "https", url.host == "upload.wikimedia.org",
              url.fragment == nil, url.user == nil, url.password == nil, url.port == nil else { return nil }
        self.url = url
    }
}

public extension DroppedNeedle.LibrarySession {
    func linkedPortrait(_ link: PortraitLink) async throws -> Data {
        // Use the cookie-free, no-redirect transport without DN authentication or a referrer.
        let reply = try await client.fetch(URLRequest(url: link.url), ArtistPortrait.maxBytes)
        guard reply.status == 200, !reply.data.isEmpty, reply.data.count <= ArtistPortrait.maxBytes
        else { throw DNError.invalidResponse }
        return reply.data
    }
}
