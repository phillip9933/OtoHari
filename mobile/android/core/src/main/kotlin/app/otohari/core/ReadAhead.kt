package app.otohari.core

/** Each path is independently opt-in. A zero rate means unlimited, a zero count means off. */
data class ReadAhead(val count: Int = 0, val rateKiBps: Int = 0) {
    init {
        require(count in counts && rateKiBps in rates)
    }
    companion object {
        val counts = listOf(0, 1, 2, 3, 5, 10, 20)
        val rates = listOf(0, 64, 128, 256, 512, 1024, 2048, 4096, 8192)
    }

    fun waitMillis(bytes: Long, elapsedMillis: Long): Long {
        if (rateKiBps == 0 || bytes <= 0) return 0
        val expected = bytes.coerceAtMost(OfflineLibrary.MAX_BYTES) * 1000 / (1024L * rateKiBps)
        return (expected - elapsedMillis.coerceAtLeast(0)).coerceAtLeast(0)
    }

    /** Count queue positions, including duplicates, so a large mix never triggers an unbounded scan. */
    fun upcoming(queue: List<Track>, index: Int, repeatOne: Boolean, repeatAll: Boolean, sleepTracks: Int): List<Track> {
        if (index !in queue.indices || repeatOne || count == 0) return emptyList()
        val end = if (repeatAll) queue.lastIndex else queue.lastIndex - index
        val window = minOf(count, end, if (sleepTracks > 0) sleepTracks - 1 else count)
        val seen = hashSetOf(queue[index].id)
        return (1..window).map { queue[(index + it) % queue.size] }.filter { seen.add(it.id) }
    }
}

data class AheadProfile(val cellular: Boolean, val quality: StreamQuality, val settings: ReadAhead)
