import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class SessionJournalTests: XCTestCase {
    private let client = "otohari-tv"
    private let now = Date(timeIntervalSince1970: 100)
    private func account(_ name: String = "one", token: String = "token") throws -> DroppedNeedle.LibrarySession {
        let host = try DroppedNeedle(address: "https://\(name).example/dn", clientID: client)
            .withProxy(id: "fixture-id", secret: "fixture-secret")
        return .init(client: host, token: token, device: "TV")
    }
    private func saved() throws -> SessionJournal {
        var raw: Data?
        try account().saveToVault { raw = $0 }
        return try SessionJournal(raw, clientID: client)
    }

    func testLegacySessionBecomesPendingWithoutRestoringLogin() throws {
        let a = try account()
        var state = try saved()
        XCTAssertTrue(try XCTUnwrap(state.active).sameLogin(as: a))
        try state.signOut(a, now: now)
        let data = try state.encoded()
        var reopened = try SessionJournal(data, clientID: client)
        XCTAssertNil(reopened.active)
        XCTAssertEqual(reopened.pending.first?.page?.absoluteString, "https://one.example/dn/profile#sessions")
        XCTAssertThrowsError(try reopened.pair(a, remember: false))
        XCTAssertThrowsError(try reopened.pair(a, remember: true))
        XCTAssertThrowsError(try SessionJournal(data, clientID: "otohari"))
    }

    func testLateCompletionPreservesNewServerAndNewWork() throws {
        let a = try account(), b = try account("two")
        var state = try saved()
        try state.signOut(a, now: now)
        let first = try XCTUnwrap(state.pending.first?.id)
        try state.pair(b, remember: true)
        var updated = try SessionJournal(state.encoded(), clientID: client)
        XCTAssertThrowsError(try updated.signOut(a, now: now))
        XCTAssertTrue(updated.complete(first))
        XCTAssertTrue(try XCTUnwrap(SessionJournal(updated.encoded(), clientID: client).active).sameLogin(as: b))
        try updated.signOut(b, now: now)
        XCTAssertFalse(updated.complete(first))
        XCTAssertEqual(updated.pending.first?.page?.host, "two.example")
    }

    func testTemporaryLoginNeverPersistsAndExpiryIsAbsolute() throws {
        var state = try saved()
        try state.signOut(account(), now: now)
        try state.pair(account("two"), remember: false)
        XCTAssertNil(try SessionJournal(state.encoded(), clientID: client).active)
        XCTAssertFalse(state.prune(now.addingTimeInterval(2_591_999)))
        XCTAssertTrue(state.prune(now.addingTimeInterval(2_592_000)))
        XCTAssertNil(try state.encoded())
    }

    func testBoundedQueueNeverDiscardsAnotherLogout() throws {
        var state = try SessionJournal(nil, clientID: client)
        for index in 0..<16 {
            let session = try account(token: "t\(index)")
            try state.pair(session, remember: true)
            try state.signOut(session, now: now)
        }
        XCTAssertThrowsError(try state.pair(account(), remember: true))
        XCTAssertEqual(try SessionJournal(state.encoded(), clientID: client).pending.count, 16)
        try state.pair(account(), remember: false)
        XCTAssertNil(state.active)
    }
}

final class SessionJournalClientTests: ClientFixture {
    func testRetriesUseOriginalProxyAndRequireLogoutConfirmation() async throws {
        let client = try fixture("expired-session", "<html>proxy</html>", "logout")
            .withProxy(id: "fixture-id", secret: "fixture-secret")
        let account = DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "TV")
        var state = try SessionJournal(nil, clientID: "otohari-tv")
        try state.pair(account, remember: true)
        try state.signOut(account, now: Date())
        for _ in 0..<2 {
            let item = try XCTUnwrap(state.pending.first)
            do { try await item.revoke(); XCTFail("Expected an unconfirmed logout") } catch {}
            XCTAssertEqual(try SessionJournal(state.encoded(), clientID: "otohari-tv").pending.count, 1)
        }
        let item = try XCTUnwrap(state.pending.first)
        try await item.revoke()
        XCTAssertTrue(state.complete(item.id))
        XCTAssertNil(try state.encoded())
        XCTAssertEqual(calls.count, 3)
        for request in calls {
            XCTAssertEqual(request.httpMethod, "POST")
            XCTAssertEqual(request.url?.absoluteString, server + "/api/v3/auth/logout")
            XCTAssertEqual(request.value(forHTTPHeaderField: "Authorization"), "Bearer fixture")
            XCTAssertEqual(request.value(forHTTPHeaderField: "CF-Access-Client-Secret"), "fixture-secret")
        }
    }
}
