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
import app.otohari.core.Loudness
import app.otohari.core.ReplayGain
import app.otohari.core.SoundSettings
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

enum class SmartFadeAction {
    Crossfade,
    SilenceTrim,
    Gapless,
    Pending,
    Bypassed,
    Unavailable
}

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
    val gainReference: String? = null,
    val decisionReason: String? = null,
    val analysisSource: String? = null,
    val tailBins: List<Float> = emptyList(),
    val headBins: List<Float> = emptyList(),
    val binMs: Int = SmartFadePlan.BIN_MS,
    val detail: String? = null,
    val action: SmartFadeAction = when (kind) {
        SmartFadeKind.BeatMatch, SmartFadeKind.SmoothOverlap -> SmartFadeAction.Crossfade
        SmartFadeKind.SilenceTrim -> SmartFadeAction.SilenceTrim
        SmartFadeKind.NoMatch -> SmartFadeAction.Gapless
        SmartFadeKind.Waiting, SmartFadeKind.Checking -> SmartFadeAction.Pending
        SmartFadeKind.Excluded -> SmartFadeAction.Bypassed
        SmartFadeKind.Failed -> SmartFadeAction.Unavailable
    }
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

    private class EdgeKey(
        val entry: AudioEntry,
        val tail: Boolean,
        val windowMs: Int,
        val compatibility: DecoderRecovery?
    ) {
        override fun equals(other: Any?) = other is EdgeKey &&
            entry === other.entry && tail == other.tail &&
            windowMs == other.windowMs && compatibility == other.compatibility
        override fun hashCode(): Int {
            var result = System.identityHashCode(entry)
            result = 31 * result + tail.hashCode()
            result = 31 * result + windowMs
            result = 31 * result + (compatibility?.hashCode() ?: 0)
            return result
        }
    }
    private data class MeasuredEdge(val edge: SmartFadeAudio.Edge, val source: String)
    private class SideReadException(val sideLabel: String, val trackTitle: String, cause: Throwable) :
        Exception(cause.message, cause)

    private val edgeCache = mutableMapOf<EdgeKey, MeasuredEdge>()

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
        val activePlayback = main.isPlaying || (main.playWhenReady && main.playerError == null &&
            main.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            main.playbackState == Player.STATE_BUFFERING && boundary != null)
        val pausedReady = !main.playWhenReady && main.playerError == null &&
            main.playbackState == Player.STATE_READY
        val candidate = if (limit > 0 && from != null && to != null)
            FadeBoundary(from, to, limit, prefs.selected(), prefs.fades.value)
        else null
        val reason = candidate?.exclusion(album)
        if (candidate == null || reason != null) {
            if (boundary != null) cancel(clearCache = limit <= 0 || from == null)
            edgeCache.keys.retainAll { it.entry === from || it.entry === to }
            phase.value = reason
            planSummary.value = if (candidate != null && reason != null) excludedSummary(candidate, reason) else null
            return false
        }
        edgeCache.keys.retainAll { it.entry === from || it.entry === to }
        if (pausedReady) {
            // Pause background work/deck without erasing a computed plan or cached edges.
            val existing = planSummary.value
            val keepSummary = boundary == candidate && existing != null && existing.kind != SmartFadeKind.Checking
            val keepPhase = if (keepSummary) phase.value else InterfaceLabel.FadeWaiting
            stopActiveTask(keepStatus = keepSummary)
            if (keepSummary) {
                phase.value = keepPhase
                planSummary.value = existing
            } else {
                phase.value = InterfaceLabel.FadeWaiting
                planSummary.value = baseSummary(candidate, SmartFadeKind.Waiting, "Playback paused — transition analysis will resume on play.")
            }
            return false
        }
        val next = if (activePlayback) candidate else null
        if (next == null) {
            if (boundary != null) cancel(clearCache = false)
            phase.value = null
            planSummary.value = null
            return false
        }
        if (boundary == next && main.duration > 0 && (task?.isActive == true ||
                phase.value == InterfaceLabel.FadeNoMatch || phase.value == InterfaceLabel.FadeReadFailed ||
                phase.value == InterfaceLabel.FadeMissed)) return measured
        if (boundary != null) stopActiveTask(keepStatus = false)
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

    private fun stopActiveTask(keepStatus: Boolean) {
        if (!keepStatus) {
            boundary = null
            phase.value = null
            planSummary.value = null
        }
        analysis?.forEach { it.cancel() }
        analysis = null
        task?.cancel()
        task = null
        releaseDeck()
    }

    private fun baseSummary(pair: FadeBoundary, kind: SmartFadeKind, detail: String? = null) = SmartFadeSummary(
        kind = kind,
        fromTitle = pair.from.track.title,
        fromArtist = pair.from.track.artist,
        toTitle = pair.to.track.title,
        toArtist = pair.to.track.artist,
        limitMs = pair.limit,
        decisionReason = detail,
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
        mode: ReplayGain,
        tailGainDb: Double?,
        headGainDb: Double?,
        tailSource: String,
        headSource: String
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
        val cleanTailDb = tailGainDb?.takeIf { it.isFinite() }
        val cleanHeadDb = headGainDb?.takeIf { it.isFinite() }
        val gainRef = when {
            mode == ReplayGain.Off -> "Measured edge loudness (ReplayGain off)"
            cleanTailDb != null || cleanHeadDb != null -> {
                val outStr = cleanTailDb?.let { String.format(Locale.US, "%+.1f dB", it) } ?: "untagged"
                val inStr = cleanHeadDb?.let { String.format(Locale.US, "%+.1f dB", it) } ?: "untagged"
                "ReplayGain ${mode.name} ($outStr → $inStr)"
            }
            else -> "ReplayGain ${mode.name} (untagged · measured edge loudness)"
        }
        val decisionReason = when (kind) {
            SmartFadeKind.BeatMatch ->
                "Matched regular rhythmic pulses across both edges for a ${SmartFadeSummary.formatMs(plan.overlapMs)} beat-locked overlap."
            SmartFadeKind.SmoothOverlap -> buildString {
                append("Detected soft edge")
                if (plan.tail.softMs > 0 && plan.head.softMs > 0) {
                    append("s (${SmartFadeSummary.formatMs(plan.tail.softMs)} outro, ${SmartFadeSummary.formatMs(plan.head.softMs)} intro)")
                } else if (plan.tail.softMs > 0) {
                    append(" on outgoing outro (${SmartFadeSummary.formatMs(plan.tail.softMs)})")
                } else if (plan.head.softMs > 0) {
                    append(" on incoming intro (${SmartFadeSummary.formatMs(plan.head.softMs)})")
                }
                append(" → ${SmartFadeSummary.formatMs(plan.overlapMs)} overlap")
                val trimmed = plan.tail.silenceMs + plan.head.silenceMs
                if (trimmed >= 200) append(", trimming ${SmartFadeSummary.formatMs(trimmed)} silence")
                append(".")
            }
            SmartFadeKind.SilenceTrim ->
                "Strong outro and intro with ${SmartFadeSummary.formatMs(plan.tail.silenceMs + plan.head.silenceMs)} dead air → trimmed silence with ${plan.overlapMs} ms micro-splice."
            SmartFadeKind.NoMatch ->
                "No soft edges, trimmable silence, or matching beat pattern → clean gapless cut."
            else -> ""
        }
        val sourceSummary = if (tailSource == headSource) tailSource else "Outgoing: $tailSource · Incoming: $headSource"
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
            tailGainDb = cleanTailDb,
            headGainDb = cleanHeadDb,
            gainReference = gainRef,
            decisionReason = decisionReason,
            analysisSource = sourceSummary,
            tailBins = tailBins,
            headBins = headBins,
            binMs = SmartFadePlan.BIN_MS
        )
    }

    private fun diagnoseFailure(error: Throwable): String {
        val attributed = error as? SideReadException
        val root = attributed?.cause ?: error
        val sidePrefix = if (attributed != null) "${attributed.sideLabel} track \"${attributed.trackTitle}\": " else ""
        val message = root.message ?: ""
        return sidePrefix + when {
            root is SocketTimeoutException || root is InterruptedIOException || message.contains("Timed out", true) ->
                "Timed out while reading audio for edge analysis."
            root is UnknownHostException || root is ConnectException || root is SSLException ->
                "Couldn't reach the server to read the track."
            message.contains("Offline mode", true) || message.contains("network connection", true) ->
                message
            root is IllegalStateException ->
                "Offline state or streaming profile changed before analysis could finish."
            message.contains("incomplete", true) ->
                "Decoded audio edge ended earlier than the container duration."
            message.contains("too short", true) || message.contains("limits", true) ->
                "Track duration is outside Smart Fade analysis limits."
            message.contains("layout", true) ->
                "Multi-channel or unsupported audio channel layout."
            message.contains("ranged", true) || message.contains("range", true) || message.contains("HTTP", true) || message.contains("unavailable", true) ->
                message.ifBlank { "Audio stream excerpt was temporarily unavailable from the server." }
            message.contains("No audio track", true) || message.contains("decoder", true) || message.contains("ALAC", true) ->
                "Audio format couldn't be decoded for edge analysis."
            else ->
                "Couldn't read enough audio from both tracks to plan a crossfade."
        }
    }

    private fun edgeDurationMs(pair: FadeBoundary, entry: AudioEntry, tail: Boolean): Long {
        val mapped = entry.mappedDurationMs.takeIf { it > 0 }
        if (mapped != null) return mapped
        if (tail && main.duration > 0) return main.duration
        return pair.durationMs(entry)
    }

    private fun read(pair: FadeBoundary, tail: Boolean, job: AnalysisJob): MeasuredEdge {
        job.check()
        val entry = if (tail) pair.from else pair.to
        val track = entry.track
        val ms = edgeDurationMs(pair, entry, tail)
        // Extra outgoing bins are for the muted AudioTrack pre-roll, never more overlap.
        val window = pair.analysisWindowMs(tail)
        val cacheKey = EdgeKey(entry, tail, window, entry.compatibility)
        edgeCache[cacheKey]?.let { return it }
        val file = downloads?.file(track.id)
        val measured = if (file != null) {
            MeasuredEdge(SmartFadeAudio.local(file, ms, tail, window, job), "Local file")
        } else {
            entry.fadeAudio(job, buffered = { song ->
                MeasuredEdge(SmartFadeAudio.decode(song.decoderSource(job), ms, tail, false, window, job), "Playback spool")
            }, network = {
                check(!session.offlineOnly) { "Offline mode is active and \"${track.title}\" isn't downloaded." }
                check(prefs.online) { "No active network connection to read \"${track.title}\"." }
                val activeQuality = prefs.selected()
                check(ms > 0 || activeQuality.codec == Codec.Original) {
                    "Track duration unavailable for converted stream."
                }
                val request = session.stream(track, activeQuality)
                val sourceLabel = if (ConversionSource.requested(android.net.Uri.parse(request.url.toString())))
                    "Network stream" else "Direct stream"
                MeasuredEdge(SmartFadeAudio.online(request, ms, tail, window, http, job), sourceLabel)
            })
        }
        edgeCache[cacheKey] = measured
        return measured
    }

    private fun hasLocalEdge(pair: FadeBoundary, tail: Boolean): Boolean {
        val entry = if (tail) pair.from else pair.to
        val window = pair.analysisWindowMs(tail)
        if (EdgeKey(entry, tail, window, entry.compatibility) in edgeCache) return true
        return downloads?.file(entry.track.id) != null ||
            (entry.buffer?.complete == true && !entry.converted && entry.compatibility == null)
    }

    private fun bothReadyLocally(pair: FadeBoundary): Boolean =
        hasLocalEdge(pair, true) && hasLocalEdge(pair, false)

    private suspend fun readSide(pair: FadeBoundary, tail: Boolean, job: AnalysisJob): MeasuredEdge = try {
        read(pair, tail, job)
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (error: Exception) {
        throw SideReadException(if (tail) "Outgoing" else "Incoming", (if (tail) pair.from else pair.to).track.title, error)
    }

    private suspend fun readBothEdges(pair: FadeBoundary): Pair<MeasuredEdge, MeasuredEdge> {
        var cachedTail: MeasuredEdge? = null
        var cachedHead: MeasuredEdge? = null
        var lastError: Exception? = null
        for (attempt in 0..1) {
            // Each AnalysisJob tracks one active HTTP call. Never let the second
            // reader replace the first reader's cancellation handle.
            val tailJob = if (cachedTail == null) AnalysisJob() else null
            val headJob = if (cachedHead == null) AnalysisJob() else null
            val jobs = listOfNotNull(tailJob, headJob)
            analysis = jobs
            try {
                coroutineScope {
                    val tailTask = tailJob?.let { async(Dispatchers.IO) { readSide(pair, true, it) } }
                    val headTask = headJob?.let { async(Dispatchers.IO) { readSide(pair, false, it) } }
                    if (tailTask != null) {
                        val result = runCatching { tailTask.await() }
                        if (result.isSuccess) cachedTail = result.getOrThrow()
                        else {
                            // Still wait for head if it finishes cleanly so retry doesn't repeat both!
                            if (headTask != null) runCatching { headTask.await() }.getOrNull()?.let { cachedHead = it }
                            throw result.exceptionOrNull()!!
                        }
                    }
                    if (headTask != null) cachedHead = headTask.await()
                }
                return checkNotNull(cachedTail) to checkNotNull(cachedHead)
            } catch (cancel: CancellationException) {
                jobs.forEach { it.cancel() }
                throw cancel
            } catch (error: Exception) {
                jobs.forEach { it.cancel() }
                currentCoroutineContext().ensureActive()
                lastError = error
                val remaining = main.duration - main.currentPosition
                if (attempt == 0 && main.duration > 0 && remaining > maxOf(10_000L, pair.limit + 3_000L)) {
                    val side = (error as? SideReadException)?.sideLabel?.lowercase(Locale.ROOT) ?: "edge"
                    planSummary.value = baseSummary(pair, SmartFadeKind.Checking, "Retrying $side edge analysis…")
                    delay(1_500L)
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
        if (main.duration <= 0) return
        val initialRemaining = main.duration - main.currentPosition
        if (initialRemaining <= 1400) return
        // Trigger edge analysis shortly after playback starts (or when next track changes)
        // on both Wi-Fi and cellular so the transition plan is ready within 5-10 seconds.
        // Secondary ExoPlayer creation stays deferred until 25s before the boundary.
        if (!bothReadyLocally(pair) && initialRemaining > 14_000) {
            delay(1_000L)
        }
        if (main.duration <= 0 || main.duration - main.currentPosition <= 1400) return
        phase.value = InterfaceLabel.FadeChecking
        planSummary.value = baseSummary(pair, SmartFadeKind.Checking, "Scanning outgoing outro and incoming intro…")
        val (tailResult, headResult) = readBothEdges(pair)
        val tail = tailResult.edge
        val head = headResult.edge
        if (!pair.fits(tail.duration) || !pair.fits(head.duration)) {
            planSummary.value = baseSummary(pair, SmartFadeKind.Failed, "Track duration is outside Smart Fade analysis limits.")
            return
        }
        val snapshot = processor.frame ?: SoundFrame(SoundSettings(), emptyMap(), pair.from.track, Loudness(), 0L)
        val outgoing = snapshot.loudness(pair.from.track)
        val incoming = snapshot.loudness(pair.to.track)
        val predicted = incoming.factor(snapshot.mode)
        val rendered = processor.settings
        val plan = SmartFadePlan(
            SmartFadePlan.Edge(tail.duration, tail.rms, tail.peaks, outgoing.trackGain, rendered.scale),
            SmartFadePlan.Edge(head.duration, head.rms, head.peaks, incoming.trackGain, predicted),
            pair.limit)
        val summary = buildPlanSummary(
            pair, plan, snapshot.mode, outgoing.trackGain, incoming.trackGain,
            tailResult.source, headResult.source
        )
        planSummary.value = summary
        val trigger = plan.tailEndMs - plan.overlapMs
        val span = (tail.duration - trigger).toInt()
        fun timely() = pair.inTime(main.duration, tail.duration - main.currentPosition, tail.duration, span)
        if (plan.overlapMs == 0) {
            phase.value = InterfaceLabel.FadeNoMatch
            return
        }
        if (trigger >= main.duration || !timely()) {
            phase.value = InterfaceLabel.FadeMissed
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

    fun cancel(clearCache: Boolean = false) {
        if (clearCache) edgeCache.clear()
        stopActiveTask(keepStatus = false)
    }
}
