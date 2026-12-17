package app.otohari.core

/** Capture the source when Play is pressed. Paging in another tab cannot redirect playback. */
data class Continuation(val cursor: String, val favorites: Boolean, val recent: Boolean, val source: Pin?,
                        val term: String = "", val shuffle: Boolean = false, val filter: TrackFilter = TrackFilter(),
                        val account: AccountRules? = null, val serverOrder: ServerOrder? = null) {
    suspend fun load(session: DroppedNeedle.Session, limit: Int = 40) = session.tracks(favorites, cursor, source, recent, term, shuffle, filter, limit = limit, account = account, serverOrder = serverOrder)
}

data class QueuePage(val additions: List<Track>, val next: Continuation?)

// A manual addition or a changed library can overlap an entire page. Only skip
// a bounded run automatically, then let the listener continue from that cursor.
suspend fun Continuation.upcomingPage(current: () -> List<Track>, load: suspend (Continuation) -> TrackPage): QueuePage {
    var request = this
    val visited = hashSetOf(cursor)
    repeat(4) {
        val page = load(request)
        val additions = extendQueue(current(), page)
        val next = page.next?.let {
            require(visited.add(it))
            request.copy(cursor = it)
        }
        if (next == null || additions.isNotEmpty()) return QueuePage(additions, next)
        request = next
    }
    return QueuePage(emptyList(), request)
}

fun extendQueue(current: List<Track>, page: TrackPage): List<Track> {
    val seen = current.mapTo(hashSetOf()) { it.id }
    return page.tracks.filter { seen.add(it.id) }
}
