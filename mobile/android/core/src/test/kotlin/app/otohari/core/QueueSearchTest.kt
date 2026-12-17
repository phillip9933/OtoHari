package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueueSearchTest {
    private val track = Track("a", "1985", "Guest", "Echo", "b", albumArtistName = "Band")
    private val other = Track("b", "#Love", "Guest", "Encore", "c")
    private val songs = listOf(track, other, track)

    @Test fun resultsSurviveAppendingButNotHistoryTrimmingWithRepeatedTracks() = runBlocking {
        val initial = songs.take(2)
        assertTrue(searchQueue(initial, "#103", 100).isEmpty())
        for (q in listOf("1985", "#103")) {
            val hit = searchQueue(songs, q, 100).last()
            assertEquals(2, hit.position)
            assertTrue(hit.matches(songs + other, 100))
            assertFalse(hit.matches(songs, 101))
        }
        assertTrue(searchQueue(songs, "#1", -1).isEmpty())
    }

    @Test fun matchWordsAcrossCreditsAndPreserveOccurrences() = runBlocking {
        val hits = searchQueue(songs, "  band  GUEST\tECh ")
        assertEquals(listOf(0, 2), hits.map { it.position })
        assertTrue(hits.last().matches(songs))
        assertFalse(hits.last().matches(songs.take(2)))
        assertFalse(hits.first().matches(songs.drop(1)))
        assertTrue(searchQueue(songs, "  ").isEmpty())
        assertEquals(1, searchQueue(songs, "#love").single().position)
    }

    @Test fun exactPositionIsOneBasedAndDistinctFromSongTitle() = runBlocking {
        assertEquals(2, searchQueue(songs, "#3").single().position)
        assertEquals(2, searchQueue(songs, "1985").size)
        for (q in listOf("#0", "#4", "#999999999999999999999")) assertTrue(searchQueue(songs, q).isEmpty())
    }
}
