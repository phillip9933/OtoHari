package app.otohari.core

import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class BrowserLoginTest {
    private val base = "https://example.test:4443/sub/dn"
    private val callback = "app.droppedneedle.mobile://connect"
    private val code = "B".repeat(43)
    private val token = """{"credential_kind":"device_session","token_type":"Bearer","access_token":"test"}"""
    private val calls = mutableListOf<Request>()
    private var now = 1L
    private fun client(providers: String = "{}", grant: String = token, id: String = "otohari",
                       me: String = """{"id":"u","display_name":"Name"}"""): DroppedNeedle {
        calls.clear()
        now = 1
        return DroppedNeedle(base, id, { request, _ ->
            val data = listOf(providers, grant, me)[calls.size]
            calls += request
            Reply(200, data.toByteArray(), "application/json; charset=UTF-8")
        }, { now }, {})
    }

    @Test fun phoneChoicesUseOneLookupAndOnlyOfferedPasswords() = runBlocking {
        val server = client("""{"device_authorization":true,"local":false,"jellyfin":true,"plex":true,"oidc":true}""")
        val options = server.pairing(true)
        assertEquals(listOf("Code", "Password", "Plex"), options.phoneMethods.map { it.name })
        assertTrue(options.codeSupportsSso)
        assertEquals(listOf("Jellyfin"), options.passwords!!.choices.map { it.label })
        assertTrue(options.explicitPlex().usesPlex)
        assertFalse(options.offersBrowser)
        assertEquals(1, calls.size)
        assertEquals("$base/api/v3/auth/providers?client_id=otohari", calls.single().url.toString())
        val local = client("""{"device_authorization":false,"local":true,"oidc":false}""").pairing(true)
        assertEquals(listOf("Password"), local.phoneMethods.map { it.name })
        assertThrows(LinkFailure::class.java) { local.explicitPlex() }
        val browser = client("""{"device_authorization":false,"oidc":true,"local":false}""").pairing(true)
        assertEquals(listOf("Browser"), browser.phoneMethods.map { it.name })
        assertFalse(browser.codeSupportsSso)
        assertNull(browser.passwords)
        assertEquals(listOf("Browser"), client().pairing(true).phoneMethods.map { it.name })
    }

    @Test fun legacyPhoneChecksPkceProxyAndAccount() = runBlocking {
        val choice = client("""{"plex":true}""").withProxy("fixture-id", "fixture-secret").pairing(true)
        assertTrue(choice.usesPlex && choice.offersBrowser)
        var challenge = ""
        var state = ""
        choice.browser("A & B") { address ->
            val url = address.toHttpUrl()
            assertEquals("$base/connect", url.newBuilder().query(null).build().toString())
            assertEquals(callback, url.queryParameter("redirect_uri"))
            assertEquals("code", url.queryParameter("response_type"))
            assertEquals("A & B", url.queryParameter("name"))
            assertEquals("otohari", url.queryParameter("client_id"))
            assertEquals("S256", url.queryParameter("code_challenge_method"))
            assertFalse(address.contains("fixture"))
            challenge = url.queryParameter("code_challenge")!!
            state = url.queryParameter("state")!!
            "$callback?code=$code&state=$state"
        }
        assertEquals("$base/api/v3/auth/app-connect/token", calls[1].url.toString())
        val body = calls[1].body as FormBody
        val fields = (0 until body.size).associate { body.name(it) to body.value(it) }
        assertEquals("authorization_code", fields["grant_type"])
        assertEquals(callback, fields["redirect_uri"])
        assertEquals(code, fields["code"])
        val verifier = fields.getValue("code_verifier")
        assertNotEquals(state, verifier)
        assertEquals(43, verifier.length)
        assertEquals(challenge, Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
            .encode(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray())))
        assertEquals("$base/api/v3/me", calls[2].url.toString())
        assertEquals("Bearer test", calls[2].header("Authorization"))
        assertTrue(calls.all { it.header("CF-Access-Client-Secret") == "fixture-secret" })
    }

    @Test fun previouslyApprovedCodeCannotFinishAnotherAttempt() = runBlocking {
        val method = client().pairing(true)
        var previous: String? = null
        val challenges = mutableSetOf<String>()
        repeat(2) {
            try {
                method.browser("Phone") { address ->
                    val url = address.toHttpUrl()
                    challenges += url.queryParameter("code_challenge")!!
                    val old = previous
                    previous = "$callback?code=$code&state=" + url.queryParameter("state")
                    old
                }
                fail()
            } catch (_: LinkFailure) {}
        }
        assertEquals(2, challenges.size)
        assertEquals(1, calls.size)
    }

    @Test fun rejectedBeforeExchange() = runBlocking {
        for (failure in listOf("state", "fragment", "code", "extra", "host", "error", "expired", "cancel")) {
            val method = client().pairing(true)
            try {
                method.browser("phone") { address ->
                    val state = address.toHttpUrl().queryParameter("state")
                    val valid = "$callback?state=$state&code=$code"
                    when (failure) {
                        "state" -> valid.replace(state!!, "other")
                        "fragment" -> "$valid#x"
                        "code" -> valid.dropLast(1)
                        "extra" -> "$valid&state=$state"
                        "host" -> valid.replace("connect?", "connect.example?")
                        "error" -> "$callback?error=access_denied&state=$state"
                        "expired" -> { now += 600001; valid }
                        else -> null
                    }
                }
                fail(failure)
            } catch (_: LinkFailure) {}
            assertEquals(1, calls.size)
        }
    }

    @Test fun deviceFirstAndNoBrowserOnTvOrMalformedResponse() = runBlocking {
        val method = client("""{"device_authorization":true,"plex":true}""").pairing(true)
        assertFalse(method.offersBrowser)
        try { method.browser("Phone") { error("unexpected downgrade") }; fail() } catch (_: LinkFailure) {}
        for (dn in listOf(client(id = "otohari-tv"), client("""{"device_authorization":null}"""))) {
            try { dn.pairing(true); fail() } catch (_: LinkFailure) {}
            calls.clear()
        }
    }

    @Test fun invalidTokenAndUnverifiedAccountDoNotSignIn() = runBlocking {
        for (bad in listOf("kind", "account")) {
            val dn = if (bad == "kind") client(grant = token.replace("device_session", "app_password")) else client(me = "{}")
            val choice = dn.pairing(true)
            val attempt = runCatching { choice.browser("Phone") { address ->
                "$callback?code=$code&state=" + address.toHttpUrl().queryParameter("state")
            } }
            assertTrue(attempt.isFailure)
            assertEquals(if (bad == "kind") 2 else 3, calls.size)
        }
    }
}
