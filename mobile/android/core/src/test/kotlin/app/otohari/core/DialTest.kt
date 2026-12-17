package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class DialTest {
    @Test fun relativeTurnsWrapClampAndReanchorAtCentre() {
        val dial = Dial(.8)
        assertEquals(.8, dial.turn(0.0, -10.0), .0001)
        assertEquals(1.0, dial.turn(10.0, 0.0), .0001)
        assertEquals(2.0 / 3, dial.turn(0.0, -10.0), .0001)
        dial.turn(0.0, 0.0)
        val before = dial.turn(1.0, 10.0)
        assertEquals(2.0 / 3, before, .0001)
        assertTrue(dial.turn(-1.0, 10.0) in (before+.03)..(before+.05))
    }

    @Test fun dialsFitShareCodeAndRejectMalformedControls() {
        for (wide in listOf(false, true)) {
            val grid = PlayerGrid.dials(wide)
            assertEquals(grid.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
            val volume = grid.item(PlayerField.Volume)!!
            assertEquals("listening-room", volume.knobStyle)
            assertNull(grid.putting(volume.copy(knobSize = 513)))
            assertNull(PlayerGrid.decode(grid.encode().replace("listening-room", "invalid")))
            assertNull(PlayerGrid.decode(grid.encode().replace("player-volume", "player-album")))
            val seek = grid.item(PlayerField.Seek)!!.copy(timeline = TimelineOptions(SeekStyle.Waveform))
            assertFalse(grid.putting(seek)!!.usesWaveform)
            val slider = grid.putting(seek.copy(rotary = false))!!
            assertTrue(slider.usesWaveform)
            assertEquals(slider.tiles, PlayerGrid.decode(slider.encode())!!.tiles)
        }
    }
}
