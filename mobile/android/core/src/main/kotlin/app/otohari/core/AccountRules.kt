package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** DN rules are ordered and allow repeated fields. Never flatten them into the device rule map. */
enum class RuleField(val key: String, val label: String, vararg val operators: String) {
    Rating("rating", "Rating", "at_least", "at_most", "is", "is_unrated"),
    Favorite("favorite", "Favorite", "yes", "no"),
    Artist("artist", "Artist", "is", "is_not"),
    Genre("genre", "Genre", "is", "is_not"),
    Year("year", "Year", "is", "at_least", "at_most", "between"),
    Plays("play_count", "Play count", "is", "at_least", "at_most", "between"),
    Last("last_played", "Last played", "in_last", "not_in_last", "never");

    fun rule(op: String = operators.first()) = AccountRule(this, op, when (this) {
        Rating -> if (op == "is_unrated") "" else "4"
        Last -> if (op == "never") "" else "30"
        Plays -> if (op == "at_least") "1" else "0"
        else -> ""
    })
}

data class AccountRule(val field: RuleField, val op: String, val value: String = "", val end: String = "") {
    val noValue get() = this.field == RuleField.Favorite || op == "is_unrated" || op == "never"
    val valid: Boolean get() {
        if (op !in this.field.operators || (op != "between" && end.isNotEmpty())) return false
        if (noValue) return value.isEmpty()
        val range = when (this.field) {
            RuleField.Artist, RuleField.Genre -> return value.isNotBlank() && value == value.trim() &&
                value.none(Char::isISOControl) && value.toByteArray().size <= 120
            RuleField.Rating -> 1..5
            RuleField.Year -> 1800..2100
            RuleField.Plays -> (if (op == "at_least") 1 else 0)..1_000_000
            RuleField.Last -> 1..36500
            RuleField.Favorite -> return false
        }
        val first = value.toIntOrNull() ?: return false
        return first in range && (op != "between" || end.toIntOrNull() in first..range.last)
    }

    fun label(names: Map<String, String> = emptyMap(), albums: Boolean = false): String {
        val amount = when (op) {
            "between" -> "$value–$end"
            "at_least" -> "$value+"
            "at_most" -> "up to $value"
            else -> value
        }
        val comparison = if (op == "is_not") "is not" else "is"
        return when (field) {
            RuleField.Rating -> if (op == "is_unrated") "Unrated" else "Rating $amount ★"
            RuleField.Favorite -> if (op == "yes") "Favorite" else "Not a favorite"
            RuleField.Artist -> "Artist $comparison " + (names[value]?.trim()?.ifEmpty { value } ?: value)
            RuleField.Genre -> "Genre $comparison $value"
            RuleField.Year -> (if (albums) "Release year " else "Track year ") + amount
            RuleField.Plays -> "Play count $amount"
            RuleField.Last -> when (op) {
                "never" -> "Never played"
                else -> (if (op == "in_last") "Played" else "Not played") +
                    " in the last $value " + if (value == "1") "day" else "days"
            }
        }
    }

    internal fun wire(): JSONObject {
        require(valid)
        val row = JSONObject().put("field", field.key)
        if (field == RuleField.Favorite) return row.put("value", op == "yes")
        row.put("op", op)
        return when {
            noValue -> row
            op == "between" -> row.put("min", value.toInt()).put("max", end.toInt())
            field == RuleField.Last -> row.put("days", value.toInt())
            field == RuleField.Artist -> row.put("artist_id", value)
            field == RuleField.Genre -> row.put("value", value)
            else -> row.put("value", value.toInt())
        }
    }

    internal companion object {
        fun parse(row: JSONObject): AccountRule {
            val field = RuleField.entries.single { it.key == row.get("field") }
            val op = if (field == RuleField.Favorite) {
                if (row.get("value") as Boolean) "yes" else "no"
            } else row.get("op") as String
            fun number(key: String) = (row.get(key) as Int).toString()
            val rule = when {
                field == RuleField.Favorite || op == "never" || op == "is_unrated" -> AccountRule(field, op)
                op == "between" -> AccountRule(field, op, number("min"), number("max"))
                field == RuleField.Artist -> AccountRule(field, op, row.get("artist_id") as String)
                field == RuleField.Genre -> AccountRule(field, op, row.get("value") as String)
                else -> AccountRule(field, op, number(if (field == RuleField.Last) "days" else "value"))
            }
            require(rule.valid && rule.wire().length() == row.length())
            return rule
        }
    }
}

data class AccountRules(val rules: List<AccountRule> = listOf(RuleField.Rating.rule()), val any: Boolean = false,
                        val sort: TrackSort = TrackSort.Title, val descending: Boolean = false, val limit: Int? = null) {
    val valid get() = rules.size in 1..8 && rules.all { it.valid } && sort in sorts && (limit == null || limit in 1..10000)
    val usesClock get() = rules.any { it.field == RuleField.Last && (it.op == "in_last" || it.op == "not_in_last") }
    val matchLabel get() = if (any) "Match any" else "Match all"

    // An empty group is invalid on DN. Remove by position so repeated predicates stay independent.
    fun removing(index: Int): AccountRules? {
        if (index !in rules.indices) return this
        return if (rules.size == 1) null else copy(rules = rules.toMutableList().apply { removeAt(index) })
    }

    internal fun group(): JSONObject {
        require(valid)
        return JSONObject().put("match", if (any) "any" else "all")
            .put("rules", JSONArray().apply { rules.forEach { put(it.wire()) } })
    }
    internal val order get() = if (descending) "desc" else "asc"
    internal fun browseQuery(destination: Destination): String {
        require(limit == null && when (destination) {
            Destination.Artists -> rules.all { it.field in listOf(RuleField.Rating, RuleField.Favorite) }
            Destination.Albums -> rules.none { it.field == RuleField.Last || it.field == RuleField.Plays }
            Destination.Tracks -> true
            else -> false
        })
        return query()
    }
    internal fun snapshot() = JSONObject().put("rule_group", group()).put("sort", sort.key).put("order", order)
    internal fun query(): String = group().toString().also { require(it.toByteArray().size <= 4096) }

    companion object {
        val sorts = listOf(TrackSort.Title, TrackSort.Artist, TrackSort.Album, TrackSort.Added)
        internal fun parse(row: JSONObject): AccountRules {
            val group = row.getJSONObject("rule_group")
            require(group.length() == 2 && group.get("match") in listOf("any", "all"))
            require(row.get("order") in listOf("asc", "desc"))
            val rules = group.getJSONArray("rules")
            require(rules.length() in 1..8)
            return AccountRules(List(rules.length()) { AccountRule.parse(rules.getJSONObject(it)) },
                group.get("match") == "any", sorts.single { it.key == row.get("sort") }, row.get("order") == "desc",
                if (row.isNull("limit")) null else row.get("limit") as Int).also { require(it.valid) }
        }
    }
}

/** DN returns the whole genre index. Keep names intact for saving and fold only for matching. */
class RuleGenres internal constructor(rows: JSONArray, albums: Boolean) {
    private data class Entry(val pin: Pin, val key: String, val count: Int)
    private val entries = rows.objects().mapNotNull { row ->
        val name = (row.opt("name") as? String)?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val count = row.opt(if (albums) "album_count" else "track_count") as? Int
        if (count != null && count <= 0) return@mapNotNull null
        val unit = if (albums) "album" else "track"
        val detail = count?.let { "$it $unit" + if (it == 1) "" else "s" }.orEmpty()
        Entry(Pin(Kind.Genre, name, name, detail), DownloadSearch.fold(name), count ?: 0)
    }.let { if (albums) it.sortedWith(compareByDescending<Entry> { entry -> entry.count }.thenBy { entry -> entry.key }) else it }

    fun matching(query: String): List<Pin> {
        val term = DownloadSearch.fold(query.trim())
        return entries.filter { it.key.contains(term) }.map { it.pin }
    }
}

suspend fun DroppedNeedle.Session.ruleGenres(albums: Boolean) =
    RuleGenres(read("library/genres").getJSONArray("items"), albums)

// A copy must represent every predicate, including restrictions outside an ANY group.
fun SmartRules.accountRules(): AccountRules? {
    if (!valid || scope != null || groups.isNotEmpty() || filter.encoding != Encoding.Any) return null
    val result = mutableListOf<AccountRule>()
    if (filter.favorites) result += RuleField.Favorite.rule()
    if (filter.rating > 0) result += AccountRule(RuleField.Rating, if (filter.atMost) "at_most" else "at_least", filter.rating.toString())
    for (field in Condition.entries) {
        val value = extras[field]?.trim() ?: continue
        result += when (field) {
            Condition.NotFavorite -> RuleField.Favorite.rule("no")
            Condition.ExactRating -> AccountRule(RuleField.Rating, "is", value)
            Condition.Genre, Condition.NotGenre -> AccountRule(RuleField.Genre, if (field == Condition.Genre) "is" else "is_not", value)
            Condition.From -> AccountRule(RuleField.Year, "at_least", value)
            Condition.Through -> AccountRule(RuleField.Year, "at_most", value)
            Condition.Year -> AccountRule(RuleField.Year, "is", value)
            Condition.Plays -> AccountRule(RuleField.Plays, "is", value)
            Condition.Min -> AccountRule(RuleField.Plays, "at_least", value)
            Condition.Max -> AccountRule(RuleField.Plays, "at_most", value)
            Condition.Within -> AccountRule(RuleField.Last, "in_last", value)
            Condition.Older -> AccountRule(RuleField.Last, "not_in_last", value)
            else -> return null
        }
    }
    return AccountRules(result, any, if (filter.sort == TrackSort.Default) TrackSort.Title else filter.sort,
        filter.sort != TrackSort.Default && filter.descending, limit).takeIf { it.valid }
}
