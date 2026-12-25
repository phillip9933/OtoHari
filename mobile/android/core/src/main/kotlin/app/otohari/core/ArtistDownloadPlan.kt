package app.otohari.core

import kotlin.random.Random

/** Download scope choices for an artist page. */
sealed interface ArtistDownloadMode {
    data object FullDiscography : ArtistDownloadMode

    data class TopTracks(val limit: Int = ArtistDownloadPlan.DEFAULT_TOP_TRACKS_LIMIT) : ArtistDownloadMode {
        init {
            require(limit >= 0) { "TopTracks limit must be non-negative" }
        }
    }

    data class ShuffledMix(val limit: Int = ArtistDownloadPlan.DEFAULT_SHUFFLED_MIX_LIMIT) : ArtistDownloadMode {
        init {
            require(limit >= 0) { "ShuffledMix limit must be non-negative" }
        }
    }
}

/** Optional ranking signals used by [ArtistDownloadMode.TopTracks]. */
data class ArtistTrackSignals(
    val favoritedIds: Set<String> = emptySet(),
    val ratings: Map<String, Int> = emptyMap(),
    val playCounts: Map<String, Long> = emptyMap(),
    val popularityOrder: List<String> = emptyList()
)

/** Pure selection planner for granular artist downloads. */
object ArtistDownloadPlan {
    const val DEFAULT_TOP_TRACKS_LIMIT = 20
    const val DEFAULT_SHUFFLED_MIX_LIMIT = 25

    fun select(
        tracks: List<Track>,
        mode: ArtistDownloadMode,
        seed: Long = 0L,
        signals: ArtistTrackSignals = ArtistTrackSignals()
    ): List<Track> {
        val unique = tracks.distinctBy { it.id }
        if (unique.isEmpty()) return emptyList()

        return when (mode) {
            ArtistDownloadMode.FullDiscography -> unique
            is ArtistDownloadMode.TopTracks -> {
                if (mode.limit <= 0) return emptyList()
                val popularityRank = HashMap<String, Int>(signals.popularityOrder.size)
                signals.popularityOrder.forEachIndexed { index, id ->
                    popularityRank.putIfAbsent(id, index)
                }
                unique
                    .withIndex()
                    .sortedWith(
                        compareByDescending<IndexedValue<Track>> {
                            if (it.value.id in signals.favoritedIds) 1 else 0
                        }
                            .thenByDescending { (signals.ratings[it.value.id] ?: 0).coerceAtLeast(0) }
                            .thenByDescending { (signals.playCounts[it.value.id] ?: 0L).coerceAtLeast(0L) }
                            .thenBy { popularityRank[it.value.id] ?: Int.MAX_VALUE }
                            .thenBy { it.index }
                    )
                    .take(mode.limit)
                    .map { it.value }
            }
            is ArtistDownloadMode.ShuffledMix -> {
                if (mode.limit <= 0) return emptyList()
                unique.shuffled(Random(seed)).take(mode.limit)
            }
        }
    }
}
