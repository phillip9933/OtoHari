package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** Interpret only filters the shipping Home board can express exactly. Unsupported rules must
 * never turn into a broader search. The UUID is shared with the Library editor on this device. */
internal class SavedHomeFilters(raw: JSONArray?, current: List<FilteredSection>?) {
    private val definitions = (0 until (raw?.length() ?: 0)).mapNotNull { raw?.optJSONObject(it) }
        .groupBy { it.opt("id") as? String }
    private val sections = current?.toMutableList()
    val result get() = sections?.toList()
    val names = mutableListOf<String>()

    fun place(key: String, after: Int, boardIndex: Int, library: Boolean = false, display: (SectionKind) -> ShelfDisplay): Boolean {
        val list = sections ?: return false
        val definition = definitions[key]?.singleOrNull() ?: return false
        val filter = runCatching { decode(key, definition) }.getOrNull() ?: return false
        val slot = SectionSlot(after, display(filter.kind), boardIndex)
        val imported = if (library) filter.copy(library = slot) else filter.copy(home = slot)
        val index = list.indexOfFirst { it.id == imported.id }
        if (index < 0) {
            if (list.size >= 64) return false
            list.add(imported)
        } else {
            val existing = list[index]
            val prior = existing.slot(!library)
            if (existing.copy(home = null, library = null) != filter || prior != null && prior != slot) return false
            list[index] = existing.placed(!library, slot)
        }
        names.add(filter.name)
        return true
    }

    internal fun decode(key: String, row: JSONObject): FilteredSection {
        val id = key.removePrefix("library-filter-").lowercase()
        require(id.matches(mbid))
        val allowed = setOf("kind", "id", "name", "query", "favorites", "sort", "rating", "ratingMode",
            "formats", "formatMode", "artistScope")
        require(row.keys().asSequence().all { it in allowed })
        fun text(key: String, fallback: String) = if (row.has(key)) row.get(key) as String else fallback
        val kind = SectionKind.entries.single { it.name.lowercase() == row.get("kind") }
        val artists = kind == SectionKind.Artists
        val songs = kind == SectionKind.Songs
        val sort = text("sort", if (songs) "title" else "name")
        val rating = if (row.has("rating")) row.get("rating") as Int else 0
        val ratingMode = text("ratingMode", "at_least")
        val formatMode = text("formatMode", "with")
        require(ratingMode in setOf("at_most", "at_least") && formatMode in setOf("with", "without"))
        val values = if (row.has("formats")) row.getJSONArray("formats") else JSONArray()
        val formats = List(values.length()) { i ->
            val item = values.get(i) as String
            require(',' !in item && Condition.Formats.valid(item))
            item.lowercase()
        }.distinct()
        require(!artists || (rating == 0 && formats.isEmpty()))
        require(artists || !row.has("artistScope"))
        val scope = if (!artists) ArtistScope.Albums else ArtistScope.entries.single { it.key == text("artistScope", "all") }
        val order = if (songs) SectionOrder.Name else SectionOrder.entries.single { it.key == sort }
        val trackSort = if (!songs) TrackSort.Default else TrackSort.entries.single {
            it.key == sort && it != TrackSort.Default && it != TrackSort.Plays
        }
        val base = TrackFilter(favorites = row.has("favorites") && row.get("favorites") as Boolean,
            rating = rating, atMost = ratingMode == "at_most", sort = trackSort,
            descending = sort in setOf("date_added", "year", "album_count"))
        val field = if (formatMode == "without") Condition.Without else Condition.Formats
        val extras = if (formats.isEmpty()) emptyMap() else mapOf(field to formats.joinToString(","))
        return FilteredSection(id, (row.get("name") as String).trim(), kind, text("query", "").trim(),
            SmartRules(base, extras = extras), scope = scope, order = order, library = null)
            .also { require(it.valid) }
    }
}
