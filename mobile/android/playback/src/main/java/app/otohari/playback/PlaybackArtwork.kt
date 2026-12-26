package app.otohari.playback

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.BitmapLoader
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Session-scoped artwork for platform controls. Never open a URI supplied by a media controller. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PlaybackArtwork(
    private val scope: CoroutineScope,
    private val authority: String?,
    private val current: () -> String?,
    private val read: suspend (String) -> ByteArray?,
) : BitmapLoader {
    private val nonce = UUID.randomUUID().toString()
    private val fallbackBase = Uri.Builder().scheme("otohari-cover").authority(nonce).build()
    private val handleLock = Any()
    private var nextHandle = 0L
    private val idToHandle = HashMap<String, String>()
    private val handleToId = HashMap<String, String>()
    private val mutex = Mutex()
    private val misses = ArtworkMisses()
    private var cached: Pair<String, Bitmap>? = null

    fun address(id: String): Uri? {
        if (id.isBlank()) return null
        val auth = authority?.takeIf { it.isNotBlank() }
        if (auth == null) return fallbackBase.buildUpon().appendPath(id).build()
        val handle = synchronized(handleLock) {
            idToHandle.getOrPut(id) {
                val created = "$nonce.${++nextHandle}"
                handleToId[created] = id
                created
            }
        }
        return Uri.Builder().scheme("content").authority(auth).appendPath("now").appendPath(handle).build()
    }

    suspend fun currentBitmapForHandle(handle: String): Bitmap? {
        val id = synchronized(handleLock) { handleToId[handle] } ?: return null
        return currentBitmap(id)
    }

    override fun supportsMimeType(mimeType: String) = Util.isBitmapFactorySupportedMimeType(mimeType)

    override fun loadBitmapFromMetadata(metadata: MediaMetadata): ListenableFuture<Bitmap>? =
        metadata.artworkUri?.let { load(it, metadata.artworkData) } ?: metadata.artworkData?.let(::decodeBitmap)

    override fun loadBitmap(uri: Uri) = load(uri, null)
    override fun decodeBitmap(data: ByteArray) = request { decodeArtwork(data) }

    private fun load(uri: Uri, inline: ByteArray?) = request {
        val id = current() ?: return@request null
        if (uri != address(id)) return@request null
        currentBitmap(id, inline)
    }

    // The visible player and system controls share the same authenticated, album-scoped read.
    suspend fun currentBitmap(id: String, inline: ByteArray? = null): Bitmap? {
        if (id.isBlank()) return null
        return mutex.withLock {
            if (current() != id) return@withLock null
            cached?.takeIf { it.first == id }?.let { return@withLock it.second }
            // MediaSession may request the same missing thumbnail on every progress tick.
            if (misses.recent(id) && inline == null) return@withLock null
            val data = try { if (misses.recent(id)) null else read(id) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            val bitmap = decodeArtwork(data) ?: decodeArtwork(inline)
            if (current() != id) return@withLock null
            if (bitmap != null) {
                cached = id to bitmap
                misses.clear()
            } else if (!misses.recent(id)) misses.record(id)
            bitmap
        }
    }

    private fun request(block: suspend () -> Bitmap?): ListenableFuture<Bitmap> {
        val future = SettableFuture.create<Bitmap>()
        val job = scope.launch {
            try {
                val image = block() ?: throw IOException("No artwork")
                ensureActive()
                future.set(image)
            } catch (cancel: CancellationException) { throw cancel }
              catch (e: Exception) { future.setException(e) }
        }
        job.invokeOnCompletion { if (it != null) future.cancel(false) }
        future.addListener({ if (future.isCancelled) job.cancel() }, { it.run() })
        return future
    }

}

internal suspend fun decodeArtwork(data: ByteArray?, maxEdge: Int = 512): Bitmap? = withContext(Dispatchers.Default) {
    if (data == null || data.size !in 1..2097152) return@withContext null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    if (options.outWidth !in 1..2048 || options.outHeight !in 1..2048) return@withContext null
    options.inJustDecodeBounds = false
    options.inSampleSize = 1
    while (maxOf(options.outWidth, options.outHeight) > maxEdge * options.inSampleSize)
        options.inSampleSize *= 2
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
}

/** Only the current artwork can be suppressed. Never store failures on disk. */
internal class ArtworkMisses(private val clock: () -> Long = System::nanoTime) {
    private var id: String? = null
    private var missedAt = 0L

    fun record(key: String) {
        id = key
        missedAt = clock()
    }

    fun clear() { id = null }

    fun recent(key: String) = key == id && clock() - missedAt < 10_000_000_000L
}
