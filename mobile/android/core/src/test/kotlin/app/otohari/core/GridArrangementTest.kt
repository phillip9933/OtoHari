package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class GridArrangementTest {
    @Test fun pickAcrossSectionsAndMoveOnlyTheSelectedTiles() {
        val grid = requireNotNull(PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-title","title":"","preview":true,"grid":{"x":3,"y":3,"w":10,"h":3}},
            {"id":"player-text-2","title":"","preview":true,"grid":{"x":3,"y":6,"w":10,"h":4},"template":"{album}"},
            {"id":"player-text-5","title":"","preview":true,"grid":{"x":14,"y":6,"w":13,"h":4},"template":"{artist}"}]}"""))
        val pick = setOf("player-title", "player-text-2")
        val styled = grid.withLcd(LcdPanel.Green, pick)
        assertEquals(styled, PlayerGrid.decode(styled.encode()))
        assertEquals(grid, styled.withLcd(null, pick))
        assertEquals(grid, GridHistory(grid).edit(styled).undo().grid)
        assertEquals(grid.item("player-text-5"), styled.item("player-text-5"))
        val lit = styled.tiles.filter { it.lcd == LcdPanel.Green }
        assertEquals(pick, lit.map { it.id }.toSet())
        assertFalse(lcdEdges(lit).any { it.y == 6 && it.bottom == 6 })
        val moved = requireNotNull(styled.moveItems(pick, 1, 0))
        assertEquals(styled, moved.moveItems(pick, -1, 0))
        assertEquals(styled.item("player-text-5"), moved.item("player-text-5"))
        assertEquals(4, moved.item("player-text-2")?.x)
        assertEquals(4, moved.item(PlayerField.Title)?.x)
        assertNull(styled.moveItems(pick, 2, 0)) // second tile collides
        assertNull(styled.moveItems(pick, 0, -4))
        assertNull(styled.moveItems(pick + "missing", 1, 0))
        val left = styled.selectionAlignments(pick).toMap().getValue("Left edge")
        assertEquals(0, left.item(PlayerField.Title)?.x)
        assertEquals(0, left.item("player-text-2")?.x)
        assertNull(left.skin)
    }

    @Test fun selectAllRespectsLocksAndSkipsIncompatibleTiles() {
        val initial = SkinPreset.Studio.create(false)
        val grid = initial.withSkin(initial.skin!!.copy(locks = setOf("controls")))
        val all = grid.tiles.map { it.id }.toSet()
        val next = grid.styleItems(all) { it.copy(cornerRadius = 9) }
        assertEquals(grid.transportKeys, next.transportKeys)
        assertEquals(9, next.item(PlayerField.Title)?.cornerRadius)
        assertNull(grid.moveItems(setOf(PlayerField.Previous.id, PlayerField.Title.id), 0, 1))
        val lcd = grid.withLcd(LcdPanel.Cyan, all)
        assertEquals(grid.withLcd(LcdPanel.Cyan), lcd)
        assertEquals(LcdPanel.Cyan, lcd.item(PlayerField.Timeline)?.lcd)
        assertEquals(grid.item(PlayerField.Artwork), lcd.item(PlayerField.Artwork))
        assertEquals(grid.item(PlayerField.Favorite), lcd.item(PlayerField.Favorite))
        assertEquals(grid.skin, lcd.skin)
        assertEquals(lcd, PlayerGrid.decode(lcd.encode()))
    }

    @Test fun fillStaysBetweenArtworkAndFavoriteAndPreservesAppearance() {
        for (wide in listOf(false, true)) {
            val grid = SkinPreset.Studio.create(wide)
            val title = requireNotNull(grid.item(PlayerField.Title))
            val options = grid.itemAlignments(title).toMap()
            val fit = requireNotNull(options["Fill available width"])
            assertEquals(title.copy(x = if (wide) 16 else 0, w = title.w + 1), fit)
            assertEquals(grid.item(PlayerField.Favorite)?.x, fit.x + fit.w)
            assertTrue(options.values.all { grid.accepts(it) && it != title })
            assertFalse("Right edge" in options)
            assertFalse("Fill available width" in grid.itemAlignments(fit).toMap())
            assertTrue(grid.itemAlignments(grid.item(PlayerField.Toggle)!!).isEmpty())
            assertTrue(grid.withSkin(grid.skin!!.copy(locks = setOf("card"))).itemAlignments(title).isEmpty())
        }
    }

    @Test fun groupEdgesPreserveOffsetsAndUndoIsAtomic() {
        val grid = SkinPreset.Tape.create(false)
        val options = grid.groupAlignments("card").toMap()
        assertEquals(setOf("Left edge", "Right edge"), options.keys)
        val moved = options.getValue("Right edge")
        assertEquals(grid.moveLayer("card", 1, 0), moved)
        assertEquals(grid, moved.groupAlignments("card").toMap()["Center horizontally"])
        assertEquals(grid, GridHistory(grid).edit(moved).undo().grid)
        assertTrue(grid.withSkin(grid.skin!!.copy(locks = setOf("card"))).groupAlignments("card").isEmpty())
        assertTrue(grid.groupAlignments("background").isEmpty())
    }
}
