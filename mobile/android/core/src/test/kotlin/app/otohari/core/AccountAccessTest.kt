package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class AccountAccessTest {
    private val root = "https://example.test/sub/dn"
    private val here = """{"id":"phone","kind":"companion","label":"Pixel","current":true,"created_at":40,"last_seen_at":120,"expires_at":5000000000}"""
    private val other = """{"id":"tv-01","kind":"standard","label":"TV","current":false,"created_at":50,"last_seen_at":110,"expires_at":4000000000}"""
    private fun rows(vararg devices: String) = 200 to ("{\"sessions\":[" + devices.joinToString() + "]}")
    private val devices = rows(here, other)
    private val calls = mutableListOf<Request>()
    private fun client(vararg replies: Pair<Int, String>): DroppedNeedle {
        calls.clear()
        return DroppedNeedle(root, "app", { call, _ ->
            val response = replies.getOrNull(calls.size) ?: throw AssertionError("Unexpected request")
            calls += call
            Reply(response.first, response.second.toByteArray())
        }, { 0L }, {})
    }

    @Test fun statisticsKeepPersonalCountsSeparateAndHandleLargeFiles() = runBlocking {
        val json = """{"total_artists":123,"total_albums":385,"total_tracks":4982,"total_size_bytes":10737418240,"favorite_artists":9,"favorite_albums":81,"favorite_tracks":160,"format_breakdown":{"FLAC":3215,"MP3":1767}}"""
        val account = client(200 to json, 200 to json.replace("3215", "-1"), 403 to json).Session("token", "phone")
        val stats = account.libraryStatistics()
        assertEquals(10737418240L, stats.bytes)
        assertEquals(4982L, stats.tracks)
        assertEquals(160L, stats.favoriteTracks)
        assertEquals(3215L, stats.formats["FLAC"])
        assertNull(stats.lossless)
        assertNull(stats.plays)
        assertTrue(runCatching { account.libraryStatistics() }.isFailure)
        assertTrue(runCatching { account.libraryStatistics() }.isFailure)
        assertEquals(3, calls.size)
        assertTrue(calls.all { it.method == "GET" && it.url.toString() == "$root/api/v3/library/stats" })
    }

    @Test fun verifiesManualTokenAgainstOnlyTheSelectedServer() = runBlocking {
        val dn = client(200 to """{"id":"me","display_name":"Ada"}""")
        for (bad in listOf("", "a b", "abc\nxyz", "x".repeat(8193))) {
            assertTrue(runCatching { dn.signInWithToken(bad, "phone") }.isFailure)
        }
        val session = dn.signInWithToken(" test-token\n", "phone")
        assertEquals("$root/api/v3/me", calls.single().url.toString())
        assertEquals("Bearer test-token", calls.single().header("Authorization"))
        assertEquals("$root/profile#connected-services", session.servicesPage)
        for (bad in listOf(200 to """{"id":"me"}""", 401 to "", 302 to "")) {
            assertTrue(runCatching { client(bad).signInWithToken("token", "phone") }.isFailure)
        }
    }

    @Test fun confirmsOnlyOtherSessionAndChecksServerAfterDelete() = runBlocking {
        val session = client(devices, rows(here, other.replace("110", "112")), 204 to "", rows(here)).Session("token", "phone")
        val list = session.loginDevices()!!
        assertFalse(list.first().canRevoke)
        assertTrue(list.last().canRevoke)
        assertEquals(5000000000L, list.first().expiresAt)
        assertTrue(session.revokeDevice(list.last()).single().current)
        assertEquals(listOf("GET","GET","DELETE","GET"), calls.map { it.method })
        assertEquals("$root/api/v3/auth/sessions/tv-01", calls[2].url.toString())
        assertTrue(calls.all { it.header("Authorization") == "Bearer token" })
    }

    @Test fun rejectsCrossSessionCurrentUnknownAndStaleSelections() = runBlocking {
        val dn = client(rows(here, other, other.replace("tv-01","x").replace("standard","unknown")),
            rows(here, other.replace("TV","Changed")))
        val session = dn.Session("token", "phone")
        val list = session.loginDevices()!!
        assertTrue(runCatching { session.revokeDevice(list.first()) }.isFailure)
        assertTrue(runCatching { session.revokeDevice(list.last()) }.isFailure)
        assertTrue(runCatching { dn.Session("next","phone").revokeDevice(list[1]) }.isFailure)
        assertEquals(1, calls.size)
        assertTrue(runCatching { session.revokeDevice(list[1]) }.isFailure)
        assertEquals(listOf("GET", "GET"), calls.map { it.method })
    }

    @Test fun failsClosedOnMalformedListsOrUnverifiedSignOut() = runBlocking {
        for (bad in listOf(rows(other), rows(here,here.replace("phone","y")), rows(here,other,other),
            rows(here,other.replace("tv-01","../x")), rows(here,other.replace("false","\"false\"")))) {
            assertTrue(runCatching { client(bad).Session("token","phone").loginDevices() }.isFailure)
        }
        for (status in listOf(204, 403, 404, 500)) {
            val session = client(devices, devices, status to "", devices).Session("token","phone")
            val target = session.loginDevices()!!.last()
            assertTrue(runCatching { session.revokeDevice(target) }.isFailure)
            assertEquals(1, calls.count { it.method == "DELETE" })
        }
    }

    @Test fun servicesAreIndependentAndOfflineStopsDispatch() = runBlocking {
        val session = client(404 to "", 200 to """{"connections":[{"service":"plex","enabled":false,"username":"A"}]}""",
            501 to "").Session("token", "phone")
        assertNull(session.loginDevices())
        val link = session.linkedServices()!!.single()
        assertEquals("A", link.username)
        assertFalse(link.enabled)
        assertEquals("$root/api/v3/me/connections", calls.last().url.toString())
        assertNull(session.linkedServices())
        session.offlineOnly = true
        assertTrue(runCatching { session.loginDevices() }.isFailure)
        assertEquals(3, calls.size)
    }
}
