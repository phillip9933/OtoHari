package app.otohari.playback

import app.otohari.core.*
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicLong

/** A media period, not a track ID. Repeat-one and adjacent copies have separate filter state. */
internal class StreamSound(val entry: AudioEntry) {
    constructor(track: Track) : this(AudioEntry(track))
    val track get() = entry.track
    @Volatile var durationUs = track.durationSeconds?.takeIf { it > 0 && it <= 604800 }?.let { (it * 1e6).toLong() } ?: 0L
    val occurrence = sequence.incrementAndGet()
    private companion object { val sequence = AtomicLong() }
}

internal class FilterSettings(
    @JvmField val levels: List<Int>,
    @JvmField val scale: Double,
    @JvmField val occurrence: Long,
    @JvmField val crossfeed: CrossfeedMode = CrossfeedMode.Off,
    @JvmField val monoDownmix: Boolean = false,
    @JvmField val balance: Float = 0.0f,
    @JvmField val preventClipping: Boolean = false,
    @JvmField val skipSilence: Boolean = false,
    @JvmField val silenceThresholdDb: Float = -46f,
    @JvmField val silenceMinMs: Int = 300,
    @JvmField val parametric: ParametricEQ? = null
) {
    constructor(levels: List<Int>, scale: Double, occurrence: Long) : this(
        levels, scale, occurrence,
        CrossfeedMode.Off, false, 0.0f, false, false, -46f, 300
    )

    fun withScale(newScale: Double) = FilterSettings(
        levels, newScale, occurrence,
        crossfeed, monoDownmix, balance,
        preventClipping, skipSilence, silenceThresholdDb, silenceMinMs, parametric
    )
}

/** Immutable main-to-render-thread publication. The decoder can be ahead of the player clock. */
internal class SoundFrame(private val options: SoundSettings, private val analysis: Map<String, Loudness>,
                          private val current: Track?, private val tags: Loudness, private val occurrence: Long) {
    val mode get() = options.gain
    val replayGainPreampDb get() = options.replayGainPreampDb
    val untaggedPreampDb get() = options.untaggedPreampDb
    val preventClipping get() = options.preventClipping

    fun loudness(track: Track): Loudness = (analysis[track.id] ?: Loudness())
        .filling(track.loudness).filling(if (track.id == current?.id) tags else Loudness())

    fun resolve(source: StreamSound?, embedded: Loudness): FilterSettings {
        val track = source?.track ?: current
        val values = if (track == null) Loudness() else (analysis[track.id] ?: Loudness())
            .filling(track.loudness).filling(if (source == null) tags else embedded)
        return FilterSettings(
            options.active,
            LocalLoudness.factor(true, options, values, source?.entry?.localMeasurement),
            source?.occurrence ?: occurrence,
            options.crossfeed,
            options.monoDownmix,
            options.balance,
            options.preventClipping,
            options.skipSilence,
            options.silenceThresholdDb,
            options.silenceMinMs, options.parametric
        )
    }
}

/** Main-thread only. Retain an in-flight prefetch when the next track becomes current. */
internal class SoundController(private val scope: CoroutineScope, private val fetch: suspend (String) -> Loudness,
                               private val apply: (SoundFrame) -> Unit) {
    private val cache = object : LinkedHashMap<String, Loudness>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Loudness>) = size > 128
    }
    private val pending = mutableMapOf<String, Job>()
    private var settings = SoundSettings()
    private var song: Track? = null
    private var embedded = Loudness()
    private var occurrence = 0L
    private var analysis = emptyMap<String, Loudness>()

    fun update(current: Track?, next: Track?, options: SoundSettings, tags: Loudness?,
               transition: Boolean, online: Boolean, smart: Boolean = false) {
        if (transition || song?.id != current?.id) {
            occurrence--
            embedded = Loudness()
        }
        if (tags != null) embedded = tags
        settings = options
        song = current
        render()
        val ids = if ((options.gain != ReplayGain.Off || smart) && online && current != null)
            listOfNotNull(current.id, next?.id).toSet() else emptySet()
        (pending.keys - ids).forEach { pending.remove(it)?.cancel() }
        for (id in ids) {
            if (id in cache || id in pending) continue
            val job = scope.launch(start = CoroutineStart.LAZY) {
                val value = try { fetch(id) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { null }
                ensureActive()
                pending.remove(id)
                if (value != null) {
                    cache[id] = value
                    analysis = cache.toMap()
                    render()
                }
            }
            pending[id] = job
            job.start()
        }
    }

    private fun render() = apply(SoundFrame(settings, analysis, song, embedded, occurrence))
}
