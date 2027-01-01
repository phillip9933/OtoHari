import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import OtoHariCore

final class ServerRouteTests: XCTestCase {
    private let remote = "https://music.example/dn"
    private let lanHTTPS = "https://nas.local/dn"
    private let lanHTTP = "http://192.168.1.50:8688"

    func testURLValidationAndSSIDNormalization() throws {
        XCTAssertEqual(
            try ServerRouteConfig.validateURL(" https://nas.local/dn/ ", allowLocalHTTP: false).absoluteString,
            "https://nas.local/dn"
        )
        XCTAssertEqual(
            try ServerRouteConfig.validateURL(lanHTTP + "/", allowLocalHTTP: true, clientID: "otohari").absoluteString,
            lanHTTP
        )
        XCTAssertEqual(
            try ServerRouteConfig.validateURL("http://music.local:8080/dn", allowLocalHTTP: true, clientID: "otohari-tv").absoluteString,
            "http://music.local:8080/dn"
        )

        // HTTP requires explicit allowLocalHTTP consent and an approved client/private host.
        XCTAssertThrowsError(try ServerRouteConfig.validateURL(lanHTTP, allowLocalHTTP: false))
        XCTAssertThrowsError(try ServerRouteConfig.validateURL(lanHTTP, allowLocalHTTP: true, clientID: "other"))
        for invalid in [
            "", "   ", "ftp://music.local", "http://example.com", "http://127.0.0.1:8080",
            "http://169.254.169.254", "http://100.64.0.1:8080", "https://user:pass@nas.local",
            "https://nas.local?a=1", "https://nas.local#frag", "https://nas.local/a%2Fb",
            "https://nas.local/../secret", "https://nas.local:0", "http://192.168.1.50\\@evil.example"
        ] {
            XCTAssertThrowsError(try ServerRouteConfig.validateURL(invalid, allowLocalHTTP: true), invalid)
        }

        let ssids = ServerRouteConfig.parseSSIDs(" HomeWiFi , Studio, HomeWiFi, \n , Guest ")
        XCTAssertEqual(ssids, ["HomeWiFi", "Studio", "Guest"])

        let config = try ServerRouteConfig(
            lanURL: lanHTTP + "/",
            allowLocalHTTP: true,
            mode: .auto,
            lanSSIDs: [" HomeWiFi ", "HomeWiFi"]
        ).validated(clientID: "otohari")
        XCTAssertEqual(config.lanURL, lanHTTP)
        XCTAssertEqual(config.lanSSIDs, ["HomeWiFi"])
    }

    func testCanonicalIdentityAndVaultRoundTripPreservedAcrossLANAndWAN() async throws {
        var calls = [URLRequest]()
        var clock: TimeInterval = 100
        let client = try DroppedNeedle(address: remote, clientID: "otohari", fetch: { request, _ in
            calls.append(request)
            if request.httpMethod == "HEAD", request.url?.path.hasSuffix("/api/v3/version") == true {
                return Reply(status: 200, data: Data())
            }
            if request.url?.path.hasSuffix("/api/v3/me") == true {
                return Reply(status: 200, data: Data(#"{"id":"listener-42","display_name":"Alex"}"#.utf8))
            }
            return Reply(status: 200, data: Data(#"{"version":"3.6.0"}"#.utf8))
        }, now: { clock }, wait: { _ in })
            .withProxy(id: "cf-id", secret: "cf-secret")

        let session = DroppedNeedle.LibrarySession(client: client, token: "tok-123", device: "Phone")
        let sessionCopy = session

        #if canImport(CryptoKit)
        let wanOfflineScope = session.offlineScope
        #endif
        let wanSessionScope = session.sessionScope
        let wanConnectedAddress = session.connectedAddress
        let wanHomeScope = try await session.homeScope()

        try session.configureRoute(ServerRouteConfig(
            lanURL: lanHTTP,
            allowLocalHTTP: true,
            mode: .auto,
            lanSSIDs: ["HomeWiFi"],
            bypassProxyOnLAN: true,
            attachProxyOnWAN: true
        ))
        session.updateRouteNetwork(ServerRouteNetwork(transport: .wifi, ssid: "HomeWiFi"))

        let probe = await session.testRouteConnection()
        XCTAssertTrue(probe.reachable)
        XCTAssertEqual(probe.route, .lan)
        XCTAssertEqual(session.routeState.activeRoute, .lan)
        XCTAssertEqual(session.routeState.status, .auto)
        XCTAssertEqual(session.routeState.badgeTitle, "Auto · LAN")
        XCTAssertEqual(session.activeAddress, lanHTTP)
        // Struct copy shares the same route state.
        XCTAssertEqual(sessionCopy.routeState.activeRoute, .lan)
        XCTAssertEqual(sessionCopy.activeAddress, lanHTTP)

        // Canonical server identity stays identical on LAN!
        XCTAssertEqual(session.connectedAddress, wanConnectedAddress)
        XCTAssertEqual(session.sessionScope, wanSessionScope)
        #if canImport(CryptoKit)
        XCTAssertEqual(session.offlineScope, wanOfflineScope)
        #endif
        let lanHomeScope = try await session.homeScope()
        XCTAssertEqual(lanHomeScope, wanHomeScope)
        XCTAssertEqual(calls.last?.url?.host, "192.168.1.50")

        // Save to vault and restore preserves both canonical identity and route config.
        var vaulted = Data()
        try session.saveToVault { vaulted = $0 }
        let restored = try DroppedNeedle.restore(vaulted, clientID: "otohari")
        XCTAssertEqual(restored.connectedAddress, wanConnectedAddress)
        #if canImport(CryptoKit)
        XCTAssertEqual(restored.offlineScope, wanOfflineScope)
        #endif
        XCTAssertEqual(restored.routeConfig.lanURL, lanHTTP)
        XCTAssertTrue(restored.routeConfig.allowLocalHTTP)
        XCTAssertEqual(restored.routeConfig.lanSSIDs, ["HomeWiFi"])
    }

    func testAutomaticFallbackOnFailureAndCellularWithoutDroppingSession() async throws {
        var calls = [URLRequest]()
        var clock: TimeInterval = 0
        var failLAN = false

        let client = try DroppedNeedle(address: remote, clientID: "otohari", fetch: { request, _ in
            calls.append(request)
            let isLAN = request.url?.host == "nas.local"
            if isLAN && failLAN {
                throw URLError(.cannotConnectToHost)
            }
            if request.httpMethod == "HEAD", request.url?.path.hasSuffix("/api/v3/version") == true {
                return Reply(status: 200, data: Data())
            }
            return Reply(status: 200, data: Data(#"{"version":"3.6.0"}"#.utf8))
        }, now: { clock }, wait: { _ in })

        let session = DroppedNeedle.LibrarySession(client: client, token: "tok-123", device: "Phone")
        try session.configureRoute(ServerRouteConfig(
            lanURL: lanHTTPS,
            mode: .auto,
            lanSSIDs: ["HomeWiFi"]
        ))
        let track = Track(id: "t1", title: "Track", artistName: "Artist", albumId: "a1", albumTitle: "Album")

        // An unavailable name must never silently bypass the allowlist.
        session.updateRouteNetwork(ServerRouteNetwork(transport: .wifi))
        _ = try await session.serverVersion()
        XCTAssertEqual(calls.map { $0.url?.host }, ["music.example"])
        calls.removeAll()

        // Non-matching Wi-Fi SSID skips LAN probe and uses WAN directly.
        session.updateRouteNetwork(ServerRouteNetwork(transport: .wifi, ssid: "CafeWiFi"))
        _ = try await session.serverVersion()
        XCTAssertEqual(calls.count, 1)
        XCTAssertEqual(calls.last?.url?.host, "music.example")
        XCTAssertEqual(try session.stream(track).url?.host, "music.example")

        // Matching Wi-Fi SSID probes LAN and routes API + streams over LAN.
        session.updateRouteNetwork(ServerRouteNetwork(transport: .wifi, ssid: "HomeWiFi"))
        _ = try await session.serverVersion()
        XCTAssertEqual(calls.count, 3) // HEAD probe + GET version
        XCTAssertEqual(calls[1].httpMethod, "HEAD")
        XCTAssertEqual(calls[1].url?.host, "nas.local")
        XCTAssertEqual(calls[2].url?.host, "nas.local")
        XCTAssertEqual(session.routeState.activeRoute, .lan)
        XCTAssertEqual(try session.stream(track).url?.host, "nas.local")

        // Cellular immediately switches to WAN without touching LAN.
        session.updateRouteNetwork(ServerRouteNetwork(transport: .cellular))
        XCTAssertEqual(session.routeState.activeRoute, .wan)
        XCTAssertEqual(session.routeState.badgeTitle, "Auto · WAN")
        XCTAssertEqual(try session.stream(track).url?.host, "music.example")
        _ = try await session.serverVersion()
        XCTAssertEqual(calls.last?.url?.host, "music.example")

        // Back on HomeWiFi, then LAN fails mid-session -> immediate transparent fallback to WAN.
        session.updateRouteNetwork(ServerRouteNetwork(transport: .wifi, ssid: "HomeWiFi"))
        _ = try await session.serverVersion()
        XCTAssertEqual(session.routeState.activeRoute, .lan)

        failLAN = true
        let version = try await session.serverVersion()
        XCTAssertEqual(version, "3.6.0")
        XCTAssertEqual(calls.last?.url?.host, "music.example")
        XCTAssertTrue(session.routeState.fallbackActive)
        XCTAssertEqual(session.routeState.lanReachable, false)
        XCTAssertEqual(try session.stream(track).url?.host, "music.example")

        // During cooldown (clock < 30s), requests go straight to WAN without stalling on LAN.
        let beforeCooldownCalls = calls.count
        _ = try await session.serverVersion()
        XCTAssertEqual(calls.count, beforeCooldownCalls + 1)
        XCTAssertEqual(calls.last?.url?.host, "music.example")

        // Once LAN recovers and cooldown expires, requests automatically return to LAN.
        failLAN = false
        clock += 31
        _ = try await session.serverVersion()
        XCTAssertEqual(session.routeState.activeRoute, .lan)
        XCTAssertFalse(session.routeState.fallbackActive)
        XCTAssertEqual(calls.last?.url?.host, "nas.local")
    }

    private func automaticSession(_ fetch: @escaping (URLRequest) async throws -> Reply) throws -> DroppedNeedle.LibrarySession {
        let client = try DroppedNeedle(address: remote, clientID: "otohari", fetch: { call, _ in
            try await fetch(call)
        }, now: { 0 }, wait: { _ in })
        let session = DroppedNeedle.LibrarySession(client: client, token: "fixture", device: "Phone")
        try session.configureRoute(ServerRouteConfig(lanURL: lanHTTPS))
        session.updateRouteNetwork(ServerRouteNetwork(transport: .ethernet))
        return session
    }

    func testAmbiguousWritesAreNeverReplayed() async throws {
        let body = #"{"folders":[{"id":"a","name":"A"},{"id":"b","name":"B"}],"placements":[]}"#
        let changes: [PlaylistFolderChange?] = [
            .create("C", parent: nil), .move("b", parent: "a"),
            .file(Pin(.playlist, "p", "Songs"), into: "a"), .delete("b"),
            nil // playback/stop
        ]
        for change in changes {
            for status in [nil, 502, 503, 504] as [Int?] {
                var writes = [String]()
                let session = try automaticSession { call in
                    if call.httpMethod == "HEAD" || call.httpMethod == "GET" {
                        return Reply(status: 200, data: Data(body.utf8))
                    }
                    writes.append(call.url?.host ?? "")
                    guard let status, call.url?.host != "music.example" else { throw URLError(.timedOut) }
                    return Reply(status: status, data: Data())
                }
                let snapshot = try await session.playlistFolders()
                let before = try XCTUnwrap(snapshot)
                do {
                    if let change {
                        _ = try await session.changePlaylistFolders(before, change)
                    } else {
                        try await session.report("stop", payload: Data("{}".utf8))
                    }
                    XCTFail("Expected the ambiguous error to reach the caller")
                } catch DNError.invalidResponse {
                    XCTAssertNotNil(status)
                } catch let error as URLError {
                    XCTAssertNil(status)
                    XCTAssertEqual(error.code, .timedOut)
                }
                XCTAssertEqual(writes, ["nas.local"])
                XCTAssertTrue(session.routeState.fallbackActive)
            }
        }
    }

    func testReadHasOnlyOneFallbackAndNeverRetriesCancellation() async throws {
        for cancel in [false, true] {
            var hosts = [String]()
            let session = try automaticSession { call in
                if call.httpMethod == "HEAD" { return Reply(status: 200, data: Data()) }
                hosts.append(call.url?.host ?? "")
                if cancel { throw CancellationError() }
                if call.url?.host == "nas.local" { return Reply(status: 504, data: Data()) }
                throw URLError(.timedOut)
            }
            do {
                _ = try await session.serverVersion()
                XCTFail("Expected the final transport error")
            } catch is CancellationError {
                XCTAssertTrue(cancel)
            } catch let error as URLError {
                XCTAssertFalse(cancel)
                XCTAssertEqual(error.code, .timedOut)
            }
            XCTAssertEqual(hosts, cancel ? ["nas.local"] : ["nas.local", "music.example"])
        }
    }

    func testWriteCanFailOverWhenConnectionWasNeverEstablished() async throws {
        var hosts = [String]()
        let session = try automaticSession { call in
            if call.httpMethod == "HEAD" { return Reply(status: 200, data: Data()) }
            hosts.append(call.url?.host ?? "")
            if call.url?.host == "nas.local" { throw URLError(.cannotConnectToHost) }
            return Reply(status: 204, data: Data())
        }
        try await session.revoke()
        XCTAssertEqual(hosts, ["nas.local", "music.example"])
    }

    func testOldConnectionTestCannotSetHealthForReplacementLAN() async throws {
        for status in [200, 405, 503] {
            weak var router: ServerRouteController?
            var hosts = [String]()
            let session = try automaticSession { call in
                hosts.append(call.url?.host ?? "")
                try router?.configure(ServerRouteConfig(lanURL: "https://replacement.local/dn"))
                return Reply(status: status, data: Data())
            }
            router = session.routeController
            let result = await session.testRouteConnection()
            XCTAssertFalse(result.reachable)
            XCTAssertEqual(hosts, ["nas.local"])
            XCTAssertNil(session.routeState.lanReachable)
            XCTAssertEqual(session.routeState.activeRoute, .wan)
        }
    }

    func testOfflineSwitchStopsExplicitConnectionTestWithoutWanFallback() async throws {
        weak var policy: DroppedNeedle.NetworkPolicy?
        var hosts = [String]()
        let session = try automaticSession { call in
            hosts.append(call.url?.host ?? "")
            policy?.offlineOnly = true
            XCTAssertTrue(Task.isCancelled)
            return Reply(status: 405, data: Data())
        }
        policy = session.policy
        let probe = await session.testRouteConnection()
        XCTAssertFalse(probe.reachable)
        XCTAssertEqual(hosts, ["nas.local"])
        XCTAssertNil(session.routeState.lanReachable)
    }

    func testOfflineDuringProbeBlocksGetAndFallbackUntilReconnected() async throws {
        weak var policy: DroppedNeedle.NetworkPolicy?
        var methods = [String]()
        let session = try automaticSession { call in
            methods.append(call.httpMethod ?? "")
            if methods.count == 1 {
                policy?.offlineOnly = true
                return Reply(status: 405, data: Data())
            }
            return Reply(status: 200, data: Data(#"{"version":"3.6.0"}"#.utf8))
        }
        policy = session.policy
        do {
            _ = try await session.serverVersion()
            XCTFail("Offline mode must stop the initial request")
        } catch let error as URLError {
            XCTAssertEqual(error.code, .notConnectedToInternet)
        }
        session.updateRouteNetwork(ServerRouteNetwork(transport: .cellular))
        session.updateRouteNetwork(ServerRouteNetwork(transport: .wifi))
        let probe = await session.testRouteConnection()
        XCTAssertFalse(probe.reachable)
        XCTAssertEqual(methods, ["HEAD"])
        XCTAssertNil(session.routeState.lanReachable)
        session.policy.offlineOnly = false
        _ = try await session.serverVersion()
        XCTAssertEqual(methods, ["HEAD", "HEAD", "GET"])
        XCTAssertEqual(session.routeState.activeRoute, .lan)
    }

    func testPerRouteProxyHeadersAndModeOverrides() async throws {
        var calls = [URLRequest]()
        let client = try DroppedNeedle(address: remote, clientID: "otohari", fetch: { request, _ in
            calls.append(request)
            if request.url?.host == "audio-ssl.itunes.apple.com" {
                return Reply(status: 404, data: Data())
            }
            if request.httpMethod == "HEAD", request.url?.path.hasSuffix("/api/v3/version") == true {
                return Reply(status: 200, data: Data())
            }
            return Reply(status: 200, data: Data(#"{"version":"3.6.0"}"#.utf8))
        }, now: { 0 }, wait: { _ in })
            .withProxy(id: "cf-id", secret: "cf-secret")

        let session = DroppedNeedle.LibrarySession(client: client, token: "tok-123", device: "Phone")
        let track = Track(id: "t1", title: "Track", artistName: "Artist", albumId: "a1", albumTitle: "Album")

        // 1. HTTPS LAN with bypassProxyOnLAN = true, attachProxyOnWAN = true
        try session.configureRoute(ServerRouteConfig(
            lanURL: lanHTTPS,
            mode: .auto,
            bypassProxyOnLAN: true,
            attachProxyOnWAN: true
        ))
        session.updateRouteNetwork(ServerRouteNetwork(transport: .wifi))
        _ = try await session.serverVersion()
        let lanCall = try XCTUnwrap(calls.last)
        XCTAssertEqual(lanCall.url?.host, "nas.local")
        XCTAssertNil(lanCall.value(forHTTPHeaderField: "CF-Access-Client-Id"))
        XCTAssertNil(lanCall.value(forHTTPHeaderField: "CF-Access-Client-Secret"))
        XCTAssertNil(try session.stream(track).value(forHTTPHeaderField: "CF-Access-Client-Secret"))

        let replayBase = URLRequest(url: URL(string: remote + "/api/v3/scrobble/submit")!)
        let lanReplay = session.replayHeaders(replayBase)
        XCTAssertEqual(lanReplay.url?.host, "nas.local")
        XCTAssertNil(lanReplay.value(forHTTPHeaderField: "CF-Access-Client-Secret"))

        // Switch to WAN -> proxy headers attached.
        try session.configureRoute(ServerRouteConfig(
            lanURL: lanHTTPS,
            mode: .wan,
            bypassProxyOnLAN: true,
            attachProxyOnWAN: true
        ))
        XCTAssertEqual(session.routeState.status, .wan)
        XCTAssertEqual(session.routeState.badgeTitle, "WAN")
        let wanStream = try session.stream(track)
        XCTAssertEqual(wanStream.url?.host, "music.example")
        XCTAssertEqual(wanStream.value(forHTTPHeaderField: "CF-Access-Client-Id"), "cf-id")
        XCTAssertEqual(wanStream.value(forHTTPHeaderField: "CF-Access-Client-Secret"), "cf-secret")
        let wanReplay = session.replayHeaders(replayBase)
        XCTAssertEqual(wanReplay.url?.host, "music.example")
        XCTAssertEqual(wanReplay.value(forHTTPHeaderField: "CF-Access-Client-Secret"), "cf-secret")

        // 2. HTTPS LAN with bypassProxyOnLAN = false -> proxy headers attached on LAN too.
        try session.configureRoute(ServerRouteConfig(
            lanURL: lanHTTPS,
            mode: .lan,
            bypassProxyOnLAN: false,
            attachProxyOnWAN: false
        ))
        XCTAssertEqual(session.routeState.status, .lan)
        XCTAssertEqual(session.routeState.badgeTitle, "LAN")
        let lanProxiedStream = try session.stream(track)
        XCTAssertEqual(lanProxiedStream.url?.host, "nas.local")
        XCTAssertEqual(lanProxiedStream.value(forHTTPHeaderField: "CF-Access-Client-Id"), "cf-id")
        XCTAssertEqual(lanProxiedStream.value(forHTTPHeaderField: "CF-Access-Client-Secret"), "cf-secret")

        // 3. HTTP LAN never receives proxy secrets even if bypassProxyOnLAN = false.
        try session.configureRoute(ServerRouteConfig(
            lanURL: lanHTTP,
            allowLocalHTTP: true,
            mode: .lan,
            bypassProxyOnLAN: false,
            attachProxyOnWAN: true
        ))
        let httpLANStream = try session.stream(track)
        XCTAssertEqual(httpLANStream.url?.scheme, "http")
        XCTAssertNil(httpLANStream.value(forHTTPHeaderField: "CF-Access-Client-Id"))
        XCTAssertNil(httpLANStream.value(forHTTPHeaderField: "CF-Access-Client-Secret"))

        // 4. WAN with attachProxyOnWAN = false omits proxy headers.
        try session.configureRoute(ServerRouteConfig(
            lanURL: lanHTTPS,
            mode: .wan,
            bypassProxyOnLAN: true,
            attachProxyOnWAN: false
        ))
        let unproxiedWAN = try session.stream(track)
        XCTAssertEqual(unproxiedWAN.url?.host, "music.example")
        XCTAssertNil(unproxiedWAN.value(forHTTPHeaderField: "CF-Access-Client-Secret"))

        // 5. External preview URLs are never rewritten or given credentials.
        let sample = PreviewClip(title: "Clip", artist: "Band", address: "https://audio-ssl.itunes.apple.com/clip")
        do { _ = try await session.previewBytes(sample); XCTFail("Expected 404") } catch DNError.invalidResponse {}
        XCTAssertEqual(calls.last?.url?.host, "audio-ssl.itunes.apple.com")
        XCTAssertNil(calls.last?.value(forHTTPHeaderField: "Authorization"))
        XCTAssertNil(calls.last?.value(forHTTPHeaderField: "CF-Access-Client-Secret"))
    }
}
