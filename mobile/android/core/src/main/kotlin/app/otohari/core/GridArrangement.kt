package app.otohari.core

/** Editor geometry only. Never change a neighbour or exchange two tiles when aligning. */
private fun canvasOffsets(items: List<PlayerTile>): List<Triple<String, Int, Int>> {
    if (items.isEmpty()) return emptyList()
    val left = items.minOf { it.x }
    val top = items.minOf { it.y }
    val right = items.maxOf { it.x + it.w }
    val bottom = items.maxOf { it.y + it.h }
    return listOf(
        Triple("Left edge", -left, 0), Triple("Center horizontally", (30 - (right - left)) / 2 - left, 0),
        Triple("Right edge", 30 - right, 0), Triple("Top edge", 0, -top),
        Triple("Center vertically", 0, (40 - (bottom - top)) / 2 - top), Triple("Bottom edge", 0, 40 - bottom)
    ).filter { (_, dx, dy) -> dx != 0 || dy != 0 }.distinctBy { (_, dx, dy) -> dx to dy }
}

fun PlayerGrid.groupAlignments(layer: String) = selectionAlignments(layerIds(layer))

fun PlayerGrid.selectionAlignments(ids: Set<String>): List<Pair<String, PlayerGrid>> {
    val items = tiles.filter { it.id in ids }
    return canvasOffsets(items).mapNotNull { (label, dx, dy) ->
        moveItems(ids, dx, dy)?.let { label to it }
    }
}

fun PlayerGrid.itemAlignments(tile: PlayerTile): List<Pair<String, PlayerTile>> {
    if (locked(tile.field)) return emptyList()
    val options = canvasOffsets(listOf(tile)).map { (label, dx, dy) ->
        label to tile.copy(x = tile.x + dx, y = tile.y + dy)
    }.toMutableList()
    // Expand only inside the opening containing the current column, across every occupied row.
    var start = 0
    var end = 30
    if (!tile.backdrop) for (other in tiles) {
        if (tile.id == other.id || other.backdrop || other.y >= tile.y + tile.h || tile.y >= other.y + other.h) continue
        if (other.x + other.w <= tile.x) start = maxOf(start, other.x + other.w)
        else end = minOf(end, other.x)
    }
    if (end > tile.x) options += "Fill available width" to tile.copy(x = start, w = end - start)
    return options.filter { (_, next) -> next != tile && accepts(next) }.distinctBy { it.second }
}
