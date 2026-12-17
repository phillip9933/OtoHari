package app.otohari.playback

import android.content.SharedPreferences
import app.otohari.core.Track
import java.security.MessageDigest

/** Keep only fingerprints for the last 128 distinct sets of songs per listener.
 * Membership includes duplicate occurrences. Comparisons use the IDs listeners hear. */
internal class ShuffleHistory {
    private val recent = linkedMapOf<String, String>()
    private var save: ((String) -> Unit)? = null

    fun connect(prefs: SharedPreferences, owner: String) {
        val key = "$owner.shuffle"
        recent.clear()
        prefs.getString(key, null)?.takeIf { it.length < 17000 }?.split(' ')?.takeLast(128)?.forEach {
            if (it.matches(Regex("[0-9a-f]{128}"))) recent[it.take(64)] = it.drop(64)
        }
        save = { prefs.edit().putString(key, it).apply() }
    }

    fun draw(songs: List<Track>, positions: List<Int> = songs.indices.toList(),
             upcoming: Boolean = false, server: Boolean = false): List<Int> {
        if (positions.size < 2) return positions
        val ids = positions.map { songs[it].id }
        if (ids.all { it == ids.first() }) return if (server) positions else positions.shuffled()
        val group = fingerprint(ids.sorted())
        val last = recent[group] ?: if (upcoming) fingerprint(ids) else null
        var result = if (server) positions else positions.shuffled()
        var order = fingerprint(result.map { songs[it].id })
        // Bound the number of redraws even with many duplicate occurrences.
        if (order == last) {
            result = positions.shuffled()
            order = fingerprint(result.map { songs[it].id })
            if (order == last) {
                val other = result.indexOfFirst { songs[it].id != songs[result.first()].id }
                result = result.toMutableList().apply { java.util.Collections.swap(this, 0, other) }
                order = fingerprint(result.map { songs[it].id })
            }
        }
        recent.remove(group)
        recent[group] = order
        if (recent.size > 128) recent.remove(recent.keys.first())
        save?.invoke(recent.entries.joinToString(" ") { it.key + it.value })
        return result
    }

    private fun fingerprint(ids: List<String>): String {
        val bytes = ids.joinToString("") { it.length.toString() + ":" + it }.toByteArray()
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
