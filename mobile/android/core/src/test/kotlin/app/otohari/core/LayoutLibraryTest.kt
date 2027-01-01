package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class LayoutLibraryTest {
    @Test fun shortcutChangesKeepLayoutAndRespectLocks() {
        val original = SkinPreset.Studio.create(false)
        val slot = requireNotNull(original.item(PlayerField.Lyrics))
        val swapped = requireNotNull(original.changingShortcut(PlayerField.Lyrics, PlayerField.Queue))
        assertEquals(slot.x, swapped.item(PlayerField.Queue)?.x)
        assertEquals(original, swapped.changingShortcut(PlayerField.Queue, PlayerField.Lyrics))
        val changed = requireNotNull(original.changingShortcut(PlayerField.Lyrics, PlayerField.Download))
        assertNull(changed.item(PlayerField.Lyrics))
        assertEquals(slot.w, changed.item(PlayerField.Download)?.w)
        assertEquals(original.skin, changed.skin)
        assertNull(original.changingShortcut(PlayerField.Toggle, PlayerField.Sleep))
        assertNull(original.changingShortcut(PlayerField.Lyrics, PlayerField.More))
        val locked = original.withSkin(requireNotNull(original.skin).copy(locks = setOf("shortcuts")))
        assertNull(locked.changingShortcut(PlayerField.Lyrics, PlayerField.Favorite))
        assertEquals(changed, DeviceLayout.read(DeviceLayout.encode(changed)))
    }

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

    @Test fun headingsSurviveEditingAndCodeSharing() {
        val title = "🎵".repeat(32)
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-up-next","title":"$title","preview":true,"grid":{"x":0,"y":0,"w":25,"h":12}},
            {"id":"player-toggle","title":"Music","showLabel":true,"labelName":" Listen ","preview":true,"grid":{"x":10,"y":15,"w":10,"h":6}}]}"""
        val grid = requireNotNull(PlayerGrid.decode(raw))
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
            assertEquals(listOf("Starter", "Studio 33", "Tape deck", "Cassette recorder", "Studio CD deck",
                "Clear lid CD deck", "Portable CD player", "Record player", "Halo turntable", "Fireplace"),
                built.map { it.name })
            assertEquals(PlayerGrid.classicRecord(profile.wide), built.single { it.id == "preset:Record player" }.grid)
            assertEquals(PlayerGrid.deck(profile.wide, MediaPreset.Halo), built.single { it.id == "preset:Halo turntable" }.grid)
            assertEquals(listOf("Studio 33", "Tape deck"), built.filter { it.grid.skin != null }.map { it.name })
            assertNotNull(built.single { it.name == "Portable CD player" })
            val active = built.single { it.name == "Studio 33" }.grid
            assertEquals(built, LayoutChoice.local(profile, mapOf(profile to active), emptyList()))
            assertEquals(listOf(2, 2, 3, 3), LayoutCategory.entries.map { k -> built.count { it.category == k } })
            var shelf = requireNotNull(LayoutShelf.read(null))
            for (item in built) {
                val copy = requireNotNull(LayoutChoice.saved(item.name, profile, item.grid))
                val data = requireNotNull(shelf.adding(copy)) { item.name }
                shelf = requireNotNull(LayoutShelf.read(data))
                assertEquals(item.grid.tiles, shelf.copies.single { it.id == copy.id }.grid.tiles)
                assertNull(shelf.adding(copy))
            }
            assertEquals(built.size, shelf.copies.size)
        }
    }

    @Test fun portraitRecordPlayersUseTheCommunityWalnutAndReleasedHalo() {
        val library = LayoutChoice.builtIns(LayoutTarget.PhonePortrait)
        val walnut = library.single { it.name == "Record player" }.grid
        val deck = requireNotNull(walnut.item(PlayerField.Artwork))
        assertEquals(PlayerFinish.Walnut, deck.playerFinish)
        assertEquals("walnut", deck.artwork.finish)
        assertTrue(deck.finishLinked)
        assertTrue(deck.artwork.classicWalnut)
        assertTrue(deck.artwork.fullRecord)
        assertEquals("classic", deck.artwork.armDesign)
        assertEquals(walnut, PlayerGrid.decode(walnut.encode()))
        assertTrue(walnut.tiles.filter { it.field.button }.all { it.keyStyle(deck.artwork) == DeckKeyStyle.Push })
        val label = deck.copy(artwork = deck.artwork.copy(recordCoverage = "label"))
        val edited = requireNotNull(walnut.putting(label))
        assertFalse(label.artwork.fullRecord)
        assertTrue(label.artwork.classicWalnut)
        assertEquals(edited, PlayerGrid.decode(edited.encode()))
        assertFalse(deck.extendingFinish(false).finishLinked)
        assertFalse(PlayerGrid.deck(false, MediaPreset.Turntable).item(PlayerField.Artwork)!!.artwork.classicWalnut)
        assertFalse(PlayerGrid.record(false, false).item(PlayerField.Artwork)!!.artwork.classicWalnut)
        assertFalse(PlayerGrid.studio(false).item(PlayerField.Artwork)!!.artwork.classicWalnut)
        assertFalse(deck.artwork.copy(deckDesign = null).classicWalnut)
        assertFalse(deck.artwork.copy(deckDesign = "halo").classicWalnut)
        assertEquals(listOf(0, 0, 30, 22), listOf(deck.x, deck.y, deck.w, deck.h))
        assertTrue(walnut.tiles.none { it.field.button && it.y < deck.h })
        assertEquals(29, walnut.item(PlayerField.Rating)?.y)
        assertEquals(true, walnut.item(PlayerField.Volume)?.rotary)

        val halo = library.single { it.name == "Halo turntable" }.grid
        val ring = requireNotNull(halo.item(PlayerField.Artwork))
        assertEquals(PlayerFinish.Graphite, ring.playerFinish)
        assertEquals("graphite", ring.artwork.finish)
        assertTrue(ring.artwork.halo)
        assertEquals(40, ring.h)
        assertEquals(listOf(PlayerField.Close, PlayerField.Lyrics, PlayerField.Queue, PlayerField.Output, PlayerField.More),
            halo.tiles.filter { it.field.button && it.y == 0 }.sortedBy { it.x }.map { it.field })
    }

    @Test fun hiddenDesignsRemainAvailableAsActivePlayersAndSavedCopies() {
        for (target in LayoutTarget.entries) {
            val wide = target.wide
            val hidden = listOf(SkinPreset.Sleeve.create(wide), PlayerGrid.starter(wide, focus = true),
                PlayerGrid.dials(wide), PlayerGrid.separateKeys(wide),
                PlayerGrid.record(wide, false), PlayerGrid.record(wide, true)) +
                listOf(MediaPreset.Turntable, MediaPreset.Cassette, MediaPreset.Portable, MediaPreset.Pocket).map { PlayerGrid.deck(wide, it) }
            hidden.forEachIndexed { i, grid ->
                val saved = requireNotNull(LayoutChoice.saved("Custom $i", target, grid))
                val data = requireNotNull(requireNotNull(LayoutShelf.read(null)).adding(saved))
                val copies = requireNotNull(LayoutShelf.read(data)).copies
                val local = LayoutChoice.local(target, mapOf(target to grid), copies)
                assertEquals(grid, local.single { it.id == "active" }.grid)
                assertEquals(grid, local.single { it.id == saved.id }.grid)
                assertFalse(local.any { it.id.startsWith("preset:") && it.grid == grid })
            }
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
