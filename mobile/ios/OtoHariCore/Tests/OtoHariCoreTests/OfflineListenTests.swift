import XCTest
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariPlayback
@testable import OtoHariCore

final class OfflineListenTests: XCTestCase {
    private let folder = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
    override func tearDown() { try? FileManager.default.removeItem(at: folder) }

    private func finished(_ route: PlaybackHistory.Route, heard: Int64 = 100000, position: Int64 = 100000) -> PlaybackHistory.Event? {
        var history = PlaybackHistory()
        let id = UUID()
        XCTAssertTrue(history.observe(id, id: "song", position: 0, length: 100000, playing: true, now: 0, route: route).isEmpty)
        XCTAssertTrue(history.observe(id, id: "song", position: heard, length: 100000, playing: true,
                                      now: heard, heartbeat: true, route: .live).isEmpty)
        return history.finish(id, position: position, length: nil, now: heard).first
    }

    private func offline(_ store: OfflineListenJournal) -> PlaybackHistory.Route {
        .offline(.init(account: store.account, revision: store.revision, timestamp: 1000, title: "Track", artist: "Band", album: "Album"))
    }

    private func openHistory() throws -> OfflineListenJournal {
        try NativeListenJournals.shared.open(folder: folder, clock: { 1000 })
    }

    @MainActor func testCachedProfileRoutesNewPlaysToJournalUntilDNAnswers() async throws {
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari",
            fetch: { _, _ in Reply(status: 200, data: Data(#"{"id":"listener"}"#.utf8)) },
            now: { 0 }, wait: { _ in })
        let phone = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        let journal = try openHistory()
        let routes = ListenRoutes(session: phone)
        defer { routes.close() }
        let track = Track(id: "song", title: "Song", artistName: "Band", albumId: "album", albumTitle: "Album")
        phone.policy.usingCachedProfile(true)
        routes.connect(phone, account: journal.account, journal: journal)
        routes.replay.connection(true)
        XCTAssertFalse(routes.live)
        guard case .offline(let start) = routes.route(track) else { return XCTFail("Expected a deferred listen") }
        XCTAssertEqual(start.account, journal.account)
        _ = try journal.setEnabled(false)
        guard case .silent = routes.route(track) else { return XCTFail("History is disabled") }
        _ = try await phone.homeScope()
        XCTAssertTrue(routes.live)
        guard case .live = routes.route(track) else { return XCTFail("Expected live reporting") }
    }

    func testHistoryHasOneOwnerBeforeAndAfterCreatingDirectory() throws {
        let pool = NativeListenJournals()
        let unmarked = URL(fileURLWithPath: folder.path, isDirectory: false)
        let directory = URL(fileURLWithPath: folder.path, isDirectory: true)
        let first = try pool.open(folder: unmarked)
        let second = try pool.open(folder: directory)
        XCTAssertTrue(first === second)
        _ = try second.setEnabled(false)
        XCTAssertFalse(try first.status().enabled)
        XCTAssertFalse(try pool.open(folder: unmarked).status().enabled)
    }

    func testReopenedHistoryRefreshesOnlyTheNewPlayerForThisAccount() throws {
        let pool = NativeListenJournals()
        let refreshed = expectation(description: "New player notified of the old writer")
        let first = try pool.open(folder: folder, clock: { 1000 }) { XCTFail("Retired player notified") }
        let other = try pool.open(folder: folder.appendingPathComponent("other"), clock: { 1000 }) {
            XCTFail("Wrong account notified")
        }
        let reopened = try pool.open(folder: folder, clock: { 1000 }) { refreshed.fulfill() }
        XCTAssertTrue(try first.add(XCTUnwrap(finished(offline(first))), unlessDiscarded: 0))
        wait(for: [refreshed], timeout: 3)
        XCTAssertEqual(try reopened.status().pending, 1)
        XCTAssertEqual(try other.status().pending, 0)
    }

    func testRecreatedPlayerDoesNotResurrectDiscardedListenOnLateRetry() throws {
        let first = try openHistory()
        XCTAssertTrue(try first.add(XCTUnwrap(finished(offline(first))), unlessDiscarded: 0))
        let inFlight = try XCTUnwrap(first.claim(through: first.last))
        let reopened = try openHistory()
        _ = try reopened.discard()
        XCTAssertFalse(first.permits(inFlight))
        try first.retry(inFlight)
        XCTAssertEqual(try OfflineListenJournal(folder: folder, clock: { 1000 }).status().pending, 0)
    }

    func testRecreatedPlayerSeesLateWritesAndProtectsPrivacy() throws {
        let first = try openHistory()
        let event = try XCTUnwrap(finished(offline(first)))
        let reopened = try openHistory()
        XCTAssertTrue(try first.add(event, unlessDiscarded: 0))
        XCTAssertEqual(try reopened.status().pending, 1)
        _ = try reopened.setEnabled(false)
        XCTAssertFalse(try first.add(XCTUnwrap(finished(offline(first))), unlessDiscarded: 0))
        let persisted = try OfflineListenJournal(folder: folder, clock: { 1000 }).status()
        XCTAssertFalse(persisted.enabled)
        XCTAssertEqual(persisted.pending, 1)
    }

    func testRecreatedPlayerDrainsPendingHistoryOnceOnOptIn() throws {
        let retired = try openHistory()
        let event = try XCTUnwrap(finished(offline(retired)))
        let reopened = try openHistory()
        XCTAssertTrue(try retired.add(event, unlessDiscarded: 0))
        _ = try reopened.setEnabled(false)
        let submitted = expectation(description: "One completed song after reconnect and opt-in")
        submitted.assertForOverFulfill = true
        let replay = OfflineListenReplay(send: { request, body, permission in
            XCTAssertTrue(permission.allows)
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer new-session")
            XCTAssertEqual(request.url?.path, "/dn/api/v3/scrobble/submit")
            let report = try? JSONSerialization.jsonObject(with: body) as? [String: Any]
            XCTAssertEqual(report?["track_id"] as? String, "song")
            XCTAssertEqual(report?["timestamp"] as? Int, 1000)
            submitted.fulfill()
            return false
        })
        defer { replay.authorize(nil) }
        let session = try XCTUnwrap(OfflineListenReplay.Session(server: "https://music.example/dn",
            token: "new-session", user: reopened.account, account: reopened.account, journal: reopened,
            offlineOnly: { false }))
        replay.authorize(session)
        replay.connection(true)
        XCTAssertNil(try retired.claim(through: retired.last))
        XCTAssertEqual(try reopened.status().pending, 1)
        _ = try reopened.setEnabled(true)
        replay.policyChanged()
        wait(for: [submitted], timeout: 3)
        XCTAssertEqual(try retired.status().pending, 0)
        XCTAssertEqual(try OfflineListenJournal(folder: folder, clock: { 1000 }).status().pending, 0)
    }

    func testOfflineGateExpiryAndCrashAfterClaim() throws {
        let store = try OfflineListenJournal(folder: folder, clock: { 1000 })
        XCTAssertNil(finished(offline(store), heard: 5000))
        XCTAssertNil(finished(offline(store), position: 10000))
        let event = try XCTUnwrap(finished(offline(store)))
        XCTAssertTrue(try store.add(event, unlessDiscarded: 0))
        XCTAssertFalse(try store.add(event, unlessDiscarded: 0))
        XCTAssertEqual(try OfflineListenJournal(folder: folder, clock: { 1000 }).status().pending, 1)
        let claim = try XCTUnwrap(store.claim(through: store.last))
        XCTAssertEqual(try OfflineListenJournal(folder: folder, clock: { 1000 }).status().pending, 0)
        try store.retry(claim)
        let afterExpiry = try OfflineListenJournal(folder: folder, clock: { 1001 + OfflineListenJournal.maxAge })
        XCTAssertEqual(try afterExpiry.status().pending, 0)
    }

    func testChangedPrivacyAndDiscardPreventLateWrites() throws {
        let store = try OfflineListenJournal(folder: folder, clock: { 1000 })
        let event = try XCTUnwrap(finished(offline(store)))
        _ = try store.setEnabled(false)
        _ = try store.setEnabled(true)
        XCTAssertFalse(try store.add(event, unlessDiscarded: 0))
        let allowed = try XCTUnwrap(finished(offline(store)))
        XCTAssertTrue(try store.add(allowed, unlessDiscarded: 0))
        let claim = try XCTUnwrap(store.claim(through: store.last))
        _ = try store.discard()
        XCTAssertFalse(store.permits(claim))
        try store.retry(claim)
        XCTAssertFalse(try store.add(allowed, unlessDiscarded: 0))
        XCTAssertEqual(try store.status().pending, 0)
    }

    func testReconnectUsesOneAuthenticatedSubmissionUnderBasePath() throws {
        let store = try OfflineListenJournal(folder: folder, clock: { 1000 })
        let submitted = expectation(description: "scrobble")
        submitted.assertForOverFulfill = true
        let replay = OfflineListenReplay(send: { request, body, permission in
            XCTAssertTrue(permission.allows)
            XCTAssertEqual(request.url?.absoluteString, "https://music.example/dn/api/v3/scrobble/submit")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture")
            let payload = try? JSONSerialization.jsonObject(with: body) as? [String: Any]
            XCTAssertEqual(payload?["timestamp"] as? Int, 1000)
            XCTAssertEqual(payload?["sent_at_ms"] as? Int, 1_000_456)
            XCTAssertEqual(payload?["track_id"] as? String, "song")
            XCTAssertEqual(payload?["album_name"] as? String, "Album")
            submitted.fulfill()
            return false
        }, nowMs: { 1_000_456 })
        let owner = try XCTUnwrap(OfflineListenReplay.Session(server: "https://music.example/dn", token: "fixture",
            user: store.account, account: store.account, journal: store, offlineOnly: { false }))
        replay.authorize(owner)
        replay.connection(false)
        let route = replay.route(owner, title: "Track", artist: "Artist", album: "Album")
        XCTAssertTrue(try store.add(try XCTUnwrap(finished(route)), unlessDiscarded: 0))
        replay.connection(true)
        wait(for: [submitted], timeout: 2)
        XCTAssertEqual(try store.status().pending, 0)
        replay.authorize(nil)
        XCTAssertFalse(replay.live(owner))
        XCTAssertNil(finished(replay.route(owner, title: "Track", artist: "Artist", album: "Album")))
    }

    func testReplayUsesFreshClockWithoutChangingTheStoredPlay() throws {
        let store = try openHistory()
        XCTAssertTrue(try store.add(XCTUnwrap(finished(offline(store))), unlessDiscarded: 0))
        let prior = try XCTUnwrap(store.claim(through: store.last))
        let archived = try XCTUnwrap(JSONSerialization.jsonObject(with: prior.row.body) as? [String: Any])
        XCTAssertNil(archived["sent_at_ms"])
        try store.retry(prior)
        let submitted = expectation(description: "Replay after a delay")
        let replay = OfflineListenReplay(send: { _, body, _ in
            let report = try? JSONSerialization.jsonObject(with: body) as? [String: Any]
            XCTAssertEqual(report?["timestamp"] as? Int, 1000)
            XCTAssertEqual(report?["sent_at_ms"] as? Int, 1_500_123)
            XCTAssertEqual(report?["track_id"] as? String, "song")
            XCTAssertEqual(report?["duration_ms"] as? Int, 100000)
            submitted.fulfill()
            return false
        }, nowMs: { 1_500_123 })
        defer { replay.authorize(nil) }
        let owner = try XCTUnwrap(OfflineListenReplay.Session(server: "https://music.example", token: "fixture",
            user: store.account, account: store.account, journal: store, offlineOnly: { false }))
        replay.authorize(owner)
        replay.connection(true)
        wait(for: [submitted], timeout: 3)
        XCTAssertEqual(try store.status().pending, 0)
    }

    func testLongJournalSurvivesRestartAndSafeRetryWithoutReordering() throws {
        let total = 256
        let original = try OfflineListenJournal(folder: folder, clock: { 1000 })
        for index in 0..<total {
            let route = PlaybackHistory.Route.offline(.init(account: original.account,
                revision: original.revision, timestamp: 1000, title: String(index), artist: "Band", album: ""))
            XCTAssertTrue(try original.add(XCTUnwrap(finished(route)), unlessDiscarded: 0))
        }
        let store = try OfflineListenJournal(folder: folder, clock: { 2000 })
        XCTAssertEqual(try store.status().pending, total)
        let interrupted = try XCTUnwrap(store.claim(through: store.last))
        try store.retry(interrupted)
        try store.retry(interrupted)
        XCTAssertEqual(try store.status().pending, total)
        let client = try DroppedNeedle(address: "https://music.example/dn", clientID: "otohari",
            fetch: { _, _ in throw DNError.invalidResponse }, now: { 0 }, wait: { _ in })
            .withProxy(id: "fixture-id", secret: "fixture-secret")
        let phone = DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "Phone")
        let headers = phone.replayHeaders
        let other = URLRequest(url: try XCTUnwrap(URL(string: "https://other.example/dn/api/v3/scrobble/submit")))
        XCTAssertNil(headers(other).value(forHTTPHeaderField: "CF-Access-Client-Secret"))
        let submitted = expectation(description: "Ordered authenticated replay")
        submitted.expectedFulfillmentCount = total
        submitted.assertForOverFulfill = true
        final class Counter: @unchecked Sendable {
            // Read and increment only on the serial replay worker.
            var next = 0
        }
        let count = Counter()
        let replay = OfflineListenReplay(send: { request, body, _ in
            let call = headers(request)
            XCTAssertEqual(call.url?.absoluteString, "https://music.example/dn/api/v3/scrobble/submit")
            XCTAssertEqual(call.value(forHTTPHeaderField: "CF-Access-Client-Id"), "fixture-id")
            XCTAssertEqual(call.value(forHTTPHeaderField: "Authorization"), "Bearer fixture")
            let row = try? JSONSerialization.jsonObject(with: body) as? [String: Any]
            XCTAssertEqual(row?["track_name"] as? String, String(count.next))
            count.next += 1
            submitted.fulfill()
            return false
        }, nowMs: { 2_000_000 })
        defer { replay.authorize(nil) }
        let owner = try XCTUnwrap(OfflineListenReplay.Session(server: "https://music.example/dn",
            token: "fixture", user: store.account, account: store.account, journal: store, offlineOnly: { false }))
        replay.connection(false)
        replay.authorize(owner)
        replay.connection(true)
        replay.connection(true, pathChanged: true)
        wait(for: [submitted], timeout: 15)
        XCTAssertEqual(try OfflineListenJournal(folder: folder, clock: { 2000 }).status().pending, 0)
    }

    func testAmbiguousResponsesAreNeverReplayed() throws {
        let url = try XCTUnwrap(URL(string: "https://music.example"))
        func retry(_ code: Int, _ body: String) throws -> Bool {
            let response = try XCTUnwrap(HTTPURLResponse(url: url, statusCode: code, httpVersion: nil, headerFields: ["Content-Type":"application/json"]))
            return OfflineListenPost.rejected(response, Data(body.utf8))
        }
        XCTAssertTrue(try retry(401, #"{"error":{"code":"UNAUTHORIZED"}}"#))
        XCTAssertTrue(try retry(200, #"{"accepted":false,"services":{}}"#))
        XCTAssertFalse(try retry(200, #"{"accepted":false}"#))
        XCTAssertFalse(try retry(500, #"{"accepted":false,"services":{}}"#))
        XCTAssertFalse(try retry(200, #"{"accepted":true}"#))
    }
}
