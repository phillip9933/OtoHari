import XCTest
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class BoardRefreshTests: XCTestCase {
    private let legacy = #"{"pages":{"discover":[{"key":"top_picks","enabled":false}]}}"#
    private let modern = #"{"pages":{"discover":[{"key":"top_picks","enabled":true},{"key":"weekly_set","enabled":false}]}}"#
    private let first = #"{"items":[{"id":"1","title":"First","album_id":"a","artist_name":"Band","album_title":"A"}],"next":"part2"}"#
    private let empty = #"{"items":[]}"#
    private var calls = [URLRequest]()

    private func session(_ responses: (Int, String)...) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: "https://example.org/dn", clientID: "otohari-tv",
            fetch: { request, _ in
                self.calls.append(request)
                let (status, body) = responses[self.calls.count - 1]
                if status == 401 { throw DNError.signedOut }
                return Reply(status: status, data: Data(body.utf8))
            }, now: { 0 }, wait: { _ in })
        return DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "TV")
    }

    func testOnlyLiveLegacyRegistryTriggersBackgroundRebuild() async throws {
        let api = try session((200, legacy), (202, #"{"status":"ok"}"#), (200, modern), (404, ""), (200, "{}"))
        let queued = try await api.requestDiscoverRefresh()
        XCTAssertTrue(queued)
        for _ in 0..<3 {
            let skipped = try await api.requestDiscoverRefresh()
            XCTAssertFalse(skipped)
        }
        XCTAssertEqual(calls.map(\.httpMethod), ["GET", "POST", "GET", "GET", "GET"])
        XCTAssertEqual(calls[1].url?.path, "/dn/api/v3/discover/refresh")
        XCTAssertNil(calls[1].httpBody)
        XCTAssertTrue(calls.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer fixture" })
    }

    func testOfflineOrExpiredSessionCannotTriggerRebuild() async throws {
        let api = try session((401, ""))
        api.policy.offlineOnly = true
        let queued = try await api.requestDiscoverRefresh()
        XCTAssertFalse(queued)
        XCTAssertTrue(calls.isEmpty)
        api.policy.offlineOnly = false
        do {
            _ = try await api.requestDiscoverRefresh()
            XCTFail("Expired session was ignored")
        } catch DNError.signedOut {}
        XCTAssertEqual(calls.map(\.httpMethod), ["GET"])
    }

    func testRebuildFailureIsNotAcceptedOrRetried() async throws {
        let api = try session((200, legacy), (503, ""), (200, legacy), (202, #"{"status":"failed"}"#))
        for _ in 0..<2 {
            do {
                _ = try await api.requestDiscoverRefresh()
                XCTFail("Unconfirmed rebuild")
            } catch DNError.invalidResponse {}
        }
        XCTAssertEqual(calls.count, 4)
    }

    func testRefreshKeepsFailedRowAndCursorButClearsSuccessfulEmptyRow() async throws {
        let api = try session((200, first), (200, first), (503, ""), (200, empty), (503, ""), (200, empty))
        let shelves: [HomeShelf] = [.favorites, .rated]
        let old = try await api.homePicks(shelves)
        let result = try await api.homePicks(shelves)
        XCTAssertTrue(old.replacing(result).visible.isEmpty)
        let refreshed = old.replacing(result, keepUnavailable: true)
        XCTAssertEqual(refreshed.visible, [.favorites])
        XCTAssertEqual(refreshed.unavailable, [.favorites])
        XCTAssertEqual(refreshed.songs(.favorites).map(\.id), ["1"])
        XCTAssertEqual(refreshed.continuation(.favorites)?.cursor, "part2")
        XCTAssertNil(refreshed.continuation(.rated))
        let retry = try await refreshed.replacing(api.homePicks(refreshed.unavailable), keepUnavailable: true)
        XCTAssertEqual(retry.visible, [.favorites])
        let cleared = try await retry.replacing(api.homePicks(retry.unavailable), keepUnavailable: true)
        XCTAssertTrue(cleared.visible.isEmpty)
        XCTAssertTrue(cleared.unavailable.isEmpty)
        XCTAssertNil(cleared.continuation(.favorites))
    }
}
