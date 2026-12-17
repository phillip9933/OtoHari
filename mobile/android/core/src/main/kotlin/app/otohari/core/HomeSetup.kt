package app.otohari.core

/** One editor snapshot. Only display options for visible sections enter a shared code. */
data class HomeSetup(val order: HomeArrangement, val displays: Map<String, ShelfDisplay>,
                     val filters: List<FilteredSection>? = emptyList(), val titles: Map<HomeShelf, String> = emptyMap()) {
    // Saved queries stay in the draft, never in the text or QR code.
    val summary: String get() {
        val labels = order.shelves.map { titles[it] ?: it.title }.toMutableList()
        filters.orEmpty().onBoard(true).groupBy { minOf(it.home!!.after, order.shelves.size) }
            .toSortedMap(reverseOrder()).forEach { (index, rows) -> labels.addAll(index, rows.map { it.name }) }
        if (order.recent) labels.add("Recently added tracks")
        return labels.joinToString(" · ").ifEmpty { "Pins only" }
    }

    private val keys get() = buildList {
        add(ShelfDisplay.PINS)
        order.shelves.filter { it.shortcut == null }.forEach { add(it.key) }
        if (order.recent) add(ShelfDisplay.RECENT)
    }

    val code: String get() {
        val digits = mutableListOf(1)
        for (key in keys) {
            val style = displays[key]
            if (style == null) digits.add(0)
            else {
                val n = pack(style)
                digits.add(1 + n / 961)
                digits.add(n / 31 % 31)
                digits.add(n % 31)
            }
        }
        digits.add(HomeArrangement.checkDigit(order.digits() + digits))
        return order.code + "." + digits.map { HomeArrangement.alphabet[it] }.joinToString("").chunked(4).joinToString("-")
    }

    /** An order-only code retains all display choices. A styled code replaces only the visible settings. */
    fun preview(input: String): HomeSetup? {
        if (input.length > LIMIT || input.any { it.code > 127 }) return null
        val next = HomeArrangement.decode(input.substringBefore('.')) ?: return null
        val proposed = copy(order = next)
        if ('.' !in input) return proposed
        val values = input.substringAfter('.').uppercase().filterNot { it == '-' || it == ' ' }
            .map { HomeArrangement.alphabet.indexOf(it) }
        if (values.size < 3 || values.first() != 1 || values.any { it < 0 } ||
            HomeArrangement.checkDigit(next.digits() + values.dropLast(1)) != values.last()) return null
        val updated = displays.toMutableMap()
        var i = 1
        for (key in proposed.keys) {
            if (i >= values.lastIndex) return null
            val tag = values[i++]
            if (tag == 0) updated.remove(key)
            else {
                if (i + 1 >= values.lastIndex) return null
                val n = (tag - 1) * 961 + values[i++] * 31 + values[i++]
                updated[key] = unpack(n) ?: return null
            }
        }
        return if (i == values.lastIndex) proposed.copy(displays = updated) else null
    }

    companion object {
        const val LIMIT = 384
        const val QR_PREFIX = "OTOHARIHOME1:"
        private fun HomeArrangement.digits() = code.filterNot { it == '-' }.map { HomeArrangement.alphabet.indexOf(it) }

        // Fixed wire order shared with Swift. Three base-31 digits hold all 10,368 combinations.
        private val densities = listOf(ShelfDisplay.Density.Compact, ShelfDisplay.Density.Normal, ShelfDisplay.Density.Spacious)
        private val periods = listOf(ChartPeriod.Week, ChartPeriod.Month, ChartPeriod.Year, ChartPeriod.All)
        internal fun pack(style: ShelfDisplay): Int = with(style) {
            val size = (columns - 1) * 36 + (listColumns - 1) * 6 + rows - 1
            val options = (if (grid) 2 else 0) + (if (preview) 1 else 0)
            ((size * 3 + densities.indexOf(density)) * 4 + options) * 4 + periods.indexOf(period)
        }
        internal fun unpack(n: Int): ShelfDisplay? {
            if (n !in 0 until 10368) return null
            val size = n / 48
            return ShelfDisplay(n and 8 != 0, size / 36 + 1, size / 6 % 6 + 1, size % 6 + 1,
                densities[n / 16 % 3], n and 4 != 0, periods[n % 4])
        }
    }
}
