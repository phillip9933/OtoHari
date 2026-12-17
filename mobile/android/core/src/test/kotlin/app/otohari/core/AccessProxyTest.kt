package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class AccessProxyTest {
    private val server = "https://music.example/dn"
    private val id = "CF-Access-Client-Id"
    private val secret = "CF-Access-Client-Secret"
    private val track = Track("song", "One", "Artist", "Album", "abc")
    private val calls = mutableListOf<Request>()
    private val client = DroppedNeedle(server, "tv", { request, _ ->
        calls += request
        val path = request.url.encodedPath
        val body = when {
            path.endsWith("/openapi.json") -> "{}"
            path.endsWith("/providers") -> """{"device_authorization":true,"local":true}"""
            path.endsWith("/device") -> """{"user_code":"ABC-234","device_code":"private","expires_in":60,"interval":2,
                "verification_uri":"https://music.example/dn/connect/device"}"""
            path.endsWith("/token") -> """{"access_token":"test","token_type":"Bearer","credential_kind":"device_session"}"""
            path.endsWith("/login") -> """{"token":"test"}"""
            path.endsWith("/me") -> """{"id":"user","display_name":"User"}"""
            path.endsWith("/access") -> """{"allowed":true}"""
            else -> "audio"
        }
        Reply(if (path.endsWith("/logout")) 204 else 200, body.toByteArray(), "audio/mpeg")
    }, { 0 }, {})
    private val configured = client.withProxy("fixture-id", "fixture-secret")

    private fun verify(call: Request) {
        assertEquals("fixture-id", call.header(id))
        assertEquals("fixture-secret", call.header(secret))
        assertFalse(call.url.toString().contains("fixture"))
    }

    @Test fun deviceFlowAndMediaKeepTheSameServerBoundToken() = runBlocking {
        val session = configured.link("TV") {
            assertFalse(it.qr.contains("fixture"))
            assertFalse(it.address.contains("fixture"))
        }
        val download = session.downloadRequest(track)
        assertEquals(4, calls.size)
        assertTrue(calls.take(3).all { it.header("Authorization") == null })
        val media = listOf(download, session.stream(track), session.stream(track, StreamQuality(Codec.MP3, 320)))
        assertTrue(media.all { it.header("Authorization") == "Bearer test" })
        (calls + media).forEach(::verify)
        session.saveToVault { verify(DroppedNeedle.restore(it, "tv").stream(track)) }
        assertFalse(session.servicesPage.contains("fixture"))
        session.revoke()
        verify(calls.last())
        assertNull(client.Session("test", "TV").stream(track).header(secret))
    }

    @Test fun passwordAndDeviceTokenUseProxyWhileExternalPreviewsStayAnonymous() = runBlocking {
        configured.passwordOptions().signIn(DroppedNeedle.PasswordMethod.Local, "test", "pass", "Phone")
        val session = configured.signInWithToken("test", "Phone")
        assertEquals(3, calls.size)
        calls.forEach(::verify)
        session.previewBytes(PreviewClip("Clip", "Band", "https://audio-ssl.itunes.apple.com/clip"))
        listOf(id, secret, "Authorization").forEach { assertNull(calls.last().header(it)) }
    }

    @Test fun blockedProviderDiscoveryStopsBeforeRequestingCredentials() = runBlocking {
        for (status in listOf(200, 302, 401, 403)) {
            var attempts = 0
            val blocked = DroppedNeedle(server, "tv", { _, _ ->
                attempts++
                Reply(status, "<html>private</html>".toByteArray(), "text/html; charset=utf-8")
            }, { 0 }, {})
            val initial = runCatching { blocked.pairing() }.exceptionOrNull() as LinkFailure
            assertTrue(initial.explanation.contains("proxy authentication"))
            val proxy = blocked.withProxy("fixture-id", "fixture-secret")
            val problem = runCatching { proxy.passwordOptions() }.exceptionOrNull() as LinkFailure
            assertTrue(problem.explanation.contains("proxy service token"))
            assertFalse(problem.explanation.contains("private"))
            assertEquals(2, attempts)
        }
    }

    @Test fun onlyTheConfiguredSchemaGetsProxyHeadersWithoutSessionToken() = runBlocking {
        assertFalse(configured.Session("test", "Phone").supportsAlbumDismissal())
        verify(calls.single())
        assertEquals("$server/openapi.json", calls.single().url.toString())
        assertNull(calls.single().header("Authorization"))
        val proxy = AccessProxy(server.toHttpUrl(), "fixture-id", "fixture-secret")
        for (suffix in listOf("openapi.json", "openapi.json?query", "other/openapi.json")) {
            val request = Request.Builder().url("$server/$suffix").build()
            assertSame(request, proxy.attach(request))
        }
    }

    @Test fun refusesOtherHostsPortsBasePathsAndInvalidValues() {
        val proxy = AccessProxy(server.toHttpUrl(), "fixture-id", "fixture-secret")
        for (url in listOf("http://music.example/dn/api/v3/me", "https://music.example:444/dn/api/v3/me",
            "https://other.example/dn/api/v3/me", "$server-other/api/v3/me", "$server/profile",
            "$server/api/v3/me#fragment", "$server/api/v3/a%2Fb", "$server/api/v3/a%252fb")) {
            val call = Request.Builder().url(url).build()
            assertSame(call, proxy.attach(call))
        }
        for (bad in listOf("", " ", "x\n", "雪", "x".repeat(513))) {
            assertTrue(runCatching { client.withProxy(bad, "valid") }.isFailure)
            assertTrue(runCatching { client.withProxy("valid", bad) }.isFailure)
        }
        assertTrue(runCatching { client.withProxy("x".repeat(257), "valid") }.isFailure)
    }
}
