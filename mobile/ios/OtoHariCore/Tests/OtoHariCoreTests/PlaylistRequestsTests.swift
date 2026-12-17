import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class PlaylistRequestsTests: XCTestCase {
    private let doc = """
        {"id":"p","name":"Road","is_owner":true,"can_edit":true,"is_redacted":false,
        "kind":"own","updated_at":77,"track_count":2,"tracks":[
        {"id":"first","position":0,"track_name":"Song","artist_name":"Band","album_name":"Album","source_type":""},
        {"id":"again","position":1,"track_name":"Song","artist_name":"Band","album_name":"Album","source_type":""}]}
        """
    private let state = """
        {"requestable_albums":1,"entries":[{"entry_id":"again","state":"album_in_library"},
        {"entry_id":"first","state":"requestable"}]}
        """
    private let result = #"{"requested":1,"needs_approval":true,"in_library":0,"already_requested":0,"over_quota":1,"over_cap":0,"rejected_before":0}"#
    private var calls = [URLRequest]()
    private func session(_ replies: String...) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://example.org/dn", clientID: "otohari", fetch: { request, _ in
            self.calls.append(request)
            guard self.calls.count <= replies.count else { throw DNError.invalidResponse }
            let body = replies[self.calls.count - 1]
            if body == "gone" { return Reply(status: 404, data: Data()) }
            if body == "lost" { throw DNError.invalidResponse }
            return Reply(status: request.httpMethod == "POST" ? 202 : 200, data: Data(body.utf8))
        }, now: { 0 }, wait: { _ in })
        return DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
    }
    private func payload(_ index: Int) throws -> [String:String] {
        try JSONDecoder().decode([String:String].self, from: XCTUnwrap(calls[index].httpBody))
    }

    func testEntryIdentityAndAlbumRetryKeys() async throws {
        let api = try session(doc, state, doc, state, "lost", doc, state, result, doc, state,
                              #"{"status":"awaiting_approval"}"#, doc, state, result)
        let snapshot = try await api.reviewPlaylistRequests("p")
        let review = try XCTUnwrap(snapshot)
        XCTAssertEqual(review.rows.map(\.id), ["first", "again"])
        let album = try XCTUnwrap(PlaylistAsk(review, row: review.rows.first))
        do { _ = try await api.requestMissing(album); XCTFail() } catch DNError.invalidResponse {}
        let receipt = try await api.requestMissing(album)
        XCTAssertEqual(receipt, "1 album requested · Awaiting approval · 1 over quota")
        XCTAssertEqual(calls[4].url?.path, "/dn/api/v3/playlists/p/request-missing")
        XCTAssertEqual(try payload(4)["entry_id"], "first")
        XCTAssertEqual(try payload(4)["idempotency_key"], try payload(7)["idempotency_key"])
        XCTAssertNil(PlaylistAsk(review, row: review.rows.last))
        let song = try await api.requestMissing(XCTUnwrap(PlaylistAsk(review, row: review.rows.last, song: true)))
        XCTAssertEqual(song, "Song awaiting approval")
        XCTAssertEqual(calls[10].url?.path, "/dn/api/v3/playlists/p/tracks/again/request-song")
        _ = try await api.requestMissing(XCTUnwrap(PlaylistAsk(review)))
        XCTAssertNil(try payload(13)["entry_id"])
        XCTAssertNotEqual(try payload(4)["idempotency_key"], try payload(13)["idempotency_key"])
    }

    func testSameTitleWithAnotherRecordingOrAlbumInvalidatesReview() async throws {
        let album = doc.replacingOccurrences(of: #""position":0"#, with: #""position":0,"album_id":"new-album""#)
        let recording = doc.replacingOccurrences(of: #""position":0"#, with: #""position":0,"recording_mbid":"new-recording""#)
        let api = try session(doc, state, album, state, recording, state)
        let snapshot = try await api.reviewPlaylistRequests("p")
        let review = try XCTUnwrap(snapshot)
        for song in [false, true] {
            let ask = try XCTUnwrap(PlaylistAsk(review, row: review.rows.first, song: song))
            do { _ = try await api.requestMissing(ask); XCTFail() } catch is PlaylistChanged {}
        }
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }

    func testChangedEntriesAndDifferentListenerNeverPost() async throws {
        let api = try session(doc, state, doc.replacingOccurrences(of: "Band", with: "Other"), state,
                              doc, state.replacingOccurrences(of: "again", with: "first"), doc, "gone")
        let review = try await api.reviewPlaylistRequests("p")
        let ask = try XCTUnwrap(PlaylistAsk(try XCTUnwrap(review)))
        do { _ = try await session().requestMissing(ask); XCTFail() } catch is PlaylistChanged {}
        XCTAssertEqual(calls.count, 2)
        do { _ = try await api.requestMissing(ask); XCTFail() } catch is PlaylistChanged {}
        do { _ = try await api.reviewPlaylistRequests("p"); XCTFail() } catch is PlaylistChanged {}
        let unsupported = try await api.reviewPlaylistRequests("p")
        XCTAssertNil(unsupported)
        XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
    }
}
