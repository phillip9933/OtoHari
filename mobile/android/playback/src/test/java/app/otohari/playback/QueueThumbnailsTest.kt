package app.otohari.playback

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class QueueThumbnailsTest {
    @Test fun repeatedAlbumsShareReadsAndOnlyLastDepartureCancels() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val abandoned = CompletableDeferred<Unit>()
        var reads = 0
        val covers = QueueThumbnails<String>(this)
        suspend fun load() = covers.get("album") {
            reads++
            entered.complete(Unit)
            try { awaitCancellation() } finally { abandoned.complete(Unit) }
        }
        val first = launch { load() }
        val second = launch { load() }
        withTimeout(2000) { entered.await() }
        first.cancelAndJoin()
        assertFalse(abandoned.isCompleted)
        second.cancelAndJoin()
        withTimeout(2000) { abandoned.await() }
        assertEquals(1, reads)
    }

    @Test fun boundedReadsAndEvictionWithRapidScroll() = runBlocking {
        val seen = mutableListOf<String>()
        var active = 0
        var peak = 0
        val covers = QueueThumbnails<String>(this)
        suspend fun load(album: String) = covers.get(album) {
            seen += album
            peak = maxOf(peak, ++active)
            try { yield(); album } finally { active-- }
        }
        assertNull(load(""))
        repeat(100) {
            val flash = launch(start = CoroutineStart.UNDISPATCHED) { load("flash") }
            flash.cancelAndJoin()
        }
        assertTrue(seen.isEmpty())
        val albums = (1..40).map { it.toString() }
        assertEquals(albums, albums.map { async { load(it) } }.awaitAll())
        assertEquals(2, peak)
        val oldest = seen[0]
        val next = seen[1]
        load(oldest)
        assertEquals(40, seen.size)
        load("41")
        load(oldest)
        load(next)
        assertEquals(listOf("41", next), seen.drop(40))
    }
}
