package app.otohari.playback

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class FadeEdgeCacheTest {
    @Test fun cancelledAndReplacedPairsCannotRepopulateTheCache() = runBlocking {
        for (cancel in listOf(true, false)) {
            val owner = Thread.currentThread()
            val cache = mutableMapOf<String, String>()
            val started = CountDownLatch(2)
            val release = CountDownLatch(1)
            var current = true
            val reading = async(start = CoroutineStart.UNDISPATCHED) {
                cache.measureFadePair("tail", "head", current = {
                    assertSame(owner, Thread.currentThread())
                    current
                }) {
                    assertNotSame(owner, Thread.currentThread())
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    "obsolete"
                }
            }
            try {
                assertTrue(started.await(5, TimeUnit.SECONDS))
                if (cancel) reading.cancel() else current = false
                cache.clear()
                cache["head"] = "new"
            } finally {
                release.countDown()
            }
            reading.join()
            assertTrue(reading.isCancelled)
            assertEquals(mapOf("head" to "new"), cache)
        }
    }

    @Test fun onlyFailedEdgeIsRetriedInEitherOrder() = runBlocking {
        for (bad in listOf("tail", "head")) {
            val cache = mutableMapOf<String, String>()
            try {
                cache.measureFadePair("tail", "head", { true }) {
                    if (it == bad) throw IOException()
                    it
                }
                fail("Expected a failed read")
            } catch (_: IOException) {
                assertEquals(1, cache.size)
                assertFalse(cache.containsKey(bad))
            }
            assertEquals("tail" to "head", cache.measureFadePair("tail", "head", { true }) {
                assertEquals(bad, it)
                it
            })
        }
    }
}
