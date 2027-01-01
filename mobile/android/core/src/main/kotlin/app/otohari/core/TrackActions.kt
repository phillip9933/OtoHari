package app.otohari.core
import org.json.JSONObject

/** Position-based edits allow the same track to appear more than once. */
fun queueInsertion(size: Int, current: Int, playNext: Boolean): Int {
    require(current in 0 until size)
    return if (playNext) current + 1 else size
}

data class LyricLine(
    val text: String, val startMs: Long? = null, val endMs: Long? = null,
    val words: List<LyricPhrase> = emptyList()
)

private fun JSONObject.lyricTime(field: String) = (opt(field) as? Number)?.toDouble()
    ?.takeIf { it in 0.0..86400.0 }?.let { kotlin.math.round(it * 1000).toLong() }

// DN 3.6 joins vocal parts with a space. A malformed part must not lose
// readable text, nor move a highlight to a different word.
private fun JSONObject.timedWords(text: String): List<LyricPhrase> {
    val parts = optJSONArray("cue_lines") ?: return emptyList()
    val result = mutableListOf<LyricPhrase>()
    for (index in 0 until parts.length()) {
        val part = parts.optJSONObject(index) ?: return emptyList()
        val words = part.optJSONArray("words") ?: return emptyList()
        if (words.length() == 0) return emptyList()
        if (index > 0) result += LyricPhrase(" ", null, null)
        val line = StringBuilder()
        var previous = 0L
        for (i in 0 until words.length()) {
            val word = words.optJSONObject(i) ?: return emptyList()
            val chunk = word.opt("text") as? String ?: return emptyList()
            val start = word.lyricTime("start_seconds") ?: return emptyList()
            val end = word.lyricTime("end_seconds") ?: return emptyList()
            if (start < previous || end < start) return emptyList()
            previous = end
            line.append(chunk)
            result += LyricPhrase(chunk, start, end)
        }
        if (part.opt("text") != line.toString()) return emptyList()
    }
    return if (result.joinToString("") { it.text } == text) result else emptyList()
}

suspend fun DroppedNeedle.Session.lyrics(track: Track, refresh: Boolean = false, cache: Boolean = true): List<LyricLine> {
    val reply = lyricReply(track.id, refresh, cache)
    if (reply.status == 404) return emptyList()
    if (reply.status != 200) throw java.io.IOException()
    return lyricLines(reply.json())
}

internal fun lyricLines(response: JSONObject): List<LyricLine> {
    val lines = response.optJSONArray("lines").objects().map {
        val text = it.opt("text") as? String ?: ""
        val words = it.timedWords(text)
        val start = it.lyricTime("start_seconds") ?: words.firstOrNull()?.startMs
        val end = it.lyricTime("end_seconds")?.takeIf { t -> start != null && t > start }
        LyricLine(text, start, end, words)
    }.filter { it.text.isNotBlank() }
    if (lines.isNotEmpty()) return lines
    return (response.opt("text") as? String).orEmpty().lines().filter { it.isNotBlank() }.map { LyricLine(it) }
}

/** Only the unplayed suffix can change. A move never restarts the current occurrence. */
fun moveUpcoming(tracks: List<Track>, current: Int, from: Int, to: Int): List<Track>? {
    if (current !in tracks.indices || from == to || from <= current || to <= current ||
        from !in tracks.indices || to !in tracks.indices) return null
    return tracks.toMutableList().apply { add(to, removeAt(from)) }
}
