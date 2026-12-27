package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** Explicit opt-in. Older grids don't acquire a skin when two tile colors happen to match. */
data class PlayerSkin(
    val surface: String = "theme",
    val media: String = "original",
    val card: String = "none",
    val keys: String = "original",
    val center: String? = null,
    val zoom: Int = 100,
    val spin: Boolean = true,
    val depth: Int = 3,
    val lamp: Boolean = true,
    val locks: Set<String> = emptySet()
) {
    init {
        require(surface in surfaces && media in mediaTypes && card in cards && keys in finishes)
        require((center == null || center in finishes) && zoom in 100..200 && depth in 0..5)
        require(locks.all { it in layers })
    }

    fun keyFor(field: PlayerField): String = if (field.skinLayer != "controls") "original"
        else if (field.centerKey) center ?: keys else keys

    fun restyled(design: PlayerSkin) = copy(
        surface = if ("background" in locks) surface else design.surface,
        keys = if ("controls" in locks) keys else design.keys
    )

    internal fun encode(): JSONObject = JSONObject().apply {
        put("surface", surface)
        put("media", media)
        put("card", card)
        put("keys", keys)
        center?.let { put("center", it) }
        if (zoom != 100) put("zoom", zoom)
        if (!spin) put("spin", false)
        if (depth != 3) put("depth", depth)
        if (!lamp) put("lamp", false)
        if (locks.isNotEmpty()) put("locks", JSONArray(locks.sorted()))
    }

    companion object {
        val surfaces = listOf("theme", "walnut", "silver", "graphite", "leather", "paper", "petrol", "midnight")
        val mediaTypes = listOf("original", "realistic", "tape", "sleeve", "meters", "cd", "spectrum", "glass", "desktop")
        val cards = listOf("none", "paper", "amber", "frosted", "petrol")
        val finishes = listOf("original", "silver", "gold", "graphite", "ivory", "piano", "flat", "glass")
        val layers = linkedMapOf("media" to "Artwork", "card" to "Track card", "controls" to "Playback buttons",
            "shortcuts" to "Shortcuts", "background" to "Background")
        private val fields = setOf("surface", "media", "card", "keys", "center", "zoom", "spin", "depth", "lamp", "locks")

        internal fun read(json: JSONObject): PlayerSkin {
            require(json.keys().asSequence().all { it in fields })
            val locks = if (!json.has("locks")) emptySet() else {
                val list = json.getJSONArray("locks")
                require(list.length() <= layers.size)
                List(list.length()) { list.get(it) as String }.toSet().also { require(it.size == list.length()) }
            }
            return PlayerSkin(
                json.get("surface") as String, json.get("media") as String,
                json.get("card") as String, json.get("keys") as String,
                if (json.has("center")) json.get("center") as String else null,
                if (json.has("zoom")) json.get("zoom") as Int else 100,
                if (json.has("spin")) json.get("spin") as Boolean else true,
                if (json.has("depth")) json.get("depth") as Int else 3,
                if (json.has("lamp")) json.get("lamp") as Boolean else true, locks
            )
        }
    }
}

enum class SkinPreset(val title: String, val design: PlayerSkin) {
    Studio("Studio 33", PlayerSkin("walnut", "realistic", "paper", "silver")),
    Tape("Tape deck", PlayerSkin("petrol", "tape", "petrol", "piano")),
    Sleeve("Sleeve", PlayerSkin("paper", "sleeve", "none", "flat")),
    HiFi("Hi-Fi", PlayerSkin("graphite", "meters", "amber", "silver")),
    Disc("Discman", PlayerSkin("silver", "cd", "none", "graphite")),
    Afterglow("Afterglow", PlayerSkin("midnight", "spectrum", "amber", "graphite")),
    Glass("Glass", PlayerSkin("midnight", "glass", "frosted", "glass")),
    Desktop("Desktop", PlayerSkin("graphite", "desktop", "amber", "piano")),
    Remix("Remix", PlayerSkin("leather", "meters", "paper", "gold"));

    fun create(wide: Boolean): PlayerGrid = PlayerGrid.skinTemplate(wide, design)
}

val PlayerField.centerKey get() = this == PlayerField.Toggle || this == PlayerField.Play || this == PlayerField.Pause
val PlayerField.skinLayer get() = when (this) {
    PlayerField.Fireplace -> "background"
    PlayerField.Artwork -> "media"
    PlayerField.Title, PlayerField.Artist, PlayerField.TrackInfo, PlayerField.Album, PlayerField.Favorite,
    PlayerField.Timeline, PlayerField.Seek -> "card"
    PlayerField.Toggle, PlayerField.Play, PlayerField.Pause, PlayerField.Previous, PlayerField.Next,
    PlayerField.Transport -> "controls"
    else -> "shortcuts"
}
