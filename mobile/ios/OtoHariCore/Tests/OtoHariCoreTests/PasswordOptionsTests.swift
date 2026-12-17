import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class PasswordOptionsTests: XCTestCase {
    private var calls = [URLRequest]()
    private func client(_ replies: [(Int, String)]) throws -> DroppedNeedle {
        try DroppedNeedle(address: "https://dn.example/proxy/music/", clientID: "otohari", fetch: { request, _ in
            let index = self.calls.count
            self.calls.append(request)
            guard replies.indices.contains(index) else { XCTFail("Unexpected call"); throw DNError.invalidResponse }
            return Reply(status: replies[index].0, data: Data(replies[index].1.utf8))
        }, now: { 0 }, wait: { _ in XCTFail() })
    }

    func testProxyAndBodyOnlyCredentialsForBothAccountKinds() async throws {
        for method in [DroppedNeedle.PasswordMethod.local, .jellyfin] {
            calls.removeAll()
            let options = try await client([(200, #"{"local":true,"jellyfin":true}"#), (200, #"{"token":"fixture"}"#),
                                            (200, #"{"items":[]}"#), (204, "")]).passwordOptions()
            XCTAssertEqual(options.address, "https://dn.example/proxy/music")
            XCTAssertEqual(calls.first?.url?.query, "client_id=otohari")
            let account = try await options.signIn(method, username: "user+環", password: "  sample & test  ", name: "Phone")
            let call = try XCTUnwrap(calls.last)
            XCTAssertEqual(call.httpMethod, "POST")
            XCTAssertEqual(call.url?.path, "/proxy/music/api/v3/auth/" + (method == .local ? "login" : "jellyfin/login"))
            XCTAssertNil(call.url?.query)
            XCTAssertNil(call.value(forHTTPHeaderField: "Authorization"))
            let data = try XCTUnwrap(call.httpBody)
            XCTAssertEqual(try JSONDecoder().decode([String:String].self, from: data),
                           ["username":"user+環", "password":"  sample & test  ", "transport":"bearer"])
            try account.saveToVault { bytes in
                let record = String(decoding: bytes, as: UTF8.self)
                XCTAssertFalse(record.contains("sample"))
                XCTAssertFalse(record.contains("user+"))
                XCTAssertTrue(record.contains("fixture"))
            }
            _ = try await account.tracks(favorites: false)
            try await account.revoke()
            XCTAssertEqual(calls[2].value(forHTTPHeaderField: "Authorization"), "Bearer fixture")
            XCTAssertEqual(calls.last?.url?.path, "/proxy/music/api/v3/auth/logout")
            XCTAssertEqual(calls.count, 4)
        }
    }

    func testDisabledOrInvalidMethodsNeverPost() async throws {
        do {
            _ = try await client([(200, #"{"local":"true","jellyfin":false}"#)]).passwordOptions()
            XCTFail()
        } catch is DecodingError {}
        calls.removeAll()
        let options = try await client([(200, #"{"local":false,"jellyfin":true}"#)]).passwordOptions()
        XCTAssertEqual(options.choices, [.jellyfin])
        do {
            _ = try await options.signIn(.local, username: "user", password: "test", name: "Phone")
            XCTFail()
        } catch PasswordProblem.unavailable {}
        XCTAssertEqual(calls.count, 1)
    }

    func testRejectRedirectFailuresAndBadTokensWithoutRetryOrServerText() async throws {
        for status in [200, 302, 401, 403, 429, 500] {
            calls.removeAll()
            let options = try await client([(200, #"{"local":true}"#), (status, #"{"token":"invalid token","message":"private"}"#)]).passwordOptions()
            do {
                _ = try await options.signIn(.local, username: "user", password: "test", name: "Phone")
                XCTFail()
            } catch let error as PasswordProblem {
                XCTAssertFalse(error.localizedDescription.contains("private"))
            }
            XCTAssertEqual(calls.count, 2)
        }
    }
}
