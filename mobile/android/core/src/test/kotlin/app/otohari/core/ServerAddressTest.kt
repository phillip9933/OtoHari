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

    @Test fun optInAllowsLocalNamesAndPrivateIPv4AndNeverProxySecrets() {
        val local = DroppedNeedle.localPhone(address)
        assertEquals(address, local.serverAddress)
        assertTrue(runCatching { local.withProxy("fixture", "fixture") }.isFailure)
        val tvLocal = DroppedNeedle.localDevice(address, "otohari-tv")
        assertEquals(address, tvLocal.serverAddress)
        assertTrue(runCatching { DroppedNeedle.localDevice(address, "other") }.isFailure)
        for (host in listOf("10.0.0.2", "172.16.30.36", "172.31.255.254", "192.168.1.2")) {
            val input = "http://$host:8688"
            assertTrue(input, runCatching { DroppedNeedle(input, "otohari") }.isFailure)
            assertTrue(input, runCatching { DroppedNeedle(input, "otohari-tv") }.isFailure)
            assertNull(ServerQr.address(input))
            assertEquals("$input/", DroppedNeedle.localPhone(input).serverAddress)
            assertEquals("$input/", DroppedNeedle.localDevice(input, "otohari-tv").serverAddress)
        }
        for (bad in listOf("example.com", "music.local.evil", "a.b.local", "user@music.local", "music.local:0",
            "music.local:65536", "music.local:80@other.local", "music.local?token=bad", "music.local#x",
            "music.local/%2e%2e", "music.local/../api", "127.0.0.1", "192.169.1.2", "169.254.169.254",
            "172.15.255.255", "172.32.0.0", "100.64.0.1", "0.0.0.0", "127.1", "192.168.1.256",
            "012.0.0.1", "10.01.1.1", "10.1", "10..0.1", "10.0.0.1.", "10.0.0.1@public.example",
            "10.0.0.1.example", "10.0.0.1:0", "10.0.0.%31", "[::1]", "168430081")) {
            assertTrue(bad, runCatching { DroppedNeedle.localPhone("http://$bad") }.isFailure)
        }
    }

    @Test fun localHttpExplainsUnsupportedHostsSeparatelyFromAddressErrors() {
        for (host in listOf("10.0.0.18", "172.16.0.18", "172.31.255.18", "192.168.0.18", "music.local")) {
            val input = "http://$host:8688"
            assertNull(input, ServerAddress.localHttpIssue(input))
            assertEquals("$input/", DroppedNeedle.localPhone(input).serverAddress)
        }
        for (host in listOf("100.86.1.18", "172.32.1.18", "music.example", "nas", "nas.home.local")) {
            val input = "http://$host:8688"
            assertEquals(input, ServerAddress.HttpIssue.UnsupportedHost, ServerAddress.localHttpIssue(input))
            assertFalse(ServerAddress.localHttp(input))
        }
        for (address in listOf("192.168.1.018:8688", "10.0.0.8:0", "music.local:65536",
            "music.local/dn?x=1", "user@music.local", "10.0.0.1:abc", "music.local/../admin")) {
            val input = "http://$address"
            assertEquals(input, ServerAddress.HttpIssue.InvalidAddress, ServerAddress.localHttpIssue(input))
            assertFalse(ServerAddress.localHttp(input))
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

    @Test fun tvLocalHttpUsesPasswordOnlyAndRestoresExactAddress() = runBlocking {
        val lan = "http://192.168.1.20:8688"
        val client = DroppedNeedle.localDevice(lan, "otohari-tv") { request, _ ->
            assertFalse(request.url.isHttps)
            assertEquals("192.168.1.20", request.url.host)
            val json = when (request.url.encodedPath) {
                "/api/v3/auth/providers" -> """{"device_authorization":true,"local":true,"oidc":true,"plex":true}"""
                "/api/v3/auth/login" -> """{"token":"fixture"}"""
                else -> error("Unexpected sign-in")
            }
            Reply(200, json.toByteArray())
        }
        val choice = client.pairing(allowBrowser = false)
        assertNotNull(choice.passwords)
        assertTrue(runCatching { choice.start("TV") {} }.isFailure)
        val account = choice.passwords!!.signIn(DroppedNeedle.PasswordMethod.Local, "fixture", "fixture", "TV")
        account.saveToVault { bytes ->
            assertEquals(lan, DroppedNeedle.restore(bytes, "otohari-tv").connectedAddress)
            val swapped = JSONObject(bytes.decodeToString()).put("server", "http://192.168.1.21:8688/")
            assertTrue(runCatching { DroppedNeedle.restore(swapped.toString().toByteArray(), "otohari-tv") }.isFailure)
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
