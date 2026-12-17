package app.otohari.playback

import app.otohari.core.*
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import okhttp3.Call
import okhttp3.Request

/** One low-priority transfer at a time. Never hold the library write lock while waiting for DN. */
internal class AheadTransfer(
    private val client: Call.Factory, private val disk: OfflineLibrary,
    private val request: suspend (Track, StreamQuality) -> Request,
    private val clock: () -> Long = { TimeUnit.NANOSECONDS.toMillis(System.nanoTime()) },
    private val wait: suspend (Long) -> Unit = { delay(it) }
) {
    suspend fun fetch(track: Track, profile: AheadProfile, room: Long, connected: () -> Boolean,
                      install: suspend (File, Long) -> Unit) = withContext(Dispatchers.IO) {
        val limit = minOf(room, OfflineLibrary.MAX_BYTES)
        if (limit <= 0 || profile.settings.count == 0) return@withContext
        var quality = profile.quality
        while (true) {
            ensureActive()
            if (!connected()) return@withContext
            val query = request(track, quality)
            ensureActive()
            if (!connected()) return@withContext
            val call = client.newCall(query)
            val cancellation = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                try { awaitCancellation() } finally { call.cancel() }
            }
            val retry = try {
                call.execute().use { response ->
                    if (response.code == 409 && quality.codec != Codec.Original) return@use true
                    if (response.code == 401) throw SessionExpired()
                    if (response.code == 403) throw DownloadDenied()
                    val body = response.body ?: throw IOException()
                    val type = response.header("Content-Type").orEmpty().substringBefore(';').trim().lowercase()
                    val size = body.contentLength()
                    if (response.code != 200 || response.header("Content-Range") != null ||
                        !response.header("Content-Encoding", "identity").equals("identity", true) ||
                        !(type.startsWith("audio/") || type in listOf("application/octet-stream", "application/ogg", "application/flac")) ||
                        !(size > 0 || size == -1L && quality.codec != Codec.Original)) throw IOException()
                    if (size > limit) throw DownloadLimit()
                    val file = disk.captureFile()
                    try {
                        val space = minOf(limit, OfflineLibrary.stagingSpace(file))
                        if (space < 1 || size > space) throw DownloadLimit()
                        val input = body.byteStream()
                        val buffer = ByteArray(32 * 1024)
                        val start = clock()
                        var checked = start
                        var bytes = 0L
                        file.outputStream().use { output ->
                            while (true) {
                                ensureActive()
                                val now = clock()
                                if (now - checked >= 250) {
                                    if (!connected()) return@withContext
                                    checked = now
                                }
                                val n = input.read(buffer)
                                if (n < 0) break
                                bytes += n
                                if (bytes > space || size > 0 && bytes > size) throw DownloadLimit()
                                output.write(buffer, 0, n)
                                val remaining = profile.settings.waitMillis(bytes, clock() - start)
                                if (remaining > 0) wait(remaining)
                            }
                            if (bytes == 0L || size > 0 && size != bytes) throw IOException()
                            output.fd.sync()
                        }
                        ensureActive()
                        if (connected()) install(file, bytes)
                    } finally { file.delete() }
                    false
                }
            } finally { cancellation.cancel() }
            if (!retry) break
            // Only an explicit conversion refusal permits a fresh grant and a single original retry.
            quality = StreamQuality()
        }
    }
}
