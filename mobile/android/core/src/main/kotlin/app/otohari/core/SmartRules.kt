package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

private val titleToken = Regex("[a-z0-9]{3,}")

enum class Condition(val label: String) {
    Query("Search library"), Genre("Genre"), Formats("Formats, e.g. flac,mp3"), Without("Exclude formats"),
    From("From year"), Through("Through year"), Min("At least this many plays"), Max("At most this many plays"),
    Older("Not played in days"), Within("Played within days"),
    NotGenre("Exclude genre"), NotFavorite("Exclude favorites"), ExactRating("Exact rating (1–5)"),
    Year("Exact year"), Plays("Exact play count"),
    NameContains("Name contains"), NameIs("Name is"), NameNot("Name is not"),
    ArtistContains("Artist contains"), ArtistIs("Artist is"), ArtistNot("Artist is not"),
    AlbumContains("Album contains"), AlbumIs("Album is"), AlbumNot("Album is not");

    internal val textField get() = when (this) {
        NameContains, NameIs, NameNot -> "title"
        ArtistContains, ArtistIs, ArtistNot -> "artist_name"
        AlbumContains, AlbumIs, AlbumNot -> "album_title"
        else -> null
    }

    // DN's q matches across fields. A Name rule must only inspect the track title.
    internal fun matchesText(actual: String, foldedNeedle: String): Boolean {
        if (actual.isEmpty()) return false
        val folded = DownloadSearch.fold(actual)
        return when (this) {
            NameContains, ArtistContains, AlbumContains -> foldedNeedle in folded
            NameIs, ArtistIs, AlbumIs -> folded == foldedNeedle
            NameNot, ArtistNot, AlbumNot -> folded != foldedNeedle
            else -> error("Expected a text condition")
        }
    }

    internal val usesPlayHistory get() = this == Min || this == Max || this == Plays || this == Older || this == Within

    fun valid(value: String) = when (this) {
        NameContains, NameIs, NameNot, ArtistContains, ArtistIs, ArtistNot, AlbumContains, AlbumIs, AlbumNot ->
            value.length <= 150 && value.none(Char::isISOControl) && DownloadSearch.fold(value).isNotBlank()
        Query -> value.isNotBlank()
        Genre, NotGenre -> value.isNotBlank() && value.length <= 160
        NotFavorite -> value == "true"
        ExactRating -> value.toIntOrNull() in 1..5
        Formats, Without -> value.length <= 300 && value.split(',').all { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9_.+-]{0,31}")) }
        From, Through, Year -> value.toIntOrNull() in 1..9999
        Min, Max, Plays -> value.toIntOrNull() in 0..1_000_000
        Older, Within -> value.toIntOrNull() in 1..36500
    }
}

/** Restrictions outside the Match any group, retained when a filter becomes a device playlist. */
data class SearchScope(val favorites: Boolean, val query: String) {
    val valid get() = (favorites || query.isNotEmpty()) && (query.isEmpty() || Condition.Query.valid(query))
    internal val params get() = buildMap {
        if (favorites) put("favorites", "true")
        if (query.isNotEmpty()) put("q", query)
    }
    val label get() = listOf(if (favorites) "Favorites" else "Tracks", query).filter { it.isNotEmpty() }.joinToString(" · ")
}

data class SmartRules(val filter: TrackFilter = TrackFilter(), val any: Boolean = false,
                      val extras: Map<Condition, String> = emptyMap(), val scope: SearchScope? = null,
                      val groups: List<SmartRules> = emptyList(), val limit: Int? = null) {
    internal val version get() = when {
        groups.isNotEmpty() || limit != null || any && filter.sort != TrackSort.Default || extended ||
            Condition.Year in extras || Condition.Plays in extras || extras.keys.any { it.textField != null } -> 3
        scope != null -> 2
        else -> 1
    }
    private val extended get() = Condition.NotGenre in extras || Condition.NotFavorite in extras || Condition.ExactRating in extras
    internal val orderedMerge get() = extended || groups.isNotEmpty() || any && count > 0 && filter.sort != TrackSort.Default ||
        filter.encoding != Encoding.Any && (Condition.Formats in extras || Condition.Without in extras)
    private val predicates: Int get() = extras.size + listOf(filter.favorites, filter.rating > 0, filter.encoding != Encoding.Any).count { it }
    val count: Int get() = predicates + groups.size
    val active get() = filter.active || extras.isNotEmpty() || groups.isNotEmpty()
    private val union get() = any && valid && count > 1
    val usesPlayHistory: Boolean get() = extras.keys.any { it.usesPlayHistory } || groups.any { it.usesPlayHistory }
    val advanced get() = extras.isNotEmpty() || union || groups.isNotEmpty()
    fun within(favorites: Boolean, query: String): SmartRules {
        if ((union || groups.isNotEmpty()) && (favorites || query.isNotEmpty())) return copy(scope = SearchScope(favorites, query))
        return copy(any = union, filter = filter.copy(favorites = filter.favorites || favorites),
            extras = if (query.isEmpty()) extras else extras + (Condition.Query to query))
    }
    val valid get() = size(0) in 1..256
    private fun size(depth: Int): Int {
        // 1.8 permits a sorted, limited slice of the whole library. Only
        // a bounded root may be empty. Never flatten an empty child group.
        if (count == 0 && (depth != 0 || limit == null || scope != null)) return 257
        if (depth > 7 || count > 255 || limit != null && limit !in 1..10000 ||
            depth > 0 && (scope != null || limit != null || filter.sort != TrackSort.Default) || !validFields) return 257
        var result = 1 + predicates
        for (group in groups) {
            result += group.size(depth + 1)
            if (result > 256) break
        }
        return result
    }
    private val validFields get() =
        (scope == null || scope.valid && (!scope.favorites || !filter.favorites) &&
            (scope.query.isEmpty() || Condition.Query !in extras)) &&
        extras.all { (field, value) -> field.valid(value) } &&
        (Condition.Formats !in extras || Condition.Without !in extras)
    val accountRating get() = filter.rating.takeIf { version == 1 && it > 0 && !filter.atMost && !filter.favorites &&
        filter.encoding == Encoding.Any && filter.sort == TrackSort.Default && extras.isEmpty() }

    // DN's folded q is a substring match across title, album and artist. Use
    // the longest mandatory title token to narrow candidates, then still test
    // the full title locally. Never replace a search or restrict an OR branch.
    internal val titleCandidate: String? get() {
        if (any && count > 1) return null
        val own = listOfNotNull(extras[Condition.NameContains], extras[Condition.NameIs])
            .flatMap { titleToken.findAll(DownloadSearch.fold(it)).map { token -> token.value }.toList() }
        return (own + groups.mapNotNull { it.titleCandidate }).maxByOrNull { it.length }
    }

    // DN evaluates text, format and rating predicates. Union independent result streams for Match any.
    internal fun plans(split: Boolean = false): List<SmartPlan> {
        require(valid && (split || !orderedMerge))
        val parts = mutableListOf<Map<String, String>>()
        val local = mutableMapOf<Condition, Int>()
        val text = mutableMapOf<Condition, String>()
        if (filter.favorites) parts += mapOf("favorites" to "true")
        val params = filter.parameters(true)
        if (filter.rating > 0) parts += params.filterKeys { it.startsWith("rating") }
        if (filter.encoding != Encoding.Any) parts += params.filterKeys { it == "formats" || it == "format_mode" }
        for (field in Condition.entries) {
            val value = extras[field] ?: continue
            when (field) {
                Condition.Query -> parts += mapOf("q" to value)
                Condition.Genre -> parts += mapOf("genre" to value.trim())
                // SmartMerge evaluates these against positive membership streams.
                Condition.NotGenre, Condition.NotFavorite, Condition.ExactRating -> check(split)
                Condition.Formats, Condition.Without -> parts += mapOf("formats" to value,
                    "format_mode" to if (field == Condition.Without) "without" else "with")
                else -> if (field.textField != null) text[field] = DownloadSearch.fold(value.trim())
                    else local[field] = value.toInt()
            }
        }
        val required = if (split) emptyMap() else scope?.params.orEmpty()
        if ((!any || count == 0) && !split) {
            val base = parts.fold(params + required) { acc, item -> acc + item }
            val hint = titleCandidate?.takeIf { "q" !in base }
            return listOf(SmartPlan(if (hint == null) base else base + ("q" to hint), local, text = text))
        }
        return parts.map { SmartPlan(it + required) } + if (local.isEmpty() && text.isEmpty()) emptyList()
            else listOf(SmartPlan(required, local, any, text = text))
    }
}

internal class SmartPlan(parameters: Map<String, String> = emptyMap(),
                         private val tests: Map<Condition, Int> = emptyMap(), private val any: Boolean = false, needsStats: Boolean = false,
                         private val text: Map<Condition, String> = emptyMap()) {
    val hasTests = tests.isNotEmpty() || text.isNotEmpty()
    val history = needsStats || tests.keys.any { it.usesPlayHistory }
    val params = if (history) parameters + ("include_play_stats" to "true") else parameters
    fun matches(row: JSONObject, stats: JSONObject?, now: Double): Boolean {
        for ((field, needle) in text) {
            if (field.matchesText(row.optString(checkNotNull(field.textField), ""), needle) == any) return any
        }
        val year = row.releaseYear()
        val id = row.getString("id")
        val stat = if (stats?.has(id) == true) stats.getJSONObject(id) else null
        val count = stat?.getLong("play_count") ?: 0
        val last = (stat?.opt("last_played") as? Number)?.toDouble()
        for ((field, value) in tests) {
            val match = when (field) {
                Condition.Year -> year == value
                Condition.Plays -> count == value.toLong()
                Condition.From -> year != null && year >= value
                Condition.Through -> year != null && year <= value
                Condition.Min -> count >= value
                Condition.Max -> count <= value
                Condition.Older -> count == 0L || last != null && last < now - value * 86400.0
                Condition.Within -> count > 0 && last != null && last >= now - value * 86400.0
                else -> error("Expected a local condition")
            }
            if (match == any) return any
        }
        return !any
    }
}

data class DeviceList(val title: String, val rules: SmartRules, val id: String = UUID.randomUUID().toString()) {
    init { require(id.matches(mbid) && rules.valid && title.isNotBlank() && title.toByteArray().size <= 200) }
    val pin get() = Pin(Kind.LocalSmart, id, title, "On this device")
    companion object {
        private fun SmartRules.json(): JSONObject {
            val fields = JSONObject()
            extras.forEach { (field, value) -> fields.put(field.name, value) }
            val row = JSONObject().put("any", any).put("filter", filter.encode()).put("extras", fields)
            if (scope != null) row.put("scope", JSONObject().put("favorites", scope.favorites).put("query", scope.query))
            if (limit != null) row.put("limit", limit)
            if (groups.isNotEmpty()) row.put("groups", JSONArray().apply { groups.forEach { put(it.json()) } })
            return row
        }

        fun encode(lists: List<DeviceList>) = JSONArray().apply {
            for (list in lists) put(list.rules.json().put("version", list.rules.version).put("id", list.id).put("title", list.title))
        }.toString()

        internal fun ruleData(rules: SmartRules) = rules.json()
        internal fun ruleData(row: JSONObject) = parse(row, 0, false)

        private fun parse(row: JSONObject, depth: Int, list: Boolean = true): SmartRules {
            require(depth <= 7)
            val scope = if (row.has("scope")) {
                val value = row.getJSONObject("scope")
                require(value.length() == 2)
                SearchScope(value.get("favorites") as Boolean, value.get("query") as String)
            } else null
            val extras = row.getJSONObject("extras")
            val limit = if (row.has("limit")) row.get("limit") as Int else null
            val groups = if (row.has("groups")) {
                val entries = row.getJSONArray("groups")
                require(entries.length() in 1..255)
                List(entries.length()) { parse(entries.getJSONObject(it), depth + 1) }
            } else emptyList()
            val fields = 3 + listOf(scope != null, limit != null, groups.isNotEmpty()).count { it }
            require(row.length() == fields + if (depth == 0 && list) 3 else 0)
            return SmartRules(TrackFilter.decode(row.getJSONObject("filter")), row.get("any") as Boolean,
                extras.keys().asSequence().associate { key -> Condition.valueOf(key) to (extras.get(key) as String) },
                scope, groups, limit)
        }

        fun decode(value: String): List<DeviceList> {
            val rows = JSONArray(value)
            return List(rows.length()) {
                val row = rows.getJSONObject(it)
                val rules = parse(row, 0)
                require(row.get("version") == rules.version)
                DeviceList(row.getString("title"), rules, row.getString("id"))
            }.also { require(it.distinctBy { list -> list.id }.size == it.size) }
        }
    }
}
