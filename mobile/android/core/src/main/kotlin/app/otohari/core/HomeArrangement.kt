package app.otohari.core

/** Portable section order only. Never include credentials, pins, mix definitions or library IDs. */
@ConsistentCopyVisibility
data class HomeArrangement private constructor(val shelves: List<HomeShelf>, val recent: Boolean) {
    constructor(layout: HomeLayout) : this(layout.shelves, layout.recent)

    fun applyTo(layout: HomeLayout) = HomeLayout.restore(layout.pins, recent, shelves, layout.mixes, layout.smart, layout.titles)

    val code: String get() {
        val indices = shelves.map { slots.indexOf(it) }
        val digits = buildList {
            add(version(indices) + if (recent) 1 else 0)
            for (index in indices) {
                if (index >= ESCAPE) {
                    add(ESCAPE)
                    add(index - ESCAPE)
                } else add(index)
            }
        }
        return (digits + checkDigit(digits)).map { alphabet[it] }.joinToString("").chunked(4).joinToString("-")
    }

    val summary get() = (shelves.map { it.title } + if (recent) listOf("Recently added tracks") else emptyList())
        .joinToString(" · ").ifEmpty { "Pins only" }

    companion object {
        // Bit 0 includes recent tracks. Versions 4/5 escape extended slots with digit 30. Versions 6/7 add shortcuts and 8/9 Discover preferences.
        const val INPUT_LIMIT = 120
        private const val ESCAPE = 30
        private fun version(indices: List<Int>) = when {
            indices.any { it >= 52 } -> 8
            indices.any { it >= 48 } -> 6
            indices.any { it >= ESCAPE } -> 4
            indices.any { it >= 23 } -> 2
            else -> 0
        }
        // Wire order shared with Apple. Append only, never use enum ordinals.
        internal const val alphabet = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
        internal val slots = listOf(HomeShelf.Mixes, HomeShelf.Stations, HomeShelf.Playlists,
            HomeShelf.Smart, HomeShelf.SavedMixes, HomeShelf.Top, HomeShelf.Popular,
            HomeShelf.Trending, HomeShelf.Artists, HomeShelf.Genres, HomeShelf.Favorites,
            HomeShelf.Rated, HomeShelf.Shuffle, HomeShelf.Played, HomeShelf.Added,
            HomeShelf.LibraryArtists, HomeShelf.LibraryAlbums, HomeShelf.Latest, HomeShelf.Anniversaries,
            HomeShelf.NewReleases, HomeShelf.Rediscover, HomeShelf.NeverPlayed, HomeShelf.Highlights,
            HomeShelf.Week, HomeShelf.Further, HomeShelf.Later, HomeShelf.Past,
            HomeShelf.Following, HomeShelf.FollowedReleases, HomeShelf.Concerts,
            HomeShelf.Tracks, HomeShelf.Listens, HomeShelf.PopularMonth, HomeShelf.TrendingMonth, HomeShelf.TopMonth,
            HomeShelf.Exploration, HomeShelf.Gaps, HomeShelf.TopPicks, HomeShelf.Lounge,
            HomeShelf.Because, HomeShelf.MoreArtists, HomeShelf.GenrePicks, HomeShelf.Essentials,
            HomeShelf.Unexplored, HomeShelf.Worldwide, HomeShelf.Scrobbles, HomeShelf.WeeklyArtists,
            HomeShelf.WeeklyAlbums, HomeShelf.ByEar, HomeShelf.Taste, HomeShelf.ForPlaylist, HomeShelf.Requests,
            HomeShelf.Told, HomeShelf.Groups, HomeShelf.Loved, HomeShelf.NextPick, HomeShelf.Kept,
            HomeShelf.Fresh, HomeShelf.NewFollowed, HomeShelf.Deck, HomeShelf.LibraryGenres)

        val presets = listOf(
            "Quick play" to HomeArrangement(listOf(HomeShelf.Played, HomeShelf.Playlists, HomeShelf.Favorites, HomeShelf.Shuffle), true),
            "Discovery" to HomeArrangement(listOf(HomeShelf.Mixes, HomeShelf.NewReleases, HomeShelf.Stations,
                HomeShelf.Rediscover, HomeShelf.NeverPlayed), false),
            "My library" to HomeArrangement(listOf(HomeShelf.Added, HomeShelf.Smart, HomeShelf.SavedMixes,
                HomeShelf.Rated, HomeShelf.Artists, HomeShelf.Genres), true)
        )

        // Cycle weights 2...30 so no slot ever has zero weight or the checksum's weight (1).
        internal fun checkDigit(values: List<Int>) = (31 - values.withIndex().sumOf {
            (it.index % 29 + 2) * it.value
        } % 31) % 31

        fun decode(raw: String): HomeArrangement? {
            if (raw.length > INPUT_LIMIT || raw.any { it.code > 127 }) return null
            val values = raw.uppercase().filterNot { it == ' ' || it == '-' }.map { alphabet.indexOf(it) }
            if (raw.length - values.size > 32 || values.size < 2 || values.first() !in 0..9 || values.any { it < 0 } ||
                values.last() != checkDigit(values.dropLast(1))) return null
            val indices = mutableListOf<Int>()
            val payload = values.drop(1).dropLast(1).iterator()
            while (payload.hasNext()) {
                val digit = payload.next()
                if (digit == ESCAPE && !payload.hasNext()) return null
                indices.add(if (digit == ESCAPE) ESCAPE + payload.next() else digit)
            }
            if (version(indices) != (values.first() and 14)) return null
            val rows = indices.map { slots.getOrNull(it) ?: return null }
            return if (rows.distinct() == rows) HomeArrangement(rows, values.first() % 2 == 1) else null
        }
    }
}
