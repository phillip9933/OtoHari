package app.otohari.listening

import android.Manifest
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.graphics.Bitmap
import android.net.Uri
import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import app.otohari.core.Kind
import app.otohari.core.QuickRow
import app.otohari.core.isCollection
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.Semaphore
import kotlinx.coroutines.*

internal val QuickRow.hasCarArt get() = selection != null || art.parts.isNotEmpty() ||
    homePin?.let { it.kind == Kind.Album || it.kind == Kind.Artist || it.isCollection } == true

/** Only the signed-in catalog owns the row map. Access it on its main dispatcher. */
internal class CarArtwork(private val scope: CoroutineScope, private val rows: CarRows,
                          private val thumbnail: suspend (QuickRow) -> Bitmap?) {
    // The provider enters on a Binder thread. Even a lookup mutates the access-ordered row map.
    // Retain the caller's timeout while hopping to the catalog dispatcher.
    suspend fun jpeg(id: String): ByteArray? = withContext(scope.coroutineContext.minusKey(Job)) {
        if (!scope.isActive) return@withContext null
        val row = rows[id]?.takeIf { it.hasCarArt } ?: return@withContext null
        val image = thumbnail(row) ?: return@withContext null
        if (image.width !in 1..160 || image.height !in 1..160) return@withContext null
        val bytes = withContext(Dispatchers.Default) {
            val output = ByteArrayOutputStream()
            if (image.compress(Bitmap.CompressFormat.JPEG, 85, output) && output.size() in 1..65536)
                output.toByteArray() else null
        }
        bytes?.takeIf { scope.isActive && rows[id] === row }
    }
}

/** Session-scoped Now Playing artwork for Android Auto side-by-side and system hosts. */
internal class NowPlayingArtwork(
    private val scope: CoroutineScope,
    private val bitmap: suspend (String) -> Bitmap?,
) {
    suspend fun jpeg(handle: String): ByteArray? {
        if (!scope.isActive) return null
        val image = bitmap(handle) ?: return null
        if (image.width !in 1..512 || image.height !in 1..512) return null
        val bytes = withContext(Dispatchers.Default) {
            val output = ByteArrayOutputStream()
            if (image.compress(Bitmap.CompressFormat.JPEG, 88, output) && output.size() in 1..524_288)
                output.toByteArray() else null
        }
        return bytes?.takeIf { scope.isActive }
    }
}

/** Read-only. A URI identifies a live browse row or current track handle, never a server URL, file or library ID. */
internal class CarArtworkProvider : ContentProvider() {
    companion object {
        @Volatile var active: CarArtwork? = null
        @Volatile var nowPlaying: NowPlayingArtwork? = null
        private val pending = Semaphore(24)
        private val handle = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}[.][1-9][0-9]{0,18}")

        fun uri(app: String, id: String): Uri =
            Uri.Builder().scheme("content").authority("$app.car-art").appendPath(id).build()

        fun nowPlayingUri(app: String, id: String): Uri =
            Uri.Builder().scheme("content").authority("$app.car-art").appendPath("now").appendPath(id).build()

        fun resolve(app: String, uri: Uri): String? {
            if (uri.toString().length > 256) return null
            val id = uri.lastPathSegment ?: return null
            return id.takeIf { handle.matches(it) && uri == uri(app, it) }
        }

        fun resolveNowPlaying(app: String, uri: Uri): String? {
            if (uri.toString().length > 256) return null
            val segments = uri.pathSegments
            if (segments.size != 2 || segments[0] != "now") return null
            val id = segments[1]
            return id.takeIf { handle.matches(it) && uri == nowPlayingUri(app, it) }
        }

        internal fun allowedCaller(app: Context, callingPackage: String?, uid: Int): Boolean {
            if (app.checkCallingPermission(Manifest.permission.MEDIA_CONTENT_CONTROL) == PackageManager.PERMISSION_GRANTED)
                return true
            if (!callingPackage.isNullOrEmpty() && app.verifiedAuto(callingPackage, uid)) return true
            val packages = app.packageManager.getPackagesForUid(uid) ?: return false
            return packages.any { app.verifiedAuto(it, uid) }
        }
    }

    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val app = checkNotNull(context)
        if (!allowedCaller(app, callingPackage, Binder.getCallingUid())) throw SecurityException()
        if (mode != "r") throw FileNotFoundException()
        val nowHandle = resolveNowPlaying(app.packageName, uri)
        val rowHandle = if (nowHandle == null) resolve(app.packageName, uri) else null
        if (nowHandle == null && rowHandle == null) throw FileNotFoundException()
        if (!pending.tryAcquire()) throw FileNotFoundException()
        try {
            val bytes = runBlocking {
                withTimeoutOrNull(10_000) {
                    if (nowHandle != null) nowPlaying?.jpeg(nowHandle)
                    else active?.jpeg(requireNotNull(rowHandle))
                }
            } ?: throw FileNotFoundException()
            return seekableDescriptor(app, bytes)
        } finally {
            pending.release()
        }
    }

    // Car hosts decode through ImageDecoder/Glide and may seek on the file descriptor.
    private fun seekableDescriptor(app: Context, bytes: ByteArray): ParcelFileDescriptor {
        val temp = try {
            File.createTempFile("car-art-", ".jpg", app.cacheDir)
        } catch (_: IOException) {
            throw FileNotFoundException()
        }
        try {
            temp.writeBytes(bytes)
            return ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (_: IOException) {
            throw FileNotFoundException()
        } finally {
            temp.delete()
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
}
