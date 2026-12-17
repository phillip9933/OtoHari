package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AccountQueueTest {
    private val calls = mutableListOf<Request>()
    private val empty = """{"tracks":[],"current_index":null,"position_ms":0,"changed_at":0,"changed_by":""}"""
    private val receipt = """{"changed_at":24}"""
    private fun row(key: String) = """{"id":"KEY","title":"Song","album_id":"x","album_title":"Album","artist_name":"Band","duration_seconds":136.9,"track_number":2,"disc_number":1,"format":"flac"}""".replace("KEY", key)
    private val full = JSONObject(empty).put("tracks", org.json.JSONArray(listOf("a","b","a").map { JSONObject(row(it)) }))
        .put("current_index", 2).put("position_ms", 8500).put("changed_at", 24).toString()
    private val source = QueueSnapshot(listOf("a","b","a").map { Track(it,"Song","Band","Album","x") }, 2, 8500, 2, null)
    private fun session(vararg documents: String): DroppedNeedle.Session {
        var i = 0
        return DroppedNeedle("https://example.test/proxy", "client", { call, _ ->
            calls += call
            val doc = documents[i++]
            Reply(doc.toIntOrNull() ?: 200, doc.toByteArray())
        }, { 0L }, {}).Session("device", "TV")
    }

    @Test fun sharesOrderedOccurrencesAndOffsetOnlyAfterRecheck() = runBlocking {
        val session = session(empty, empty, receipt, full)
        val before = session.accountQueue()!!
        assertNull(before.snapshot)
        val result = session.saveAccountQueue(before, source).snapshot!!
        assertEquals(2, result.index)
        assertEquals(8500L, result.offsetMs)
        assertEquals(0, result.repeatMode)
        assertEquals(136.9, result.tracks.first().durationSeconds!!, 0.01)
        assertEquals(2, result.tracks.first().trackNumber)
        assertEquals(listOf("GET","GET","PUT","GET"), calls.map { it.method })
        assertTrue(calls.all { it.url.encodedPath == "/proxy/api/v3/me/play-queue" && it.header("Authorization") == "Bearer device" })
        val body = JSONObject(Buffer().also { calls[2].body!!.writeTo(it) }.readUtf8())
        assertEquals(3, body.length())
        assertEquals("""["a","b","a"]""", body.getJSONArray("track_ids").toString())
        assertEquals(2, body.getInt("current_index"))
        assertEquals(8500, body.getInt("position_ms"))
    }

    @Test fun disabledOrStaleQueuesCannotWrite() = runBlocking {
        val session = session("404", full, JSONObject(full).put("current_index", 0).toString(), "405")
        assertNull(session.accountQueue())
        val before = session.accountQueue()!!
        assertTrue(runCatching { session().saveAccountQueue(before, source) }.exceptionOrNull() is AccountQueueChanged)
        assertTrue(runCatching { session.saveAccountQueue(before, source) }.exceptionOrNull() is AccountQueueChanged)
        assertTrue(runCatching { session.recheckQueue(before) }.exceptionOrNull() is AccountQueueChanged)
        assertEquals(4, calls.size)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun savedSearchUsesTheRightOccurrenceAndPreservesTheDraft() = runBlocking {
        val hit = searchQueue(source.tracks, "#3").single()
        val selected = source.savedStart(hit, setOf("a", "b"))!!
        assertEquals(2, selected.index)
        assertEquals(source.offsetMs, selected.offsetMs)
        assertNull(source.savedStart(hit, setOf("a")))
        assertEquals(0L, source.savedStart(searchQueue(source.tracks, "#1").single())!!.offsetMs)
        assertFalse(source.copy(next = Continuation("next", false, false, null)).canShareOnDN)
        assertEquals(2, source.index)
    }

    @Test fun aChangedReceiptOrPartialReadBackNeverRetries() = runBlocking {
        val partial = JSONObject(full).put("tracks", org.json.JSONArray().put(JSONObject(row("a"))))
            .put("current_index", 0).toString()
        for (doc in listOf(partial, JSONObject(full).put("changed_at", 27).toString())) {
            val current = session(empty, empty, receipt, doc)
            val before = current.accountQueue()!!
            assertTrue(runCatching { current.saveAccountQueue(before, source) }.exceptionOrNull() is AccountQueueUnconfirmed)
        }
        assertEquals(2, calls.count { it.method == "PUT" })
    }

    @Test fun malformedAndPartialQueuesNeverBecomeAnEmptyReplacement() = runBlocking {
        listOf("{}", JSONObject(empty).put("current_index", 0).toString(),
            JSONObject(full).put("position_ms", -1).toString(), JSONObject(full).put("current_index", 3).toString(),
            full.replace("\"album_id\":\"x\"", "\"album_id\":\"..\"")).forEach { doc ->
            assertTrue(runCatching { session(doc).accountQueue() }.isFailure)
        }
        fun many(count: Int) = source.copy(tracks = List(count) { source.tracks[0] })
        assertTrue(many(500).canShareOnDN)
        assertFalse(many(501).canShareOnDN)
        assertFalse(source.copy(offsetMs = 604800001L).canShareOnDN)
        assertFalse(source.copy(index = 3).canShareOnDN)
        val session = session(empty, empty, receipt, JSONObject(full).put("position_ms", 0).toString())
        val before = session.accountQueue()!!
        assertTrue(runCatching { session.saveAccountQueue(before, many(501)) }.isFailure)
        assertTrue(runCatching { session.saveAccountQueue(before, source) }.exceptionOrNull() is AccountQueueUnconfirmed)
        assertEquals(1, calls.count { it.method == "PUT" })
    }
}
