package app.otohari.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class DownbeatTest {
    private fun pattern(start: Int, spacing: Int = 50, phase: Int = 0) =
        FloatArray(800) { .055f }.apply {
            for ((n,i) in (start until size step spacing).withIndex())
                this[i] = if (n % 4 == phase) .76f else .38f
        }

    @Test fun overlapsRespectAccentsAndCap() {
        val a = pattern(17)
        assertEquals(3920, BarAlignment.overlap(a, pattern(9), 4100))
        assertEquals(1920, BarAlignment.overlap(a, pattern(9), 3900))
        assertEquals(0, BarAlignment.overlap(a, pattern(9), 1919))
        assertEquals(2420, BarAlignment.overlap(a, pattern(9, phase = 1), 4100))
    }

    @Test fun driftUnclearMetreDropoutsOrBadSamplesFallBack() {
        for (b in listOf(pattern(9, 52, 1), pattern(9, phase = -1), pattern(9).apply { this[209] = .05f },
            pattern(9).apply { this[209] = Float.NaN }, FloatArray(800), null)) {
            assertEquals(0, BarAlignment.overlap(pattern(17), b, 4100))
        }
    }
}
