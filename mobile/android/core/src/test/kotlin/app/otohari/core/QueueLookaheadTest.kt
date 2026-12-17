package app.otohari.core

import org.junit.Assert.assertEquals
import org.junit.Test

class QueueLookaheadTest {
    @Test fun respectsRepeatSleepAndOccurrenceBoundaries() {
        fun upcoming(index: Int, count: Int, repeat: Int = 0, sleep: Int = 0) =
            upcomingPositions(index, count, repeat, sleep)
        assertEquals(emptyList<Int>(), upcoming(0, 0, 2))
        assertEquals(emptyList<Int>(), upcoming(-1, 2))
        assertEquals(listOf(1, 2, 3), upcoming(0, 9))
        assertEquals(listOf(2), upcoming(1, 3))
        assertEquals(listOf(1), upcoming(1, 3, 1))
        assertEquals(listOf(2, 0, 1), upcoming(1, 3, 2))
        assertEquals(listOf(0, 1), upcoming(1, 2, 2))
        assertEquals(listOf(0), upcoming(3, 4, 2, 2))
        for (mode in 0..2) assertEquals(emptyList<Int>(), upcoming(1, 4, mode, 1))
    }
}
