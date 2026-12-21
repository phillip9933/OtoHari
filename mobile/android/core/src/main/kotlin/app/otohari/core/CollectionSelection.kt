package app.otohari.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

val Pin.selectableCollection get() = when (kind) {
    Kind.Artist, Kind.Album, Kind.Genre, Kind.Playlist, Kind.Smart, Kind.LocalSmart -> true
    else -> false
}

class EmptyCollection(val title: String) : Exception()
class CollectionLimit : Exception()

/** Snapshot the displayed music, keeping selection order and repeated tracks across releases. */
class CollectionSelection private constructor(val rows: List<Pin>, private val selected: Set<Int>) {
    companion object {
        fun from(picks: List<Pick>, start: Pin? = null): CollectionSelection? {
            val rows = picks.map { it.pin }.filter { it.selectableCollection }.distinctBy { it.key }
            if (rows.isEmpty()) return null
            val result = CollectionSelection(rows, emptySet())
            if (start == null) return result
            val index = rows.indexOfFirst { it.key == start.key }
            return if (index == -1) null else result.toggle(index)
        }
    }

    val count get() = selected.size
    val first get() = selected.firstOrNull()
    operator fun contains(index: Int) = index in selected
    fun toggle(index: Int) = when {
        index !in rows.indices -> this
        index in selected -> CollectionSelection(rows, selected - index)
        else -> CollectionSelection(rows, selected + index)
    }
    fun choosing(indices: Set<Int>): CollectionSelection {
        require(indices.all { it in rows.indices })
        return CollectionSelection(rows, indices.toSet())
    }
    fun all() = CollectionSelection(rows, rows.indices.toSet())
    /** Shuffle collection order while keeping each collection's internal track order intact. */
    fun shuffledAll() = CollectionSelection(rows.shuffled(), rows.indices.toSet())
    fun clear() = CollectionSelection(rows, emptySet())

    suspend fun review(session: DroppedNeedle.Session, layout: HomeLayout) = review { pin, cursor ->
        if (pin.kind == Kind.LocalSmart) {
            val list = layout.smart.single { it.id == pin.id }
            TrackPage(session.resolveSmart(rules = list.rules), null)
        } else session.open(pin, cursor)
    }

    /** Never enqueue a partial selection when an item is empty or a later page fails. */
    internal suspend fun review(load: suspend (Pin, String?) -> TrackPage): TrackSelection {
        require(selected.isNotEmpty())
        val songs = mutableListOf<Track>()
        var pages = 0
        for (index in selected) {
            val item = rows[index]
            val start = songs.size
            val cursors = mutableSetOf<String>()
            var cursor: String? = null
            do {
                currentCoroutineContext().ensureActive()
                if (++pages > 500) throw CollectionLimit()
                val page = load(item, cursor)
                currentCoroutineContext().ensureActive()
                if (page.tracks.size > 10_000 - songs.size) throw CollectionLimit()
                songs.addAll(page.tracks)
                cursor = page.next
                require(cursor == null || cursor.isNotBlank() && cursors.add(cursor))
            } while (cursor != null)
            if (songs.size == start) throw EmptyCollection(item.title)
        }
        return TrackSelection(songs).all()
    }
}
