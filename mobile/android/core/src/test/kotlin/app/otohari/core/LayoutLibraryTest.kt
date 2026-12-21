package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class LayoutLibraryTest {
    @Test fun crackleFollowsOnlyLocalMusicAtTheChosenVolume() {
        val original = requireNotNull(PlayerGrid.fireplace(true).item(PlayerField.Fireplace))
        assertEquals(0f, original.fireplaceVolume(true, 100), 0f)
        val fire = original.copy(crackle = true)
        assertEquals(.22f, fire.fireplaceVolume(true, 100), .0001f)
        assertEquals(.055f, fire.fireplaceVolume(true, 25), .0001f)
        assertEquals(0f, fire.fireplaceVolume(false, 100), 0f)
        assertEquals(0f, fire.copy(still = true).fireplaceVolume(true, 100), 0f)
        for (level in listOf(null, -1, 0, 101)) assertEquals(0f, fire.fireplaceVolume(true, level), 0f)
    }

    @Test fun earlierHeadingsSurviveEditingAndCodeSharing() {
        val title = "🎵".repeat(32)
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-up-next","title":"$title","preview":true,"grid":{"x":0,"y":0,"w":25,"h":12}},
            {"id":"player-toggle","title":"Music","showLabel":true,"labelName":" Listen ","preview":true,"grid":{"x":10,"y":15,"w":10,"h":6}}]}"""
        val row = org.json.JSONObject().put("name", org.json.JSONObject.NULL).put("layout", raw)
        val page = org.json.JSONObject().put("entries", org.json.JSONArray().put(row)).put("more", false)
        val grid = EarlierLayouts.page(page.toString(), LayoutTarget.PhonePortrait, 0).choices.single().grid
        val next = grid.item(PlayerField.UpNext)!!
        assertEquals(title, next.displayTitle)
        assertNull(next.heading)
        val toggle = grid.item(PlayerField.Toggle)!!
        assertEquals("Music", toggle.heading)
        assertEquals("Listen", toggle.buttonLabel)
        val changed = toggle.copy(appearance = toggle.appearance.copy(labelName = " "))
        assertEquals("Music", changed.buttonLabel)
        assertNull(changed.heading)
        val edited = grid.putting(changed)!!
        assertEquals(edited.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(edited)!!)!!.tiles)
        assertNull(PlayerGrid.decode(raw.replace(title, title + "x")))
        assertNull(PlayerGrid.decode(raw.replace("\"Music\"", "false")))
    }

    @Test fun earlierBoardsPreviewWithoutDroppingUnsupportedTiles() {
        val grid = PlayerGrid.record(true, halo = false)
        fun row(name: String?, raw: String) = org.json.JSONObject().put("name", name ?: org.json.JSONObject.NULL).put("layout", raw)
        val entries = org.json.JSONArray().put(row(null, grid.encode())).put(row("Jazz", grid.encode()))
            .put(row("Newer", grid.encode().replace("player-artwork", "player-unknown"))).put(org.json.JSONObject.NULL)
        val page = org.json.JSONObject().put("entries", entries).put("more", true).toString()
        val result = EarlierLayouts.page(page, LayoutTarget.TabletLandscape, 0)
        assertEquals(listOf("Current in 1.8", "Jazz"), result.choices.map { it.name })
        assertEquals(2, result.skipped)
        assertEquals(4, result.next)
        for (choice in result.choices) {
            assertEquals(grid.tiles, choice.grid.tiles)
            assertEquals(LayoutTarget.PhoneLandscape, choice.target)
            assertTrue(choice.label(LayoutTarget.TabletLandscape).contains("Scaled"))
            assertFalse(choice.removable)
        }
        assertThrows(IllegalArgumentException::class.java) { EarlierLayouts.page(page, LayoutTarget.TV, 0) }
        assertEquals(1, EarlierLayouts.page(page, LayoutTarget.PhoneLandscape, 4).choices.size)
        assertNull(EarlierLayouts.page("""{"entries":[],"more":false}""", LayoutTarget.PhonePortrait, 0).next)
    }

    @Test fun seasonalWidgetsRespectLocalMonthAndRoundTripWithoutChangingOldLayouts() {
        for (month in 1..12) {
            assertEquals(month == 12, Decorations.December.visible(month))
            assertTrue(Decorations.Always.visible(month))
            assertFalse(Decorations.Off.visible(month))
        }
        for (wide in listOf(false, true)) {
            val original = PlayerGrid.starter(wide)
            assertTrue(original.encode().contains("\"version\":3"))
            val backdrop = requireNotNull(original.free(PlayerField.Fireplace))
            assertEquals(PlayerTile(PlayerField.Fireplace, 0, 0, 30, 40), backdrop)
            assertTrue(original.accepts(backdrop))
            assertFalse(backdrop.copy(hands = ClockHands.Sword).valid)
            val grid = PlayerGrid.fireplace(wide)
            val clock = requireNotNull(grid.item(PlayerField.Clock))
            assertFalse(clock.copy(crackle = true).valid)
            assertFalse(clock.field.button)
            assertFalse(grid.needsToggle)
            assertTrue(grid.immersive)
            val bare = grid.tiles.filterNot { it.field == PlayerField.Fireplace }.fold(grid) { scene, tile ->
                requireNotNull(scene.removing(tile.field))
            }
            val restored = requireNotNull(PlayerGrid.decode(bare.encode()))
            assertTrue(restored.immersive)
            assertFalse(restored.needsToggle)
            assertFalse(requireNotNull(restored.putting(backdrop.copy(padding = 4))).immersive)
            assertFalse(requireNotNull(grid.putting(backdrop.copy(h = 20))).immersive)
            assertNull(PlayerGrid.decode(grid.encode().replace("\"version\":4", "\"version\":3")))
            for (face in ClockFace.entries) {
                val changed = requireNotNull(grid.putting(clock.copy(clockFace = face, hands = ClockHands.Sword,
                    seconds = true, clockFormat = ClockFormat.TwentyFour)))
                val custom = requireNotNull(changed.putting(backdrop.copy(decorations = Decorations.Always, still = false, crackle = true)))
                assertEquals(custom.tiles, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(custom)))?.tiles)
                assertNull(PlayerGrid.decode(custom.encode().replace("\"always\"", "\"sometimes\"")))
            }
        }
    }

    @Test fun everyTargetCanBrowseAndSaveAllPresetTypesOffline() {
        for (profile in LayoutTarget.entries) {
            val built = LayoutChoice.builtIns(profile)
            assertEquals(16, built.map { it.id }.distinct().size)
            assertEquals(PlayerGrid.record(profile.wide, false).tiles, built.single { it.id == "preset:Record player" }.grid.tiles)
            assertEquals(PlayerGrid.record(profile.wide, true).tiles, built.single { it.id == "preset:Halo turntable" }.grid.tiles)
            assertEquals(listOf(5, 4, 4, 3), LayoutCategory.entries.map { k -> built.count { it.category == k } })
            var shelf = requireNotNull(LayoutShelf.read(null))
            for (item in built) {
                val copy = requireNotNull(LayoutChoice.saved(item.name, profile, item.grid))
                val data = requireNotNull(shelf.adding(copy)) { item.name }
                shelf = requireNotNull(LayoutShelf.read(data))
                assertEquals(item.grid.tiles, shelf.copies.single { it.id == copy.id }.grid.tiles)
                assertNull(shelf.adding(copy))
            }
            assertEquals(16, shelf.copies.size)
        }
    }

    @Test fun scaledPreviewAndUndoDoNotChangeTheActiveLayout() {
        val phone = LayoutTarget.PhoneLandscape
        val grid = PlayerGrid.dials(true)
        val active = mapOf(phone to grid)
        val copy = requireNotNull(LayoutChoice.saved(" Deck ", phone, PlayerGrid.record(true, true)))
        val local = LayoutChoice.local(LayoutTarget.TV, active, listOf(copy))
        assertEquals("Deck", local[1].name)
        assertTrue(local[1].label(LayoutTarget.TV).contains("Scaled from Phone landscape"))
        val draft = GridHistory(grid).edit(local[1].grid)
        assertEquals(grid.tiles, draft.undo().grid.tiles)
        assertEquals(grid.tiles, active.getValue(phone).tiles)
        assertFalse(LayoutChoice.local(LayoutTarget.TabletPortrait, active, listOf(copy)).any { it.removable })
    }

    @Test fun futureEntriesSurviveSaveAndDelete() {
        val shelf = requireNotNull(LayoutShelf.read("""{"future":{"version":9,"data":"keep"}}"""))
        val grid = PlayerGrid.starter(false)
        assertNull(LayoutChoice.saved(" ", LayoutTarget.PhonePortrait, grid))
        assertNull(LayoutShelf.read("invalid"))
        val item = requireNotNull(LayoutChoice.saved("Morning", LayoutTarget.PhonePortrait, grid))
        val next = requireNotNull(LayoutShelf.read(requireNotNull(shelf.adding(item))))
        assertNull(next.removing("future"))
        assertTrue(requireNotNull(next.removing(item.id)).contains("keep"))
    }
}
