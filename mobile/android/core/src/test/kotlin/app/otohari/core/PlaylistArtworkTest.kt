package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlaylistArtworkTest {
    private val pin = Pin(Kind.Playlist, "p", "Music")
    private val auto = """{"id":"p","name":"Music","is_redacted":false,"is_owner":true,"updated_at":7,"custom_cover_url":null,"cover_urls":["/api/v3/library/albums/a/artwork"]}"""
    private val custom = auto.replace(":null", ":\"/api/v3/playlists/p/cover\"")
    private val receipt = """{"cover_url":"/api/v3/playlists/p/cover"}"""
    private val calls = mutableListOf<Request>()
    private fun fixture(vararg replies: String) = DroppedNeedle("https://music.example/dn", "client", { request, limit ->
        val body = replies[calls.size]
        calls.add(request)
        if (request.method == "GET" && request.url.encodedPath.endsWith("/cover"))
            assertEquals(PlaylistArtwork.MAX_BYTES.toLong(), limit)
        Reply(if (body == "missing") 404 else 200, body.toByteArray())
    }, { 0 }, {}).Session("test", "TV")

    private fun playlistSong(url: String?, album: String? = null, id: String = "song"): Track {
        val row = JSONObject().put("source_type", "local").put("library_file_id", id)
            .put("track_name", "Same title").put("album_id", album).put("cover_url", url)
        return playlistPage(JSONObject().put("tracks", org.json.JSONArray().put(row))).tracks.single()
    }

    @Test fun playlistArtKeepsItsRouteThroughPinSavedQueueAndPlaylistAdd() = runBlocking {
        val session = fixture("album", "local", "group", "edition")
        listOf("covers/album/a", "library/albums/b/artwork", "covers/release-group/g", "covers/release/r")
            .zip(listOf("album", "local", "group", "edition")).forEach { (source, expected) ->
                val song = playlistSong("/api/v3/$source?size=250&token=private", "provider")
                assertEquals("provider", song.albumId)
                val snapshot = QueueSnapshot(listOf(song), 0, 0, 0, null)
                assertEquals(snapshot, QueueSnapshot.decode(snapshot.encode()))
                assertEquals(song, Pins.decode(Pins.encode(listOf(song.pin()))).single().track())
                assertFalse(snapshot.encode().decodeToString().contains("private"))
                assertEquals(expected, session.cover(song)?.decodeToString())
                val route = if (expected == "local") "covers/album/b" else source
                assertEquals("https://music.example/dn/api/v3/$route?size=500", calls.last().url.toString())
                assertEquals("/api/v3/$route", song.playlistInput().getString("cover_url"))
            }
    }

    @Test fun missingCoverUsesExactFileOnlyAndNeverFetchesArbitraryUrls() = runBlocking {
        val items = """{"items":[{"id":"other","album_id":"wrong"},{"id":"song","album_id":"correct"}]}"""
        val session = fixture(items, "right", items, "missing", items, "right")
        val first = playlistSong("https://other.example/api/v3/covers/album/x")
        val second = playlistSong("/api/v3/covers/album/../x", id = "different")
        assertNotEquals(first.artworkId, second.artworkId)
        assertEquals("right", session.cover(first)?.decodeToString())
        assertNull(session.cover(second))
        assertEquals("right", session.cover(playlistSong(null, "stale"))?.decodeToString())
        assertEquals(listOf("library/tracks", "covers/album/correct", "library/tracks", "covers/album/stale",
            "library/tracks", "covers/album/correct"), calls.map { it.url.encodedPath.removePrefix("/dn/api/v3/") })
        assertTrue(calls.all { it.url.host == "music.example" && it.url.queryParameter("album_id") == null })
        session.offlineOnly = true
        assertNull(session.cover(first))
        assertEquals(6, calls.size)
    }

    @Test fun warmingArtworkRetriesOnlyTheCoverAndStops() = runBlocking {
        val delays = mutableListOf<Long>()
        val session = DroppedNeedle("https://music.example/dn", "client", { request, _ ->
            calls.add(request)
            Reply(202, ByteArray(0))
        }, { 0 }, { delays.add(it) }).Session("test", "TV")
        assertNull(session.cover(playlistSong("/api/v3/covers/album/a")))
        assertEquals(listOf(1000L), delays)
        assertTrue(calls.size == 2 && calls.all { it.url.encodedPath == "/dn/api/v3/covers/album/a" })
    }

    @Test fun shareAndRemoveOnlyUseTargetedCoverRequestsAndReadBack() = runBlocking {
        val session = fixture(auto, auto, receipt, custom, "pixels", custom, "pixels", """{"status":"ok"}""", auto)
        val before = session.playlistArtwork(pin)
        assertTrue(before.owned)
        assertFalse(before.custom)
        val saved = session.setPlaylistArtwork(before, "pixels".toByteArray())
        assertArrayEquals("pixels".toByteArray(), saved.photo())
        assertEquals(listOf("playlist:p"), saved.art.parts)
        val uploaded = calls[2]
        val body = JSONObject(Buffer().also { uploaded.body!!.writeTo(it) }.readUtf8())
        assertEquals(2, body.length())
        assertEquals("image/png", body.getString("content_type"))
        assertEquals("cGl4ZWxz", body.getString("image_base64"))
        val restored = session.setPlaylistArtwork(saved, null)
        assertFalse(restored.custom)
        assertEquals(listOf("album:a"), restored.art.parts)
        assertEquals(listOf("GET", "GET", "POST", "GET", "GET", "GET", "GET", "DELETE", "GET"), calls.map { it.method })
        assertTrue(calls.filter { it.method != "GET" }.all {
            it.url.toString() == "https://music.example/dn/api/v3/playlists/p/cover" && it.header("Authorization") != null
        })
    }

    @Test fun sameTimestampWebReplacementAndLostOwnershipBlockWrites() = runBlocking {
        for (response in listOf(custom, custom.replace(":true", ":false"), custom.replace(":7,", ":8,"))) {
            calls.clear()
            val session = fixture(custom, "first", response, if (response == custom) "second" else "first")
            val before = session.playlistArtwork(pin)
            assertTrue(runCatching { session.setPlaylistArtwork(before, null) }.exceptionOrNull() is PlaylistChanged)
            assertTrue(calls.all { it.method == "GET" })
        }
    }

    @Test fun unsupportedMalformedOrReadOnlyCannotPublish() = runBlocking {
        for (bad in listOf("missing", auto.replace("custom_cover_url", "other"),
            custom.replace("/api/v3", "https://example.org/api/v3"), auto.replace(":false", ":true"),
            auto.replace("\"id\":\"p\"", "\"id\":\"q\""))) {
            calls.clear()
            assertTrue(runCatching { fixture(bad).playlistArtwork(pin) }.isFailure)
            assertEquals(1, calls.size)
        }
        calls.clear()
        val session = fixture(auto.replace(":true", ":false"), auto)
        val shared = session.playlistArtwork(pin)
        assertFalse(shared.owned)
        assertTrue(runCatching { session.setPlaylistArtwork(shared, byteArrayOf(1)) }.isFailure)
        val original = session.playlistArtwork(pin)
        assertTrue(runCatching { fixture().setPlaylistArtwork(original, byteArrayOf(1)) }.isFailure)
        for (invalid in listOf(null, ByteArray(0), ByteArray(PlaylistArtwork.MAX_BYTES + 1)))
            assertTrue(runCatching { session.setPlaylistArtwork(original, invalid) }.isFailure)
        assertTrue(runCatching { session.playlistArtwork(pin.copy(kind = Kind.Smart)) }.isFailure)
        assertEquals(2, calls.size)
    }

    @Test fun failedVerificationNeverRepeatsUpload() = runBlocking {
        val session = fixture(auto, auto, receipt, custom, "other")
        val before = session.playlistArtwork(pin)
        assertTrue(runCatching { session.setPlaylistArtwork(before, "pixels".toByteArray()) }.exceptionOrNull() is PlaylistChanged)
        assertEquals(1, calls.count { it.method == "POST" })
    }

    @Test fun scopedOverridesAndEmptyWebResetDoNotLeakOldCover() {
        val keys = listOf(Kind.Playlist, Kind.Smart, Kind.LocalSmart).map { PlaylistArtwork.key("owner", pin.copy(kind = it)) }
        assertEquals(3, keys.filterNotNull().distinct().size)
        assertFalse(PlaylistArtwork.key("other", pin) in keys)
        assertNull(PlaylistArtwork.key(null, pin))
        assertNull(PlaylistArtwork.key("owner", pin.copy(kind = Kind.Artist)))
        val first = Pick(pin, "", art = CollectionArt.playlist(JSONObject(custom), pin.id))
        val gallery = CollectionGallery().updating(listOf(first))
        assertEquals(listOf("playlist:p"), gallery.art(pin.key).parts)
        assertTrue(gallery.updating(listOf(Pick(pin, ""))).art(pin.key).parts.isEmpty())
    }
}
