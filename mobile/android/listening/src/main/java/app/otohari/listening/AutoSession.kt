package app.otohari.listening

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.BitmapLoader
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * A bound car keeps the same browser token across logins. No callback or artwork
 * loader holds the previous library, and CarRows handles expire on sign-out.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AutoSession(private val active: () -> CarCatalog?) : MediaSession.Callback, BitmapLoader {
    val empty: SimpleBasePlayer by lazy {
        object : SimpleBasePlayer(Looper.getMainLooper()) {
            override fun getState() = State.Builder().build()
        }
    }

    fun create(context: Context) = MediaSession.Builder(context, active()?.transport ?: empty)
        .setSessionActivity(PlayerLaunch.mediaIntent(context)).setCallback(this).setBitmapLoader(this).build()

    override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo) =
        active()?.onConnect(session, controller) ?: MediaSession.ConnectionResult.reject()

    override fun onMediaButtonEvent(session: MediaSession, controllerInfo: MediaSession.ControllerInfo, intent: Intent) =
        active()?.onMediaButtonEvent(session, controllerInfo, intent) ?: false

    override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                 customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> =
        active()?.onCustomCommand(session, controller, customCommand, args)
            ?: Futures.immediateFuture(SessionResult(SessionResult.RESULT_ERROR_SESSION_AUTHENTICATION_EXPIRED))

    override fun onAddMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>):
        ListenableFuture<List<MediaItem>> = Futures.immediateFailedFuture(SecurityException("Queue edits unavailable"))

    override fun onSetMediaItems(session: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: List<MediaItem>,
                                 startIndex: Int, startPositionMs: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
        active()?.onSetMediaItems(session, controller, mediaItems, startIndex, startPositionMs)
            ?: Futures.immediateFailedFuture(SecurityException("Sign in required"))

    override fun supportsMimeType(mimeType: String) = active()?.bitmapLoader?.supportsMimeType(mimeType) == true
    override fun loadBitmapFromMetadata(metadata: MediaMetadata) = active()?.bitmapLoader?.loadBitmapFromMetadata(metadata)
    override fun loadBitmap(uri: Uri): ListenableFuture<Bitmap> = active()?.bitmapLoader?.loadBitmap(uri)
        ?: Futures.immediateFailedFuture(SecurityException("Sign in required"))
    override fun decodeBitmap(data: ByteArray): ListenableFuture<Bitmap> = active()?.bitmapLoader?.decodeBitmap(data)
        ?: Futures.immediateFailedFuture(SecurityException("Sign in required"))
}
