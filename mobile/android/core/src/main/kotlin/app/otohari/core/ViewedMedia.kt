package app.otohari.core

import java.io.*
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.json.JSONObject

enum class ViewedKind(val limits: List<Int>, val defaultMiB: Int, val maxItem: Int) {
    Artwork(listOf(0, 32, 64, 128, 256, 512, 1024, 2048, 4096), 64, 4 shl 20),
    Lyrics(listOf(0, 2, 8, 32), 8, 512 shl 10);

    internal fun accepts(bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > maxItem) return false
        if (this == Lyrics) return try {
            val row = JSONObject(bytes.decodeToString())
            row.opt("text") is String || row.optJSONArray("lines") != null
        } catch (_: Exception) { false }
        if (bytes.size < 12) return false
        val header = String(bytes, 0, 12, Charsets.ISO_8859_1)
        return header.startsWith("\u00ff\u00d8\u00ff") || header.startsWith("\u0089PNG\r\n\u001a\n") ||
            header.startsWith("GIF87a") || header.startsWith("GIF89a") ||
            (header.startsWith("RIFF") && header.endsWith("WEBP"))
    }
}

data class ViewedUsage(val limitMiB: Int, val bytes: Long, val count: Int)

/** One per remembered sign-in. Only disk operations serialize. A clear fences off outstanding requests. */
class ViewedMedia(
    private val root: File,
    private val readLimit: (ViewedKind) -> Int? = { null },
    private val saveLimit: (ViewedKind, Int?) -> Unit = { _, _ -> },
    private val now: () -> Long = { System.currentTimeMillis() / 1000 }
) {
    private val buckets = mutableMapOf<ViewedKind, Bucket>()
    internal val artistSync = kotlinx.coroutines.sync.Mutex()
    private var closed = false
    private class Bucket(var limit: Int) {
        var revision = 0L // Cache settings only. The write epoch can rotate during a large sync.
        var epoch = 0L
        var sequence = 0L
        // Keep tombstones for 404s too. Rotate the generation to bound this index.
        val completed = mutableMapOf<File, Long>()
        fun invalidate() { epoch++; completed.clear() }
        val sizes = LinkedHashMap<File, Long>(16, .75f, true)
        var total = 0L
        fun drop(file: File) {
            total -= sizes.remove(file) ?: 0L
            file.delete()
        }
        fun trim() {
            while (total > limit * 1048576L || sizes.size > 8192) drop(sizes.keys.first())
        }
    }
    private fun directory(kind: ViewedKind) = File(root, kind.name)
    private fun bucket(kind: ViewedKind) = buckets.getOrPut(kind) {
        val value = readLimit(kind)?.takeIf { it in kind.limits } ?: kind.defaultMiB
        val bucket = Bucket(value)
        val valid = Regex("[a-f0-9]{64}")
        directory(kind).listFiles()?.sortedBy { it.lastModified() }?.forEach { file ->
            val size = file.length()
            if (file.name.matches(valid) && size in 9L..(kind.maxItem + 16L)) {
                bucket.sizes[file] = size
                bucket.total += size
            } else file.delete()
        }
        bucket.trim()
        bucket
    }
    private suspend fun <T> disk(block: () -> T) = withContext(Dispatchers.IO) {
        synchronized(this@ViewedMedia) { ensureActive(); block() }
    }
    suspend fun usage(kind: ViewedKind) = disk {
        if (closed) return@disk ViewedUsage(0, 0, 0)
        val b = bucket(kind)
        b.sizes.keys.filterNot { it.isFile }.forEach(b::drop)
        ViewedUsage(b.limit, b.total, b.sizes.size)
    }
    suspend fun configure(kind: ViewedKind, limitMiB: Int, clear: Boolean = false) = disk {
        require(limitMiB in kind.limits)
        if (closed) return@disk
        val b = bucket(kind)
        if (b.limit != limitMiB) saveLimit(kind, limitMiB)
        b.revision++
        b.invalidate()
        b.limit = limitMiB
        if (clear || limitMiB == 0) {
            b.sizes.clear()
            b.total = 0
            if (!directory(kind).deleteRecursively()) throw IOException()
        } else b.trim()
    }
    suspend fun forget() = disk {
        closed = true
        buckets.clear()
        root.deleteRecursively()
        ViewedKind.entries.forEach { saveLimit(it, null) }
    }

    internal suspend fun artworkRevision(): Long? = disk {
        if (closed) null else bucket(ViewedKind.Artwork).takeIf { it.limit > 0 }?.revision
    }

    internal class Ticket(val kind: ViewedKind, val file: File, val epoch: Long, val sequence: Long, val data: ByteArray?,
                          val fresh: Boolean, val version: Long?)
    internal suspend fun lookup(kind: ViewedKind, key: String, refreshRevision: Long? = null, version: Long? = null): Ticket? = disk {
        if (closed) return@disk null
        val b = bucket(kind)
        if (b.limit == 0 || (refreshRevision != null && b.revision != refreshRevision)) return@disk null
        val name = MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        val file = File(directory(kind), name)
        val size = b.sizes[file]
        if (size != null && refreshRevision == null) try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                // The version is part of the cache key, stored alongside the fetch
                // timestamp so stale/offline reads can still find the last good copy.
                // The high bit distinguishes extended headers from older entries.
                val stamp = input.readLong()
                val stored = if (stamp < 0) input.readLong() else null
                val age = now() - (stamp and Long.MAX_VALUE)
                val bytes = ByteArray(size.toInt() - if (stored == null) 8 else 16)
                input.readFully(bytes)
                if (input.read() == -1 && kind.accepts(bytes)) {
                    file.setLastModified(System.currentTimeMillis())
                    return@disk Ticket(kind, file, b.epoch, ++b.sequence, bytes, age in 0L until 604800L && stored == version, version)
                }
            }
            b.drop(file)
        } catch (_: IOException) { b.drop(file) }
        Ticket(kind, file, b.epoch, ++b.sequence, null, false, version)
    }

    internal suspend fun store(ticket: Ticket, data: ByteArray?, permitted: () -> Boolean = { true }): Boolean = disk {
        val b = buckets[ticket.kind] ?: return@disk false
        if (closed || b.epoch != ticket.epoch || b.limit == 0 || !permitted()) return@disk false
        val file = ticket.file
        if ((b.completed[file] ?: 0L) >= ticket.sequence) return@disk false
        if (b.completed.size >= 8192) b.invalidate()
        b.completed[file] = ticket.sequence
        if (data == null) { b.drop(file); return@disk false }
        if (!ticket.kind.accepts(data)) return@disk false
        val dir = directory(ticket.kind)
        try {
            dir.mkdirs()
            val tmp = File.createTempFile("new", ".part", dir)
            try {
                DataOutputStream(tmp.outputStream().buffered()).use { out ->
                    out.writeLong(if (ticket.version != null) now() or Long.MIN_VALUE else now())
                    ticket.version?.let(out::writeLong)
                    out.write(data)
                }
                if (!permitted() || !tmp.renameTo(file)) return@disk false
                val size = data.size + if (ticket.version == null) 8L else 16L
                b.total += size - (b.sizes.put(file, size) ?: 0L)
                b.trim()
                true
            } finally { tmp.delete() }
        } catch (_: IOException) { false }
    }
}

internal suspend fun DroppedNeedle.Session.viewed(kind: ViewedKind, key: String, refresh: Boolean = false,
                                                 version: Long? = null, fetch: suspend () -> Reply): Reply {
    val cache = viewedMedia ?: return fetch()
    val ticket = cache.lookup(kind, key, version = version) ?: return fetch()
    val cached = ticket.data?.let { Reply(200, it) }
    if (cached != null && (offlineOnly || ticket.fresh && !refresh)) return cached
    // Explicit lyric refresh reports failures. The view retains its current lines.
    val fallback = cached.takeUnless { refresh && kind == ViewedKind.Lyrics }
    val response = try { fetch() } catch (error: IOException) {
        currentCoroutineContext().ensureActive()
        val unavailable = error is java.net.SocketException || error is java.net.SocketTimeoutException ||
            error is java.net.UnknownHostException || error is EOFException
        if (!unavailable || fallback == null) throw error
        return fallback
    }
    when (response.status) {
        200 -> cache.store(ticket, response.bytes)
        404 -> cache.store(ticket, null)
        in 500..599 -> if (fallback != null) return fallback
    }
    return response
}
