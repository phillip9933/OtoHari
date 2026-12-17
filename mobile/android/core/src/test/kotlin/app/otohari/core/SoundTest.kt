package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SoundTest {
    @Test fun loudnessIsOptionalAuthenticatedAndPersisted() = runBlocking {
        val api = DroppedNeedle("https://host/dn", "tv", { req, limit ->
            assertEquals("Bearer demo", req.header("Authorization"))
            if (req.url.encodedPath.endsWith("/loudness")) {
                assertEquals("/dn/api/v3/library/tracks/one/loudness", req.url.encodedPath)
                assertEquals(4096L, limit)
                Reply(200, """{"track_gain_db":6.0206,"track_peak":true,"album_gain_db":"bad","album_peak":-1}""".toByteArray())
            } else Reply(200, """{"items":[{"id":"one","title":"Song","artist_name":"Artist","album_title":"A","album_id":"abc",
                "duration_seconds":160,"replaygain_track_peak":0.8,"replaygain_album_gain":-6.0206}]}""".toByteArray())
        }, { 0 }, {})
        val session = api.Session("demo", "TV")
        val track = session.tracks(false).tracks.single()
        val tags = session.loudness(track.id).filling(track.loudness)
        assertEquals(1.25, tags.factor(ReplayGain.Track), .00001)
        assertEquals(.5, tags.factor(ReplayGain.Album), .00001)
        assertEquals(1.0, tags.factor(ReplayGain.Off), 0.0)
        assertEquals(track, Pins.decode(Pins.encode(listOf(track.pin()))).single().track())
        val snapshot = QueueSnapshot(listOf(track), 0, 0, 0, null)
        assertEquals(snapshot, QueueSnapshot.decode(snapshot.encode()))
    }

    @Test fun missingAlbumUsesTrackAndEmbeddedPeak() {
        val tags = Loudness.fromTags(mapOf("REPLAYGAIN_TRACK_GAIN" to " +6.02 dB ", "REPLAYGAIN_TRACK_PEAK" to ".9",
            "REPLAYGAIN_ALBUM_GAIN" to "Infinity"))
        assertEquals(1/.9, tags.factor(ReplayGain.Album), .00001)
        assertEquals(1.0, Loudness(albumGain = -12.0).factor(ReplayGain.Track), 0.0)
    }
}
