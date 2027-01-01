package app.otohari.core

enum class LcdPanel(val title: String, val surface: Int, val ink: Int) {
    Amber("Amber", 0x24170b, 0xffca70), Green("Matrix green", 0x0c2215, 0xabe999),
    Cyan("Ice cyan", 0x0b2027, 0x9ce6ff), Silver("Silver", 0xc9d4cb, 0x1b302e);

    val palette = Palette(surface, surface, ink, ink, ink)
    companion object {
        val choices = listOf("None") + entries.map { it.title }
    }
}

val PlayerField.supportsLcd get() = metadata || progress || this == PlayerField.Quality
val PlayerTile.lcd get() = appearance.lcdPanel?.takeUnless { rotary == true }

// Derive the LCD face only while painting. Turning the display off restores the
// user's custom lettering, waveform, border, and control colors exactly.
fun PlayerTile.lcdFace(): PlayerTile {
    if (lcd == null) return this
    return copy(infoStyle = if (field.metadata) InfoStyle.Display else infoStyle,
        timeline = if (field.progress) timeline.copy(seekStyle = SeekStyle.Lcd) else timeline,
        appearance = appearance.copy(controlColorMode = null, controlFaceColor = null, controlIndicatorColor = null),
        backgroundTint = null, backgroundOpacity = null, cornerRadius = null, borderHalfSteps = null)
}

data class LcdEdge(val x: Int, val y: Int, val right: Int, val bottom: Int, val shadow: Boolean)

/** Only exterior edges get bevels, even at a T junction, hole or partial overlap. */
fun lcdEdges(tiles: List<PlayerTile>): List<LcdEdge> {
    val cells = BooleanArray(30 * 40)
    for (tile in tiles) for (row in tile.y until tile.y + tile.h) for (col in tile.x until tile.x + tile.w) {
        if (col in 0..29 && row in 0..39) cells[30 * row + col] = true
    }
    fun filled(x: Int, y: Int) = x in 0..29 && y in 0..39 && cells[y * 30 + x]
    return buildList {
        for (y in 0..39) for (x in 0..29) if (filled(x, y)) {
            if (!filled(x, y - 1)) add(LcdEdge(x, y, x + 1, y, true))
            if (!filled(x - 1, y)) add(LcdEdge(x, y, x, y + 1, true))
            if (!filled(x, y + 1)) add(LcdEdge(x, y + 1, x + 1, y + 1, false))
            if (!filled(x + 1, y)) add(LcdEdge(x + 1, y, x + 1, y + 1, false))
        }
    }
}

/** A track card may contain extra controls without changing their group or locks.
 * The card covers the bounding box of its original items in this particular grid.
 * Only completely enclosed parts receive the inherited finish. */
data class TrackCardBounds(val x: Int, val y: Int, val right: Int, val bottom: Int) {
    operator fun contains(tile: PlayerTile) = tile.rim == null && !tile.backdrop && tile.x >= x && tile.y >= y &&
        tile.x + tile.w <= right && tile.y + tile.h <= bottom

    companion object {
        fun of(tiles: List<PlayerTile>): TrackCardBounds? {
            val parts = tiles.filter { it.rim == null && it.field.skinLayer == "card" }
            if (parts.isEmpty()) return null
            return TrackCardBounds(parts.minOf { it.x }, parts.minOf { it.y },
                parts.maxOf { it.x + it.w }, parts.maxOf { it.y + it.h })
        }
    }
}

/** Only reuse an existing track card when the selection owns the whole
 * rectangle. Scattered captions must never tint an unrelated or locked item. */
fun PlayerGrid.selectedCard(ids: Set<String>): TrackCardBounds? {
    if (skin == null || skin.card == "none") return null
    val card = TrackCardBounds.of(tiles) ?: return null
    val touches = tiles.filter { it.rim == null && !it.backdrop && it.x < card.right && it.x + it.w > card.x &&
        it.y < card.bottom && it.y + it.h > card.y }
    return card.takeIf { touches.isNotEmpty() && touches.all { it in card && it.id in ids && !locked(it.field) } }
}

/** Full-card LCD finishes are inherited by the heart and other enclosed keys.
 * A partial selection writes individual panels and keeps the existing card. */
fun PlayerGrid.styleDisplay(ids: Set<String>, tint: LcdPanel?): PlayerGrid {
    val card = selectedCard(ids) ?: return withLcd(tint, ids)
    val design = requireNotNull(skin)
    val finish = when {
        tint != null -> "lcd-" + tint.name.lowercase()
        design.lcdCard != null -> "none"
        else -> design.card
    }
    return styleItems(ids) { item ->
        if (item.rim != null || !item.field.supportsLcd || item.rotary == true) item
        else item.copy(appearance = item.appearance.copy(lcdPanel = if (item in card) null else tint))
    }.withSkin(design.copy(card = finish))
}
