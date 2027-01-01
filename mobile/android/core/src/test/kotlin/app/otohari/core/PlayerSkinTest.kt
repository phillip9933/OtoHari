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

    @Test fun coverWindowMatchesActualLabelAndUsesEveryEdge() {
        assertEquals(CoverWindow(0f, 0f, 1f, 1f), SkinPreset.Studio.design.coverWindow())
        val tape = SkinPreset.Tape.design.coverWindow()
        assertEquals(1f, tape.width, .00001f)
        assertEquals(12f / 74.6f, tape.height, .00001f)
        assertEquals(.39f * (1f - tape.height), tape.top, .00001f)
        for (preset in SkinPreset.offered) {
            val start = preset.design.copy(zoom = 200, cropX = 0, cropY = 0).coverWindow()
            assertEquals(0f, start.left, .00001f)
            assertEquals(0f, start.top, .00001f)
            for (color in LcdPanel.entries) {
                val finish = preset.design.copy(zoom = 175, cropX = 100, cropY = 100, card = "lcd-" + color.name.lowercase())
                assertEquals(color, finish.lcdCard)
                val end = finish.coverWindow()
                assertEquals(1f, end.left + end.width, .00001f)
                assertEquals(1f, end.top + end.height, .00001f)
                val grid = preset.create(false).withSkin(finish)
                assertEquals(grid, PlayerGrid.decode(grid.encode()))
                assertEquals(grid, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(grid))))
            }
        }
    }

    @Test fun coverWindowUsesTheVisibleApertureWithoutChangingSavedPositions() {
        val edge = SkinPreset.Sleeve.design.copy(cropX = 100, cropY = 100)
        assertEquals(CoverWindow(.5f, 0f, .5f, 1f), edge.coverWindow(.5f))
        assertEquals(CoverWindow(0f, .5f, 1f, .5f), edge.coverWindow(2f))
        assertEquals(CoverWindow(.5f, .75f, .5f, .25f), edge.copy(zoom = 200).coverWindow(2f))
        assertEquals(CoverWindow(.75f, .5f, .25f, .5f), edge.copy(zoom = 200).coverWindow(.5f))
        for (media in listOf("realistic", "cd", "tape")) {
            val label = edge.copy(media = media, zoom = 150)
            assertEquals(label.coverWindow(), label.coverWindow(.25f))
            assertEquals(label.coverWindow(), label.coverWindow(3f))
        }
        for (ratio in listOf(0f, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertEquals(edge.coverWindow(), edge.coverWindow(ratio))
        }
    }

    @Test fun coverDragsIgnoreImmovableAxesAndKeepImplicitPositions() {
        val sleeve = SkinPreset.Sleeve.design
        assertEquals(sleeve.copy(cropX = 100), sleeve.movingCover(.25f, 1f, .5f))
        assertEquals(sleeve.copy(cropY = 0), sleeve.movingCover(1f, -.25f, 2f))
        val tape = SkinPreset.Tape.design.copy(zoom = 150)
        assertEquals(tape.copy(cropX = 0), tape.movingCover(-1f, .00001f))
        assertEquals(tape, tape.movingCover(Float.NaN, 0f))
        assertEquals(tape.copy(cropX = 0, cropY = 100), tape.movingCover(-1f, 1f))
    }

    @Test fun editorWindowMatchesScaledCoverAcrossSizesAndZoom() {
        val openings = listOf("sleeve" to (140 to 280), "sleeve" to (320 to 160), "sleeve" to (145 to 144),
            "meters" to (300 to 120), "tape" to (746 to 120), "realistic" to (155 to 155), "cd" to (245 to 245))
        for ((media, size) in openings) {
            val (width, height) = size
            for (zoom in 100..200 step 5) for (x in listOf(0, 50, 100)) for (y in listOf(0, 39, 100)) {
                val skin = PlayerSkin(media = media, zoom = zoom, cropX = x, cropY = y)
                val window = skin.coverWindow(width.toFloat() / height)
                val side = maxOf(width, height) * zoom / 100f
                assertEquals(width.toFloat(), window.width * side, .001f)
                assertEquals(height.toFloat(), window.height * side, .001f)
                assertEquals((side - width) * x / 100f, window.left * side, .001f)
                assertEquals((side - height) * y / 100f, window.top * side, .001f)
            }
        }
    }

    @Test fun joinedCardIncludesControlsWithoutChangingMembership() {
        val grid = SkinPreset.Studio.create(false)
        val box = requireNotNull(TrackCardBounds.of(grid.tiles))
        assertTrue(requireNotNull(grid.item(PlayerField.Favorite)) in box)
        assertFalse(requireNotNull(grid.item(PlayerField.Playlist)) in box)
        val info = PlayerTile(PlayerField.Quality, box.x, box.y, 3, 2)
        assertTrue(info in box)
        assertFalse(info.copy(x = box.right - 1) in box)
        assertEquals("shortcuts", info.field.skinLayer)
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
        invalid { it.getJSONObject("skin").put("cropX", 101) }
        invalid { it.getJSONObject("skin").put("cropY", -1) }
        invalid { it.getJSONObject("skin").put("cropX", "100") }
        invalid { it.getJSONObject("skin").put("card", "lcd-purple") }
        invalid { it.getJSONObject("skin").put("depth", 3.2) }
        invalid { it.getJSONObject("skin").put("locks", org.json.JSONArray("""["media","media"]""")) }
    }
}
