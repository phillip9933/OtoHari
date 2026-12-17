import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

private let watchDoc = #"{"items":[{"musicbrainz_id":"11111111-1111-4111-8111-111111111111","kind":"partial","state":"watching","created_at":44,"artist_name":"Artist","album_title":"Record","user_name":"Private","next_check_at":1440,"new_candidate_count":2}],"count":1,"retrying":[{"musicbrainz_id":"11111111-1111-4111-8111-111111111111","retry_count":2,"max_attempts":5,"next_retry_at":1500}]}"#
private let watchUser = #"{"id":"a","role":"user"}"#

final class WantedClientTests: ClientFixture {
    func testWatchesRespectListenerAndCheckAgainBeforeWriting() async throws {
        let session = try await fixture(providers, challenge, token, watchUser, watchDoc, watchUser, watchDoc,
                                        #"{"success":true}"#).link(name: "TV") { _ in }
        let list = try await session.wanted()
        let row = try XCTUnwrap(list.watches.first)
        XCTAssertEqual(row.detail, "Artist")
        XCTAssertEqual(row.album.group, row.id)
        XCTAssertEqual(row.album.artist, "Artist")
        XCTAssertEqual(row.album.title, "Record")
        XCTAssertFalse(row.album.requestable)
        XCTAssertEqual(list.retries.first?.album.artist, "")
        XCTAssertTrue(row.status.contains("Missing tracks · 2 new matches"))
        XCTAssertEqual(row.actions, [.check, .stop, .seen, .remove])
        XCTAssertEqual(list.retries.first?.actions, [])
        XCTAssertEqual(list.retries.first?.due, Date(timeIntervalSince1970: 1500))
        XCTAssertFalse(list.canClear)
        try await session.changeWatch(row, action: .check)
        XCTAssertEqual(calls.last?.httpMethod, "POST")
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/requests/wanted/11111111-1111-4111-8111-111111111111/resume")
    }

    func testReplacedWatchCannotBeRemoved() async throws {
        let changed = watchDoc.replacingOccurrences(of: ":44,", with: ":45,")
        let session = try await fixture(providers, challenge, token, watchUser, watchDoc, watchUser, changed).link(name: "TV") { _ in }
        let list = try await session.wanted()
        do {
            try await session.changeWatch(list.watches[0], action: .remove)
            XCTFail("Watch was replaced")
        } catch is RequestChanged {}
        XCTAssertTrue(calls.dropFirst(3).allSatisfy { $0.httpMethod == "GET" })
    }

    func testFinishedWatchesRequireUnchangedScopeAndCount() async throws {
        let stopped = watchDoc.replacingOccurrences(of: "watching", with: "stopped")
        let session = try await fixture(providers, challenge, token, watchUser, stopped, watchUser, stopped,
                                        #"{"removed":1}"#).link(name: "TV") { _ in }
        let list = try await session.wanted()
        XCTAssertTrue(list.canClear)
        XCTAssertTrue(list.watches[0].actions.contains(.resume))
        try await session.clearFinishedWatches(list)
        XCTAssertTrue(calls.last?.url?.path.hasSuffix("/requests/wanted/clear-finished") == true)
    }

    func testForeignWatchIsReadOnlyForNonAdmin() async throws {
        let doc = watchDoc.replacingOccurrences(of: "user_name", with: #"user_id":"b","user_name"#)
        let session = try await fixture(providers, challenge, token, watchUser, doc).link(name: "TV") { _ in }
        let list = try await session.wanted()
        XCTAssertTrue(list.watches[0].actions.isEmpty)
    }
}
