package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import org.junit.Assert.*
import org.junit.Test

class RequestAlertsTest {
    private fun id(n: Int) = "11111111-1111-4111-8111-" + n.toString().padStart(12, '0')
    private fun row(n: Int, status: String, asked: Long = n.toLong(), user: String = "me", kind: String = "album") =
        """{"musicbrainz_id":"${id(n)}","request_kind":"$kind","album_title":"Album $n","track_title":"Song $n",
            "user_id":"$user","requested_at":$asked,"status":"$status"}"""

    private var viewerID = "me"
    private var role = "user"
    private var onHistory: (() -> Unit)? = null
    private var active = listOf<String>()
    private var pages = listOf(listOf<String>())
    private var approvals = listOf<String>()
    private var cards = """{"cards":[],"library_adds":[]}"""
    private var broken: String? = null
    private val calls = mutableListOf<HttpUrl>()
    private val session = DroppedNeedle("https://example.org/dn", "otohari", { request, _ ->
        calls += request.url
        val path = request.url.encodedPath.removePrefix("/dn/api/v3/")
        val body = when (path) {
            "me" -> """{"id":"$viewerID","role":"$role"}"""
            "version" -> """{"version":"3.5.0"}"""
            "requests/active" -> """{"items":$active}"""
            "requests/history" -> request.url.queryParameter("page")!!.toInt().let {
                onHistory?.invoke()
                """{"page":$it,"total_pages":${pages.size},"items":${pages[it - 1]}}"""
            }
            "requests/approvals" -> """{"items":$approvals}"""
            "requests/approvals/batches" -> cards
            else -> error(path)
        }
        if (path == broken) Reply(503, byteArrayOf()) else Reply(200, body.toByteArray())
    }, { 0 }, {}).Session("test", "Phone")

    private fun check(before: RequestWatch?) = runBlocking { session.requestNews(before) }

    @Test fun retryAfterFailedBetweenPolls() {
        val (baseline) = check(null)
        pages = listOf(listOf(row(5, "failed")))
        val (watch, quiet) = check(baseline)
        assertTrue(quiet.empty)
        pages = listOf(listOf(row(5, "imported")))
        assertEquals(listOf("Album 5"),check(watch).second.arrived)
    }
    @Test fun sameSecondCompletion() {
        pages = listOf(listOf(row(1, "imported", 100)))
        val (baseline) = check(null)
        pages = listOf(listOf(row(1,"imported",100),row(2,"imported",100)))
        assertEquals(listOf("Album 2"),check(baseline).second.arrived)
    }
    @Test fun burstAcrossPages() {
        val (baseline) = check(null)
        pages = listOf((101 downTo 2).map { row(it,"imported") },listOf(row(1,"imported")))
        assertEquals(101,check(baseline).second.arrived.size)
    }
    @Test fun oldRequestNotLostAtPageLimit() {
        active = listOf(row(1,"queued"))
        val (baseline) = check(null)
        active = emptyList()
        pages = (401 downTo 1).map { row(it, "imported") }.chunked(100)
        val (watch,first) = check(baseline)
        val (_,second) = check(watch)
        assertTrue("lost album 1", "Album 1" in first.arrived + second.arrived)
    }
    @Test fun coRequestedSongVisibleToMember() {
        val (baseline) = check(null)
        pages = listOf(listOf(row(2,"imported",user="owner")))
        assertEquals(listOf("Album 2"),check(baseline).second.arrived)
    }
    @Test fun adminStillSeesOwnNewsIfBatchEndpointUnavailable() {
        role = "admin"
        val (baseline) = check(null)
        pages = listOf(listOf(row(2,"imported")))
        broken = "requests/approvals/batches"
        assertEquals(listOf("Album 2"),check(baseline).second.arrived)
    }
    @Test fun silentBaselineThenContinuityAcrossProcessRestart() {
        active = listOf(row(1, "queued"))
        pages = listOf(listOf(row(3, "imported"), row(2, "failed")))
        val (watch, news) = check(null)
        assertTrue(news.empty)
        assertFalse(watch.encode().contains("Album"))
        active = emptyList()
        pages = listOf(listOf(row(5, "rejected"), row(4, "incomplete", kind = "track"),
            row(3, "fulfilled"), row(2, "imported"), row(1, "imported")))
        val (updated, alerts) = check(requireNotNull(RequestWatch.read(watch.encode())))
        assertEquals(RequestNews(listOf("Album 2", "Album 1"), listOf("Song 4"), listOf("Album 5")), alerts)
        assertTrue(check(requireNotNull(RequestWatch.read(updated.encode()))).second.empty)
        assertNull(RequestWatch.read("""{"version":1}"""))
        assertNull(RequestWatch.read("broken"))
    }

    @Test fun adminChecksEachLaneOnceAndNeverRelaysOtherListenersHistory() {
        role = "admin"
        active = listOf(row(2, "queued", user = "other"))
        approvals = listOf(row(1, "awaiting_approval", user = "other"))
        val (first, quiet) = check(null)
        assertTrue(quiet.empty)
        active = emptyList()
        pages = listOf(listOf(row(2, "imported", user = "other")))
        approvals += row(3, "awaiting_approval", user = "other")
        calls.clear()
        val (watch, alerts) = check(first)
        assertEquals(RequestNews(approvals = 1), alerts)
        assertEquals(6, calls.size)
        assertEquals("/dn/api/v3/me", calls.first().encodedPath)
        assertEquals("/dn/api/v3/me", calls.last().encodedPath)
        assertEquals("mine", calls.single { "history" in it.encodedPath }.queryParameter("requester"))
        assertEquals("true", calls.single { "active" in it.encodedPath }.queryParameter("mine_only"))
        assertTrue(check(watch).second.empty)
        role = "user"
        calls.clear()
        val (demoted) = check(watch)
        assertNull(demoted.approvals)
        assertEquals(4, calls.size)
        assertTrue(calls.none { "approvals" in it.encodedPath })
    }

    @Test fun promotionDuringHistoryReadDoesNotTreatAnotherAccountAsACoRequest() {
        val (first) = check(null)
        pages = listOf(listOf(row(3, "imported", user = "other"), row(2, "imported")))
        approvals = listOf(row(4, "awaiting_approval", user = "other"))
        onHistory = { role = "admin" }
        assertThrows(java.io.IOException::class.java) { check(first) }
        onHistory = null
        val (admin, alerts) = check(first)
        assertEquals(RequestNews(arrived = listOf("Album 2")), alerts)
        assertTrue(check(admin).second.empty)
    }

    @Test fun changedIdentityCannotSeedABaselineOrFinishAPoll() {
        onHistory = { viewerID = "another" }
        assertThrows(java.io.IOException::class.java) { check(null) }
        viewerID = "me"
        onHistory = null
        val (first) = check(null)
        pages = listOf(listOf(row(2, "imported")))
        onHistory = { viewerID = "another" }
        assertThrows(java.io.IOException::class.java) { check(first) }
    }

    @Test fun finalReadFailureOrOfflineSwitchCannotConsumeNewArrivals() {
        val (first) = check(null)
        pages = listOf(listOf(row(2, "imported")))
        onHistory = { broken = "me" }
        assertThrows(java.io.IOException::class.java) { check(first) }
        broken = null
        onHistory = { session.offlineOnly = true }
        assertThrows(java.io.IOException::class.java) { check(first) }
        assertTrue(calls.last().encodedPath.endsWith("/requests/history"))
        session.offlineOnly = false
        onHistory = null
        assertEquals(listOf("Album 2"), check(first).second.arrived)
    }

    @Test fun approvalsSurvivePersonalFailureAndDoNotReplayAfterRestoration() {
        role = "admin"
        val (first) = check(null)
        broken = "requests/history"
        pages = listOf(listOf(row(1, "imported")))
        approvals = listOf(row(2, "awaiting_approval", user = "other"))
        val (partial, alerts) = check(first)
        assertEquals(RequestNews(approvals = 1), alerts)
        broken = null
        assertEquals(RequestNews(arrived = listOf("Album 1")), check(partial).second)
    }

    @Test fun duplicateRowsAtPageBoundariesAndNewRowsDuringCatchUp() {
        val (first) = check(null)
        pages = (701 downTo 1).map { row(it, "imported") }.chunked(100)
        calls.clear()
        val (part, firstBatch) = check(first)
        assertEquals(4, calls.count { it.queryParameter("page") != null })
        assertEquals(400, firstBatch.arrived.size)
        pages = (703 downTo 1).map { row(it, "imported") }.chunked(100)
        var previous = requireNotNull(RequestWatch.read(part.encode()))
        val seen = firstBatch.arrived.toMutableList()
        repeat(4) {
            calls.clear()
            val (next, news) = check(previous)
            assertTrue(calls.count { it.queryParameter("page") != null } <= 4)
            seen += news.arrived
            previous = requireNotNull(RequestWatch.read(next.encode()))
        }
        assertEquals(703, seen.size)
        assertEquals(703, seen.distinct().size)
        assertTrue(check(previous).second.empty)
    }

    @Test fun initialReadFailureCannotTurnIntoAnEmptyBaselineOrCrossAccounts() {
        broken = "requests/history"
        assertThrows(java.io.IOException::class.java) { check(null) }
        broken = null
        val (base) = check(null)
        calls.clear()
        assertThrows(java.io.IOException::class.java) { check(base.copy(owner = "other")) }
        session.offlineOnly = true
        assertThrows(java.io.IOException::class.java) { check(base) }
        assertTrue(calls.isEmpty())
        session.offlineOnly = false
        assertThrows(java.io.IOException::class.java) { check(base.copy(viewer = "other")) }
        assertEquals(1, calls.size)
    }
}
