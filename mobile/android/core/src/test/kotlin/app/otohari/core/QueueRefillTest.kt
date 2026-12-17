package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueueRefillTest {
    private val first = Continuation("a", true, true, null, "Rock")
    private val song = Track("1", "One", "Band", "", "")

    @Test fun retryPreservesSourceAndChecksEditsInFlight() = runBlocking {
        var queue = emptyList<Track>()
        try {
            first.upcomingPage({ queue }) { throw java.io.IOException() }
            fail("Failed page was treated as the end of the queue")
        } catch (_: java.io.IOException) {}
        val other = song.copy(id = "2")
        val calls = mutableListOf<Continuation>()
        val page = first.upcomingPage({ queue }) { request ->
            calls.add(request)
            if (calls.size == 1) {
                queue = listOf(song, song)
                TrackPage(listOf(song), "b")
            } else TrackPage(listOf(song, other, other), "c")
        }
        assertEquals(listOf(first, first.copy(cursor = "b")), calls)
        assertEquals(listOf(song, song), queue)
        assertEquals(listOf(other), page.additions)
        assertEquals(first.copy(cursor = "c"), page.next)
    }

    @Test fun emptyPagesPauseAtBudgetAndContinueAtNextCursor() = runBlocking {
        var calls = 0
        val result = first.upcomingPage({ emptyList() }) { TrackPage(emptyList(), (++calls).toString()) }
        assertEquals(4, calls)
        assertTrue(result.additions.isEmpty())
        assertEquals(first.copy(cursor = "4"), result.next)
        val last = requireNotNull(result.next).upcomingPage({ listOf(song) }) { TrackPage(listOf(song), null) }
        assertTrue(last.additions.isEmpty())
        assertNull(last.next)
    }

    @Test fun cursorCycleDoesNotSpin() = runBlocking {
        var calls = 0
        try {
            first.upcomingPage({ emptyList() }) { TrackPage(emptyList(), if (++calls == 1) "b" else "a") }
            fail("Accepted a cycle")
        } catch (_: IllegalArgumentException) {}
        assertEquals(2, calls)
    }
}
