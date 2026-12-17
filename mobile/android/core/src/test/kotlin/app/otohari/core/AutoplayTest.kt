package app.otohari.core

import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AutoplayTest {
    @Test fun playlistUsesExactFileAndExcludesDuplicateRecordings() = runBlocking {
        val session = DroppedNeedle("https://host/dn", "tv", { request, _ ->
            val result = if (request.method == "GET") {
                assertEquals("100", request.url.queryParameter("limit"))
                assertEquals("a", request.url.queryParameter("album_id"))
                assertEquals("One", request.url.queryParameter("q"))
                """{"items":[{"id":"other","title":"One","album_id":"a","artist_name":"Other","album_title":"Album","genre":"pop"},
                    {"id":"first","title":"One","album_id":"a","artist_name":"A","album_title":"Album",
                    "artist_mbid":"af682d99-45aa-45cc-94bd-951af04f0cdf","recording_mbid":"5e23baec-7626-4d0f-a73a-5a41d51ceb74"}]}"""
            } else {
                assertEquals("/dn/api/v3/discover/radio/plan", request.url.encodedPath)
                val plan = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
                assertEquals("library", plan.getString("mode"))
                assertEquals("items", plan.getString("seed_type"))
                val history = plan.getJSONArray("station_tracks").getJSONObject(0)
                assertEquals("first", history.getString("local_track_id"))
                assertEquals("5e23baec-7626-4d0f-a73a-5a41d51ceb74", history.getString("recording_mbid"))
                assertEquals(history.getString("recording_mbid"), plan.getJSONArray("exclude_recording_mbids").getString(0))
                assertEquals("A", plan.getJSONArray("items").getJSONObject(0).getString("artist_name"))
                """{"tracks":[{"local_file_id":"first","in_library":true},
                    {"local_file_id":"copy","in_library":true,"recording_mbid":"5E23BAEC-7626-4D0F-A73A-5A41D51CEB74"},
                    {"local_file_id":"external","in_library":false},{"local_file_id":"new","in_library":true},
                    {"local_file_id":"new","in_library":true}]}"""
            }
            Reply(200, result.toByteArray())
        }, { 0 }, {}).Session("demo", "TV")
        val tracks = session.autoplay(listOf(Track("first", "One", "A", "Album", "a")))
        assertEquals(listOf("new"), tracks.map { it.id })
    }

    @Test fun recentHistoryIsBoundedAndLateArrivalsAreRemoved() = runBlocking {
        fun song(id: Int) = Track("id$id", "Title $id", "Band", "Album", "a",
            seed = RadioSeed("af682d99-45aa-45cc-94bd-951af04f0cdf", null, java.util.UUID(0L, id.toLong()).toString(), null))
        val queue = (1..502).map(::song)
        val api = DroppedNeedle("https://host/dn", "tv", { request, _ ->
            val body = JSONObject(Buffer().also { request.body!!.writeTo(it) }.readUtf8())
            val history = body.getJSONArray("station_tracks")
            assertEquals(500, history.length())
            assertEquals("id3", history.getJSONObject(0).getString("local_track_id"))
            assertEquals("id502", history.getJSONObject(499).getString("local_track_id"))
            assertEquals(500, body.getJSONArray("exclude_recording_mbids").length())
            assertEquals(25, body.getJSONArray("items").length())
            // The server may ignore either history field, or return an older duplicate.
            Reply(200, """{"tracks":[{"local_file_id":"other","in_library":true,"recording_mbid":"00000000-0000-0000-0000-000000000001"},
                {"local_file_id":"id503","in_library":true},{"local_file_id":"copy","in_library":true,
                "recording_mbid":"00000000-0000-0000-0000-0000000001f8"},{"local_file_id":"fresh","in_library":true}]}""".toByteArray())
        }, { 0 }, {}).Session("token", "TV")
        val suggestions = QueueSuggestions(api.autoplay(queue))
        assertEquals(listOf("id503", "copy", "fresh"), suggestions.tracks.map { it.id })
        assertEquals("fresh", suggestions.available(queue + song(503) + song(504)).single().id)
        assertTrue(suggestions.available(emptyList()).isEmpty())
    }

    @Test fun unknownPlaylistFileUsesArtistScopeAndNeverGuessesFromTitle() = runBlocking {
        var calls = 0
        val api = DroppedNeedle("https://host/dn", "tv", { request, _ ->
            calls++
            assertEquals("GET", request.method)
            assertEquals("artist", request.url.queryParameter("artist_id"))
            assertNull(request.url.queryParameter("album_id"))
            Reply(200, """{"items":[{"id":"other","title":"One","album_id":"a","artist_name":"Other","album_title":"Album","genre":"pop"}]}""".toByteArray())
        }, { 0 }, {}).Session("token", "TV")
        assertTrue(api.autoplay(listOf(Track("first", "One", "A", "", "", artistId = "artist"))).isEmpty())
        assertEquals(1, calls)
    }

    @Test fun fallbackAndSavedMetadata() {
        val song = Track("one", "One", "A", "Album", "a",
            seed = JSONObject("""{"artist_mbid":"../invalid","genre":" Jazz "}""").seed())
        assertEquals("Jazz", radioPlan(listOf(song))?.getString("seed_id"))
        val queue = QueueSnapshot(listOf(song), 0, 0, 0, null)
        assertEquals(queue, QueueSnapshot.decode(queue.encode()))
        assertEquals(song, Pins.decode(Pins.encode(listOf(song.pin()))).single().track())
        assertNull(radioPlan(listOf(song.copy(seed = null))))
    }
}
