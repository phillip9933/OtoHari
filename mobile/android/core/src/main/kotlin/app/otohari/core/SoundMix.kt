package app.otohari.core

import java.text.Normalizer
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

enum class SoundPattern(val label: String, val hint: String) {
    Close("Stay close", "Start with the closest matches."),
    Trail("Sound trail", "Follow the last song’s sound every three tracks."),
    Artists("Artist rotation", "Take one match per artist before returning to the same artist."),
    Albums("Album tour", "Pick one song from each album."),
    Detour("Artist detour", "Explore other artists with a similar sound."),
    Contrast("Near and far", "Alternate close matches with more distant ones.")
}

/** Add the seed and matches at most once. Ordinary manual queue picks can still repeat. */
fun unqueuedMixTracks(batch: List<Track>, queue: List<Track>): List<Track> {
    val seen = queue.mapTo(hashSetOf()) { it.id }
    return batch.filter { seen.add(it.id) }
}

private val spaces = Regex("[\\p{Z}\\s]+")
private fun String.normalName() = Normalizer.normalize(this, Normalizer.Form.NFKC).trim().replace(spaces, " ").lowercase()

// A missing edition ID can match by artist and title, but two known editions stay distinct.
private class AlbumTour {
    private val ids = hashSetOf<String>()
    private val names = hashSetOf<Pair<String, String>>()
    private val unknown = hashSetOf<Pair<String, String>>()

    fun visit(track: Track): Boolean {
        val id = track.albumId.trim()
        val name = track.artist.normalName() to track.album.normalName()
        val named = name.first.isNotEmpty() && name.second.isNotEmpty()
        val firstName = named && names.add(name)
        if (id.isNotEmpty()) return ids.add(id) && name !in unknown
        if (firstName) unknown.add(name)
        return firstName
    }
}

internal suspend fun neighbours(pattern: SoundPattern, seed: Track, queue: List<Track>,
                                find: suspend (String) -> List<Track>): List<Track> {
    val artist = seed.artist.normalName()
    if (pattern == SoundPattern.Detour && artist.isEmpty()) return emptyList()
    val seen = queue.mapTo(hashSetOf(seed.id)) { it.id }
    val batch = mutableListOf<Track>()
    var anchor = seed
    repeat(if (pattern == SoundPattern.Trail) 4 else 1) {
        coroutineContext.ensureActive()
        val matches = find(anchor.id)
        coroutineContext.ensureActive()
        val fresh = matches.filterNot { it.id in seen }.distinctBy { it.id }
        when (pattern) {
            SoundPattern.Close -> return fresh.take(12)
            SoundPattern.Trail -> {
                val leg = fresh.take(3)
                anchor = leg.lastOrNull() ?: return batch
                batch.addAll(leg)
                leg.forEach { seen.add(it.id) }
            }
            SoundPattern.Artists -> {
                val turns = mutableMapOf<String, Int>()
                return fresh.map { song ->
                    val key = song.artist.normalName()
                    val turn = turns[key] ?: 0
                    turns[key] = turn + 1
                    turn to song
                }.sortedBy { it.first }.take(12).map { it.second }
            }
            SoundPattern.Albums -> {
                val tour = AlbumTour()
                tour.visit(seed)
                queue.forEach { tour.visit(it) }
                return fresh.filter(tour::visit).take(12)
            }
            SoundPattern.Detour -> return fresh.filter {
                val name = it.artist.normalName()
                name.isNotEmpty() && name != artist
            }.take(12)
            SoundPattern.Contrast -> {
                var left = 0
                var right = fresh.lastIndex
                while (left <= right && batch.size < 12) {
                    batch.add(if ((seen.size + batch.size) % 2 == 1) fresh[left++] else fresh[right--])
                }
                return batch
            }
        }
    }
    return batch
}
