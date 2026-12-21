import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

public struct PlaylistFile: Sendable {
    static let maxBytes = 64 * 1024 * 1024
    public let filename: String
    public let data: Data
    public let skipped: Int?
}

public enum PlaylistFormat: String, CaseIterable, Sendable {
    case m3u8, csv
    public var label: InterfaceLabel { self == .csv ? .formatCsv : .formatM3u8 }
    private var mime: String { self == .csv ? "text/csv" : "audio/x-mpegurl" }

    public static func prefix(_ text: String) throws -> String {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.unicodeScalars.count <= 200, !value.unicodeScalars.contains(where: { $0.properties.generalCategory == .control })
        else { throw DNError.invalidResponse }
        return value
    }

    func filename(_ title: String) -> String {
        let edge = CharacterSet(charactersIn: ". ")
        var stem = title.replacingOccurrences(of: #"[<>:"/\\|?*\p{Cc}\u202a-\u202e\u2066-\u2069]"#,
                                               with: "_", options: .regularExpression).trimmingCharacters(in: edge)
        if stem.range(of: #"(?i)^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)"#, options: .regularExpression) != nil {
            stem = "_" + stem
        }
        var name = ""
        for scalar in stem.unicodeScalars.prefix(120) {
            guard name.utf8.count + scalar.utf8.count <= 220 else { break }
            name.unicodeScalars.append(scalar)
        }
        name = name.trimmingCharacters(in: edge)
        return (name.isEmpty ? "playlist" : name) + "." + rawValue
    }

    func file(_ title: String, _ reply: Reply) throws -> PlaylistFile {
        let start = String(decoding: reply.data.prefix(256), as: UTF8.self)
            .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "\u{feff}")))
        guard reply.status == 200, reply.type.lowercased() == mime, !start.isEmpty, !start.hasPrefix("<"),
              reply.data.count <= PlaylistFile.maxBytes else { throw DNError.invalidResponse }
        return PlaylistFile(filename: filename(title), data: reply.data, skipped: reply.skippedTracks)
    }

    func request(_ session: DroppedNeedle.LibrarySession, _ pin: Pin, prefix: String) throws -> URLRequest {
        guard pin.kind == .playlist, validID(pin.key), !pin.key.unicodeScalars.contains(where: { $0.properties.generalCategory == .control })
        else { throw DNError.invalidResponse }
        var query = [URLQueryItem(name: "format", value: rawValue)]
        let path = try Self.prefix(prefix)
        if !path.isEmpty { query.append(URLQueryItem(name: "prefix", value: path)) }
        var call = session.request("playlists/" + pin.key + "/export", query: query)
        call.setValue(mime, forHTTPHeaderField: "Accept")
        return call
    }
}

public extension AppLanguage {
    func playlistExportReceipt(filename: String, skipped: Int?) -> String {
        let template: String
        switch skipped {
        case nil: template = self[.exportSavedUnknown]
        case 0: template = self[.exportSavedAll]
        case 1: template = self[.exportSavedOneSkipped]
        case let count?: template = self[.exportSavedSkipped].replacingOccurrences(of: "{count}", with: String(count))
        }
        return template.replacingOccurrences(of: "{file}", with: filename)
    }

    // Only expand placeholders in the original translation. Either name can contain literal braces.
    func playlistInvitation(listener: String, title: String) -> String {
        self[.addListenerDetail].components(separatedBy: "{listener}")
            .map { $0.replacingOccurrences(of: "{title}", with: title) }.joined(separator: listener)
    }
}

public struct PlaylistListener: Decodable, Identifiable, Equatable, Sendable {
    public let id, name: String
    public var editor: Bool
    enum CodingKeys: String, CodingKey { case id = "userId", name = "displayName", editor = "canEdit" }
}

public struct PlaylistSharing: Sendable {
    fileprivate let scope: UUID
    fileprivate let id: String
    public fileprivate(set) var everyone: Bool
    public fileprivate(set) var members: [PlaylistListener]
    public let directory: [PlaylistListener]

    public func matches(_ query: String) -> [PlaylistListener] {
        let term = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !term.isEmpty else { return [] }
        let existing = Set(members.map(\.id))
        return Array(directory.lazy.filter { !existing.contains($0.id) && $0.name.localizedCaseInsensitiveContains(term) }.prefix(8))
    }
}

private struct Audience: Decodable {
    let id: String
    let isOwner, isPublic, isRedacted: Bool
    let canDelete: Bool?
    func visibility(_ key: String) throws -> Bool {
        guard id == key, !isRedacted, isOwner else { throw PlaylistChanged() }
        return isPublic
    }
}

private extension Array where Element == PlaylistListener {
    func rights() throws -> [String: Bool] {
        var result = [String: Bool]()
        for person in self {
            guard validID(person.id), result.updateValue(person.editor, forKey: person.id) == nil else { throw DNError.invalidResponse }
        }
        return result
    }
}

public extension DroppedNeedle.LibrarySession {
    func exportPlaylist(_ pin: Pin, format: PlaylistFormat, prefix: String) async throws -> PlaylistFile {
        let request = try format.request(self, pin, prefix: prefix)
        let reply = try await client.fetch(request, PlaylistFile.maxBytes)
        try Task.checkCancellation()
        return try format.file(pin.title, reply)
    }

    private func listeners(_ id: String) async throws -> [PlaylistListener] {
        struct Members: Decodable { let members: [PlaylistListener] }
        let members = try await playlistRequest("GET", [id, "members"]).decode(Members.self).members
        _ = try members.rights()
        return members
    }

    func playlistSharing(_ pin: Pin) async throws -> PlaylistSharing {
        guard pin.kind == .playlist else { throw DNError.invalidResponse }
        let everyone = try await playlistRequest("GET", [pin.key]).decode(Audience.self).visibility(pin.key)
        let members = try await listeners(pin.key)
        guard let me = try await read("me")["id"] as? String, validID(me) else { throw DNError.invalidResponse }
        let directory = try await listenerDirectory().filter { $0.id != me }.map {
            PlaylistListener(id: $0.id, name: $0.displayName, editor: false)
        }
        _ = try directory.rights()
        return PlaylistSharing(scope: sessionScope, id: pin.key, everyone: everyone, members: members, directory: directory)
    }

    // Who keeps access after either change depends on both visibility and the full member list.
    private func checkPlaylistSharing(_ before: PlaylistSharing) async throws {
        let current = try await playlistRequest("GET", [before.id]).decode(Audience.self)
        guard try current.visibility(before.id) == before.everyone else { throw PlaylistChanged() }
        guard try await listeners(before.id).rights() == before.members.rights() else { throw PlaylistChanged() }
    }

    func setPlaylistVisibility(_ before: PlaylistSharing, everyone: Bool) async throws -> PlaylistSharing {
        guard before.scope == sessionScope, everyone != before.everyone else { throw DNError.invalidResponse }
        try await checkPlaylistSharing(before)
        let reply = try await playlistRequest("PATCH", [before.id, "visibility"], ["is_public": everyone])
        guard try reply.decode(Audience.self).visibility(before.id) == everyone else { throw PlaylistChanged() }
        var updated = before
        updated.everyone = everyone
        return updated
    }

    func setPlaylistListeners(_ before: PlaylistSharing, next: [PlaylistListener]) async throws -> PlaylistSharing {
        struct Members: Decodable { let members: [PlaylistListener] }
        let rights = try next.rights()
        let old = try before.members.rights()
        guard before.scope == sessionScope, rights != old,
              Set((before.members + before.directory).map(\.id)).isSuperset(of: rights.keys)
        else { throw DNError.invalidResponse }
        try await checkPlaylistSharing(before)
        let body = ["user_ids": next.map(\.id), "editor_ids": next.filter(\.editor).map(\.id)]
        let reply = try await playlistRequest("PUT", [before.id, "members"], body)
        let saved = try reply.decode(Members.self).members
        guard try saved.rights() == rights else { throw PlaylistChanged() }
        var updated = before
        updated.members = saved
        return updated
    }

    func leavePlaylist(_ pin: Pin) async throws {
        struct Receipt: Decodable { let status: String }
        guard pin.kind == .playlist else { throw DNError.invalidResponse }
        let state = try await playlistRequest("GET", [pin.key]).decode(Audience.self)
        guard state.id == pin.key, !state.isOwner, !state.isPublic, state.canDelete == false, !state.isRedacted
        else { throw PlaylistChanged() }
        let reply = try await playlistRequest("DELETE", [pin.key, "members", "me"])
        guard try reply.decode(Receipt.self).status == "ok" else { throw DNError.invalidResponse }
    }
}
