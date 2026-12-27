package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PlayerSkinTest {
    @Test fun independentPresetsAndLegacyLook() {
        for (wide in listOf(false, true)) {
            val old = PlayerGrid.studio(wide)
            assertNull(PlayerGrid.decode(old.encode())!!.skin)
            assertEquals(3, JSONObject(old.encode()).getInt("version"))
            for (preset in SkinPreset.entries) {
                val grid = preset.create(wide)
                assertEquals(preset.design, grid.skin)
                assertEquals(5, JSONObject(grid.encode()).getInt("version"))
                assertEquals(grid, PlayerGrid.decode(grid.encode()))
                assertEquals(grid, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(grid))))
                val edited = grid.withSkin(preset.design.copy(center = "gold", locks = setOf("controls"),
                    zoom = 153, depth = 1, spin = false, lamp = false))
                assertEquals(edited, PlayerGrid.decode(edited.encode()))
                assertEquals(grid, GridHistory(grid).edit(edited).undo().grid)
                assertEquals(edited.skin, edited.removing(PlayerField.Artwork)!!.skin)
                assertNull(edited.removing(PlayerField.Toggle))
                assertNull(edited.placing(edited.item(PlayerField.Next)!!))
                assertEquals(edited.skin, edited.withBackground("theme")!!.skin)
                assertEquals("gold", edited.skin!!.keyFor(PlayerField.Toggle))
                assertNotEquals(grid, edited)
                val original = old.withSkin(PlayerSkin().restyled(preset.design))
                assertEquals(old.tiles, original.tiles)
                assertEquals(old, original.withSkin(null))
            }
        }
    }
    @Test fun cardGroupMovesAtomicallyAndLockedLayersSurviveRestyling() {
        val initial = SkinPreset.Tape.create(false)
        val moved = requireNotNull(initial.moveLayer("card", -1, 0))
        for (tile in initial.tiles) {
            val after = requireNotNull(moved.item(tile.id))
            assertEquals(if (tile.field.skinLayer == "card") tile.copy(x = tile.x - 1) else tile, after)
        }
        assertNull(moved.moveLayer("card", -1, 0))
        assertNull(initial.moveLayer("card", 0, -1))
        val locked = requireNotNull(initial.skin).copy(locks = setOf("background", "card"))
        assertNull(initial.withSkin(locked).moveLayer("card", -1, 0))
        val restyled = locked.restyled(SkinPreset.Studio.design)
        assertEquals(locked.copy(keys = "silver"), restyled)
        assertEquals(initial, moved.moveLayer("card", 1, 0))
    }

    @Test fun v5LayoutsRetainLegacyMediaAndAmbientStateWhenRestyled() {
        for (wide in listOf(true, false)) {
            val grids = MediaPreset.entries.map { PlayerGrid.deck(wide, it) } + PlayerGrid.fireplace(wide)
            for (grid in grids) {
                val change = grid.withSkin(PlayerSkin().restyled(SkinPreset.Tape.design))
                val saved = requireNotNull(PlayerGrid.decode(change.encode()))
                assertEquals("original", saved.skin?.media)
                assertEquals(grid, saved.withSkin(null))
            }
        }
    }

    @Test fun appleTileBordersSurviveEditingSharingAndSkinRemoval() {
        for (steps in 0..16) {
            val json = JSONObject(SkinPreset.Tape.create(false).encode())
            val row = json.getJSONArray("sections").getJSONObject(0)
            row.put("borderWidth", steps / 2.0).put("backgroundOpacity", 1).put("zIndex", -50)
            val grid = requireNotNull(PlayerGrid.decode(json.toString()))
            val tile = grid.tiles.first()
            assertEquals(steps / 2f, tile.borderDp, 0f)
            assertEquals(1, tile.backgroundOpacity)
            assertEquals(-50, tile.zIndex)
            val edited = requireNotNull(grid.putting(tile.copy(cornerRadius = 48)))
            assertEquals(tile.borderWidth, edited.tiles.first().borderWidth)
            assertEquals(steps / 2.0, JSONObject(edited.encode()).getJSONArray("sections")
                .getJSONObject(0).getDouble("borderWidth"), 0.0)
            assertEquals(edited, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(edited))))
            val legacy = edited.withSkin(null)
            assertEquals(minOf(6, (steps + 1) / 2), legacy.tiles.first().borderWidth)
            assertEquals(legacy, PlayerGrid.decode(legacy.encode()))
            assertEquals(steps / 2f, edited.tiles.first().borderDp, 0f)
        }
    }

    @Test fun borderInputIsStrictByLayoutVersion() {
        val skin = SkinPreset.Tape.create(false)
        for (grid in listOf(skin, PlayerGrid.studio(false), PlayerGrid.fireplace(false))) {
            val invalid = listOf(-0.5, 0.25, 1.75, 8.5, "1.5", true) +
                if (grid.skin == null) listOf(0.5, 7, 8) else emptyList()
            for (width in invalid) {
                val json = JSONObject(grid.encode())
                json.getJSONArray("sections").getJSONObject(0).put("borderWidth", width)
                assertNull("Invalid border width $width", PlayerGrid.decode(json.toString()))
            }
        }
    }

    @Test fun skinSchemaIsStrict() {
        val raw = SkinPreset.Studio.create(false).encode()
        fun invalid(edit: (JSONObject) -> Unit) {
            val obj = JSONObject(raw)
            edit(obj)
            assertNull(PlayerGrid.decode(obj.toString()))
        }
        invalid { it.put("version", 3) }
        invalid { it.remove("skin") }
        invalid { it.getJSONObject("skin").remove("media") }
        invalid { it.getJSONObject("skin").put("url", "hello") }
        invalid { it.getJSONObject("skin").put("media", "unknown") }
        invalid { it.getJSONObject("skin").put("lamp", "false") }
        invalid { it.getJSONObject("skin").put("zoom", 201) }
        invalid { it.getJSONObject("skin").put("depth", 3.2) }
        invalid { it.getJSONObject("skin").put("locks", org.json.JSONArray("""["media","media"]""")) }
    }
}
