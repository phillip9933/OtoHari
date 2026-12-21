package app.otohari.core

import org.json.JSONObject
import org.json.JSONTokener

/** Read just the projected Discover rows. Match the shipping 3.2 registry before deduplicating. */
data class EarlierDiscover(val layout: DiscoverLayout, val skipped: Int) {
    companion object {
        private val modernIDs = mapOf(
            "discover_queue" to "weekly_set",
            "top_picks" to "weekly_set",
            "listeners_like_you" to "weekly_set",
            "artists_you_might_like" to "weekly_set",
            "because_you_listen_to" to "taste",
            "popular_in_your_genres" to "popular_albums",
            "fresh_releases" to "new_from_your_artists",
            "new_from_followed" to "new_from_your_artists",
            "missing_essentials" to "gaps_in_your_artists",
            "rediscover" to "from_your_shelves",
            "unexplored_genres" to "genre_list",
            "globally_trending" to "trending_artists"
        )
        private val aliases = mapOf(
            "weekly_set" to "preview_week",
            "past_weeks" to "preview_past",
            "later" to "preview_later",
            "your-year" to "year",
            "popular_albums" to "popular_month",
            "trending_artists" to "trending_month",
            "your_top_albums" to "top_month",
            "rediscover" to "from_your_shelves"
        )
        private val retired = setOf("lastfm_recent_scrobbles", "lastfm_weekly_artist_chart", "lastfm_weekly_album_chart")

        internal fun migratedKey(key: String): String? =
            if (key in retired) null else modernIDs[key] ?: key

        fun read(raw: String, current: DiscoverLayout): EarlierDiscover? = runCatching {
            val (modern, inherited, rows) = earlierSections(raw)
            val seen = mutableSetOf<DiscoverBlock>()
            val blocks = mutableListOf<DiscoverBlock>()
            val names = current.titles.toMutableMap()
            var draft = current
            var skipped = 0
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.get("id") as String
                for (flag in listOf("hidden", "preview")) require(!row.has(flag) || row.get(flag) is Boolean)
                val original = id.removePrefix("discover-")
                val key = if (modern) migratedKey(original) else original
                val block = DiscoverBlock.entries.firstOrNull { it.key == (aliases[key] ?: key) }
                if (!id.startsWith("discover-") || key == null || block == null || !seen.add(block)) {
                    skipped++
                    continue
                }
                if (row.opt("hidden") == true || "discover-$key" in inherited) continue
                blocks += block
                names.remove(block)
                (row.opt("title") as? String)?.let { names[block] = it }
                draft = draft.style(block, SavedHome.display(row, "discover-$key"))
            }
            EarlierDiscover(draft.replacingVisible(blocks).named(names), skipped)
        }.getOrNull()
    }
}


// Both projections have the same limits. Neither imports or evaluates filter definitions.
private fun earlierSections(raw: String): Triple<Boolean, Set<String>, org.json.JSONArray> {
    require(raw.length <= SavedHome.LIMIT && raw.toByteArray().size <= SavedHome.LIMIT && '\u0000' !in raw)
    require(raw.count { it == '{' || it == '[' } <= 512)
    val parser = JSONTokener(raw)
    val root = parser.nextValue() as JSONObject
    require(parser.nextClean().code == 0)
    val modern = root.get("modern") as Boolean
    val hidden = root.getJSONArray("hidden")
    val rows = root.getJSONArray("sections")
    require(rows.length() in 1..192 && hidden.length() <= 192)
    val inherited = List(hidden.length()) { hidden.get(it) as String }.toSet()
    return Triple(modern, inherited, rows)
}

data class EarlierLibrary(val layout: LibraryLayout, val skipped: Int) {
    companion object {
        fun read(raw: String, current: LibraryLayout): EarlierLibrary? = runCatching {
            val (_, inherited, rows) = earlierSections(raw)
            val seen = mutableSetOf<LibraryBlock>()
            val blocks = mutableListOf<LibraryBlock>()
            var draft = current
            var skipped = 0
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val id = row.get("id") as String
                for (flag in listOf("hidden", "preview")) require(!row.has(flag) || row.get(flag) is Boolean)
                val block = LibraryBlock.entries.firstOrNull { id == "library-" + it.key }
                if (block == null || !seen.add(block)) {
                    skipped++
                    continue
                }
                if (row.opt("hidden") == true || id in inherited) continue
                blocks += block
                draft = draft.renamed(block, row.opt("title") as? String).style(block, SavedHome.display(row, id))
            }
            EarlierLibrary(draft.replacingVisible(blocks), skipped)
        }.getOrNull()
    }
}
