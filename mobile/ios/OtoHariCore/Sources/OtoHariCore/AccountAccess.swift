import Foundation

public extension DroppedNeedle {
    func signInWithToken(_ raw: String, name: String) async throws -> LibrarySession {
        try await verifiedToken(raw, name: name, owner: nil)
    }

    internal func verifiedToken(_ raw: String, name: String, owner: String?) async throws -> LibrarySession {
        let token = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...8192).contains(token.utf8.count), token.utf8.allSatisfy({ (33...126).contains($0) })
        else { throw DNError.invalidResponse }
        let session = LibrarySession(client: self, token: token, device: name)
        let me = try await session.read("me")
        try Task.checkCancellation()
        guard let id = me["id"] as? String, !id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              me["display_name"] is String, owner == nil || owner == id else { throw DNError.invalidResponse }
        return session
    }
}

public struct LoginDevice: Sendable {
    fileprivate let scope: UUID
    fileprivate let id: String
    public let kind, label: String
    public let createdAt, lastSeenAt, expiresAt: Int64
    public let current: Bool
    public var canRevoke: Bool { !current && (kind == "standard" || kind == "companion") }
}

public struct LinkedService: Decodable, Sendable {
    public let service, username: String
    public let enabled: Bool
}

private struct Sessions: Decodable {
    struct Device: Decodable {
        let id, kind, label: String
        let createdAt, lastSeenAt, expiresAt: Int64
        let current: Bool
    }
    let sessions: [Device]
}

private struct Connections: Decodable { let connections: [LinkedService] }

public extension DroppedNeedle.LibrarySession {
    private func accountRows<T: Decodable>(_ path: String, _ type: T.Type) async throws -> T? {
        let reply = try await client.fetch(request(path), 8_388_608)
        switch reply.status {
        case 404, 405, 501: return nil
        case 200: return try reply.decode(type)
        default: throw DNError.invalidResponse
        }
    }

    func loginDevices() async throws -> [LoginDevice]? {
        guard let rows = try await accountRows("auth/sessions", Sessions.self)?.sessions else { return nil }
        guard rows.filter(\.current).count == 1, Set(rows.map(\.id)).count == rows.count
        else { throw DNError.invalidResponse }
        return try rows.map { row in
            guard validID(row.id), !row.id.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
                  [row.createdAt, row.lastSeenAt, row.expiresAt].allSatisfy({ (0...253402300799).contains($0) })
            else { throw DNError.invalidResponse }
            return LoginDevice(scope: sessionScope, id: row.id, kind: row.kind, label: row.label,
                               createdAt: row.createdAt, lastSeenAt: row.lastSeenAt,
                               expiresAt: row.expiresAt, current: row.current)
        }
    }

    func linkedServices() async throws -> [LinkedService]? {
        try await accountRows("me/connections", Connections.self)?.connections
    }

    func revokeDevice(_ target: LoginDevice) async throws -> [LoginDevice] {
        guard target.scope == sessionScope, target.canRevoke,
              let fresh = try await loginDevices()?.first(where: { $0.id == target.id }),
              fresh.canRevoke, fresh.kind == target.kind, fresh.label == target.label,
              fresh.createdAt == target.createdAt else { throw DNError.invalidResponse }
        var call = request("auth/sessions/" + target.id)
        call.httpMethod = "DELETE"
        try Task.checkCancellation()
        guard try await client.fetch(call, 65536).status == 204,
              let rows = try await loginDevices(), !rows.contains(where: { $0.id == target.id })
        else { throw DNError.invalidResponse }
        return rows
    }
}
