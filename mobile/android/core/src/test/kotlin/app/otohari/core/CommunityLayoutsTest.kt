package app.otohari.core

import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CommunityLayoutsTest {
    @Test fun releaseGalleryOnlyAllowsTheCommunityAssetHostAndRepository() {
        val prefix = "https://github.com/phillip9933/OtoHari-Community/releases/download/gallery/"
        val path = prefix + "classic-v1-layout.json"
        assertEquals(path, galleryURL(path))
        assertNull(galleryURL(prefix + "../bad.json"))
        assertNull(galleryURL(path + "?query=other"))
        val signed = "https://release-assets.githubusercontent.com/github-production-release-asset/1494496880/" +
            "db5d25b0-cd39-4d52-b350-a33969f21c68?sig=test%3D&name=x"
        assertTrue(galleryRedirect(signed))
        assertFalse(galleryRedirect(signed.replace("1494496880", "123")))
        assertFalse(galleryRedirect(signed.replace("https:", "http:")))
        assertFalse(galleryRedirect(signed.replace(".com/", ".com.evil.invalid/")))
        assertFalse(galleryRedirect(path))
    }

    private val record = PlayerGrid.record(true, false).encode().toByteArray()
    private val cd = PlayerGrid.deck(true, MediaPreset.Studio).encode().toByteArray()
    private fun asset(bytes: ByteArray, target: String, style: String?) = JSONObject()
        .put("target", target).put("role", "layout").put("style", style)
        .put("formatVersion", 3).put("bytes", bytes.size).put("url", "files/sample-v1-$target.json")
        .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })

    private fun revision(version: Int, vararg assets: JSONObject) = JSONObject()
        .put("version", version).put("assets", JSONArray(assets.toList()))

    private fun read(vararg versions: JSONObject): List<CommunityLayout> {
        val row = JSONObject().put("name", "Dual").put("id", "dual").put("author", "Mira")
            .put("versions", JSONArray(versions.toList()))
        val catalog = JSONObject().put("schemaVersion", 2).put("designs", JSONArray().put(row))
        return CommunityLayout.read(catalog.toString().toByteArray(), LayoutTarget.TV)
    }

    @Test fun skinCatalogChecksFileVersionAndUsesVisibleMedia() {
        for ((preset, category) in listOf(SkinPreset.Studio to LayoutCategory.Record,
            SkinPreset.Tape to LayoutCategory.Cassette, SkinPreset.Disc to LayoutCategory.CD,
            SkinPreset.Sleeve to LayoutCategory.Standard)) {
            val layout = preset.create(true)
            val bytes = layout.encode().toByteArray()
            val item = asset(bytes, "tv", category.title.lowercase())
            assertNull(read(revision(1, item)).single().verified(bytes))
            item.put("formatVersion", 5)
            val choice = requireNotNull(read(revision(1, item)).single().verified(bytes))
            assertEquals(category, choice.category)
            assertEquals(layout, LayoutShelf.read(LayoutShelf.read(null)!!.adding(choice))!!.copies.single().grid)
            assertNull(read(revision(1, item.put("style", "unsupported"))).single().verified(bytes))
            assertTrue(read(revision(1, item.put("formatVersion", 7))).isEmpty())
            val studio = layout.withStudio(LayoutStudio(remix = listOf("surface")))
            val data = studio.encode().toByteArray()
            val v6 = asset(data, "tv", category.title.lowercase()).put("formatVersion", 6)
            val local = read(revision(1, v6)).single()
            assertEquals(studio, local.verified(data)?.grid)
            assertNull(local.verified(bytes))
        }
    }

    @Test fun themesKeepRevisionsAndRejectInvalidAssetsWithoutChangingLocalEdits() {
        val draft = ThemeDraft.from(DeviceTheme(ThemePreset.Studio), true)
        val bytes = draft.json!!.toByteArray()
        val theme = asset(bytes, "tv", null).apply { remove("target"); put("role", "theme"); put("formatVersion", 1) }
        val tv = asset(cd, "tv", "cd")
        fun list(vararg versions: JSONObject): List<CommunityTheme> {
            val row = JSONObject().put("name", "Duo").put("id", "duo").put("author", "Mira")
                .put("downloads", 17).put("versions", JSONArray(versions.toList()))
            return CommunityTheme.read(JSONObject().put("schemaVersion", 2).put("designs", JSONArray().put(row)).toString().toByteArray())
        }
        val pack = revision(1, tv, theme)
        assertNotNull(read(pack).single().verified(cd))
        val entry = list(pack).single()
        assertNull(entry.verified(bytes.dropLast(1).toByteArray()))
        assertNull(entry.verified(bytes.reversedArray()))
        val first = entry.verified(bytes)!!
        val second = list(revision(2, theme), pack).single().verified(bytes)!!
        val edit = ThemeCopy.local(draft.copy(name = "My edit").applied()!!)!!
        var shelf = ThemeShelf.read(null)!!
        for (item in listOf(first, second, edit)) shelf = ThemeShelf.read(shelf.adding(item)!!)!!
        assertEquals(listOf(first, second, edit), shelf.copies)
        assertEquals("Mira · v2 · 17 downloads", second.credit)
        assertNull(shelf.adding(first))
        assertEquals(listOf(second, edit), ThemeShelf.read(shelf.removing(first.id))!!.copies)
        assertTrue(list(pack, revision(2, tv)).isEmpty())
        assertTrue(list(revision(2, theme, theme)).isEmpty())
        assertTrue(list(revision(2, JSONObject(theme.toString()).put("target", "tv"))).isEmpty())
        assertTrue(list(revision(2, JSONObject(theme.toString()).put("url", "files/../bad.json"))).isEmpty())
        assertNull(ThemeShelf.read("bad"))
    }

    @Test fun offlineCreditUsesDesignDownloadsOnceAcrossTargets() {
        val row = JSONObject().put("name", "Dual").put("id", "dual").put("author", "Mira")
            .put("downloads", 17).put("likes", 40)
            .put("versions", JSONArray().put(revision(2, asset(cd, "tv", "cd").put("downloads", 3), asset(record, "phone-landscape", "record"))))
        val catalog = JSONObject().put("schemaVersion", 2).put("designs", JSONArray().put(row))
        for ((target, data) in listOf(LayoutTarget.TV to cd, LayoutTarget.PhoneLandscape to record)) {
            val choice = CommunityLayout.read(catalog.toString().toByteArray(), target).single().verified(data)!!
            val saved = LayoutShelf.read(null)!!.adding(choice)!!
            assertEquals("Mira · v2 · 17 downloads", LayoutShelf.read(saved)!!.copies.single().subtitle)
            val legacy = saved.replace("17 downloads", "40 likes")
            assertEquals("Mira · v2", LayoutShelf.read(legacy)!!.copies.single().subtitle)
        }
        for (count in listOf(1, 0, -1, "12", null)) {
            row.put("downloads", count)
            val choice = CommunityLayout.read(catalog.toString().toByteArray(), LayoutTarget.TV).single().verified(cd)!!
            assertEquals("Mira · v2" + when (count) {
                1 -> " · 1 download"
                0 -> " · 0 downloads"
                else -> ""
            }, choice.subtitle)
        }
    }

    @Test fun latestVersionResolvesBeforeTargetAndCategory() {
        val tv = asset(cd, "tv", "cd")
        val wide = asset(record, "phone-landscape", null)
        val old = revision(1, tv, wide)
        val first = requireNotNull(read(old).single().verified(cd))
        assertEquals(LayoutCategory.CD, first.category)
        val updated = read(revision(2, wide), old).single()
        val second = requireNotNull(updated.verified(record))
        assertEquals(LayoutCategory.Record, second.category)
        assertEquals(LayoutTarget.PhoneLandscape, second.target)
        assertNotEquals(first.id, second.id)
        val previous = requireNotNull(LayoutShelf.read(null)!!.adding(first))
        val both = requireNotNull(LayoutShelf.read(previous)!!.adding(second))
        assertEquals(2, LayoutShelf.read(both)!!.copies.size)
        assertTrue(read(old, revision(2, asset(record, "phone-portrait", null))).isEmpty())
    }

    @Test fun verifiedSourceTargetAppearanceSurvivesSavingCopyingAndEditingButIsNotShared() {
        val base = PlayerGrid.deck(true, false).putting(PlayerTile(PlayerField.Volume, 6, 0, 6, 6, rotary = true))!!
        val bytes = base.encode().toByteArray()
        val wide = asset(bytes, "phone-landscape", "cassette")
        val settings = JSONObject().put("deckColor", "#228984").put("tapeColor", "#B53D64").put("knobOnly", true)
        val map = JSONObject().put("phone-landscape", settings)
        val revision = revision(2, wide).put("appearance", map)
        val item = read(revision).single()
        assertNull(item.verified(bytes.copyOf().apply { this[3] = 1 }))
        val choice = item.verified(bytes)!!
        assertEquals(LayoutTarget.PhoneLandscape, choice.target)
        val grid = choice.grid
        val art = grid.item(PlayerField.Artwork)!!
        val volume = grid.item(PlayerField.Volume)!!
        assertEquals("#228984", art.artwork.deckColor)
        assertEquals("#B53D64", art.artwork.tapeColor)
        assertTrue(volume.knobOnly)
        val local = LayoutChoice.saved("TV copy", LayoutTarget.TV, grid)!!
        val shelf = LayoutShelf.read(LayoutShelf.read(null)!!.adding(choice))!!
        val copies = LayoutShelf.read(shelf.adding(local))!!.copies
        assertEquals(2, copies.size)
        assertTrue(copies.all { it.grid.tiles == grid.tiles })
        assertEquals(grid.tiles, DeviceLayout.read(DeviceLayout.encode(grid))!!.tiles)
        assertEquals(base.tiles, DeviceLayout.read(base.encode())!!.tiles)
        assertEquals(base.tiles, PlayerGrid.decode(grid.encode())!!.tiles)
        assertEquals(base.tiles, PlayerLayoutCode.read(PlayerLayoutCode.encode(grid)!!)!!.tiles)
        assertNull(PlayerLayoutCode.read(DeviceLayout.encode(grid)))
        assertNull(PlayerGrid.decode(JSONObject(base.encode()).put("appearance", settings).toString()))
        val cdGrid = grid.putting(art.copy(artwork = art.artwork.copy(style = "cd")))!!
        assertEquals("#228984", cdGrid.item(PlayerField.Artwork)!!.artwork.deckColor)
        assertNull(cdGrid.item(PlayerField.Artwork)!!.artwork.tapeColor)
        val plain = grid.putting(art.copy(artwork = art.artwork.copy(style = "cover")))!!
            .putting(volume.copy(rotary = false))!!
        assertFalse(plain.hasDeviceAppearance)
        assertEquals(grid.tiles, GridHistory(grid).edit(plain).undo().grid.tiles)
        val exact = revision(3, wide, asset(cd, "tv", "cd")).put("appearance", map)
        assertFalse(read(revision, exact).single().verified(cd)!!.grid.hasDeviceAppearance)
        assertFalse(read(revision, revision(4, wide)).single().verified(bytes)!!.grid.hasDeviceAppearance)
    }

    @Test fun rejectsBrokenMetadataAndIncompatibleControls() {
        val tv = asset(cd, "tv", "cd")
        fun design(value: JSONObject) = read(revision(1, tv).put("appearance", value))
        for (bad in listOf(JSONObject(), JSONObject().put("knobOnly", 1), JSONObject().put("knobOnly", false),
            JSONObject().put("deckColor", "#abc"), JSONObject().put("tapeColor", "123456"),
            JSONObject().put("buttonColor", "#228984"))) {
            assertTrue(design(JSONObject().put("tv", bad)).isEmpty())
        }
        val color = JSONObject().put("deckColor", "#FFccAA")
        assertTrue(design(JSONObject().put("phone-portrait", color)).isEmpty())
        assertEquals("#FFccAA", design(JSONObject().put("tv", color)).single().verified(cd)!!
            .grid.item(PlayerField.Artwork)!!.artwork.deckColor)
        assertNull(design(JSONObject().put("tv", JSONObject().put("tapeColor", "#112233"))).single().verified(cd))
        val dial = JSONObject().put("tv", JSONObject().put("knobOnly", true))
        assertTrue(design(dial).single().verified(cd)!!.grid.item(PlayerField.Volume)!!.knobOnly)
        val noDial = PlayerGrid.deck(true, MediaPreset.Studio).removing(PlayerField.Volume)!!.encode().toByteArray()
        assertNull(read(revision(1, asset(noDial, "tv", "cd")).put("appearance", dial)).single().verified(noDial))
    }

    @Test fun invalidAndAmbiguousAssetsCannotReplaceADesign() {
        val tv = asset(cd, "tv", "cd")
        val item = read(revision(1, tv)).single()
        assertNull(item.verified(cd.dropLast(1).toByteArray()))
        assertNull(item.verified(cd.copyOf().apply { this[5] = 0 }))
        assertNull(read(revision(1, asset(cd, "tv", "record"))).single().verified(cd))
        assertTrue(read(revision(1, tv, tv)).isEmpty())
        assertTrue(read(revision(1, tv), revision(1, tv)).isEmpty())
        assertTrue(read(revision(1, tv.put("url", "https://example.org/file.json"))).isEmpty())
        assertTrue(read(revision(1, tv.put("url", "files/../secret.json"))).isEmpty())
        assertTrue(read(revision(1, asset(cd, "tv", "cd").put("formatVersion", 2))).isEmpty())
    }
}
