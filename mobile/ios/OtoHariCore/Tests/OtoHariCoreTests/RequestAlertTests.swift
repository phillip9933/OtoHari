import XCTest
import Foundation
@testable import OtoHariCore

final class RequestAlertTests: ClientFixture {
    private let member = #"{"id":"me","role":"user"}"#
    private let admin = #"{"id":"me","role":"admin"}"#
    private let empty = #"{"items":[]}"#
    private let none = #"{"page":1,"total_pages":1,"items":[]}"#
    private let scope = "opaque-scope"
    private let access = AlertAccess(scope: "opaque-scope", viewer: "me", enabled: true, authorized: true, requestsAllowed: true)

    private func item(_ n: Int, _ status: String, _ at: Int, owner: String = "me", kind: String = "album") -> String {
        let id = String(format: "11111111-1111-4111-8111-%012d", n)
        return """
        {"musicbrainz_id":"\(id)","user_id":"\(owner)","request_kind":"\(kind)","requested_at":\(at),
         "status":"\(status)","album_title":"Private"}
        """
    }

    private func history(_ rows: String...) -> String {
        #"{"page":1,"total_pages":1,"items":[\#(rows.joined(separator: ","))]}"#
    }

    func testSilentBaselineAndMemberHistoryIncludingCoRequests() async throws {
        let first = history(item(1, "completed", 80))
        let later = history(item(2, "failed", 81), item(1, "imported", 80),
                            item(3, "fulfilled", 80, owner: "other", kind: "track"), item(5, "partial", 2))
        let retry = history(item(6, "rejected", 82), item(2, "imported", 81), item(3, "imported", 80))
        let api = try fixture(providers, challenge, token,
                              member, history(item(5, "queued", 2)), first, member,
                              member, empty, later, member,
                              member, empty, later, member,
                              member, empty, retry, member,
                              member, empty, retry, member)
        let session = try await api.link(name: "Phone") { _ in }
        var saved: Data?
        for expected in [AlertNews(), AlertNews(arrived: 1, partial: 1), AlertNews(), AlertNews(arrived: 1, declined: 1), AlertNews()] {
            let update = try await session.pollRequestAlerts(scope: scope, saved: saved)
            XCTAssertEqual(update.news, expected)
            saved = try update.checkpoint(personalSent: true, approvalsSent: true)
            let data = String(decoding: try XCTUnwrap(saved), as: UTF8.self)
            for forbidden in ["Private", server, "test", "Bearer"] { XCTAssertFalse(data.contains(forbidden)) }
        }
        let requests = calls.dropFirst(3)
        XCTAssertTrue(requests.allSatisfy { $0.httpMethod == "GET" })
        XCTAssertTrue(requests.contains { $0.url?.query == "mine_only=true" })
        XCTAssertTrue(requests.contains { $0.url?.query?.contains("page_size=100") == true })
        XCTAssertFalse(requests.contains { $0.url?.query?.contains("requester") == true })
    }

    func testApprovalGroupingOwnerCheckLaneFailureAndDeliveryRetry() async throws {
        let cards = """
        {"cards":[{"id":"11111111-1111-4111-8111-111111111111","source":"playlist","name":"Private",
        "waiting":1,"requester_name":"Private","created_at":"now","items":[{"musicbrainz_id":"11111111-1111-4111-8111-000000000001",
        "title":"Private","artist_name":"Private"}]}],
        "library_adds":[{"id":"adds:b","user_id":"b","created_at":"now","requester_name":"B","waiting":2,
        "items":[{"album_id":"one","title":"First","artist_name":"A","asked_at":"now"},
                 {"album_id":"two","title":"Second","artist_name":"A","asked_at":"later"}]}]}
        """
        let singles = history(item(1, "pending", 10), item(2, "pending", 11, kind: "track"))
        let later = history(item(6, "imported", 9), item(7, "imported", 8, owner: "other"))
        let api = try fixture(providers, challenge, token,
                              admin, empty, empty, #"{"cards":[]}"#, none, admin,
                              admin, "lost-network", singles, cards, admin,
                              admin, empty, singles, cards, later, admin,
                              admin, empty, "lost-network", later, admin,
                              admin, empty, singles, cards, later, admin)
        let session = try await api.link(name: "Phone") { _ in }
        var saved: Data?
        let expected = [AlertNews(), AlertNews(approvals: 4), AlertNews(arrived: 1, approvals: 4), AlertNews(arrived: 1), AlertNews()]
        for (index, news) in expected.enumerated() {
            let update = try await session.pollRequestAlerts(scope: scope, saved: saved)
            XCTAssertEqual(update.news, news)
            saved = try update.checkpoint(personalSent: index != 2, approvalsSent: index != 1)
        }
        XCTAssertTrue(calls.contains { $0.url?.query?.contains("requester=mine") == true })
    }

    func testAuthOfflineRoleOrOwnerChangeInvalidatesCheck() async throws {
        let api = try fixture(providers, challenge, token, member, empty, none, member,
                              member, member, "expired-session", "guest-forbidden",
                              member, empty, none, admin, #"{"id":"other","role":"user"}"#)
        let session = try await api.link(name: "Phone") { _ in }
        let first = try await session.pollRequestAlerts(scope: scope, saved: nil)
        let saved = try first.checkpoint(personalSent: true, approvalsSent: true)
        session.policy.offlineOnly = true
        let count = calls.count
        do { _ = try await session.pollRequestAlerts(scope: scope, saved: saved); XCTFail() }
        catch is CancellationError {}
        XCTAssertEqual(count, calls.count)
        session.policy.offlineOnly = false
        do { _ = try await session.pollRequestAlerts(scope: "new", saved: saved); XCTFail() }
        catch DNError.denied {}
        do { _ = try await session.pollRequestAlerts(scope: scope, saved: saved); XCTFail() }
        catch DNError.signedOut {}
        do { _ = try await session.pollRequestAlerts(scope: scope, saved: saved); XCTFail() }
        catch DNError.denied {}
        do { _ = try await session.pollRequestAlerts(scope: scope, saved: saved); XCTFail() }
        catch AlertError.stale {}
        do { _ = try await session.pollRequestAlerts(scope: scope, saved: saved); XCTFail() }
        catch DNError.denied {}
    }

    func testLateDeliveryAndRevokedPermission() async throws {
        var monitor = AlertMonitor()
        var current = access
        current.enabled = false
        XCTAssertNil(monitor.begin(current))
        let first = try XCTUnwrap(monitor.begin(access))
        let update = try await first.evaluate(active: []) { _ in .init(page: 1, total_pages: 1, items: []) }
        monitor.reset()
        _ = try XCTUnwrap(monitor.begin(access))
        XCTAssertThrowsError(try monitor.finish(update, current: access, personalSent: true, approvalsSent: true))
        let next = try XCTUnwrap(monitor.begin(access))
        let result = try await next.evaluate(active: []) { _ in .init(page: 1, total_pages: 1, items: []) }
        current = access
        current.authorized = false
        XCTAssertFalse(monitor.valid(result, current: current))
        XCTAssertThrowsError(try monitor.finish(result, current: current, personalSent: true, approvalsSent: true))
        XCTAssertNil(monitor.checkpoint)
    }

    func testBoundedHistoryContinuationOverlapsOnePage() async throws {
        var monitor = AlertMonitor()
        let first = try XCTUnwrap(monitor.begin(access))
        let watched = try JSONDecoder().decode(AlertRow.self, from: Data(item(1, "queued", 1).utf8))
        let baseline = try await first.evaluate(active: [watched]) { _ in .init(page: 1, total_pages: 1, items: []) }
        try monitor.finish(baseline, current: access, personalSent: true, approvalsSent: true)
        var total = 0
        for iteration in 0..<5 {
            let length = iteration == 0 ? 701 : 703
            var requests = 0
            let poll = try XCTUnwrap(monitor.begin(access))
            let plan = try await poll.evaluate(active: []) { index in
                requests += 1
                let end = length - (index - 1) * 100
                let rows = try stride(from: end, through: max(1, end - 99), by: -1).map {
                    try JSONDecoder().decode(AlertRow.self, from: Data(item($0, "imported", $0).utf8))
                }
                return AlertPage(page: index, total_pages: (length + 99) / 100, items: rows)
            }
            total += plan.news.arrived
            XCTAssertLessThanOrEqual(requests, 4)
            try monitor.finish(plan, current: access, personalSent: true, approvalsSent: true)
            monitor = try AlertMonitor(saved: XCTUnwrap(monitor.saved()), access: access)
            if iteration == 0 { XCTAssertEqual(total, 400); XCTAssertEqual(monitor.checkpoint?.resume, 4) }
        }
        XCTAssertEqual(total, 703)
    }
}
