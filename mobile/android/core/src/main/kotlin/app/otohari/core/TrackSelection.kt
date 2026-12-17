package app.otohari.core

/** Keep a snapshot of loaded rows. Repeated tracks in a playlist are independent choices. */
class TrackSelection private constructor(val rows: List<Track>, private val positions: Set<Int>) {
    constructor(tracks: List<Track>, start: Int? = null) :
        this(tracks.toList(), if (start != null && start in tracks.indices) setOf(start) else emptySet())

    val count get() = positions.size
    val first get() = positions.minOrNull()
    operator fun contains(index: Int) = index in positions
    fun toggle(index: Int): TrackSelection {
        if (index !in rows.indices) return this
        return TrackSelection(rows, if (index in positions) positions - index else positions + index)
    }
    fun all() = TrackSelection(rows, rows.indices.toSet())
    fun clear() = TrackSelection(rows, emptySet())
    fun selected() = positions.sorted().map(rows::get)
}
