package app.otohari.listening

import app.otohari.core.LyricsMode
import org.junit.Assert.*
import org.junit.Test

class LyricPanelTest {
    @Test fun artworkCanBeRestoredAndResizingNeverTrapsTheReader() {
        val panel = LyricPanel(LyricsMode.Artwork, true)
        var sheets = 0
        panel.toggle { sheets++ }
        assertEquals(1, sheets)
        assertFalse(panel.open)
        panel.measure(420, 350)
        panel.toggle { sheets++ }
        assertTrue(panel.open)
        panel.toggle { sheets++ }
        assertFalse(panel.open)
        panel.toggle { sheets++ }
        panel.measure(420, 112)
        assertFalse(panel.open)
        panel.toggle { sheets++ }
        assertEquals(2, sheets)
        panel.measure(420, 350)
        assertFalse(panel.open)
    }

    @Test fun fullScreenPreferenceWinsEvenWhenThereIsRoom() {
        val panel = LyricPanel(LyricsMode.Sheet, false)
        panel.measure(425, 425)
        var launched = false
        panel.toggle { launched = true }
        assertTrue(launched)
        assertFalse(panel.open)
    }
}
