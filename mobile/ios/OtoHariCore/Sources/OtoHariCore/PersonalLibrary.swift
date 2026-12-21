import Foundation
import CoreFoundation

public enum AlbumPlace: String, Sendable {
    case yours, server = "on_server", waiting, missing = "not_held"
    public var label: String {
        switch self {
        case .yours: return "In your library"
        case .server: return "On the server"
        case .waiting: return "Waiting for approval"
        case .missing: return "Not on server"
        }
    }
    func receipt(_ fallback: String) -> String {
        switch self {
        case .yours: return "Added to your library"
        case .waiting: return label
        default: return fallback
        }
    }
}

public enum AlbumView: String, CaseIterable, Codable, Sendable {
    case mine, server, others = "not_mine", nobody
    public var label: String {
        switch self {
        case .mine: return "My library"
        case .server: return "On the server"
        case .others: return "Not in my library"
        case .nobody: return "In nobody’s library"
        }
    }
}

public struct LibraryAccess: Sendable, Equatable {
    public let user: String
    public let own, restricted, admin: Bool
    public var views: [AlbumView] { AlbumView.allCases.filter { admin || $0 != .nobody } }
    // Only direct results. Shared playlists and Jams have separate playback permissions.
    func direct(_ place: AlbumPlace?) -> Bool { place != .waiting && place != .missing && (!restricted || place == .yours) }
    init?(_ me: Row) {
        let role = me.text("role"), mode = me.text("library_mode")
        guard !me.text("id").isEmpty, ["admin", "trusted", "user"].contains(role),
              ["whole", "own"].contains(mode), let approval = me["adds_need_approval"] as? NSNumber,
              CFGetTypeID(approval) == CFBooleanGetTypeID() else { return nil }
        user = me.text("id")
        own = mode == "own"
        admin = role == "admin"
        restricted = own && role == "user" && approval.boolValue
    }
}

extension Dictionary where Key == String, Value == Any {
    var albumPlace: AlbumPlace? { AlbumPlace(rawValue: text("place")) }
    func libraryDetail(_ credit: String) -> String {
        guard let place = albumPlace, place == .server || place == .waiting else { return credit }
        return [credit, place.label].filter { !$0.isEmpty }.joined(separator: " · ")
    }
}

public extension DroppedNeedle.LibrarySession {
    var libraryAccess: LibraryAccess? { policy.libraryAccess }
    func refreshAccess() async throws -> LibraryAccess? { LibraryAccess(try await read("me")) }
    func albumPlace(_ id: String) async throws -> AlbumPlace {
        guard validID(id) else { throw DNError.invalidResponse }
        let album = try await read("library/albums", component: id)
        guard album.text("id") == id, let place = album.albumPlace else { throw DNError.invalidResponse }
        return place
    }

    // A pending ask may have been approved while the confirmation was open.
    func changeAlbum(_ id: String, before: AlbumPlace, access: LibraryAccess) async throws -> AlbumPlace {
        guard before != .missing, try await refreshAccess() == access,
              try await albumPlace(id) == before else { throw RequestChanged() }
        var call = request("me/library/albums")
        let add = before == .server
        call.httpMethod = add ? "POST" : "DELETE"
        call.setValue("application/json", forHTTPHeaderField: "Content-Type")
        call.httpBody = try JSONEncoder().encode(["album_ids": [id]])
        let reply = try await client.fetch(call, 65536)
        if !add && reply.status == 204 { return .server }
        guard add, reply.status == 200, let result = try JSONSerialization.jsonObject(with: reply.data) as? Row,
              let rows = result["albums"] as? [Row], rows.count == 1, rows[0].text("id").lowercased() == id.lowercased(),
              let place = rows[0].albumPlace, place != .server else { throw DNError.invalidResponse }
        return place
    }
}
