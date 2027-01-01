package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

val KEY_ART = listOf("chrome", "bakelite", "enamel", "neon", "print", "pixel")
val TYPE_ART = listOf("engraved", "slab", "neon", "poster", "typewriter", "pixel")
val REMIX = listOf("surface", "card", "keys", "record", "arm")

data class StyleGroup(val name: String, val items: List<String>)

/** Selections are reusable references to slots. No nested geometry or executable skins.
 * A missing remix list uses the available skin controls. An empty list hides all of them. */
data class LayoutStudio(
    val groups: List<StyleGroup> = emptyList(),
    val remix: List<String>? = null,
    val followArm: Boolean = true
) {
    internal fun valid(tiles: List<PlayerTile>): Boolean {
        val ids = tiles.mapTo(mutableSetOf()) { it.id }
        return (remix == null || remix.distinct() == remix && REMIX.containsAll(remix)) &&
            groups.size <= 12 && groups.distinctBy { it.name }.size == groups.size && groups.all {
                it.name.length in 1..32 && it.name.trim() == it.name && !it.name.any(Char::isISOControl) &&
                    it.items.isNotEmpty() && it.items.distinct() == it.items && ids.containsAll(it.items)
            }
    }

    internal fun remap(update: (String) -> String?) = copy(groups = groups.mapNotNull { group ->
        group.items.mapNotNull(update).takeIf { it.isNotEmpty() }?.let { group.copy(items = it) }
    })

    internal fun encode() = JSONObject().apply {
        if (groups.isNotEmpty()) put("groups", JSONArray().apply {
            groups.forEach { put(JSONObject().put("name", it.name).put("items", JSONArray(it.items))) }
        })
        remix?.let { put("remix", JSONArray(it)) }
        if (!followArm) put("followArm", false)
    }

    companion object {
        internal fun read(value: JSONObject): LayoutStudio {
            require(value.keys().asSequence().all { it in setOf("groups", "remix", "followArm") })
            fun JSONArray.strings() = List(length()) { get(it) as String }
            val groups = if (!value.has("groups")) emptyList() else value.getJSONArray("groups").let { rows ->
                require(rows.length() <= 12)
                List(rows.length()) { i ->
                    val row = rows.getJSONObject(i)
                    require(row.length() == 2)
                    StyleGroup(row.get("name") as String, row.getJSONArray("items").strings())
                }
            }
            return LayoutStudio(groups, if (value.has("remix")) value.getJSONArray("remix").strings() else null,
                if (value.has("followArm")) value.get("followArm") as Boolean else true)
        }
    }
}

val PlayerField.canFollowRim get() = this in listOf(PlayerField.Title, PlayerField.Artist, PlayerField.Album, PlayerField.Text)
internal val PlayerTile.usesStudio get() = keyArt != null || typeArt != null || rim != null ||
    appearance.contentWidth != null || appearance.customKey || appearance.glyph != null ||
    appearance.fractionalPadding != null || !field.button && appearance.hasCaption

fun PlayerGrid.saveGroup(name: String, ids: Set<String>): PlayerGrid? {
    if (ids.isEmpty() || ids.any { item(it)?.let { t -> locked(t.field) } != false }) return null
    val group = StyleGroup(name.trim(), tiles.map { it.id }.filter { it in ids })
    val next = studio.copy(groups = studio.groups.filterNot { it.name == group.name } + group)
    return if (next.valid(tiles)) withStudio(next) else null
}

fun PlayerGrid.removeGroup(name: String) = withStudio(studio.copy(groups = studio.groups.filterNot { it.name == name }))

/** Infer horizontal sections from overlapping vertical intervals, retaining gaps and
 * preserving each component's coordinates within its section. Full-height rails stay put. */
fun PlayerGrid.stackRows(): List<Set<String>> {
    val items = tiles.filter { it.h < 40 }.sortedWith(compareBy({ it.y }, { it.x }))
    val card = items.filter { it.field.skinLayer == "card" && skin?.card?.let { c -> c != "none" } == true }
    val rows = mutableListOf<MutableSet<String>>()
    var end = 0
    for (tile in items) {
        if (tile.y >= end) rows.add(linkedSetOf())
        rows.last().add(tile.id)
        end = maxOf(end, if (tile in card) card.maxOf { it.y + it.h } else tile.y + tile.h)
    }
    return rows
}

fun PlayerGrid.moveStack(index: Int, direction: Int): PlayerGrid? {
    if (direction != -1 && direction != 1) return null
    val rows = stackRows()
    if (index !in rows.indices || index + direction !in rows.indices) return null
    val top = minOf(index, index + direction)
    val a = tiles.filter { it.id in rows[top] }
    val b = tiles.filter { it.id in rows[top + 1] }
    if ((a + b).any { locked(it.field) }) return null
    val down = b.maxOf { it.y + it.h } - a.maxOf { it.y + it.h }
    val up = b.minOf { it.y } - a.minOf { it.y }
    return rearranged(tiles.map { when (it) {
        in a -> it.copy(y = it.y + down)
        in b -> it.copy(y = it.y - up)
        else -> it
    } })
}

/** A caption keeps its old slot, but paints and hit-tests in artwork coordinates. */
data class RimFrame(val cx: Float, val cy: Float, val size: Float, val above: Boolean) {
    fun contains(x: Float, y: Float): Boolean {
        val r = kotlin.math.hypot(x - cx, y - cy)
        return size > 0 && (y <= cy) == above && r >= .36f * size && r <= .50f * size
    }
}

/** One transform for the platter, its arm, and any text attached to the record. */
enum class StudioFraming(val scale: Float, val offsetX: Float, val offsetY: Float) {
    CloseUp(1.19f, -.08f, -.04f),
    FullDeck(1.04f, .025f, 0f)
}

fun PlayerGrid.rimFrame(tile: PlayerTile, width: Float, height: Float, density: Float = 1f): RimFrame? =
    item(PlayerField.Artwork)?.rimFor(tile, skin, width, height, density)

fun PlayerTile.rimFor(tile: PlayerTile, skin: PlayerSkin?, width: Float, height: Float, density: Float = 1f,
                      framing: StudioFraming = StudioFraming.CloseUp): RimFrame? {
    if (tile.rim == null || field != PlayerField.Artwork) return null
    val innerWidth = (width * w / 30f - contentPadding * density * 2).coerceAtLeast(0f)
    val pictureWidth = innerWidth * (appearance.contentWidth ?: 100) / 100f
    val offset = (innerWidth - pictureWidth) * when (align) {
        TileAlign.Start -> -.5f
        TileAlign.Center -> 0f
        TileAlign.End -> .5f
    }
    val square = minOf(pictureWidth, height * h / 40f - contentPadding * density * 2).coerceAtLeast(0f)
    // The spindle sits at (418, 515) in the 1000-unit artwork.
    val vinyl = skin?.media == "realistic"
    val dx = if (vinyl) framing.offsetX - .082f * framing.scale else 0f
    val dy = if (vinyl) framing.offsetY + .015f * framing.scale else 0f
    val cx = width * (x + w / 2f) / 30f + offset + square * dx
    val cy = height * (y + h / 2f) / 40f + square * dy
    val diameter = if (vinyl) .64f * framing.scale / StudioFraming.CloseUp.scale else 1f
    val size = square * diameter * tile.clampedCurveRadius.coerceAtMost(1f)
    return RimFrame(cx, cy, size, tile.rim == "above")
}
