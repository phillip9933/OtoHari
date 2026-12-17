import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class ServerAdministrationTests: XCTestCase {
    private typealias Response = (Int, String)
    private let root = "https://example.test/sub/dn"
    private var calls = [URLRequest]()
    private func client(_ responses: [Response]) throws -> DroppedNeedle {
        calls.removeAll()
        return try DroppedNeedle(address: root, clientID: "app", fetch: { call, _ in
            let index = self.calls.count
            self.calls.append(call)
            guard responses.indices.contains(index) else { XCTFail("Unexpected request"); throw DNError.invalidResponse }
            return Reply(status: responses[index].0, data: Data(responses[index].1.utf8))
        }, now: { 0 }, wait: { _ in })
    }

    private func session(_ dn: DroppedNeedle) -> DroppedNeedle.LibrarySession {
        .init(client: dn, token: "token", device: "phone")
    }

    private func rejects<T>(_ action: () async throws -> T, line: UInt = #line) async {
        do { _ = try await action(); XCTFail("Expected rejection", line: line) } catch {}
    }

    private let administrator = #"{"role":"admin","id":"owner"}"#
    private let listener = #"{"role":"user","id":"listener"}"#
    private let stats = #"{"total_artists":1,"total_albums":2,"total_tracks":5,"total_size_bytes":1500,"favorite_artists":0,"favorite_albums":0,"favorite_tracks":0,"format_breakdown":{}}"#
    private let settings = #"{"enabled":true,"policy_revision":"a/b+1=","roots":["private"]}"#
    private let current = #"{"active":null,"queued":{"kind":"incremental","state":"queued","queued_at":1745000000}}"#
    private let history = #"{"items":[{"kind":"incremental","state":"completed","queued_at":1744000000}]}"#
    private let work = #"{"queues":[{"kind":"audio","queued":7,"running":1,"failed":2}],"jobs":[{"name":"cache","state":"healthy","last_heartbeat_at":1744000000000,"last_error":"TIMEOUT"}]}"#
    private let providers = #"{"calls":[{"source":"catalog","priority":"image_fetch","outcome":"success","calls":5000000000,"calls_last_minute":7}],"limiters":[{"source":"catalog","remaining":2,"burst":4,"per_second":0.5}]}"#

    private func review(_ value: String? = nil) -> [Response] {
        [administrator, value ?? settings, stats, current, history].map { (200, $0) }
    }

    func testChecksRoleBeforeAdminReadsAndHonorsOffline() async throws {
        let account = try session(client([(200,listener), (200,"{}"), (200,listener)]))
        let allowed = try await account.isServerAdmin()
        XCTAssertFalse(allowed)
        await rejects { try await account.serverDiagnostics() }
        await rejects { try await account.libraryScans() }
        account.policy.offlineOnly = true
        await rejects { try await account.serverDiagnostics() }
        XCTAssertEqual(calls.count, 3)
        XCTAssertTrue(calls.allSatisfy { $0.url?.absoluteString == root + "/api/v3/me" })
    }

    func testDiagnosticsKeepRateLimitsAndHeartbeatUnits() async throws {
        let account = try session(client([(200,administrator), (200,work), (200,providers)]))
        let state = try await account.serverDiagnostics()
        XCTAssertEqual(7, state.queues.first?.queued)
        XCTAssertEqual(1744000000000, state.jobs.first?.lastHeartbeatAt)
        XCTAssertEqual("TIMEOUT", state.jobs.first?.lastError)
        XCTAssertEqual(5000000000, state.calls.first?.calls)
        XCTAssertEqual(0.5, state.limiters.first?.perSecond)
        XCTAssertEqual(calls.compactMap { $0.url?.absoluteString }, ["me","admin/queue-stats","admin/provider-stats"].map { root + "/api/v3/" + $0 })
        let bad = try session(client([(200,administrator), (200,work), (200,providers.replacingOccurrences(of: "0.5", with: "-1"))]))
        await rejects { try await bad.serverDiagnostics() }
    }

    func testScanUsesReviewedRevisionAndProxyPathOnce() async throws {
        for expected in [ScanResult.started, .queued, .coalesced, .expanded, .conflict, .changed] {
            let answer: Response = expected == .changed ? (409, "{}") : (202, #"{"disposition":"\#(expected.rawValue)"}"#)
            let account = try session(client(review() + [(200,administrator), answer]))
            let before = try await account.libraryScans()
            XCTAssertTrue(before.busy && before.canScan)
            XCTAssertEqual(5, before.stats.totalTracks)
            XCTAssertEqual("completed", before.recent.first?.state)
            XCTAssertEqual(1745000000, before.queued?.queuedAt)
            XCTAssertEqual(calls.last?.url?.query, "limit=5")
            XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
            let result = try await account.startLibraryScan(before)
            XCTAssertEqual(result, expected)
            XCTAssertEqual(calls.count, 7)
            let post = try XCTUnwrap(calls.last)
            XCTAssertEqual(post.httpMethod, "POST")
            XCTAssertEqual(post.url?.absoluteString, root + "/api/v3/library/scan/runs")
            let body = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(post.httpBody)) as? [String: Any])
            XCTAssertEqual(body.count, 3)
            XCTAssertEqual(body["kind"] as? String, "incremental")
            XCTAssertEqual(body["scope_ids"] as? [String], [])
            XCTAssertEqual(body["expected_policy_revision"] as? String, "a/b+1=")
        }
    }

    func testNoWriteWithRevokedRoleChangedAccountOrMissingPolicy() async throws {
        for changed in [listener, administrator.replacingOccurrences(of: "owner", with: "other")] {
            let account = try session(client(review() + [(200,changed)]))
            let snapshot = try await account.libraryScans()
            await rejects { try await account.startLibraryScan(snapshot) }
            XCTAssertTrue(calls.allSatisfy { $0.httpMethod == "GET" })
        }
        for policy in [#"{"enabled":true}"#, settings.replacingOccurrences(of: "true", with: "false")] {
            let account = try session(client(review(policy)))
            let snapshot = try await account.libraryScans()
            XCTAssertFalse(snapshot.canScan)
            await rejects { try await account.startLibraryScan(snapshot) }
            XCTAssertEqual(calls.count, 5)
        }
        let snapshot = try await session(client(review())).libraryScans()
        let other = try session(client([]))
        await rejects { try await other.startLibraryScan(snapshot) }
        XCTAssertTrue(calls.isEmpty)
    }
}
