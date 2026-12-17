package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

enum class PanelSurface { Solid, Glass, Blur }
enum class ScreenMotion(val duration: Int) { Off(0), Quick(160), Gentle(280) }

/** These choices belong to this installation. Account themes and player layouts have their own stores. */
data class InterfaceAppearance(
    val surface: PanelSurface = PanelSurface.Solid,
    val blur: Int = 14,
    val motion: ScreenMotion = ScreenMotion.Quick,
    val floating: Boolean = false,
    val tabs: List<String> = defaultTabs
) {
    init {
        require(blur in 0..24 && tabs.size <= MAX_TABS && tabs.distinct() == tabs && destinations.containsAll(tabs))
    }
    fun resetStyle() = InterfaceAppearance(floating = floating, tabs = tabs)
    fun encode() = JSONObject().put("surface", surface.name.lowercase()).put("blur", blur)
        .put("motion", motion.name.lowercase()).put("bar", if (floating) "floating" else "docked")
        .put("tabs", JSONArray(tabs)).toString()

    companion object {
        const val MAX_TABS = 5
        val defaultTabs = listOf("home", "library", "search", "discover", "requests")
        val destinations = defaultTabs + listOf("playlists", "artists", "albums", "tracks", "genres", "offline", "settings")

        fun restore(json: String?, legacy: Boolean = false): InterfaceAppearance {
            if (json.isNullOrBlank() || json.length > 4096) return InterfaceAppearance()
            val row = try { JSONObject(json) } catch (_: org.json.JSONException) { return InterfaceAppearance() }
            val material = row.opt("surface")
            val surface = when {
                legacy -> if (material == "glass") PanelSurface.Blur else PanelSurface.Solid
                material == "glass" -> PanelSurface.Glass
                material == "blur" -> PanelSurface.Blur
                else -> PanelSurface.Solid
            }
            val strength = (row.opt("blur") as? Number)?.toDouble()?.takeIf { it % 1 == 0.0 }
            val motion = ScreenMotion.entries.firstOrNull { it.name.lowercase() == row.opt("motion") }
            val tabs = row.optJSONArray("tabs")?.let { a ->
                (0 until a.length()).mapNotNull { a.opt(it) as? String }
                    .filter { it in destinations }.distinct().take(MAX_TABS)
            }
            return InterfaceAppearance(surface, strength?.toInt()?.coerceIn(0, 24) ?: 14,
                motion ?: ScreenMotion.Quick, row.opt("bar") == "floating", tabs ?: defaultTabs)
        }
    }
}
