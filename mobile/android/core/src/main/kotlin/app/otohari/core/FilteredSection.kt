package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class SectionKind { Songs, Albums, Artists }
enum class SectionOrder(val key: String, val label: String) {
    Name("name", "Name"), Added("date_added", "Date added"), Artist("artist", "Artist"),
    Year("year", "Release year"), Albums("album_count", "Album count");

    fun supports(kind: SectionKind) = when (kind) {
        SectionKind.Artists -> this == Name || this == Added || this == Albums
        SectionKind.Albums -> this != Albums
        SectionKind.Songs -> this == Name // Songs use the sort in TrackFilter.
    }
}

// A slot counts preceding built-in sections. Hiding one screen never changes the other.
data class SectionSlot(val after: Int = 0, val display: ShelfDisplay? = null, val boardIndex: Int? = null) {
    init { require(after in 0..128 && (boardIndex == null || boardIndex in 0..191)) }
    fun style(kind: SectionKind, tv: Boolean) = display ?: if (tv) ShelfDisplay(true, 5, rows = 1)
        else ShelfDisplay(kind != SectionKind.Songs)
}

// A shared filter may appear at the same offset as another filter in opposite orders on the two boards.
// Old and manually added slots keep their stable relative order.
fun List<FilteredSection>.onBoard(home: Boolean): List<FilteredSection> =
    filter { it.slot(home) != null }.sortedWith(compareBy({ it.slot(home)!!.after }, { it.slot(home)!!.boardIndex }))

/** Include ties in saved order. Use the same row sequence for drawing and for moving one step. */
fun List<FilteredSection>.sectionKeys(builtins: List<String>, home: Boolean): List<String> {
    val keys = builtins.toMutableList()
    for (row in onBoard(home).asReversed()) {
        keys.add(minOf(checkNotNull(row.slot(home)).after, builtins.size), row.key)
    }
    return keys
}

/** The storage format counts preceding built-in shelves, while the editor shows one ordered list.
 * Only rewrite the selected board, keeping each filter’s other position intact. */
fun List<FilteredSection>.inBoardOrder(keys: List<String>, home: Boolean): List<FilteredSection> {
    val active = onBoard(home).associateBy { it.key }
    if (active.isEmpty()) return this
    val positions = mutableMapOf<String, SectionSlot>()
    var after = 0
    keys.forEachIndexed { index, key ->
        val slot = active[key]?.slot(home)
        if (slot == null) after++ else positions[key] = slot.copy(after = after, boardIndex = index)
    }
    return map { if (it.slot(home) != null) it.placed(home, positions[it.key]) else it }
}

data class FilteredSection(
    val id: String = UUID.randomUUID().toString(), val name: String = "", val kind: SectionKind = SectionKind.Songs,
    val query: String = "", val rules: SmartRules = SmartRules(), val favoritesOnly: Boolean = false,
    val scope: ArtistScope = ArtistScope.Albums, val order: SectionOrder = SectionOrder.Name,
    val home: SectionSlot? = null, val library: SectionSlot? = SectionSlot()
) {
    val key get() = "filtered.$id"
    val valid: Boolean get() {
        if (!id.matches(mbid) || name.isBlank() || name.length > 100 || name.any(Char::isISOControl) ||
            !order.supports(kind) || query.length > 150 || query.any(Char::isISOControl) ||
            rules.scope != null || rules.limit != null || Condition.Query in rules.extras ||
            rules.count > 0 && !rules.valid) return false
        if (kind == SectionKind.Songs) return !favoritesOnly || !rules.filter.favorites
        if (favoritesOnly || rules.any || rules.groups.isNotEmpty() || rules.filter.sort != TrackSort.Default) return false
        return if (kind == SectionKind.Artists) rules.extras.isEmpty() && rules.filter.encoding == Encoding.Any
        else rules.extras.keys.all { it == Condition.Formats || it == Condition.Without } &&
            (rules.extras.isEmpty() || rules.filter.encoding == Encoding.Any)
    }
    fun slot(onHome: Boolean) = if (onHome) home else library
    fun placed(onHome: Boolean, slot: SectionSlot?) = if (onHome) copy(home = slot) else copy(library = slot)
    val destination get() = when (kind) {
        SectionKind.Artists -> Destination.Artists
        SectionKind.Albums -> Destination.Albums
        SectionKind.Songs -> if (favoritesOnly) Destination.Favorites else Destination.Tracks
    }
    fun source(onHome: Boolean) = BrowseSource(destination, query = query, artistScope = scope,
        filter = rules.filter, matchAny = rules.any, conditions = rules.extras, groups = rules.groups,
        section = this, returnHome = onHome)

    internal fun collectionParams(cursor: String?): Map<String, String> = buildMap {
        require(valid && kind != SectionKind.Songs)
        put("limit", "40")
        if (cursor != null) put("after", cursor)
        if (query.isNotBlank()) put("q", query.trim())
        put("sort", order.key)
        put("order", if (rules.filter.descending) "desc" else "asc")
        if (kind == SectionKind.Artists) put("scope", scope.key)
        if (rules.filter.favorites) put("favorites", "true")
        putAll(rules.filter.parameters(false))
        for ((field, formats) in rules.extras) {
            put("formats", formats)
            put("format_mode", if (field == Condition.Without) "without" else "with")
        }
    }

    companion object {
        fun from(source: BrowseSource): FilteredSection? {
            if (!source.canSaveSection) return null
            val kind = when (source.destination) {
                Destination.Artists -> SectionKind.Artists
                Destination.Albums -> SectionKind.Albums
                Destination.Favorites, Destination.Tracks -> SectionKind.Songs
                else -> return null
            }
            val sort = source.collectionSort
            val rules = if (sort == null) source.rules else source.rules.copy(filter = source.filter.copy(descending = sort.descending))
            return FilteredSection(kind = kind, query = source.query.trim(), rules = rules,
                order = SectionOrder.entries.firstOrNull { it.key == sort?.field?.key } ?: SectionOrder.Name,
                scope = source.artistScope, favoritesOnly = source.destination == Destination.Favorites)
        }

        private fun SectionSlot.json() = JSONObject().put("after", after).put("display", display?.encode() ?: "").put("boardIndex", boardIndex)
        private fun JSONObject.slot(key: String): SectionSlot? {
            if (!has(key)) return null
            val value = getJSONObject(key)
            require(value.length() == if (value.has("boardIndex")) 3 else 2)
            val raw = value.get("display") as String
            return SectionSlot(value.get("after") as Int, if (raw.isEmpty()) null else requireNotNull(ShelfDisplay.decode(raw)),
                if (value.has("boardIndex")) value.get("boardIndex") as Int else null)
        }

        private fun checked(list: List<FilteredSection>): List<FilteredSection> {
            require(list.size <= 64 && list.distinctBy { it.id }.size == list.size && list.all { it.valid })
            return list
        }
        fun encode(list: List<FilteredSection>) = JSONObject().put("version", 1).put("sections", JSONArray().apply {
            for (section in checked(list)) with(section) {
                put(JSONObject().put("id", id).put("name", name).put("kind", kind.name).put("query", query)
                    .put("rules", DeviceList.ruleData(rules)).put("favorites", favoritesOnly).put("scope", scope.key)
                    .put("order", order.key).put("home", home?.json()).put("library", library?.json()))
            }
        }).toString()

        fun decode(raw: String?): List<FilteredSection> {
            if (raw == null) return emptyList()
            val root = JSONObject(raw)
            require(root.length() == 2 && root.get("version") == 1)
            val items = root.getJSONArray("sections")
            require(items.length() <= 64)
            return checked(List(items.length()) { i ->
                val row = items.getJSONObject(i)
                require(row.length() == 8 + listOf("home", "library").count(row::has))
                FilteredSection(row.get("id") as String, row.get("name") as String, SectionKind.valueOf(row.get("kind") as String),
                    row.get("query") as String, DeviceList.ruleData(row.getJSONObject("rules")), row.get("favorites") as Boolean,
                    ArtistScope.entries.single { it.key == row.get("scope") }, SectionOrder.entries.single { it.key == row.get("order") },
                    row.slot("home"), row.slot("library"))
            })
        }
    }
}

// Evaluate only a preview's worth of expensive grouped filters while browsing.
// A tap on a preview resolves the ordinary queue and finds the exact selected ID again.
class FilterSample internal constructor(val picks: List<Pick>, private val page: TrackPage?,
                                        private val source: BrowseSource, private val truncated: Boolean) {
    suspend fun playback(session: DroppedNeedle.Session, index: Int): FilterPlayback {
        val id = requireNotNull(page).tracks[index].id
        val full = if (truncated) session.resolveSmart(rules = source.playlistRules) else page.tracks
        val start = full.indexOfFirst { it.id == id }
        if (start < 0) throw PlaylistChanged()
        return FilterPlayback(full, start, source.continuation(page.next, page.extent))
    }
}

class FilterPlayback(val songs: List<Track>, val index: Int, val next: Continuation?)

suspend fun DroppedNeedle.Session.filterSample(section: FilteredSection, onHome: Boolean, tv: Boolean): FilterSample? {
    require(section.valid)
    val capacity = section.slot(onHome)?.style(section.kind, tv)?.capacity ?: return null
    if (capacity == 0) return null
    val source = section.source(onHome)
    val advanced = source.filterable && source.rules.advanced
    val page = if (advanced) BrowsePage(TrackPage(resolveSmart(rules = source.playlistRules.copy(limit = capacity + 1)), null))
        else source.load(this, HomeLayout.restore())
    val tracks = page.page?.tracks.orEmpty()
    val rows = if (tracks.isEmpty()) page.picks.take(capacity) else tracks.take(capacity).map { Pick(it.pin(), section.name) }
    return FilterSample(rows, page.page, source, advanced && tracks.size > capacity)
}
