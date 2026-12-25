package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.pow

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

    @Test fun taggedAndUntaggedPreampWithPeakHeadroomMath() {
        val tagged = Loudness(trackGain = -6.0206, trackPeak = 0.8)
        // -6.0206 dB + 6.0206 dB preamp = 0 dB (1.0), within 1/0.8 = 1.25 headroom
        val boosted = SoundSettings(
            gain = ReplayGain.Track,
            replayGainPreampDb = 6.0206f,
            untaggedPreampDb = -4.0f,
            preventClipping = true
        )
        assertEquals(1.0, tagged.factor(boosted), 0.0005)

        // With +12 dB preamp on a 0.8 peak track, preventClipping clamps to 1/0.8 = 1.25
        val clamped = boosted.copy(replayGainPreampDb = 12f, preventClipping = true)
        assertEquals(1.25, tagged.factor(clamped), 0.0001)

        // Disabling preventClipping allows the full gain (+5.9794 dB)
        val unclamped = clamped.copy(preventClipping = false)
        assertEquals(10.0.pow((-6.0206 + 12.0) / 20.0), tagged.factor(unclamped), 0.0005)

        // Untagged track uses untaggedPreampDb when ReplayGain is enabled, and 1.0 when Off
        val untagged = Loudness()
        assertEquals(10.0.pow(-4.0 / 20.0), untagged.factor(boosted), 0.0001)
        assertEquals(1.0, untagged.factor(boosted.copy(gain = ReplayGain.Off)), 0.0)
        assertEquals(1.0, tagged.factor(boosted.copy(gain = ReplayGain.Off)), 0.0)
    }

    @Test fun soundSettingsJsonRoundTripAndValidation() {
        val original = SoundSettings(
            gain = ReplayGain.Album,
            enabled = true,
            levels = listOf(4, 2, 0, -1, -2, 0, 1, 3, 5, 6),
            crossfeed = CrossfeedMode.Natural,
            monoDownmix = false,
            balance = -0.35f,
            replayGainPreampDb = 3.5f,
            untaggedPreampDb = -5.5f,
            preventClipping = false,
            skipSilence = true,
            silenceThresholdDb = -42f,
            silenceMinMs = 450
        )
        val encoded = original.json().toString()
        val decoded = SoundSettings.fromJson(JSONObject(encoded))
        assertEquals(original, decoded)
        assertEquals(CrossfeedMode.Natural, decoded.effectiveCrossfeed)
        assertEquals(CrossfeedMode.Off, decoded.copy(monoDownmix = true).effectiveCrossfeed)
        assertTrue(decoded.hasActiveDsp)
        assertFalse(SoundSettings().hasActiveDsp)
    }
}
