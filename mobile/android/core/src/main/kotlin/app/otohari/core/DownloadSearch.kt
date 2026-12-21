package app.otohari.core

import java.text.Normalizer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One immutable index per completed download inventory. No network or account lookups. */
class DownloadSearch private constructor(private val rows: Map<LibraryBlock, List<Entry>>) {
    private class Entry(val pick: Pick, val text: String)

    companion object {
        val categories = listOf(LibraryBlock.Tracks, LibraryBlock.Artists, LibraryBlock.Albums,
            LibraryBlock.Genres, LibraryBlock.Playlists)
        private val marks = Regex("\\p{M}+")
        private val space = Regex("[\\s\\p{Z}]+")
        internal fun fold(value: String) = Normalizer.normalize(value, Normalizer.Form.NFKD)
            .replace(marks, "").lowercase()

        private fun text(track: Track) = fold(listOfNotNull(track.title, track.artist,
            track.albumArtistName, track.album, track.seed?.genre, track.year?.toString()).joinToString("\u0000"))

        suspend fun build(files: DownloadedLibrary, playlists: LibraryContents? = null): DownloadSearch {
            val pages = categories.associateWith { category ->
                currentCoroutineContext().ensureActive()
                val page = if (category == LibraryBlock.Playlists && playlists != null) playlists else files.contents(category)
                page.picks.mapIndexed { i, pick ->
                    if (i % 64 == 0) currentCoroutineContext().ensureActive()
                    val pin = pick.pin
                    Entry(pick, when (category) {
                        LibraryBlock.Tracks -> text(files.byID.getValue(pin.id))
                        LibraryBlock.Albums -> fold(pin.title + "\u0000" + pin.detail + "\u0000" +
                            pick.tracks.mapNotNull { it.year }.distinct().joinToString("\u0000"))
                        else -> fold(pin.title)
                    })
                }
            }
            return DownloadSearch(pages)
        }

        fun songDetail(track: Track) = listOfNotNull(track.artist.takeIf { it.isNotBlank() },
            track.year?.toString(), track.format?.uppercase()).joinToString(" · ")

        fun subtitle(pick: Pick): String {
            if (pick.pin.kind == Kind.Track) return songDetail(pick.pin.track())
            val years = if (pick.pin.kind == Kind.Album) pick.tracks.mapNotNull { it.year } else emptyList()
            val dates = listOfNotNull(years.minOrNull(), years.maxOrNull()).distinct().joinToString("–")
            return listOf(pick.pin.detail, dates, pick.tracks.size.toString() + " saved")
                .filter { it.isNotBlank() }.joinToString(" · ")
        }

        // Play all and multi-select use inventory order, independent of search ranking.
        suspend fun savedSongs(tracks: List<Track>, query: String): List<Track> {
            if (query.isBlank()) return tracks
            val match = matchesSong(query)
            val context = currentCoroutineContext()
            return tracks.filterIndexed { index, track ->
                if (index % 64 == 0) context.ensureActive()
                match(track)
            }
        }

        fun matchesSong(query: String): (Track) -> Boolean {
            val words = terms(query)
            return { track -> words.isEmpty() || text(track).let { value -> words.all(value::contains) } }
        }

        private fun terms(query: String) = fold(query).split(space).filter(String::isNotBlank).distinct()
    }

    suspend fun results(query: String, scope: LibraryBlock? = null): Map<LibraryBlock, LibraryContents> {
        val words = terms(query)
        val found = mutableMapOf<LibraryBlock, LibraryContents>()
        for ((block, entries) in rows) {
            if (scope != null && scope != block) continue
            val hits = entries.mapIndexedNotNull { i, entry ->
                if (i % 64 == 0) currentCoroutineContext().ensureActive()
                entry.pick.takeIf { words.all(entry.text::contains) }
            }
            if (hits.isNotEmpty()) found[block] = LibraryContents(hits,
                if (block == LibraryBlock.Tracks) hits.map { it.pin.track() } else emptyList())
        }
        return found
    }
}

