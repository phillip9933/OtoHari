package app.otohari.playback

import java.io.ByteArrayInputStream
import java.io.IOException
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
