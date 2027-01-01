package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList

class ServerRouteTest {
    private val remote = "https://music.example/dn"
    private val lanHTTPS = "https://nas.local/dn"
    private val lanHTTP = "http://192.168.1.50:8688"

    @Test fun lanURLValidationAndSSIDNormalization() {
        assertEquals(
            "https://nas.local/dn",
            ServerRouteConfig.validateURL(" https://nas.local/dn/ ", allowLocalHTTP = false)
        )
        assertEquals(
            lanHTTP,
            ServerRouteConfig.validateURL("$lanHTTP/", allowLocalHTTP = true, clientID = "otohari")
        )
        assertEquals(
            "http://music.local:8080/dn",
            ServerRouteConfig.validateURL("http://music.local:8080/dn", allowLocalHTTP = true, clientID = "otohari-tv")
        )

        // HTTP requires explicit allowLocalHTTP consent and an approved client/private host.
        assertTrue(runCatching { ServerRouteConfig.validateURL(lanHTTP, allowLocalHTTP = false) }.isFailure)
        assertTrue(runCatching { ServerRouteConfig.validateURL(lanHTTP, allowLocalHTTP = true, clientID = "other") }.isFailure)
        for (invalid in listOf(
            "", "   ", "ftp://music.local", "http://example.com", "http://127.0.0.1:8080",
            "http://169.254.169.254", "http://100.64.0.1:8080", "https://user:pass@nas.local",
            "https://nas.local?a=1", "https://nas.local#frag", "https://nas.local/a%2Fb",
            "https://nas.local/../secret", "https://nas.local:0", "http://192.168.1.50\\@evil.example"
        )) {
            assertTrue(invalid, runCatching { ServerRouteConfig.validateURL(invalid, allowLocalHTTP = true) }.isFailure)
        }

        val ssids = ServerRouteConfig.parseSSIDs(" HomeWiFi , Studio, HomeWiFi, \n , Guest ")
        assertEquals(listOf("HomeWiFi", "Studio", "Guest"), ssids)

        val config = ServerRouteConfig(
            lanURL = "$lanHTTP/",
            allowLocalHTTP = true,
            mode = ServerRouteMode.Auto,
            lanSSIDs = listOf(" HomeWiFi ", "HomeWiFi")
        ).validated(clientID = "otohari")
        assertEquals(lanHTTP, config.lanURL)
        assertEquals(listOf("HomeWiFi"), config.lanSSIDs)
    }

    @Test fun canonicalIdentityAndVaultRoundTripPreservedAcrossLANAndWAN() = runBlocking {
        val calls = mutableListOf<Request>()
        var clock = 100_000L
        val client = DroppedNeedle(remote, "otohari", { request, _ ->
            calls.add(request)
            when {
                request.method == "HEAD" && request.url.encodedPath.endsWith("/api/v3/version") ->
                    Reply(200, byteArrayOf())
                request.url.encodedPath.endsWith("/api/v3/me") ->
                    Reply(200, """{"id":"listener-42","display_name":"Alex"}""".toByteArray())
                else ->
                    Reply(200, """{"version":"3.6.0"}""".toByteArray())
            }
        }, { clock }, {}).withProxy("cf-id", "cf-secret")

        val session = client.Session("tok-123", "Phone")
        val wanOfflineScope = session.offlineScope
        val wanSessionScope = session.sessionScope
        val wanConnectedAddress = session.connectedAddress
        val wanHomeScope = session.homeScope()
        val wanHomeKey = session.homeKey()

        session.configureRoute(
            ServerRouteConfig(
                lanURL = lanHTTP,
                allowLocalHTTP = true,
                mode = ServerRouteMode.Auto,
                lanSSIDs = listOf("HomeWiFi"),
                bypassProxyOnLAN = true,
                attachProxyOnWAN = true
            )
        )
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Wifi, "HomeWiFi"))

        val probe = session.testRouteConnection()
        assertTrue(probe.reachable)
        assertEquals(ServerRouteKind.LAN, probe.route)
        assertEquals(ServerRouteKind.LAN, session.routeState.activeRoute)
        assertEquals(ServerRouteStatus.Auto, session.routeState.status)
        assertEquals("Auto · LAN", session.routeState.badgeTitle)
        assertEquals(lanHTTP, session.activeAddress)

        // Canonical server identity stays identical on LAN.
        assertEquals(wanConnectedAddress, session.connectedAddress)
        assertSame(wanSessionScope, session.sessionScope)
        assertEquals(wanOfflineScope, session.offlineScope)
        assertEquals(wanHomeScope, session.homeScope())
        assertEquals(wanHomeKey, session.homeKey())
        assertEquals("192.168.1.50", calls.last().url.host)

        // Save to vault and restore preserves both canonical identity and route config.
        lateinit var vaulted: ByteArray
        session.saveToVault { vaulted = it.copyOf() }
        val restored = DroppedNeedle.restore(vaulted, "otohari")
        assertEquals(wanConnectedAddress, restored.connectedAddress)
        assertEquals(wanOfflineScope, restored.offlineScope)
        assertEquals(lanHTTP, restored.routeConfig.lanURL)
        assertTrue(restored.routeConfig.allowLocalHTTP)
        assertEquals(listOf("HomeWiFi"), restored.routeConfig.lanSSIDs)
    }

    @Test fun automaticProbingFallbackAndCooldownAcrossNetworks() = runBlocking {
        val calls = mutableListOf<Request>()
        var clock = 0L
        var failLAN = false
        var failLANStatus: Int? = null
        var headReturns405 = false

        val client = DroppedNeedle(remote, "otohari", { request, _ ->
            calls.add(request)
            val isLAN = request.url.host == "nas.local"
            if (isLAN && failLAN) {
                throw ConnectException("cannotConnectToHost")
            }
            if (isLAN && failLANStatus != null) {
                return@DroppedNeedle Reply(failLANStatus!!, byteArrayOf())
            }
            if (request.method == "HEAD" && request.url.encodedPath.endsWith("/api/v3/version")) {
                return@DroppedNeedle Reply(if (headReturns405) 405 else 200, byteArrayOf())
            }
            val path = request.url.encodedPath
            val body = when {
                path.endsWith("/download/access") -> """{"allowed":true}"""
                path.endsWith("/logout") -> ""
                else -> """{"version":"3.6.0"}"""
            }
            Reply(if (path.endsWith("/logout")) 204 else 200, body.toByteArray())
        }, { clock }, {})

        val session = client.Session("tok-123", "Phone")
        session.configureRoute(
            ServerRouteConfig(
                lanURL = lanHTTPS,
                mode = ServerRouteMode.Auto,
                lanSSIDs = listOf("HomeWiFi")
            )
        )
        val track = Track("t1", "Track", "Artist", "Album", "a1")

        // An unavailable name must never silently bypass the allowlist.
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Wifi))
        assertEquals("3.6.0", session.serverVersion())
        assertEquals("music.example", calls.single().url.host)
        calls.clear()

        // Non-matching Wi-Fi SSID skips LAN probe and uses WAN directly.
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Wifi, "CafeWiFi"))
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(1, calls.size)
        assertEquals("music.example", calls.last().url.host)
        assertEquals("music.example", session.stream(track).url.host)

        // Matching Wi-Fi SSID probes LAN (testing HEAD 405 -> GET fallback) and routes API, streams & downloads over LAN.
        headReturns405 = true
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Wifi, "HomeWiFi"))
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(4, calls.size) // HEAD 405 + GET probe + GET version
        assertEquals("HEAD", calls[1].method)
        assertEquals("nas.local", calls[1].url.host)
        assertEquals("GET", calls[2].method)
        assertEquals("nas.local", calls[2].url.host)
        assertEquals("nas.local", calls[3].url.host)
        assertEquals(ServerRouteKind.LAN, session.routeState.activeRoute)
        assertEquals("nas.local", session.stream(track).url.host)
        assertEquals("nas.local", session.downloadRequest(track).url.host)

        // Cellular immediately switches to WAN without touching LAN.
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Cellular))
        assertEquals(ServerRouteKind.WAN, session.routeState.activeRoute)
        assertEquals("Auto · WAN", session.routeState.badgeTitle)
        assertEquals("music.example", session.stream(track).url.host)
        assertEquals("3.6.0", session.serverVersion())
        assertEquals("music.example", calls.last().url.host)

        // Offline network skips LAN immediately too.
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Offline))
        assertEquals(ServerRouteKind.WAN, session.routeState.activeRoute)

        // Back on HomeWiFi, then LAN fails mid-session -> immediate transparent fallback to WAN.
        headReturns405 = false
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Wifi, "HomeWiFi"))
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(ServerRouteKind.LAN, session.routeState.activeRoute)

        failLAN = true
        assertEquals("3.6.0", session.serverVersion())
        assertEquals("music.example", calls.last().url.host)
        assertTrue(session.routeState.fallbackActive)
        assertEquals(false, session.routeState.lanReachable)
        assertEquals("music.example", session.stream(track).url.host)

        // During 30s cooldown (clock < 30_000), requests go straight to WAN without stalling on LAN.
        val beforeCooldownCalls = calls.size
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(beforeCooldownCalls + 1, calls.size)
        assertEquals("music.example", calls.last().url.host)

        // Once LAN recovers and cooldown expires, requests automatically return to LAN.
        failLAN = false
        clock += 31_000L
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(ServerRouteKind.LAN, session.routeState.activeRoute)
        assertFalse(session.routeState.fallbackActive)
        assertEquals("nas.local", calls.last().url.host)

        // HTTP 503 on LAN also fails over to WAN and starts a 30s cooldown.
        failLANStatus = 503
        assertEquals("3.6.0", session.serverVersion())
        assertEquals("music.example", calls.last().url.host)
        assertTrue(session.routeState.fallbackActive)
        assertEquals(false, session.routeState.lanReachable)

        // Logout routes over active route (currently WAN during cooldown, then LAN after recovery).
        session.revoke()
        assertEquals("music.example", calls.last().url.host)
        assertTrue(calls.last().url.encodedPath.endsWith("/api/v3/auth/logout"))

        failLANStatus = null
        clock += 31_000L
        assertEquals("3.6.0", session.serverVersion())
        session.revoke()
        assertEquals("nas.local", calls.last().url.host)
    }

    @Test fun playbackStopPreservesNoRetryInvariantOnAmbiguousLANFailure() = runBlocking {
        val calls = mutableListOf<Request>()
        var clock = 0L
        var lanTimeout = false
        var lan503 = false

        val client = DroppedNeedle(remote, "otohari", { request, _ ->
            calls.add(request)
            if (request.url.host == "nas.local") {
                if (lanTimeout) throw SocketTimeoutException("Read timed out")
                if (lan503) return@DroppedNeedle Reply(503, byteArrayOf())
            }
            if (request.method == "HEAD" && request.url.encodedPath.endsWith("/api/v3/version")) {
                return@DroppedNeedle Reply(200, byteArrayOf())
            }
            Reply(200, """{"version":"3.6.0","accepted":true,"scrobbled":true}""".toByteArray())
        }, { clock }, {})

        val session = client.Session("tok-123", "Phone")
        session.configureRoute(ServerRouteConfig(lanURL = lanHTTPS, mode = ServerRouteMode.Auto))
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Ethernet))
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(ServerRouteKind.LAN, session.routeState.activeRoute)

        // Ambiguous timeout on playback/stop must NOT retry on WAN.
        calls.clear()
        lanTimeout = true
        val stopEvent = Listen.Event(Listen.Kind.Stop, JSONObject().put("track_id", "t1"))
        assertTrue(runCatching { session.report(stopEvent) }.exceptionOrNull() is IOException)
        assertEquals(1, calls.size)
        assertEquals("nas.local", calls.single().url.host)
        assertTrue(calls.single().url.encodedPath.endsWith("/api/v3/playback/stop"))
        assertEquals(false, session.routeState.lanReachable)

        // Recover LAN after cooldown expires, then verify HTTP 503 on playback/stop also never retries.
        lanTimeout = false
        clock += 31_000L
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(ServerRouteKind.LAN, session.routeState.activeRoute)
        calls.clear()
        lan503 = true
        assertTrue(runCatching { session.report(stopEvent) }.exceptionOrNull() is IOException)
        assertEquals(1, calls.size)
        assertEquals("nas.local", calls.single().url.host)
        assertEquals(false, session.routeState.lanReachable)
    }

    private fun autoSession(fetch: suspend (Request) -> Reply) =
        DroppedNeedle(remote, "otohari", { request, _ -> fetch(request) }, { 100_000L }, {})
            .Session("fixture", "Phone").apply {
                configureRoute(ServerRouteConfig(lanURL = lanHTTPS))
                updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Ethernet))
            }

    @Test fun ambiguousFolderWritesAreNeverReplayed() = runBlocking {
        val folders = """{"folders":[{"id":"a","name":"A"},{"id":"b","name":"B"}],"placements":[]}"""
        val changes = listOf(
            PlaylistFolderChange.Create("C", null), PlaylistFolderChange.Move("b", "a"),
            PlaylistFolderChange.File(Pin(Kind.Playlist, "p", "Songs"), "a"), PlaylistFolderChange.Delete("b")
        )
        for (change in changes) for (failure in listOf(null, 502, 503, 504)) {
            val writes = mutableListOf<String>()
            val session = autoSession { request ->
                when (request.method) {
                    "HEAD", "GET" -> Reply(200, folders.toByteArray())
                    else -> {
                        writes += request.url.host
                        if (failure == null || request.url.host == "music.example") throw SocketTimeoutException()
                        Reply(failure, byteArrayOf())
                    }
                }
            }
            val before = session.playlistFolders()
            assertTrue(runCatching { session.changePlaylistFolders(before, change) }.exceptionOrNull() is IOException)
            assertEquals(listOf("nas.local"), writes)
            assertTrue(session.routeState.fallbackActive)
        }
    }

    @Test fun automaticReadHasOnlyOneFallbackAndNeverRetriesCancellation() = runBlocking {
        for (cancel in listOf(false, true)) {
            val hosts = mutableListOf<String>()
            val session = autoSession { request ->
                if (request.method == "HEAD") return@autoSession Reply(200, byteArrayOf())
                hosts += request.url.host
                if (cancel) throw CancellationException()
                if (request.url.host == "nas.local") Reply(504, byteArrayOf()) else throw SocketTimeoutException()
            }
            val error = runCatching { session.serverVersion() }.exceptionOrNull()
            if (cancel) {
                assertTrue(error is CancellationException)
                assertEquals(listOf("nas.local"), hosts)
            } else {
                assertTrue(error is SocketTimeoutException)
                assertEquals(listOf("nas.local", "music.example"), hosts)
            }
        }
    }

    @Test fun writeCanFailOverWhenConnectionWasNeverEstablished() = runBlocking {
        val hosts = mutableListOf<String>()
        val session = autoSession { request ->
            if (request.method == "HEAD") return@autoSession Reply(200, byteArrayOf())
            hosts += request.url.host
            if (request.url.host == "nas.local") throw ConnectException()
            Reply(204, byteArrayOf())
        }
        session.revoke()
        assertEquals(listOf("nas.local", "music.example"), hosts)
    }

    @Test fun offlineSwitchCancelsWarmProbeAndAllowsLaterRecovery() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        val methods = CopyOnWriteArrayList<String>()
        // The local-phone constructor enables production network events with an injected transport.
        val session = DroppedNeedle.localPhone("http://music.local") { call, _ ->
            methods += call.method
            if (methods.size == 1) {
                started.complete(Unit)
                try { awaitCancellation() } finally { stopped.complete(Unit) }
            }
            Reply(200, """{"version":"3.6.0"}""".toByteArray())
        }.Session("fixture", "Phone")
        val wifi = ServerRouteNetwork(ServerRouteNetwork.Transport.Wifi)
        val cellular = ServerRouteNetwork(ServerRouteNetwork.Transport.Cellular)
        session.updateRouteNetwork(cellular)
        session.configureRoute(ServerRouteConfig(lanURL = lanHTTPS))
        session.updateRouteNetwork(wifi)
        withTimeout(5000) { started.await() }
        session.offlineOnly = true
        withTimeout(5000) { stopped.await() }
        session.updateRouteNetwork(cellular)
        session.updateRouteNetwork(wifi)
        assertFalse(session.testRouteConnection().reachable)
        assertEquals(listOf("HEAD"), methods)
        session.offlineOnly = false
        assertEquals("3.6.0", session.serverVersion())
        assertEquals(listOf("HEAD", "HEAD", "GET"), methods)
        assertEquals(ServerRouteKind.LAN, session.routeState.activeRoute)
    }

    @Test fun offlineSwitchStopsExplicitConnectionTestWithoutWanFallback() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val hosts = mutableListOf<String>()
        val session = autoSession { request ->
            hosts += request.url.host
            started.complete(Unit)
            awaitCancellation()
        }
        withTimeout(5000) {
            val probe = async { session.testRouteConnection() }
            started.await()
            session.offlineOnly = true
            assertFalse(probe.await().reachable)
        }
        assertEquals(listOf("nas.local"), hosts)
        assertNull(session.routeState.lanReachable)
    }

    @Test fun offlineDuringProbeBlocksGetAndFallback() = runBlocking {
        val methods = mutableListOf<String>()
        lateinit var session: DroppedNeedle.Session
        session = autoSession { request ->
            methods += request.method
            session.offlineOnly = true
            Reply(405, byteArrayOf())
        }
        assertTrue(runCatching { session.serverVersion() }.exceptionOrNull() is ConnectException)
        assertEquals(listOf("HEAD"), methods)
        assertNull(session.routeState.lanReachable)
    }

    @Test fun perRouteProxyHeadersAndModeOverrides() = runBlocking {
        val calls = mutableListOf<Request>()
        val client = DroppedNeedle(remote, "otohari", { request, _ ->
            calls.add(request)
            if (request.url.host == "audio-ssl.itunes.apple.com") {
                return@DroppedNeedle Reply(200, "audio".toByteArray(), "audio/mpeg")
            }
            if (request.method == "HEAD" && request.url.encodedPath.endsWith("/api/v3/version")) {
                return@DroppedNeedle Reply(200, byteArrayOf())
            }
            if (request.url.encodedPath.endsWith("/openapi.json")) {
                return@DroppedNeedle Reply(200, "{}".toByteArray())
            }
            Reply(200, """{"version":"3.6.0"}""".toByteArray())
        }, { 0L }, {}).withProxy("cf-id", "cf-secret")

        val session = client.Session("tok-123", "Phone")
        val track = Track("t1", "Track", "Artist", "Album", "a1")

        // 1. HTTPS LAN with bypassProxyOnLAN = true, attachProxyOnWAN = true
        session.configureRoute(
            ServerRouteConfig(
                lanURL = lanHTTPS,
                mode = ServerRouteMode.Auto,
                bypassProxyOnLAN = true,
                attachProxyOnWAN = true
            )
        )
        session.updateRouteNetwork(ServerRouteNetwork(ServerRouteNetwork.Transport.Wifi))
        assertEquals("3.6.0", session.serverVersion())
        val lanCall = calls.last()
        assertEquals("nas.local", lanCall.url.host)
        assertNull(lanCall.header("CF-Access-Client-Id"))
        assertNull(lanCall.header("CF-Access-Client-Secret"))
        assertNull(session.stream(track).header("CF-Access-Client-Secret"))

        val replayBase = Request.Builder().url("$remote/api/v3/scrobble/submit").build()
        val lanReplay = session.replayHeaders(replayBase)
        assertEquals("nas.local", lanReplay.url.host)
        assertNull(lanReplay.header("CF-Access-Client-Secret"))

        // Switch to WAN -> proxy headers attached.
        session.configureRoute(
            ServerRouteConfig(
                lanURL = lanHTTPS,
                mode = ServerRouteMode.WAN,
                bypassProxyOnLAN = true,
                attachProxyOnWAN = true
            )
        )
        assertEquals(ServerRouteStatus.WAN, session.routeState.status)
        assertEquals("WAN", session.routeState.badgeTitle)
        val wanStream = session.stream(track)
        assertEquals("music.example", wanStream.url.host)
        assertEquals("cf-id", wanStream.header("CF-Access-Client-Id"))
        assertEquals("cf-secret", wanStream.header("CF-Access-Client-Secret"))
        val wanReplay = session.replayHeaders(replayBase)
        assertEquals("music.example", wanReplay.url.host)
        assertEquals("cf-secret", wanReplay.header("CF-Access-Client-Secret"))

        // Schema probe on WAN attaches proxy headers without session Authorization.
        assertFalse(session.supportsAlbumDismissal())
        assertEquals("cf-id", calls.last().header("CF-Access-Client-Id"))
        assertEquals("cf-secret", calls.last().header("CF-Access-Client-Secret"))
        assertNull(calls.last().header("Authorization"))

        // 2. HTTPS LAN with bypassProxyOnLAN = false -> proxy headers attached on LAN too.
        session.configureRoute(
            ServerRouteConfig(
                lanURL = lanHTTPS,
                mode = ServerRouteMode.LAN,
                bypassProxyOnLAN = false,
                attachProxyOnWAN = false
            )
        )
        assertEquals(ServerRouteStatus.LAN, session.routeState.status)
        assertEquals("LAN", session.routeState.badgeTitle)
        val lanProxiedStream = session.stream(track)
        assertEquals("nas.local", lanProxiedStream.url.host)
        assertEquals("cf-id", lanProxiedStream.header("CF-Access-Client-Id"))
        assertEquals("cf-secret", lanProxiedStream.header("CF-Access-Client-Secret"))

        // 3. HTTP LAN never receives proxy secrets even if bypassProxyOnLAN = false.
        session.configureRoute(
            ServerRouteConfig(
                lanURL = lanHTTP,
                allowLocalHTTP = true,
                mode = ServerRouteMode.LAN,
                bypassProxyOnLAN = false,
                attachProxyOnWAN = true
            )
        )
        val httpLANStream = session.stream(track)
        assertEquals("http", httpLANStream.url.scheme)
        assertNull(httpLANStream.header("CF-Access-Client-Id"))
        assertNull(httpLANStream.header("CF-Access-Client-Secret"))

        // 4. WAN with attachProxyOnWAN = false omits proxy headers.
        session.configureRoute(
            ServerRouteConfig(
                lanURL = lanHTTPS,
                mode = ServerRouteMode.WAN,
                bypassProxyOnLAN = true,
                attachProxyOnWAN = false
            )
        )
        val unproxiedWAN = session.stream(track)
        assertEquals("music.example", unproxiedWAN.url.host)
        assertNull(unproxiedWAN.header("CF-Access-Client-Secret"))

        // 5. External preview URLs are never rewritten or given credentials.
        val sample = PreviewClip("Clip", "Band", "https://audio-ssl.itunes.apple.com/clip")
        assertEquals("audio", session.previewBytes(sample).decodeToString())
        assertEquals("audio-ssl.itunes.apple.com", calls.last().url.host)
        assertNull(calls.last().header("Authorization"))
        assertNull(calls.last().header("CF-Access-Client-Secret"))
    }
}
