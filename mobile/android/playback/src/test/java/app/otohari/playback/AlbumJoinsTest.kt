package app.otohari.playback

import app.otohari.core.Track
import org.junit.Assert.*
import org.junit.Test

class AlbumJoinsTest {
    private fun entry(n: Int) = AudioEntry(Track("id$n", "Song", "Artist", "Album", "a", trackNumber = n))

    @Test fun onlyTheScheduledOccurrenceInheritsTheEdge() {
        val a = entry(1)
        val b = entry(2)
        val plan = AlbumJoins().prepare(a, b, false)
        assertTrue(plan.keepTail(a))
        assertFalse(plan.keepIntro(a))
        assertTrue(plan.keepIntro(b))
        assertFalse(plan.keepIntro(entry(2)))
        val current = plan.arrive(b, true).prepare(b, entry(3), false)
        assertTrue(current.keepIntro(b))
        assertTrue(current.keepTail(b))
        assertFalse(current.restarted().keepIntro(b))
        assertFalse(plan.arrive(b, false).keepIntro(b))
    }

    @Test fun changingTheNextTrackOrStoppingAtTheBoundaryCancelsBothSides() {
        val a = entry(1)
        val b = entry(2)
        val plan = AlbumJoins().prepare(a, b, false)
        for (updated in listOf(plan.prepare(a, entry(3), false), plan.prepare(a, null, false),
                plan.prepare(a, b, true), plan.prepare(a, a, false))) {
            assertFalse(updated.keepTail(a))
            assertFalse(updated.keepIntro(b))
            assertFalse(updated.arrive(b, true).keepIntro(b))
        }
    }
}
