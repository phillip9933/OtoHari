package app.otohari.listening

import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.media.MediaDescription
import android.media.browse.MediaBrowser.MediaItem
import android.os.Bundle
import android.os.IBinder
import android.service.media.MediaBrowserService
import androidx.media3.session.MediaConstants
import app.otohari.core.QuickRow
import kotlinx.coroutines.*

/** Only verified Auto callers can browse or resolve the associated artwork handles. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AutoBrowser : MediaBrowserService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var bound = false
    private var limit = 4
    private val root = "otohari"
    private var owner: PlaybackService? = null
    private val changed: () -> Unit = {
        CarArtworkProvider.active = active()?.artwork
        notifyChildrenChanged(root)
    }
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val host = (binder as PlaybackService.Local).host
            owner = host
            CarArtworkProvider.active = host.catalog?.artwork
            // MediaBrowserService can publish its token only once. Keep that session
            // empty during sign-out, even if the phone starts a temporary session.
            if (sessionToken == null) setSessionToken(host.attachAuto(changed))
            scope.launch {
                try { host.restore() }
                catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { /* A later phone login refreshes the root. */ }
            }
        }

        override fun onServiceDisconnected(name: ComponentName) {
            CarArtworkProvider.active = null
            owner = null
        }
    }

    override fun onGetRoot(clientPackageName: String, clientUid: Int, rootHints: Bundle?): BrowserRoot? {
        if (!verifiedAuto(clientPackageName, clientUid) || !afterFirstUnlock()) return null
        if (!bound) {
            bound = bindService(PlaybackService.intent(this), connection, BIND_AUTO_CREATE)
            if (!bound) return null
        }
        limit = rootHints?.getInt(MediaConstants.EXTRAS_KEY_ROOT_CHILDREN_LIMIT, 4) ?: 4
        return BrowserRoot(root, null)
    }

    private fun describe(id: String, row: QuickRow) = MediaItem(MediaDescription.Builder()
        .setMediaId(id).setTitle(row.title.take(256)).setSubtitle(row.detail.take(256))
        .apply { if (row.hasCarArt) setIconUri(CarArtworkProvider.uri(packageName, id)) }.build(),
        if (row.folder != null) MediaItem.FLAG_BROWSABLE else MediaItem.FLAG_PLAYABLE)

    private fun active(): CarCatalog? = owner?.catalog

    override fun onLoadChildren(parentId: String, result: Result<MutableList<MediaItem>>) {
        val browser = active()
        if (browser == null) {
            result.sendResult(mutableListOf())
            return
        }
        result.detach()
        scope.launch {
            val rows = try {
                browser.children(parentId, root, limit).mapTo(mutableListOf()) { (id, row) -> describe(id, row) }
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { null }
            result.sendResult(rows?.takeIf { active() === browser })
        }
    }

    override fun onLoadItem(itemId: String, result: Result<MediaItem>) {
        result.sendResult(active()?.item(itemId)?.let { describe(itemId, it) })
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        stopSelf(startId)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        CarArtworkProvider.active = null
        scope.cancel()
        if (bound) unbindService(connection)
        owner?.detachAuto(changed)
        owner = null
        super.onDestroy()
    }
}
