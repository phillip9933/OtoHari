package app.otohari.playback

import app.otohari.core.OfflineLibrary
import java.io.File
import java.io.RandomAccessFile
import java.util.TreeMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** Media3 can skip bytes itself when a server ignores Range and returns a 200. */
internal class CaptureRead private constructor(
    val identity: Any, val total: Long?, private val end: Long, private var position: Long
) {
    companion object {
        private val range = Regex("""bytes (\d+)-(\d+)/(\d+)""", RegexOption.IGNORE_CASE)
        private val strong = Regex("\"[!#-~]*\"")

        fun open(status: Int, headers: Map<String, List<String>>, position: Long,
                 live: Boolean, startMs: Long, bounded: Boolean = false): CaptureRead? {
            if (startMs != 0L || position < 0) return null
            val fields = headers.mapKeys { it.key.lowercase() }
            fun field(name: String) = fields[name]?.joinToString(",")?.trim()
            val type = field("content-type")?.substringBefore(';')?.trim()?.lowercase() ?: return null
            if (!type.startsWith("audio/") && type !in listOf("application/flac", "application/ogg", "application/octet-stream")) return null
            if (!(field("content-encoding") ?: "identity").equals("identity", true)) return null
            val length = field("content-length")?.let { it.toLongOrNull()?.takeIf { n -> n > 0 } ?: return null }
            val span = field("content-range")
            val total: Long?
            val end: Long
            when (status) {
                200 -> {
                    if (span != null || (length == null && (!live || bounded)) || (live && position != 0L)) return null
                    total = length
                    end = length ?: OfflineLibrary.MAX_BYTES
                }
                206 -> {
                    if (live || span == null) return null
                    val groups = range.matchEntire(span)?.groupValues ?: return null
                    val first = groups[1].toLongOrNull() ?: return null
                    val last = groups[2].toLongOrNull() ?: return null
                    total = groups[3].toLongOrNull() ?: return null
                    if (first != position || last < first || last >= total) return null
                    end = last + 1
                    if (length != null && length != end - first) return null
                }
                else -> return null
            }
            if (position >= end || (total != null && total > OfflineLibrary.MAX_BYTES)) return null
            // A weak, missing or reused conversion tag cannot authorize joining separate transfers.
            val tag = field("etag")?.takeIf { !live && it.length <= 1024 && strong.matches(it) }
            if (tag == null && (position != 0L || (total != null && end != total))) return null
            return CaptureRead(tag ?: Any(), total, end, position)
        }
    }

    fun append(capture: PlaybackCapture, buffer: ByteArray, offset: Int, count: Int) {
        if (count > 0 && count <= end - position) {
            capture.offer(identity, total, position, buffer, offset, count)
            position += count
        } else if (count == -1 && total == null && position > 0) {
            // Only a clean EOF from the start of a live conversion establishes its final size.
            capture.offer(identity, position, position, buffer, offset, 0)
        } else if (count != 0 && count != -1) capture.abort()
    }
}

/** Copy the player's reads into a bounded queue. A slow disk must never stall the decoder. */
internal class PlaybackCapture(
    scope: CoroutineScope, private val budget: Long, private val create: () -> File,
    private val save: suspend (File, Long) -> Unit
) {
    private class Chunk(val key: Any, val total: Long?, val offset: Long, val data: ByteArray)
    private val chunks = Channel<Chunk>(1024)
    private val queued = AtomicInteger()
    @Volatile private var finished = false
    private val started = CompletableDeferred<Boolean>()
    private val job = scope.launch(Dispatchers.IO) {
        try {
            val file = create()
            try { collect(file) } finally { file.delete() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* Disk, network or download permission failures only abandon caching. */ }
        finally { chunks.cancel() }
    }

    val active get() = job.isActive
    fun activate() { started.complete(true) }
    fun retire() { started.complete(false); chunks.close() }
    fun abort() { job.cancel() }
    suspend fun join() = job.join()

    fun offer(key: Any, total: Long?, offset: Long, buffer: ByteArray, start: Int, count: Int) {
        if (!active || finished) return
        if (total != null && total > budget || offset > budget - count) { abort(); return }
        var copied = 0
        do {
            val size = minOf(65536, count - copied)
            if (queued.addAndGet(size) > 4 * 1024 * 1024) { abort(); return }
            val data = buffer.copyOfRange(start + copied, start + copied + size)
            if (chunks.trySend(Chunk(key, total, offset + copied, data)).isFailure) { abort(); return }
            copied += size
        } while (copied < count)
    }

    private suspend fun collect(file: File) {
        val spans = TreeMap<Long, Long>()
        var previous: Any? = null
        var size: Long? = null
        val available = OfflineLibrary.stagingSpace(file)
        var complete = 0L
        RandomAccessFile(file, "rw").use { output ->
            for (chunk in chunks) {
                queued.addAndGet(-chunk.data.size)
                currentCoroutineContext().ensureActive()
                val total = chunk.total
                if ((total ?: (chunk.offset + chunk.data.size)) > available) return
                if (previous != chunk.key || size != null && size != total) {
                    spans.clear()
                    output.setLength(0)
                    previous = chunk.key
                }
                size = total
                var lo = chunk.offset
                var hi = lo + chunk.data.size
                output.seek(lo)
                output.write(chunk.data)
                spans.floorEntry(lo)?.takeIf { it.value >= lo }?.let {
                    lo = it.key
                    hi = maxOf(hi, it.value)
                    spans.remove(lo)
                }
                while (true) {
                    val next = spans.ceilingEntry(lo)?.takeIf { it.key <= hi } ?: break
                    hi = maxOf(hi, next.value)
                    spans.remove(next.key)
                }
                if (lo == 0L && hi == total) {
                    finished = true
                    output.fd.sync()
                    complete = hi
                    break
                }
                spans[lo] = hi
                if (spans.size > 512) return
            }
        }
        if (complete > 0 && started.await()) save(file, complete)
    }
}
