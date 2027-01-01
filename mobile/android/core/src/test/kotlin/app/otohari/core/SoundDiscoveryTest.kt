package app.otohari.core

import kotlinx.coroutines.runBlocking
import okhttp3.Request
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SoundDiscoveryTest {
    private val calls = mutableListOf<Request>()
    private fun session(vararg replies: String) = DroppedNeedle("https://example.test/path", "otohari", { call, _ ->
        val text = replies[calls.size]
        calls.add(call)
        Reply(if (text == "missing") 404 else 200, text.toByteArray())
    }, { 0L }, {}).Session("secret", "TV")

    private val status = """{"enabled":true,"is_indexing":true,"albums_mapped":2}"""
    private val clock = """{"hourly_plays":[0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16,17,18,19,20,21,22,23],"current_slot":"morning","mixes":[{"slot":"morning","name":"Morning","tracks":[{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"no","title":"Demo","place":"yours","playable":false},{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true}]}]}"""
    private val route = """{"steps":[{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"y","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"z","title":"Demo","place":"yours","playable":true}]}"""
    private val bad = """{"steps":[{"album_id":"a","track_id":"x","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"no","title":"Demo","place":"yours","playable":false},{"album_id":"a","track_id":"z","title":"Demo","place":"yours","playable":true}]}"""
    private val other = """{"steps":[{"album_id":"a","track_id":"y","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"z","title":"Demo","place":"yours","playable":true}]}"""
    private val dots = """{"album_ids":["b","a"],"xs":[65535,0],"ys":[0,65535],"primary_tags":[255,0],"regions":[]}"""
    private val malformed = """{"album_ids":["x"],"xs":[-1],"ys":[],"primary_tags":[1]}"""
    private val albums = """{"album_id":"b","albums":[{"album_id":"a","place":"yours","playable":true,"title":"First","match_pct":82},{"album_id":"d","place":"yours","playable":false,"title":"First","match_pct":82}]}"""
    private val tracks = """{"tracks":[{"album_id":"a","track_id":"y","title":"Demo","place":"yours","playable":true},{"album_id":"a","track_id":"no","title":"Demo","place":"yours","playable":false},{"album_id":"outside","track_id":"z","title":"Demo","place":"yours","playable":true}]}"""

    @Test fun clockAndMissingEndpoint() = runBlocking {
        val api = session("missing", status, clock)
        assertTrue(runCatching { api.soundStatus() }.isFailure)
        assertTrue(api.soundStatus().indexing)
        val grid = api.listeningClock()
        assertEquals(23, grid.hours.last())
        assertEquals("x", grid.mixes.single().tracks.single().id)
        assertNotNull(calls.last().url.queryParameter("tz"))
        val legacy = JSONObject("""{"tracks":[{"track_id":"old"},{"track_id":"new","playable":false}]}""")
        assertEquals("old", similarMatches("seed", legacy).single().track.id)
    }

    @Test fun journeyPreservesEndpointsAndDenials() = runBlocking {
        val api = session(route, bad, other)
        assertEquals(listOf("x", "y", "z"), api.sonicJourney("x", "z", 3).tracks.map { it.id })
        assertEquals("POST", calls.single().method)
        assertTrue(runCatching { api.sonicJourney("x", "z", 3) }.isFailure)
        assertTrue(runCatching { api.sonicJourney("x", "z", 3) }.isFailure)
        assertTrue(runCatching { api.sonicJourney("x", "x", 3) }.isFailure)
        assertEquals(3, calls.size)
    }

    @Test fun inspectOnlySelectedAndPlayable() = runBlocking {
        val api = session(dots, albums, tracks, albums, malformed)
        assertEquals(listOf("a", "b"), api.albumMap().nearby(0f, 1f))
        assertEquals("a", api.inspectAlbums(listOf("a")).single().pin.id)
        assertEquals("y", api.mapTracks(listOf("a")).single().id)
        assertEquals(82, api.albumsByEar("b").single().match)
        assertTrue(runCatching { api.albumMap() }.isFailure)
        assertTrue(runCatching { api.mapTracks(emptyList()) }.isFailure)
        assertEquals(5, calls.size)
    }
}
