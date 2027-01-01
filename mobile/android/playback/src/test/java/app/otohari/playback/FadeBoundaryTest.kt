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

    @Test fun scanCanFindMusicBeyondTheSelectedOverlapWithoutExceedingTheBudget() {
        val short = boundary.copy(limit = 2000)
        assertEquals(6000, short.analysisWindowMs(false))
        assertEquals(6200, short.analysisWindowMs(true))
        assertEquals(12200, boundary.copy(limit = 12000).analysisWindowMs(true))
        assertEquals(0, boundary.copy(limit = 0).analysisWindowMs(true))
    }

    @Test fun fullDownbeatScanExcludesOnlyTheMutedLeadFromTheTail() {
        for (cap in listOf(10_000, 12_000)) {
            val pair = boundary.copy(limit = cap)
            fun edge(tail: Boolean): SmartFadePlan.Edge {
                val window = pair.analysisWindowMs(tail)
                val rms = FloatArray(window / 100) { .22f }
                val pulses = FloatArray(window / 10) { .055f }
                val first = if (tail) 20 + 17 else 9
                for ((n, i) in (first until pulses.size step 50).withIndex()) {
                    pulses[i] = if (n % 4 == 0) .76f else .38f
                }
                return SmartFadePlan.Edge(90_000L, rms, rms, null, 1.0, pulses)
            }
            val tail = edge(true)
            val head = edge(false)
            val plan = SmartFadePlan(tail, head, cap)
            assertTrue(plan.downbeat)
            assertEquals(cap - 80, plan.overlapMs)
            assertEquals(0, BarAlignment.overlap(tail.pulse.copyOf(1221), head.pulse, cap))
        }
    }

    @Test fun protectsOrderedAlbumsAndSongOverridesEvenIfZero() {
        val album = AlbumJoins().prepare(a, b, false)
        assertFalse(boundary.eligible(album))
        assertEquals(InterfaceLabel.FadeOrdered, boundary.exclusion(album))
        val shuffled = AlbumJoins().prepare(a, b, true)
        assertTrue(boundary.eligible(shuffled))
        assertNull(boundary.exclusion(shuffled))
        for (id in listOf("id1", "id2")) {
            for (pair in listOf(TrackFades(), TrackFades(custom = true), TrackFades(500, 4000))) {
                val profile = boundary.profile.changing(id, pair)
                assertFalse(boundary.copy(profile = profile).eligible(shuffled))
                assertEquals(InterfaceLabel.FadeOverride, boundary.copy(profile = profile).exclusion(shuffled))
                val reset = profile.changing(id, SongTransition.Inherit.rule(pair))
                assertTrue(boundary.copy(profile = reset).eligible(shuffled))
            }
        }
        assertFalse(boundary.copy(to = entry(1)).eligible(shuffled))
        assertFalse(boundary.copy(to = entry(2, Double.NaN)).eligible(shuffled))
        assertFalse(boundary.copy(to = entry(2, 7.0)).eligible(shuffled))
    }

    @Test fun missingPlaylistLengthNeedsADecodableOrRecoveredTimeline() {
        val next = entry(2, null)
        val original = boundary.copy(to = next)
        val shuffled = AlbumJoins().prepare(a, next, true)
        assertTrue(original.eligible(shuffled))
        assertEquals(0L, original.durationMs(next))
        assertFalse(original.fits(0))
        assertFalse(original.fits(7999))
        assertTrue(original.fits(8000))
        assertFalse(original.fits(3_600_001))
        val live = original.copy(quality = StreamQuality(Codec.MP3))
        assertFalse(live.eligible(shuffled))
        assertEquals(InterfaceLabel.FadeUnsupported, live.exclusion(shuffled))
        next.mappedDurationMs = 7000
        assertFalse(live.eligible(shuffled))
        next.mappedDurationMs = 90000
        assertTrue(live.eligible(shuffled))
        assertEquals(90000L, live.durationMs(next))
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
