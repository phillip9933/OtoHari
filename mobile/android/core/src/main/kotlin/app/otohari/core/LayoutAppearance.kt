package app.otohari.core

import org.json.JSONObject

/** Builder metadata travels with one resolved target. It is never part of the original v3 bytes. */
internal class LayoutAppearance private constructor(
    private val deck: String?, private val tape: String?, private val dial: Boolean
) {
    fun apply(grid: PlayerGrid): PlayerGrid {
        var next = grid
        if (deck != null || tape != null) {
            val tile = requireNotNull(grid.item(PlayerField.Artwork))
            val art = tile.artwork.copy(deckColor = deck, tapeColor = tape)
            require(art.valid)
            next = requireNotNull(next.putting(tile.copy(artwork = art)))
        }
        if (dial) {
            val volume = requireNotNull(grid.item(PlayerField.Volume))
            require(volume.rotary == true)
            next = requireNotNull(next.putting(volume.copy(knobOnly = true)))
        }
        return next
    }

    companion object {
        fun read(row: JSONObject): LayoutAppearance {
            require(row.length() > 0 && row.keys().asSequence().all { it in setOf("deckColor", "tapeColor", "knobOnly") })
            fun color(key: String): String? = if (!row.has(key)) null else (row.get(key) as String).also {
                require(TileAppearance.color.matches(it))
            }
            require(!row.has("knobOnly") || row.get("knobOnly") == true)
            return LayoutAppearance(color("deckColor"), color("tapeColor"), row.has("knobOnly"))
        }

        fun selected(revision: JSONObject, targets: Set<LayoutTarget>, target: LayoutTarget): LayoutAppearance? {
            if (!revision.has("appearance")) return null
            val map = revision.getJSONObject("appearance")
            require(map.length() in 1..targets.size)
            var chosen: LayoutAppearance? = null
            for (key in map.keys()) {
                val source = requireNotNull(LayoutTarget.restore(key))
                require(source in targets)
                val appearance = read(map.getJSONObject(key))
                if (source == target) chosen = appearance
            }
            return chosen
        }
    }
}

val PlayerGrid.hasDeviceAppearance: Boolean get() {
    val art = item(PlayerField.Artwork)?.artwork
    return art?.deckColor != null || art?.tapeColor != null || item(PlayerField.Volume)?.knobOnly == true
}

/** An atomic local value, including the existing QR compression for shelf copies.
 * Old saves without custom appearance remain byte-compatible. */
object DeviceLayout {
    fun encode(grid: PlayerGrid, compact: Boolean = false): String {
        val payload = (if (compact) PlayerLayoutCode.encode(grid) else null) ?: grid.encode()
        if (!grid.hasDeviceAppearance) return payload
        val art = grid.item(PlayerField.Artwork)?.artwork
        val settings = JSONObject().put("deckColor", art?.deckColor).put("tapeColor", art?.tapeColor)
        if (grid.item(PlayerField.Volume)?.knobOnly == true) settings.put("knobOnly", true)
        return JSONObject().put("deviceLayout", 1).put("payload", payload).put("appearance", settings).toString()
    }

    fun read(raw: String?): PlayerGrid? = runCatching {
        if (raw == null || raw.length > 140000) return null
        PlayerLayoutCode.read(raw)?.let { return it }
        val row = JSONObject(raw)
        require(row.length() == 3 && row.get("deviceLayout") == 1)
        val grid = requireNotNull(PlayerLayoutCode.read(row.get("payload") as String))
        LayoutAppearance.read(row.getJSONObject("appearance")).apply(grid)
    }.getOrNull()
}
