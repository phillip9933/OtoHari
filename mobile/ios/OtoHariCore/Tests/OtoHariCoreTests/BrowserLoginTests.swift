import XCTest
#if canImport(CryptoKit)
import CryptoKit
#endif
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class BrowserLoginTests: XCTestCase {
    private let server = "https://example.test:4443/path/dn"
    private let callback = "app.droppedneedle.mobile://connect"
    private let code = String(repeating: "c", count: 43)
    private let token = #"{"credential_kind":"device_session","token_type":"Bearer","access_token":"test"}"#
    private var calls = [URLRequest]()
    private var now: TimeInterval = 0

    private func client(_ providers: String = "{}", id: String = "otohari", grant: String? = nil,
                        me: String = #"{"id":"u","display_name":"Name"}"#) throws -> DroppedNeedle {
        calls.removeAll()
        now = 0
        let responses = [providers, grant ?? token, me]
        return try DroppedNeedle(address: server + "/", clientID: id, fetch: { request, _ in
            guard responses.indices.contains(self.calls.count) else { throw DNError.invalidResponse }
            let body = responses[self.calls.count]
            self.calls.append(request)
            return Reply(status: 200, data: Data(body.utf8), type: "application/json; charset=UTF-8")
        }, now: { self.now }, wait: { _ in })
    }

    func testPhoneMethodsFollowOneServerLookup() async throws {
        let server = try client(#"{"device_authorization":true,"local":false,"jellyfin":true,"plex":true,"oidc":true}"#)
        let options = try await server.pairing(allowBrowser: true)
        XCTAssertEqual(options.phoneMethods, [.code, .password, .plex])
        XCTAssertTrue(options.codeSupportsSSO)
        XCTAssertEqual(options.passwords?.choices, [.jellyfin])
        XCTAssertTrue(try options.explicitPlex().usesPlex)
        XCTAssertFalse(options.offersBrowser)
        XCTAssertEqual(calls.count, 1)
        XCTAssertEqual(calls.first?.url?.absoluteString, self.server + "/api/v3/auth/providers?client_id=otohari")
        let local = try await client(#"{"device_authorization":false,"local":true,"oidc":false}"#).pairing(allowBrowser: true)
        XCTAssertEqual(local.phoneMethods, [.password])
        XCTAssertThrowsError(try local.explicitPlex())
        let sso = try await client(#"{"device_authorization":false,"oidc":true,"local":false}"#).pairing(allowBrowser: true)
        XCTAssertEqual(sso.phoneMethods, [.browser])
        XCTAssertFalse(sso.codeSupportsSSO)
        let codeOnly = try await client(#"{"device_authorization":true}"#).pairing(allowBrowser: true)
        XCTAssertFalse(codeOnly.codeSupportsSSO)
        XCTAssertNil(sso.passwords)
        let old = try await client().pairing(allowBrowser: true)
        XCTAssertEqual(old.phoneMethods, [.browser])
    }

    private func fields(_ url: URL) -> [String: String] {
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        return Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
    }

    private func fixtureDigest(_ input: Data) -> Data { Data(repeating: 255, count: 32) }

    func testLegacyPhoneBindsVerifierToProxyAndAccount() async throws {
        let method = try await client(#"{"plex":true}"#).withProxy(id: "fixture-id", secret: "fixture-secret")
            .pairing(allowBrowser: true)
        XCTAssertTrue(method.usesPlex && method.offersBrowser)
        var verifier = ""
        _ = try await method.browser(name: "A+B & C", sha256: { input in
            verifier = String(decoding: input, as: UTF8.self)
            return self.fixtureDigest(input)
        }) { url in
            XCTAssertTrue(url.absoluteString.hasPrefix(self.server + "/connect?"))
            XCTAssertFalse(url.absoluteString.contains("fixture"))
            XCTAssertFalse(url.absoluteString.contains(verifier))
            let params = self.fields(url)
            XCTAssertEqual(params["name"], "A+B & C")
            XCTAssertEqual(params["response_type"], "code")
            XCTAssertEqual(params["client_id"], "otohari")
            XCTAssertEqual(params["redirect_uri"], self.callback)
            XCTAssertEqual(params["code_challenge_method"], "S256")
            XCTAssertEqual(params["code_challenge"], String(repeating: "_", count: 42) + "8")
            let state = try XCTUnwrap(params["state"])
            XCTAssertNotEqual(state, verifier)
            XCTAssertEqual(state.count, 43)
            return URL(string: self.callback + "?code=" + self.code + "&state=" + state)!
        }
        XCTAssertEqual(calls.count, 3)
        XCTAssertEqual(calls[1].url?.absoluteString, server + "/api/v3/auth/app-connect/token")
        let form = String(decoding: try XCTUnwrap(calls[1].httpBody), as: UTF8.self)
        let raw = try XCTUnwrap(URL(string: "https://example.test/?" + form))
        let values = fields(raw)
        XCTAssertEqual(verifier.count, 43)
        XCTAssertEqual(values["code_verifier"], verifier)
        XCTAssertEqual(values["grant_type"], "authorization_code")
        XCTAssertEqual(values["redirect_uri"], callback)
        XCTAssertEqual(values["code"], code)
        XCTAssertEqual(calls[2].url?.absoluteString, server + "/api/v3/me")
        XCTAssertEqual(calls[2].value(forHTTPHeaderField: "Authorization"), "Bearer test")
        XCTAssertTrue(calls.allSatisfy { $0.value(forHTTPHeaderField: "CF-Access-Client-Secret") == "fixture-secret" })
    }

    #if canImport(CryptoKit)
    func testBrowserUsesSHA256OnApple() async throws {
        let method = try await client().pairing(allowBrowser: true)
        var challenge: String?
        _ = try await method.browser(name: "Phone") { url in
            let query = self.fields(url)
            challenge = query["code_challenge"]
            return URL(string: self.callback + "?state=" + (try XCTUnwrap(query["state"])) + "&code=" + self.code)!
        }
        let form = String(decoding: try XCTUnwrap(calls[1].httpBody), as: UTF8.self)
        let url = try XCTUnwrap(URL(string: "https://example.test/?" + form))
        let verifier = try XCTUnwrap(fields(url)["code_verifier"])
        let expected = Data(SHA256.hash(data: Data(verifier.utf8))).base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
        XCTAssertEqual(challenge, expected)
    }
    #endif

    func testEarlierCallbackCannotCompleteNewAttempt() async throws {
        let method = try await client().pairing(allowBrowser: true)
        var previous: URL?
        var verifiers = Set<Data>()
        for _ in 0..<2 {
            do {
                _ = try await method.browser(name: "Phone", sha256: { input in
                    verifiers.insert(input)
                    return self.fixtureDigest(input)
                }) { url in
                    let old = previous
                    let state = try XCTUnwrap(self.fields(url)["state"])
                    previous = URL(string: self.callback + "?code=" + self.code + "&state=" + state)
                    guard let old else { throw CancellationError() }
                    return old
                }
                XCTFail()
            } catch is CancellationError {} catch DNError.invalidResponse {}
        }
        XCTAssertEqual(verifiers.count, 2)
        XCTAssertEqual(calls.count, 1)
    }

    func testWrongOrExpiredReplyNeverExchanges() async throws {
        for failure in ["state", "fragment", "code", "extra", "host", "denied", "expired", "cancel"] {
            let method = try await client().pairing(allowBrowser: true)
            do {
                _ = try await method.browser(name: "Phone", sha256: fixtureDigest) { url in
                    let state = try XCTUnwrap(self.fields(url)["state"])
                    let valid = self.callback + "?state=" + state + "&code=" + self.code
                    switch failure {
                    case "state": return URL(string: valid.replacingOccurrences(of: state, with: "other"))!
                    case "fragment": return URL(string: valid + "#x")!
                    case "code": return URL(string: String(valid.dropLast()))!
                    case "extra": return URL(string: valid + "&state=" + state)!
                    case "host": return URL(string: valid.replacingOccurrences(of: "connect?", with: "connect.example?"))!
                    case "denied": return URL(string: self.callback + "?error=access_denied&state=" + state)!
                    case "expired": self.now += 601; return URL(string: valid)!
                    default: throw CancellationError()
                    }
                }
                XCTFail(failure)
            } catch { XCTAssertEqual(calls.count, 1) }
        }
    }

    func testDeviceFirstNoDowngradeOrBrowserOnTV() async throws {
        let method = try await client(#"{"device_authorization":true,"plex":true}"#).pairing(allowBrowser: true)
        XCTAssertFalse(method.offersBrowser)
        do {
            _ = try await method.browser(name: "Phone", sha256: fixtureDigest) { _ in
                XCTFail("Browser should not open")
                throw DNError.invalidResponse
            }
            XCTFail()
        } catch DNError.unsupported {}
        do { _ = try await client(id: "otohari-tv").pairing(allowBrowser: true); XCTFail() }
        catch DNError.unsupported {}
        do { _ = try await client(#"{"device_authorization":null}"#).pairing(allowBrowser: true); XCTFail() }
        catch DNError.unsupported {}
    }

    func testInvalidCredentialAndUnverifiedAccount() async throws {
        for bad in ["kind", "account"] {
            let dn = try bad == "kind" ? client(grant: token.replacingOccurrences(of: "device_session", with: "app_password")) : client(me: "{}")
            let method = try await dn.pairing(allowBrowser: true)
            do {
                _ = try await method.browser(name: "Phone", sha256: fixtureDigest) { url in
                    let state = try XCTUnwrap(self.fields(url)["state"])
                    return URL(string: self.callback + "?code=" + self.code + "&state=" + state)!
                }
                XCTFail()
            } catch DNError.invalidResponse {}
            XCTAssertEqual(calls.count, bad == "kind" ? 2 : 3)
        }
    }
}
