package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class EditorCompatibilityTest {
    private val original = PlayerGrid.starter(false)
    private val playback = SkinPreset.Studio.create(false)

    private fun JSONObject.tile(field: PlayerField) = getJSONArray("sections").let { sections ->
        (0 until sections.length()).map { sections.getJSONObject(it) }.first { it.getString("id") == field.id }
    }

    @Test fun oldWebExtrasUpgradeOnlyDuringExplicitImport() {
        val json = JSONObject(original.encode())
        json.tile(PlayerField.Title).put("showLabel", true).put("labelName", "Now")
            .put("labelPosition", "above").put("contentWidth", 72).put("padding", 1.25).put("icon", "heart")
        assertNull(PlayerGrid.decode(json.toString()))
        val upgraded = requireNotNull(PlayerLayoutCode.read(json.toString()))
        val title = requireNotNull(upgraded.item(PlayerField.Title))
        assertEquals(1.25f, title.contentPadding)
        assertEquals("Now", title.buttonLabel)
        assertEquals("heart", title.appearance.glyph)
        assertEquals(72, title.appearance.contentWidth)
        assertEquals(6, JSONObject(upgraded.encode()).getInt("version"))
        assertEquals(upgraded, PlayerGrid.decode(upgraded.encode()))
        assertEquals(upgraded, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(upgraded))))
        assertEquals(3, JSONObject(original.encode()).getInt("version"))
    }

    @Test fun strictSchemasRejectInvalidExtrasAndDowngrades() {
        for ((field, key, value) in listOf(
            Triple(PlayerField.Title, "contentWidth", 19), Triple(PlayerField.Title, "contentWidth", 100.1),
            Triple(PlayerField.Title, "padding", 32.5), Triple(PlayerField.Title, "padding", "0.5"),
            Triple(PlayerField.Title, "icon", "unknown"), Triple(PlayerField.Artwork, "icon", "heart"),
            Triple(PlayerField.Title, "customKey", true), Triple(PlayerField.Toggle, "customKey", false)
        )) {
            val json = JSONObject(original.encode())
            json.tile(field).put(key, value)
            assertNull(PlayerLayoutCode.read(json.toString()))
            assertNull(PlayerGrid.decode(json.put("version", 6).toString()))
        }
        val custom = JSONObject(original.encode())
        custom.tile(PlayerField.Toggle).put("customKey", true)
        assertNull(PlayerLayoutCode.read(custom.toString()))
        val v5 = JSONObject(playback.encode())
        v5.tile(PlayerField.Title).put("icon", "heart")
        assertNull(PlayerLayoutCode.read(v5.toString()))
    }

    @Test fun oldWebRowsAndNativePlayIconsRemainDistinct() {
        fun single(field: PlayerField, id: String, setting: Any): String {
            val row = JSONObject().put("id", field.id).put("title", "").put("preview", true)
                .put("grid", JSONObject().put("x", 0).put("y", 0).put("w", 8).put("h", 8)).put(id, setting)
            return JSONObject().put("format", "droppedneedle-player-layout").put("version", 3)
                .put("sections", org.json.JSONArray().put(row)).toString()
        }
        for (field in PlayerField.entries.filterNot { it.ambient }) {
            val label = single(field, "labelName", "Caption")
            assertEquals("Label $field", field.canLabel, PlayerLayoutCode.read(label) != null)
            val width = requireNotNull(PlayerLayoutCode.read(single(field, "contentWidth", 100)))
            assertEquals(width, PlayerGrid.decode(width.encode()))
            assertEquals(6, JSONObject(width.encode()).getInt("version"))
            val icon = single(field, "icon", "default")
            assertEquals("Default icon $field", field.canChooseIcon, PlayerLayoutCode.read(icon) != null)
            val play = single(field, "icon", "play")
            assertEquals("Play icon $field", field.centerKey || field == PlayerField.Transport, PlayerGrid.decode(play) != null)
        }
        for (name in TileAppearance.glyphs) {
            val file = requireNotNull(PlayerLayoutCode.read(single(PlayerField.Title, "icon", name)))
            assertEquals(name, file.item(PlayerField.Title)?.appearance?.glyph)
            assertEquals(file, PlayerGrid.decode(file.encode()))
        }
    }

    @Test fun waveformReplacesTheRotarySeekAndKeepsTimeSettings() {
        val rotary = PlayerTile(PlayerField.Timeline, 0, 0, 8, 8, rotary = true,
            timeline = TimelineOptions(showElapsed = false, showRemaining = true))
        val bar = rotary.withSeekStyle(SeekStyle.Waveform)
        assertEquals(false, bar.rotary)
        assertFalse(bar.timeline.elapsed)
        assertTrue(bar.timeline.remaining)
        assertEquals(SeekStyle.Waveform, bar.timeline.style)
    }

    @Test fun legacyFinishPreservesMediaSlotsLocksAndCustomKeys() {
        val template = PlayerGrid.classicRecord(false)
        val next = playback.styleItems(setOf(PlayerField.Toggle.id)) {
            it.copy(appearance = it.appearance.copy(customKey = true))
        }
        val applied = next.applyingFinish(template)
        assertEquals(next.item(PlayerField.Toggle), applied.item(PlayerField.Toggle))
        assertEquals(next.item(PlayerField.Artwork)?.artwork, applied.item(PlayerField.Artwork)?.artwork)
        assertEquals(next.skin?.media, applied.skin?.media)
        assertEquals(PlayerFinish.Walnut, applied.item(PlayerField.Artwork)?.playerFinish)
        assertEquals(DeckKeyStyle.Push, applied.item(PlayerField.Previous)?.buttonStyle)
        assertEquals(applied, PlayerGrid.decode(applied.encode()))
        assertNull(applied.selectSurface("theme").item(PlayerField.Artwork)?.playerFinish)
        val locked = next.withSkin(next.skin!!.copy(locks = setOf("background", "controls")))
        assertEquals(locked, locked.applyingFinish(template))
    }
}
