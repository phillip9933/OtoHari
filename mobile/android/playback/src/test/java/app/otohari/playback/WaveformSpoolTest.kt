package app.otohari.playback

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okio.Buffer
import okio.buffer
import okio.source
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveformSpoolTest {
    @get:Rule val directory = TemporaryFolder()
    private val bytes = ByteArray(220000) { (it * 13).toByte() }

    @Test fun canReadEarlyAndRevisitPreviousPacketsWithoutAnotherStream() {
        val input = ByteArrayInputStream(bytes)
        val progress = mutableListOf<Int?>()
        val job = AnalysisJob { progress.add((it as WaveformProgress.Reading).percent) }
        val file = directory.newFile()
        WaveformSpool(file, input, bytes.size.toLong(), job) { true }.use { source ->
            val dst = ByteArray(500)
            assertEquals(500, source.readAt(4, dst, 0, 500))
            assertTrue(input.available() > 0)
            assertArrayEquals(bytes.copyOfRange(4, 504), dst)
            assertEquals(500, source.readAt(139000, dst, 0, 500))
            assertArrayEquals(bytes.copyOfRange(139000, 139500), dst)
            val unread = input.available()
            assertEquals(500, source.readAt(0, dst, 0, 500))
            assertEquals(unread, input.available())
            assertArrayEquals(bytes.take(500).toByteArray(), dst)
            assertEquals(2, source.readAt(219998, dst, 2, 500))
            assertEquals(bytes.last(), dst[3])
            assertEquals(-1, source.readAt(bytes.size.toLong(), dst, 0, 3))
            source.finish()
        }
        assertArrayEquals(bytes, file.readBytes())
        assertEquals(100, progress.last())
    }

    @Test fun shortNetworkReadsCanCrossTheBoundaryBetweenDiskAndBufferedAudio() {
        val input = object : ByteArrayInputStream(bytes) {
            override fun read(out: ByteArray, offset: Int, size: Int): Int =
                super.read(out, offset, minOf(731, size))
        }
        val file = directory.newFile()
        WaveformSpool(file, input, bytes.size.toLong(), AnalysisJob()) { true }.use { spool ->
            val dst = ByteArray(80002)
            for (start in listOf(0, 65000, 500, 140000)) {
                assertEquals(80000, spool.readAt(start.toLong(), dst, 1, 80000))
                assertArrayEquals(bytes.copyOfRange(start, start + 80000), dst.copyOfRange(1, 80001))
            }
            assertEquals(0, input.available())
            spool.finish()
            assertEquals(2000, spool.readAt(218000, dst, 0, 2000))
            assertArrayEquals(bytes.copyOfRange(218000, 220000), dst.copyOfRange(0, 2000))
        }
        assertArrayEquals(bytes, file.readBytes())
    }

    @Test fun incompleteResponseCannotBecomeASuccessfulGraph() {
        WaveformSpool(directory.newFile(), bytes.inputStream(), 221000, AnalysisJob()) { true }.use {
            val dst = ByteArray(1)
            assertThrows(IOException::class.java) { it.readAt(220005, dst, 0, 1) }
            assertThrows(IOException::class.java) { it.finish() }
        }
    }

    @Test fun honoursCancellationAndNetworkPolicyEvenDuringARead() {
        val job = AnalysisJob()
        val dst = ByteArray(1)
        WaveformSpool(directory.newFile(), bytes.inputStream(), 220000, job) { true }.use {
            it.readAt(0, dst, 0, 1)
            job.cancel()
            assertThrows(IOException::class.java) { it.readAt(1, dst, 0, 1) }
        }
        WaveformSpool(directory.newFile(), bytes.inputStream(), 220000, AnalysisJob()) { false }.use {
            assertThrows(IOException::class.java) { it.readAt(0, dst, 0, 1) }
        }
    }

    @Test(timeout = 5000) fun pipelineOverlapsDecoderWithoutReadingTheWholeSongIntoMemory() {
        val song = ByteArray(2097152) { (it * 41).toByte() }
        val ready = CountDownLatch(1)
        val network = object : ByteArrayInputStream(song) {
            override fun read(dst: ByteArray, offset: Int, count: Int): Int {
                val size = super.read(dst, offset, minOf(count, 8192))
                if (pos >= 131072) ready.countDown()
                return size
            }
        }
        val job = AnalysisJob()
        val file = directory.newFile()
        withWaveformInput(network.source().buffer(), song.size.toLong(), job, { true }) { input ->
            WaveformSpool(file, input, song.size.toLong(), job) { true }.use { spool ->
                val first = ByteArray(1024)
                assertEquals(first.size, spool.readAt(0, first, 0, first.size))
                assertArrayEquals(song.copyOf(first.size), first)
                assertTrue(ready.await(2, TimeUnit.SECONDS))
                assertTrue(network.available() >= song.size - 327680)
                assertEquals(first.size, spool.readAt(2048000, first, 0, first.size))
                assertArrayEquals(song.copyOfRange(2048000, 2049024), first)
                assertEquals(first.size, spool.readAt(71, first, 0, first.size))
                assertArrayEquals(song.copyOfRange(71, 71 + first.size), first)
                spool.finish()
            }
        }
        assertArrayEquals(song, file.readBytes())
    }

    @Test(timeout = 5000) fun pipelineStopsWhenTheDecoderAbortsAndRejectsShortReadsAndPolicyChanges() {
        val job = AnalysisJob()
        val source = Buffer().write(ByteArray(2097152))
        assertThrows(IOException::class.java) {
            withWaveformInput(source, source.size, job, { true }) {
                it.read()
                throw IOException("Decoder stopped")
            }
        }
        assertThrows(IOException::class.java) { job.check() }
        assertTrue(source.size > 0)
        assertThrows(IOException::class.java) {
            withWaveformInput(Buffer().write(bytes), 1048576, AnalysisJob(), { true }) { it.readBytes() }
        }
        var checks = 0
        assertThrows(IOException::class.java) {
            withWaveformInput(Buffer().write(ByteArray(2097152)), 2097152, AnalysisJob(), { ++checks == 1 }) {
                it.readBytes()
            }
        }
        assertEquals(2, checks)
    }

    @Test fun unknownLengthIsBoundedAndReportedInBytes() {
        val file = directory.newFile()
        val progress = mutableListOf<WaveformProgress>()
        val job = AnalysisJob { progress.add(it) }
        WaveformSpool(file, bytes.inputStream(), -1, job) { true }.use { it.finish() }
        assertTrue((progress.first() as WaveformProgress.Reading).bytes > 0)
        assertNull((progress.first() as WaveformProgress.Reading).percent)
        assertArrayEquals(bytes, file.readBytes())
        assertThrows(IllegalArgumentException::class.java) {
            WaveformSpool(file, bytes.inputStream(), WAVEFORM_MAX_BYTES + 1, job) { true }
        }
    }
}
