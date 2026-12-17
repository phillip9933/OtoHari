package app.otohari.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.otohari.core.DroppedNeedle
import app.otohari.core.FadeProfile
import app.otohari.core.StreamQuality
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import kotlin.math.abs
import kotlin.math.roundToLong

/** Eligibility belongs to this exact pair of occurrences. An explicit zero override is still an override. */
internal data class FadeBoundary(val from: AudioEntry, val to: AudioEntry, val limit: Int,
                                 val quality: StreamQuality, val profile: FadeProfile) {
    // Queue entries can share IDs, even when they are distinct occurrences.
    fun matchesAdvance(old: Any?, next: Any?) = old === from && next === to

    fun eligible(joins: AlbumJoins): Boolean {
        if (limit <= 0 || from.track.id == to.track.id || joins.keepTail(from)) return false
        val guard = maxOf(profile.defaults.input, profile.defaults.output, 400)
        return listOf(from, to).all {
            val duration = it.track.durationSeconds ?: return false
            duration in (guard * .002)..3600.0 && it.track.id !in profile.songs
        }
    }

    // ExoPlayer reports media time. Leave at least half of the remaining wall time
    // for the next position check at fast playback speeds.
    fun countdownMs(until: Long, speed: Float): Long =
        (until / (2.0 * maxOf(1f, speed))).toLong().coerceIn(5, 500)

    // AudioTrack starts its media clock after the output buffer fills. Schedule
    // that wall-clock startup separately from the excerpt's muted media lead.
    fun startupMs(speed: Float): Long = (150 * speed.coerceIn(.5f, 2f)).toLong()

    fun overshootMs(speed: Float): Long = maxOf(80L, kotlin.math.ceil(50.0 * speed).toLong())

    // Anchor to decoded media time. Bound disagreement for estimated VBR timelines.
    fun matchesDuration(duration: Long, measured: Long) =
        duration > 0 && measured > 0 && abs(duration - measured) <= (measured / 100).coerceIn(100L, 500L)

    // Allow for already-rendered PCM. Never bring an audible manual outro back up.
    fun inTime(duration: Long, remaining: Long, measured: Long, overlap: Int) =
        matchesDuration(duration, measured) &&
            remaining > maxOf(profile.defaults.output, overlap) + 1000L
}

/** Main-thread owner. The only secondary audio is a bounded in-memory excerpt of the outgoing track.
 * The library engine remains the sole focus, media session, queue and reporting owner. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class SmartTransition(
    private val context: Context, private val scope: CoroutineScope, private val main: ExoPlayer,
    private val session: DroppedNeedle.Session, private val http: OkHttpClient,
    private val prefs: PlaybackPreferences, private val downloads: SavedMusic?,
    private val processor: PlaybackSound.GainProcessor, private val refresh: () -> Unit
) {
    private var boundary: FadeBoundary? = null
    private var task: Job? = null
    private var analysis: AnalysisJob? = null
    private var deck: ExoPlayer? = null
    private var measured = false
    private var mixing = false
    private val level = PlayerLevel(prefs.volume.value)
    init { main.volume = level.gain }

    fun updateVolume() {
        level.adjust(prefs.volume.value)
        applyMix()
    }

    private fun applyMix(mix: SmartFadePlan.Levels? = null) {
        if (mix != null) level.mix = mix
        if (mixing) deck?.volume = level.tail
        main.volume = level.head
    }

    var advancing = false
        private set

    // A routed player's listener batch can arrive after seekTo returns.
    // Keep the automatic advance visible to sleep, reporting and joins until
    // the engine has delivered that discontinuity to all three listeners.
    fun finishAdvance() { advancing = false }

    fun isAdvance(from: Any?, to: Any?): Boolean =
        advancing && boundary?.matchesAdvance(from, to) == true

    fun reconcile(from: AudioEntry?, to: AudioEntry?, album: AlbumJoins): Boolean {
        if (mixing) {
            if (advancing || from === boundary?.to && main.playWhenReady && main.playerError == null &&
                main.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) return false
            cancel()
        }
        val limit = prefs.smartFade.value
        val next = if (limit > 0 && from != null && to != null && main.isPlaying)
            FadeBoundary(from, to, limit, prefs.selected(), prefs.fades.value).takeIf { it.eligible(album) }
        else null
        if (boundary == next) return measured
        cancel()
        if (next == null) return false
        boundary = next
        task = scope.launch {
            try {
                prepare(next)
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { /* Unsupported format, network loss or decoder unavailable. */ }
            finally {
                if (boundary === next) {
                    analysis = null
                    val changed = mixing || measured
                    releaseDeck()
                    if (changed) refresh()
                }
            }
        }
        return false
    }

    private fun read(pair: FadeBoundary, tail: Boolean, job: AnalysisJob): SmartFadeAudio.Edge {
        job.check()
        val track = (if (tail) pair.from else pair.to).track
        val ms = (requireNotNull(track.durationSeconds) * 1000).roundToLong()
        // Extra outgoing bins are for the muted AudioTrack pre-roll, never more overlap.
        val window = if (tail) pair.limit + 200 else pair.limit
        val file = downloads?.file(track.id)
        if (file != null) return SmartFadeAudio.local(file, ms, tail, window, job)
        check(prefs.online && prefs.selected() == pair.quality)
        return SmartFadeAudio.online(session.stream(track, pair.quality), ms, tail, window, http, job)
    }

    private suspend fun prepare(pair: FadeBoundary) {
        // Avoid competing with initial buffering and holding a second decoder throughout a long track.
        while (main.duration > 0 && main.duration - main.currentPosition > 48_000) {
            delay(pair.countdownMs(main.duration - main.currentPosition - 48_000, main.playbackParameters.speed))
        }
        if (main.duration <= 0 || main.duration - main.currentPosition <= 1400) return
        val job = AnalysisJob()
        analysis = job
        val (tail, head) = withContext(Dispatchers.IO) {
            read(pair, true, job) to read(pair, false, job)
        }
        analysis = null
        val snapshot = processor.frame ?: return
        val outgoing = snapshot.loudness(pair.from.track)
        val incoming = snapshot.loudness(pair.to.track)
        val predicted = incoming.factor(snapshot.mode)
        val rendered = processor.settings
        val plan = SmartFadePlan(
            SmartFadePlan.Edge(tail.duration, tail.rms, tail.peaks, outgoing.trackGain, rendered.scale),
            SmartFadePlan.Edge(head.duration, head.rms, head.peaks, incoming.trackGain, predicted),
            pair.limit)
        val trigger = plan.tailEndMs - plan.overlapMs
        val span = (tail.duration - trigger).toInt()
        fun timely() = pair.inTime(main.duration, tail.duration - main.currentPosition, tail.duration, span)
        if (plan.overlapMs == 0 || trigger >= main.duration || !timely()) return

        val extra = PlaybackSound.GainProcessor().apply { settings = rendered }
        val player = ExoPlayer.Builder(context, PlaybackSound.renderers(context, extra))
            .setAudioAttributes(AudioAttributes.DEFAULT, false).build()
        deck = player
        if (main.audioSessionId > 0) player.audioSessionId = main.audioSessionId
        player.volume = 0f
        player.playbackParameters = main.playbackParameters
        val start = (tail.windowMs - span).toLong()
        val lead = minOf(start, 200L)
        val source = ProgressiveMediaSource.Factory { ByteArrayDataSource(tail.wave) }
            .createMediaSource(MediaItem.fromUri("memory:///transition.wav"))
        player.setMediaSource(source, start - lead)
        player.prepare()
        while (player.playbackState == Player.STATE_BUFFERING) {
            if (!timely()) return
            delay(25)
        }
        if (player.playbackState != Player.STATE_READY || !timely()) return
        measured = true
        refresh()
        while (true) {
            val until = trigger - main.currentPosition - lead - pair.startupMs(main.playbackParameters.speed)
            if (until <= 0) break
            delay(pair.countdownMs(until, main.playbackParameters.speed))
        }
        if (player.playbackState != Player.STATE_READY || !main.isPlaying || main.pauseAtEndOfMediaItems) return
        // Prime AudioTrack silently, leaving focus and queue ownership on the main player.
        // A decoder already rendering the next period must not re-level this excerpt.
        val latest = processor.settings
        if (latest.occurrence == rendered.occurrence) extra.settings = latest
        player.playbackParameters = main.playbackParameters
        player.play()
        val tolerance = pair.overshootMs(main.playbackParameters.speed)
        while (true) {
            val until = trigger - main.currentPosition
            if (!main.isPlaying || !player.playWhenReady || player.playerError != null ||
                until < -tolerance || until > lead + pair.startupMs(main.playbackParameters.speed) + tolerance) return
            if (until <= 0 && player.isPlaying && player.currentPosition >= start) break
            delay(minOf(5L, plan.mixDelay(0, main.playbackParameters.speed)))
        }
        val elapsed = player.currentPosition - start
        val index = main.nextMediaItemIndex
        if (elapsed > tolerance || elapsed >= plan.overlapMs || main.pauseAtEndOfMediaItems ||
            main.currentMediaItem?.localConfiguration?.tag !== pair.from || index < 0 ||
            main.getMediaItemAt(index).localConfiguration?.tag !== pair.to ||
            !pair.matchesDuration(main.duration, tail.duration)) return

        val handoff = plan.begin()
        mixing = true
        advancing = true
        applyMix(SmartFadePlan.Levels.OUTGOING_ONLY)
        main.seekTo(index, plan.headStartMs.toLong())
        currentCoroutineContext().ensureActive()
        if (main.currentMediaItem?.localConfiguration?.tag !== pair.to || !main.playWhenReady) return
        while (true) {
            val headMs = main.currentPosition - plan.headStartMs
            val current = processor.settings
            val headScale = if (current.occurrence == rendered.occurrence) predicted else current.scale
            val levels = handoff.blend(player.currentPosition - start, headMs,
                android.os.SystemClock.elapsedRealtime(), player.isPlaying, main.isPlaying,
                extra.settings.scale, headScale)
            if (levels === SmartFadePlan.Levels.INCOMING_ONLY) break
            applyMix(levels)
            delay(plan.mixDelay(player.currentPosition - start, main.playbackParameters.speed))
        }
    }

    private fun releaseDeck() {
        finishAdvance()
        measured = false
        val restore = mixing
        mixing = false
        deck?.release()
        deck = null
        if (restore) applyMix(SmartFadePlan.Levels.INCOMING_ONLY)
    }

    fun cancel() {
        boundary = null
        analysis?.cancel()
        analysis = null
        task?.cancel()
        task = null
        releaseDeck()
    }
}
