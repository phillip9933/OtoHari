package app.otohari.core

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GridStudioTest {
    private val player = SkinPreset.Studio.create(false)
    private val title = PlayerField.Title.id
    private val favorite = PlayerField.Favorite.id
    private val studio = player.saveGroup("  Front  ", setOf(title, favorite))!!
        .styleItems(setOf(title)) { it.copy(typeArt = "poster", rim = "above") }
        .styleItems(setOf(favorite)) { it.copy(keyArt = "chrome") }

    @Test fun rimStaysOnTheSpindleWhenTheFullDeckIsVisible() {
        val grid = SkinPreset.Studio.create(true)
        val art = grid.item(PlayerField.Artwork)!!
        val caption = grid.item(PlayerField.Title)!!.copy(rim = "above")
        val original = art.rimFor(caption, grid.skin, 750f, 400f)!!
        val fitted = art.rimFor(caption, grid.skin, 750f, 400f, framing = StudioFraming.FullDeck)!!
        assertEquals(200f - 400f * .17758f, original.cx, .01f)
        assertEquals(200f - 400f * .02215f, original.cy, .01f)
        assertEquals(210f - 416f * .082f, fitted.cx, .01f)
        assertEquals(200f + 416f * .015f, fitted.cy, .01f)
        assertEquals(original.size * 1.04f / 1.19f, fitted.size, .01f)
    }

    @Test fun newLayoutEditsSurviveFileQrAndHistory() {
        val saved = studio.withStudio(studio.studio.copy(remix = listOf("record", "arm"), followArm = false))
        assertEquals("Front", saved.studio.groups.single().name)
        assertEquals(saved, PlayerGrid.decode(saved.encode()))
        assertEquals(6, JSONObject(saved.encode()).getInt("version"))
        assertEquals(5, JSONObject(player.encode()).getInt("version"))
        assertEquals(saved, PlayerLayoutCode.read(requireNotNull(PlayerLayoutCode.encode(saved))))
        assertEquals(player, GridHistory(player).edit(saved).undo().grid)
        val normal = PlayerGrid.starter(false)
        val explicit = normal.withStudio(LayoutStudio(remix = emptyList()))
        assertEquals(explicit, PlayerGrid.decode(explicit.encode()))
        assertEquals(normal.encode(), explicit.withStudio(LayoutStudio()).encode())
    }

    @Test fun bandsReorderAtomicallyAndStayEditable() {
        val rows = studio.stackRows()
        assertTrue(rows.size >= 3)
        for(i in 0 until rows.lastIndex) {
            val swapped = studio.moveStack(i, 1)!!
            assertEquals(rows[i], swapped.stackRows()[i+1])
            assertEquals(studio, swapped.moveStack(i+1,-1))
            assertEquals(swapped, PlayerGrid.decode(swapped.encode()))
        }
        val locked = studio.withSkin(player.skin!!.copy(locks = setOf("card")))
        assertNull(locked.moveStack(rows.indexOfFirst { title in it }, -1))
        assertNull(locked.saveGroup("Edit", setOf(title)))
        assertNull(studio.moveStack(0,-1))
        assertNull(studio.moveStack(0,2))
    }

    @Test fun referencesFollowSlotsSurvivePartialRemovalAndNeverDangle() {
        val swapped = studio.changingShortcut(PlayerField.Favorite, PlayerField.Sleep)!!
        assertTrue(PlayerField.Sleep.id in swapped.studio.groups.single().items)
        val noArt = swapped.removing(PlayerField.Artwork)!!
        assertNull(noArt.item(title)!!.rim)
        val remaining = noArt.removing(PlayerField.Sleep)!!
        assertEquals(listOf(title), remaining.studio.groups.single().items)
        assertEquals(remaining, PlayerGrid.decode(remaining.encode()))
        assertTrue(remaining.removing(title)!!.studio.groups.isEmpty())
        assertNull(studio.putting(studio.item(PlayerField.Artist)!!.copy(rim = "above")))
        assertNull(studio.saveGroup("",setOf(title)))
        assertNull(studio.saveGroup("Bad",setOf("missing")))
    }

    @Test fun rejectMismatchesAndUndeclaredFields() {
        fun invalid(change: (JSONObject)->Unit) {
            assertNull(PlayerGrid.decode(JSONObject(studio.encode()).apply(change).toString()))
        }
        invalid { it.put("version",5) }
        invalid { it.getJSONObject("studio").put("remoteUrl","invalid") }
        invalid { it.getJSONObject("studio").put("followArm",0) }
        invalid { it.getJSONObject("studio").put("remix",org.json.JSONArray(listOf("card","card"))) }
        invalid { it.getJSONObject("studio").getJSONArray("groups").getJSONObject(0).getJSONArray("items").put("missing") }
        invalid { it.getJSONArray("sections").getJSONObject(0).put("rim","all") }
        invalid { it.getJSONArray("sections").getJSONObject(0).put("keyArt","chrome") }
        assertNull(PlayerGrid.decode(JSONObject(player.encode()).put("version",6).toString()))
    }
}
