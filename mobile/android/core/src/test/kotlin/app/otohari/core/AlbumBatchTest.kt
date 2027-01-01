package app.otohari.core

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AlbumBatchTest {
    private val writes = mutableListOf<Pair<String, String>>()
    private val who = """{"id":"listener","role":"user","library_mode":"own","adds_need_approval":true}"""
    private var profile = who
    private var revision = 1
    private var pending = "waiting"
    private var reply = """{"albums":[{"id":"b","place":"waiting"},{"id":"a","place":"not_held"}]}"""
    private fun session() = DroppedNeedle("https://example.test", "otohari", { call, _ ->
        val id = call.url.pathSegments.last()
        if (call.method != "GET") {
            assertEquals("/api/v3/me/library/albums", call.url.encodedPath)
            writes.add(call.method to JSONObject(Buffer().also { call.body!!.writeTo(it) }.readUtf8()).getJSONArray("album_ids").toString())
            if (call.method == "DELETE") Reply(204, byteArrayOf()) else Reply(200, reply.toByteArray())
        } else if (id == "me") Reply(200, profile.toByteArray())
        else {
            val place = when (id) { "c" -> "yours"; "d" -> pending; else -> "on_server" }
            Reply(200, """{"id":"$id","title":"Record","place":"$place","track_count":8,"expected_track_count":10,
                "listing_revision":$revision}""".toByteArray())
        }
    }, { 0L }, {}).Session("user", "phone")
    private fun albums(vararg ids: String) = ids.map { Pin(Kind.Album, it, "Record") }

    @Test fun separateActionsPreserveSubsetAndReportPartialResults() = runBlocking {
        val api = session()
        api.refreshAccess()
        val (add, remove, cancel) = api.reviewAlbums(albums("b", "c", "a", "d"))
        assertEquals(4, add.selected)
        assertTrue(add.rows.all { it.partial } && add.needsApproval)
        assertEquals(AlbumChanges(0, 1, 1, 0), api.applyAlbums(add))
        assertEquals(1, api.applyAlbums(remove).removalRequested)
        assertEquals(1, api.applyAlbums(cancel).removalRequested)
        assertEquals(listOf("POST" to """["b","a"]""", "DELETE" to """["c"]""", "DELETE" to """["d"]"""), writes)
    }

    @Test fun staleSelectionCannotRemoveNewlyApprovedMusic() = runBlocking {
        val api = session()
        api.refreshAccess()
        val review = api.reviewAlbums(albums("d")).single()
        assertTrue(runCatching { session().applyAlbums(review) }.exceptionOrNull() is RequestChanged)
        pending = "yours"
        assertTrue(runCatching { api.applyAlbums(review) }.exceptionOrNull() is RequestChanged)
        pending = "waiting"; revision++
        assertTrue(runCatching { api.applyAlbums(review) }.exceptionOrNull() is RequestChanged)
        revision--; profile = who.replace("listener", "other")
        assertTrue(runCatching { api.applyAlbums(review) }.exceptionOrNull() is RequestChanged)
        assertTrue(writes.isEmpty())
    }

    @Test fun invalidBoundsAndUnexpectedReceiptsFailClosed() = runBlocking {
        val api = session()
        api.refreshAccess()
        for (invalid in listOf(emptyList(), albums("a", "A"), listOf(Pin(Kind.Artist, "id", "Artist")),
                List(101) { Pin(Kind.Album, "id$it", "Album") })) assertTrue(runCatching { api.reviewAlbums(invalid) }.isFailure)
        assertTrue(writes.isEmpty())
        val batch = api.reviewAlbums(albums("a", "b")).single()
        assertTrue(runCatching { api.applyAlbums(batch) }.isFailure)
        assertTrue(runCatching { api.applyAlbums(batch) }.exceptionOrNull() is RequestChanged)
        assertEquals(1, writes.size)
    }
}
