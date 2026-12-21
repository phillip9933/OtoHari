package app.otohari.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import app.otohari.core.Codec
import app.otohari.core.InterfaceLabel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    fun eligible(joins: AlbumJoins) = exclusion(joins) == null

    fun exclusion(joins: AlbumJoins): InterfaceLabel? {
        if (joins.keepTail(from)) return InterfaceLabel.FadeOrdered
        if (from.track.id in profile.songs || to.track.id in profile.songs) return InterfaceLabel.FadeOverride
        if (limit <= 0 || from.track.id == to.track.id) return InterfaceLabel.FadeUnsupported
        val valid = listOf(from, to).all { entry ->
            val duration = entry.track.durationSeconds
            when {
                duration != null -> duration in (minimumMs / 1000.0)..3600.0
                entry.mappedDurationMs > 0 -> fits(entry.mappedDurationMs)
                // The extractor can supply a missing duration on seekable
                // originals. A live conversion needs a known timeline.
                else -> quality.codec == Codec.Original
            }
        }
        return if (valid) null else InterfaceLabel.FadeUnsupported
    }

    private val minimumMs get() = maxOf(profile.defaults.input, profile.defaults.output, 400) * 2L
    fun fits(ms: Long) = ms in minimumMs..3_600_000L
    fun durationMs(entry: AudioEntry) = entry.track.durationSeconds?.let { (it * 1000).roundToLong() }
        ?: entry.mappedDurationMs.coerceAtLeast(0L)

    // ExoPlayer reports media time. Leave at least half of the remaining wall time
    // for the next position check at fast playback speeds.
    fun countdownMs(until: Long, speed: Float): Long =
        (until / (2.0 * maxOf(1f, speed))).toLong().coerceIn(5, 500)

    // AudioTrack starts its media clock after the output buffer fills. Schedule
    // that wall-clock startup separately from the excerpt's muted media lead.
    fun startupMs(speed: Float): Long = (150 * speed.coerceIn(.5f, 2f)).toLong()

    fun overshootMs(speed: Float): Long = maxOf(80L, kotlin.math.ceil(50.0 * speed).toLong())

    // Leave room to find the music beyond a silent edge. The overlap
    // stays bounded by the selected limit and the scan never exceeds 12 s.
    fun analysisWindowMs(tail: Boolean): Int {
        if (limit <= 0) return 0
        val scan = (limit + 2000).coerceIn(6000, 12000)
        return if (tail) scan + 200 else scan
    }

    // Anchor to decoded media time. Bound disagreement for estimated VBR timelines.
    fun matchesDuration(duration: Long, measured: Long) =
        duration > 0 && measured > 0 && abs(duration - measured) <= (measured / 100).coerceIn(100L, 500L)

    // Allow for already-rendered PCM. Never bring an audible manual outro back up.
    fun inTime(duration: Long, remaining: Long, measured: Long, overlap: Int) =
        matchesDuration(duration, measured) &&
            remaining > maxOf(profile.defaults.output, overlap) + 1000L
}

// Unlike waveform analysis, a fade cannot wait for a distant tail to arrive.
// Use only a finished file belonging to this occurrence. The normal range
// path can still recover if a seek retires the file during the scan.
internal inline fun <T> AudioEntry.fadeAudio(
    job: AnalysisJob, buffered: (SongSpool) -> T, network: () -> T
): T {
    job.check()
    val file = buffer
    if (file != null && file.complete && !converted && compatibility == null) {
        try {
            val result = buffered(file)
            job.check()
            if (buffer === file && file.complete) return result
        } catch (_: java.io.IOException) {
            // A decoder can lose the temporary file between readAt calls.
        }
    }
    job.check()
    return network()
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
    private val phase = MutableStateFlow<InterfaceLabel?>(null)
    val status = phase.asStateFlow()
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
            FadeBoundary(from, to, limit, prefs.selected(), prefs.fades.value)
        else null
        val reason = next?.exclusion(album)
        if (next == null || reason != null) {
            if (boundary != null) cancel()
            phase.value = reason
            return false
        }
        if (boundary == next && main.duration > 0) return measured
        if (boundary != null) cancel()
        phase.value = InterfaceLabel.FadeWaiting
        // Media3 can start rendering before it publishes a duration. Do not
        // latch this pair as attempted until EVENT_TIMELINE_CHANGED supplies
        // the clock. No timer or network request is needed while we wait.
        if (main.duration <= 0) return false
        boundary = next
        task = scope.launch {
            try {
                prepare(next)
            } catch (cancel: CancellationException) { throw cancel }
              catch (_: Exception) { /* Unsupported format, network loss or decoder unavailable. */ }
            finally {
                if (boundary === next) {
                    analysis = null
                    if (mixing) phase.value = null
                    else if (phase.value == InterfaceLabel.FadeChecking) phase.value = InterfaceLabel.FadeReadFailed
                    else if (phase.value != InterfaceLabel.FadeNoMatch) phase.value = InterfaceLabel.FadeMissed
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
        val entry = if (tail) pair.from else pair.to
        val track = entry.track
        val ms = pair.durationMs(entry)
        // Extra outgoing bins are for the muted AudioTrack pre-roll, never more overlap.
        val window = pair.analysisWindowMs(tail)
        val file = downloads?.file(track.id)
        if (file != null) return SmartFadeAudio.local(file, ms, tail, window, job)
        return entry.fadeAudio(job, buffered = { song ->
            SmartFadeAudio.decode(song.decoderSource(job), ms, tail, false, window, job)
        }, network = {
            check(prefs.online && prefs.selected() == pair.quality)
            check(ms > 0 || pair.quality.codec == Codec.Original)
            SmartFadeAudio.online(session.stream(track, pair.quality), ms, tail, window, http, job)
        })
    }

    private suspend fun prepare(pair: FadeBoundary) {
        // Avoid competing with initial buffering and holding a second decoder throughout a long track.
        while (main.duration > 0 && main.duration - main.currentPosition > 48_000) {
            delay(pair.countdownMs(main.duration - main.currentPosition - 48_000, main.playbackParameters.speed))
        }
        if (main.duration <= 0 || main.duration - main.currentPosition <= 1400) return
        phase.value = InterfaceLabel.FadeChecking
        val job = AnalysisJob()
        analysis = job
        val (tail, head) = withContext(Dispatchers.IO) {
            read(pair, true, job) to read(pair, false, job)
        }
        analysis = null
        if (!pair.fits(tail.duration) || !pair.fits(head.duration)) return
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
        if (plan.overlapMs == 0) {
            phase.value = InterfaceLabel.FadeNoMatch
            return
        }
        phase.value = InterfaceLabel.FadeWaiting
        if (trigger >= main.duration || !timely()) return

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
        phase.value = InterfaceLabel.FadePrepared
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
        if (!plan.canStart(elapsed, tolerance) || main.pauseAtEndOfMediaItems ||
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
        phase.value = null
        analysis?.cancel()
        analysis = null
        task?.cancel()
        task = null
        releaseDeck()
    }
}
