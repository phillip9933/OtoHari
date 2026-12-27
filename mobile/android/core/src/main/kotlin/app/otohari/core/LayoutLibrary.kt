package app.otohari.core

import org.json.JSONObject
import java.util.UUID

enum class LayoutCategory(val title: String) {
    Standard("Standard"), Cassette("Cassette"), Record("Record"), CD("CD");

    companion object {
        fun of(grid: PlayerGrid): LayoutCategory {
            val art = grid.item(PlayerField.Artwork) ?: return Standard
            val media = grid.skin?.media?.takeUnless { it == "original" } ?: art.artwork.style
            return when (media) {
                "tape", "cassette" -> Cassette
                "realistic", "turntable", "record" -> Record
                "cd" -> CD
                else -> Standard
            }
        }
    }
}

/** A copy belongs to one window target. Never mutate the source when editing a fallback. */
data class LayoutChoice(val id: String, val name: String, val target: LayoutTarget, val grid: PlayerGrid,
                        val subtitle: String, val removable: Boolean = false) {
    val category get() = LayoutCategory.of(grid)

    fun label(forTarget: LayoutTarget) =
        if (target == forTarget) subtitle else "$subtitle · Scaled from " + target.title

    companion object {
        fun builtIns(target: LayoutTarget): List<LayoutChoice> = buildList {
            val wide = target.wide
            fun preset(name: String, grid: PlayerGrid) {
                add(LayoutChoice("preset:$name", name, target, grid, "Built-in"))
            }
            preset("Starter", PlayerGrid.starter(wide))
            preset("Artwork focus", PlayerGrid.starter(wide, focus = true))
            preset("Dials", PlayerGrid.dials(wide))
            preset("Separate keys", PlayerGrid.separateKeys(wide))
            for (deck in MediaPreset.entries) preset(deck.title, PlayerGrid.deck(wide, deck))
            preset("Record player", PlayerGrid.record(wide, halo = false))
            preset("Halo turntable", PlayerGrid.record(wide, halo = true))
            preset("Fireplace", PlayerGrid.fireplace(wide))
        }

        fun local(target: LayoutTarget, grids: Map<LayoutTarget, PlayerGrid>, copies: List<LayoutChoice>): List<LayoutChoice> =
            buildList {
                target.source(grids)?.let { source ->
                    add(LayoutChoice("active", "Saved player", source, grids.getValue(source), "In use"))
                }
                addAll(copies.filter { it.target == target || it.target == target.fallback })
                addAll(builtIns(target))
            }

        fun saved(name: String, target: LayoutTarget, grid: PlayerGrid): LayoutChoice? {
            val title = name.trim()
            if (title.isEmpty() || title.length > 80 || title.any { it.isISOControl() }) return null
            return LayoutChoice(UUID.randomUUID().toString(), title, target, grid, "My layout", true)
        }
    }
}

/** Keep individual payloads intact, including entries a newer app saved that we can't read. */
class LayoutShelf private constructor(private val data: JSONObject) {
    val copies: List<LayoutChoice> get() = data.keys().asSequence().mapNotNull { id ->
        runCatching {
            val row = data.getJSONObject(id)
            require(row.getInt("version") == 1)
            LayoutChoice(id, row.getString("name"), requireNotNull(LayoutTarget.restore(row.getString("target"))),
                requireNotNull(DeviceLayout.read(row.getString("payload"))), row.getString("subtitle").let {
                    if (id.startsWith("gallery:")) it.replace(Regex(" · [0-9]+ likes?$"), "") else it
                }, true)
        }.getOrNull()
    }.sortedWith(compareBy({ it.name.lowercase() }, { it.id })).toList()

    fun adding(item: LayoutChoice): String? {
        if (!item.removable || data.has(item.id) || data.length() >= 100) return null
        val payload = DeviceLayout.encode(item.grid, compact = true)
        if (DeviceLayout.read(payload)?.tiles != item.grid.tiles) return null
        val row = JSONObject().put("version", 1).put("name", item.name).put("subtitle", item.subtitle)
            .put("target", item.target.id).put("payload", payload)
        return JSONObject(data.toString()).put(item.id, row).toString().takeIf { it.toByteArray().size <= 262144 }
    }

    fun removing(id: String): String? {
        if (copies.none { it.id == id }) return null
        return JSONObject(data.toString()).apply { remove(id) }.toString()
    }

    companion object {
        fun read(raw: String?) = runCatching { LayoutShelf(JSONObject(raw ?: "{}")) }.getOrNull()
    }
}
