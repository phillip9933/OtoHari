package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

class ServerAdministrationTest {
    private val root = "https://example.test/sub/dn"
    private val calls = mutableListOf<Request>()
    private fun client(vararg replies: Pair<Int, String>): DroppedNeedle {
        calls.clear()
        return DroppedNeedle(root, "app", { call, _ ->
            val response = replies.getOrNull(calls.size) ?: throw AssertionError("Unexpected request")
            calls += call
            Reply(response.first, response.second.toByteArray())
        }, { 0L }, {})
    }

    private val administrator = """{"role":"admin","id":"owner"}"""
    private val listener = """{"role":"user","id":"listener"}"""
    private val stats = """{"total_artists":1,"total_albums":2,"total_tracks":5,"total_size_bytes":1500,"favorite_artists":0,"favorite_albums":0,"favorite_tracks":0,"format_breakdown":{}}"""
    private val settings = """{"enabled":true,"policy_revision":"a/b+1=","roots":["private"]}"""
    private val current = """{"active":null,"queued":{"kind":"incremental","state":"queued","queued_at":1745000000}}"""
    private val history = """{"items":[{"kind":"incremental","state":"completed","queued_at":1744000000}]}"""
    private val work = """{"queues":[{"kind":"audio","queued":7,"running":1,"failed":2}],"jobs":[{"name":"cache","state":"healthy","last_heartbeat_at":1744000000000,"last_error":"TIMEOUT"}]}"""
    private val providers = """{"calls":[{"source":"catalog","priority":"image_fetch","outcome":"success","calls":5000000000,"calls_last_minute":7}],"limiters":[{"source":"catalog","remaining":2,"burst":4,"per_second":0.5}]}"""

    private fun session(vararg responses: String) = client(*responses.map { 200 to it }.toTypedArray()).Session("token","phone")
    private fun review(policy: String = settings) = arrayOf(administrator, policy, stats, current, history)
    private suspend fun reject(action: suspend () -> Any?) { assertTrue(runCatching { action() }.isFailure) }

    @Test fun checksRoleBeforeAdminReadsAndHonorsOffline() = runBlocking {
        val account = session(listener, "{}", listener)
        assertFalse(account.isServerAdmin())
        reject { account.serverDiagnostics() }
        reject { account.libraryScans() }
        account.offlineOnly = true
        reject { account.serverDiagnostics() }
        assertEquals(List(3) { "$root/api/v3/me" }, calls.map { it.url.toString() })
    }

    @Test fun diagnosticsKeepRateLimitsAndHeartbeatUnits() = runBlocking {
        val state = session(administrator, work, providers).serverDiagnostics()
        assertEquals(7L, state.queues.single().queued)
        assertEquals(1744000000000L, state.jobs.single().heartbeatMs)
        assertEquals("TIMEOUT", state.jobs.single().error)
        assertEquals(5000000000L, state.calls.single().calls)
        assertEquals(.5, state.limiters.single().perSecond, .0001)
        assertEquals(listOf("me","admin/queue-stats","admin/provider-stats").map { "$root/api/v3/$it" }, calls.map { it.url.toString() })
        reject { session(administrator, work, providers.replace("0.5","-1")).serverDiagnostics() }
    }

    @Test fun scanUsesReviewedRevisionAndProxyPathOnce() = runBlocking {
        for (expected in ScanResult.entries) {
            val responses = review().map { 200 to it } + (200 to administrator) +
                if (expected == ScanResult.Changed) (409 to "{}") else (202 to """{"disposition":"${expected.name.lowercase()}"}""")
            val account = client(*responses.toTypedArray()).Session("token", "phone")
            val before = account.libraryScans()
            assertTrue(before.busy && before.canScan)
            assertEquals(5L, before.stats.tracks)
            assertEquals("completed", before.recent.single().state)
            assertEquals(1745000000L, before.queued?.queuedSeconds)
            assertEquals("5", calls.last().url.queryParameter("limit"))
            assertTrue(calls.all { it.method == "GET" })
            assertEquals(expected, account.startLibraryScan(before))
            assertEquals(7, calls.size)
            val post = calls.single { it.method == "POST" }
            assertEquals("$root/api/v3/library/scan/runs", post.url.toString())
            val bytes = okio.Buffer()
            post.body!!.writeTo(bytes)
            val body = org.json.JSONObject(bytes.readUtf8())
            assertEquals(3, body.length())
            assertEquals("incremental", body.get("kind"))
            assertEquals(0, body.getJSONArray("scope_ids").length())
            assertEquals("a/b+1=", body.get("expected_policy_revision"))
        }
    }

    @Test fun noWriteWithRevokedRoleChangedAccountOrMissingPolicy() = runBlocking {
        for (changed in listOf(listener, administrator.replace("owner", "other"))) {
            val account = session(*review(), changed)
            val snapshot = account.libraryScans()
            reject { account.startLibraryScan(snapshot) }
            assertTrue(calls.all { it.method == "GET" })
        }
        for (policy in listOf("""{"enabled":true}""", settings.replace("true", "false"))) {
            val account = session(*review(policy))
            val snapshot = account.libraryScans()
            assertFalse(snapshot.canScan)
            reject { account.startLibraryScan(snapshot) }
            assertEquals(5, calls.size)
        }
        val snapshot = session(*review()).libraryScans()
        val other = session(administrator)
        reject { other.startLibraryScan(snapshot) }
        assertTrue(calls.isEmpty())
    }
}
