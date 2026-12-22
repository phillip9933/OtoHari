import Foundation
import XCTest
@testable import OtoHariCore

final class ServerAddressTests: XCTestCase {
    private let address = "http://music.local:8080/dn"

    func testServerEntryDefaultsToHTTPSAndNeverOptsInOnPaste() {
        let secure = "https://music.local:8080/dn"
        XCTAssertEqual(ServerAddress.initial, "https://")
        XCTAssertEqual(ServerAddress.resolved("music.local:8080/dn"), secure)
        XCTAssertEqual(ServerAddress.edited(ServerAddress.initial + secure), secure)
        XCTAssertEqual(ServerAddress.edited(ServerAddress.initial + address), address)
        XCTAssertEqual(ServerAddress.switching(secure, allowHTTP: true), address)
        XCTAssertEqual(ServerAddress.switching(address, allowHTTP: false), secure)
        XCTAssertThrowsError(try DroppedNeedle(address: address, clientID: "otohari"))
        XCTAssertThrowsError(try DroppedNeedle(address: address, clientID: "otohari-tv"))
        XCTAssertThrowsError(try DroppedNeedle(address: address, clientID: "other", allowLocalHTTP: true))
        XCTAssertNil(ServerQR.address(address))
    }

    func testLocalNamesWithExplicitConsentAndNeverProxySecrets() throws {
        let client = try DroppedNeedle(address: address, clientID: "otohari", allowLocalHTTP: true)
        XCTAssertThrowsError(try client.withProxy(id: "fixture", secret: "fixture"))
        for bad in ["example.com", "music.local.evil", "a.b.local", "user@music.local", "music.local:0",
                    "music.local:65536", "music.local:80@other.local", "music.local?token=bad", "music.local#x",
                    "music.local/%2e%2e", "music.local/../api", "127.0.0.1", "192.169.1.2", "169.254.169.254"] {
            XCTAssertThrowsError(try DroppedNeedle(address: "http://" + bad, clientID: "otohari", allowLocalHTTP: true), bad)
        }
    }

    func testLANAddressesRequireExplicitConsentOnPhoneAndTV() throws {
        for host in ["10.0.0.2", "172.16.30.36", "172.31.255.254", "192.168.1.2"] {
            let input = "http://" + host + ":8688"
            XCTAssertThrowsError(try DroppedNeedle(address: input, clientID: "otohari"))
            XCTAssertThrowsError(try DroppedNeedle(address: input, clientID: "otohari-tv"))
            XCTAssertThrowsError(try DroppedNeedle(address: input, clientID: "other", allowLocalHTTP: true))
            XCTAssertNil(ServerQR.address(input))
            let phone = try DroppedNeedle(address: input, clientID: "otohari", allowLocalHTTP: true)
            XCTAssertEqual(phone.serverAddress, input)
            XCTAssertThrowsError(try phone.withProxy(id: "fixture", secret: "fixture"))
            let tv = try DroppedNeedle(address: input, clientID: "otohari-tv", allowLocalHTTP: true)
            XCTAssertEqual(tv.serverAddress, input)
            XCTAssertThrowsError(try tv.withProxy(id: "fixture", secret: "fixture"))
        }
        for host in ["172.15.255.255", "172.32.0.0", "100.64.0.1", "0.0.0.0", "127.1", "192.168.1.256",
                     "012.0.0.1", "10.01.1.1", "10.1", "10..0.1", "10.0.0.1.", "10.0.0.1@public.example",
                     "10.0.0.1.example", "10.0.0.1:0", "10.0.0.%31", "[::1]", "168430081"] {
            XCTAssertFalse(ServerAddress.localHTTP("http://" + host), host)
        }
    }

    func testPasswordOnlyAndConsentFollowsExactVaultAddress() async throws {
        let client = try DroppedNeedle(address: address, clientID: "otohari", fetch: { call, _ in
            XCTAssertEqual(call.url?.scheme, "http")
            XCTAssertEqual(call.url?.host, "music.local")
            let json: String
            switch call.url?.path {
            case "/dn/api/v3/auth/providers": json = #"{"device_authorization":true,"local":true,"oidc":true,"plex":true}"#
            case "/dn/api/v3/auth/login": json = #"{"token":"fixture"}"#
            default: XCTFail("Unexpected sign-in"); throw DNError.unsupported
            }
            return Reply(status: 200, data: Data(json.utf8))
        }, now: { 0 }, wait: { _ in XCTFail() }, allowLocalHTTP: true)
        let choice = try await client.pairing(allowBrowser: true)
        XCTAssertEqual(choice.phoneMethods, [.password])
        let options = try XCTUnwrap(choice.passwords)
        let session = try await options.signIn(.local, username: "fixture", password: "fixture", name: "phone")
        let page = try await session.deviceApprovalPage()
        XCTAssertNil(page)
        try session.saveToVault { data in
            XCTAssertEqual(try DroppedNeedle.restore(data, clientID: "otohari").connectedAddress, address)
            var record = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            record["address"] = "http://other.local/dn"
            let swapped = try JSONSerialization.data(withJSONObject: record)
            XCTAssertThrowsError(try DroppedNeedle.restore(swapped, clientID: "otohari"))
        }
    }

    func testTVLocalHTTPUsesPasswordOnlyAndRestoresExactAddress() async throws {
        let lan = "http://192.168.1.20:8688"
        let client = try DroppedNeedle(address: lan, clientID: "otohari-tv", fetch: { call, _ in
            XCTAssertEqual(call.url?.scheme, "http")
            XCTAssertEqual(call.url?.host, "192.168.1.20")
            let json: String
            switch call.url?.path {
            case "/api/v3/auth/providers": json = #"{"device_authorization":true,"local":true,"oidc":true,"plex":true}"#
            case "/api/v3/auth/login": json = #"{"token":"fixture"}"#
            default: XCTFail("Unexpected sign-in"); throw DNError.unsupported
            }
            return Reply(status: 200, data: Data(json.utf8))
        }, now: { 0 }, wait: { _ in XCTFail() }, allowLocalHTTP: true)
        let choice = try await client.pairing(allowBrowser: false)
        let options = try XCTUnwrap(choice.passwords)
        let session = try await options.signIn(.local, username: "fixture", password: "fixture", name: "TV")
        try session.saveToVault { data in
            XCTAssertEqual(try DroppedNeedle.restore(data, clientID: "otohari-tv").connectedAddress, lan)
            var record = try XCTUnwrap(try JSONSerialization.jsonObject(with: data) as? [String: Any])
            record["address"] = "http://192.168.1.21:8688"
            let swapped = try JSONSerialization.data(withJSONObject: record)
            XCTAssertThrowsError(try DroppedNeedle.restore(swapped, clientID: "otohari-tv"))
        }
    }

    func testProviderRedirectCannotDowngradeOrRetry() async throws {
        var calls = 0
        let client = try DroppedNeedle(address: "https://music.local", clientID: "otohari", fetch: { request, _ in
            XCTAssertEqual(request.url?.scheme, "https")
            calls += 1
            return Reply(status: 302, data: Data(self.address.utf8))
        }, now: { 0 }, wait: { _ in XCTFail() })
        do { _ = try await client.pairing(allowBrowser: true); XCTFail() } catch {}
        XCTAssertEqual(calls, 1)
    }
}
