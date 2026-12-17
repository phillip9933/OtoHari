package app.otohari.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.otohari.core.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** An explicit reposition, distinct from clock ticks and from a second seek to the same time. */
class PreviewSeek internal constructor(val position: Long)

data class PreviewState(val item: CatalogItem, val clips: List<PreviewClip> = emptyList(), val index: Int = 0,
                        val loading: Boolean = true, val failed: Boolean = false, val expired: Boolean = false,
                        val playing: Boolean = false, val position: Long = 0, val length: Long = 0,
                        val seek: PreviewSeek? = null)

/** An in-memory audition has no queue, media session, history listener or persistent media URL. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PreviewPlayer internal constructor(private val context: Context, private val session: DroppedNeedle.Session,
                                         private val scope: CoroutineScope, private val main: Player,
                                         private val beginPreview: () -> Boolean) {
    private val state = MutableStateFlow<PreviewState?>(null)
    val status = state.asStateFlow()
    private var engine: ExoPlayer? = null
    internal var volume = 1f
        set(value) {
            field = value
            engine?.volume = value
        }
    private var task: Job? = null
    private var ticker: Job? = null
    private var observation: Job? = null
    private var pick: WeeklyAlbum? = null

    fun open(item: CatalogItem, weekly: WeeklyAlbum? = null): Boolean {
        if (!beginPreview()) return false
        close()
        pick = weekly?.takeIf { it.group != null }
        loadClip(PreviewState(item))
        return true
    }

    fun select(index: Int) {
        val previous = state.value ?: return
        if (index !in previous.clips.indices && (index != 0 || previous.clips.isNotEmpty())) return
        if (index == previous.index) {
            if (previous.loading) return
            if (engine != null && !previous.failed) {
                seek(0f)
                if (!previous.playing) resume()
                return
            }
        }
        clearAudio()
        loadClip(PreviewState(previous.item, previous.clips, index))
    }

    private fun loadClip(start: PreviewState) {
        val index = start.index
        state.value = start
        task = scope.launch {
            try {
                val clips = start.clips.ifEmpty { session.previews(start.item) }
                ensureActive()
                state.value = start.copy(clips = clips, loading = clips.isNotEmpty())
                val clip = clips.getOrNull(index) ?: return@launch
                val bytes = session.previewBytes(clip)
                ensureActive()
                val audio = ExoPlayer.Builder(context, PlaybackSound.withDecoders(DefaultRenderersFactory(context))).build()
                audio.volume = volume
                engine = audio
                audio.setAudioAttributes(AudioAttributes.DEFAULT, true)
                audio.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) {
                        if (engine === audio) fail()
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (engine !== audio || playbackState != Player.STATE_READY || state.value?.loading != true) return
                        if (!audio.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO)) {
                            fail()
                            return
                        }
                        state.value = state.value?.copy(loading = false)
                        start(audio)
                    }

                    override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo,
                                                         newPosition: Player.PositionInfo, reason: Int) {
                        if (engine !== audio || reason != Player.DISCONTINUITY_REASON_SEEK) return
                        val current = state.value ?: return
                        val at = newPosition.positionMs.coerceIn(0L, current.length)
                        state.value = current.copy(position = at, seek = PreviewSeek(at))
                    }

                    override fun onEvents(player: Player, events: Player.Events) {
                        if (engine === audio) updatePosition(audio)
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (engine !== audio) return
                        ticker?.cancel()
                        if (!isPlaying) return
                        ticker = scope.launch {
                            while (isActive && engine === audio && audio.isPlaying) {
                                updatePosition(audio)
                                delay(150)
                            }
                        }
                        val album = pick ?: return
                        pick = null
                        observation = scope.launch {
                            try { session.reportSample(album) }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { /* Optional on older servers. */ }
                        }
                    }
                })
                val item = MediaItem.Builder().setUri("memory:///preview").build()
                val source = ProgressiveMediaSource.Factory { ByteArrayDataSource(bytes) }.createMediaSource(item)
                audio.setMediaSource(ClippingMediaSource.Builder(source).setEndPositionMs(30_000).build())
                audio.prepare()
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { if (isActive) state.value = start.copy(loading = false, expired = true) }
              catch (_: Exception) { if (isActive) fail() }
        }
    }

    private fun updatePosition(audio: Player) {
        val length = audio.duration.takeIf { it > 0 }?.coerceAtMost(30_000L) ?: 30_000L
        state.value = state.value?.copy(playing = audio.playWhenReady && audio.playbackState != Player.STATE_ENDED,
            position = audio.currentPosition.coerceIn(0L, length), length = length)
    }

    fun skip(step: Int) { state.value?.let { select(it.index + step) } }
    fun toggle() { if (state.value?.playing == true) pause() else resume() }
    fun pause() {
        if (state.value?.loading == true) { close(); return }
        engine?.pause()
    }
    fun resume() {
        val audio = engine ?: return
        if (state.value?.loading != false) return
        if (audio.playbackState == Player.STATE_ENDED || audio.currentPosition >= 30_000L) audio.seekTo(0)
        start(audio)
    }

    private fun start(audio: ExoPlayer) {
        // Request playback muted so a rejected start never silences the original queue.
        audio.volume = 0f
        audio.play()
        if (engine !== audio) return
        if (!audio.playWhenReady || audio.playerError != null) {
            fail()
            return
        }
        main.pause()
        audio.volume = volume
    }
    fun skipSeconds(seconds: Int) {
        val value = state.value ?: return
        if (value.length > 0) seek((value.position + seconds * 1000L).toFloat() / value.length)
    }
    fun seek(fraction: Float) {
        val value = state.value ?: return
        if (!value.loading && value.length > 0 && fraction.isFinite())
            engine?.seekTo((fraction.coerceIn(0f, 1f) * value.length).toLong())
    }

    private fun fail() {
        state.value = state.value?.copy(loading = false, failed = true, playing = false)
        clearAudio()
    }

    private fun clearAudio() {
        ticker?.cancel()
        ticker = null
        task?.cancel()
        task = null
        val old = engine
        engine = null
        old?.release()
    }

    fun close() {
        clearAudio()
        observation?.cancel()
        observation = null
        pick = null
        state.value = null
    }
}
