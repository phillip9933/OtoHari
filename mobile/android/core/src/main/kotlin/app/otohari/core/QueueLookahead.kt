package app.otohari.core

/** Positions are queue occurrences. A repeating queue should show at most one cycle. */
fun upcomingPositions(index: Int, count: Int, repeatMode: Int, sleepTracks: Int): List<Int> {
    if (index !in 0 until count || sleepTracks == 1) return emptyList()
    if (repeatMode == 1) return listOf(index)
    val available = if (repeatMode == 2) count else count - index - 1
    val limit = minOf(3, available, if (sleepTracks > 0) sleepTracks - 1 else 3)
    return (1..limit).map { (index + it) % count }
}
