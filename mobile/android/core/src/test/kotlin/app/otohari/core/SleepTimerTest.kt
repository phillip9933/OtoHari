package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class SleepTimerTest {
    @Test fun draftRetainsEachModeAndBoundsInput() {
        val start = SleepDraft()
        assertEquals(15, start.count)
        val minutes = start.selecting(500).copy(finish = true)
        val tracks = minutes.copy(minutes = false)
        assertEquals(1, tracks.count)
        val changed = tracks.selecting(110)
        assertEquals(99, changed.count)
        assertEquals(1, changed.selecting(-1).count)
        assertTrue(changed.copy(minutes = true).finish)
        assertEquals(240, changed.copy(minutes = true).count)
    }

    @Test fun expiresOnceAndFinishesOnlyIfPlaying() {
        val timer = SleepTimer()
        timer.minutes(2, true, 100)
        assertFalse(timer.check(120099, true))
        assertEquals("1 min + finish track", timer.label(120099))
        assertFalse(timer.check(120100, true))
        assertEquals("End of track", timer.label(120101))
        assertTrue(timer.transition(true))
        assertFalse(timer.transition(true))
        timer.minutes(1, true, 100)
        assertTrue(timer.check(60100, false))
        assertFalse(timer.check(60101, true))
    }

    @Test fun countsOccurrencesAndIgnoresOldDeadline() {
        val timer = SleepTimer()
        timer.minutes(1, false, 0)
        timer.afterTracks(3)
        assertFalse(timer.check(60000, true))
        assertFalse(timer.transition(true))
        assertEquals(2, timer.tracks)
        assertFalse(timer.transition(false))
        assertNull(timer.label(70000))
        timer.afterTracks(1)
        timer.minutes(240, false, 0)
        assertFalse(timer.transition(true))
        assertTrue(timer.check(14400000, true))
        assertThrows(IllegalArgumentException::class.java) { timer.afterTracks(100) }
        assertThrows(IllegalArgumentException::class.java) { timer.minutes(0, true, 1) }
    }
}
