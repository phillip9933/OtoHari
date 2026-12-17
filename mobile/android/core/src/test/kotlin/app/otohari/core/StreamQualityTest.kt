package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class StreamQualityTest {
    private val session = DroppedNeedle("https://music.example/dn", "otohari").Session("test", "Phone")
    private val song = Track("a:1", "Two + Two", "Band", "Album", "")
    @Test fun stableProfileAndAuthenticatedConversionUrl() {
        for (rate in StreamQuality.rates) for (codec in Codec.entries) {
            val quality = StreamQuality(codec, rate)
            assertEquals(quality, StreamQuality.parse(quality.key))
            val request = session.stream(song, quality)
            assertEquals("Bearer test", request.header("Authorization"))
            assertEquals("/dn/api/v3/stream/local/a:1", request.url.encodedPath)
            if (codec == Codec.Original) assertNull(request.url.query)
            else assertEquals("format=${codec.name.lowercase()}&max_bitrate=$rate", request.url.query)
        }
        assertEquals(StreamQuality(), StreamQuality.parse("MP3-999"))
        assertEquals(StreamQuality(), StreamQuality.parse("MP3-320-extra"))
        assertTrue(runCatching { session.stream(song.copy(id = "../bad"), StreamQuality(Codec.Opus)) }.isFailure)
    }

    @Test fun durationAliasesSkipMalformedValuesInPriorityOrder() {
        assertEquals(90.25, org.json.JSONObject("""{"duration_seconds":true,"duration":-1,"duration_s":90.25}""").duration())
        assertEquals(12.0, org.json.JSONObject("""{"duration_seconds":12,"duration":90.25}""").duration())
        assertNull(org.json.JSONObject("""{"duration_seconds":604801,"duration":true}""").duration())
    }

    @Test fun recoveredLengthDoesNotLeakAcrossOccurrencesOrReplaceCatalogMetadata() {
        val state = QueueSnapshot(listOf(song, song), 1, 55123, 1, null, savedID = java.util.UUID.randomUUID())
        for (invalid in listOf(Long.MIN_VALUE, 0, 604800001L)) {
            assertSame(state, state.withPlaybackDuration(song.id, invalid))
        }
        assertSame(state, state.withPlaybackDuration("other", 5000))
        val updated = state.withPlaybackDuration(song.id, 90250)
        assertNull(state.tracks[1].durationSeconds)
        assertNull(updated.tracks[0].durationSeconds)
        assertEquals(90.25, updated.tracks[1].durationSeconds)
        assertSame(updated, updated.withPlaybackDuration(song.id, 5000))
        assertEquals(updated, QueueSnapshot.decode(updated.encode()))
    }

    @Test fun weeklyMixFallbackOnlyUsesMatchingLocalId() {
        val lookup = session.durationLookup(song)!!
        assertEquals("Two + Two", lookup.url.queryParameter("q"))
        assertEquals("/dn/api/v3/library/tracks", lookup.url.encodedPath)
        val data = """{"items":[{"id":"other","title":"Two + Two","duration_seconds":90},
            {"id":"a:1","duration_seconds":128.25}]}""".toByteArray()
        assertEquals(128250000L, durationFromSearch(song.id, data))
        assertNull(durationFromSearch("missing", data))
        assertNull(durationFromSearch(song.id, byteArrayOf()))
        assertNull(durationFromSearch(song.id, """{"items":[{"id":"a:1","duration_seconds":-1}]}""".toByteArray()))
        val saved = QueueSnapshot(listOf(song.copy(durationSeconds = 128.25)), 0, 18000, 0, null)
        assertEquals(saved, QueueSnapshot.decode(saved.encode()))
    }
}
