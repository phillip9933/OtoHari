package app.otohari.playback

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.Player
import app.otohari.core.DroppedNeedle
import app.otohari.core.Listen
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

/** Network receivers do not use the local transport rate. */
internal val Player.listeningSpeed: Float
    get() = if (deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE) 1f
        else playbackParameters.speed

/** Serialize stop before the next start, independent of rendering or the active TV tab. */
internal class ListenReporter(private val player: Player, session: DroppedNeedle.Session,
                              private val history: app.droppedneedle.mobile.OfflineListening?,
                              private val smartAdvance: () -> Boolean, private val duration: () -> Long,
                              private val current: () -> app.otohari.core.Track?) : Player.Listener {
    private val recorded = MutableStateFlow(0L)
    val historyRevision = recorded.asStateFlow()
    private val events = ListenBuffer()
    private val ready = Channel<Unit>(Channel.CONFLATED)

    private fun enqueue(event: Listen.Event) {
        events.add(event)
        ready.trySend(Unit)
    }
    private var listen: Listen? = null
    private val main = Handler(Looper.getMainLooper())
    private val heartbeat = Runnable { observe() }

    init {
        CoroutineScope(Dispatchers.IO).launch {
            for (signal in ready) while (true) {
                val event = events.next() ?: break
                if (history?.online() == false) continue
                try { if (session.report(event)) recorded.value++ } catch (_: IOException) { /* Never replay ambiguous submissions. */ }
            }
        }
        player.addListener(this)
    }

    override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
        val automatic = smartAdvance() || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        if (automatic || old.mediaItemIndex != new.mediaItemIndex) finish(old.positionMs, automatic)
    }

    override fun onEvents(player: Player, events: Player.Events) = observe()

    private fun observe() {
        main.removeCallbacks(heartbeat)
        if (player.playbackState == Player.STATE_ENDED) {
            finish(player.currentPosition, ended = true)
            return
        }
        // Retry prepares the same queue occurrence. Pause its listening clock until
        // audio resumes. A skip, replacement or release will still finish it.
        val audible = player.isPlaying && player.playerError == null &&
            (player.deviceInfo.playbackType == androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE ||
                !DecoderRecovery.missingAudio(player))
        if (listen == null && audible) {
            val track = current()?.takeIf { it.id == player.currentMediaItem?.mediaId } ?: return
            listen = Listen(track.id, history?.route(track))
        }
        listen?.sample(SystemClock.elapsedRealtime(), player.currentPosition, duration(), audible,
            speed = player.listeningSpeed)
            ?.let(::enqueue)
        if (audible) main.postDelayed(heartbeat, 5000)
    }

    fun finish(position: Long = player.currentPosition, ended: Boolean = false) {
        main.removeCallbacks(heartbeat)
        listen?.sample(SystemClock.elapsedRealtime(), position, 0, false, stop = true, ended = ended)
            ?.let { if (it.offlineRevision == null) enqueue(it) else history?.record(it) }
        listen = null
    }

    fun close() {
        player.removeListener(this)
        finish()
        ready.close()
    }
}

// Keep occurrence boundaries in order while the network worker is stalled.
// Consecutive heartbeats describe the same occurrence. Only its latest is useful.
internal class ListenBuffer {
    private val pending = ArrayDeque<Listen.Event>()
    @Synchronized fun next(): Listen.Event? = pending.removeFirstOrNull()
    @Synchronized fun add(event: Listen.Event) {
        if (pending.lastOrNull()?.kind == Listen.Kind.Progress && event.kind != Listen.Kind.Start)
            pending.removeLast()
        if (pending.size >= 64) {
            if (event.kind == Listen.Kind.Progress) return
            // Keep a stop whose start is already on the wire. Evict only a
            // complete unsent pair, preferring a skip to a counted listen.
            var oldest = -1
            for (end in 1 until pending.size) {
                if (pending[end].kind != Listen.Kind.Stop || pending[end - 1].kind != Listen.Kind.Start) continue
                if (oldest == -1) oldest = end
                if (pending[end].body.optBoolean("ignore_scrobble")) {
                    oldest = end
                    break
                }
            }
            if (oldest == -1) return
            pending.removeAt(oldest)
            pending.removeAt(oldest - 1)
        }
        pending.addLast(event)
    }
}
