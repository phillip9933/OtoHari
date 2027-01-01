import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class AlbumBatchTests: XCTestCase {
    private var writes: [[String]] = []
    private var user = "listener"
    private var revision = 1
    private var pending = "waiting"
    private func session() throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://example.test", clientID: "otohari", fetch: { call, _ in
            let url = try XCTUnwrap(call.url)
            let key = url.lastPathComponent
            if call.httpMethod != "GET" {
                XCTAssertEqual(url.path, "/api/v3/me/library/albums")
                let json = try JSONDecoder().decode([String: [String]].self, from: XCTUnwrap(call.httpBody))
                self.writes.append([call.httpMethod!] + (try XCTUnwrap(json["album_ids"])))
                if call.httpMethod == "DELETE" { return Reply(status: 204, data: Data()) }
                let receipt = #"{"albums":[{"id":"b","place":"waiting"},{"id":"a","place":"not_held"}]}"#
                return Reply(status: 200, data: Data(receipt.utf8))
            }
            if key == "me" {
                let profile = #"{"id":"\#(self.user)","role":"user","library_mode":"own","adds_need_approval":true}"#
                return Reply(status: 200, data: Data(profile.utf8))
            }
            let place = key == "c" ? "yours" : key == "d" ? self.pending : "on_server"
            let row = #"{"id":"\#(key)","title":"Record","place":"\#(place)","listing_revision":\#(self.revision),"track_count":8,"expected_track_count":10}"#
            return Reply(status: 200, data: Data(row.utf8))
        }, now: { 0 }, wait: { _ in })
        return DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
    }
    private func albums(_ ids: String...) -> [Pin] { ids.map { Pin(.album, $0, "Record") } }

    func testSeparateActionsPreserveSubsetAndReportPartialResults() async throws {
        let api = try session()
        _ = try await api.refreshAccess()
        let groups = try await api.reviewAlbums(albums("b", "c", "a", "d"))
        guard groups.count == 3 else { return XCTFail() }
        XCTAssertEqual(groups[0].selected, 4)
        XCTAssertTrue(groups[0].rows.allSatisfy(\.partial) && groups[0].needsApproval)
        let result = try await api.applyAlbums(groups[0])
        XCTAssertEqual(result, AlbumChanges(added: 0, waiting: 1, unavailable: 1, removalRequested: 0))
        for group in groups.dropFirst() {
            let removed = try await api.applyAlbums(group)
            XCTAssertEqual(removed.removalRequested, 1)
        }
        XCTAssertEqual(writes, [["POST", "b", "a"], ["DELETE", "c"], ["DELETE", "d"]])
    }

    func testPendingApprovalOrOtherLoginCannotRemoveMusic() async throws {
        let api = try session()
        _ = try await api.refreshAccess()
        let groups = try await api.reviewAlbums(albums("d"))
        let review = try XCTUnwrap(groups.first)
        do { _ = try await session().applyAlbums(review); XCTFail() } catch is RequestChanged {}
        pending = "yours"
        do { _ = try await api.applyAlbums(review); XCTFail() } catch is RequestChanged {}
        pending = "waiting"
        revision += 1
        do { _ = try await api.applyAlbums(review); XCTFail() } catch is RequestChanged {}
        revision -= 1
        user = "other"
        do { _ = try await api.applyAlbums(review); XCTFail() } catch is RequestChanged {}
        XCTAssertTrue(writes.isEmpty)
    }

    func testInvalidBoundsAndUnexpectedReceiptsFailClosed() async throws {
        let api = try session()
        _ = try await api.refreshAccess()
        for selection in [[], albums("a", "A"), [Pin(.artist, "id", "Artist")], (0..<101).map { Pin(.album, "id\($0)", "Album") }] {
            do { _ = try await api.reviewAlbums(selection); XCTFail() } catch DNError.invalidResponse {}
        }
        XCTAssertTrue(writes.isEmpty)
        let groups = try await api.reviewAlbums(albums("a", "b"))
        do { _ = try await api.applyAlbums(XCTUnwrap(groups.first)); XCTFail() } catch DNError.invalidResponse {}
        do { _ = try await api.applyAlbums(XCTUnwrap(groups.first)); XCTFail() } catch is RequestChanged {}
        XCTAssertEqual(writes.count, 1)
    }
}
