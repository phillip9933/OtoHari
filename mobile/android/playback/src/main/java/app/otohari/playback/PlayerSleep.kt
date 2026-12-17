package app.otohari.playback

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import app.otohari.core.SleepTimer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlayerSleep internal constructor(private val engine: Player, private val local: ExoPlayer,
                                       private val speakers: SpeakerRoute?, private val scope: CoroutineScope,
                                       private val smartAdvance: () -> Boolean, private val pausePlayback: () -> Unit,
                                       private val moreAtEnd: () -> Boolean) {
    private var continuing = false
    private val timer = SleepTimer()
    private var alarm: Job? = null
    private val status = MutableStateFlow<String?>(null)
    val label = status.asStateFlow()
    private val remaining = MutableStateFlow(0)
    val remainingTracks = remaining.asStateFlow()

    init {
        engine.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                if (timer.tracks == 0) return
                val automatic = continuing || smartAdvance() || reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ||
                    reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                continuing = false
                if (timer.transition(automatic)) pausePlayback()
                update()
            }

            override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
                // The alarm coroutine uses uptime and can still be asleep when focus
                // returns. An interrupted song wasn't playing at the deadline.
                if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) check(playing = false)
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM &&
                    timer.tracks == 1) cancel()
                else check()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED && timer.tracks > 0) {
                    if (timer.tracks > 1 && moreAtEnd()) { continuing = true; return }
                    if (timer.tracks == 1) pausePlayback()
                    cancel()
                }
            }
        })
    }

    fun start(count: Int, minutes: Boolean, finish: Boolean) {
        if (engine.currentMediaItem == null) return
        continuing = false
        if (minutes) timer.minutes(count, finish, SystemClock.elapsedRealtime()) else timer.afterTracks(count)
        alarm?.cancel()
        update()
        if (minutes) alarm = scope.launch {
            while (isActive) {
                val remaining = (timer.deadline ?: break) - SystemClock.elapsedRealtime()
                if (remaining > 0) delay(minOf(remaining, 15000L))
                check()
            }
        }
    }

    internal fun repeatedOnSpeaker() {
        if (timer.tracks == 0) return
        if (timer.transition(true)) pausePlayback()
        update()
    }

    internal fun abandonBoundary() {
        if (continuing) cancel()
    }

    fun cancel() {
        continuing = false
        alarm?.cancel()
        timer.cancel()
        update()
    }

    private fun check(playing: Boolean = engine.isPlaying) {
        if (timer.deadline == null) return
        val pause = timer.check(SystemClock.elapsedRealtime(), playing)
        update()
        if (pause) pausePlayback()
    }

    private fun update() {
        remaining.value = timer.tracks
        status.value = timer.label(SystemClock.elapsedRealtime())
        if (local.pauseAtEndOfMediaItems != (timer.tracks == 1))
            local.pauseAtEndOfMediaItems = timer.tracks == 1
        speakers?.pauseAtEnd(timer.tracks == 1)
    }
}
