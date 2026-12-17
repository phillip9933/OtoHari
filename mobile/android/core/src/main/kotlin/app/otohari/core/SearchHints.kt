package app.otohari.core

import org.json.JSONArray

/** A search is text and a destination, never a server result, recording ID or link. */
class SearchHint private constructor(val term: String, val destination: Destination, val scope: ArtistScope) {
    val label get() = if (destination == Destination.Artists && scope != ArtistScope.All) scope.title else destination.name
    val downloadCategory get() = DownloadSearch.categories.firstOrNull { it.destination == destination }
    internal val folded = DownloadSearch.fold(term)
    val key = destination.name + "/" + scope.key + "/" + folded

    companion object {
        fun create(input: String, destination: Destination, scope: ArtistScope = ArtistScope.All): SearchHint? {
            val term = input.trim()
            if (destination !in Destination.library || term.length !in 2..256 || term.any { it.isISOControl() } ||
                SongLink.present(term) || "://" in term || term.startsWith("OTOHARI1:", true)) return null
            return SearchHint(term, destination, if (destination == Destination.Artists) scope else ArtistScope.All)
        }
    }
}

class RecentSearches private constructor(val rows: List<SearchHint>) {
    constructor() : this(emptyList())

    fun adding(hint: SearchHint) = RecentSearches((listOf(hint) + rows.filterNot { it.key == hint.key }).take(12))

    fun showHints(source: BrowseSource, input: String): Boolean {
        if (!source.searchable || source.section != null || source.destination !in Destination.library) return false
        val term = input.trim()
        if (term.isEmpty()) return source.destination == Destination.All && rows.isNotEmpty()
        return term != source.query && SearchHint.create(term, source.destination) != null &&
            (source.destination in listOf(Destination.All, Destination.Artists, Destination.Albums, Destination.Tracks) ||
                matching(input, source.destination, source.artistScope).isNotEmpty())
    }

    fun matching(input: String, destination: Destination, scope: ArtistScope): List<SearchHint> {
        val term = DownloadSearch.fold(input.trim())
        return rows.filter { (destination == Destination.All || it.destination == destination) &&
            (destination != Destination.Artists || it.scope == scope) && term in it.folded }
    }

    fun encode(): String = JSONArray().apply {
        rows.forEach { put(JSONArray().put(it.term).put(it.destination.name.lowercase()).put(it.scope.key)) }
    }.toString()

    companion object {
        fun decode(data: String?): RecentSearches {
            if (data == null || data.length > 24_000) return RecentSearches()
            val array = runCatching { JSONArray(data) }.getOrNull() ?: return RecentSearches()
            val rows = (0 until minOf(array.length(), 12)).mapNotNull { index ->
                val row = array.optJSONArray(index) ?: return@mapNotNull null
                val destination = Destination.library.find { it.name.lowercase() == row.opt(1) } ?: return@mapNotNull null
                val scope = ArtistScope.entries.find { it.key == row.opt(2) } ?: return@mapNotNull null
                SearchHint.create(row.opt(0) as? String ?: return@mapNotNull null, destination, scope)
            }
            return RecentSearches(rows.distinctBy { it.key })
        }
    }
}

// DN's suggest endpoint includes external providers. Use only scoped library matches while typing.
suspend fun DroppedNeedle.Session.libraryHints(draft: SearchHint): List<SearchHint> {
    if (offlineOnly || draft.destination !in listOf(Destination.All, Destination.Artists, Destination.Albums, Destination.Tracks))
        return emptyList()
    val page = librarySearch(draft.term, hints = true)
    val buckets = listOf(
        Destination.Artists to page.picks.filter { it.pin.kind == Kind.Artist }.map { it.pin.title },
        Destination.Albums to page.picks.filter { it.pin.kind == Kind.Album }.map { it.pin.title },
        Destination.Tracks to page.page?.tracks.orEmpty().map { it.title }
    )
    // Interleave so a long artist list cannot displace every track and album.
    return (0 until 5).flatMap { rank ->
        buckets.mapNotNull { (category, titles) ->
            if (draft.destination != Destination.All && category != draft.destination) return@mapNotNull null
            val title = titles.getOrNull(rank) ?: return@mapNotNull null
            SearchHint.create(title, category, draft.scope)
        }
    }.distinctBy { it.key }.take(5)
}
