package app.otohari.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartTransitionTest {
    @Test fun summaryActionMatchesKindAndMetadata() {
        val overlap = SmartFadeSummary(
            kind = SmartFadeKind.SmoothOverlap,
            fromTitle = "Track A",
            fromArtist = "Artist 1",
            toTitle = "Track B",
            toArtist = "Artist 2",
            limitMs = 8000,
            overlapMs = 3200,
            tailSilenceMs = 400,
            headSilenceMs = 200,
            fadeOutMs = 1500,
            fadeInMs = 150,
            gainReference = "ReplayGain Track (-5.0 dB → -4.0 dB)",
            decisionReason = "Detected soft edges → 3.2s overlap, trimming 600 ms silence."
        )
        assertEquals(SmartFadeAction.Crossfade, overlap.action)
        assertTrue(overlap.hasPlan)
        assertTrue(overlap.headline.contains("3.2s overlap"))
        assertTrue(overlap.headline.contains("trims 600 ms silence"))

        val splice = SmartFadeSummary(
            kind = SmartFadeKind.SilenceTrim,
            fromTitle = "Track A",
            fromArtist = "Artist 1",
            toTitle = "Track B",
            toArtist = "Artist 2",
            limitMs = 8000,
            overlapMs = 20,
            tailSilenceMs = 800,
            headSilenceMs = 500
        )
        assertEquals(SmartFadeAction.SilenceTrim, splice.action)
        assertTrue(splice.hasPlan)

        val gapless = SmartFadeSummary(
            kind = SmartFadeKind.NoMatch,
            fromTitle = "Track A",
            fromArtist = "Artist 1",
            toTitle = "Track B",
            toArtist = "Artist 2",
            limitMs = 8000
        )
        assertEquals(SmartFadeAction.Gapless, gapless.action)
        assertFalse(gapless.hasPlan)

        val waiting = SmartFadeSummary(
            kind = SmartFadeKind.Waiting,
            fromTitle = "Track A",
            fromArtist = "Artist 1",
            toTitle = "Track B",
            toArtist = "Artist 2",
            limitMs = 8000,
            detail = "Waiting for playback timeline before scanning edges."
        )
        assertEquals(SmartFadeAction.Pending, waiting.action)
        assertFalse(waiting.hasPlan)
    }
}
