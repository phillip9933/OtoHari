package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ServerAddressTest {
    private val address = "http://music.local:8080/dn"

    @Test fun entryDefaultsToHttpsAndNeverOptsInOnPaste() {
        val secure = "https://music.local:8080/dn"
        assertEquals("https://", ServerAddress.DEFAULT)
        assertEquals(secure, ServerAddress.resolved("music.local:8080/dn"))
        assertEquals(secure, ServerAddress.edited(ServerAddress.DEFAULT + secure))
        assertEquals(address, ServerAddress.edited(ServerAddress.DEFAULT + address))
        assertEquals(address, ServerAddress.switching(secure, true))
        assertEquals(secure, ServerAddress.switching(address, false))
        assertTrue(runCatching { DroppedNeedle(address, "otohari") }.isFailure)
        assertNull(ServerQr.address(address))
    }

    @Test fun optInAllowsOnlyBonjourAndNeverProxySecrets() {
        val local = DroppedNeedle.localPhone(address)
        assertEquals(address, local.serverAddress)
        assertTrue(runCatching { local.withProxy("fixture", "fixture") }.isFailure)
        for (bad in listOf("example.com", "music.local.evil", "a.b.local", "user@music.local", "music.local:0",
            "music.local:65536", "music.local:80@other.local", "music.local?token=bad", "music.local#x",
            "music.local/%2e%2e", "music.local/../api", "127.0.0.1", "192.168.1.2", "169.254.169.254")) {
            assertTrue(bad, runCatching { DroppedNeedle.localPhone("http://$bad") }.isFailure)
        }
    }

    @Test fun localNamesMustResolveToPrivateNetworks() {
        for (ip in listOf("10.0.0.42", "192.168.0.12", "172.22.5.5", "fd12::2"))
            assertTrue(ip, ServerAddress.privateAddress(java.net.InetAddress.getByName(ip)))
        for (ip in listOf("203.0.113.80", "169.254.169.254", "127.0.0.1", "::1", "2001:db8::1"))
            assertFalse(ip, ServerAddress.privateAddress(java.net.InetAddress.getByName(ip)))
    }

    @Test fun passwordOnlyAndConsentFollowsExactVaultAddress() = runBlocking {
        val client = DroppedNeedle.localPhone(address) { request, _ ->
            assertFalse(request.url.isHttps)
            assertEquals("music.local", request.url.host)
            val json = when (request.url.encodedPath) {
                "/dn/api/v3/auth/providers" -> """{"device_authorization":true,"local":true,"oidc":true,"plex":true}"""
                "/dn/api/v3/auth/login" -> """{"token":"fixture"}"""
                else -> error("Unexpected sign-in")
            }
            Reply(200, json.toByteArray())
        }
        val choice = client.pairing(allowBrowser = true)
        assertEquals(listOf(DroppedNeedle.PhoneMethod.Password), choice.phoneMethods)
        assertTrue(runCatching { choice.start("phone") {} }.isFailure)
        val account = choice.passwords!!.signIn(DroppedNeedle.PasswordMethod.Local, "fixture", "fixture", "phone")
        assertNull(account.deviceApprovalPage())
        account.saveToVault { bytes ->
            assertEquals(address, DroppedNeedle.restore(bytes, "otohari").connectedAddress)
            val swapped = JSONObject(bytes.decodeToString()).put("server", "http://other.local/dn")
            assertTrue(runCatching { DroppedNeedle.restore(swapped.toString().toByteArray(), "otohari") }.isFailure)
        }
    }

    @Test fun providerRedirectCannotDowngradeOrRetry() = runBlocking {
        var calls = 0
        val client = DroppedNeedle("https://music.local", "otohari", { request, _ ->
            assertTrue(request.url.isHttps)
            calls++
            Reply(302, address.toByteArray())
        }, { 0L }, {})
        assertTrue(runCatching { client.pairing(true) }.isFailure)
        assertEquals(1, calls)
    }
}
