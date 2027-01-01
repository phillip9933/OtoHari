import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class PlaylistFoldersTests: XCTestCase {
    private let empty = #"{"folders":[],"placements":[]}"#
    private let tree = """
    {"folders":[
      {"id":"a","name":"Home","parent_id":null,"sort_order":1},
      {"id":"b","name":"Road","parent_id":null,"sort_order":2},
      {"id":"c","name":"Road","parent_id":"a","sort_order":3},
      {"id":"d","name":"FM","parent_id":"c","sort_order":4}
    ],"placements":[
      {"playlist_id":"p","folder_id":"c","sort_order":1},
      {"playlist_id":"q","folder_id":"c","sort_order":2},
      {"playlist_id":"r","folder_id":null,"sort_order":3}
    ]}
    """
    private var calls = [URLRequest]()

    private func session(_ bodies: String...) throws -> DroppedNeedle.LibrarySession {
        var index = 0
        let client = try DroppedNeedle(address: "https://example.org/dn", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            guard index < bodies.count else { throw DNError.invalidResponse }
            defer { index += 1 }
            if let status = Int(bodies[index]) { return Reply(status: status, data: Data()) }
            return Reply(status: 200, data: Data(bodies[index].utf8))
        }, now: { 0 }, wait: { _ in })
        return DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
    }

    private func body(_ request: URLRequest) throws -> Row {
        try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(request.httpBody)) as? Row)
    }

    func testFolderTreeAndShelfPreserveSharedPlaylistIdentityOrderAndNames() async throws {
        let api = try session(tree)
        let loaded = try await api.playlistFolders()
        let folders = try XCTUnwrap(loaded)
        XCTAssertEqual(folders.tree.map(\.id), ["a", "c", "d", "b"])
        XCTAssertEqual(folders.path(to: .folder("d")), [.folder("a"), .folder("c"), .folder("d")])
        XCTAssertEqual(folders.path(to: .unfiled), [.unfiled])
        XCTAssertEqual(folders.path(to: .folder("removed")), [])
        XCTAssertEqual(folders.destinations(moving: "a").map(\.id), ["b"])
        let shared = Pick(Pin(.playlist, "p", "Z shared"), "Playlists")
        let mine = Pick(Pin(.playlist, "q", "A mine"), "Playlists")
        let missing = Pick(Pin(.playlist, "new", "Brand new"), "Playlists")
        let outside = Pick(Pin(.playlist, "r", "No longer filed"), "Playlists")
        let smart = Pick(Pin(.smart, "p", "Shared key"), "DN smart playlists")
        let device = Pick(Pin(.localSmart, "q", "Local"), "On this device")
        let rows = [mine, device, missing, smart, shared, outside]
        func ids(_ scope: PlaylistFolderScope, _ order: Bool? = nil) -> [String] {
            folders.rows(rows, scope: scope, shelf: nil, ascending: order).map(\.pin.id)
        }
        XCTAssertEqual(Set(ids(.all)), Set(rows.map(\.pin.id)))
        XCTAssertEqual(ids(.folder("c")), [shared.pin.id, mine.pin.id])
        XCTAssertEqual(ids(.folder("c"), true), [mine.pin.id, shared.pin.id])
        XCTAssertEqual(ids(.unfiled), [outside.pin.id, missing.pin.id])
        XCTAssertEqual(ids(.folder("a")), [])
        let root = folders.browserRows(rows, scope: .unfiled, shelf: nil, ascending: true)
        XCTAssertEqual(Set(root.map(\.pin.id)), Set([outside, missing, smart, device].map(\.pin.id)))
        XCTAssertEqual(folders.children(of: .unfiled).map(\.id), ["a", "b"])
        XCTAssertEqual(folders.children(of: .folder("a")).map(\.id), ["c"])
        XCTAssertEqual(folders.browserPath(.folder("d")), [.unfiled, .folder("a"), .folder("c"), .folder("d")])
        XCTAssertEqual(folders.browserPath(.folder("missing")), [])
        XCTAssertEqual(ids(.folder("missing")), ids(.all))
        XCTAssertEqual(calls.count, 1)
    }

    func testMoveFilesUsesFreshRevisionAndSkipsAlreadyPlacedRows() async throws {
        let first = tree.replacingOccurrences(of: #""p","folder_id":"c""#, with: #""p","folder_id":"a""#)
        let both = first.replacingOccurrences(of: #""q","folder_id":"c""#, with: #""q","folder_id":"a""#)
        let api = try session(tree, tree, first, first, both)
        let loaded = try await api.playlistFolders()
        let pins = [Pin(.playlist, "p", "P"), Pin(.playlist, "q", "Q")]
        let moved = try await api.filePlaylists(pins, into: "a", snapshot: XCTUnwrap(loaded))
        XCTAssertEqual(moved.placement(pins[0]), "a")
        XCTAssertEqual(moved.placement(pins[1]), "a")
        _ = try await api.filePlaylists(pins, into: "a", snapshot: moved)
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET", "PUT", "GET", "PUT"])
    }

    func testBatchRefusesSmartItemsAndStopsAtFirstConflict() async throws {
        let first = tree.replacingOccurrences(of: #""p","folder_id":"c""#, with: #""p","folder_id":"a""#)
        let api = try session(tree, tree, first, first, "409")
        let loaded = try await api.playlistFolders()
        let snapshot = try XCTUnwrap(loaded)
        let pins = [Pin(.playlist, "p", "P"), Pin(.playlist, "q", "Q"), Pin(.playlist, "r", "R")]
        do {
            _ = try await api.filePlaylists(pins + [Pin(.smart, "p", "Smart")], into: "a", snapshot: snapshot)
            XCTFail("Unexpected smart list move")
        } catch is PlaylistChanged {}
        XCTAssertEqual(calls.count, 1)
        do {
            _ = try await api.filePlaylists(pins, into: "a", snapshot: snapshot)
            XCTFail("Expected a conflict")
        } catch let problem as FolderMoveInterrupted {
            XCTAssertTrue(problem.conflict)
            XCTAssertEqual(problem.moved, 1)
            XCTAssertEqual(problem.total, 3)
        }
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "GET", "PUT", "GET", "PUT"])
    }

    func testWritesRoundTripCheckStateAndSeparateNullFromAbsent() async throws {
        let created = #"{"folders":[{"id":"a","name":"Home","parent_id":null}],"placements":[]}"#
        let renamed = tree.replacingOccurrences(of: "FM", with: "Studio")
        let moved = renamed.replacingOccurrences(of: #""parent_id":"c""#, with: #""parent_id":null"#)
        let filed = moved.replacingOccurrences(of: #""folder_id":null"#, with: #""folder_id":"b""#)
        let api = try session(empty, empty, created, tree, tree, renamed, renamed, moved, moved, filed, filed, moved, moved, created)
        let original = try await api.playlistFolders()
        let result = try await api.changePlaylistFolders(XCTUnwrap(original), .create(" Home ", parent: nil))
        XCTAssertEqual(result.tree.map(\.name), ["Home"])
        XCTAssertEqual(try body(calls[2])["name"] as? String, "Home")
        // The web app adds children and places shared lists while the sheet is closed.
        let web = try await api.playlistFolders()
        let named = try await api.changePlaylistFolders(XCTUnwrap(web), .rename("d", to: "Studio"))
        XCTAssertEqual(named.folder("d")?.parentId, "c")
        XCTAssertNil(try body(calls[5])["parent_id"])
        let root = try await api.changePlaylistFolders(named, .move("d", parent: nil))
        XCTAssertNil(root.folder("d")?.parentId)
        XCTAssertTrue(try body(calls[7])["parent_id"] is NSNull)
        let pin = Pin(.playlist, "r", "Shared")
        let box = try await api.changePlaylistFolders(root, .file(pin, into: "b"))
        XCTAssertEqual(box.placement(pin), "b")
        XCTAssertEqual(try body(calls[9])["folder_id"] as? String, "b")
        XCTAssertEqual(calls[9].url?.path, "/dn/api/v3/playlists/r/folder")
        let unfiled = try await api.changePlaylistFolders(box, .file(pin, into: nil))
        XCTAssertTrue(try body(calls[11])["folder_id"] is NSNull)
        let deleted = try await api.changePlaylistFolders(unfiled, .delete("c"))
        XCTAssertNil(deleted.folder("c"))
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/playlist-folders/c")
        XCTAssertNil(calls.last?.httpBody)
        XCTAssertEqual(calls.compactMap(\.httpMethod), ["GET", "GET", "POST", "GET", "GET", "PATCH", "GET", "PATCH",
                                                      "GET", "PUT", "GET", "PUT", "GET", "DELETE"])
    }

    func testDeletesLiftChildrenAndUnfilePlaylistsUsingReturnedSnapshot() async throws {
        let after = #"{"folders":[{"id":"a","name":"Home"},{"id":"d","name":"FM","parent_id":"a"}],"placements":[]}"#
        let api = try session(tree, tree, after)
        let original = try await api.playlistFolders()
        let next = try await api.changePlaylistFolders(XCTUnwrap(original), .delete("c"))
        XCTAssertEqual(next.path(to: .folder("d")), [.folder("a"), .folder("d")])
        XCTAssertNil(next.placement(Pin(.playlist, "p", "Road")))
    }

    func testMissingSupportOfflineAndInvalidTreesNeverWrite() async throws {
        let api = try session("404", "403", "501",
            #"{"folders":[{"id":"a","name":"A","parent_id":"a"}],"placements":[]}"#,
            #"{"folders":[{"id":"a","name":"A","parent_id":"b"}],"placements":[]}"#,
            #"{"folders":[{"id":"a","name":"A"},{"id":"a","name":"B"}],"placements":[]}"#,
            #"{"folders":[],"placements":[{"playlist_id":"n","folder_id":"a"}]}"#,
            #"{"folders":[],"placements":[{"playlist_id":"n"},{"playlist_id":"n"}]}"#)
        api.policy.offlineOnly = true
        let offline = try await api.playlistFolders()
        XCTAssertNil(offline)
        XCTAssertTrue(calls.isEmpty)
        api.policy.offlineOnly = false
        for _ in 0..<3 {
            let value = try await api.playlistFolders()
            XCTAssertNil(value)
        }
        for _ in 0..<5 {
            do { _ = try await api.playlistFolders(); XCTFail() } catch DNError.invalidResponse {}
        }
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testInvalidMoveStaleWebEditAndAccountChangeNeverOverwrite() async throws {
        let api = try session(tree, empty)
        let review = try await api.playlistFolders()
        let snapshot = try XCTUnwrap(review)
        for change in [PlaylistFolderChange.move("a", parent: "d"), .file(Pin(.smart, "r", "Smart"), into: "a"),
                       .file(Pin(.playlist, "../x", "Bad"), into: "b"), .delete("missing")] {
            do { _ = try await api.changePlaylistFolders(snapshot, change); XCTFail() } catch is PlaylistChanged {}
        }
        do { _ = try await session().changePlaylistFolders(snapshot, .delete("c")); XCTFail() } catch is PlaylistChanged {}
        XCTAssertEqual(calls.count, 1)
        do { _ = try await api.changePlaylistFolders(snapshot, .delete("c")); XCTFail() } catch is PlaylistChanged {}
        XCTAssertEqual(calls.count, 2)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
        XCTAssertEqual(PlaylistFolders.cleanName("  👨‍👩‍👧‍👦  "), "👨‍👩‍👧‍👦")
        XCTAssertNil(PlaylistFolders.cleanName("two\nlines"))
        XCTAssertNotNil(PlaylistFolders.cleanName(String(repeating: "🍏", count: 200)))
        XCTAssertNil(PlaylistFolders.cleanName(String(repeating: "🍏", count: 201)))
        XCTAssertNil(PlaylistFolders.cleanName("  \t "))
    }

    func testConflictDoesNotRepeatTheMutation() async throws {
        let api = try session(tree, tree, "409")
        let review = try await api.playlistFolders()
        do { _ = try await api.changePlaylistFolders(XCTUnwrap(review), .move("b", parent: "a")); XCTFail() }
        catch is PlaylistChanged {}
        XCTAssertEqual(calls.compactMap(\.httpMethod), ["GET", "GET", "PATCH"])
    }
}
