package app.otohari.core

/** Enhanced LRC embeds absolute word times in DN's already line-timed lyrics. */
data class LyricPhrase(val text: String, val startMs: Long?, val endMs: Long?) {
    fun active(position: Long) = startMs != null && position >= startMs && (endMs == null || position < endMs)
}

data class LyricRow(val text: String, val startMs: Long?, val phrases: List<LyricPhrase>, val endMs: Long? = null) {
    // A mismatched lyric sheet may outlast this edition. Keep those lines readable.
    fun seekTarget(durationMs: Long) = startMs?.takeIf { it >= 0 && (durationMs <= 0 || it < durationMs) }
}

private val stamp = Regex("""<([0-9]{1,4}):([0-5][0-9])(?:\.([0-9]{1,3}))?>""")

private fun LyricLine.row(nextLine: Long?): LyricRow {
    if (words.isNotEmpty()) {
        // Backing vocals can extend beyond the lead's end.
        val until = endMs?.let { maxOf(it, words.maxOf { word -> word.endMs ?: 0 }) }
        return LyricRow(text, startMs, words, until)
    }
    val next = if (endMs != null && (nextLine == null || endMs < nextLine)) endMs else nextLine
    var start = startMs
    var cursor = 0
    var valid = true
    val phrases = mutableListOf<LyricPhrase>()
    for (match in stamp.findAll(text)) {
        val (minutes, seconds, fraction) = match.destructured
        val time = minutes.toLong() * 60000 + seconds.toLong() * 1000 + fraction.padEnd(3, '0').toLong()
        if (time < (start ?: 0) || time > (next ?: Long.MAX_VALUE)) valid = false
        if (match.range.first > cursor) phrases += LyricPhrase(text.substring(cursor, match.range.first), start, time)
        start = time
        cursor = match.range.last + 1
    }
    if (cursor == 0) return LyricRow(text, startMs, emptyList(), endMs)
    if (cursor < text.length) phrases += LyricPhrase(text.substring(cursor), start, next)
    // Enhanced LRC can carry word times without a separate line cue.
    val timed = if (valid) phrases else emptyList()
    val cue = startMs ?: timed.firstNotNullOfOrNull { it.startMs }
    return LyricRow(phrases.joinToString("") { it.text }, cue, timed, endMs)
}

fun List<LyricLine>.lyricSheet(): List<LyricRow> {
    var next: Long? = null
    return asReversed().map { line ->
        val row = line.row(next)
        next = row.startMs ?: next
        row
    }.filter { it.text.isNotBlank() }.asReversed()
}

/** Preserve original display indices even for translations and out-of-order timestamps. */
class LyricTimeline(private val rows: List<LyricRow>) {
    private val cues = rows.mapIndexedNotNull { index, row -> row.startMs?.let { it to index } }.sortedBy { it.first }
    val timed get() = cues.isNotEmpty()

    // A stamp around an entire line, blank gap or zero-length cue isn't a word change.
    val syncLabel = when {
        !timed -> InterfaceLabel.PlainLyrics
        rows.any { row ->
            row.phrases.count { part ->
                part.startMs != null && (part.endMs == null || part.endMs > part.startMs) && part.text.isNotBlank()
            } >= 2
        } -> InterfaceLabel.WordSynced
        else -> InterfaceLabel.LineSynced
    }

    data class Window(val current: Int?, val next: Int?)

    data class Frame(val current: Int?, val next: Int?, val word: Int?, val waitMs: Long)

    // Always read the player clock again after waking. A seek, pause or fade may
    // have moved it independently of the wall clock since the last boundary.
    fun frame(ms: Long, rate: Double): Frame {
        val (anchor, next) = at(ms)
        val current = anchor?.takeIf { ms < (rows[it].endMs ?: Long.MAX_VALUE) }
        val phrases = current?.let { rows[it].phrases }.orEmpty()
        val word = phrases.indexOfFirst { it.active(ms) }.takeIf { it >= 0 }
        var until = 200L
        if (rate.isFinite() && rate > 0) {
            fun wake(boundary: Long?) {
                if (boundary != null && boundary > ms) {
                    val delay = (boundary.toDouble() - ms) / rate
                    if (delay < until) until = kotlin.math.round(delay).toLong().coerceAtLeast(16)
                }
            }
            wake(next?.let { rows[it].startMs })
            wake(current?.let { rows[it].endMs })
            if (word != null) wake(phrases[word].endMs)
            else wake(phrases.firstOrNull { (it.startMs ?: Long.MIN_VALUE) > ms }?.startMs)
        }
        return Frame(current, next, word, until)
    }

    /** Anchor browsing once, then let the remote move independently of playback. */
    fun browseIndex(ms: Long): Int? = at(ms).let { it.current ?: it.next }

    fun at(ms: Long): Window {
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) / 2
            if (cues[mid].first <= ms) low = mid + 1 else high = mid
        }
        return Window(cues.getOrNull(low - 1)?.second, cues.getOrNull(low)?.second)
    }
}
