package app.otohari.core

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QueueRefillTest {
    private val first = Continuation("a", true, true, null, "Rock")
    private val song = Track("1", "One", "Band", "", "")

    @Test fun serverCountSurvivesQueueEditsOverlapsAndRestore() = runBlocking {
        val query = first.copy(extent = QueueExtent.of(8, 500))
        val state = QueueSnapshot(List(9) { song }, 1, 2000, 0, query, windowStart = 4)
        val restored = requireNotNull(QueueSnapshot.decode(state.encode()))
        assertEquals(492, restored.next?.extent?.remaining)
        assertNull(restored.loadedCopy()?.next)
        val page = requireNotNull(restored.next).upcomingPage({ restored.tracks }) {
            if (it.cursor == "a") TrackPage(listOf(song), "b", extent = QueueExtent.of(1, 500))
            else TrackPage(listOf(song, song.copy(id = "2")), "c", extent = QueueExtent.of(2, 500))
        }
        assertEquals(1, page.additions.size)
        assertEquals(489, page.next?.extent?.remaining)
        assertEquals(3, 500 - requireNotNull(page.fetched).remaining)
        val end = requireNotNull(page.next).upcomingPage({ restored.tracks }) { TrackPage(listOf(song), null) }
        assertNull(end.next)
    }

    @Test fun trimmedQueueCountsOnlyRetainedRowsAsLoaded() {
        assertEquals("1999 of 2001+ · 53 loaded · From #1949", QueueCount(1948, 53, null).position(50, AppLanguage.en))
        assertEquals("1999 of 2001 · 53 loaded · From #1949", QueueCount(1948, 53, 0).position(50, AppLanguage.en))
        assertEquals("2 of 8 loaded", QueueCount(0, 8, null).position(1, AppLanguage.en))
        assertEquals("2 of 8", QueueCount(0, 8, 0).position(1, AppLanguage.en))
        assertEquals("2 / 500 · 8件読み込み済み", QueueCount(0, 8, 492).position(1, AppLanguage.ja))
    }

    @Test fun invalidCountsCannotDiscardOrReshapeAPlayableQueue() {
        val state = QueueSnapshot(listOf(song), 0, 2000, 0, first)
        for (bad in listOf("500", 500.5, 4294967796L, false)) {
            for (field in listOf("total", "consumed")) {
                val record = org.json.JSONObject(state.encode().decodeToString())
                record.getJSONObject("next").put("consumed", 1).put("total", 700).put(field, bad)
                val restored = requireNotNull(QueueSnapshot.decode(record.toString().encodeToByteArray()))
                assertEquals(first, restored.next)
                assertEquals(listOf(song.id), restored.tracks.map { it.id })
                assertEquals(2000L, restored.offsetMs)
            }
        }
    }

    @Test fun changingOrMissingTotalsDoNotBlockProgressOrInventQueueSize() = runBlocking {
        for (bad in listOf(null, -1, 0, 1, Int.MAX_VALUE)) assertNull(QueueExtent.of(1, bad))
        val source = first.copy(extent = QueueExtent.of(1, 500))
        for (extent in listOf(null, QueueExtent.of(1, 501), QueueExtent.of(499, 500))) {
            val page = source.upcomingPage({ emptyList() }) { TrackPage(listOf(song), "b", extent = extent) }
            assertEquals("b", page.next?.cursor)
            assertNull(page.next?.extent)
        }
        val caption = PlayerTile(PlayerField.Text, 0, 0, 10, 4, template = "{position}/{count}")
        assertEquals("2/8+", caption.caption("", "", "", 1, 8, moreUnknown = true))
        assertEquals("2/500", caption.caption("", "", "", 1, 500))
    }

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
