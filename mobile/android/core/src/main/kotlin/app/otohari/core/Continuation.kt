package app.otohari.core

/**
 * Count rows consumed from the DN query, independently of the editable queue.
 * A page may overlap existing songs. A changed total or an inconsistent cursor
 * invalidates the estimate without affecting playback or the next request.
 */
@ConsistentCopyVisibility
data class QueueExtent private constructor(val consumed: Int, val total: Int) {
    val remaining get() = total - consumed

    fun appending(page: QueueExtent?): QueueExtent? =
        if (page == null || page.total != total) null else of(consumed + page.consumed, total)

    companion object {
        // JSONObject.optInt truncates decimals and can wrap oversized counts.
        internal fun fromPage(consumed: Int, total: Any?): QueueExtent? =
            of(consumed, (total as? Number)?.toString()?.toIntOrNull())

        internal fun restored(consumed: Any?, total: Any?): QueueExtent? =
            fromPage((consumed as? Number)?.toString()?.toIntOrNull() ?: -1, total)

        fun of(consumed: Int, total: Int?): QueueExtent? =
            if (total != null && total in 1..1_000_000_000 && consumed in 0 until total)
                QueueExtent(consumed, total) else null
    }
}

/** A retained window can begin after previously played songs have been trimmed. */
class QueueCount(private val windowStart: Int, private val loaded: Int, remaining: Int?) {
    val total = windowStart + loaded + (remaining ?: 0)
    val unknown = remaining == null
    val label get() = total.toString() + if (unknown) "+" else ""

    fun position(index: Int, language: AppLanguage): String {
        val loadedOnly = unknown && windowStart == 0
        val format = if (loadedOnly) InterfaceLabel.QueuePositionLoaded else InterfaceLabel.QueuePosition
        val position = language[format].replace("{n}", (windowStart + index + 1).toString())
            .replace("{total}", if (loadedOnly) total.toString() else label)
        if (loadedOnly || windowStart == 0 && loaded == total) return position
        val retained = language[InterfaceLabel.SortLoaded].replace("{n}", loaded.toString())
        val start = if (windowStart > 0) " · " + language[InterfaceLabel.QueueFrom] + (windowStart + 1) else ""
        return "$position · $retained$start"
    }
}

/** Capture the source when Play is pressed. Paging in another tab cannot redirect playback. */
data class Continuation(val cursor: String, val favorites: Boolean, val recent: Boolean, val source: Pin?,
                        val term: String = "", val shuffle: Boolean = false, val filter: TrackFilter = TrackFilter(),
                        val account: AccountRules? = null, val serverOrder: ServerOrder? = null, val view: AlbumView = AlbumView.Mine,
                        val extent: QueueExtent? = null, val ownedAlbumOnly: Boolean = false) {
    // Keep the original server cursor. Filtering after each fetch preserves its sort
    // and boundaries while excluding unowned tracks, even across an empty page.
    fun forAlbum(partial: Boolean) = if (partial) copy(ownedAlbumOnly = true, extent = null) else this

    suspend fun load(session: DroppedNeedle.Session, limit: Int = 40): TrackPage {
        require(!ownedAlbumOnly || source?.kind == Kind.Album)
        val page = session.tracks(favorites, cursor, source, recent, term, shuffle, filter, limit = limit,
            account = account, serverOrder = serverOrder, view = view)
        if (!ownedAlbumOnly) return page
        return TrackPage(page.tracks.albumPlayback(partial = true), page.next)
    }
}

data class QueuePage(val additions: List<Track>, val next: Continuation?, val fetched: QueueExtent? = null)

// A manual addition or a changed library can overlap an entire page. Only skip
// a bounded run automatically, then let the listener continue from that cursor.
suspend fun Continuation.upcomingPage(current: () -> List<Track>, load: suspend (Continuation) -> TrackPage): QueuePage {
    var request = this
    val visited = hashSetOf(cursor)
    var fetched: QueueExtent? = null
    repeat(4) { attempt ->
        val page = load(request)
        fetched = if (attempt == 0) page.extent else fetched?.appending(page.extent)
        val additions = extendQueue(current(), page)
        val next = page.next?.let {
            require(visited.add(it))
            request.copy(cursor = it, extent = request.extent?.appending(page.extent))
        }
        if (next == null || additions.isNotEmpty()) return QueuePage(additions, next, fetched)
        request = next
    }
    return QueuePage(emptyList(), request, fetched)
}

fun extendQueue(current: List<Track>, page: TrackPage): List<Track> {
    val seen = current.mapTo(hashSetOf()) { it.id }
    return page.tracks.filter { seen.add(it.id) }
}
