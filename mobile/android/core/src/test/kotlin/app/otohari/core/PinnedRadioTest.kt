package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PinnedRadioTest {
    @Test fun pinnedRadioExcludesPreviousBatchAndFallsBackWhenExhausted() = runBlocking {
        val bodies = mutableListOf<JSONObject>()
        var call = 0
        val api = DroppedNeedle("https://example.test/dn", "client", { req, _ ->
            val buf = okio.Buffer()
            req.body!!.writeTo(buf)
            bodies += JSONObject(buf.readUtf8())
            val payload = when (++call) {
                1 -> """{"tracks":[{"in_library":true,"local_file_id":"t3","track_name":"Three","artist_name":"Band","album_name":"LP","local_album_id":"a1"}]}"""
                2 -> """{"tracks":[]}"""
                else -> """{"tracks":[{"in_library":true,"local_file_id":"t1","track_name":"One","artist_name":"Band","album_name":"LP","local_album_id":"a1"}]}"""
            }
            Reply(200, payload.toByteArray())
        }, { 0L }, {}).Session("token", "phone")

        val pin = Pin(Kind.Radio, "track:t0", "Seed Song", "Library radio", lastBatch = listOf("t1", "t2"))
        val layout = HomeLayout.restore(listOf(pin))
        val plan = requireNotNull(layout.playbackPlan(pin))

        val fresh = plan.load(api)
        assertEquals(listOf("t3"), fresh.map { it.id })
        val excluded = bodies[0].getJSONArray("station_tracks")
        assertEquals(2, excluded.length())
        assertEquals("t1", excluded.getJSONObject(0).getString("local_track_id"))
        assertEquals("t2", excluded.getJSONObject(1).getString("local_track_id"))

        // If exclusions exhaust a small library, fall back cleanly to an unfiltered plan.
        val fallback = api.openRadio(pin, listOf("t1", "t2", "t3"))
        assertEquals(listOf("t1"), fallback.map { it.id })
        assertTrue(bodies[1].has("station_tracks"))
        assertFalse(bodies[2].has("station_tracks"))
    }
}
