package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlexLoginTest {
    private val server = "https://example.test/proxy/dn"
    private val offered = """{"plex":true}"""
    private val secret = "abcdefghijk1234567890abcdefghijk1234567890_="
    private val page = "https://app.plex.tv/auth#?clientID=client-1&code=Abcd-01&context%5Bdevice%5D%5Bproduct%5D=DroppedNeedle"
    private val grant = """{"pin_id":5000000000,"pin_secret":"$secret","authorize_url":"$page"}"""
    private val done = """{"completed":true,"user":{"id":"u"},"token":"session"}"""
    private val calls = mutableListOf<Request>()
    private val delays = mutableListOf<Long>()
    private var elapsed = 0L

    private fun fixture(vararg replies: Pair<Int, String>, pause: (Long) -> Unit = { elapsed += it }): DroppedNeedle {
        calls.clear()
        delays.clear()
        elapsed = 0
        return DroppedNeedle("$server/", "otohari-tv", { request, _ ->
            val (status, body) = replies[calls.size]
            calls += request
            Reply(status, body.toByteArray())
        }, { elapsed }, { delays.add(it); pause(it) })
    }

    @Test fun proxiedPlexKeepsServiceCredentialsOnDnOnly() = runBlocking {
        val choice = fixture(200 to offered, 200 to grant, 200 to done)
            .withProxy("fixture-id", "fixture-secret").pairing()
        choice.start("TV") { assertEquals(page, it.qr) }
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.url.host == "example.test" && it.header("CF-Access-Client-Secret") == "fixture-secret" })
    }

    @Test fun loginWaitsForConfirmationAndKeepsPrivateProofOnlyInDnPollBody() = runBlocking {
        val choice = fixture(200 to offered, 200 to grant, 429 to "", 200 to """{"completed":false}""",
            200 to done, 200 to """{"items":[]}""", 204 to "").pairing()
        assertTrue(choice.usesPlex)
        assertEquals(server, choice.address)
        assertEquals("$server/api/v3/auth/providers?client_id=otohari-tv", calls.single().url.toString())
        var shown = 0
        val session = choice.start("TV") {
            assertEquals(page, it.qr)
            assertEquals(server, it.address)
            assertTrue(it.code.isEmpty())
            assertEquals(2, calls.size)
            shown++
        }
        assertEquals(1, shown)
        assertEquals(listOf(3000L, 8000L, 8000L), delays)
        assertEquals("$server/api/v3/auth/plex/start", calls[1].url.toString())
        assertEquals(0L, calls[1].body!!.contentLength())
        for (call in calls.drop(2)) {
            assertEquals("POST", call.method)
            assertEquals("$server/api/v3/auth/plex/poll/login", call.url.toString())
            assertNull(call.header("Authorization"))
            val claim = JSONObject(Buffer().also { call.body!!.writeTo(it) }.readUtf8())
            assertEquals(secret, claim.getString("pin_secret"))
            assertEquals(5000000000L, claim.getLong("pin_id"))
            assertEquals("bearer", claim.getString("transport"))
        }
        session.saveToVault {
            val record = it.decodeToString()
            assertFalse(record.contains(secret))
            assertFalse(record.contains("Abcd-01"))
        }
        session.tracks(false)
        session.revoke()
        assertEquals("Bearer session", calls[5].header("Authorization"))
        assertEquals("$server/api/v3/auth/logout", calls.last().url.toString())
    }

    @Test fun devicePairingIsPreferredAndAFailureNeverDowngrades() {
        val client = fixture(200 to """{"device_authorization":true,"plex":true}""", 403 to "")
        assertThrows(LinkFailure::class.java) {
            runBlocking {
                val method = client.pairing()
                assertFalse(method.usesPlex)
                method.start("TV") { fail() }
            }
        }
        assertEquals("$server/api/v3/auth/app-connect/device", calls.last().url.toString())
        assertEquals(2, calls.size)
        assertThrows(LinkFailure::class.java) { runBlocking { fixture(200 to offered).link("TV") { fail() } } }
        for (invalid in listOf("""{"plex":"true"}""", """{"plex":false}""",
                """{"device_authorization":null,"plex":true}""", """{"device_authorization":0,"plex":true}""")) {
            assertThrows(LinkFailure::class.java) { runBlocking { fixture(200 to invalid).pairing() } }
            assertEquals(1, calls.size)
        }
    }

    @Test fun rejectsModifiedPagesAndMalformedPinBeforeDisplayingAnything() {
        for (bad in listOf(grant.replace("app.plex.tv", "app.plex.tv.invalid"), grant.replace("https:", "http:"),
                grant.replace("Abcd-01", secret.dropLast(1)), grant.replace("Abcd-01", "A&forwardUrl=B"),
                grant.replace("5000000000", "-1"), grant.replace("5000000000", "\"45\""), grant.replace(secret, ""))) {
            assertThrows(LinkFailure::class.java) {
                runBlocking { fixture(200 to offered, 200 to bad).pairing().start("TV") { fail() } }
            }
            assertEquals(2, calls.size)
        }
    }

    @Test fun rejectsPartialOrDeniedLoginAndNeverExposesAnErrorBody() {
        for (result in listOf(403 to "private", 503 to "private", 200 to """{"completed":true}""",
            200 to done.replace("true", "false"), 200 to done.replace("session", "invalid token"),
            200 to done.replace("session", secret))) {
            val error = assertThrows(LinkFailure::class.java) {
                runBlocking { fixture(200 to offered, 200 to grant, result).pairing().start("Phone") {} }
            }
            assertFalse(error.explanation.contains("private"))
            assertFalse(error.explanation.contains(secret))
            assertEquals(3, calls.size)
        }
    }

    @Test fun cancelAndTimeoutPreventLatePolls() {
        val cancelled = fixture(200 to offered, 200 to grant) { throw CancellationException() }
        assertThrows(CancellationException::class.java) { runBlocking { cancelled.pairing().start("TV") {} } }
        assertEquals(2, calls.size)
        val timeout = fixture(200 to offered, 200 to grant) { elapsed += 301_000 }
        assertThrows(LinkFailure::class.java) { runBlocking { timeout.pairing().start("TV") {} } }
        assertEquals(2, calls.size)
    }
}
