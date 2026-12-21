package app.otohari.playback

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.BufferedSource
import okio.Pipe
import okio.buffer

private const val READ_AHEAD = 256L * 1024
private val networkWorker = Dispatchers.IO.limitedParallelism(1)

// MediaExtractor pulls data synchronously, interleaved with codec work. Keep just
// a few packets ahead on the same response, never a second connection or a full
// in-memory song. Called on the waveform worker only. Join before closing the body.
internal fun <T> withWaveformInput(source: BufferedSource, length: Long, job: AnalysisJob,
                                  allowed: () -> Boolean, consume: (InputStream) -> T): T {
    if (length <= READ_AHEAD) return consume(source.inputStream())
    require(length <= WAVEFORM_MAX_BYTES)
    val pipe = Pipe(READ_AHEAD)
    return runBlocking {
        launch(networkWorker) {
            pipe.sink.use { sink ->
                val buffer = Buffer()
                var received = 0L
                var checkAt = 0L
                while (received < length) {
                    job.check()
                    if (received >= checkAt) {
                        if (!allowed()) throw IOException("Stream quality changed")
                        checkAt = received + 1048576
                    }
                    val count = source.read(buffer, minOf(length - received, 65536L))
                    if (count <= 0) throw IOException("Incomplete waveform response")
                    sink.write(buffer, count)
                    received += count
                }
            }
        }
        try {
            pipe.source.buffer().inputStream().use(consume)
        } catch (error: Throwable) {
            // Unblock both a stalled call and a producer waiting on a full pipe.
            pipe.cancel()
            job.cancel()
            throw error
        }
    }
}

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
    private var persisted = 0L
    private var nextCheck = 0L
    private var nextReport = 0L
    private var failed = false

    // Keep the newest block in memory for the extractor. Write older blocks
    // once for backward seeks, batching the small reads from the HTTP body.
    private fun flushBlock() {
        if (received == persisted) return
        disk.seek(persisted)
        disk.write(buffer, 0, (received - persisted).toInt())
        persisted = received
    }

    private fun ensureBytes(end: Long) {
        // MediaExtractor may translate a read error to EOF. Never cache that partial result.
        if (failed) throw IOException("Waveform source unavailable")
        while (received < end) {
            job.check()
            if (received >= nextCheck) {
                if (!allowed()) throw IOException("Stream quality changed")
                nextCheck = received + 1048576
            }
            if (received - persisted == buffer.size.toLong()) flushBlock()
            val used = (received - persisted).toInt()
            val n = input.read(buffer, used, buffer.size - used)
            if (n < 0 && length == -1L) return
            if (n <= 0 || received + n > WAVEFORM_MAX_BYTES || length > 0 && received + n > length)
                throw IOException("Unexpected waveform response length")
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
            val prefix = (persisted - position).coerceIn(0L, count.toLong()).toInt()
            if (prefix > 0) {
                disk.seek(position)
                disk.readFully(dst, offset, prefix)
            }
            if (prefix < count) {
                val start = (position + prefix - persisted).toInt()
                buffer.copyInto(dst, offset + prefix, start, start + count - prefix)
            }
            return count
        } catch (e: IOException) {
            failed = true
            throw e
        }
    }

    @Synchronized fun finish() {
        job.check()
        ensureBytes(if (length > 0) length else WAVEFORM_MAX_BYTES + 1)
        flushBlock()
    }

    @Synchronized override fun close() = disk.close()
}
