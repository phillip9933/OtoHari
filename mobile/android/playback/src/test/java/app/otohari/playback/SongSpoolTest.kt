package app.otohari.playback

import app.otohari.core.Track
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SongSpoolTest {
    @get:Rule val folder = TemporaryFolder()
    private val bytes = ByteArray(600000) { (it * 23).toByte() }
    private val binding = Any()
    private val first = AudioEntry(Track("1", "Song", "Band", "Album", "A"))

    @Test fun oneOpenAcrossPlaybackWaveformAndSeekThenRetireEvenForRepeat() = runBlocking {
        val owner = PlayingSong(folder.root)
        val input = bytes.inputStream()
        owner.select(first)
        val file = requireNotNull(owner.open(first, bytes.size.toLong(), input::read))
        assertTrue(folder.root.list()!!.isEmpty())
        val block = ByteArray(100)
        assertEquals(100, file.read(0, block, 0, 100))
        owner.update(this, first, false)
        assertEquals(bytes.size - 100, input.available())
        owner.update(this, first, true)
        val scan = requireNotNull(owner.scan("1"))
        assertEquals(100, scan.analyze(599900, block, 0, 100, AnalysisJob()))
        assertArrayEquals(bytes.copyOfRange(599900, 600000), block)
        assertTrue(file.complete)
        owner.release(first, binding, file)
        assertSame(file, owner.resume(first, binding))
        assertEquals(100, file.read(1200, block, 0, 100))
        assertArrayEquals(bytes.copyOfRange(1200, 1300), block)
        owner.release(first, binding, file)
        owner.select(AudioEntry(first.track))
        assertNull(owner.resume(first, binding))
        assertFalse(file.complete)
        assertNull(owner.scan("1"))
    }

    @Test fun fadeReusesOnlyTheCompletedAudioOfItsOwnQueueEntry() = runBlocking {
        val owner = PlayingSong(folder.root)
        owner.select(first)
        val input = bytes.inputStream()
        val file = requireNotNull(owner.open(first, bytes.size.toLong(), input::read))
        val job = AnalysisJob()
        val end = ByteArray(512)
        var remoteReads = 0
        fun scan(entry: AudioEntry) = entry.fadeAudio(job, buffered = { audio ->
            audio.analyze(audio.length - end.size, end, 0, end.size, job)
        }, network = { ++remoteReads; -1 })
        // A partial file must never hold a time-sensitive tail read at its live edge.
        assertEquals(-1, scan(first))
        assertEquals(bytes.size, input.available())
        owner.update(this, first, true)
        withTimeout(2000) { while (!file.complete) delay(5) }
        assertEquals(end.size, scan(first))
        assertArrayEquals(bytes.takeLast(end.size).toByteArray(), end)
        assertEquals(1, remoteReads)
        // A repeated song has a different entry and may be delivered in another format.
        assertEquals(-1, scan(AudioEntry(first.track)))
        assertEquals(2, remoteReads)
        assertEquals(-1, first.fadeAudio(job, buffered = { throw IOException() }, network = { -1 }))
        job.cancel()
        assertThrows(IOException::class.java) { scan(first) }
        assertEquals(2, remoteReads)
        owner.release(first, binding, file)
        owner.select(null)
    }

    @Test fun onlyCompletedAudioCanWakeALocalWaveformRetry() = runBlocking {
        val owner = PlayingSong(folder.root)
        owner.select(first)
        val input = bytes.inputStream()
        val file = requireNotNull(owner.open(first, bytes.size.toLong(), input::read))
        owner.update(this, first, false)
        assertNull(owner.available.value)
        owner.update(this, first, true)
        withTimeout(2000) { while (!file.complete) delay(5) }
        owner.update(this, first, true)
        assertEquals(first.track.id, owner.available.value)
        owner.release(first, binding, file)
        owner.select(AudioEntry(first.track))
        assertNull(owner.available.value)
    }

    @Test fun freshDecoderDoesNotInheritThePreviousResponse() = runBlocking {
        val owner = PlayingSong(folder.root)
        owner.select(first)
        val input = bytes.inputStream()
        val file = requireNotNull(owner.open(first, bytes.size.toLong(), input::read))
        owner.update(this, first, true)
        withTimeout(2000) { while (!file.complete) delay(5) }
        owner.release(first, binding, file)
        assertNull(owner.resume(first, Any()))
        assertNull(owner.scan("1"))
        assertFalse(file.complete)
    }

    @Test fun currentSongHasPriorityUntilCloseToTransitionOrReady() = runBlocking {
        val owner = PlayingSong(folder.root)
        val started = java.util.concurrent.CountDownLatch(1)
        val resume = java.util.concurrent.CountDownLatch(1)
        val input = bytes.inputStream()
        owner.select(first)
        val file = requireNotNull(owner.open(first, bytes.size.toLong()) { block, at, size ->
            started.countDown()
            resume.await(2, java.util.concurrent.TimeUnit.SECONDS)
            input.read(block, at, size)
        })
        owner.update(this, first, true)
        assertTrue(started.await(2, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(owner.deferUpcoming(90000))
        assertFalse(owner.deferUpcoming(30000))
        resume.countDown()
        withTimeout(2000) { while (!file.complete) delay(5) }
        assertFalse(owner.deferUpcoming(90000))
        owner.release(first, binding, file)
        owner.select(null)
        assertNull(first.buffer)
    }

    @Test fun firstPacketIsReadableWhileSecondSocketReadIsBlocked() = runBlocking {
        val waiting = CountDownLatch(1)
        val resume = CountDownLatch(1)
        val input = bytes.inputStream()
        val spool = requireNotNull(SongSpool.create(folder.root, bytes.size.toLong()) { dst, offset, size ->
            if (input.available() == bytes.size) input.read(dst, offset, 1024)
            else {
                waiting.countDown()
                resume.await()
                input.read(dst, offset, size)
            }
        })
        spool.use {
            it.fill(this) { true }
            try {
                assertTrue(waiting.await(2, TimeUnit.SECONDS))
                val block = ByteArray(1024)
                val read = async(Dispatchers.IO) { spool.read(0, block, 0, block.size) }
                assertEquals(1024, withTimeout(2000) { read.await() })
                assertArrayEquals(bytes.copyOf(1024), block)
            } finally {
                resume.countDown()
            }
        }
    }

    @Test fun foregroundWriteFailureKeepsTheCurrentBytesAndContinuesOnTheSameResponse() = runBlocking {
        checkWriteFailure(background = false)
    }

    @Test fun failedReadAheadWriteDrainsPrefixThenPendingPacketThenSocketExactlyOnce() = runBlocking {
        checkWriteFailure(background = true)
    }

    private suspend fun CoroutineScope.checkWriteFailure(background: Boolean) {
        val expected = bytes.copyOf(9000)
        val input = expected.inputStream()
        var writes = 0
        val disk = object : RandomAccessFile(folder.newFile(), "rw") {
            override fun write(data: ByteArray, offset: Int, length: Int) {
                if (++writes == 1) return super.write(data, offset, length)
                super.write(data, offset, 1) // A short write can leave the cursor past the valid prefix.
                throw IOException("Storage full")
            }
        }
        val spool = SongSpool(disk, expected.size.toLong()) { dst, offset, size ->
            input.read(dst, offset, minOf(size, 4096))
        }
        spool.use {
            val result = ByteArray(expected.size)
            assertEquals(5, spool.read(0, result, 0, 5))
            var position = 5
            if (background) {
                spool.fill(this) { true }
                withTimeout(2000) { while (spool.filling) delay(5) }
                assertEquals(expected.size - 5 - 4096, input.available())
                // A lagging decoder still has access to the prior prefix.
                assertEquals(5, spool.read(0, result, 0, 5))
            } else {
                assertEquals(10, spool.read(5, result, 5, 10))
                position += 10
            }
            assertFalse(spool.complete)
            assertThrows(IOException::class.java) { spool.analyze(5, ByteArray(1), 0, 1, AnalysisJob()) }
            spool.fill(this) { true }
            assertFalse(spool.filling)
            while (position < result.size) {
                val n = spool.read(position.toLong(), result, position, minOf(73, result.size - position))
                assertTrue(n > 0)
                position += n
            }
            assertEquals(-1, spool.read(position.toLong(), ByteArray(1), 0, 1))
            assertEquals(0, input.available())
            assertEquals(2, writes)
            assertArrayEquals(expected, result)
            assertFalse(spool.awaitComplete(AnalysisJob()))
        }
    }

    @Test fun stoppingReadAheadLeavesOrdinaryPlaybackAvailable() = runBlocking {
        val input = bytes.inputStream()
        val file = requireNotNull(SongSpool.create(folder.root, bytes.size.toLong(), input::read))
        file.fill(this) { input.available() == bytes.size }
        withTimeout(2000) { while (file.filling) delay(5) }
        assertEquals(bytes.size - 65536, input.available())
        assertThrows(IOException::class.java) { file.analyze(90000, ByteArray(1), 0, 1, AnalysisJob()) }
        assertEquals(10, file.read(65536, ByteArray(10), 0, 10))
        file.fill(this) { true }
        withTimeout(2000) { while (!file.complete) delay(5) }
        file.close()
    }

    @Test fun truncatedAndOversizedSongsAreNeverReportedAsReady() = runBlocking {
        val input = bytes.inputStream()
        assertNull(SongSpool.create(folder.root, Long.MAX_VALUE, input::read))
        val file = requireNotNull(SongSpool.create(folder.root, bytes.size + 1L, input::read))
        file.fill(this) { true }
        withTimeout(2000) { while (file.filling) delay(5) }
        assertFalse(file.complete)
        assertThrows(IOException::class.java) { file.read(bytes.size.toLong(), ByteArray(1), 0, 1) }
        file.close()
    }
}
