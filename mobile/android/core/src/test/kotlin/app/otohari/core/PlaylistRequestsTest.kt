package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistRequestsTest {
    @Test fun playAcquisitionPolicyKeepsLibraryMediaAndPersonalMixAvailable() {
        for (path in listOf("requests", "requests/tracks", "requests/albums", "requests/active/id/dispatch-now", "requests/approvals", "downloads/tasks",
                "playlists/p/request-state", "playlists/p/request-missing", "playlists/p/request-tracks", "playlists/p/tracks/s/request-song")) {
            assertTrue(path, DroppedNeedle.acquisitionRoute(path.split('/')))
        }
        for (path in listOf("requests/personal-mix/refresh", "download/local/track", "playlists/p/tracks", "library/tracks")) {
            assertFalse(path, DroppedNeedle.acquisitionRoute(path.split('/')))
        }
    }

    @Test fun playPolicyFollowsTheRequestWhenServerPrefixesDiffer() {
        for (base in listOf("https://lan.example", "https://wan.example/music/dn")) {
            val api = "$base/api/v3"
            assertTrue(DroppedNeedle.acquisitionURL("$api/playlists/p/request-tracks".toHttpUrl()))
            assertTrue(DroppedNeedle.acquisitionURL("$api/requests/active/id/dispatch-now".toHttpUrl()))
            assertFalse(DroppedNeedle.acquisitionURL("$api/requests/personal-mix/refresh".toHttpUrl()))
            assertFalse(DroppedNeedle.acquisitionURL("$api/playlists/p/tracks".toHttpUrl()))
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
            "busy" -> Reply(409, byteArrayOf())
            "invalid" -> Reply(400, byteArrayOf())
            "lost" -> throw java.io.IOException()
            else -> Reply(if (request.method == "POST") 202 else 200, body.toByteArray())
        }
    }, { 0 }, {}).Session("test", "Phone")
    private fun payload(index: Int) = JSONObject(okio.Buffer().also { calls[index].body!!.writeTo(it) }.readUtf8())

    private val modern = """{"requestable_songs":2,""" + state.drop(1)
    private val running = """{"track_request_job":{"state":"running","resolved":1,"total":2},""" + modern.drop(1)

    @Test fun bulkSongsKeepTheirKeyAcrossRetriesAndReportQueuedOrCompleted() = runBlocking {
        val completed = """{"state":"completed","unresolved":1,""" + result.drop(1)
        val api = session(doc, modern, doc, modern, "lost", doc, modern, """{"state":"queued","total":2}""",
            doc, modern, completed)
        val review = api.reviewPlaylistRequests("p")!!
        assertEquals(2, review.songs)
        val ask = PlaylistAsk(review, song = true)
        assertTrue(runCatching { api.requestMissing(ask) }.isFailure)
        assertEquals("DN is checking songs (2). Refresh to see progress.", api.requestMissing(ask))
        assertEquals("/dn/api/v3/playlists/p/request-tracks", calls[4].url.encodedPath)
        assertEquals(1, payload(4).length())
        assertEquals(payload(4).getString("idempotency_key"), payload(7).getString("idempotency_key"))
        assertEquals("1 song requested · 1 unmatched · Awaiting approval · 1 over quota",
            api.requestMissing(PlaylistAsk(review, song = true)))
        assertNotEquals(payload(4).getString("idempotency_key"), payload(10).getString("idempotency_key"))
    }

    @Test fun competingBatchReportsProgressAndInvalidKeyRequiresFreshReview() = runBlocking {
        val api = session(doc, modern, doc, modern, "busy", doc, modern, "invalid")
        val ask = PlaylistAsk(api.reviewPlaylistRequests("p")!!, song = true)
        assertEquals("DN is already checking songs for this playlist. Refresh to see progress.", api.requestMissing(ask))
        assertTrue(runCatching { api.requestMissing(ask) }.exceptionOrNull() is PlaylistChanged)
    }

    @Test fun legacyOrRunningOrChangedSongBatchNeverPosts() = runBlocking {
        val failed = """{"track_request_job":{"state":"failed","reason":"private"},""" + modern.drop(1)
        val api = session(doc, state, doc, modern, doc, state, doc, running, doc, running, doc, failed,
            doc, modern.replace("songs\":2", "songs\":3"))
        val old = api.reviewPlaylistRequests("p")!!
        assertTrue(runCatching { PlaylistAsk(old, song = true) }.isFailure)
        val ask = PlaylistAsk(api.reviewPlaylistRequests("p")!!, song = true)
        assertTrue(runCatching { session().requestMissing(ask) }.isFailure)
        repeat(2) { assertTrue(runCatching { api.requestMissing(ask) }.exceptionOrNull() is PlaylistChanged) }
        val progress = api.reviewPlaylistRequests("p")!!
        assertEquals("Checked 1 of 2 songs. Refresh to see progress.", progress.songNotice)
        assertTrue(runCatching { PlaylistAsk(progress, song = true) }.isFailure)
        val failure = api.reviewPlaylistRequests("p")!!
        assertEquals("Couldn’t finish checking the songs.", failure.songNotice)
        assertTrue(PlaylistAsk(failure, song = true).bulkSongs)
        assertTrue(runCatching { api.reviewPlaylistRequests("p") }.exceptionOrNull() is PlaylistChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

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
