package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class StereoVuTest {
    @Test fun meterIsOptionalNoninteractiveAndFitsBesideOtherWidgets() {
        val field = PlayerField.Vu
        assertEquals("player-vu", field.id)
        assertFalse(field.button || field.ambient || field.adjustable || field.metadata)
        assertEquals("shortcuts", field.skinLayer)
        val standard = PlayerGrid.starter(false)
        assertNull(standard.item(field))
        val bare = standard.tiles.drop(1).fold(standard) { grid, tile -> requireNotNull(grid.removing(tile.id)) }
        val entry = requireNotNull(bare.suggestedItem(field))
        assertEquals(18 to 6, entry.w to entry.h)
        assertFalse(requireNotNull(bare.adding(entry)).canAdd(field))
        assertFalse(bare.withSkin(PlayerSkin(locks = setOf("shortcuts"))).canAdd(field))
        assertNull(PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":2,"sections":[{"id":"player-vu","title":"","preview":true,"grid":{"x":0,"y":0,"w":9,"h":3}}]}"""))
    }

    @Test fun meterSharesWithoutChangingLayoutVersionOrOtherTiles() {
        val base = PlayerGrid.fireplace(false)
        val grid = requireNotNull(base.removing(PlayerField.Fireplace)?.removing(PlayerField.Clock))
        for ((version, before) in listOf(3 to grid, 4 to base, 5 to grid.withSkin(PlayerSkin(media = "spectrum")))) {
            val item = requireNotNull(before.suggestedItem(PlayerField.Vu))
            val after = requireNotNull(before.adding(item))
            val raw = after.encode()
            assertEquals(version, JSONObject(raw).getInt("version"))
            val saved = requireNotNull(PlayerGrid.decode(raw))
            assertEquals(item, saved.item(PlayerField.Vu))
            assertEquals(before, saved.removing(PlayerField.Vu))
        }
    }
}
