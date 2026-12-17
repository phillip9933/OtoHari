import XCTest
@testable import OtoHariCore
@testable import OtoHariPlayback

final class TrackFeedbackTests: XCTestCase {
    func testPlayerHeartRequiresKnownStateAndCurrentSong() {
        XCTAssertNil(PlaybackMark(id: "a", field: .favorite, value: nil).target(current: "a"))
        XCTAssertEqual(PlaybackMark(id: "a", field: .favorite, value: 0).target(current: "a"), 1)
        let pending = PlaybackMark(id: "a", field: .favorite, value: 1, state: .waiting)
        XCTAssertEqual(pending.target(current: "a"), 0)
        XCTAssertNil(pending.target(current: "b"))
        XCTAssertNil(pending.target(current: nil))
        XCTAssertNil(PlaybackMark(id: "a", field: .favorite, value: 1, state: .blocked).target(current: "a"))
    }

    func testPlayerStarsClearOnlyOnRepeatAndCompactKeyOpensDetails() {
        let mark = PlaybackMark(id: "a", field: .rating, value: 4)
        XCTAssertEqual(mark.target(current: "a", star: 4), 0)
        XCTAssertEqual(mark.label(4), "Clear rating")
        XCTAssertEqual(mark.target(current: "a", star: 2), 2)
        XCTAssertEqual(PlaybackMark(id: "a", field: .rating, value: 0).target(current: "a", star: 5), 5)
        XCTAssertNil(mark.target(current: "a"))
        XCTAssertNil(mark.target(current: "a", star: 6))
        XCTAssertNil(mark.target(current: "b", star: 4))
        XCTAssertNil(PlaybackMark(id: "a", field: .rating, value: nil).target(current: "a", star: 2))
    }

    func testSeparateFieldsLatestChoiceRestartIsolationAndClear() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        defer { try? FileManager.default.removeItem(at: folder) }
        let store = OfflineLibrary(directory: folder)
        _ = try await store.updateFeedback {
            try $0.editing("a", .favorite, 1).editing("a", .rating, 4).editing("a", .rating, 3)
        }
        let cold = OfflineLibrary(directory: folder)
        let value = try await cold.loadFeedback()
        XCTAssertEqual(value.summary("a"), "♥  ★★★")
        XCTAssertEqual(value.batch(manual: false).count, 2)
        let other = try await OfflineLibrary(directory: folder.appendingPathComponent("other")).loadFeedback()
        XCTAssertTrue(other.outstanding.isEmpty)
        try await cold.clear()
        do {
            _ = try await cold.updateFeedback { try $0.editing("a", .rating, 2) }
            XCTFail("Sign-out should stop late writes")
        } catch is CancellationError {}
        let cleared = try await OfflineLibrary(directory: folder).loadFeedback()
        XCTAssertTrue(cleared.outstanding.isEmpty)
    }

    func testStaleAcknowledgementsAndReadsCannotOverwriteNewerChanges() throws {
        let ledger = try FeedbackLedger().editing("a", .rating, 1)
        let old = try XCTUnwrap(ledger.outstanding.first)
        let current = try ledger.editing("a", .rating, 1)
        let edit = try XCTUnwrap(current.outstanding.first)
        XCTAssertEqual(try current.settled(old, accepted: true).outstanding, [edit])
        XCTAssertEqual(try current.observed("a", .rating, 0, before: nil).outstanding, [edit])
        XCTAssertEqual(try current.observed("a", .rating, 0, before: edit).outstanding, [edit])
        let ok = try current.settled(edit, accepted: true)
        XCTAssertEqual(try ok.observed("a", .rating, 0, before: edit).summary("a"), "★")
        XCTAssertEqual(try ok.observed("a", .rating, 0, before: ok["a", .rating]).summary("a"), "")
        let blocked = try current.settled(edit, accepted: false)
        XCTAssertTrue(blocked.batch(manual: false).isEmpty)
        let retry = try XCTUnwrap(blocked.batch(manual: true).first)
        XCTAssertTrue(try blocked.settled(retry, accepted: true).outstanding.isEmpty)
        XCTAssertEqual(try blocked.editing("a", .rating, 0).batch(manual: false).first?.value, 0)
    }

    func testCorruptionNeverOverwritten() async throws {
        let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: folder) }
        let file = folder.appendingPathComponent("feedback.json")
        let valid = String(decoding: try FeedbackLedger().editing("a", .rating, 5).encoded(), as: UTF8.self)
        for bad in ["{}", valid.replacingOccurrences(of: #""version":1"#, with: #""version":2"#),
                    valid.replacingOccurrences(of: #""value":5"#, with: #""value":6"#),
                    valid.replacingOccurrences(of: #""id":"a""#, with: #""id":"../x""#)] {
            try Data(bad.utf8).write(to: file)
            do {
                _ = try await OfflineLibrary(directory: folder).updateFeedback { try $0.editing("b", .favorite, 1) }
                XCTFail("Unexpected overwrite")
            } catch {}
            XCTAssertEqual(try Data(contentsOf: file), Data(bad.utf8))
        }
    }
}

final class TrackFeedbackClientTests: ClientFixture {
    func testRefreshRequiresCompleteFavoritesAndPreservesConcurrentChoices() async throws {
        let before = try FeedbackLedger().editing("b", .favorite, 0)
        let current = try before.editing("a", .rating, 2)
        let page = #"{"total":2,"items":[{"id":"b","title":"Test","artist_name":"Band","album_id":"album","album_title":"Title"}]}"#
        let session = try await fixture(providers, challenge, token,
            #"{"total":2,"items":[{"id":"a","title":"Test","artist_name":"Band","album_id":"album","album_title":"Title"}],"next":"next"}"#,
            page, page).link(name: "Phone") { _ in }
        let favorites = try await session.favoriteIDs()
        XCTAssertEqual(favorites, ["a", "b"])
        XCTAssertTrue(calls.last?.url?.query?.contains("favorites=true") == true)
        let updated = try current.refreshed(before: before, ratings: ["a": 5, "b": 1], favorites: favorites)
        XCTAssertEqual(updated.summary("a"), "♥  ★★")
        XCTAssertEqual(updated.summary("b"), "★")
        XCTAssertEqual(updated.outstanding.count, 2)
        do { _ = try await session.favoriteIDs(); XCTFail("Accepted incomplete favorite list") } catch {}
    }

    func testAbsolutePutBlocksOnlyRejectionOrMismatch() async throws {
        let session = try await fixture(providers, challenge, token, "missing", "throttle", "expired-session",
            #"{"kind":"track","item_id":"a","favorited":true}"#,
            #"{"kind":"track","item_id":"a","favorited":false}"#).link(name: "Phone") { _ in }
        let edit = try XCTUnwrap(FeedbackLedger().editing("a", .favorite, 0).outstanding.first)
        let blocked = try await session.sendEdit(edit)
        XCTAssertFalse(blocked)
        XCTAssertEqual(calls.last?.url?.path, "/dn/api/v3/favorites/track/a")
        XCTAssertEqual(calls.last?.httpMethod, "PUT")
        let body = try JSONSerialization.jsonObject(with: XCTUnwrap(calls.last?.httpBody)) as? [String: Bool]
        XCTAssertEqual(body, ["favorited": false])
        do { _ = try await session.sendEdit(edit); XCTFail() } catch DNError.invalidResponse {}
        do { _ = try await session.sendEdit(edit); XCTFail() } catch DNError.signedOut {}
        let mismatch = try await session.sendEdit(edit)
        XCTAssertFalse(mismatch)
        let accepted = try await session.sendEdit(edit)
        XCTAssertTrue(accepted)
    }
}
