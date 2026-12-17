package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistRequestsTest {
    @Test fun playAcquisitionPolicyKeepsLibraryMediaAndPersonalMixAvailable() {
        for (path in listOf("requests", "requests/tracks", "requests/albums", "requests/approvals", "downloads/tasks",
                "playlists/p/request-state", "playlists/p/request-missing", "playlists/p/tracks/s/request-song")) {
            assertTrue(path, DroppedNeedle.acquisitionRoute(path.split('/')))
        }
        for (path in listOf("requests/personal-mix/refresh", "download/local/track", "playlists/p/tracks", "library/tracks")) {
            assertFalse(path, DroppedNeedle.acquisitionRoute(path.split('/')))
        }
    }

    private val doc = """{"id":"p","name":"Road","is_owner":true,"can_edit":true,"is_redacted":false,
        "kind":"own","updated_at":77,"track_count":2,"tracks":[
        {"id":"first","position":0,"track_name":"Song","artist_name":"Band","album_name":"Album","source_type":""},
        {"id":"again","position":1,"track_name":"Song","artist_name":"Band","album_name":"Album","source_type":""}]}"""
    private val state = """{"requestable_albums":1,"entries":[{"entry_id":"again","state":"album_in_library"},
        {"entry_id":"first","state":"requestable"}]}"""
    private val result = """{"requested":1,"needs_approval":true,"in_library":0,"already_requested":0,"over_quota":1,"over_cap":0,"rejected_before":0}"""
    private val calls = mutableListOf<Request>()
    private fun session(vararg replies: String) = DroppedNeedle("https://example.org/dn", "otohari", { request, _ ->
        calls += request
        val body = replies[calls.lastIndex]
        when (body) {
            "gone" -> Reply(404, byteArrayOf())
            "lost" -> throw java.io.IOException()
            else -> Reply(if (request.method == "POST") 202 else 200, body.toByteArray())
        }
    }, { 0 }, {}).Session("test", "Phone")
    private fun payload(index: Int) = JSONObject(okio.Buffer().also { calls[index].body!!.writeTo(it) }.readUtf8())

    @Test fun entryIdentityAndAlbumRetryKeys() = runBlocking {
        val api = session(doc, state, doc, state, "lost", doc, state, result, doc, state, """{"status":"awaiting_approval"}""",
            doc, state, result)
        val review = api.reviewPlaylistRequests("p")!!
        assertEquals(listOf("first", "again"), review.rows.map { it.entry.id })
        val album = PlaylistAsk(review, review.rows.first())
        assertTrue(runCatching { api.requestMissing(album) }.isFailure)
        assertEquals("1 album requested · Awaiting approval · 1 over quota", api.requestMissing(album))
        assertEquals("/dn/api/v3/playlists/p/request-missing", calls[4].url.encodedPath)
        assertEquals("first", payload(4).getString("entry_id"))
        assertEquals(payload(4).getString("idempotency_key"), payload(7).getString("idempotency_key"))
        assertTrue(runCatching { PlaylistAsk(review, review.rows.last()) }.isFailure)
        assertEquals("Song awaiting approval", api.requestMissing(PlaylistAsk(review, review.rows.last(), song = true)))
        assertEquals("/dn/api/v3/playlists/p/tracks/again/request-song", calls[10].url.encodedPath)
        api.requestMissing(PlaylistAsk(review))
        assertFalse(payload(13).has("entry_id"))
        assertNotEquals(payload(4).getString("idempotency_key"), payload(13).getString("idempotency_key"))
    }

    @Test fun sameTitleWithAnotherRecordingOrAlbumInvalidatesReview() = runBlocking {
        val album = doc.replace("""{"id":"first","position":0,""", """{"id":"first","position":0,"album_id":"new-album",""")
        val recording = doc.replace("""{"id":"first","position":0,""", """{"id":"first","position":0,"recording_mbid":"new-recording",""")
        val api = session(doc, state, album, state, recording, state)
        val review = api.reviewPlaylistRequests("p")!!
        val row = review.rows.first()
        for (song in listOf(false, true)) {
            val error = runCatching { api.requestMissing(PlaylistAsk(review, row, song)) }.exceptionOrNull()
            assertTrue(error is PlaylistChanged)
        }
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun changedEntriesAndDifferentListenerNeverPost() = runBlocking {
        val api = session(doc, state, doc.replace("Band", "Other"), state, doc, state.replace("again", "first"), doc, "gone")
        val ask = PlaylistAsk(api.reviewPlaylistRequests("p")!!)
        assertTrue(runCatching { session().requestMissing(ask) }.isFailure)
        assertEquals(2, calls.size)
        assertTrue(runCatching { api.requestMissing(ask) }.exceptionOrNull() is PlaylistChanged)
        assertTrue(runCatching { api.reviewPlaylistRequests("p") }.exceptionOrNull() is PlaylistChanged)
        assertNull(api.reviewPlaylistRequests("p"))
        assertTrue(calls.all { it.method == "GET" })
    }
}
