import Foundation
import XCTest
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class SpotifyPlaylistImportTests: XCTestCase {
    private let data = """
    {"liked_songs":{"access":"ready","track_count":null,"imported_playlist_id":null,"synced":false},
    "playlists":[
        {"id":"list-1","name":"Morning","track_count":5,"owner":"Guest","imported_playlist_id":null,"synced":false},
        {"id":"list-2","name":"Morning","track_count":6,"owner":"Guest","imported_playlist_id":"p2","synced":false},
        {"id":"list-3","name":"Evening 👨‍👩‍👧‍👦","track_count":20,"owner":"Band","imported_playlist_id":"p3","synced":true}
    ]}
    """
    private var calls = [URLRequest]()

    private func session(_ replies: String...) throws -> DroppedNeedle.LibrarySession {
        var index = 0
        let client = try DroppedNeedle(address: "https://example.org/dn", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            guard index < replies.count else { throw DNError.invalidResponse }
            defer { index += 1 }
            if let status = Int(replies[index]) { return Reply(status: status, data: Data()) }
            return Reply(status: 200, data: Data(replies[index].utf8))
        }, now: { 0 }, wait: { _ in })
        return DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
    }

    func testReadUsesOnlyDNAndDistinguishesNewReplacementAndSynced() async throws {
        let api = try session(data, data, #"{"playlist_id":"p2"}"#, data, #"{"playlist_id":"p3"}"#)
        let choices = try await api.spotifyPlaylistChoices()
        XCTAssertEqual(choices.map(\.id), ["liked", "list-1", "list-2", "list-3"])
        XCTAssertEqual(choices.map(\.operation), [.create, .create, .replace, .sync])
        XCTAssertEqual(choices.first?.title, "Liked Songs")
        XCTAssertNil(choices.first?.trackCount)
        XCTAssertEqual(choices.last?.title, "Evening 👨‍👩‍👧‍👦")
        XCTAssertEqual(calls.count, 1)
        let id = try await api.queueSpotifyImport(choices[2])
        XCTAssertEqual(id, "p2")
        XCTAssertEqual(calls[2].url?.path, "/dn/api/v3/acquire/spotify/playlists/list-2/import")
        let payload = try JSONDecoder().decode([String:String].self, from: XCTUnwrap(calls[2].httpBody))
        XCTAssertEqual(payload, ["name": "Morning"])
        try await api.queueSpotifyImport(choices[3])
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/acquire/spotify/playlists/list-3/import")
        XCTAssertEqual(calls.compactMap(\.httpMethod), ["GET", "GET", "POST", "GET", "POST"])
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "example.org" })
    }

    func testLikedSongsUsesDedicatedRouteAndRequiresCurrentConsent() async throws {
        let api = try session(data, data, #"{"playlist_id":"likes"}"#,
                              data.replacingOccurrences(of: "ready", with: "needs_reconnect"))
        let choices = try await api.spotifyPlaylistChoices()
        let key = try await api.queueSpotifyImport(choices[0])
        XCTAssertEqual(key, "likes")
        XCTAssertEqual(calls[2].url?.path, "/dn/api/v3/acquire/spotify/liked-songs/import")
        XCTAssertNil(calls[2].httpBody)
        let old = try await api.spotifyPlaylistChoices()
        XCTAssertEqual(old[0].operation, .reconnect)
        do { try await api.queueSpotifyImport(old[0]); XCTFail() } catch SpotifyImportProblem.reconnect {}
        XCTAssertEqual(calls.count, 4)
    }

    func testMappingRenameSyncAccountAndOfflineChangesCancelBeforeWrite() async throws {
        let api = try session(data, data.replacingOccurrences(of: "p2", with: "other"),
                              data.replacingOccurrences(of: "Morning", with: "Updated"),
                              data.replacingOccurrences(of: #""p2","synced":false"#, with: #""p2","synced":true"#),
                              data.replacingOccurrences(of: #""track_count":6"#, with: #""track_count":8"#))
        let choices = try await api.spotifyPlaylistChoices()
        for _ in 0..<4 {
            do { try await api.queueSpotifyImport(choices[2]); XCTFail() } catch SpotifyImportProblem.changed {}
        }
        do { try await session().queueSpotifyImport(choices[1]); XCTFail() } catch SpotifyImportProblem.changed {}
        api.policy.offlineOnly = true
        do { try await api.queueSpotifyImport(choices[0]); XCTFail() } catch SpotifyImportProblem.changed {}
        do { _ = try await api.spotifyPlaylistChoices(); XCTFail() } catch SpotifyImportProblem.unavailable {}
        XCTAssertEqual(calls.count, 5)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testUnlinkedUnsupportedAmbiguousAndMalformedSourcesNeverWrite() async throws {
        let api = try session("400", "503", "403", "404", #"{"playlists":[]}"#,
                              data.replacingOccurrences(of: "list-1", with: "list-2"),
                              data.replacingOccurrences(of: "list-1", with: "liked"),
                              data.replacingOccurrences(of: "list-1", with: "../bad"),
                              data.replacingOccurrences(of: #""imported_playlist_id":null,"#, with: ""),
                              data.replacingOccurrences(of: #","synced":false"#, with: ""))
        do { _ = try await api.spotifyPlaylistChoices(); XCTFail() } catch SpotifyImportProblem.notLinked {}
        do { _ = try await api.spotifyPlaylistChoices(); XCTFail() } catch SpotifyImportProblem.busy {}
        for _ in 0..<8 {
            do { _ = try await api.spotifyPlaylistChoices(); XCTFail() } catch SpotifyImportProblem.unavailable {}
        }
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testUnexpectedReceiptAndUnconfirmedWriteAreNeverRetried() async throws {
        let api = try session(data, data, #"{"playlist_id":"unexpected"}"#, data, "502")
        let choices = try await api.spotifyPlaylistChoices()
        do { try await api.queueSpotifyImport(choices[2]); XCTFail() } catch SpotifyImportProblem.unconfirmed {}
        XCTAssertEqual(calls.count, 3)
        do { try await api.queueSpotifyImport(choices[1]); XCTFail() } catch SpotifyImportProblem.unconfirmed {}
        XCTAssertEqual(calls.compactMap(\.httpMethod), ["GET", "GET", "POST", "GET", "POST"])
    }
}
