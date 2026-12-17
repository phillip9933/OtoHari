import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class AccessProxyClientTests: ClientFixture {
    private func verifyAccess(_ request: URLRequest, file: StaticString = #filePath, line: UInt = #line) {
        XCTAssertEqual(request.value(forHTTPHeaderField: "CF-Access-Client-Id"), "fixture-id", file: file, line: line)
        XCTAssertEqual(request.value(forHTTPHeaderField: "CF-Access-Client-Secret"), "fixture-secret", file: file, line: line)
        XCTAssertFalse(request.url!.absoluteString.contains("fixture"), file: file, line: line)
    }

    func testDeviceAndPlaybackRequestsStayWithinTheSameAccessProxy() async throws {
        let client = try fixture(providers, challenge, token, #"{"allowed":true}"#, "logout")
            .withProxy(id: "fixture-id", secret: "fixture-secret")
        let session = try await client.link(name: "TV") {
            XCTAssertFalse($0.qr.contains("fixture"))
            XCTAssertFalse($0.address.contains("fixture"))
        }
        let track = Track(id: "song", title: "One", artistName: "Artist", albumId: "abc", albumTitle: "Album")
        let download = try await session.downloadRequest(track)
        XCTAssertEqual(calls.count, 4)
        XCTAssertTrue(calls.prefix(3).allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == nil })
        let media = try [download, session.stream(track), session.stream(track, quality: .init(codec: .mp3, kbps: 320))]
        XCTAssertTrue(media.allSatisfy { $0.value(forHTTPHeaderField: "Authorization") == "Bearer test" })
        for call in calls + media { verifyAccess(call) }
        try session.saveToVault { bytes in
            let restored = try DroppedNeedle.restore(bytes, clientID: "otohari-tv")
            verifyAccess(try restored.stream(track))
            let replay = URLRequest(url: URL(string: server + "/api/v3/scrobble/submit")!)
            verifyAccess(restored.replayHeaders(replay))
        }
        XCTAssertFalse(try XCTUnwrap(session.servicesPage).absoluteString.contains("fixture"))
        try await session.revoke()
        verifyAccess(try XCTUnwrap(calls.last))
    }

    func testAccessProxyForPhoneLoginsAndAnonymousExternalPreviews() async throws {
        let client = try fixture(#"{"local":true}"#, #"{"token":"test"}"#, #"{"id":"u","display_name":"User"}"#, "missing")
            .withProxy(id: "fixture-id", secret: "fixture-secret")
        let options = try await client.passwordOptions()
        _ = try await options.signIn(.local, username: "test", password: "pass", name: "Phone")
        let session = try await client.signInWithToken("test", name: "Phone")
        XCTAssertEqual(calls.count, 3)
        for call in calls { verifyAccess(call) }
        let sample = PreviewClip(title: "Clip", artist: "Band", address: "https://audio-ssl.itunes.apple.com/clip")
        do { _ = try await session.previewBytes(sample); XCTFail("Missing preview") } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.count, 4)
        for name in ["CF-Access-Client-Id", "CF-Access-Client-Secret", "Authorization"] {
            XCTAssertNil(calls.last?.value(forHTTPHeaderField: name))
        }
    }

    func testBlockedProviderDiscoveryStopsBeforeRequestingCredentials() async throws {
        for status in [200, 302, 401, 403] {
            var attempts = 0
            let blocked = try DroppedNeedle(address: server, clientID: "tv", fetch: { _, _ in
                attempts += 1
                return Reply(status: status, data: Data("<html>private</html>".utf8), type: "text/html")
            }, now: { 0 }, wait: { _ in })
            do { _ = try await blocked.pairing(); XCTFail("Expected a proxy hint") }
            catch DNError.proxyRequired {}
            let proxy = try blocked.withProxy(id: "fixture-id", secret: "fixture-secret")
            do { _ = try await proxy.passwordOptions(); XCTFail("Expected a token hint") }
            catch DNError.proxyRejected {}
            XCTAssertEqual(attempts, 2)
        }
    }

    func testOnlyTheExactReadOnlySchemaProbeCanUseProxyOutsideAPI() async throws {
        let schema = #"{"paths":{"/api/v3/downloads/clear":{"post":{"parameters":[{"in":"query","name":"release_group_mbid","schema":{"type":"string"}}]}}}}"#
        let client = try fixture(schema).withProxy(id: "fixture-id", secret: "fixture-secret")
        let session = DroppedNeedle.LibrarySession(client: client, token: "test", device: "Phone")
        let supported = try await session.supportsAlbumDismissal()
        XCTAssertTrue(supported)
        let call = try XCTUnwrap(calls.last)
        verifyAccess(call)
        XCTAssertNil(call.value(forHTTPHeaderField: "Authorization"))
        let proxy = try AccessProxy(base: URL(string: server)!, id: "fixture-id", secret: "fixture-secret")
        let secret = "CF-Access-Client-Secret"
        XCTAssertNil(proxy.attach(URLRequest(url: try XCTUnwrap(call.url))).value(forHTTPHeaderField: secret))
        for url in [server + "/openapi.json?url=a", server + "/openapi.json/a", "https://other.example/dn/openapi.json"] {
            let request = URLRequest(url: try XCTUnwrap(URL(string: url)))
            XCTAssertNil(proxy.attach(request, schemaProbe: true).value(forHTTPHeaderField: secret))
        }
        var post = URLRequest(url: try XCTUnwrap(call.url))
        post.httpMethod = "POST"
        XCTAssertNil(proxy.attach(post, schemaProbe: true).value(forHTTPHeaderField: secret))
    }

    func testAccessProxyRejectsOtherHostsPortsBasePathsAndInvalidValues() throws {
        let proxy = try AccessProxy(base: URL(string: server)!, id: "fixture-id", secret: "fixture-secret")
        for url in ["http://music.example/dn/api/v3/me", "https://music.example:444/dn/api/v3/me",
                    "https://other.example/dn/api/v3/me", server + "-other/api/v3/me", server + "/profile",
                    server + "/api/v3/me#fragment", server + "/api/v3/a%2Fb", server + "/api/v3/a%252fb",
                    server + "/api/v3/../me"] {
            let request = URLRequest(url: try XCTUnwrap(URL(string: url)))
            XCTAssertNil(proxy.attach(request).value(forHTTPHeaderField: "CF-Access-Client-Secret"))
        }
        let client = try fixture()
        for bad in ["", " ", "x\n", "雪", String(repeating: "x", count: 513)] {
            XCTAssertThrowsError(try client.withProxy(id: bad, secret: "valid"))
            XCTAssertThrowsError(try client.withProxy(id: "valid", secret: bad))
        }
        XCTAssertThrowsError(try client.withProxy(id: String(repeating: "x", count: 257), secret: "valid"))
    }
}
