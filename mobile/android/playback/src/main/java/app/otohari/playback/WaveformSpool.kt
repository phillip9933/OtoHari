package app.otohari.playback

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/**
 * One bounded HTTP response, with backwards reads served from the private temp file.
 * The extractor can start on the first packets without issuing more network requests.
 */
internal class WaveformSpool(file: File, private val input: InputStream, private val length: Long,
                             private val job: AnalysisJob, private val allowed: () -> Boolean) : Closeable {
    init { require(length == -1L || length in 1..WAVEFORM_MAX_BYTES) }

    private val disk = RandomAccessFile(file, "rw")
    private val buffer = ByteArray(65536)
    private var received = 0L
    private var nextCheck = 0L
    private var nextReport = 0L
    private var failed = false

    private fun ensureBytes(end: Long) {
        // MediaExtractor may translate a read error to EOF. Never cache that partial result.
        if (failed) throw IOException("Waveform source unavailable")
        while (received < end) {
            job.check()
            if (received >= nextCheck) {
                if (!allowed()) throw IOException("Stream quality changed")
                nextCheck = received + 1048576
            }
            val n = input.read(buffer)
            if (n < 0 && length == -1L) return
            if (n <= 0 || received + n > WAVEFORM_MAX_BYTES || length > 0 && received + n > length)
                throw IOException("Unexpected waveform response length")
            disk.seek(received)
            disk.write(buffer, 0, n)
            received += n
            if ((received >= nextReport || received == length) && job.report != null) {
                val percent = if (length > 0) (received * 100 / length).toInt() else null
                job.report.invoke(WaveformProgress.Reading(percent, received))
                nextReport = received + if (length > 0) maxOf(1L, length / 50) else 262144L
            }
        }
    }

    @Synchronized fun readAt(position: Long, dst: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position < 0 || position >= length) return -1
        val count = minOf(size.toLong(), length - position).toInt()
        try {
            job.check()
            ensureBytes(position + count)
            disk.seek(position)
            disk.readFully(dst, offset, count)
            return count
        } catch (e: IOException) {
            failed = true
            throw e
        }
    }

    @Synchronized fun finish() {
        job.check()
        ensureBytes(if (length > 0) length else WAVEFORM_MAX_BYTES + 1)
    }

    @Synchronized override fun close() = disk.close()
}
