package app.otohari.playback

import androidx.media3.common.C
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

/** Extend only the current stream after audio starts. Faster startup and seek
 * recovery thresholds (1s/2s vs Media3's 2.5s/5s) keep modern devices snappy
 * while Media3 still owns starvation recovery and ordinary queue loading. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class MusicLoadControl(lowMemory: Boolean) : DefaultLoadControl(
    DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
    DEFAULT_MIN_BUFFER_MS,
    DEFAULT_MAX_BUFFER_MS,
    1_000,
    2_000,
    C.LENGTH_UNSET,
    DEFAULT_PRIORITIZE_TIME_OVER_SIZE_THRESHOLDS,
    DEFAULT_BACK_BUFFER_DURATION_MS,
    DEFAULT_RETAIN_BACK_BUFFER_FROM_KEYFRAME,
) {
    private val limit = budget(Runtime.getRuntime().maxMemory(), lowMemory)
    @Volatile var extend = false

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        if (super.shouldContinueLoading(parameters)) return true
        // Media3 reports playback relative to the period being loaded. Future
        // periods start negative, even for a queue containing duplicate IDs.
        return extend && parameters.playWhenReady && !parameters.rebuffering &&
            parameters.playbackPositionUs >= 0 && parameters.bufferedDurationUs < 300_000_000L &&
            allocator.totalBytesAllocated < limit
    }

    companion object {
        // Leave space for the artwork cache, codecs and the standby fade deck.
        fun budget(heap: Long, lowMemory: Boolean): Int = if (lowMemory) DEFAULT_AUDIO_BUFFER_SIZE
            else (heap / 8).coerceIn(DEFAULT_AUDIO_BUFFER_SIZE.toLong(), 48L * 1024 * 1024).toInt()
    }
}
