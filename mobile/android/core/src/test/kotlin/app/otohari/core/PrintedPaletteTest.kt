package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class PrintedPaletteTest {
    @Test fun preservesAllTrackInksAndContrast() {
        for (page in ThemePreset.entries.mapNotNull { it.colors }) {
            val paper = page.printedPaper
            val row = page.copy(canvas = paper, surface = paper)
            assertEquals(page.dark, row.dark)
            assertTrue(row.readable)
        }
        val dark = ThemePreset.Dark.resolve(true)
        assertNotEquals(dark.surface, dark.printedPaper)
        val light = ThemePreset.Light.resolve(false)
        assertNotEquals(light.surface, light.printedPaper)
    }

    @Test fun keepsOriginalWhenNoTintHasEnoughContrast() {
        val narrow = Palette(0, 0x767676, 0xffffff, 0xffffff, 0xffffff)
        assertTrue(narrow.readable)
        assertEquals(narrow.surface, narrow.printedPaper)
    }
}
