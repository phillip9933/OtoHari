package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class TimelineTest {
    @Test fun styleAndTimeOptionsSurviveGridAndCodeSharing() {
        for (style in SeekStyle.entries) {
            val grid = PlayerGrid.starter(true)
            val bar = TimelineOptions(style, false, true, true)
            val updated = grid.putting(grid.item(PlayerField.Timeline)!!.copy(timeline = bar))!!
            assertEquals(bar, TimelineOptions.restore(bar.key))
            assertEquals(updated.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(updated)!!)?.tiles)
            assertNull(PlayerGrid.decode(updated.encode().replace("\"showRemaining\":true", "\"showRemaining\":1")))
            assertNull(PlayerGrid.decode(updated.encode().replace("\"seekStyle\":\"${style.key}\"", "\"seekStyle\":\"other\"")))
            assertNull(grid.putting(grid.item(PlayerField.Title)!!.copy(timeline = bar)))
        }
    }

    @Test fun labelsAreOptionalAndBounded() {
        assertEquals("1:12 / 3:20", TimelineOptions().stamp(72000, 200000))
        val remaining = TimelineOptions(showElapsed = false, showDuration = false, showRemaining = true)
        assertEquals("−0:00", remaining.stamp(26000, 25000))
        assertEquals("−1:00", remaining.stamp(10000, 70000))
        assertEquals("–:––", remaining.stamp(10000, -1))
        assertEquals("", remaining.copy(showRemaining = false).stamp(0, 0))
        assertEquals(TimelineOptions(), TimelineOptions.restore("waveform/yes/true/true"))
    }
}
