package app.otohari.core

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Results point at occurrences, including repeats. Never start playback or mutate the queue. */
data class QueueHit(val position: Int, val id: String, private val windowStart: Int = 0) {
    // An identical track can occupy this slot after history is trimmed.
    fun matches(queue: List<Track>, start: Int = 0) = start == windowStart && queue.getOrNull(position)?.id == id
}

suspend fun searchQueue(queue: List<Track>, query: String, windowStart: Int = 0): List<QueueHit> = withContext(Dispatchers.Default) {
    val text = query.trim()
    if (text.isEmpty()) return@withContext emptyList()
    if (text.startsWith('#') && text.length > 1 && text.drop(1).all { it in '0'..'9' }) {
        val absolute = text.drop(1).toIntOrNull() ?: return@withContext emptyList()
        if (windowStart < 0 || absolute <= windowStart) return@withContext emptyList()
        val number = absolute - windowStart
        if (number > queue.size) return@withContext emptyList()
        return@withContext listOf(QueueHit(number - 1, queue[number - 1].id, windowStart))
    }
    val terms = text.split(Regex("\\s+")).distinct()
    queue.mapIndexedNotNull { i, track ->
        if (i % 64 == 0) ensureActive()
        if (terms.all { word ->
            track.title.contains(word, true) || track.artist.contains(word, true) ||
                track.album.contains(word, true) || track.albumArtistName?.contains(word, true) == true
        }) QueueHit(i, track.id, windowStart) else null
    }
}
