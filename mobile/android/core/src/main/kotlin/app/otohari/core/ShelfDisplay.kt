package app.otohari.core

/** Local to a device and listener. An absent setting keeps the existing list or TV carousel. */
data class ShelfDisplay(
    val grid: Boolean, val columns: Int = 2, val listColumns: Int = 1,
    val rows: Int = if (grid) 2 else 3, val density: Density = Density.Normal, val preview: Boolean = true,
    val period: ChartPeriod = ChartPeriod.Month
) {
    init { require(columns in 1..6 && listColumns in 1..6 && rows in 1..6) }
    enum class Density { Compact, Normal, Spacious }
    val width get() = if (grid) columns else listColumns
    val capacity get() = if (preview) width * rows else 0
    val label get() = if (!preview) "Heading only" else
        (if (grid) "Grid" else "List") + " · $width × $rows · " + density.name
    fun resize(count: Int) = if (grid) copy(columns = count) else copy(listColumns = count)
    fun encode() = listOf(if (grid) "grid" else "list", columns, listColumns, rows,
        density.name.lowercase(), if (preview) "show" else "hide").joinToString("/") +
        if (period == ChartPeriod.Month) "" else "/" + period.value

    companion object {
        const val PINS = "pins"
        const val RECENT = "recent_tracks"
        const val STANDARD = 10
        val keys = HomeShelf.entries.map { it.key } + listOf(PINS, RECENT)

        fun supportsPeriod(key: String) = HomeShelf.entries.any {
            it.explore?.chart == true && (key == it.key || key == "discover." + it.key)
        }

        fun suggested(key: String) = ShelfDisplay(key in setOf("library.albums", "library.recently-added", PINS, HomeShelf.Added.key,
            HomeShelf.Played.key, HomeShelf.LibraryAlbums.key, HomeShelf.Rediscover.key,
            HomeShelf.NeverPlayed.key, HomeShelf.Latest.key, HomeShelf.NewReleases.key,
            HomeShelf.Anniversaries.key, HomeShelf.Popular.key, HomeShelf.Top.key) ||
            HomeShelf.entries.any { (it.discovery || it.guidePreview) && it.key == key } ||
            DiscoverBlock.entries.any { (it.preview != null || it.recommendation != null) && it.displayKey == key })

        fun decode(value: String?): ShelfDisplay? {
            if (value == null || value.length > 48) return null
            val fields = value.split('/')
            if (fields.size !in 6..7 || fields[0] !in listOf("list", "grid") || fields[5] !in listOf("show", "hide")) return null
            val sizes = fields.subList(1, 4).map { it.toIntOrNull()?.takeIf { n -> n in 1..6 } ?: return null }
            val density = Density.entries.find { it.name.lowercase() == fields[4] } ?: return null
            val period = if (fields.size == 6) ChartPeriod.Month else ChartPeriod.entries.find { it.value == fields[6] } ?: return null
            return ShelfDisplay(fields[0] == "grid", sizes[0], sizes[1], sizes[2], density, fields[5] == "show", period)
        }
    }
}

/** Retain unrecognized sections at their previous offsets for a newer client. */
fun List<HomeShelf>.preservingUnknown(previous: List<String>): List<String> {
    val next = map { it.key }.toMutableList()
    previous.forEachIndexed { index, key ->
        if (key.isNotEmpty() && HomeShelf.entries.none { it.key == key }) next.add(minOf(index, next.size), key)
    }
    return next
}

/** The standard smart shelf has separate allowances for device and DN lists. */
fun HomeShelf.standardPreview(rows: List<Pick>): List<Pick> {
    if (this != HomeShelf.Smart) return rows.take(ShelfDisplay.STANDARD)
    val local = rows.filter { it.pin.kind == Kind.LocalSmart }.take(ShelfDisplay.STANDARD)
    val account = rows.filter { it.pin.kind == Kind.Smart }.take(ShelfDisplay.STANDARD)
    return local + account
}
