package app.otohari.core

import java.util.UUID

/** Snapshot of one visible shelf. Only a complete library result can follow its parent cursor. */
class DetailSequence private constructor(
    private val entries: List<IndexedValue<Pin>>, val position: Int,
    private val sourceSize: Int, private val consumed: Set<String>, val request: Request?
) {
    class Request internal constructor(val cursor: String, val automatic: Boolean) {
        val id = UUID.randomUUID()
    }

    class Extension internal constructor(val run: DetailSequence, val additions: BrowsePage)

    val size get() = entries.size
    val current get() = entries[position].value
    val sourceIndex get() = entries[position].index
    val previous get() = entries.getOrNull(position - 1)?.value
    val next get() = entries.getOrNull(position + 1)?.value
    val nearEnd get() = position >= size - 3

    fun moved(step: Int): DetailSequence? {
        if (step != -1 && step != 1 || position + step !in entries.indices) return null
        return DetailSequence(entries, position + step, sourceSize, consumed, request)
    }

    /** Apply to the latest position, even if the listener moved during the read. */
    fun extending(origin: Request, page: BrowsePage): Extension? {
        if (request !== origin) return null
        val visited = consumed + origin.cursor
        val seen = entries.mapTo(hashSetOf()) { it.value.key }
        val fresh = page.picks.filter { it.pin.kind == current.kind && seen.add(it.pin.key) }
        val rows = entries + fresh.mapIndexed { index, pick -> IndexedValue(sourceSize + index, pick.pin) }
        // A sparse release filter can already scan ten pages. Ask before scanning another batch.
        val cursor = page.next?.takeUnless { it in visited }
        val run = DetailSequence(rows, position, sourceSize + fresh.size, visited, cursor?.let { Request(it, fresh.isNotEmpty()) })
        return Extension(run, page.copy(picks = fresh, next = cursor))
    }

    companion object {
        fun start(selected: Pin, pins: List<Pin>, source: BrowseSource? = null,
                  picks: List<Pick> = emptyList(), cursor: String? = null): DetailSequence? {
            if (selected.kind != Kind.Album && selected.kind != Kind.Artist) return null
            val entries = pins.withIndex().filter { it.value.kind == selected.kind }.distinctBy { it.value.key }
            val position = entries.indexOfFirst { it.value.key == selected.key }
            if (position < 0) return null
            val paged = cursor != null && source != null && when {
                source.detail != null -> source.artistCollections && source.artistSection != ArtistSection.Related
                else -> source.destination in listOf(Destination.Albums, Destination.Artists, Destination.Added)
            } && pins.size == picks.size && pins.indices.all {
                pins[it].kind == selected.kind && pins[it].key == picks[it].pin.key
            }
            if (entries.size < 2 && !paged) return null
            return DetailSequence(entries, position, pins.size, emptySet(), if (paged) Request(requireNotNull(cursor), true) else null)
        }
    }
}
