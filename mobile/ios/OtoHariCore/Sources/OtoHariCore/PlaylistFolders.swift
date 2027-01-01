import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// DN folders belong to a listener, even for playlists shared by somebody else.
/// A placement uses the regular playlist's server key, never a smart-list key.
package enum PlaylistFolderScope: Hashable, Sendable {
    case all, unfiled, folder(String)

    package var folderID: String? {
        if case .folder(let id) = self { return id }
        return nil
    }
}

package enum PlaylistFolderChange: Sendable {
    case create(String, parent: String?)
    case rename(String, to: String)
    case move(String, parent: String?)
    case delete(String)
    case file(Pin, into: String?)
}

package struct PlaylistFolders: Equatable, Sendable {
    package struct Folder: Decodable, Equatable, Identifiable, Sendable {
        package let id, name: String
        package let parentId: String?
        let sortOrder: Int64?
    }

    private struct Placement: Decodable, Equatable, Sendable {
        let playlistId: String
        let folderId: String?
        let sortOrder: Int64?
    }

    private struct Snapshot: Decodable {
        let folders: [Folder]
        let placements: [Placement]
    }

    package let owner: UUID
    package let tree: [Folder]
    private let byID: [String: Folder]
    private let depths: [String: Int]
    private let placements: [Placement]
    private let positions: [String: Int]

    fileprivate init(_ reply: Reply, owner: UUID) throws {
        guard reply.status == 200 else { throw DNError.invalidResponse }
        let response = try reply.decode(Snapshot.self)
        // DN returns siblings in sort_order and name order. Reconstruct the tree
        // iteratively so a malformed or very deep hierarchy cannot recurse forever.
        let siblings = Dictionary(grouping: response.folders, by: \.parentId)
        var pending = Array((siblings[nil] ?? []).reversed())
        var tree = [Folder]()
        var byID = [String: Folder]()
        var depths = [String: Int]()
        while let folder = pending.popLast() {
            guard validID(folder.id), Self.cleanName(folder.name) != nil,
                  byID.updateValue(folder, forKey: folder.id) == nil else { throw DNError.invalidResponse }
            depths[folder.id] = folder.parentId.map { (depths[$0] ?? 0) + 1 } ?? 0
            tree.append(folder)
            if let children = siblings[folder.id] { pending.append(contentsOf: children.reversed()) }
        }
        guard tree.count == response.folders.count else { throw DNError.invalidResponse }
        var positions = [String: Int]()
        for (index, placement) in response.placements.enumerated() {
            guard validID(placement.playlistId), placement.folderId.map({ byID[$0] != nil }) ?? true,
                  positions.updateValue(index, forKey: placement.playlistId) == nil else { throw DNError.invalidResponse }
        }
        self.owner = owner
        self.tree = tree
        self.byID = byID
        self.depths = depths
        self.placements = response.placements
        self.positions = positions
    }

    package static func cleanName(_ name: String) -> String? {
        let value = name.trimmingCharacters(in: .whitespacesAndNewlines)
        guard (1...200).contains(value.unicodeScalars.count),
              !value.unicodeScalars.contains(where: { $0.properties.generalCategory == .control }) else { return nil }
        return value
    }

    package func folder(_ id: String?) -> Folder? { id.flatMap { byID[$0] } }
    package func depth(_ folder: Folder) -> Int { depths[folder.id] ?? 0 }

    package func placement(_ pin: Pin) -> String? {
        guard pin.kind == .playlist, let index = positions[pin.key] else { return nil }
        return placements[index].folderId
    }

    package func path(to scope: PlaylistFolderScope) -> [PlaylistFolderScope] {
        guard case .folder(let id) = scope else { return scope == .all ? [] : [.unfiled] }
        var node = byID[id]
        var path = [PlaylistFolderScope]()
        while let entry = node {
            path.append(.folder(entry.id))
            node = folder(entry.parentId)
        }
        return path.reversed()
    }

    /// The folder button toggles between a flat list and a navigable root.
    /// At that root retain smart lists even when a regular playlist has the same key.
    package func browserRows(_ picks: [Pick], scope: PlaylistFolderScope, shelf: String?, ascending: Bool?) -> [Pick] {
        if scope == .unfiled {
            return picks.orderedPlaylists(shelf: shelf, ascending: ascending ?? true)
                .filter { $0.pin.kind != .playlist || placement($0.pin) == nil }
        }
        return rows(picks, scope: scope, shelf: shelf, ascending: ascending)
    }

    package func children(of scope: PlaylistFolderScope) -> [Folder] {
        scope == .all ? [] : tree.filter { $0.parentId == scope.folderID }
    }

    package func browserPath(_ scope: PlaylistFolderScope) -> [PlaylistFolderScope] {
        let path = path(to: scope)
        return scope.folderID != nil && !path.isEmpty ? [.unfiled] + path : path
    }

    /// Exclude the moving folder and every descendant, including through deep nesting.
    package func destinations(moving id: String) -> [Folder] {
        guard let start = tree.firstIndex(where: { $0.id == id }) else { return [] }
        let level = depth(tree[start])
        let after = tree[(start + 1)...].firstIndex { depth($0) <= level } ?? tree.endIndex
        return Array(tree[..<start] + tree[after...])
    }

    /// A nil sort means server order. With no placement DN displays the playlist
    /// at the top level after explicitly ordered entries, sorted by name.
    package func rows(_ picks: [Pick], scope: PlaylistFolderScope, shelf: String?, ascending: Bool?) -> [Pick] {
        let sorted = picks.orderedPlaylists(shelf: shelf, ascending: ascending ?? true)
        if scope == .all || (scope.folderID != nil && folder(scope.folderID) == nil) { return sorted }
        let shown = sorted.filter { $0.pin.kind == .playlist && placement($0.pin) == scope.folderID }
        guard ascending == nil else { return shown }
        return shown.sorted {
            (positions[$0.pin.key] ?? Int.max) < (positions[$1.pin.key] ?? Int.max)
        }
    }
}

package struct FolderMoveInterrupted: Error {
    package let moved: Int
    package let total: Int
    package let conflict: Bool
}

extension DroppedNeedle.LibrarySession {
    /// DN accepts one placement at a time. Validate the whole selection first,
    /// then use the confirmed snapshot as the next write's expected state.
    package func filePlaylists(_ selection: [Pin], into id: String?, snapshot: PlaylistFolders) async throws -> PlaylistFolders {
        guard snapshot.owner == sessionScope, !offlineOnly, !selection.isEmpty,
              id == nil || snapshot.folder(id) != nil,
              selection.allSatisfy({ $0.kind == .playlist && validID($0.key) }),
              Set(selection.map(\.key)).count == selection.count else { throw PlaylistChanged() }
        let pending = selection.filter { snapshot.placement($0) != id }
        var current = snapshot
        for (index, pin) in pending.enumerated() {
            do {
                try Task.checkCancellation()
                current = try await changePlaylistFolders(current, .file(pin, into: id))
                guard current.placement(pin) == id else { throw PlaylistChanged() }
            } catch DNError.signedOut { throw DNError.signedOut }
            catch is CancellationError { throw CancellationError() }
            catch { throw FolderMoveInterrupted(moved: index, total: pending.count, conflict: error is PlaylistChanged) }
        }
        return current
    }

    package func playlistFolders() async throws -> PlaylistFolders? {
        guard !offlineOnly else { return nil }
        try Task.checkCancellation()
        let reply = try await client.fetch(request("playlist-folders"), 8_388_608)
        try Task.checkCancellation()
        if [403, 404, 405, 501].contains(reply.status) { return nil }
        return try PlaylistFolders(reply, owner: sessionScope)
    }

    /// v3 has no conditional revisions. Re-read before sending one targeted change
    /// and never automatically retry a write after an ambiguous transport failure.
    package func changePlaylistFolders(_ before: PlaylistFolders, _ change: PlaylistFolderChange) async throws -> PlaylistFolders {
        guard before.owner == sessionScope, !offlineOnly else { throw PlaylistChanged() }
        var call: URLRequest
        var body: Row?
        func check(_ id: String?) throws {
            if let id, before.folder(id) == nil { throw PlaylistChanged() }
        }
        switch change {
        case let .create(name, parent):
            try check(parent)
            guard let value = PlaylistFolders.cleanName(name) else { throw DNError.invalidResponse }
            call = request("playlist-folders")
            call.httpMethod = "POST"
            body = ["name": value]
            if let parent { body?["parent_id"] = parent }
        case let .rename(id, name):
            try check(id)
            guard let value = PlaylistFolders.cleanName(name) else { throw DNError.invalidResponse }
            call = request("playlist-folders", component: id)
            call.httpMethod = "PATCH"
            body = ["name": value]
        case let .move(id, parent):
            try check(id)
            guard let current = before.folder(id), current.parentId != parent else { throw PlaylistChanged() }
            if let parent, !before.destinations(moving: id).contains(where: { $0.id == parent }) {
                throw PlaylistChanged()
            }
            call = request("playlist-folders", component: id)
            call.httpMethod = "PATCH"
            body = ["parent_id": parent as Any? ?? NSNull()]
        case .delete(let id):
            try check(id)
            call = request("playlist-folders", component: id)
            call.httpMethod = "DELETE"
        case let .file(pin, destination):
            try check(destination)
            guard pin.kind == .playlist, validID(pin.key), before.placement(pin) != destination else {
                throw PlaylistChanged()
            }
            call = request("playlists/\(pin.key)/folder")
            call.httpMethod = "PUT"
            body = ["folder_id": destination as Any? ?? NSNull()]
        }
        if let body {
            call.setValue("application/json", forHTTPHeaderField: "Content-Type")
            call.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        guard try await playlistFolders() == before else { throw PlaylistChanged() }
        try Task.checkCancellation()
        let reply = try await client.fetch(call, 8_388_608)
        try Task.checkCancellation()
        if [404, 409, 412].contains(reply.status) { throw PlaylistChanged() }
        return try PlaylistFolders(reply, owner: sessionScope)
    }
}
