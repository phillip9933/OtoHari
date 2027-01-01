package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpotifyImportTest {
    private val list = """
        {"playlists":[
          {"id":"abc","name":"Morning","owner":"Me","track_count":17,"imported_playlist_id":null,
            "synced":false,"cover_url":"https://images.example/cover"},
          {"id":"def","name":"Morning","owner":"Friend","track_count":8,"imported_playlist_id":"copy","synced":false},
          {"id":"ghi","name":"Evening","owner":"Me","track_count":6,"imported_playlist_id":"sync","synced":true}],
         "liked_songs":{"access":"ready","track_count":null,"imported_playlist_id":null,"synced":false}}
    """.trimIndent()
    private val calls = mutableListOf<Request>()
    private var listing = list
    private var acknowledged = "new"
    private var readStatus = 200
    private var writeStatus = 200
    private fun listener() = DroppedNeedle("https://music.example/dn", "otohari", { request, _ ->
        calls += request
        assertEquals("music.example", request.url.host)
        assertTrue(request.url.encodedPath.startsWith("/dn/api/v3/acquire/spotify/"))
        if (request.method == "GET") {
            assertEquals("/dn/api/v3/acquire/spotify/playlists", request.url.encodedPath)
            Reply(readStatus, listing.toByteArray())
        } else {
            assertEquals("POST", request.method)
            Reply(writeStatus, JSONObject().put("playlist_id", acknowledged).toString().toByteArray())
        }
    }, { 0L }, {}).Session("fake", "Phone")

    @Test fun typedSourcesUseDistinctIdsAndConsentModesAndRecheckEveryWrite() = runBlocking {
        val session = listener()
        val sources = session.spotifySources()
        assertEquals(listOf(null, "abc", "def", "ghi"), sources.map { it.spotifyId })
        assertEquals(listOf(SpotifyImportMode.Create, SpotifyImportMode.Create, SpotifyImportMode.Replace,
            SpotifyImportMode.Sync), sources.map { it.mode })
        assertNull(sources[0].count)
        assertEquals("Friend", sources[2].owner)
        assertEquals(17L, sources[1].count)
        assertEquals(1, calls.size)
        for (source in sources) {
            calls.clear()
            acknowledged = source.importedId ?: "created"
            assertEquals(acknowledged, session.queueSpotifyImport(source))
            assertEquals(listOf("GET", "POST"), calls.map { it.method })
            val post = calls.last()
            val body = Buffer().also { post.body!!.writeTo(it) }.readUtf8()
            if (source.spotifyId == null) {
                assertEquals("/dn/api/v3/acquire/spotify/liked-songs/import", post.url.encodedPath)
                assertTrue(body.isEmpty())
            } else {
                assertEquals("/dn/api/v3/acquire/spotify/playlists/${source.spotifyId}/import", post.url.encodedPath)
                val json = JSONObject(body)
                assertEquals(1, json.length())
                assertEquals(source.name, json.getString("name"))
            }
        }
    }

    @Test fun webChangesAndWrongAccountCannotTurnCreationOrSyncIntoReplacement() = runBlocking {
        val session = listener()
        val sources = session.spotifySources()
        calls.clear()
        assertTrue(runCatching { listener().queueSpotifyImport(sources[1]) }.isFailure)
        assertTrue(calls.isEmpty())
        listing = list.replaceFirst("\"imported_playlist_id\":null", "\"imported_playlist_id\":\"other\"")
        assertTrue(runCatching { session.queueSpotifyImport(sources[1]) }.exceptionOrNull() is SpotifySourcesChanged)
        listing = list.replace("\"synced\":true", "\"synced\":false")
        assertTrue(runCatching { session.queueSpotifyImport(sources[3]) }.exceptionOrNull() is SpotifySourcesChanged)
        listing = list.replace("\"track_count\":8", "\"track_count\":0")
        assertTrue(runCatching { session.queueSpotifyImport(sources[2]) }.exceptionOrNull() is SpotifySourcesChanged)
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun reconnectIsReadOnlyAndMalformedStatusIsNeverTreatedAsNew() = runBlocking {
        val session = listener()
        listing = list.replace("ready", "needs_reconnect")
        val liked = session.spotifySources().first()
        assertTrue(liked.needsReconnect)
        assertTrue(runCatching { session.queueSpotifyImport(liked) }.isFailure)
        for (bad in listOf(list.replace("ready", "unknown"), list.replace("abc", "liked"), list.replace("abc", "ghi"),
            list.replace("abc", "../bad"), list.replace("synced", "unknown"), list.replace("imported_playlist_id", "old"))) {
            listing = bad
            assertTrue(runCatching { session.spotifySources() }.isFailure)
        }
        assertTrue(calls.all { it.method == "GET" })
    }

    @Test fun failureIsNotRetriedAndExistingDestinationMustMatch() = runBlocking {
        val session = listener()
        val sources = session.spotifySources()
        writeStatus = 409
        val reconnect = runCatching { session.queueSpotifyImport(sources.first()) }.exceptionOrNull()
        assertEquals(SpotifyAccessError.Reason.Reconnect, (reconnect as SpotifyAccessError).reason)
        writeStatus = 200
        acknowledged = "unexpected"
        assertTrue(runCatching { session.queueSpotifyImport(sources[2]) }.isFailure)
        writeStatus = 503
        assertTrue(runCatching { session.queueSpotifyImport(sources[1]) }.isFailure)
        assertEquals(3, calls.count { it.method == "POST" })
    }

    @Test fun oldServerUnlinkedAndPlayPolicyDoNotUseOtherSources() = runBlocking {
        val session = listener()
        for ((status, expected) in mapOf(400 to SpotifyAccessError.Reason.Link, 403 to SpotifyAccessError.Reason.Denied,
            404 to SpotifyAccessError.Reason.Unsupported, 503 to SpotifyAccessError.Reason.Busy)) {
            readStatus = status
            val problem = runCatching { session.spotifySources() }.exceptionOrNull()
            assertEquals(expected, (problem as SpotifyAccessError).reason)
        }
        calls.clear()
        session.offlineOnly = true
        assertTrue(runCatching { session.spotifySources() }.isFailure)
        assertTrue(calls.isEmpty())
        for (path in listOf("playlists", "liked-songs/import", "playlists/abc/import"))
            assertTrue(DroppedNeedle.acquisitionRoute("acquire/spotify/$path".split('/')))
        assertFalse(DroppedNeedle.acquisitionRoute(listOf("playlists", "import")))
    }
}
