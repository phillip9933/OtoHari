package app.otohari.playback

import app.otohari.core.DownloadPolicy
import app.otohari.core.OfflineLibrary
import app.otohari.core.Track
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PlaybackCaptureTest {
    @get:Rule val temp = TemporaryFolder()
    private val saved = CopyOnWriteArrayList<String>()
    private val type = mapOf("Content-Type" to listOf("audio/mpeg"))
    private val known = type + ("Content-Length" to listOf("8"))
    private fun CoroutineScope.capture(bytes: Long = 8) =
        PlaybackCapture(this, bytes, { temp.newFile() }) { file, length ->
            assertEquals(file.length(), length)
            saved.add(file.readText())
        }

    private fun partial(first: Int, last: Int, tag: String = "\"test\"") = CaptureRead.open(206,
        type + mapOf("ETag" to listOf(tag), "Content-Range" to listOf("bytes $first-$last/8")),
        first.toLong(), false, 0)
    private fun CaptureRead.data(capture: PlaybackCapture, text: String) {
        val buffer = ("x" + text + "x").toByteArray()
        append(capture, buffer, 1, text.length)
        buffer.fill(0)
    }

    @Test fun rejectsUntrustworthyTransfers() {
        assertNull(partial(1, 5, "W/\"test\""))
        assertNull(partial(0, 3, "test"))
        assertNull(partial(1, 8))
        assertNull(CaptureRead.open(206, known + ("Content-Range" to listOf("bytes 1-7/8")), 1, false, 0))
        assertNull(CaptureRead.open(200, known + ("Content-Range" to listOf("bytes 0-7/8")), 0, false, 0))
        assertNull(CaptureRead.open(200, known + ("Content-Encoding" to listOf("gzip")), 0, false, 0))
        assertNull(CaptureRead.open(200, type, 0, false, 0))
        assertNull(CaptureRead.open(200, type, 0, true, 4000))
        assertNull(CaptureRead.open(200, type, 0, true, 0, bounded = true))
        assertNull(CaptureRead.open(200, known, 2, true, 0))
        assertNull(CaptureRead.open(200, known + ("Content-Type" to listOf("text/html")), 0, false, 0))
    }

    @Test fun shuffledOverlapsRequireTheSameVersion() = runBlocking {
        val capture = capture()
        capture.activate()
        partial(0, 3, "\"older\"")!!.data(capture, "xxxx")
        partial(4, 7)!!.data(capture, "efgh")
        partial(0, 1)!!.data(capture, "ab")
        partial(1, 5)!!.data(capture, "bcdef")
        capture.retire()
        capture.join()
        assertEquals(listOf("abcdefgh"), saved)
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun conversionNeedsCleanEndAndNeverSplicesSeparateRequests() = runBlocking {
        val capture = capture()
        val first = CaptureRead.open(200, type, 0, true, 0)!!
        first.data(capture, "old")
        val second = CaptureRead.open(200, type, 0, true, 0)!!
        second.data(capture, "ab")
        second.data(capture, "cd")
        second.append(capture, ByteArray(1), 0, -1)
        capture.activate()
        capture.retire()
        capture.join()
        assertEquals(listOf("abcd"), saved)
    }

    @Test fun unplayedPrefetchAndPartialReadsAreDiscarded() = runBlocking {
        val skipped = capture()
        CaptureRead.open(200, known, 0, false, 0)!!.data(skipped, "abcdefgh")
        skipped.retire()
        skipped.activate()
        skipped.join()
        val partial = capture()
        partial.activate()
        partial(0, 2)!!.data(partial, "abc")
        partial(4, 7)!!.data(partial, "efgh")
        partial.retire()
        partial.join()
        val interrupted = capture()
        interrupted.activate()
        CaptureRead.open(200, type, 0, true, 0)!!.data(interrupted, "ab")
        interrupted.retire()
        interrupted.join()
        assertTrue(saved.isEmpty())
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun permissionInFlightCannotSurviveCacheReset() = runBlocking {
        val requested = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val disk = OfflineLibrary(temp.root)
        val entry = AudioEntry(Track("id", "A", "Band", "Album", "disc"))
        val writer = PlaybackCacheWriter(this, disk, {
            requested.complete(Unit)
            gate.await()
        }, { DownloadPolicy(cachePlayback = true) }, { emptySet() }) { fail("Stale capture committed") }
        writer.observe(entry, null, true)
        val capture = checkNotNull(writer.capture(entry))
        CaptureRead.open(200, known, 0, false, 0)!!.data(capture, "abcdefgh")
        withTimeout(3000) { requested.await() }
        writer.invalidate()
        gate.complete(Unit)
        capture.join()
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun nextDuplicateCannotInheritPlayingState() = runBlocking {
        val disk = OfflineLibrary(temp.root)
        val entry = AudioEntry(Track("id", "A", "Band", "Album", "disc"))
        val next = AudioEntry(entry.track)
        val writer = PlaybackCacheWriter(this, disk, { fail("Unplayed preload requested access") },
            { DownloadPolicy(cachePlayback = true) }, { setOf("pending") }) { fail("Preload saved") }
        writer.observe(entry, next, true)
        assertEquals(setOf("id", "pending"), writer.protectedIDs())
        val capture = checkNotNull(writer.capture(next))
        CaptureRead.open(200, known, 0, false, 0)!!.data(capture, "abcdefgh")
        writer.observe(entry, null, true)
        capture.join()
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }

    @Test fun overBudgetKnownAndChunkedResponsesCannotSave() = runBlocking {
        for (live in listOf(false, true)) {
            val capture = capture(7)
            capture.activate()
            val read = CaptureRead.open(200, if (live) type else known, 0, live, 0)!!
            read.data(capture, "abcd")
            read.data(capture, "efgh")
            read.append(capture, ByteArray(1), 0, -1)
            capture.retire()
            capture.join()
        }
        assertTrue(saved.isEmpty())
        assertTrue(temp.root.listFiles()!!.isEmpty())
    }
}
