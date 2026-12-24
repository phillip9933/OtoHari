package app.otohari.core

/** Logical window dimensions in dp. An override affects this listener on this device only. */
enum class LayoutTarget(val id: String, val title: String, val wide: Boolean, val ratio: Float) {
    PhonePortrait("phone-portrait", "Phone portrait", false, .58f),
    PhoneLandscape("phone-landscape", "Phone landscape", true, 1.78f),
    TabletPortrait("tablet-portrait", "Tablet portrait", false, .75f),
    TabletLandscape("tablet-landscape", "Tablet landscape", true, 4f / 3f),
    TV("tv", "TV", true, 1.78f);

    val suffix get() = when (this) {
        PhonePortrait -> ".player"
        PhoneLandscape -> ".player-wide"
        else -> ".player-" + id
    }

    val fallback get() = when (this) {
        TabletPortrait -> PhonePortrait
        TabletLandscape, TV -> PhoneLandscape
        else -> null
    }

    fun source(grids: Map<LayoutTarget, PlayerGrid>): LayoutTarget? =
        if (this in grids) this else fallback?.takeIf { it in grids }

    fun resolve(grids: Map<LayoutTarget, PlayerGrid>): PlayerGrid? = source(grids)?.let(grids::get)

    // An untouched player reads the listener's original bar settings.
    // A custom or inherited grid owns all its appearance settings.
    fun playerGrid(grids: Map<LayoutTarget, PlayerGrid>, bar: TimelineOptions): PlayerGrid {
        resolve(grids)?.let { return it }
        val grid = PlayerGrid.starter(wide)
        val tile = grid.item(PlayerField.Timeline) ?: return grid
        return grid.placing(tile.copy(timeline = bar)) ?: grid
    }

    companion object {
        fun restore(key: String?) = entries.firstOrNull { it.id == key }

        fun automatic(width: Float, height: Float, television: Boolean): LayoutTarget = when {
            television -> TV
            minOf(width, height) >= 600f -> if (width > height) TabletLandscape else TabletPortrait
            width > height -> PhoneLandscape
            else -> PhonePortrait
        }
    }
}
