import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
import XCTest
@testable import OtoHariCore

final class EarlierSignInTests: XCTestCase {
    func testStartupLooksForLegacyDataOnlyInsideTheOriginalApp() {
        XCTAssertTrue(EarlierSignIn.hasLegacyContainer("app.dnmusic.mobile"))
        XCTAssertFalse(EarlierSignIn.hasLegacyContainer("app.otohari.phone"))
        XCTAssertFalse(EarlierSignIn.hasLegacyContainer("app.dnmusic.mobile.preview"))
        XCTAssertFalse(EarlierSignIn.hasLegacyContainer(nil))
        XCTAssertFalse(EarlierSignIn.hasLegacyContainer("app.otohari.tv"))
    }

    private let address = "https://music.example/sub/dn"
    private var proxy: String { "capacitor-storage_dn.mobile.cloudflare." + address }
    private var active: [String: Any] {
        ["serverUrl": address, "userId": "one", "token": "old-token", "displayName": "Mara"]
    }
    private func encoded(_ value: [String: Any]) throws -> Data {
        let json = try JSONSerialization.data(withJSONObject: value)
        return try JSONEncoder().encode(String(decoding: json, as: UTF8.self))
    }
    private var values = [String: Data]()
    private var calls = [URLRequest]()
    private func read(_ key: String) -> Data? { values[key] }
    private func client(_ id: String = "one", change: @escaping () -> Void = {}) throws -> DroppedNeedle {
        try DroppedNeedle(address: address, clientID: "otohari", fetch: { call, _ in
            self.calls.append(call)
            change()
            return Reply(status: 200, data: try JSONSerialization.data(withJSONObject: ["id":id, "display_name":"Renamed"]))
        }, now: { 0 }, wait: { _ in })
    }

    func testUpgradeChecksTheOriginalListenersOfflineSettingLocally() throws {
        values[EarlierSignIn.key] = try encoded(active)
        let login = try XCTUnwrap(EarlierSignIn.review(read: read))
        XCTAssertEqual(login.offlineIdentity, Data((address + "\none").utf8))
        for mode in [true, false] {
            let data = try JSONSerialization.data(withJSONObject: ["options": ["offlineOnly":mode], "rows":[:]])
            XCTAssertEqual(try EarlierSignIn.offlineOnly(index: data), mode)
        }
        XCTAssertThrowsError(try EarlierSignIn.offlineOnly(index: Data("{}".utf8)))
        XCTAssertTrue(calls.isEmpty)
    }

    func testPlainAndWrappedWithServerSpecificProxy() async throws {
        values[EarlierSignIn.key] = try encoded(active)
        let plain = try XCTUnwrap(EarlierSignIn.review(read: read))
        XCTAssertFalse(plain.usesProxy)
        values[EarlierSignIn.key] = try encoded(["active":active, "revocations":[["serverUrl":address, "token":"other-token"]]])
        values[proxy] = try encoded(["clientId":"proxy-user", "clientSecret":"proxy-pass"])
        let proposal = try XCTUnwrap(EarlierSignIn.review(read: read))
        XCTAssertTrue(proposal.usesProxy)
        XCTAssertEqual(proposal.listener, "Mara")
        XCTAssertEqual(proposal.address, address)
        XCTAssertFalse(String(describing: proposal).contains("old-token"))
        XCTAssertTrue(calls.isEmpty)
        let session = try await proposal.verify(name: "phone", read: read, client: client())
        XCTAssertEqual(calls.count, 1)
        let call = try XCTUnwrap(calls.first)
        XCTAssertEqual(call.url?.absoluteString, address + "/api/v3/me")
        XCTAssertEqual(call.httpMethod, "GET")
        XCTAssertEqual(call.value(forHTTPHeaderField: "Authorization"), "Bearer old-token")
        XCTAssertEqual(call.value(forHTTPHeaderField: "CF-Access-Client-Id"), "proxy-user")
        XCTAssertEqual(call.value(forHTTPHeaderField: "CF-Access-Client-Secret"), "proxy-pass")
        try session.saveToVault { data in
            let saved = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String:Any])
            XCTAssertEqual(saved["token"] as? String, "old-token")
            XCTAssertEqual((saved["proxy"] as? [String:String])?["secret"], "proxy-pass")
            _ = try DroppedNeedle.restore(data, clientID: "otohari")
        }
    }

    func testSignedOutOrRevokingAccountsAreUnavailable() throws {
        XCTAssertNil(try EarlierSignIn.review(read: read))
        values[EarlierSignIn.key] = try encoded(["active":NSNull(), "revocations":[active]])
        XCTAssertNil(try EarlierSignIn.review(read: read))
        values[EarlierSignIn.key] = try encoded(["active":active, "revocations":[active]])
        XCTAssertNil(try EarlierSignIn.review(read: read))
    }

    func testMalformedOrAmbiguousInputsFailClosed() throws {
        let invalid: [[String:Any]] = [
            ["token":" bad"], ["userId":""], ["active":active], ["revocations":true],
            ["serverUrl":"http://music.example"], ["serverUrl":"https://name@music.example"],
            ["serverUrl":address + "?changed"], ["serverUrl":address + "/../another"]
        ]
        for change in invalid {
            values[EarlierSignIn.key] = try encoded(active.merging(change) { _, new in new })
            XCTAssertThrowsError(try EarlierSignIn.review(read: read))
        }
        values[EarlierSignIn.key] = try JSONSerialization.data(withJSONObject: active)
        XCTAssertThrowsError(try EarlierSignIn.review(read: read))
        values[EarlierSignIn.key] = try encoded(active)
        values[proxy] = try encoded(["clientId":"invalid"])
        XCTAssertThrowsError(try EarlierSignIn.review(read: read))
    }

    func testLeavingReconnectCannotFinishAValidatedLogin() async throws {
        values[EarlierSignIn.key] = try encoded(active)
        let login = try XCTUnwrap(EarlierSignIn.review(read: read))
        let server = try client { withUnsafeCurrentTask { $0?.cancel() } }
        let attempt = Task { try await login.verify(name: "phone", read: self.read, client: server) }
        do {
            _ = try await attempt.value
            XCTFail("Restored a cancelled login")
        } catch is CancellationError {}
        XCTAssertEqual(calls.count, 1)
    }

    func testRechecksBeforeAndAfterVerifyingTheListener() async throws {
        values[EarlierSignIn.key] = try encoded(active)
        let proposal = try XCTUnwrap(EarlierSignIn.review(read: read))
        values.removeAll()
        do {
            _ = try await proposal.verify(name: "phone", read: read, client: client())
            XCTFail("Used a missing sign-in")
        } catch DNError.invalidResponse {}
        XCTAssertTrue(calls.isEmpty)
        values[EarlierSignIn.key] = try encoded(active)
        do {
            _ = try await proposal.verify(name: "phone", read: read, client: client("two"))
            XCTFail("Accepted a different listener")
        } catch DNError.invalidResponse {}
        do {
            _ = try await proposal.verify(name: "phone", read: read, client: client { self.values.removeAll() })
            XCTFail("Used a changed sign-in")
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 2)
    }
}
