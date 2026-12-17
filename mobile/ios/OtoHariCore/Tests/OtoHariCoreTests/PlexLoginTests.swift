import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class PlexLoginTests: XCTestCase {
    private let base = "https://example.test/proxy/dn"
    private let offered = #"{"plex":true}"#
    private let proof = "abcdefghijk1234567890abcdefghijk1234567890_="
    private let page = "https://app.plex.tv/auth#?clientID=client-1&code=Abcd-01&context%5Bdevice%5D%5Bproduct%5D=DroppedNeedle"
    private var grant: String {
        #"{"pin_id":5000000000,"pin_secret":"\#(proof)","authorize_url":"\#(page)"}"#
    }
    private let done = #"{"completed":true,"user":{"id":"u"},"token":"session"}"#
    private var calls = [URLRequest]()
    private var delays = [UInt64]()
    private var elapsed: TimeInterval = 0

    private func fixture(_ responses: [(Int, String)], pause: (() throws -> Void)? = nil) throws -> DroppedNeedle {
        calls.removeAll()
        delays.removeAll()
        elapsed = 0
        return try DroppedNeedle(address: base + "/", clientID: "otohari-tv", fetch: { call, _ in
            let index = self.calls.count
            self.calls.append(call)
            guard responses.indices.contains(index) else { XCTFail("Unexpected request"); throw DNError.invalidResponse }
            return Reply(status: responses[index].0, data: Data(responses[index].1.utf8))
        }, now: { self.elapsed }, wait: { delay in
            self.delays.append(delay)
            self.elapsed += Double(delay)
            try pause?()
        })
    }

    func testProxiedPlexKeepsServiceCredentialsOnDNOnly() async throws {
        let choice = try await fixture([(200, offered), (200, grant), (200, done)])
            .withProxy(id: "fixture-id", secret: "fixture-secret").pairing()
        _ = try await choice.start(name: "TV") { XCTAssertEqual($0.qr, self.page) }
        XCTAssertEqual(calls.count, 3)
        XCTAssertTrue(calls.allSatisfy { $0.url?.host == "example.test" &&
            $0.value(forHTTPHeaderField: "CF-Access-Client-Secret") == "fixture-secret" })
    }

    func testProviderConfirmationPollingAndDnSession() async throws {
        let choice = try await fixture([(200, offered), (200, grant), (429, ""), (200, #"{"completed":false}"#),
                                        (200, done), (200, #"{"items":[]}"#), (204, "")]).pairing()
        XCTAssertTrue(choice.usesPlex)
        XCTAssertEqual(choice.address, base)
        XCTAssertEqual(calls.map { $0.url?.absoluteString }, [base + "/api/v3/auth/providers?client_id=otohari-tv"])
        var shown = 0
        let session = try await choice.start(name: "TV") { link in
            XCTAssertEqual(link.qr, self.page)
            XCTAssertEqual(link.address, self.base)
            XCTAssertEqual(link.code, "")
            XCTAssertEqual(self.calls.count, 2)
            shown += 1
        }
        XCTAssertEqual(shown, 1)
        XCTAssertEqual(delays, [3, 8, 8])
        XCTAssertEqual(calls[1].url?.absoluteString, base + "/api/v3/auth/plex/start")
        XCTAssertNil(calls[1].httpBody)
        for call in calls.dropFirst(2) {
            XCTAssertEqual(call.httpMethod, "POST")
            XCTAssertEqual(call.url?.absoluteString, base + "/api/v3/auth/plex/poll/login")
            XCTAssertNil(call.value(forHTTPHeaderField: "Authorization"))
            let claim = try XCTUnwrap(JSONSerialization.jsonObject(with: XCTUnwrap(call.httpBody)) as? [String: Any])
            XCTAssertEqual(claim["pin_secret"] as? String, proof)
            XCTAssertEqual(claim["pin_id"] as? Int64, 5_000_000_000)
            XCTAssertEqual(claim["transport"] as? String, "bearer")
        }
        try session.saveToVault { data in
            let record = String(decoding: data, as: UTF8.self)
            XCTAssertFalse(record.contains(proof))
            XCTAssertFalse(record.contains("Abcd-01"))
        }
        _ = try await session.tracks(favorites: false)
        try await session.revoke()
        XCTAssertEqual(calls[5].value(forHTTPHeaderField: "Authorization"), "Bearer session")
        XCTAssertEqual(calls.last?.url?.absoluteString, base + "/api/v3/auth/logout")
    }

    func testDevicePreferredAndNoAutomaticDowngrade() async throws {
        let choice = try await fixture([(200, #"{"device_authorization":true,"plex":true}"#), (403, "")]).pairing()
        XCTAssertFalse(choice.usesPlex)
        do {
            _ = try await choice.start(name: "TV") { _ in XCTFail() }
            XCTFail()
        } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 2)
        XCTAssertEqual(calls.last?.url?.absoluteString, base + "/api/v3/auth/app-connect/device")
        do {
            _ = try await fixture([(200, offered)]).link(name: "TV") { _ in XCTFail() }
            XCTFail()
        } catch DNError.unsupported {}
        for invalid in [#"{"plex":"true"}"#, #"{"plex":false}"#, #"{"device_authorization":null,"plex":true}"#,
                        #"{"device_authorization":0,"plex":true}"#] {
            do {
                _ = try await fixture([(200, invalid)]).pairing()
                XCTFail()
            } catch DNError.unsupported {}
            XCTAssertEqual(calls.count, 1)
        }
    }

    func testRejectsModifiedUrlsAndPinBeforeDisplay() async throws {
        for (part, replacement) in [("app.plex.tv", "app.plex.tv.invalid"), ("https:", "http:"),
                                    ("Abcd-01", String(proof.dropLast())), ("Abcd-01", "A&forwardUrl=B"),
                                    ("5000000000", "-1"), ("5000000000", "\"45\""), (proof, "")] {
            let bad = grant.replacingOccurrences(of: part, with: replacement)
            let choice = try await fixture([(200, offered), (200, bad)]).pairing()
            do {
                _ = try await choice.start(name: "TV") { _ in XCTFail() }
                XCTFail()
            } catch PlexProblem.invalid {}
            XCTAssertEqual(calls.count, 2)
        }
    }

    func testPartialAndDeniedLoginsNeverReturnSessionOrErrorBody() async throws {
        for result in [(403, "private"), (503, "private"), (200, #"{"completed":true}"#),
                       (200, done.replacingOccurrences(of: "true", with: "false")),
                       (200, done.replacingOccurrences(of: "session", with: "invalid token")),
                       (200, done.replacingOccurrences(of: "session", with: proof))] {
            let choice = try await fixture([(200, offered), (200, grant), result]).pairing()
            do {
                _ = try await choice.start(name: "Phone") { _ in }
                XCTFail()
            } catch let error as PlexProblem {
                XCTAssertFalse(error.localizedDescription.contains("private"))
                XCTAssertFalse(error.localizedDescription.contains(proof))
            }
            XCTAssertEqual(calls.count, 3)
        }
    }

    func testCancelAndTimeoutPreventLatePolls() async throws {
        let cancelled = try await fixture([(200, offered), (200, grant)]) { throw CancellationError() }.pairing()
        do {
            _ = try await cancelled.start(name: "TV") { _ in }
            XCTFail()
        } catch is CancellationError {}
        XCTAssertEqual(calls.count, 2)
        let expired = try await fixture([(200, offered), (200, grant)]) { self.elapsed += 301 }.pairing()
        do {
            _ = try await expired.start(name: "TV") { _ in }
            XCTFail()
        } catch PlexProblem.expired {}
        XCTAssertEqual(calls.count, 2)
    }
}
