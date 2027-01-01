import Foundation

// Ephemeral dialog state. The six digits are never part of the link.
public struct JamDoor: Equatable, Sendable, CustomStringConvertible, CustomDebugStringConvertible {
    public let qr, code: String?
    public let waiting, restricted: Bool
    public var description: String { "JamDoor" }
    public var debugDescription: String { description }

    fileprivate init(qr: String? = nil, code: String? = nil, waiting: Bool = false, restricted: Bool = false) {
        self.qr = qr
        self.code = code
        self.waiting = waiting
        self.restricted = restricted
    }
}
public enum DoorChange { case issue, disable }

extension DroppedNeedle.LibrarySession {
    private func readDoor(_ id: String, method: String = "GET") async throws -> JamDoor {
        struct Door: Decodable {
            struct Link: Decodable { let code, path: String; let guestsWait: Bool }
            let link: Link?
            enum CodingKeys: CodingKey { case link }
            init(from decoder: Decoder) throws {
                let doc = try decoder.container(keyedBy: CodingKeys.self)
                link = try doc.decode(Link?.self, forKey: .link)
            }
        }
        var call = request("jam/guests")
        call.httpMethod = method
        let reply = try await client.fetch(call, 16_384)
        if method == "GET" && reply.status == 403 { return JamDoor(restricted: true) }
        guard reply.status == 200 else { throw JamError.changed }
        guard let link = try reply.decode(Door.self).link else { return JamDoor() }
        let prefix = "/share/jam/\(id)?sig="
        let signature = link.path.dropFirst(prefix.count)
        guard link.code.utf8.count == 6, link.code.utf8.allSatisfy({ (48...57).contains($0) }),
              id.allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "_" || $0 == "-") }),
              link.path.hasPrefix(prefix), signature.utf8.count == 32,
              signature.utf8.allSatisfy({ (48...57).contains($0) || (97...102).contains($0) })
        else { throw JamError.changed }
        // Preserve the approved HTTPS base and any reverse proxy path.
        return JamDoor(qr: client.serverAddress + link.path, code: link.code, waiting: link.guestsWait)
    }

    /// Deciding whether to show the shortcut must not request a guest code.
    public func canManageJamGuests(_ page: JamPage) -> Bool {
        page.session == sessionScope && page.jam?.host == true && !offlineOnly
    }

    public func guestDoor(_ page: JamPage, change: DoorChange? = nil, expected: JamDoor? = nil) async throws -> JamDoor {
        guard canManageJamGuests(page), let jam = page.jam else { throw JamError.changed }
        let before = try await readDoor(jam.id)
        guard let change else { return before }
        // A code rotation may leave the Jam revision unchanged.
        guard let expected, before == expected, let latest = try await jams(following: page)?.jam,
              latest.host, latest.id == jam.id, latest.revision == jam.revision, !offlineOnly else { throw JamError.changed }
        try Task.checkCancellation()
        switch change {
        case .issue:
            guard !before.restricted else { throw JamError.changed }
            let issued = try await readDoor(jam.id, method: "POST")
            guard issued.code != nil, try await readDoor(jam.id) == issued else { throw JamError.changed }
            return issued
        case .disable:
            // Hosts may still revoke a link after losing sharing permission.
            struct Closed: Decodable { let id: String }
            guard before.code != nil || before.restricted else { throw JamError.changed }
            var call = request("jam/guests")
            call.httpMethod = "DELETE"
            let reply = try await client.fetch(call, 8_388_608)
            guard reply.status == 200, try reply.decode(Closed.self).id == jam.id else { throw JamError.changed }
            let after = try await readDoor(jam.id)
            guard after.code == nil else { throw JamError.changed }
            return after
        }
    }
}
