package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** Decode a whole earlier device playlist, or skip it. Dropping a single predicate can widen a list. */
internal object EarlierSmart {
    fun read(row: JSONObject): DeviceList {
        require(row.length() == 6)
        val key = row.get("id") as String
        require(key.startsWith("smart-"))
        val title = (row.get("name") as String).trim()
        require(title.length in 1..64 && title.none(Char::isISOControl))
        val sort = TrackSort.entries.single { it.key == row.get("sort") && it != TrackSort.Default && it != TrackSort.Plays }
        val order = row.get("order")
        require(order == "asc" || order == "desc")
        val rules = group(row.getJSONObject("rules"), 0)
        val ordered = rules.copy(filter = rules.filter.copy(sort = sort, descending = order == "desc"),
            limit = row.get("limit") as Int)
        return DeviceList(title, ordered, key.removePrefix("smart-").lowercase())
    }

    private fun group(row: JSONObject, depth: Int): SmartRules {
        require(depth <= 7 && row.length() == 2)
        val mode = row.get("match")
        require(mode == "all" || mode == "any")
        val children = row.getJSONArray("rules")
        // The caller applies the validated sort and limit to the root.
        if (depth == 0 && children.length() == 0) return SmartRules(any = mode == "any")
        require(children.length() in 1..255)
        var filter = TrackFilter()
        val extras = mutableMapOf<Condition, String>()
        val nested = mutableListOf<SmartRules>()
        repeat(children.length()) { index ->
            val child = children.getJSONObject(index)
            if (child.has("match")) {
                nested += group(child, depth + 1)
                return@repeat
            }
            val leaf = condition(child)
            val field = leaf.extras.keys.singleOrNull()
            // One field per editor slot. Keep repeated constraints as independent subgroups.
            when {
                field != null && field !in extras &&
                    !(field == Condition.Formats && Condition.Without in extras) &&
                    !(field == Condition.Without && Condition.Formats in extras) -> extras.putAll(leaf.extras)
                leaf.filter.favorites && !filter.favorites -> filter = filter.copy(favorites = true)
                leaf.filter.rating > 0 && filter.rating == 0 ->
                    filter = filter.copy(rating = leaf.filter.rating, atMost = leaf.filter.atMost)
                else -> nested += leaf
            }
        }
        return SmartRules(filter, mode == "any", extras, groups = nested).also { require(it.valid) }
    }

    private fun condition(row: JSONObject): SmartRules {
        require(row.length() == 3)
        val field = row.get("field") as String
        val op = row.get("op") as String
        val value = row.get("value")
        fun extra(key: Condition, text: String) = SmartRules(extras = mapOf(key to text))
        fun number(exact: Condition, min: Condition, max: Condition) = extra(when (op) {
            "is" -> exact
            "atLeast" -> min
            "atMost" -> max
            else -> error("Unsupported comparison")
        }, (value as Int).toString())
        return when (field) {
            "favorite" -> {
                require(op == "is")
                if (value as Boolean) SmartRules(TrackFilter(favorites = true)) else extra(Condition.NotFavorite, "true")
            }
            "rating" -> {
                require(value is Int && value in 1..5 && op in listOf("is", "atMost", "atLeast"))
                if (op == "is") extra(Condition.ExactRating, value.toString())
                else SmartRules(TrackFilter(rating = value, atMost = op == "atMost"))
            }
            "year" -> number(Condition.Year, Condition.From, Condition.Through)
            "plays" -> number(Condition.Plays, Condition.Min, Condition.Max)
            "lastPlayed" -> {
                require(op == "olderThan" || op == "within")
                extra(if (op == "within") Condition.Within else Condition.Older, (value as Int).toString())
            }
            "title", "artist", "album" -> {
                val key = when (field to op) {
                    "title" to "contains" -> Condition.NameContains
                    "title" to "is" -> Condition.NameIs
                    "title" to "isNot" -> Condition.NameNot
                    "artist" to "contains" -> Condition.ArtistContains
                    "artist" to "is" -> Condition.ArtistIs
                    "artist" to "isNot" -> Condition.ArtistNot
                    "album" to "contains" -> Condition.AlbumContains
                    "album" to "is" -> Condition.AlbumIs
                    "album" to "isNot" -> Condition.AlbumNot
                    else -> error("Unsupported comparison")
                }
                extra(key, (value as String).trim())
            }
            "query" -> {
                require(op == "contains" && value is String && value.trim().length <= 150)
                extra(Condition.Query, value.trim())
            }
            "genre" -> {
                require(op == "is" || op == "isNot")
                extra(if (op == "is") Condition.Genre else Condition.NotGenre, (value as String).trim())
            }
            "format" -> {
                require(op == "is" || op == "isNot")
                val names = if (value is JSONArray) List(value.length()) { value.get(it) as String } else listOf(value as String)
                require(names.all { ',' !in it && Condition.Formats.valid(it) })
                extra(if (op == "is") Condition.Formats else Condition.Without,
                    names.map { it.lowercase() }.distinct().joinToString(","))
            }
            else -> error("Unsupported condition")
        }
    }
}
