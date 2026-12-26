package app.otohari.playback

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkMissesTest {
    @Test fun failedCoverIsThrottledOnlyForTheSameArtworkAndOnlyBriefly() {
        var nanos = 50L
        val misses = ArtworkMisses { nanos }
        assertFalse(misses.recent("first"))
        misses.record("first")
        assertFalse(misses.recent("other"))
        nanos += 9_999_999_999L
        assertTrue(misses.recent("first"))
        nanos++
        assertFalse(misses.recent("first"))
        misses.record("second")
        misses.clear()
        assertFalse(misses.recent("second"))
    }
}
