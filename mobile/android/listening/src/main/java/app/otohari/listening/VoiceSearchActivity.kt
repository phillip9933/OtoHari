package app.otohari.listening

import android.app.Activity
import android.app.SearchManager
import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.provider.MediaStore
import kotlinx.coroutines.*

/** Signature-protected system play requests go through the same resolver as Android Auto. */
internal class VoiceSearchActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val connected = CompletableDeferred<PlaybackService>()
    private var bound = false
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            connected.complete((binder as PlaybackService.Local).host)
        }
        override fun onServiceDisconnected(name: ComponentName) { finish() }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val query = intent.getStringExtra(SearchManager.QUERY).orEmpty()
        if (state != null || intent.action != MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH ||
            query.length > 128 || query.any { it.isISOControl() }) {
            finish()
            return
        }
        bound = bindService(PlaybackService.intent(this), connection, BIND_AUTO_CREATE)
        if (!bound) { finish(); return }
        scope.launch {
            try {
                withTimeoutOrNull(15_000) {
                    val service = connected.await()
                    service.restore()
                    service.catalog?.playVoice(query)
                }
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { /* Never fall through to the previous queue on a failed search. */ }
            finally { finish() }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        if (bound) unbindService(connection)
        super.onDestroy()
    }
}
