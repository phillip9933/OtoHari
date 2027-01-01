package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class LcdPanelTest {
    @Test fun completeCardSharesOneFinishPartialSelectionOnlyTouchesItsOwnPanels() {
        for (wide in listOf(false, true)) {
            val original = SkinPreset.Studio.create(wide)
            val ids = original.tiles.map { it.id }.toSet()
            val text = ids - PlayerField.Favorite.id
            assertNull(original.selectedCard(text))
            val partial = original.styleDisplay(text, LcdPanel.Amber)
            assertEquals(original.skin, partial.skin)
            assertEquals(original, partial.styleDisplay(text, null))
            val full = partial.styleDisplay(ids, LcdPanel.Green)
            assertEquals(LcdPanel.Green, full.skin?.lcdCard)
            assertTrue(full.item(PlayerField.Favorite)!! in full.selectedCard(ids)!!)
            assertTrue(full.tiles.none { it.lcd != null })
            assertEquals(full, PlayerGrid.decode(full.encode()))
            assertEquals(partial, GridHistory(partial).edit(full).undo().grid)
            val locked = original.withSkin(original.skin!!.copy(locks = setOf("card")))
            assertNull(locked.selectedCard(ids))
            assertEquals(locked, locked.styleDisplay(ids, LcdPanel.Green))
            val legacy = PlayerGrid.record(wide, false)
            assertNull(legacy.styleDisplay(legacy.tiles.map { it.id }.toSet(), LcdPanel.Cyan).skin)
        }
    }

    @Test fun connectedEdgesHandleStepsHolesAndDifferentColors() {
        val a = PlayerTile(PlayerField.Title, 0, 0, 4, 2)
        val b = PlayerTile(PlayerField.Artist, 1, 2, 2, 1)
        val step = lcdEdges(listOf(a, b))
        assertEquals(14, step.size)
        assertFalse(step.any { it.y == 2 && it.bottom == 2 && it.x in 1..2 })
        assertTrue(step.any { it.y == 2 && it.bottom == 2 && it.x == 3 })
        val ring = listOf(a, b.copy(x = 0, w = 1), b.copy(x = 3, w = 1), a.copy(y = 3))
        assertEquals(24, lcdEdges(ring).size)
        assertEquals(12, lcdEdges(listOf(a)).size)
    }
    @Test fun facesAreOptInAndReversible() {
        for (wide in listOf(false, true)) {
            val original = PlayerGrid.studio(wide)
            assertFalse(original.encode().contains("lcdPanel"))
            for (tint in LcdPanel.entries) {
                val next = original.withLcd(tint)
                assertEquals(tint, next.item(PlayerField.Title)!!.lcd)
                assertEquals(next, PlayerGrid.decode(next.encode()))
                assertEquals(original, next.withLcd(null))
                assertEquals(original, GridHistory(original).edit(next).undo().grid)
                assertNull(PlayerGrid.decode(next.encode().replace(tint.name.lowercase(), "bogus")))
                assertTrue(next.tiles.filter { it.field.progress }.all { it.lcdFace().timeline.style == SeekStyle.Lcd })
                assertFalse(TileAppearance(lcdPanel = tint).valid(PlayerField.Artwork))
            }
            val locked = original.withSkin(PlayerSkin(locks = setOf("card")))
            assertEquals(locked.item(PlayerField.Title), locked.withLcd(LcdPanel.Amber).item(PlayerField.Title))
        }
    }
}
