package app.otohari.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Read each saved album once. Title search is only a way to find candidates for older files. */
class LibraryDetails private constructor(val tracks: List<Track>) {
    companion object {
        private fun Track.query() = if (albumId.isNotEmpty()) albumId to "" else "" to title.trim().take(96)
        fun batches(tracks: List<Track>) = tracks.distinctBy { it.id }.groupBy { it.query() }.values.map(::LibraryDetails)
    }

    suspend fun resolve(session: DroppedNeedle.Session): Map<String, Track> = resolve(session, null)

    /** Keep only an ordered list of downloaded IDs. Dates and counts stay out of the local index. */
    suspend fun played(session: DroppedNeedle.Session): Map<String, Double> {
        val times = mutableMapOf<String, Double>()
        val unique = resolve(session, times)
        return times.filterKeys { it in unique }
    }

    private suspend fun resolve(session: DroppedNeedle.Session, times: MutableMap<String, Double>?): Map<String, Track> {
        val (album, term) = tracks.first().query()
        if (album.isEmpty() && term.isEmpty()) return emptyMap()
        val source = album.takeIf { it.isNotEmpty() }?.let { Pin(Kind.Album, identifier(it), "") }
        val saved = tracks.associateBy { it.id }
        val matched = mutableMapOf<String, Track>()
        val seen = hashSetOf<String>()
        val cursors = hashSetOf<String>()
        var cursor: String? = null
        repeat(if (source == null) 5 else 100) {
            currentCoroutineContext().ensureActive()
            val page = session.tracks(false, cursor, source, term = term, limit = 100, includePlayStats = times != null)
            if (times != null && page.playStats == null) throw HistoryUnavailable()
            for (row in page.tracks) {
                val old = saved[row.id] ?: continue
                if (!seen.add(row.id) || (source != null && row.albumId != album)) matched.remove(row.id)
                else {
                    matched[row.id] = row.withFallback(old)
                    if (times != null) {
                        val stat = page.playStats?.optJSONObject(row.id) ?: throw HistoryUnavailable()
                        val count = (stat.opt("play_count") as? Number)?.toDouble() ?: throw HistoryUnavailable()
                        val last = (stat.opt("last_played") as? Number)?.toDouble()
                        if (count == 0.0 && stat.isNull("last_played")) continue
                        if (count <= 0 || count % 1.0 != 0.0 || last == null || !last.isFinite() || last <= 0)
                            throw HistoryUnavailable()
                        times[row.id] = last
                    }
                }
            }
            val next = page.next ?: return matched
            if (!cursors.add(next)) {
                if (times != null) throw HistoryUnavailable()
                return emptyMap()
            }
            cursor = next
        }
        // A truncated result cannot establish uniqueness.
        if (times != null) throw HistoryUnavailable()
        return emptyMap()
    }

    private fun Track.withFallback(old: Track): Track {
        val sameArtist = (artist.isBlank() || artist == old.artist) && (artistId == null || old.artistId == null || artistId == old.artistId)
        val sameCredit = (albumArtistName == null || old.albumArtistName == null || albumArtistName == old.albumArtistName) &&
            (albumArtistId == null || old.albumArtistId == null || albumArtistId == old.albumArtistId)
        val radio = RadioSeed(seed?.artist ?: old.seed?.artist?.takeIf { sameArtist }, seed?.album ?: old.seed?.album,
            seed?.recording ?: old.seed?.recording, seed?.genre ?: old.seed?.genre)
        return copy(title = title.ifBlank { old.title }, artist = artist.ifBlank { old.artist },
            album = album.ifBlank { old.album }, durationSeconds = durationSeconds ?: old.durationSeconds,
            loudness = loudness.filling(old.loudness), seed = radio.takeUnless { it == RadioSeed(null, null, null, null) },
            trackNumber = trackNumber ?: old.trackNumber, discNumber = discNumber ?: old.discNumber,
            artistId = artistId ?: old.artistId?.takeIf { sameArtist }, dateAdded = dateAdded ?: old.dateAdded,
            sourceAudio = sourceAudio ?: old.sourceAudio?.takeIf { format == null || format == old.format },
            year = year ?: old.year, format = format ?: old.format, playlistArt = playlistArt ?: old.playlistArt,
            albumArtistId = albumArtistId ?: old.albumArtistId?.takeIf { sameCredit },
            albumArtistName = albumArtistName ?: old.albumArtistName?.takeIf { sameCredit })
    }
}

class HistoryUnavailable : Exception()
