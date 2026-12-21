import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public enum ConnectedPlaylist: String, CaseIterable, Sendable {
    case otherPublic = "include_public_playlists", smart = "include_smart_playlists"

    public var title: String {
        switch self {
        case .otherPublic: return "Other listeners’ public playlists"
        case .smart: return "My smart playlists (read-only)"
        }
    }
}

public struct ConnectedPlaylists: Sendable {
    fileprivate let scope: UUID
    fileprivate let values: [String: Bool]
    public subscript(option: ConnectedPlaylist) -> Bool? { values[option.rawValue] }

    fileprivate init(scope: UUID, reply: Reply) throws {
        if reply.status == 401 { throw DNError.signedOut }
        if [409, 412].contains(reply.status) { throw ProfileProblem.changed }
        guard reply.status == 200 else { throw ProfileProblem.unverified }
        let values = try JSONDecoder().decode([String: Bool].self, from: reply.data)
        // PUT replaces the whole document. Never discard unknown options.
        guard values[ConnectedPlaylist.otherPublic.rawValue] != nil,
              values.keys.allSatisfy({ ConnectedPlaylist(rawValue: $0) != nil }) else { throw DNError.invalidResponse }
        self.scope = scope
        self.values = values
    }
}

public extension DroppedNeedle.LibrarySession {
    func connectedPlaylists() async throws -> ConnectedPlaylists? {
        let reply = try await client.fetch(request("me/connect-apps"), 65536)
        if [403, 404, 405, 501].contains(reply.status) { return nil }
        return try ConnectedPlaylists(scope: sessionScope, reply: reply)
    }

    func setConnectedPlaylist(_ original: ConnectedPlaylists, option: ConnectedPlaylist, enabled: Bool) async throws -> ConnectedPlaylists {
        guard original.scope == sessionScope, let value = original[option] else { throw ProfileProblem.changed }
        guard value != enabled else { return original }
        guard try await connectedPlaylists()?.values == original.values else { throw ProfileProblem.changed }
        var desired = original.values
        desired[option.rawValue] = enabled
        var call = request("me/connect-apps")
        call.httpMethod = "PUT"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(desired)
        try Task.checkCancellation()
        let saved = try ConnectedPlaylists(scope: sessionScope, reply: await client.fetch(call, 65536))
        guard saved.values == desired else { throw ProfileProblem.unverified }
        return saved
    }
}
