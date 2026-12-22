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
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.Locale
import javax.net.ssl.SSLException
import kotlin.math.abs
import kotlin.math.roundToLong

enum class SmartFadeKind {
    SmoothOverlap,
    SilenceTrim,
    BeatMatch,
    NoMatch,
    Waiting,
    Checking,
    Excluded,
    Failed
}

data class SmartFadeSummary(
    val kind: SmartFadeKind,
    val fromTitle: String,
    val fromArtist: String,
    val toTitle: String,
    val toArtist: String,
    val limitMs: Int,
    val overlapMs: Int = 0,
    val tailSilenceMs: Int = 0,
    val headSilenceMs: Int = 0,
    val tailSoftMs: Int = 0,
    val headSoftMs: Int = 0,
    val fadeOutMs: Int = 0,
    val fadeInMs: Int = 0,
    val tailGainDb: Double? = null,
    val headGainDb: Double? = null,
    val tailBins: List<Float> = emptyList(),
    val headBins: List<Float> = emptyList(),
    val binMs: Int = SmartFadePlan.BIN_MS,
    val detail: String? = null
) {
    val hasPlan: Boolean
        get() = kind == SmartFadeKind.SmoothOverlap || kind == SmartFadeKind.SilenceTrim || kind == SmartFadeKind.BeatMatch

    val headline: String
        get() = when (kind) {
            SmartFadeKind.BeatMatch -> "Beat-matched ${formatMs(overlapMs)} overlap"
            SmartFadeKind.SmoothOverlap -> buildString {
                append("${formatMs(overlapMs)} overlap")
                val trimmed = tailSilenceMs + headSilenceMs
                if (trimmed >= 200) append(" · trims ${formatMs(trimmed)} silence")
            }
            SmartFadeKind.SilenceTrim -> "Clean splice · trims ${formatMs(tailSilenceMs + headSilenceMs)} silence"
            SmartFadeKind.NoMatch -> "Clean cut · no soft edge or beat match"
            SmartFadeKind.Waiting -> detail ?: "Waiting to analyze tracks"
            SmartFadeKind.Checking -> "Analyzing both tracks…"
            SmartFadeKind.Excluded -> detail ?: "Preserved as-is"
            SmartFadeKind.Failed -> detail ?: "Couldn't analyze audio"
        }

    val explanation: String
        get() = when (kind) {
            SmartFadeKind.BeatMatch ->
                "Detected matching rhythmic pulses at the end of \"$fromTitle\" and start of \"$toTitle\". " +
                "Both tracks will overlap for ${formatMs(overlapMs)} in time with the beat."
            SmartFadeKind.SmoothOverlap -> buildString {
                append("Measured the outro of \"$fromTitle\" and intro of \"$toTitle\" and planned a ${formatMs(overlapMs)} crossfade")
                if (tailSilenceMs >= 200 && headSilenceMs >= 200) {
                    append(", trimming ${formatMs(tailSilenceMs)} of trailing silence and skipping ${formatMs(headSilenceMs)} of leading silence")
                } else if (tailSilenceMs >= 200) {
                    append(", trimming ${formatMs(tailSilenceMs)} of trailing silence")
                } else if (headSilenceMs >= 200) {
                    append(", skipping ${formatMs(headSilenceMs)} of leading silence")
                }
                append(". Outgoing tapers over ${formatMs(fadeOutMs)} while incoming enters over ${formatMs(fadeInMs)} with peak protection.")
            }
            SmartFadeKind.SilenceTrim ->
                "Both tracks start and end strongly without a soft outro or intro, so Smart Fade skips " +
                "${formatMs(tailSilenceMs + headSilenceMs)} of dead air with a ${overlapMs} ms micro-splice to avoid clicks."
            SmartFadeKind.NoMatch ->
                "Neither track has a quiet edge, trailing silence, or matching beat pattern, so OtoHari plays a clean gapless transition without cutting into the music."
            SmartFadeKind.Waiting ->
                detail ?: "Waiting for the current track to buffer before scanning the transition edges."
            SmartFadeKind.Checking ->
                "Decoding the outro of \"$fromTitle\" and intro of \"$toTitle\" to find the cleanest transition point."
            SmartFadeKind.Excluded ->
                detail ?: "Smart Fade is intentionally bypassed for this track pair."
            SmartFadeKind.Failed ->
                detail ?: "Smart Fade couldn't read enough audio from one of the tracks in time, so standard playback will continue cleanly."
        }

    companion object {
        fun formatMs(ms: Int): String = when {
            ms < 1000 -> "${ms} ms"
            ms % 1000 == 0 -> "${ms / 1000}s"
            else -> String.format(Locale.US, "%.1fs", ms / 1000.0)
        }
    }
}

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
    private val planSummary = MutableStateFlow<SmartFadeSummary?>(null)
    val summary = planSummary.asStateFlow()
    private var boundary: FadeBoundary? = null
    private var task: Job? = null
    private var analysis: List<AnalysisJob>? = null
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
            planSummary.value = if (next != null && reason != null) excludedSummary(next, reason) else null
            return false
        }
        if (boundary == next && main.duration > 0) return measured
        if (boundary != null) cancel()
        phase.value = InterfaceLabel.FadeWaiting
        planSummary.value = baseSummary(next, SmartFadeKind.Waiting, "Waiting for playback timeline before scanning edges.")
        // Media3 can start rendering before it publishes a duration. Do not
        // latch this pair as attempted until EVENT_TIMELINE_CHANGED supplies
        // the clock. No timer or network request is needed while we wait.
        if (main.duration <= 0) return false
        boundary = next
        task = scope.launch {
            try {
                prepare(next)
            } catch (cancel: CancellationException) { throw cancel }
              catch (error: Exception) {
                  if (boundary === next && planSummary.value?.kind != SmartFadeKind.Failed) {
                      planSummary.value = baseSummary(next, SmartFadeKind.Failed, diagnoseFailure(error))
                  }
              }
            finally {
                if (boundary === next) {
                    analysis = null
                    if (mixing) {
                        phase.value = null
                        planSummary.value = null
                    } else if (phase.value == InterfaceLabel.FadeChecking) {
                        phase.value = InterfaceLabel.FadeReadFailed
                        if (planSummary.value?.kind != SmartFadeKind.Failed) {
                            planSummary.value = baseSummary(next, SmartFadeKind.Failed, "Couldn't read enough audio from both tracks in time.")
                        }
                    } else if (phase.value != InterfaceLabel.FadeNoMatch) {
                        phase.value = InterfaceLabel.FadeMissed
                        if (planSummary.value?.kind != SmartFadeKind.Failed) {
                            planSummary.value = baseSummary(next, SmartFadeKind.Failed, "Transition wasn't ready in time before the track ended.")
                        }
                    }
                    val changed = mixing || measured
                    releaseDeck()
                    if (changed) refresh()
                }
            }
        }
        return false
    }

    private fun baseSummary(pair: FadeBoundary, kind: SmartFadeKind, detail: String? = null) = SmartFadeSummary(
        kind = kind,
        fromTitle = pair.from.track.title,
        fromArtist = pair.from.track.artist,
        toTitle = pair.to.track.title,
        toArtist = pair.to.track.artist,
        limitMs = pair.limit,
        detail = detail
    )

    private fun excludedSummary(pair: FadeBoundary, reason: InterfaceLabel): SmartFadeSummary {
        val detail = when (reason) {
            InterfaceLabel.FadeOrdered -> "Consecutive tracks from the same album keep their original gapless mastering."
            InterfaceLabel.FadeOverride -> "One of these songs has a per-song fade override in your fade settings."
            else -> "Smart Fade is skipped when tracks repeat back-to-back or fall outside duration limits."
        }
        return baseSummary(pair, SmartFadeKind.Excluded, detail)
    }

    private fun buildPlanSummary(
        pair: FadeBoundary,
        plan: SmartFadePlan,
        tailGainDb: Double?,
        headGainDb: Double?
    ): SmartFadeSummary {
        val kind = when {
            plan.overlapMs <= 0 -> SmartFadeKind.NoMatch
            plan.rhythmic -> SmartFadeKind.BeatMatch
            plan.overlapMs <= 50 && (plan.tail.silenceMs + plan.head.silenceMs) >= 200 -> SmartFadeKind.SilenceTrim
            else -> SmartFadeKind.SmoothOverlap
        }
        val tailRaw = plan.tail.rms
        val headRaw = plan.head.rms
        val tailScale = plan.tail.gain.toFloat()
        val headScale = plan.head.gain.toFloat()
        var ceiling = maxOf(plan.tail.body, plan.head.body, 0.02).toFloat()
        for (v in tailRaw) if (v.isFinite()) ceiling = maxOf(ceiling, v * tailScale)
        for (v in headRaw) if (v.isFinite()) ceiling = maxOf(ceiling, v * headScale)
        // Store tail in playback order (chronological, oldest -> end of song) and head in playback order (start -> inward).
        val tailBins = List(tailRaw.size) { i ->
            val v = tailRaw[tailRaw.size - 1 - i]
            if (v.isFinite()) ((v * tailScale) / ceiling).coerceIn(0f, 1f) else 0f
        }
        val headBins = List(headRaw.size) { i ->
            val v = headRaw[i]
            if (v.isFinite()) ((v * headScale) / ceiling).coerceIn(0f, 1f) else 0f
        }
        return SmartFadeSummary(
            kind = kind,
            fromTitle = pair.from.track.title,
            fromArtist = pair.from.track.artist,
            toTitle = pair.to.track.title,
            toArtist = pair.to.track.artist,
            limitMs = pair.limit,
            overlapMs = plan.overlapMs,
            tailSilenceMs = plan.tail.silenceMs,
            headSilenceMs = plan.head.silenceMs,
            tailSoftMs = plan.tail.softMs,
            headSoftMs = plan.head.softMs,
            fadeOutMs = plan.fadeOutMs,
            fadeInMs = plan.fadeInMs,
            tailGainDb = tailGainDb?.takeIf { it.isFinite() },
            headGainDb = headGainDb?.takeIf { it.isFinite() },
            tailBins = tailBins,
            headBins = headBins,
            binMs = SmartFadePlan.BIN_MS
        )
    }

    private fun diagnoseFailure(error: Throwable): String {
        val message = error.message ?: ""
        return when {
            error is SocketTimeoutException || error is InterruptedIOException || message.contains("Timed out", true) ->
                "Timed out while reading audio for edge analysis."
            error is UnknownHostException || error is ConnectException || error is SSLException ->
                "Couldn't reach the server to read the upcoming track."
            error is IllegalStateException ->
                "Offline or streaming quality changed before analysis could finish."
            message.contains("incomplete", true) ->
                "Decoded audio edge ended earlier than the container duration."
            message.contains("too short", true) || message.contains("limits", true) ->
                "Track duration is outside Smart Fade analysis limits."
            message.contains("layout", true) ->
                "Multi-channel or unsupported audio channel layout."
            message.contains("unavailable", true) ->
                "Audio stream excerpt was temporarily unavailable from the server."
            message.contains("No audio track", true) || message.contains("decoder", true) ->
                "Audio format couldn't be decoded for edge analysis."
            else ->
                "Couldn't read enough audio from both tracks to plan a crossfade."
        }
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

    private fun outgoingReadyLocally(pair: FadeBoundary): Boolean =
        downloads?.file(pair.from.track.id) != null || pair.from.buffer?.complete == true

    private suspend fun readBothEdges(pair: FadeBoundary): Pair<SmartFadeAudio.Edge, SmartFadeAudio.Edge> {
        var lastError: Exception? = null
        for (attempt in 0..1) {
            // Each AnalysisJob tracks one active HTTP call. Never let the second
            // reader replace the first reader's cancellation handle.
            val jobs = listOf(AnalysisJob(), AnalysisJob())
            analysis = jobs
            try {
                return coroutineScope {
                    val tailJob = async(Dispatchers.IO) { read(pair, true, jobs[0]) }
                    val headJob = async(Dispatchers.IO) { read(pair, false, jobs[1]) }
                    tailJob.await() to headJob.await()
                }
            } catch (cancel: CancellationException) {
                jobs.forEach { it.cancel() }
                throw cancel
            } catch (error: Exception) {
                jobs.forEach { it.cancel() }
                currentCoroutineContext().ensureActive()
                lastError = error
                val remaining = main.duration - main.currentPosition
                if (attempt == 0 && main.duration > 0 && remaining > maxOf(12_000L, pair.limit + 4_000L)) {
                    planSummary.value = baseSummary(pair, SmartFadeKind.Checking, "Retrying edge analysis…")
                    delay(2_000L)
                } else {
                    throw error
                }
            } finally {
                // A cancelled read may finish after a subsequent seek starts a new pair.
                if (analysis === jobs) analysis = null
            }
        }
        throw lastError ?: IllegalStateException("Smart Fade analysis failed.")
    }

    private suspend fun prepare(pair: FadeBoundary) {
        // Start scanning as soon as the outgoing track is downloaded or fully buffered,
        // or once within 48 s of the end, so Signal Path shows the plan early without
        // competing with initial streaming. Secondary deck creation still stays lazy.
        while (main.duration > 0 && main.duration - main.currentPosition > 48_000 && !outgoingReadyLocally(pair)) {
            delay(minOf(500L, pair.countdownMs(main.duration - main.currentPosition - 48_000, main.playbackParameters.speed)))
        }
        if (main.duration <= 0 || main.duration - main.currentPosition <= 1400) return
        phase.value = InterfaceLabel.FadeChecking
        planSummary.value = baseSummary(pair, SmartFadeKind.Checking)
        val (tail, head) = readBothEdges(pair)
        if (!pair.fits(tail.duration) || !pair.fits(head.duration)) {
            planSummary.value = baseSummary(pair, SmartFadeKind.Failed, "Track duration is outside Smart Fade analysis limits.")
            return
        }
        val snapshot = processor.frame ?: return
        val outgoing = snapshot.loudness(pair.from.track)
        val incoming = snapshot.loudness(pair.to.track)
        val predicted = incoming.factor(snapshot.mode)
        val rendered = processor.settings
        val plan = SmartFadePlan(
            SmartFadePlan.Edge(tail.duration, tail.rms, tail.peaks, outgoing.trackGain, rendered.scale),
            SmartFadePlan.Edge(head.duration, head.rms, head.peaks, incoming.trackGain, predicted),
            pair.limit)
        val summary = buildPlanSummary(pair, plan, outgoing.trackGain, incoming.trackGain)
        planSummary.value = summary
        val trigger = plan.tailEndMs - plan.overlapMs
        val span = (tail.duration - trigger).toInt()
        fun timely() = pair.inTime(main.duration, tail.duration - main.currentPosition, tail.duration, span)
        if (plan.overlapMs == 0) {
            phase.value = InterfaceLabel.FadeNoMatch
            return
        }
        if (trigger >= main.duration || !timely()) {
            planSummary.value = baseSummary(pair, SmartFadeKind.Failed, "Too close to the end of the track to cue the crossfade.")
            return
        }
        phase.value = InterfaceLabel.FadePrepared
        // Keep the secondary ExoPlayer lazy until 25 s before the crossfade trigger.
        while (main.duration > 0 && trigger - main.currentPosition > 25_000) {
            delay(pair.countdownMs(trigger - main.currentPosition - 25_000, main.playbackParameters.speed))
        }
        if (!timely() || !main.isPlaying) return

        val latestAtDeck = processor.settings
        val deckSettings = if (latestAtDeck.occurrence == rendered.occurrence) latestAtDeck else rendered
        val extra = PlaybackSound.GainProcessor().apply { settings = deckSettings }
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
        planSummary.value = null
        analysis?.forEach { it.cancel() }
        analysis = null
        task?.cancel()
        task = null
        releaseDeck()
    }
}
