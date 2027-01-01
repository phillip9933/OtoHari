package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** DN CuratedSoundTag in its stable album tag mask order. Only DN can evaluate these track rules. */
enum class SoundTag(val key: String) {
    Mellow("mellow"), Chill("chill"), Ambient("ambient"), Sad("sad"), Happy("happy"),
    Party("party"), Dance("dance"), Experimental("experimental"), Acoustic("acoustic"),
    Instrumental("instrumental"), Guitar("guitar"), Electronic("electronic"),
    FemaleVocals("female_vocals"), MaleVocals("male_vocals");

    val label get() = key.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

/** DN rules are ordered and allow repeated fields. Never flatten them into the device rule map. */
enum class RuleField(val key: String, val label: String, vararg val operators: String) {
    Rating("rating", "Rating", "at_least", "at_most", "is", "is_unrated"),
    Favorite("favorite", "Favorite", "yes", "no"),
    Artist("artist", "Artist", "is", "is_not"),
    Genre("genre", "Genre", "is", "is_not"),
    SoundTag("sound_tag", "Sound tag", "is", "is_not"),
    DynamicRange("dynamic_range", "Dynamic range", "at_least", "at_most", "is", "between"),
    LoudnessRange("loudness_range", "Loudness range", "at_least", "at_most", "is", "between"),
    TruePeak("true_peak", "True peak", "at_most", "at_least", "is", "between"),
    PeakRatio("plr", "Peak-to-loudness ratio", "at_least", "at_most", "is", "between"),
    AudioHealth("audio_health", "Audio health", "verified_lossless", "clean", "suspect_transcode", "corrupt_md5", "padded_bit_depth"),
    Year("year", "Year", "is", "at_least", "at_most", "between"),
    Plays("play_count", "Play count", "is", "at_least", "at_most", "between"),
    AlbumArtist("album_artist", "Album artist", "is", "is_not"),
    Added("date_added", "Date added", "in_last", "not_in_last"),
    Duration("duration", "Duration", "at_least", "at_most", "between"),
    Lossless("lossless", "Lossless", "yes", "no"),
    Last("last_played", "Last played", "in_last", "not_in_last", "never");

    val mastering get() = this == DynamicRange || this == LoudnessRange || this == TruePeak || this == PeakRatio || this == AudioHealth
    val boolean get() = this == Favorite || this == Lossless
    val artistID get() = this == Artist || this == AlbumArtist
    val days get() = this == Last || this == Added
    val extended get() = this in listOf(Added, Duration, AlbumArtist, Lossless)
    val albumField get() = this in listOf(Rating, Favorite, Artist, Genre, Year)

    // A null destination is the DN smart playlist editor. Album and artist filters have narrower schemas.
    fun available(destination: Destination?, extendedRules: Boolean, soundTags: Boolean, measurements: Boolean = false): Boolean {
        if (mastering && !measurements) return false
        if (extended && !extendedRules || this == SoundTag && !soundTags) return false
        return when (destination) {
            null, Destination.Tracks -> true
            Destination.Favorites -> this != Favorite
            Destination.Albums -> albumField
            Destination.Artists -> this == Rating || this == Favorite
            else -> false
        }
    }

    fun rule(op: String = operators.first()) = AccountRule(this, op, when (this) {
        Rating -> if (op == "is_unrated") "" else "4"
        SoundTag -> app.otohari.core.SoundTag.Mellow.key
        DynamicRange, PeakRatio -> "10"
        LoudnessRange -> "6"
        TruePeak -> "-1"
        Duration -> "180"
        Last, Added -> if (op == "never") "" else "30"
        Plays -> if (op == "at_least") "1" else "0"
        else -> ""
    })
}

data class AccountRule(val field: RuleField, val op: String, val value: String = "", val end: String = "") {
    val noValue get() = this.field.boolean || this.field == RuleField.AudioHealth || op == "is_unrated" || op == "never"
    val valid: Boolean get() {
        if (op !in this.field.operators || (op != "between" && end.isNotEmpty())) return false
        if (noValue) return value.isEmpty()
        val range = when (this.field) {
            RuleField.Artist, RuleField.AlbumArtist, RuleField.Genre -> return value.isNotBlank() && value == value.trim() &&
                value.none(Char::isISOControl) && value.toByteArray().size <= 120
            RuleField.SoundTag -> return SoundTag.entries.any { it.key == value }
            RuleField.AudioHealth -> return false
            RuleField.DynamicRange, RuleField.PeakRatio -> 0..60
            RuleField.LoudnessRange -> 0..100
            RuleField.TruePeak -> -60..12
            RuleField.Rating -> 1..5
            RuleField.Year -> 1800..2100
            RuleField.Plays -> (if (op == "at_least") 1 else 0)..1_000_000
            RuleField.Last, RuleField.Added -> 1..36500
            RuleField.Duration -> (if (op == "at_least") 1 else 0)..86400
            RuleField.Favorite, RuleField.Lossless -> return false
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
            RuleField.Lossless -> if (op == "yes") "Lossless" else "Lossy"
            RuleField.Duration -> "Duration $amount seconds"
            RuleField.Added -> (if (op == "in_last") "Added" else "Not added") +
                " in the last $value " + if (value == "1") "day" else "days"
            RuleField.Artist, RuleField.AlbumArtist -> field.label + " $comparison " + (names[value]?.trim()?.ifEmpty { value } ?: value)
            RuleField.Genre -> "Genre $comparison $value"
            RuleField.SoundTag -> "Sound tag $comparison " + (SoundTag.entries.find { it.key == value }?.label ?: value)
            RuleField.Year -> (if (albums) "Release year " else "Track year ") + amount
            RuleField.AudioHealth -> field.label + " · " + op.replace('_', ' ')
            RuleField.DynamicRange -> "Dynamic range $amount"
            RuleField.LoudnessRange -> "Loudness range $amount LU"
            RuleField.TruePeak -> "True peak $amount dBTP"
            RuleField.PeakRatio -> "Peak-to-loudness ratio $amount dB"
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
        if (field == RuleField.AudioHealth) return row.put("value", op)
        if (field.boolean) return row.put("value", op == "yes")
        row.put("op", op)
        return when {
            noValue -> row
            op == "between" -> row.put("min", value.toInt()).put("max", end.toInt())
            field.days -> row.put("days", value.toInt())
            field.artistID -> row.put("artist_id", value)
            field == RuleField.Genre || field == RuleField.SoundTag -> row.put("value", value)
            else -> row.put("value", value.toInt())
        }
    }

    internal companion object {
        fun parse(row: JSONObject): AccountRule {
            val field = RuleField.entries.single { it.key == row.get("field") }
            val op = if (field == RuleField.AudioHealth) row.get("value") as String else if (field.boolean) {
                if (row.get("value") as Boolean) "yes" else "no"
            } else row.get("op") as String
            fun number(key: String) = (row.get(key) as Int).toString()
            val rule = when {
                field == RuleField.AudioHealth -> AccountRule(field, op)
                field.boolean || op == "never" || op == "is_unrated" -> AccountRule(field, op)
                op == "between" -> AccountRule(field, op, number("min"), number("max"))
                field.artistID -> AccountRule(field, op, row.get("artist_id") as String)
                field == RuleField.Genre || field == RuleField.SoundTag -> AccountRule(field, op, row.get("value") as String)
                else -> AccountRule(field, op, number(if (field.days) "days" else "value"))
            }
            require(rule.valid && rule.wire().length() == row.length())
            return rule
        }
    }
}

/** Extra playlist orders. Library previews can shuffle, but personal orders require a saved playlist. */
enum class PlaylistOrder(val key: String, val label: String) {
    Random("random", "Random"), Plays("play_count", "My play count"), Rating("rating", "Rating"), Last("last_played", "Last played"),
    DynamicRange("dynamic_range", "Dynamic range")
}

data class RuleGroup(val rules: List<AccountRule>, val any: Boolean) {
    internal fun wire() = JSONObject().put("match", if (any) "any" else "all")
        .put("rules", JSONArray().apply { rules.forEach { put(it.wire()) } })
    fun label(names: Map<String, String>) = (if (any) "Any of: " else "All of: ") +
        rules.joinToString(", ") { it.label(names) }
}

data class AccountRules(val rules: List<AccountRule> = listOf(RuleField.Rating.rule()), val any: Boolean = false,
                        val sort: TrackSort = TrackSort.Title, val descending: Boolean = false, val limit: Int? = null,
                        val groups: List<RuleGroup> = emptyList(), val playlistOrder: PlaylistOrder? = null) {
    val allRules get() = rules + groups.flatMap { it.rules }
    val usesMeasurements get() = playlistOrder == PlaylistOrder.DynamicRange || allRules.any { it.field.mastering }
    val usesSoundTags get() = allRules.any { it.field == RuleField.SoundTag }
    val count get() = rules.size + groups.sumOf { it.rules.size }
    val valid get() = count in 1..16 && groups.all { it.rules.isNotEmpty() } && allRules.all { it.valid } &&
        sort in sorts && (limit == null || limit in 1..10000)
    val extended get() = count > 8 || groups.isNotEmpty() || playlistOrder != null || rules.any { it.field.extended }
    val usesClock get() = allRules.any { it.field.days && it.op != "never" }
    internal val sortKey get() = playlistOrder?.key ?: sort.key
    val matchLabel get() = if (any) "Match any" else "Match all"

    // An empty group is invalid on DN. Remove by position so repeated predicates stay independent.
    fun removing(index: Int): AccountRules? {
        if (index !in rules.indices) return this
        return if (count == 1) null else copy(rules = rules.toMutableList().apply { removeAt(index) })
    }

    fun removingGroup(index: Int): AccountRules? =
        copy(groups = groups.filterIndexed { i, _ -> i != index }).takeIf { it.count > 0 }

    internal fun group(): JSONObject {
        require(valid)
        return RuleGroup(rules, any).wire().apply {
            if (groups.isNotEmpty()) put("groups", JSONArray().apply { groups.forEach { put(it.wire()) } })
        }
    }
    internal val order get() = if (descending) "desc" else "asc"
    internal fun browseQuery(destination: Destination): String {
        require(limit == null && playlistOrder == null && when (destination) {
            Destination.Artists -> groups.isEmpty() && count <= 8 && rules.all { it.field in listOf(RuleField.Rating, RuleField.Favorite) }
            Destination.Albums -> groups.isEmpty() && count <= 8 && rules.all { it.field.albumField }
            Destination.Tracks -> true
            else -> false
        })
        return query()
    }
    internal fun snapshot() = JSONObject().put("rule_group", group()).put("sort", sortKey).put("order", order)
    internal fun query(): String = group().toString().also { require(it.toByteArray().size <= 4096) }

    companion object {
        val sorts = listOf(TrackSort.Title, TrackSort.Artist, TrackSort.Album, TrackSort.Added)
        internal fun parse(row: JSONObject): AccountRules {
            val group = row.getJSONObject("rule_group")
            fun leaves(node: JSONObject, root: Boolean): RuleGroup {
                require(node.length() == (if (root && node.has("groups")) 3 else 2))
                require(node.get("match") in listOf("any", "all"))
                val rows = node.getJSONArray("rules")
                require(rows.length() <= 16)
                return RuleGroup(List(rows.length()) { AccountRule.parse(rows.getJSONObject(it)) }, node.get("match") == "any")
            }
            val root = leaves(group, true)
            val nested = if (group.has("groups")) group.getJSONArray("groups") else JSONArray()
            require(nested.length() <= 16)
            val groups = List(nested.length()) { leaves(nested.getJSONObject(it), false) }
            require(row.get("order") in listOf("asc", "desc"))
            val key = row.get("sort")
            val extra = PlaylistOrder.entries.singleOrNull { it.key == key }
            val sort = if (extra == null) sorts.single { it.key == key } else TrackSort.Title
            return AccountRules(root.rules, root.any, sort, row.get("order") == "desc",
                if (row.isNull("limit")) null else row.get("limit") as Int, groups, extra).also { require(it.valid) }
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

// Favorites applies outside a Match any group. DN supports a root and one level of groups.
internal fun AccountRules.withFavorites(): AccountRules? {
    val favorite = RuleField.Favorite.rule()
    if (any && rules.size + groups.size > 1) {
        if (groups.isNotEmpty()) return null
        return copy(any = false, rules = listOf(favorite), groups = listOf(RuleGroup(rules, true))).takeIf { it.valid }
    }
    if (favorite in rules) return this
    return copy(any = false, rules = rules + favorite).takeIf { it.valid }
}

// Only offer an account copy if every condition and the ordering can be represented.
fun SmartRules.accountRules(extended: Boolean = false): AccountRules? {
    if (!valid || !scope?.query.isNullOrEmpty() || filter.oldestFavorites) return null
    val children = groups.map { child ->
        if (child.groups.isNotEmpty()) return null
        RuleGroup(child.accountFields() ?: return null, child.any)
    }
    val root = AccountRules(accountFields() ?: return null, any,
        if (filter.sort == TrackSort.Default) TrackSort.Title else filter.sort,
        filter.sort != TrackSort.Default && filter.descending, limit, children)
    val result = if (scope?.favorites == true) root.withFavorites() ?: return null else root
    return result.takeIf { it.valid && (extended || !it.extended) }
}

private fun SmartRules.accountFields(): List<AccountRule>? {
    val result = mutableListOf<AccountRule>()
    if (filter.favorites) result += RuleField.Favorite.rule()
    if (filter.rating > 0) result += AccountRule(RuleField.Rating, if (filter.atMost) "at_most" else "at_least", filter.rating.toString())
    if (filter.encoding != Encoding.Any) result += RuleField.Lossless.rule(if (filter.encoding == Encoding.Lossless) "yes" else "no")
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
    return result
}
