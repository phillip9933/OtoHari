package app.otohari.listening

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.system.StructPollfd
import android.system.Os
import android.system.OsConstants
import app.otohari.core.Kind
import app.otohari.core.QuickRow
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.concurrent.Semaphore

internal val QuickRow.hasCarArt get() = selection != null || homePin?.kind == Kind.Album

/** Only the signed-in catalog owns the row map. Access it on its main dispatcher. */
internal class CarArtwork(private val scope: CoroutineScope, private val rows: CarRows,
                          private val thumbnail: suspend (QuickRow) -> Bitmap?) {
    suspend fun jpeg(id: String): ByteArray? {
        val row = rows[id]?.takeIf { it.hasCarArt } ?: return null
        val image = thumbnail(row) ?: return null
        if (image.width !in 1..160 || image.height !in 1..160) return null
        val bytes = withContext(Dispatchers.Default) {
            val output = ByteArrayOutputStream()
            if (image.compress(Bitmap.CompressFormat.JPEG, 85, output) && output.size() in 1..65536)
                output.toByteArray() else null
        }
        return bytes?.takeIf { scope.isActive && rows[id] === row }
    }

    fun stream(id: String, writer: ParcelFileDescriptor) = scope.launch(Dispatchers.Main) {
        try {
            withTimeout(10000) {
                if (CarArtworkProvider.active !== this@CarArtwork) return@withTimeout
                val bytes = jpeg(id) ?: return@withTimeout
                withContext(Dispatchers.IO) {
                    // Poll before each small write to this single-writer pipe so
                    // abandoned readers cannot block a worker, including on API 24.
                    val poll = arrayOf(StructPollfd().apply {
                        fd = writer.fileDescriptor
                        events = OsConstants.POLLOUT.toShort()
                    })
                    var offset = 0
                    while (offset < bytes.size) {
                        ensureActive()
                        if (Os.poll(poll, 50) == 0) continue
                        if (poll[0].revents.toInt() != OsConstants.POLLOUT ||
                            CarArtworkProvider.active !== this@CarArtwork) break
                        ensureActive()
                        val n = Os.write(writer.fileDescriptor, bytes, offset, minOf(4096, bytes.size - offset))
                        if (n <= 0) break
                        offset += n
                    }
                }
            }
        } catch (cancel: CancellationException) { throw cancel }
          catch (_: Exception) { /* A missing cover or closed reader ends the pipe. */ }
    }
}

/** Read-only. A URI identifies a live browse row, never a server URL, file or library ID. */
internal class CarArtworkProvider : ContentProvider() {
    companion object {
        @Volatile var active: CarArtwork? = null
        private val pending = Semaphore(24)
        private val handle = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}[.][1-9][0-9]{0,18}")
        fun uri(app: String, id: String): Uri =
            Uri.Builder().scheme("content").authority("$app.car-art").appendPath(id).build()

        fun resolve(app: String, uri: Uri): String? {
            if (uri.toString().length > 256) return null
            val id = uri.lastPathSegment ?: return null
            return id.takeIf { handle.matches(it) && uri == uri(app, it) }
        }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/jpeg"
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val app = checkNotNull(context)
        if (!app.verifiedAuto(callingPackage.orEmpty(), Binder.getCallingUid())) throw SecurityException()
        if (mode != "r") throw FileNotFoundException()
        val id = resolve(app.packageName, uri) ?: throw FileNotFoundException()
        val catalog = active ?: throw FileNotFoundException()
        if (!pending.tryAcquire()) throw FileNotFoundException()
        val pipe = try { ParcelFileDescriptor.createPipe() }
            catch (e: Exception) { pending.release(); throw FileNotFoundException() }
        catalog.stream(id, pipe[1]).invokeOnCompletion {
            try { pipe[1].close() } catch (_: java.io.IOException) { }
            finally { pending.release() }
        }
        return pipe[0]
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
