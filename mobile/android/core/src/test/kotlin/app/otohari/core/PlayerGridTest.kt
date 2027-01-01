package app.otohari.core

import org.junit.Assert.*
import org.junit.Test

class PlayerGridTest {
    @Test fun studioUsesEditableSharedTilesAndOneUndoStep() {
        for (wide in listOf(false, true)) {
            val grid = PlayerGrid.studio(wide)
            assertFalse(grid.needsToggle)
            assertEquals(3, grid.transportKeys.size)
            val next = grid.skin(PlayerFinish.Graphite, DeckKeyFinish.Gold, text = InfoStyle.Engraved)
            assertEquals(next, PlayerGrid.decode(next.encode()))
            assertTrue(next.transportKeys.all { it.buttonFinish == DeckKeyFinish.Gold })
            assertTrue(next.item(PlayerField.Artwork)!!.finishLinked)
            assertEquals(grid.item(PlayerField.More), next.item(PlayerField.More))
            assertEquals(grid, GridHistory(grid).edit(next).undo().grid)
        }
    }

    @Test fun fullDeckHousingLeavesTransportAndQueueClear() {
        for (preset in MediaPreset.entries) for (wide in listOf(false, true)) {
            val grid = PlayerGrid.deck(wide, preset)
            if (preset == MediaPreset.Turntable) {
                assertNull(grid.deckWindow)
                continue
            }
            val window = requireNotNull(grid.deckWindow) { preset.title }
            val toggle = requireNotNull(grid.item(PlayerField.Toggle))
            assertTrue(window.bottom <= toggle.y || window.right <= toggle.x)
            if (wide) assertTrue(window.right <= requireNotNull(grid.item(PlayerField.QueuePanel)).x)
            assertEquals(preset.design.vertical, window.vertical)
            assertEquals(preset != MediaPreset.Halo, window.cropped)
        }
    }

    @Test fun captionFieldPickerReplacesASelectionWithoutSplittingUnicodeOrTruncatingTokens() {
        val sample = "🎶 A\nB!"
        assertEquals("🎶 {artist}!", CaptionField.Artist.insert(sample, 6, 3))
        assertEquals("🎶{position} A\nB!", CaptionField.Position.insert(sample, 2, 2))
        assertNull(CaptionField.Album.insert(sample, 1, 1))
        assertNull(CaptionField.Title.insert(sample, -1, 0))
        assertNull(CaptionField.Title.insert(sample, 1, 99))
        val full = "🎵".repeat(256)
        assertNull(CaptionField.Count.insert(full, 0, 0))
        assertNull(CaptionField.Artist.insert(full, 0, 6))
        assertEquals("{artist}" + full.drop(8), CaptionField.Artist.insert(full, 0, 8))
        val template = CaptionField.entries.joinToString(" / ") { it.token }
        val tile = PlayerTile(PlayerField.Text, 0, 0, 30, 4, template = template)
        assertEquals("One / Two / Three / 1:24 / 3:42 / 2:18 / 4 / 12+",
            tile.caption("One", "Two", "Three", 3, 12, 84000, 222000, true))
    }

    @Test fun repeatedTextKeepsItsIdentityAndRendersAllShippingTimeTokens() {
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-text-12","title":"","preview":true,"grid":{"x":0,"y":0,"w":15,"h":4},"maxLines":0,"reserveLines":true,"template":"{title} {elapsed}/{duration} −{remaining} {unknown}"},
{"id":"player-text","title":"","preview":true,"grid":{"x":15,"y":0,"w":15,"h":4}},
{"id":"player-text-2","title":"","preview":true,"grid":{"x":0,"y":4,"w":15,"h":4},"template":"{position}/{count}"}]}"""
        val grid = requireNotNull(PlayerGrid.decode(raw))
        val top = requireNotNull(grid.item("player-text-12"))
        assertEquals("{duration} 1:24/3:42 −2:18 {unknown}", top.caption("{duration}", "B", "C", 1, 4, 84000, 222000))
        assertEquals("A 0:00/–:–– −–:–– {unknown}", top.caption("A", "B", "C", 1, 4))
        assertEquals("A · B", grid.item("player-text")?.caption("A", "B", "C", 1, 4))
        assertEquals(0, top.maxLines)
        assertEquals(0, grid.item("player-text")?.maxLines)
        assertNull(grid.putting(top.copy(maxLines = -1)))
        assertNull(grid.putting(top.copy(maxLines = 9)))
        assertEquals("player-text-3", grid.free(PlayerField.Text)?.id)
        assertNull(grid.adding(top))
        val swapped = requireNotNull(grid.placing(top.copy(x = 15)))
        assertEquals(0, swapped.item("player-text")?.x)
        assertEquals(15, swapped.item(top.id)?.x)
        val gap = requireNotNull(swapped.removing("player-text-2"))
        val next = requireNotNull(gap.suggestedItem(PlayerField.Text))
        assertEquals("player-text-2", next.id)
        val saved = requireNotNull(gap.adding(next.copy(template = "new")))
        assertEquals("new", saved.item(next.id)?.template)
        assertEquals(top.template, saved.item(top.id)?.template)
        assertEquals(saved.tiles, PlayerGrid.decode(saved.encode())?.tiles)
        assertEquals(saved.tiles, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(saved)))?.tiles)
        assertEquals(saved.tiles, DeviceLayout.read(DeviceLayout.encode(saved, compact = true))?.tiles)
        for (bad in listOf("player-text-2", "player-text-0", "player-text-1", "player-text-02", "player-text-", "player-text-２", "player-title-3")) {
            assertNull(bad, PlayerGrid.decode(raw.replace(top.id, bad)))
        }
    }

    @Test fun shippingPlayerOptionsSurviveGroupedControlsDraftsAndQR() {
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":20,"h":20},"artworkStyle":"turntable","deckDesign":"listening-room","armDesign":"listening-room"},
{"id":"player-track","title":"","preview":true,"grid":{"x":20,"y":0,"w":10,"h":20},"textOrientation":"vertical","maxLines":3,"reserveLines":true},
{"id":"player-timeline","title":"","preview":true,"grid":{"x":0,"y":20,"w":30,"h":6},"controlColorMode":"custom","controlFaceColor":"#aBcD12","controlIndicatorColor":"#ffeedd"},
{"id":"player-transport","title":"","preview":true,"grid":{"x":0,"y":26,"w":20,"h":8},"buttonHaptics":"firm"},
{"id":"player-volume","title":"","preview":true,"grid":{"x":20,"y":26,"w":10,"h":8},"controlColorMode":"theme","rotary":true,"buttonHaptics":"off"}]}"""
        val grid = requireNotNull(PlayerGrid.decode(raw))
        val art = requireNotNull(grid.item(PlayerField.Artwork)).artwork
        assertEquals("listening-room", art.deckDesign)
        assertEquals("listening-room", art.armDesign)
        val title = grid.displayTiles.single { it.field == PlayerField.Title }.appearance
        assertEquals("vertical", title.textOrientation)
        assertEquals(true, title.reserveLines)
        assertEquals("firm", grid.displayTiles.single { it.field == PlayerField.Toggle }.appearance.buttonHaptics)
        assertEquals("off", grid.item(PlayerField.Volume)?.appearance?.buttonHaptics)
        val bar = requireNotNull(grid.item(PlayerField.Timeline))
        assertEquals("#aBcD12", bar.appearance.controlFaceColor)
        assertEquals("#ffeedd", bar.appearance.controlIndicatorColor)
        assertEquals("custom", bar.appearance.controlColorMode)
        assertEquals(grid.tiles, PlayerGrid.decode(grid.encode())?.tiles)
        assertEquals(grid.tiles, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(grid)))?.tiles)
        assertEquals(grid.tiles, DeviceLayout.read(DeviceLayout.encode(grid, compact = true))?.tiles)
        assertNull(grid.putting(bar.copy(appearance = bar.appearance.copy(textOrientation = "vertical"))))
        for (bad in listOf("vertical", "firm", "#aBcD12", "#ffeedd", "listening-room", "custom", "reserveLines", "buttonHaptics")) {
            assertNull(bad, PlayerGrid.decode(raw.replace(bad, "invalid")))
        }
    }

    @Test fun fullWideLayoutCanMakeRoomAndUndoBothChangesTogether() {
        val base = PlayerGrid.starter(true)
        val tile = requireNotNull(base.suggestedItem(PlayerField.Clock))
        assertNull(base.free(PlayerField.Clock))
        assertNull(base.placing(tile))
        val next = requireNotNull(base.adding(tile))
        assertEquals(22, next.item(PlayerField.QueuePanel)?.h)
        assertEquals(28, base.item(PlayerField.QueuePanel)?.h)
        assertEquals(base.tiles, GridHistory(base).edit(next).undo().grid.tiles)
        assertEquals(next.tiles, PlayerGrid.decode(next.encode())?.tiles)
        assertNull(base.adding(tile.copy(y = 10)))
        assertNull(base.adding(tile.copy(x = 14)))
        assertNull(base.suggestedItem(PlayerField.Transport))
        val extra = requireNotNull(next.suggestedItem(PlayerField.Favorite))
        assertTrue(next.accepts(extra))
        assertEquals(next.item(PlayerField.QueuePanel), next.adding(extra)?.item(PlayerField.QueuePanel))
    }

    @Test fun editorStartsWithThePlayingBarUnlessTheLayoutOwnsIt() {
        val bar = TimelineOptions(SeekStyle.Animated, false, true, true)
        for (target in LayoutTarget.entries) {
            for (options in listOf(TimelineOptions(), bar)) {
                assertEquals(target.title, PlayerGrid.defaultGrid(target, emptyMap(), options).tiles,
                    target.playerGrid(emptyMap(), options).tiles)
            }
            val grid = target.playerGrid(emptyMap(), bar)
            assertEquals(bar, grid.item(PlayerField.Timeline)?.timeline)
            val saved = PlayerGrid.starter(target.wide)
            assertSame(saved, target.playerGrid(mapOf(target to saved), bar))
            target.fallback?.let { assertSame(saved, target.playerGrid(mapOf(it to saved), bar)) }
        }
    }

    @Test fun queueShortcutAndDownloadPreserveDialSizingAcrossEdits() {
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-up-next","title":"","preview":false,"grid":{"x":0,"y":0,"w":10,"h":5},"buttonStyle":"deck"},
{"id":"player-download","title":"","preview":true,"grid":{"x":10,"y":0,"w":5,"h":5},"iconSize":64},
{"id":"player-volume","title":"","preview":true,"grid":{"x":0,"y":6,"w":10,"h":9},"rotary":true,"iconMode":"fill","knobSize":12},
{"id":"player-seek","title":"","preview":true,"grid":{"x":11,"y":6,"w":10,"h":9},"rotary":false,"iconMode":"fixed","knobSize":512}]}"""
        val grid = requireNotNull(PlayerGrid.decode(raw))
        val queue = grid.item(PlayerField.UpNext)!!
        assertFalse(queue.preview)
        assertEquals(DeckKeyStyle.Deck, queue.buttonStyle)
        assertEquals(64, grid.item(PlayerField.Download)!!.iconSize)
        assertEquals("fill", grid.item(PlayerField.Volume)!!.appearance.iconMode)
        assertEquals("fixed", grid.item(PlayerField.Seek)!!.appearance.iconMode)
        assertEquals(grid.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
        val expanded = grid.putting(queue.copy(preview = true))!!
        assertEquals(expanded.tiles, PlayerGrid.decode(expanded.encode())!!.tiles)
        assertNull(PlayerGrid.decode(raw.replace("player-up-next", "player-queue")))
        assertNull(PlayerGrid.decode(raw.replace("fill", "stretch")))
        assertNull(grid.putting(grid.item(PlayerField.Volume)!!.copy(appearance = TileAppearance(buttonColor = "#778899"))))
    }

    @Test fun materialLinkIsInferredFromExistingFieldsAndOnlyForHardware() {
        val grid = PlayerGrid.record(false, false)
        val art = grid.item(PlayerField.Artwork)!!
        val independent = art.copy(artwork = art.artwork.copy(finish = "silver"), playerFinish = PlayerFinish.Walnut)
        assertFalse(independent.finishLinked)
        val linked = independent.extendingFinish(true)
        assertTrue(linked.finishLinked)
        assertEquals(PlayerFinish.Silver, linked.playerFinish)
        val raw = grid.putting(linked)!!.encode()
        assertFalse(raw.contains("extendFinish"))
        val saved = PlayerGrid.decode(raw)!!.item(PlayerField.Artwork)!!
        assertTrue(saved.finishLinked)
        assertEquals("graphite", saved.withBackground(PlayerFinish.Graphite).artwork.finish)
        assertEquals(PlayerFinish.Walnut, saved.withArtworkFinish("walnut").playerFinish)
        assertEquals(PlayerFinish.Theme, saved.withArtworkFinish("theme").playerFinish)
        assertEquals("silver", saved.withBackground(PlayerFinish.Frosted).artwork.finish)
        val separate = saved.withArtworkFinish("berry")
        assertFalse(separate.finishLinked)
        assertEquals(PlayerFinish.Silver, separate.playerFinish)
        assertEquals(saved, separate.extendingFinish(true))
        assertEquals(saved.copy(playerFinish = PlayerFinish.Theme), saved.extendingFinish(false))
        assertNull(saved.copy(artwork = saved.artwork.copy(style = "cover")).extendMaterial)
    }

    @Test fun visualsInheritDeckKeysUnlessExplicitAndRotaryHidesInactiveFader() {
        val grid = PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-levels","title":"","preview":true,"grid":{"x":0,"y":0,"w":5,"h":5},"buttonStyle":"outline"},
            {"id":"player-seek","title":"","preview":true,"grid":{"x":0,"y":6,"w":30,"h":5},"seekStyle":"fader","rotary":true,"knobSize":512,"showRemaining":true},
            {"id":"player-volume","title":"","preview":true,"grid":{"x":0,"y":12,"w":30,"h":5},"rotary":false}]}""")!!
        val key = grid.item(PlayerField.Levels)!!
        val art = GridArtwork(style = "cd", cd = "portable", behind = true)
        assertEquals(DeckKeyStyle.Outline, key.keyStyle(art))
        assertEquals(DeckKeyStyle.Recessed, key.copy(buttonStyle = null).keyStyle(art))
        assertNull(key.copy(buttonStyle = null).keyStyle(art.copy(behind = false)))
        val dial = grid.item(PlayerField.Seek)!!
        assertFalse(dial.showsFader)
        assertEquals(SeekStyle.Fader, dial.timeline.style)
        assertEquals(false, grid.item(PlayerField.Volume)!!.rotary)
        for (style in SeekStyle.entries) {
            val next = dial.withSeekStyle(style)
            assertEquals(false, next.rotary)
            assertEquals(512, next.diameter)
            assertTrue(next.timeline.remaining)
            assertEquals(style == SeekStyle.Fader, next.showsFader)
            val layout = grid.putting(next)!!
            assertEquals(layout.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(layout)!!)!!.tiles)
        }
    }

    @Test fun groupedKeysKeepTheirGridAndFinishThroughJsonAndQr() {
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
{"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":40},"artworkStyle":"cassette","artworkFinish":"berry","artworkBehind":true},
{"id":"player-track","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":7},"textSize":"small","vAlign":"end"},
{"id":"player-timeline","title":"","preview":true,"grid":{"x":0,"y":20,"w":30,"h":5},"seekStyle":"fader","faderOpacity":0},
{"id":"player-transport","title":"","preview":true,"grid":{"x":1,"y":27,"w":28,"h":6},"buttonColor":"#247976","buttonIconColor":"#fff2d9","buttonStyle":"piano","buttonOrientation":"vertical","iconMode":"fill","icon":"play"},
{"id":"player-modes","title":"","preview":true,"grid":{"x":0,"y":34,"w":30,"h":6},"buttonStyle":"glass"}]}"""
        val grid = requireNotNull(PlayerGrid.decode(raw))
        assertEquals(5, grid.tiles.size)
        assertFalse(grid.needsToggle)
        val toggle = grid.displayTiles.single { it.field == PlayerField.Toggle }
        assertEquals(10, toggle.x)
        assertEquals("#247976", toggle.appearance.buttonColor)
        assertEquals(0, grid.item(PlayerField.Timeline)?.appearance?.faderOpacity)
        assertEquals("berry", grid.item(PlayerField.Artwork)?.artwork?.finish)
        assertNull(grid.free(PlayerField.Toggle))
        assertEquals(grid.tiles, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(grid)))?.tiles)
        for (bad in listOf(raw.replace("#247976", "red"), raw.replace("berry", "unknown"),
            raw.replace("Opacity\":0", "Opacity\":101"), raw.replace("player-modes", "player-next"),
            raw.replace("droppedneedle-player-layout", "otohari-layout-variants"))) assertNull(PlayerGrid.decode(bad))
    }

    @Test fun layoutsFollowTheAvailableWindowAndFallbackWithoutCopying() {
        val t = LayoutTarget
        assertEquals(LayoutTarget.TV, t.automatic(400f, 800f, true))
        assertEquals(LayoutTarget.PhonePortrait, t.automatic(420f, 900f, false))
        assertEquals(LayoutTarget.PhoneLandscape, t.automatic(540f, 300f, false))
        assertEquals(LayoutTarget.TabletPortrait, t.automatic(834f, 1112f, false))
        assertEquals(LayoutTarget.TabletLandscape, t.automatic(900f, 600f, false))
        val grids = mapOf(LayoutTarget.PhonePortrait to PlayerGrid.starter(false))
        assertNull(LayoutTarget.TV.resolve(grids))
        assertEquals(LayoutTarget.PhonePortrait, LayoutTarget.TabletPortrait.source(grids))
        assertEquals(5, LayoutTarget.entries.map { it.suffix }.distinct().size)
        assertNull(LayoutTarget.restore("future"))
    }

    @Test fun everyMechanismHasPlayablePhoneAndTvLayoutsWithPortableStyling() {
        for (wide in listOf(false, true)) {
            val designs = MediaPreset.entries.map { preset ->
                val grid = PlayerGrid.deck(wide, preset)
                val art = grid.item(PlayerField.Artwork)!!.artwork
                assertTrue(art.behind == true)
                assertFalse(grid.needsToggle)
                assertEquals(wide, grid.item(PlayerField.QueuePanel) != null)
                assertNotNull(grid.item(PlayerField.Lyrics)!!.keyStyle(art))
                assertEquals(art.style != "cassette", grid.item(PlayerField.Title)?.infoStyle != null)
                assertEquals(art.style != "cassette", grid.item(PlayerField.Artist)?.infoStyle != null)
                val custom = !wide && preset != MediaPreset.Cassette && preset != MediaPreset.Turntable
                assertEquals(!custom, grid.item(PlayerField.Volume)!!.rotary)
                assertEquals(22, grid.item(PlayerField.Shuffle)!!.iconSize)
                assertEquals(22, grid.item(PlayerField.Repeat)!!.iconSize)
                for (field in listOf(PlayerField.Previous, PlayerField.Toggle, PlayerField.Next)) {
                    val key = grid.item(field)!!
                    assertNotNull(key.buttonStyle)
                    assertNotNull(key.buttonFinish)
                    assertEquals(field == PlayerField.Toggle, key.playIcon)
                    assertEquals(if (custom) "fill" else null, key.appearance.iconMode)
                }
                assertNull(grid.putting(grid.item(PlayerField.Repeat)!!.copy(infoStyle = InfoStyle.Label)))
                assertEquals(grid.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
                art
            }
            assertEquals(9, designs.distinct().size)
        }
    }

    @Test fun shippingHardwarePresetsRetainGeometryLabelsAndControlFinishes() {
        fun PlayerGrid.bounds(field: PlayerField) = item(field)!!.run { listOf(x, y, w, h) }
        val accents = mapOf(MediaPreset.Cassette to "#247976", MediaPreset.Pocket to "#247976",
            MediaPreset.Portable to "#c76722", MediaPreset.Recorder to "#a32d25",
            MediaPreset.Studio to "#335b70", MediaPreset.Clear to "#9a4c35")
        for (preset in MediaPreset.entries) {
            val portrait = PlayerGrid.deck(false, preset)
            val wide = PlayerGrid.deck(true, preset)
            val key = portrait.item(PlayerField.Toggle)!!
            assertEquals(accents[preset], key.appearance.buttonColor)
            assertEquals(listOf(7, 32, 4, 4), wide.bounds(PlayerField.Toggle))
            assertEquals(listOf(18, 1, 11, 38), wide.bounds(PlayerField.QueuePanel))
            assertEquals(34, wide.item(PlayerField.Toggle)!!.iconSize)
            assertEquals(42, key.iconSize)
            assertNull(wide.item(PlayerField.Toggle)!!.appearance.buttonOrientation)
            if (preset != MediaPreset.Turntable) {
                assertEquals(listOf(0, 0, 30, 40), portrait.bounds(PlayerField.Artwork))
                assertEquals(listOf(0, 0, 30, 40), wide.bounds(PlayerField.Artwork))
                assertEquals(listOf(16, 7, 2, 5), wide.bounds(PlayerField.Volume))
            }
            when (preset) {
                MediaPreset.Cassette -> {
                    assertEquals(listOf(24, 1, 5, 5), portrait.bounds(PlayerField.Volume))
                    assertNull(key.buttonLabel)
                }
                MediaPreset.Pocket, MediaPreset.Portable, MediaPreset.Recorder -> {
                    assertEquals(listOf(23, 5, 6, 6), portrait.bounds(PlayerField.Toggle))
                    assertEquals(DeckKeyStyle.Piano, key.buttonStyle)
                    assertEquals(DeckKeyFinish.PianoBlack, key.buttonFinish)
                    assertEquals("vertical", key.appearance.buttonOrientation)
                    assertEquals("PLAY / PAUSE", key.buttonLabel)
                    assertEquals("PREV", portrait.item(PlayerField.Previous)!!.buttonLabel)
                    assertEquals("NEXT", portrait.item(PlayerField.Next)!!.buttonLabel)
                }
                MediaPreset.Disc -> {
                    assertEquals(listOf(12, 23, 6, 5), portrait.bounds(PlayerField.Toggle))
                    assertEquals(DeckKeyStyle.Recessed, key.buttonStyle)
                    assertEquals("#fff2d9", key.appearance.buttonIconColor)
                    assertEquals(TimelineOptions(SeekStyle.Lcd, true, true), portrait.item(PlayerField.Timeline)!!.timeline)
                    assertEquals("end", portrait.item(PlayerField.Title)!!.appearance.vAlign)
                }
                MediaPreset.Clear, MediaPreset.Studio -> {
                    assertEquals(listOf(11, 31, 8, 6), portrait.bounds(PlayerField.Toggle))
                    assertEquals(DeckKeyStyle.Keycap, key.buttonStyle)
                    assertEquals(InfoStyle.Display, portrait.item(PlayerField.Elapsed)!!.infoStyle)
                    assertEquals(TimelineOptions(SeekStyle.Meter, false, false), portrait.item(PlayerField.Timeline)!!.timeline)
                    assertEquals(TimelineOptions(SeekStyle.Meter), wide.item(PlayerField.Timeline)!!.timeline)
                }
                MediaPreset.Turntable -> {
                    assertEquals(listOf(0, 0, 30, 22), portrait.bounds(PlayerField.Artwork))
                    assertEquals(listOf(3, 1, 13, 21), wide.bounds(PlayerField.Artwork))
                    assertEquals(listOf(12, 18, 4, 4), wide.bounds(PlayerField.Volume))
                    assertEquals(DeckKeyStyle.GlassRound, key.buttonStyle)
                    assertEquals("small", wide.item(PlayerField.Artist)!!.appearance.textSize)
                }
                MediaPreset.Halo -> {
                    assertEquals(listOf(13, 35, 6, 5), portrait.bounds(PlayerField.Toggle))
                    assertEquals(DeckKeyStyle.Glass, key.buttonStyle)
                    assertEquals(TileAlign.End, portrait.item(PlayerField.Title)!!.align)
                    assertEquals(0, wide.item(PlayerField.Timeline)!!.appearance.faderOpacity)
                }
            }
        }
    }

    @Test fun recordControlsCanOverlayOnlyTheBackdropAndPreserveOverrides() {
        for (wide in listOf(false, true)) for (halo in listOf(false, true)) {
            val grid = PlayerGrid.record(wide, halo)
            assertEquals(grid.tiles, PlayerGrid.decode(grid.encode())?.tiles)
            assertEquals(grid.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
            val art = grid.item(PlayerField.Artwork)!!
            val favorite = grid.item(PlayerField.Favorite)!!
            assertEquals(halo, art.artwork.halo)
            assertEquals(if (halo) DeckKeyStyle.Glass else DeckKeyStyle.Push, favorite.keyStyle(art.artwork))
            assertFalse(grid.needsToggle)
            assertEquals(wide, grid.item(PlayerField.QueuePanel) != null)
            assertNull(grid.putting(favorite.copy(field = PlayerField.Shuffle)))
            assertNull(grid.putting(favorite.copy(artwork = art.artwork)))
            if (!wide) assertNull(grid.putting(art.copy(artwork = art.artwork.copy(behind = false))))
            assertNull(grid.putting(art.copy(buttonStyle = DeckKeyStyle.Round)))
            for (style in DeckKeyStyle.entries) {
                val key = favorite.copy(buttonStyle = style, buttonFinish = DeckKeyFinish.Bronze)
                val raw = grid.putting(key)!!.encode()
                val read = PlayerGrid.decode(raw)!!.item(PlayerField.Favorite)!!
                assertEquals(key, read)
                assertEquals(style, read.keyStyle(art.artwork))
                assertNull(PlayerGrid.decode(raw.replace("bronze", "unknown")))
            }
        }
    }


    @Test fun lyricsDisplayTravelsWithItsButtonAndFallsBackWithoutUsableSpace() {
        for (wide in listOf(false, true)) {
            val grid = PlayerGrid.starter(wide)
            val button = grid.item(PlayerField.Lyrics)!!
            assertNull(button.lyricsMode)
            for (mode in LyricsMode.entries) {
                val next = grid.putting(button.copy(lyricsMode = mode))!!
                assertEquals(next.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(next)!!)!!.tiles)
                assertNull(PlayerGrid.decode(next.encode().replace("\"" + mode.key + "\"", "\"other\"")))
                assertNull(grid.putting(grid.item(PlayerField.Title)!!.copy(lyricsMode = mode)))
            }
        }
        assertTrue(LyricsMode.Artwork.fits(300, 180, false))
        assertTrue(LyricsMode.Artwork.fits(480, 400, true))
        assertFalse(LyricsMode.Artwork.fits(0, 0, false))
        assertFalse(LyricsMode.Artwork.fits(300, 140, false))
        assertFalse(LyricsMode.Artwork.fits(190, 400, true))
        assertFalse(LyricsMode.Sheet.fits(900, 900, true))
    }

    @Test fun layoutKeepsInactiveDesignsAndIndependentMotion() {
        val grid = PlayerGrid.starter(false)
        val options = GridArtwork("cd", "portable", "portable", "vertical", false, 33.5, "track", "full")
        assertTrue(options.trackLabel && options.fullRecord)
        assertFalse(GridArtwork().trackLabel || GridArtwork().fullRecord)
        val changed = grid.putting(grid.item(PlayerField.Artwork)!!.copy(artwork = options))!!
        assertEquals(changed.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(changed)!!)!!.tiles)
        assertNull(grid.putting(grid.item(PlayerField.Title)!!.copy(artwork = options)))
        assertEquals(Visualizer.PortableCD, options.mode(null))
        assertEquals(Visualizer.Portable, options.copy(style = "cassette").mode(null))
        val off = RecordSpeed.restore("off")
        assertEquals(off, options.effectiveSpeed(RecordSpeed.normal))
        assertEquals(33.5, options.copy(spin = true).effectiveSpeed(off).rpm, 0.0)
        assertEquals(RecordSpeed.normal, GridArtwork(spin = true).effectiveSpeed(off))
        assertEquals(off, GridArtwork().effectiveSpeed(off))
    }

    @Test fun legacyDeckImportsValidateBeforeReplacingTheLayout() {
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[{"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":12,"h":12},"artworkStyle":"record","recordSpeed":"single"}]}"""
        fun art(value: String) = PlayerGrid.decode(raw.replace("single", value))?.item(PlayerField.Artwork)?.artwork
        assertEquals("turntable", art("single")!!.style)
        assertEquals(45.0, art("single")!!.rpm!!, 0.0)
        assertEquals(RecordSpeed.normal.rpm, art("lp")!!.rpm!!, 0.0)
        assertEquals(180.0, art("ludicrous")!!.rpm!!, 0.0)
        for (bad in listOf("180", "4", "46", """"30"""", """45,"spinArtwork":1""", """45,"cdDesign":"future"""",
            """45,"mediaLabel":true""", """45,"mediaLabel":"other"""", """45,"recordCoverage":1""", """45,"recordCoverage":"other"""")) {
            assertNull(PlayerGrid.decode(raw.replace(""""single"""", bad)))
        }
    }

    @Test fun portableDeckLayoutsFitAndLeaveRoomForTheQueue() {
        for (wide in listOf(true, false)) for (disc in listOf(true, false)) {
            val grid = PlayerGrid.deck(wide, disc)
            val tile = grid.item(PlayerField.Artwork)!!
            assertEquals(if (disc) Visualizer.PortableCD else Visualizer.Portable, tile.artwork.mode(tile.playerFinish))
            assertEquals(!disc, tile.artwork.vertical)
            assertNotNull(grid.item(if (wide) PlayerField.QueuePanel else PlayerField.Queue))
            assertFalse(grid.needsToggle)
            assertEquals(grid.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
        }
    }

    @Test fun backgroundFinishStaysWithTheArtwork() {
        val grid = PlayerGrid.starter(false)
        val art = grid.item(PlayerField.Artwork)!!
        assertNull(art.playerFinish)
        for (finish in PlayerFinish.entries) {
            val changed = grid.putting(art.copy(playerFinish = finish))!!
            val code = PlayerLayoutCode.encode(changed)!!
            assertEquals(changed.tiles, PlayerLayoutCode.read(code)!!.tiles)
            assertTrue(finish.palette?.readable != false)
            assertNull(grid.putting(grid.tiles.first { it.field != PlayerField.Artwork }.copy(playerFinish = finish)))
        }
        assertEquals(ArtworkScope.App, PlayerFinish.Theme.scope(ArtworkScope.App))
        assertEquals(ArtworkScope.Frosted, PlayerFinish.Frosted.scope(ArtworkScope.Off))
        assertEquals(ArtworkScope.Off, PlayerFinish.Walnut.scope(ArtworkScope.FrostedApp))
    }

    @Test fun separateKeysFitBothOrientationsAndFitAShareCode() {
        for (wide in listOf(false, true)) {
            val grid = PlayerGrid.separateKeys(wide)
            assertTrue(grid.splitTransport)
            assertEquals(wide, grid.item(PlayerField.QueuePanel) != null)
            assertEquals(!wide, grid.item(PlayerField.Queue) != null)
            assertEquals(grid.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
        }
    }

    @Test fun dedicatedKeysAndSeekRoundTripWithFallbackForIncompletePairs() {
        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
    {"id":"player-play","title":"","preview":true,"grid":{"x":0,"y":0,"w":4,"h":5},"icon":"play"},
    {"id":"player-pause","title":"","preview":true,"grid":{"x":4,"y":0,"w":4,"h":5}},
    {"id":"player-track-radio","title":"","preview":true,"grid":{"x":8,"y":0,"w":4,"h":5}},
    {"id":"player-seek","title":"","preview":true,"grid":{"x":0,"y":5,"w":30,"h":3},"showDuration":false,"seekStyle":"fader"}]}"""
        val grid = requireNotNull(PlayerGrid.decode(raw))
        assertTrue(grid.splitTransport)
        assertFalse(grid.usesWaveform)
        assertTrue(PlayerGrid.decode(raw.replace("fader", "waveform"))!!.usesWaveform)
        assertFalse(grid.needsToggle)
        assertTrue(grid.removing(PlayerField.Pause)!!.needsToggle)
        assertTrue(grid.removing(PlayerField.Play)!!.needsToggle)
        val combined = grid.putting(PlayerTile(PlayerField.Toggle, 12, 0, 4, 5))!!
        assertFalse(combined.needsToggle)
        assertFalse(combined.splitTransport)
        assertEquals(TimelineOptions(SeekStyle.Fader, showDuration = false), grid.item(PlayerField.Seek)!!.timeline)
        assertEquals(grid.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
        assertNull(PlayerGrid.decode(raw.replace("player-seek", "player-next")))
    }

    @Test fun layoutCodesMatchShippingRawDeflateAndRejectDamagedAndOversizedStreams() {
        val legacy = "OTOHARI1:Lcw7DoMwEADRu0y9FKBUe5UoBYo3iSUHW4uBIOS7R_lU0zzNwS37c6wowXMpFiazkKwradzNuzTueakIq_kc84QOwmzXGvM0o-eDGFD-usaaDOFXBaG4rdE2tPpiwt0__uCF9sL-3W1ofxIe6NDapb0B"
        assertEquals(28, PlayerLayoutCode.read(legacy)?.tiles?.single()?.w)
        for (bad in listOf(legacy.dropLast(3), legacy + "AAAA", "OTOHARI1:!", "OTOHARI1:7cw7asNAGIXRrZi_Hhc2qWYrIYWIJo5AkcRobMcI7T3ksYpwTnObj7vF21w_uhY5-jovS-mnUvqxHJexe5R6HLvHfG2R4lbqOsxT5HOKtby2YZ7WyM9bDH3k-Kvb0MYSKX43R6RYarkN5R651WtJcanf_RafkU8pHj9398inpxTvkc_7_rIfAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAgMN_8wU",
            "OTOHARI1:" + "a".repeat(1192))) assertNull(PlayerLayoutCode.read(bad))
        for (wide in listOf(false, true)) {
            val grid = PlayerGrid.starter(wide)
            val payload = PlayerLayoutCode.encode(grid)!!
            assertEquals(grid.tiles, PlayerLayoutCode.read(payload)?.tiles)
            assertEquals(grid.tiles, PlayerLayoutCode.read(grid.encode())?.tiles)
        }
    }

    @Test fun allPresetsRoundTripWithoutOverlappingAndCanBeEdited() {
        for (wide in listOf(true, false)) for (focus in listOf(true, false)) {
            val grid = PlayerGrid.starter(wide, focus)
            assertEquals(grid.tiles, PlayerGrid.decode(grid.encode())?.tiles)
            val art = grid.item(PlayerField.Artwork)!!
            assertNull(grid.putting(art.copy(x = Int.MAX_VALUE)))
            assertNull(grid.putting(art.copy(h = art.h + 1)))
            assertNull(grid.free(art.field))
            val gap = grid.removing(art.field)!!
            val tile = gap.free(PlayerField.Text)!!.copy(template = "{artist} · {title} {position}/{count}")
            val updated = gap.putting(tile)!!
            assertEquals("{title} · Song 2/9", tile.caption("Song", "{title}", "Album", 1, 9))
            assertEquals(updated.tiles, PlayerGrid.decode(updated.encode())?.tiles)
            val undo = GridHistory(grid).edit(gap).edit(updated).undo()
            assertEquals(gap.tiles, undo.grid.tiles)
            assertEquals(updated.tiles, undo.redo().grid.tiles)
            assertFalse(undo.edit(grid).canRedo)
        }
    }

    @Test fun historyRetainsNumberedCaptionsWithoutRecordingSelectionAlone() {
        val layout = PlayerGrid.starter(false)
        val slot = requireNotNull(layout.item(PlayerField.Title))
        val replacement = PlayerTile(PlayerField.Text, slot.x, slot.y, slot.w, slot.h, numberedTextId = "player-text-3")
        val prior = requireNotNull(layout.removing(slot.id))
        val added = requireNotNull(prior.adding(replacement))
        val start = GridHistory(prior).select(PlayerField.Artist.id)
        assertFalse(start.canUndo)
        val edited = start.edit(added, replacement.id)
        assertEquals(replacement.id, edited.selection)
        val undone = edited.undo()
        assertEquals(PlayerField.Artist.id, undone.selection)
        assertEquals(replacement.id, undone.select(prior.tiles.first().id).redo().selection)
        val deleted = edited.edit(prior)
        assertEquals(prior.tiles.first().id, deleted.selection)
        assertEquals(replacement.id, deleted.undo().selection)
        assertEquals(added.encode(), deleted.undo().grid.encode())
    }

    @Test fun exactSwapRequiresBothGroupsToBeUnlocked() {
        val base = SkinPreset.Tape.create(false)
        val title = requireNotNull(base.item(PlayerField.Title))
        val artist = requireNotNull(base.item(PlayerField.Artist))
        val caption = PlayerTile(PlayerField.Text, artist.x, artist.y, artist.w, artist.h)
        val grid = requireNotNull(base.removing(artist.id)?.adding(caption))
        val drop = title.copy(y = artist.y)
        assertEquals(title.y, grid.placing(drop)?.item(caption.id)?.y)
        for (layer in setOf(title.field.skinLayer, caption.field.skinLayer)) {
            val locked = grid.withSkin(grid.skin!!.copy(locks = setOf(layer)))
            assertNull(locked.placing(drop))
            assertNull(locked.placing(caption.copy(y = title.y)))
        }
    }

    @Test fun exactEditorSwapIsOneUndoableMoveAndNeverOverwrites() {
        val grid = PlayerGrid.starter(false)
        val title = grid.item(PlayerField.Title)!!
        val artist = grid.item(PlayerField.Artist)!!
        val drop = title.copy(y = artist.y)
        assertNull(grid.putting(drop))
        assertNull(grid.placing(drop.copy(y = artist.y - 1)))
        assertNull(grid.placing(drop.copy(w = drop.w - 1)))
        assertNull(grid.placing(drop.copy(field = PlayerField.Download)))
        val swapped = grid.placing(drop)!!
        assertEquals(artist.copy(y = title.y), swapped.item(PlayerField.Artist))
        assertEquals(drop, swapped.item(PlayerField.Title))
        assertEquals(grid.tiles.map { it.field }, swapped.tiles.map { it.field })
        val restored = GridHistory(grid).edit(swapped).undo()
        assertEquals(grid.tiles, restored.grid.tiles)
        assertEquals(swapped.tiles, restored.redo().grid.tiles)
    }

    @Test fun draggingStaysInsideCanvasAndCannotOverwriteAnotherTile() {
        val grid = PlayerGrid.starter(false)
        val title = grid.item(PlayerField.Title)!!
        assertNull(grid.putting(title.dragged(0, -5, false)))
        assertNull(grid.putting(title.dragged(0, 1, true)))
        assertEquals(1, title.dragged(Int.MIN_VALUE, 0, true).w)
        assertEquals(30 - title.w, title.dragged(Int.MAX_VALUE, 0, false).x)
        assertEquals(title.copy(w = title.w - 5), title.dragged(-5, 0, true))
    }

    @Test fun olderCoordinatesDoubleAndUnknownOrBrokenLayoutsFailClosed() {
        val row = """{"id":"player-title","title":"","preview":true,"grid":{"x":1,"y":2,"w":14,"h":2}}"""
        fun read(data: String) = PlayerGrid.decode("""{"format":"droppedneedle-player-layout","version":2,"sections":[$data]}""")
        assertNull(read(" ".repeat(65536) + row))
        assertNull(PlayerGrid.decode(PlayerGrid.starter(false).encode() + " trailing"))
        val grid = read(row)!!
        val title = PlayerTile(PlayerField.Title, 2, 4, 28, 4)
        assertEquals(title, grid.tiles.single())
        assertEquals(PlayerTile(PlayerField.Album, 2, 8, 28, 2), grid.free(PlayerField.Album, title))
        assertNull(grid.removing(title.field))
        assertNull(read("$row,$row"))
        assertNull(read(row + "," + row.replace("player-title", "player-album")))
        for (bad in listOf("0","15","-1","true","1.2","99999999999")) assertNull(read(row.replace("14", bad)))
        assertNull(read(row.replace("player-title", "player-future")))
        assertNull(read(row.replace("\"grid\"", "\"future\":1,\"grid\"")))
    }

    @Test fun legacyLayoutsStayCleanWhileTextCurveBoxLayerAndBackdropRoundTrip() {
        val legacy = PlayerGrid.starter(false)
        val legacyJson = legacy.encode()
        assertFalse(legacyJson.contains("backgroundTreatment"))
        assertFalse(legacyJson.contains("curveAngle"))
        assertFalse(legacyJson.contains("fontWeight"))
        assertFalse(legacyJson.contains("visibility"))
        assertNull(legacy.backgroundTreatment)
        assertNull(legacy.backdropDim)
        assertNull(legacy.backdropBlur)

        val raw = """{"format":"droppedneedle-player-layout","version":3,"backgroundTreatment":"albumBlur","backdropDim":40,"backdropBlur":75,"sections":[
            {"id":"player-artwork","title":"","preview":true,"grid":{"x":0,"y":0,"w":30,"h":22},"cornerRadius":18,"borderWidth":2,"zIndex":-1},
            {"id":"player-title","title":"","preview":true,"grid":{"x":2,"y":22,"w":26,"h":4},"fontWeight":"semibold","letterSpacing":2.5,"textShadow":true,"textOutline":true,"marquee":true,"curveAngle":90,"curveRadius":1.5,"cornerRadius":12,"backgroundTint":"#123456","backgroundOpacity":65,"borderWidth":1,"zIndex":5,"visibility":"whenPlaying"},
            {"id":"player-toggle","title":"","preview":true,"grid":{"x":12,"y":30,"w":6,"h":5},"cornerRadius":24,"backgroundTint":"#abcdef","backgroundOpacity":80,"zIndex":2,"visibility":"whenOnline"}]}"""
        val grid = requireNotNull(PlayerGrid.decode(raw))
        assertEquals("albumBlur", grid.backgroundTreatment)
        assertEquals(GridBackground.AlbumBlur, grid.effectiveBackground)
        assertEquals(40, grid.backdropDim)
        assertEquals(75, grid.backdropBlur)

        val title = requireNotNull(grid.item(PlayerField.Title))
        assertEquals("semibold", title.fontWeight)
        assertEquals(2.5f, title.letterSpacing!!, 0.001f)
        assertEquals(true, title.textShadow)
        assertEquals(true, title.textOutline)
        assertEquals(true, title.marquee)
        assertEquals(90f, title.curveAngle!!, 0.001f)
        assertEquals(1.5f, title.curveRadius!!, 0.001f)
        assertEquals(12, title.cornerRadius)
        assertEquals("#123456", title.backgroundTint)
        assertEquals(65, title.backgroundOpacity)
        assertEquals(1, title.borderWidth)
        assertEquals(5, title.zIndex)
        assertEquals("whenPlaying", title.visibility)

        assertEquals(grid, PlayerGrid.decode(grid.encode()))
        assertEquals(grid, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(grid))))
        assertEquals(grid, DeviceLayout.read(DeviceLayout.encode(grid, compact = true)))

        val updated = requireNotNull(grid.putting(title.copy(zIndex = 8)))
        assertEquals("albumBlur", updated.backgroundTreatment)
        assertEquals(40, updated.backdropDim)
        assertEquals(75, updated.backdropBlur)

        val rethemed = requireNotNull(updated.withBackground(treatment = "mesh", dim = 20, blur = 90))
        val history = GridHistory(updated).edit(rethemed)
        assertTrue(history.canUndo)
        assertEquals(updated, history.undo().grid)
        assertEquals(rethemed, history.undo().redo().grid)

        for (bad in listOf(
            raw.replace("albumBlur", "neon"),
            raw.replace("\"backdropDim\":40", "\"backdropDim\":101"),
            raw.replace("\"backdropBlur\":75", "\"backdropBlur\":-1"),
            raw.replace("semibold", "ultra"),
            raw.replace("#123456", "blue"),
            raw.replace("whenPlaying", "whenPaused"),
            raw.replace("\"borderWidth\":1", "\"borderWidth\":7"),
            raw.replace("\"zIndex\":5", "\"zIndex\":51"),
            raw.replace("\"cornerRadius\":12", "\"cornerRadius\":49"),
            raw.replace("\"backgroundOpacity\":65", "\"backgroundOpacity\":110"),
            raw.replace("\"curveAngle\":90", "\"curveAngle\":\"wide\"")
        )) {
            assertNull(bad, PlayerGrid.decode(bad))
        }
        val toggle = requireNotNull(grid.item(PlayerField.Toggle))
        assertNull(grid.putting(toggle.copy(curveAngle = 30f)))
        assertNull(grid.putting(toggle.copy(fontWeight = "bold")))
        assertNull(grid.putting(toggle.copy(marquee = true)))
    }

    @Test fun curveAngleCurveRadiusAndLetterSpacingAreClamped() {
        val outOfRangeTile = PlayerTile(
            PlayerField.Title, 0, 0, 20, 4,
            letterSpacing = 12f,
            curveAngle = 300f,
            curveRadius = 0.1f
        )
        assertEquals(6f, outOfRangeTile.clampedLetterSpacing!!, 0.001f)
        assertEquals(180f, outOfRangeTile.clampedCurveAngle, 0.001f)
        assertEquals(0.6f, outOfRangeTile.clampedCurveRadius, 0.001f)

        val negativeTile = PlayerTile(
            PlayerField.Artist, 0, 4, 20, 4,
            letterSpacing = -5f,
            curveAngle = -270f,
            curveRadius = 4.2f
        )
        assertEquals(-1f, negativeTile.clampedLetterSpacing!!, 0.001f)
        assertEquals(-180f, negativeTile.clampedCurveAngle, 0.001f)
        assertEquals(2.5f, negativeTile.clampedCurveRadius, 0.001f)

        val base = PlayerGrid.starter(false)
        val put = requireNotNull(base.putting(base.item(PlayerField.Title)!!.copy(
            letterSpacing = 99f, curveAngle = -220f, curveRadius = 5f
        )))
        val stored = requireNotNull(put.item(PlayerField.Title))
        assertEquals(6f, stored.letterSpacing!!, 0.001f)
        assertEquals(-180f, stored.curveAngle!!, 0.001f)
        assertEquals(2.5f, stored.curveRadius!!, 0.001f)

        val raw = """{"format":"droppedneedle-player-layout","version":3,"sections":[
            {"id":"player-title","title":"","preview":true,"grid":{"x":0,"y":0,"w":20,"h":4},"letterSpacing":-4.5,"curveAngle":240,"curveRadius":0.2}]}"""
        val decoded = requireNotNull(PlayerGrid.decode(raw))
        val decodedTitle = requireNotNull(decoded.item(PlayerField.Title))
        assertEquals(-1f, decodedTitle.letterSpacing!!, 0.001f)
        assertEquals(180f, decodedTitle.curveAngle!!, 0.001f)
        assertEquals(0.6f, decodedTitle.curveRadius!!, 0.001f)

        assertNull(base.putting(base.item(PlayerField.Title)!!.copy(curveAngle = Float.NaN)))
        assertNull(base.putting(base.item(PlayerField.Title)!!.copy(letterSpacing = Float.POSITIVE_INFINITY)))
    }

    @Test fun visibilityConditionsEvaluatePlaybackLyricsAndConnectivity() {
        val base = PlayerTile(PlayerField.Title, 0, 0, 20, 4)
        val always = base.copy(visibility = "always")
        val playingOnly = base.copy(visibility = "whenPlaying")
        val lyricsHiddenOnly = base.copy(visibility = "whenLyricsHidden")
        val onlineOnly = base.copy(visibility = "whenOnline")

        for (playing in listOf(false, true)) {
            for (lyricsVisible in listOf(false, true)) {
                for (online in listOf(false, true)) {
                    assertTrue(base.isVisible(playing, lyricsVisible, online))
                    assertTrue(always.isVisible(playing, lyricsVisible, online))
                    assertEquals(playing, playingOnly.isVisible(playing, lyricsVisible, online))
                    assertEquals(!lyricsVisible, lyricsHiddenOnly.isVisible(playing, lyricsVisible, online))
                    assertEquals(online, onlineOnly.isVisible(playing, lyricsVisible, online))
                }
            }
        }
    }

    @Test fun tabletAndTvStarterLayoutsAreValidNonOverlappingAndRoundTrip() {
        val portrait = PlayerGrid.tabletPortrait()
        val landscape = PlayerGrid.tabletLandscape()
        val tv = PlayerGrid.tvStarter()

        assertEquals(portrait, PlayerGrid.starter(LayoutTarget.TabletPortrait))
        assertEquals(landscape, PlayerGrid.starter(LayoutTarget.TabletLandscape))
        assertEquals(tv, PlayerGrid.starter(LayoutTarget.TV))
        assertEquals(tv, PlayerGrid.tv())
        assertEquals(PlayerGrid.starter(false), PlayerGrid.starter(LayoutTarget.PhonePortrait))
        assertEquals(PlayerGrid.starter(true), PlayerGrid.starter(LayoutTarget.PhoneLandscape))

        for (grid in listOf(portrait, landscape, tv)) {
            assertFalse(grid.needsToggle)
            assertFalse(grid.immersive)
            assertTrue(grid.tiles.all { it.valid })
            val foreground = grid.tiles.filterNot { it.backdrop }
            for (i in foreground.indices) {
                for (j in i + 1 until foreground.size) {
                    assertFalse(
                        "${foreground[i].field} overlaps ${foreground[j].field}",
                        foreground[i].overlaps(foreground[j])
                    )
                }
            }
            assertEquals(grid, PlayerGrid.decode(grid.encode()))
            assertEquals(grid.tiles, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(grid)))?.tiles)
        }

        // Tablet portrait: centered typography, waveform seekbar, transport & utility rows
        assertEquals(TileAlign.Center, portrait.item(PlayerField.Title)?.align)
        assertTrue(portrait.usesWaveform)
        assertNull(portrait.item(PlayerField.QueuePanel))
        assertNotNull(portrait.item(PlayerField.Queue))

        // Tablet landscape: album gradient backdrop, left artwork, right QueuePanel
        assertEquals(GridBackground.AlbumGradient, landscape.effectiveBackground)
        assertTrue(landscape.usesWaveform)
        val art = requireNotNull(landscape.item(PlayerField.Artwork))
        val queuePanel = requireNotNull(landscape.item(PlayerField.QueuePanel))
        assertTrue(art.x + art.w <= queuePanel.x)

        // TV starter: D-pad friendly left-to-right transport and utility rows
        val tvTransport = listOf(PlayerField.Previous, PlayerField.Toggle, PlayerField.Next).map {
            requireNotNull(tv.item(it))
        }
        assertTrue(tvTransport.map { it.y }.distinct().size == 1)
        assertEquals(tvTransport.sortedBy { it.x }, tvTransport)

        val tvUtility = listOf(
            PlayerField.Lyrics, PlayerField.Queue, PlayerField.Favorite, PlayerField.Quality, PlayerField.More
        ).map { requireNotNull(tv.item(it)) }
        assertTrue(tvUtility.map { it.y }.distinct().size == 1)
        assertEquals(tvUtility.sortedBy { it.x }, tvUtility)
    }

    @Test fun defaultGridUsesTailoredDefaultsAndPreservesCustomSavedLayouts() {
        val defaultPortrait = PlayerGrid.defaultGrid(LayoutTarget.TabletPortrait, emptyMap())
        assertEquals(PlayerGrid.tabletPortrait(), defaultPortrait)
        assertTrue(defaultPortrait.usesWaveform)

        val defaultLandscape = PlayerGrid.defaultGrid(LayoutTarget.TabletLandscape, emptyMap())
        assertEquals(PlayerGrid.tabletLandscape(), defaultLandscape)

        val defaultTv = PlayerGrid.defaultGrid(LayoutTarget.TV, emptyMap())
        assertEquals(PlayerGrid.tvStarter(), defaultTv)

        val customBar = TimelineOptions(SeekStyle.Animated, showElapsed = true, showDuration = true)
        val withCustomBar = PlayerGrid.defaultGrid(LayoutTarget.TabletLandscape, emptyMap(), customBar)
        assertEquals(customBar, withCustomBar.item(PlayerField.Timeline)?.timeline)

        // User-saved grids are preserved untouched
        val savedTablet = PlayerGrid.dials(true)
        val savedPhone = PlayerGrid.separateKeys(false)
        val grids = mapOf(
            LayoutTarget.TabletLandscape to savedTablet,
            LayoutTarget.PhonePortrait to savedPhone
        )
        assertSame(savedTablet, PlayerGrid.defaultGrid(LayoutTarget.TabletLandscape, grids, customBar))
        assertSame(savedPhone, PlayerGrid.defaultGrid(LayoutTarget.TabletPortrait, grids, customBar))
    }

    @Test fun adaptiveLayoutMetricsComputesBreakpointsSidebarAndGridColumns() {
        // Phone (< 760dp)
        val phonePortrait = AdaptiveLayoutMetrics(390f, 840f, television = false)
        assertFalse(phonePortrait.isTabletLayout)
        assertFalse(phonePortrait.hasSplitPlayerPanel)
        assertFalse(phonePortrait.isSidebarExpanded)
        assertEquals(0f, phonePortrait.railWidthDp(), 0.001f)
        assertEquals(2, phonePortrait.gridColumns)
        assertEquals(2, phonePortrait.effectiveGridColumns(2))

        val phoneLandscape = AdaptiveLayoutMetrics(740f, 360f, television = false)
        assertFalse(phoneLandscape.isTabletLayout)
        assertEquals(2, phoneLandscape.gridColumns)

        // Tablet compact rail (760dp..1023dp)
        val tabletPortrait = AdaptiveLayoutMetrics(800f, 1280f, television = false)
        assertTrue(tabletPortrait.isTabletLayout)
        assertFalse(tabletPortrait.isLandscape)
        assertFalse(tabletPortrait.hasSplitPlayerPanel)
        assertFalse(tabletPortrait.defaultSidebarExpanded)
        assertFalse(tabletPortrait.isSidebarExpanded)
        assertEquals(72f, tabletPortrait.railWidthDp(), 0.001f)
        assertEquals(3, tabletPortrait.gridColumns)
        assertEquals(3, tabletPortrait.effectiveGridColumns(2))

        // Mid tablet (960dp..1199dp)
        val tabletMedium = AdaptiveLayoutMetrics(980f, 700f, television = false)
        assertTrue(tabletMedium.isTabletLayout)
        assertTrue(tabletMedium.isLandscape)
        assertFalse(tabletMedium.hasSplitPlayerPanel) // < 1024dp
        assertFalse(tabletMedium.defaultSidebarExpanded)
        assertEquals(4, tabletMedium.gridColumns)

        // Split panel height boundary (1024dp x 599dp)
        val shortWide = AdaptiveLayoutMetrics(1024f, 599f, television = false)
        assertTrue(shortWide.isTabletLayout)
        assertTrue(shortWide.defaultSidebarExpanded)
        assertFalse(shortWide.hasSplitPlayerPanel)
        assertEquals(220f, shortWide.railWidthDp(), 0.001f)
        assertEquals(4, shortWide.gridColumns)

        // Portrait >= 1024dp does not enable landscape split panel
        val tallPortrait = AdaptiveLayoutMetrics(1024f, 1366f, television = false)
        assertTrue(tallPortrait.isTabletLayout)
        assertFalse(tallPortrait.isLandscape)
        assertFalse(tallPortrait.hasSplitPlayerPanel)

        // Wide landscape split panel (>= 1024dp x 600dp)
        val wideTablet = AdaptiveLayoutMetrics(1024f, 600f, television = false)
        assertTrue(wideTablet.isTabletLayout)
        assertTrue(wideTablet.hasSplitPlayerPanel)
        assertTrue(wideTablet.isSidebarExpanded)
        assertEquals(220f, wideTablet.railWidthDp(), 0.001f)
        assertEquals(4, wideTablet.gridColumns)

        // Large tablet (>= 1200dp) -> 5 columns
        val largeTablet = AdaptiveLayoutMetrics(1280f, 800f, television = false)
        assertEquals(5, largeTablet.gridColumns)
        assertEquals(5, largeTablet.effectiveGridColumns(2))

        // User sidebar preference override
        assertFalse(largeTablet.withSidebarExpanded(false).isSidebarExpanded)
        assertEquals(72f, largeTablet.withSidebarExpanded(false).railWidthDp(), 0.001f)
        assertTrue(tabletPortrait.withSidebarExpanded(true).isSidebarExpanded)
        assertEquals(220f, tabletPortrait.withSidebarExpanded(true).railWidthDp(), 0.001f)

        // ShelfDisplay adaptation preserves list displays and phone/TV
        val gridShelf = ShelfDisplay(grid = true, columns = 2, rows = 2)
        val listShelf = ShelfDisplay(grid = false, columns = 2, listColumns = 1, rows = 3)
        assertEquals(2, phonePortrait.adaptShelfDisplay(gridShelf).columns)
        assertEquals(3, tabletPortrait.adaptShelfDisplay(gridShelf).columns)
        assertEquals(5, largeTablet.adaptShelfDisplay(gridShelf).columns)
        assertEquals(listShelf, largeTablet.adaptShelfDisplay(listShelf))

        // TV never enters tablet rail/split mode even at 1280dp+
        val tv = AdaptiveLayoutMetrics(1280f, 720f, television = true)
        assertFalse(tv.isTabletLayout)
        assertFalse(tv.hasSplitPlayerPanel)
        assertFalse(tv.isSidebarExpanded)
        assertEquals(0f, tv.railWidthDp(), 0.001f)
        assertEquals(5, tv.gridColumns)
        assertEquals(2, tv.adaptShelfDisplay(gridShelf).columns)
    }
}
