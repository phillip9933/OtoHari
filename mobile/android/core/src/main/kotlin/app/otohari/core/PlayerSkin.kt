package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

val PlayerTile.individualKey get() = keyArt != null || appearance.customKey ||
    appearance.buttonColor != null || appearance.buttonIconColor != null

fun PlayerTile.inheritsFinish(skin: PlayerSkin?) = skin != null && skin.keyFor(field) != "original" && !individualKey

val PlayerGrid.hasFinish get() = skin != null || item(PlayerField.Artwork)?.playerFinish != null ||
    transportKeys.any { it.buttonStyle != null || it.buttonFinish != null }

// An explicit Theme choice clears the older background finish, even on a layout
// whose surface already says theme. Merely opening it must preserve that finish.
fun PlayerGrid.selectSurface(value: String): PlayerGrid {
    val current = skin ?: PlayerSkin()
    if ("background" in current.locks) return this
    val selected = if (value == current.surface) this else withSkin(current.copy(surface = value))
    if (value != "theme" || item(PlayerField.Artwork)?.playerFinish == null) return selected
    return selected.styleItems(setOf(PlayerField.Artwork.id)) { it.copy(playerFinish = null) }
}

fun PlayerGrid.applyingFinish(source: PlayerGrid): PlayerGrid {
    val from = source.skin ?: PlayerSkin()
    val existing = skin ?: PlayerSkin()
    val next = existing.restyled(from)
    val destination = if (next == existing) this else withSkin(next)
    val art = source.item(PlayerField.Artwork)
    val affected = transportKeys.mapTo(mutableSetOf(PlayerField.Artwork.id)) { it.id }
    return destination.styleItems(affected) { tile ->
        val match = source.item(tile.field) ?: source.item(PlayerField.Transport)
            ?: source.item(PlayerField.Toggle)?.takeIf { tile.field.centerKey || tile.field == PlayerField.Transport }
        when {
            tile.field == PlayerField.Artwork -> if ("background" in existing.locks) tile else tile.copy(playerFinish = art?.playerFinish)
            tile.individualKey || next.keyFor(tile.field) != "original" || match == null -> tile
            else -> tile.copy(buttonStyle = match.buttonStyle ?: art?.artwork?.defaultKey, buttonFinish = match.buttonFinish)
        }
    }
}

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
    val locks: Set<String> = emptySet(),
    val cropX: Int? = null,
    val cropY: Int? = null
) {
    init {
        require(surface in surfaces && media in mediaTypes && card in cards && keys in finishes)
        require((center == null || center in finishes) && zoom in 100..200 && depth in 0..5)
        require((cropX == null || cropX in 0..100) && (cropY == null || cropY in 0..100))
        require(locks.all { it in layers })
    }

    val focusX get() = cropX ?: 50
    val focusY get() = cropY ?: if (media == "tape") 39 else 50
    val lcdCard get() = LcdPanel.entries.firstOrNull { card == "lcd-" + it.name.lowercase() }

    // Fractions of the original square cover. Percentages address only overflow,
    // so 0 and 100 always sit flush with the edges at any magnification.
    fun coverWindow(aspect: Float = 1f): CoverWindow {
        val ratio = when (media) {
            "tape" -> 74.6f / 12f
            "sleeve", "meters" -> aspect.takeIf { it.isFinite() && it > 0f } ?: 1f
            else -> 1f
        }
        val side = 100f / zoom
        val w = side * minOf(1f, ratio)
        val h = side * minOf(1f, 1f / ratio)
        return CoverWindow((1f - w) * focusX / 100f, (1f - h) * focusY / 100f, w, h)
    }

    /** Drag relative to the square source. Preserve implicit defaults on an untouched axis. */
    fun movingCover(dx: Float, dy: Float, aspect: Float = 1f): PlayerSkin {
        val window = coverWindow(aspect)
        fun move(saved: Int?, focus: Int, shift: Float, visible: Float): Int? {
            if (visible >= 1f || !shift.isFinite() || shift == 0f) return saved
            val next = (focus + 100f * shift / (1f - visible)).roundToInt().coerceIn(0, 100)
            return if (next == focus) saved else next
        }
        return copy(cropX = move(cropX, focusX, dx, window.width), cropY = move(cropY, focusY, dy, window.height))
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
        cropX?.let { put("cropX", it) }
        cropY?.let { put("cropY", it) }
        if (!spin) put("spin", false)
        if (depth != 3) put("depth", depth)
        if (!lamp) put("lamp", false)
        if (locks.isNotEmpty()) put("locks", JSONArray(locks.sorted()))
    }

    companion object {
        val surfaces = listOf("theme", "walnut", "silver", "graphite", "leather", "paper", "petrol", "midnight")
        val mediaTypes = listOf("original", "realistic", "tape", "sleeve", "meters", "cd", "spectrum", "glass", "desktop")
        val cards = listOf("none", "paper", "amber", "frosted", "petrol") +
            LcdPanel.entries.map { "lcd-" + it.name.lowercase() }
        val finishes = listOf("original", "silver", "gold", "graphite", "ivory", "piano", "flat", "glass")
        val layers = linkedMapOf("media" to "Artwork", "card" to "Track card", "controls" to "Playback buttons",
            "shortcuts" to "Shortcuts", "background" to "Background")
        private val fields = setOf("surface", "media", "card", "keys", "center", "zoom", "spin", "depth", "lamp", "locks", "cropX", "cropY")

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
                if (json.has("lamp")) json.get("lamp") as Boolean else true, locks,
                if (json.has("cropX")) json.get("cropX") as Int else null,
                if (json.has("cropY")) json.get("cropY") as Int else null
            )
        }
    }
}

data class CoverWindow(val left: Float, val top: Float, val width: Float, val height: Float)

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

    companion object {
        // Continue to decode older skins without advertising their retired designs.
        val offered = listOf(Studio, Tape)
    }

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
