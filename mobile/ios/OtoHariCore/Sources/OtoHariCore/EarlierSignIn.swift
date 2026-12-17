import Foundation

/// Only the active phone login is eligible. Keep its destination and proxy together,
/// independent of any values entered on the native sign-in form.
package struct EarlierSignIn: CustomStringConvertible, Sendable {
    // Only the shipping app container can hold 1.8 settings and pins.
    package static func hasLegacyContainer(_ bundleID: String?) -> Bool {
        bundleID == "app.dnmusic.mobile"
    }

    package static var canReadEarlierWebStorage: Bool {
        hasLegacyContainer(Bundle.main.bundleIdentifier)
    }

    package static let key = "capacitor-storage_dn.mobile.session"
    private static let proxyPrefix = "capacitor-storage_dn.mobile.cloudflare."
    package let address, listener: String
    private let owner, token: String
    private let proxyId, proxySecret: String?
    package var usesProxy: Bool { proxyId != nil }
    package var description: String { "Earlier phone sign-in" }

    // Input to the shipping DNOffline folder digest. This is a local preference
    // lookup only, never permission to open downloaded music.
    package var offlineIdentity: Data { Data((address + "\n" + owner).utf8) }

    package static func offlineOnly(index: Data) throws -> Bool {
        struct Index: Decodable {
            struct Options: Decodable { let offlineOnly: Bool }
            let options: Options
        }
        return try JSONDecoder().decode(Index.self, from: index).options.offlineOnly
    }

    private static func unwrap(_ data: Data) throws -> [String: Any] {
        guard (1...65536).contains(data.count) else { throw DNError.invalidResponse }
        let json = try JSONDecoder().decode(String.self, from: data)
        guard let row = try JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any]
        else { throw DNError.invalidResponse }
        return row
    }

    package static func review(read: (String) throws -> Data?) throws -> Self? {
        guard let data = try read(key) else { return nil }
        let row = try unwrap(data)
        let active: [String: Any]
        var pending = [[String: Any]]()
        if row["revocations"] != nil || row["active"] != nil {
            guard let items = row["revocations"] as? [[String: Any]] else { throw DNError.invalidResponse }
            if row["active"] is NSNull { return nil }
            guard let current = row["active"] as? [String: Any] else { throw DNError.invalidResponse }
            active = current
            pending = items
        } else { active = row }
        guard let address = active["serverUrl"] as? String, address.hasPrefix("https://"),
              address.utf8.count <= 2048, address.utf8.allSatisfy({ (33...126).contains($0) }),
              !address.hasSuffix("/"), !address.contains("\\"),
              let token = active["token"] as? String, (1...8192).contains(token.utf8.count),
              token.utf8.allSatisfy({ (33...126).contains($0) }),
              let owner = active["userId"] as? String, validID(owner),
              !owner.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let display = active["displayName"] as? String else { throw DNError.invalidResponse }
        let label = display.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ? owner : display
        guard label.utf16.count <= 512, label.rangeOfCharacter(from: .controlCharacters) == nil else {
            throw DNError.invalidResponse
        }
        let client = try DroppedNeedle(address: address, clientID: "otohari")
        guard client.serverAddress == address else { throw DNError.invalidServer }
        for item in pending {
            guard item["serverUrl"] is String, let queued = item["token"] as? String else { throw DNError.invalidResponse }
            if queued == token { return nil }
        }
        var id, secret: String?
        if let bytes = try read(proxyPrefix + address) {
            let proxy = try unwrap(bytes)
            guard let user = proxy["clientId"] as? String, let password = proxy["clientSecret"] as? String
            else { throw DNError.invalidResponse }
            _ = try client.withProxy(id: user, secret: password)
            id = user
            secret = password
        }
        return Self(address: address, listener: label, owner: owner, token: token, proxyId: id, proxySecret: secret)
    }

    private func recheck(_ read: (String) throws -> Data?) throws {
        guard let current = try Self.review(read: read), current.address == address, current.listener == listener,
              current.owner == owner, current.token == token, current.proxyId == proxyId, current.proxySecret == proxySecret
        else { throw DNError.invalidResponse }
    }

    package func confirm(name: String, read: (String) throws -> Data?) async throws -> DroppedNeedle.LibrarySession {
        try await verify(name: name, read: read, client: DroppedNeedle(address: address, clientID: "otohari"))
    }

    func verify(name: String, read: (String) throws -> Data?, client: DroppedNeedle) async throws -> DroppedNeedle.LibrarySession {
        try Task.checkCancellation()
        guard client.serverAddress == address else { throw DNError.invalidServer }
        try recheck(read)
        var source = client
        if let proxyId, let proxySecret { source = try client.withProxy(id: proxyId, secret: proxySecret) }
        let session = try await source.verifiedToken(token, name: name, owner: owner)
        try recheck(read)
        try Task.checkCancellation()
        return session
    }
}
