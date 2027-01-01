package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Keep the vectors identical to OtoHari-Community/test/fixtures/player-layouts.json. */
class LayoutContractTest {
    @Test fun versionedCommunityExportsPreserveThePlayer() {
        val text = requireNotNull(javaClass.getResourceAsStream("/player-layouts.json")).bufferedReader().use { it.readText() }
        val samples = JSONArray(text)
        for (i in 0 until samples.length()) {
            val input = samples.getJSONObject(i)
            val version = input.getInt("version")
            val grid = requireNotNull(PlayerGrid.decode(input.toString())) { "Could not read v$version" }
            val saved = JSONObject(grid.encode())
            assertEquals(maxOf(3, version), saved.getInt("version"))
            assertEquals(grid, PlayerGrid.decode(saved.toString()))
            when (version) {
                2 -> assertEquals(8, grid.item(PlayerField.Toggle)!!.w)
                3 -> {
                    assertNull(grid.skin)
                    assertEquals("walnut", saved.getJSONArray("sections").getJSONObject(0).getString("artworkFinish"))
                }
                5 -> assertEquals(0.5, saved.getJSONArray("sections").getJSONObject(0).getDouble("borderWidth"), 0.0)
                6 -> assertEquals("enamel", grid.item(PlayerField.Toggle)!!.keyArt)
            }
            assertNull(PlayerGrid.decode(input.put("unsupportedField", true).toString()))
        }
    }
}
