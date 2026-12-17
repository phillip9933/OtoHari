package app.otohari.core

import java.util.UUID

/** A return address is a position in a snapshot, not a file ID. A playlist may repeat a song. */
sealed interface QuickTarget {
    data class Row(val index: Int, val enqueue: Boolean = false) : QuickTarget
    data class Shortcut(val index: Int) : QuickTarget
    data class Explore(val index: Int) : QuickTarget
    data class Category(val block: LibraryBlock) : QuickTarget
    data class Recent(val key: String) : QuickTarget
    data object All : QuickTarget
    data object Catalog : QuickTarget
    data object Search : QuickTarget
    data object Query : QuickTarget
    data object Play : QuickTarget
    data object Shuffle : QuickTarget
    data object QueueAll : QuickTarget
    data object Back : QuickTarget
}

@ConsistentCopyVisibility
data class QuickPage internal constructor(
    val title: String = "Choose music", val rows: List<QuickRow> = emptyList(),
    val empty: String = "No music here yet.", val tracks: List<Track> = emptyList(),
    val start: QuickSelection? = null, val query: String? = null,
    val target: QuickTarget = QuickTarget.Row(0), val id: UUID = UUID.randomUUID(),
    internal val isWindow: Boolean = false, private val pinOffset: Int? = null
) {
    val followsPins get() = pinOffset != null
    fun visibleRows(pins: List<Pin>, limit: Int = 41) =
        pinOffset?.let { QuickMusic.pinRows(pins, it, limit) } ?: rows

    fun recent(searches: RecentSearches) = searches.matching(query.orEmpty(), Destination.All, ArtistScope.All)
        .filter { QuickMusic.searchTerm(it.term) != null }

    fun destination(visible: List<QuickRow>, station: Boolean, recent: List<SearchHint> = emptyList()): QuickTarget {
        if (query != null) {
            if (target is QuickTarget.Recent && recent.any { it.key == target.key }) return target
            if (target == QuickTarget.Catalog && QuickMusic.catalog(query) != null) return target
            if ((target is QuickTarget.Category || target == QuickTarget.All) && QuickMusic.searchTerm(query) != null)
                return target
            return QuickTarget.Query
        }
        if (target == QuickTarget.Search) return target
        if (visible.isEmpty()) return QuickTarget.Back
        if ((target == QuickTarget.Play || target == QuickTarget.Shuffle) && (start != null || tracks.isNotEmpty()))
            return target
        if (target == QuickTarget.QueueAll && !station && tracks.isNotEmpty()) return target
        if (target is QuickTarget.Shortcut) {
            val slots = visible.indices.filter { visible[it].folder !== QuickMusic.Pins }
            return QuickTarget.Row(slots.getOrNull(target.index) ?: visible.lastIndex)
        }
        if (target is QuickTarget.Explore) {
            val index = target.index.coerceIn(visible.indices)
            return if (visible[index].explore != null) QuickTarget.Explore(index) else QuickTarget.Row(index)
        }
        val row = target as? QuickTarget.Row ?: return QuickTarget.Row(0)
        val index = row.index.coerceIn(visible.indices)
        return QuickTarget.Row(index, row.enqueue && !station && visible[index].selection != null)
    }
}

/** Kept only while browsing this player's artwork. Live jobs and queue actions belong to the view. */
class QuickHistory private constructor(private val pages: List<QuickPage>, val lastQuery: String) {
    constructor() : this(listOf(QuickPage()), "")
    val current get() = pages.last()
    val atRoot get() = pages.size == 1

    private val rememberedQuery get() = current.query?.let { if (SongLink.present(it)) "" else it } ?: lastQuery
    private fun replace(page: QuickPage) = QuickHistory(pages.dropLast(1) + page, lastQuery)
    private fun push(page: QuickPage) = QuickHistory(
        if (pages.size < 20) pages + page else listOf(pages.first()) + pages.takeLast(18) + page,
        rememberedQuery)

    fun remember(target: QuickTarget) = replace(current.copy(target = target))
    // The first pin adds a shortcut while we're inside another folder.
    // Store a root slot without Pins. Deeper lists still use exact occurrences.
    fun rememberRow(index: Int, rows: List<QuickRow>): QuickHistory {
        if (!atRoot) return remember(QuickTarget.Row(index))
        val slot = rows.indices.filter { rows[it].folder !== QuickMusic.Pins }.indexOf(index)
        return remember(if (slot < 0) QuickTarget.Row(index) else QuickTarget.Shortcut(slot))
    }

    fun beginSearch() = remember(QuickTarget.Search).push(
        QuickPage(title = "Search", query = lastQuery, target = QuickTarget.Query))
    fun editQuery(text: String): QuickHistory {
        if (current.query == null) return this
        val value = if (text.length > 128) SongLink.extract(text) ?: return this else text
        return replace(current.copy(query = value, target = QuickTarget.Query))
    }
    fun open(folder: QuickMusic, rows: List<QuickRow>, empty: String = folder.emptyMessage,
             opened: Pin? = null): QuickHistory {
        val page = QuickPage(opened?.title ?: folder.title, rows, empty, folder.completeTracks(rows), folder.pagedStart(rows),
            isWindow = folder.isWindow, pinOffset = folder.pinOffset)
        if (!folder.replacesPage || atRoot) return push(page)
        // A refreshed Discover board or catalog page replaces all of its local More windows.
        val parent = pages.dropLastWhile { it.isWindow }.dropLast(1).ifEmpty { pages.take(1) }
        return QuickHistory(parent + page, lastQuery)
    }
    fun back() = if (atRoot) null else QuickHistory(pages.dropLast(1), rememberedQuery)
}
