package app.otohari.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistDownloadPlanTest {
    private fun track(id: String, title: String = "Track $id", albumId: String = "alb1"): Track =
        Track(
            id = id,
            title = title,
            artist = "Artist",
            album = "Album",
            albumId = albumId
        )

    @Test
    fun fullDiscographyDeduplicatesByIdAndPreservesOrder() {
        val tracks = listOf(
            track("t1", "First"),
            track("t2", "Second"),
            track("t1", "Duplicate First"),
            track("t3", "Third")
        )
        val selected = ArtistDownloadPlan.select(tracks, ArtistDownloadMode.FullDiscography)
        assertEquals(listOf("t1", "t2", "t3"), selected.map { it.id })
        assertEquals("First", selected.first().title)
    }

    @Test
    fun emptyTracksReturnEmptyForAllModes() {
        assertTrue(ArtistDownloadPlan.select(emptyList(), ArtistDownloadMode.FullDiscography).isEmpty())
        assertTrue(ArtistDownloadPlan.select(emptyList(), ArtistDownloadMode.TopTracks()).isEmpty())
        assertTrue(ArtistDownloadPlan.select(emptyList(), ArtistDownloadMode.ShuffledMix()).isEmpty())
    }

    @Test
    fun topTracksDefaultsToTwentyAndBoundsCleanly() {
        val tracks = (1..35).map { track("t$it") }
        val selected = ArtistDownloadPlan.select(tracks, ArtistDownloadMode.TopTracks())
        assertEquals(20, selected.size)

        val shortList = (1..7).map { track("s$it") }
        val bounded = ArtistDownloadPlan.select(shortList, ArtistDownloadMode.TopTracks(20))
        assertEquals(7, bounded.size)

        assertTrue(ArtistDownloadPlan.select(tracks, ArtistDownloadMode.TopTracks(0)).isEmpty())
    }

    @Test
    fun topTracksPrioritizesFavoritesRatingsPlaysAndPopularityDeterministically() {
        val tracks = listOf(
            track("plain-first"),
            track("popular"),
            track("most-played"),
            track("high-rated"),
            track("favorite-low-rating"),
            track("favorite-high-rating"),
            track("high-rated") // duplicate should be ignored
        )
        val signals = ArtistTrackSignals(
            favoritedIds = setOf("favorite-low-rating", "favorite-high-rating"),
            ratings = mapOf(
                "favorite-low-rating" to 2,
                "favorite-high-rating" to 5,
                "high-rated" to 4,
                "most-played" to 3
            ),
            playCounts = mapOf(
                "most-played" to 120L,
                "popular" to 10L
            ),
            popularityOrder = listOf("popular", "plain-first")
        )

        val firstRun = ArtistDownloadPlan.select(tracks, ArtistDownloadMode.TopTracks(10), signals = signals)
        val secondRun = ArtistDownloadPlan.select(tracks, ArtistDownloadMode.TopTracks(10), signals = signals)

        assertEquals(firstRun, secondRun)
        assertEquals(
            listOf(
                "favorite-high-rating",
                "favorite-low-rating",
                "high-rated",
                "most-played",
                "popular",
                "plain-first"
            ),
            firstRun.map { it.id }
        )
    }

    @Test
    fun shuffledMixDefaultsToTwentyFiveIsDeterministicWhenSeededAndDeduplicates() {
        val tracks = (1..40).map { track("t$it") } + listOf(track("t1"), track("t2"))

        val mixA1 = ArtistDownloadPlan.select(tracks, ArtistDownloadMode.ShuffledMix(), seed = 12345L)
        val mixA2 = ArtistDownloadPlan.select(tracks, ArtistDownloadMode.ShuffledMix(), seed = 12345L)
        val mixB = ArtistDownloadPlan.select(tracks, ArtistDownloadMode.ShuffledMix(), seed = 99999L)

        assertEquals(25, mixA1.size)
        assertEquals(25, mixA1.distinctBy { it.id }.size)
        assertEquals(mixA1.map { it.id }, mixA2.map { it.id })
        assertNotEquals(mixA1.map { it.id }, mixB.map { it.id })

        val shortList = (1..9).map { track("s$it") }
        val bounded = ArtistDownloadPlan.select(shortList, ArtistDownloadMode.ShuffledMix(25), seed = 7L)
        assertEquals(9, bounded.size)
        assertEquals(shortList.map { it.id }.toSet(), bounded.map { it.id }.toSet())

        assertTrue(ArtistDownloadPlan.select(tracks, ArtistDownloadMode.ShuffledMix(0), seed = 1L).isEmpty())
    }
}
