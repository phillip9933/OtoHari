package app.otohari.core
import org.json.JSONObject

/** Position-based edits allow the same track to appear more than once. */
fun queueInsertion(size: Int, current: Int, playNext: Boolean): Int {
    require(current in 0 until size)
    return if (playNext) current + 1 else size
}

data class LyricLine(val text: String, val startMs: Long? = null)

suspend fun DroppedNeedle.Session.lyrics(track: Track, refresh: Boolean = false, cache: Boolean = true): List<LyricLine> {
    val reply = lyricReply(track.id, refresh, cache)
    if (reply.status == 404) return emptyList()
    if (reply.status != 200) throw java.io.IOException()
    return lyricLines(reply.json())
}

internal fun lyricLines(response: JSONObject): List<LyricLine> {
    val lines = response.optJSONArray("lines").objects().map {
        val start = (it.opt("start_seconds") as? Number)?.toDouble()
        LyricLine(it.opt("text") as? String ?: "", start?.takeIf { s -> s.isFinite() && s in 0.0..86400.0 }?.let { s -> (s * 1000).toLong() })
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
