package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Read saved Home and optional Library filter placements of dn.mobile.boards.v2 or the old dn.mobile.layout.v1 Home list.
 * Never persist the source document, import arbitrary filter definitions or link to another account. */
data class SavedHome(val setup: HomeSetup, val skipped: Int, val customTitles: Int, val filterCount: Int,
                     val withLibrary: HomeSetup?, val libraryNames: List<String>, val librarySkipped: Int) {
    companion object {
        const val LIMIT = 65536
        private val covers = Regex("albums|recently-added|weekly_set|past_weeks|from_your_shelves|gaps_in_your_artists|new_from_your_artists|top_picks|discover_queue|releases|rediscover|anniversaries|essentials|because_you_listen_to")
        private val library = mapOf(
            "library-albums" to HomeShelf.LibraryAlbums, "library-artists" to HomeShelf.LibraryArtists,
            "library-tracks" to HomeShelf.Tracks, "library-playlists" to HomeShelf.Playlists,
            "library-genres" to HomeShelf.LibraryGenres, "library-recently-added" to HomeShelf.Added,
            "library-recently-played" to HomeShelf.Listens
        )
        private val discover = (ShelfCategory.Recommendations.shelves + listOf(
            HomeShelf.Week, HomeShelf.Past, HomeShelf.Later, HomeShelf.Taste, HomeShelf.Told, HomeShelf.Mixes,
            HomeShelf.Stations, HomeShelf.Genres, HomeShelf.Anniversaries, HomeShelf.Following,
            HomeShelf.FollowedReleases, HomeShelf.Concerts, HomeShelf.ForPlaylist, HomeShelf.ByEar,
            HomeShelf.NewReleases
        )).associateBy { "discover-" + it.key } + mapOf(
            "discover-popular_albums" to HomeShelf.PopularMonth, "discover-trending_artists" to HomeShelf.TrendingMonth,
            "discover-your_top_albums" to HomeShelf.TopMonth
        )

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
        private val retired = setOf("lastfm_recent_scrobbles", "lastfm_weekly_artist_chart", "lastfm_weekly_album_chart")
        private fun migratedKey(key: String): String? = if (key in retired) null else modernIDs[key] ?: key

        private fun shelves(id: String): List<HomeShelf> = when (id) {
            "discover-from_your_shelves", "discover-rediscover" -> listOf(HomeShelf.Rediscover, HomeShelf.NeverPlayed)
            else -> listOfNotNull(library[id] ?: discover[id])
        }

        internal fun display(row: JSONObject, id: String): ShelfDisplay {
            val item = row.optJSONObject("display")
            val art = covers.containsMatchIn(id)
            fun size(key: String, fallback: Int) = (item?.opt(key) as? Int)?.takeIf { it in 1..6 } ?: fallback
            val grid = when (item?.opt("layout")) { "grid" -> true; "list" -> false; else -> art }
            val density = when (item?.opt("density")) {
                "compact" -> ShelfDisplay.Density.Compact
                "spacious" -> ShelfDisplay.Density.Spacious
                else -> ShelfDisplay.Density.Normal
            }
            return ShelfDisplay(grid, size("columns", 2), size("listColumns", 1), size("rows", if (art) 2 else 3),
                density, row.opt("preview") != false)
        }

        fun read(raw: String, current: HomeSetup,
                 blocks: List<LibraryBlock> = LibraryBlock.defaults): SavedHome? = runCatching {
            require(raw.length <= LIMIT && raw.toByteArray().size <= LIMIT && '\u0000' !in raw)
            require(raw.count { it == '{' || it == '[' } <= 512)
            val parser = JSONTokener(raw)
            val value = parser.nextValue()
            require(parser.nextClean().code == 0)
            val modern = (value as? JSONObject)?.opt("modern") == true
            val hidden = mutableSetOf<String>()
            var definitions: JSONArray? = null
            var libraryRows: JSONArray? = null
            val libraryHidden = mutableSetOf<String>()
            val rows = when (value) {
                is JSONArray -> value
                is JSONObject -> {
                    definitions = value.getJSONArray("filters")
                    if (value.has("initialHidden")) {
                        val initial = value.getJSONObject("initialHidden")
                        if (initial.has("library")) {
                            val ids = initial.getJSONArray("library")
                            for (i in 0 until ids.length()) libraryHidden += ids.get(i) as String
                        }
                        if (initial.has("home")) {
                            val ids = initial.getJSONArray("home")
                            for (i in 0 until ids.length()) hidden += ids.get(i) as String
                        }
                    }
                    val layouts = value.getJSONObject("layouts")
                    if (layouts.has("library")) libraryRows = layouts.getJSONArray("library")
                    if (layouts.has("home")) layouts.getJSONArray("home") else JSONArray()
                }
                else -> return null
            }
            require(rows.length() <= 192 && (libraryRows?.length() ?: 0) <= 192)
            val filters = SavedHomeFilters(definitions, current.filters)
            val order = linkedSetOf<HomeShelf>()
            val styles = current.displays.toMutableMap()
            var skipped = 0
            val names = current.titles.toMutableMap()
            var titles = 0
            val seen = hashSetOf<String>()
            for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i)
                val original = row.get("id") as String
                val id = if (modern && original.startsWith("discover-")) {
                    val key = migratedKey(original.removePrefix("discover-"))
                    if (key == null) { skipped++; continue }
                    "discover-$key"
                } else original
                require(!row.has("hidden") || row.get("hidden") is Boolean)
                require(!row.has("preview") || row.get("preview") is Boolean)
                if (!seen.add(id) || id in hidden || row.opt("hidden") == true) continue
                if (id.startsWith("library-filter-")) {
                    val supported = filters.place(id, order.size, i) { kind ->
                        display(row, if (kind == SectionKind.Albums) "library-albums" else id)
                    }
                    if (!supported) skipped++
                    continue
                }
                val targets = shelves(id).filter { order.add(it) }
                if (targets.isEmpty()) { skipped++; continue }
                // An empty heading explicitly restores the default on the imported shelf.
                if ((row.opt("title") as? String)?.isBlank() == true) names.remove(targets.first())
                HomeLayout.cleanTitle(row.opt("title") as? String)?.let { name ->
                    names[targets.first()] = name
                    titles++
                }
                for (shelf in targets) if (shelf.shortcut == null) styles[shelf.key] = display(row, id)
            }
            val count = filters.names.size
            // 1.8 saved an explicit empty Home when the listener removed every shelf.
            // A missing Home or an unsupported list must never clear the current board.
            val pinsOnly = rows.length() == 0 && value is JSONObject && value.getJSONObject("layouts").has("home")
            val hasHome = pinsOnly || order.isNotEmpty() || count > 0
            val setup = if (!hasHome) current else HomeSetup(
                HomeArrangement(HomeLayout.restore(recent = false, shelves = order.toList())), styles, filters.result, names)

            // Anchor to the preceding visible built-in, even if this device reordered Library.
            var position = 0
            var omitted = 0
            seen.clear()
            if (libraryRows != null) for (i in 0 until libraryRows.length()) {
                val row = libraryRows.optJSONObject(i) ?: continue
                val id = row.opt("id") as? String ?: continue
                if (id in libraryHidden || row.opt("hidden")?.let { it != false } == true || !seen.add(id)) continue
                if (id.startsWith("library-filter-")) {
                    val valid = !row.has("preview") || row.get("preview") is Boolean
                    val placed = valid && filters.place(id, position, i, library = true) { kind ->
                        display(row, if (kind == SectionKind.Albums) "library-albums" else id)
                    }
                    if (!placed) omitted++
                } else {
                    val index = blocks.indexOfFirst { id == "library-" + it.key }
                    if (index >= 0) position = index + 1
                }
            }
            val extra = filters.names.drop(count)
            require(hasHome || extra.isNotEmpty())
            val combined = if (extra.isEmpty()) null else setup.copy(filters = filters.result)
            SavedHome(setup, skipped, titles, count, combined, extra, omitted)
        }.getOrNull()
    }
}
