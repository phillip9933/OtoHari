package app.otohari.playback

import app.otohari.core.*
import org.junit.Assert.*
import org.junit.Test

class FadeBoundaryTest {
    private fun entry(n: Int, length: Double? = 90.0) =
        AudioEntry(Track("id$n", "Song", "Artist", "Album", "a", length, trackNumber = n))
    private val a = entry(1)
    private val b = entry(2)
    private val boundary = FadeBoundary(a, b, 8000, StreamQuality(), FadeProfile(TrackFades(500, 4000)))

    @Test fun protectsOrderedAlbumsAndSongOverridesEvenIfZero() {
        val album = AlbumJoins().prepare(a, b, false)
        assertFalse(boundary.eligible(album))
        val shuffled = AlbumJoins().prepare(a, b, true)
        assertTrue(boundary.eligible(shuffled))
        for (id in listOf("id1", "id2")) {
            for (pair in listOf(TrackFades(), TrackFades(custom = true), TrackFades(500, 4000))) {
                val profile = boundary.profile.changing(id, pair)
                assertFalse(boundary.copy(profile = profile).eligible(shuffled))
                val reset = profile.changing(id, SongTransition.Inherit.rule(pair))
                assertTrue(boundary.copy(profile = reset).eligible(shuffled))
            }
        }
        assertFalse(boundary.copy(to = entry(1)).eligible(shuffled))
        assertFalse(boundary.copy(to = entry(2, null)).eligible(shuffled))
        assertFalse(boundary.copy(to = entry(2, 7.0)).eligible(shuffled))
    }

    @Test fun onlyOurOwnAdvanceCanSkipManualSeekCleanup() {
        assertTrue(boundary.matchesAdvance(a, b))
        assertFalse(boundary.matchesAdvance(b, b))
        assertFalse(boundary.matchesAdvance(a, entry(2)))
        assertFalse(boundary.matchesAdvance(entry(1), b))
        assertFalse(boundary.matchesAdvance(null, null))
    }

    @Test fun mutedStartupBudgetScalesButDoesNotRelaxTheClockGuard() {
        assertEquals(75L, boundary.startupMs(.5f))
        assertEquals(150L, boundary.startupMs(1f))
        assertEquals(300L, boundary.startupMs(2f))
        assertEquals(100L, boundary.overshootMs(2f))
    }

    @Test fun countdownSleepScalesWithSpeed() {
        for ((speed, delay) in listOf(.5f to 50L, 1f to 50L, 1.5f to 33L, 2f to 25L))
            assertEquals(delay, boundary.countdownMs(100, speed))
        assertEquals(80L, boundary.overshootMs(.5f))
        assertEquals(100L, boundary.overshootMs(2f))
    }

    @Test fun countdownUsesWallTimeWithBoundedSleeps() {
        assertEquals(300L, boundary.countdownMs(600, .5f))
        assertEquals(300L, boundary.countdownMs(600, 1f))
        assertEquals(200L, boundary.countdownMs(600, 1.5f))
        assertEquals(150L, boundary.countdownMs(600, 2f))
        assertEquals(5L, boundary.countdownMs(1, 2f))
        assertEquals(500L, boundary.countdownMs(4000, 2f))
    }

    @Test fun ignoresLateAnalysisAndStaleTiming() {
        assertTrue(boundary.inTime(90000, 6000, 90012, 2000))
        assertTrue(boundary.inTime(90000, 6000, 90120, 2000))
        assertFalse(boundary.inTime(90000, 6000, 90600, 2000))
        assertFalse(boundary.matchesDuration(2000, 2400))
        assertFalse(boundary.inTime(90000, 4500, 90012, 2000))
        assertFalse(boundary.inTime(90000, 6000, 90012, 5800))
    }

    @Test fun onlyTheActualTransitionKeepsIntro() {
        val planned = AlbumJoins().prepare(a, b, true, smart = true)
        assertTrue(planned.keepTail(a))
        assertTrue(planned.arrive(b, true).keepIntro(b))
        assertFalse(planned.arrive(b, false).keepIntro(b))
        assertFalse(planned.prepare(a, entry(2), true).keepTail(a))
        assertFalse(planned.prepare(a, null, true).keepIntro(b))
    }
}
