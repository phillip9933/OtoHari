package app.otohari.playback

import app.otohari.core.OfflineLibrary
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * One sequential response, with independent file cursors for playback and analysis.
 * Only the active item may pull ahead. A foreground read can consume the prefix
 * even while the next network read is blocked. Never wait on network I/O on main.
 */
internal class SongSpool(
    private val file: RandomAccessFile, val length: Long,
    private val readSource: (ByteArray, Int, Int) -> Int
) : Closeable {
    private val origin = ReentrantLock(true)
    private val disk = Object()
    private var diskPos = 0L
    @Volatile private var count = 0L
    @Volatile private var closed = false
    @Volatile private var failure: IOException? = null
    // Keep count at the last durable byte if staging fails. Only playback
    // can drain the one uncommitted network read and continue from the socket.
    private class Direct(var position: Long, var pending: ByteArray?)
    @Volatile private var direct: Direct? = null
    @Volatile private var worker: Job? = null
    val complete get() = !closed && count == length
    val filling get() = !closed && direct == null && failure == null && !complete && worker?.isActive == true

    private fun copy(position: Long, dst: ByteArray, offset: Int, size: Int): Int = synchronized(disk) {
        if (closed) throw IOException("Playback buffer retired")
        val n = minOf(count - position, size.toLong()).toInt()
        if (n <= 0) return 0
        if (diskPos != position) file.seek(position)
        file.readFully(dst, offset, n)
        diskPos = position + n
        n
    }

    // One socket read per turn. Publish it before blocking for another
    // packet so a player at the live edge never waits for a batch to fill.
    private fun pull(dst: ByteArray, offset: Int, size: Int, background: Boolean): Int {
        failure?.let { throw it }
        if (closed) throw IOException("Playback buffer retired")
        val n = receive(count, dst, offset, size)
        synchronized(disk) {
            if (closed) throw IOException("Playback buffer retired")
            try {
                if (diskPos != count) file.seek(count)
                file.write(dst, offset, n)
                count += n
                diskPos = count
            } catch (_: IOException) {
                // A partial write can move the file cursor. The existing prefix
                // remains readable. Foreground bytes already belong to the caller.
                diskPos = -1
                direct = if (background) Direct(count, dst.copyOfRange(offset, offset + n))
                         else Direct(count + n, null)
            }
            disk.notifyAll()
        }
        return n
    }

    private fun receive(position: Long, dst: ByteArray, offset: Int, size: Int): Int {
        val limit = minOf(length - position, size.toLong()).toInt()
        val n = readSource(dst, offset, limit)
        if (n !in 1..limit) throw IOException("Incomplete playback stream")
        return n
    }

    // Called under origin, after playback has consumed the entire disk prefix.
    private fun Direct.readNext(position: Long, dst: ByteArray, offset: Int, size: Int): Int {
        if (closed) throw IOException("Playback buffer retired")
        if (position != this.position) throw IOException("Outside playback buffer")
        val packet = pending
        val n = if (packet != null) {
            val start = (position - count).toInt()
            val amount = minOf(size, packet.size - start)
            packet.copyInto(dst, offset, start, start + amount)
            if (start + amount == packet.size) pending = null
            amount
        } else receive(position, dst, offset, size)
        this.position += n
        return n
    }

    fun read(position: Long, dst: ByteArray, offset: Int, size: Int): Int {
        if (size == 0) return 0
        if (position == length) return -1
        if (position < 0 || (position > count && direct == null)) throw IOException("Outside playback buffer")
        if (position < count) return copy(position, dst, offset, size)
        try { origin.lockInterruptibly() }
        catch (_: InterruptedException) { throw InterruptedIOException("Playback interrupted") }
        try {
            if (position < count) return copy(position, dst, offset, size)
            direct?.let { return it.readNext(position, dst, offset, size) }
            return pull(dst, offset, size, background = false)
        } finally { origin.unlock() }
    }

    // MediaDataSource never drives the transfer. If playback stops filling,
    // let the caller fall back to its ordinary analysis path.
    fun analyze(position: Long, dst: ByteArray, offset: Int, size: Int, job: AnalysisJob): Int {
        if (size == 0) return 0
        if (position !in 0 until length) return -1
        synchronized(disk) {
            awaitPosition(position, job)
            if (position >= count) throw IOException("Playback read-ahead stopped")
            return copy(position, dst, offset, size)
        }
    }

    // Called under the disk monitor. Never pull data or delay playback.
    private fun awaitPosition(position: Long, job: AnalysisJob) {
        while (position >= count && filling) {
            job.check()
            try { disk.wait(100) } catch (_: InterruptedException) { throw InterruptedIOException() }
        }
        job.check()
    }

    fun awaitComplete(job: AnalysisJob): Boolean = synchronized(disk) {
        awaitPosition(length - 1, job)
        complete
    }

    // Main-thread policy, polled by the existing route watcher.
    fun fill(scope: CoroutineScope, allowed: () -> Boolean) {
        if (closed || complete || direct != null || failure != null || filling) return
        worker = scope.launch(Dispatchers.IO) {
            val scratch = ByteArray(65536)
            try {
                while (isActive && !closed && count < length && allowed()) {
                    origin.withLock {
                        if (!isActive || closed || direct != null || count == length || !allowed()) return@launch
                        pull(scratch, 0, scratch.size, background = true)
                    }
                }
            } catch (e: Exception) {
                // Let Media3 consume already received audio before its usual retry.
                failure = e as? IOException ?: IOException(e)
            } finally { synchronized(disk) { disk.notifyAll() } }
        }
    }

    // Called on the loading thread after cancelling the upstream call.
    fun finishReads() = origin.withLock { }

    override fun close() {
        synchronized(disk) {
            if (closed) return
            closed = true
            disk.notifyAll()
            file.close()
        }
    }

    companion object {
        fun create(directory: File, length: Long, read: (ByteArray, Int, Int) -> Int): SongSpool? {
            if (length !in 1..OfflineLibrary.MAX_BYTES || length > OfflineLibrary.stagingSpace(directory)) return null
            return try {
                val path = File.createTempFile("oh-playing-", ".tmp", directory)
                val file = RandomAccessFile(path, "rw")
                // No named cache entry survives a crash, logout or app update.
                if (path.delete()) SongSpool(file, length, read)
                else { file.close(); null }
            } catch (_: IOException) { null }
        }
    }
}

/** Each decoder gets an independent cursor. Only the player owns the file. */
internal fun SongSpool.decoderSource(job: AnalysisJob) = object : android.media.MediaDataSource() {
    override fun getSize() = length
    override fun readAt(position: Long, dst: ByteArray, offset: Int, size: Int) =
        analyze(position, dst, offset, size, job)
    override fun close() = Unit
}

/** Per-player ownership. A prepared next item can collect its normal prefix
 * but only a playing item can drain the rest or retain a file across a seek. */
internal class PlayingSong(private val directory: File) {
    @Volatile private var current: AudioEntry? = null
    private val ready = MutableStateFlow<String?>(null)
    val available = ready.asStateFlow()
    private var retained: SongSpool? = null
    private var binding: Any? = null
    @Volatile private var loading: AudioEntry? = null
    @Volatile private var fillScope: CoroutineScope? = null

    @Synchronized fun select(entry: AudioEntry?) {
        loading = null
        ready.value = entry?.takeIf { it.buffer?.complete == true }?.track?.id
        if (current === entry) return
        discard()
        current = entry
    }

    private fun discard() {
        retained?.let { file ->
            current?.takeIf { it.buffer === file }?.buffer = null
            file.close()
        }
        retained = null
        binding = null
    }

    fun update(scope: CoroutineScope, entry: AudioEntry, enabled: Boolean) {
        if (current !== entry) return
        ready.value = entry.track.id.takeIf { entry.buffer?.complete == true }
        fillScope = scope
        loading = entry.takeIf { enabled }
        if (enabled) entry.buffer?.fill(scope) { loading === entry }
    }

    // Let a slow connection start preparing the transition before this song ends.
    fun deferUpcoming(remainingMs: Long): Boolean =
        remainingMs > 30000 && current?.buffer?.filling == true && loading === current

    fun scan(id: String): SongSpool? {
        val entry = current ?: return null
        if (entry.track.id != id) return null
        return entry.buffer?.takeIf { it.complete || it.filling }
    }

    fun open(entry: AudioEntry, length: Long, read: (ByteArray, Int, Int) -> Int): SongSpool? =
        SongSpool.create(directory, length, read)?.also { spool ->
            entry.buffer = spool
            // If playback already authorized read-ahead before open() finished, start
            // filling immediately instead of waiting for the next 1-second poll tick.
            val scope = fillScope
            if (scope != null && loading === entry) spool.fill(scope) { loading === entry }
        }

    // A recovery creates a new Media3 data source and may choose a different
    // codec or network profile even though its queue entry has not changed.
    @Synchronized fun resume(entry: AudioEntry, source: Any): SongSpool? {
        if (current !== entry) return null
        val file = retained ?: return null
        if (binding !== source || entry.buffer !== file) {
            discard()
            return null
        }
        retained = null
        binding = null
        return file
    }

    @Synchronized fun release(entry: AudioEntry, source: Any, file: SongSpool) {
        if (current === entry && entry.buffer === file && file.complete) {
            discard()
            retained = file
            binding = source
        } else {
            if (entry.buffer === file) entry.buffer = null
            file.close()
        }
    }
}
