package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PasswordOptionsTest {
    private val calls = mutableListOf<Request>()
    private fun client(vararg replies: Pair<Int, String>) =
        DroppedNeedle("https://dn.example/proxy/music/", "otohari", { request, _ ->
            val (code, text) = replies[calls.size]
            calls.add(request)
            Reply(code, text.toByteArray())
        }, { 0 }, { fail() })

    @Test fun choicesOnlyFromThisServerAndSecretStaysInTheBody() = runBlocking {
        for (method in DroppedNeedle.PasswordMethod.entries) {
            calls.clear()
            val options = client(200 to """{"local":true,"jellyfin":true}""", 200 to """{"token":"fixture"}""",
                200 to """{"items":[]}""", 204 to "").passwordOptions()
            assertEquals("https://dn.example/proxy/music", options.address)
            assertEquals("otohari", calls.single().url.queryParameter("client_id"))
            val session = options.signIn(method, "user+環", "  sample & test  ", "Phone")
            val request = calls.last()
            assertEquals("POST", request.method)
            assertEquals("/proxy/music/api/v3/auth/" +
                (if (method == DroppedNeedle.PasswordMethod.Local) "login" else "jellyfin/login"), request.url.encodedPath)
            assertNull(request.url.query)
            assertNull(request.header("Authorization"))
            val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            assertEquals("bearer", body.getString("transport"))
            assertEquals("user+環", body.getString("username"))
            assertEquals("  sample & test  ", body.getString("password"))
            session.saveToVault { bytes ->
                val saved = bytes.decodeToString()
                assertFalse(saved.contains("sample"))
                assertFalse(saved.contains("user+"))
                assertEquals("fixture", JSONObject(saved).getString("token"))
            }
            session.tracks(false)
            session.revoke()
            assertEquals("Bearer fixture", calls[2].header("Authorization"))
            assertEquals("/proxy/music/api/v3/auth/logout", calls.last().url.encodedPath)
            assertEquals(4, calls.size)
        }
    }

    @Test fun disabledMethodsAndNonBooleanFlagsDoNotSendCredentials() {
        assertThrows(LinkFailure::class.java) { runBlocking {
            client(200 to """{"local":"true","jellyfin":false}""").passwordOptions()
        } }
        calls.clear()
        val options = runBlocking { client(200 to """{"local":false,"jellyfin":true}""").passwordOptions() }
        assertEquals(listOf(DroppedNeedle.PasswordMethod.Jellyfin), options.choices)
        assertThrows(LinkFailure::class.java) { runBlocking {
            options.signIn(DroppedNeedle.PasswordMethod.Local, "user", "test", "Phone")
        } }
        assertEquals(1, calls.size)
    }

    @Test fun noRedirectRetryDowngradeOrUntrustedErrorText() {
        for (status in listOf(200, 302, 401, 403, 429, 500)) {
            calls.clear()
            val error = assertThrows(LinkFailure::class.java) { runBlocking {
                client(200 to """{"local":true}""", status to """{"token":"invalid token","message":"private"}""")
                    .passwordOptions().signIn(DroppedNeedle.PasswordMethod.Local, "user", "test", "Phone")
            } }
            assertFalse(error.explanation.contains("private"))
            assertEquals(2, calls.size)
        }
    }
}
