package app.otohari.playback

import android.media.AudioFormat
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import app.otohari.core.Codec
import app.otohari.core.StreamQuality
import okhttp3.Request
import app.otohari.core.Track
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlinx.coroutines.*
import okhttp3.OkHttpClient

/** Progress is scoped to one read. Only a completed waveform may enter the track cache. */
sealed interface WaveformProgress {
    data class Reading(val percent: Int?, val bytes: Long = 0) : WaveformProgress
    data class Decoding(val prefix: List<Float>) : WaveformProgress
    companion object { const val BINS = 112 }
}

/** Peak envelope, not a sum of channels. Opposite-polarity stereo must not appear silent. */
internal class TrackPeaks(private val durationUs: Long, private val report: ((WaveformProgress) -> Unit)? = null) {
    private val values = FloatArray(WaveformProgress.BINS)
    private var published = 0
    private var sampled = false
    init { require(durationUs in 1..EdgeDecoder.MAX_DURATION_US) }

    fun add(pcm: ByteBuffer, channels: Int, rate: Int, encoding: Int, timeUs: Long): Boolean {
        require(channels in 1..8 && rate in 8000..192000 && timeUs in -3601000000L..3601000000L)
        val stride = channels * EdgeDecoder.sampleBytes(encoding)
        require(pcm.remaining() % stride == 0 && pcm.remaining() <= 4194304)
        pcm.order(ByteOrder.LITTLE_ENDIAN)
        // Most buffers fit a single bin. Find the next boundary once instead of
        // doing timestamp and bin divisions per frame on high-rate stereo audio.
        val frames = pcm.remaining() / stride
        fun frameAt(us: Long) = (((us - timeUs) * rate + 999999L) / 1000000L).coerceIn(0L, frames.toLong()).toInt()
        var frame = frameAt(0)
        pcm.position(pcm.position() + frame * stride)
        while (frame < frames) {
            val at = timeUs + frame * 1000000L / rate
            if (at >= durationUs) break
            val bin = (at * values.size / durationUs).toInt()
            // Don't stretch a partial waveform to fit the song. Publish finished bins only.
            if (report != null && (bin >= published + 4 || published == 0 && bin > 0)) {
                published = bin
                report(WaveformProgress.Decoding(values.take(bin)))
            }
            val end = frameAt(((bin + 1) * durationUs + values.size - 1) / values.size)
            var peak = values[bin]
            if (encoding == AudioFormat.ENCODING_PCM_16BIT) {
                var magnitude = 0
                repeat((end - frame) * channels) {
                    magnitude = maxOf(magnitude, abs(pcm.short.toInt()))
                }
                peak = maxOf(peak, magnitude / 32768f)
            } else {
                repeat((end - frame) * channels) {
                    val value = EdgeDecoder.sampleValue(pcm, encoding)
                    require(value.isFinite())
                    peak = maxOf(peak, abs(value))
                }
            }
            values[bin] = minOf(peak, 1f)
            sampled = true
            frame = end
        }
        return sampled
    }

    fun finish() = if (sampled) values.toList() else emptyList()
}

/** The visible timeline owns the read. Leaving it cancels both the HTTP call and the decoder. */
internal class WaveformReader(
    private val load: (Track, Long, AnalysisJob) -> List<Float>
) {
    private val io = Dispatchers.IO.limitedParallelism(1)

    private val cache = LinkedHashMap<String, List<Float>>(32, .75f, true)
    private var active: AnalysisJob? = null
    private var closed = false

    fun cancel() {
        active?.cancel()
        active = null
    }

    fun close() {
        closed = true
        cancel()
        cache.clear()
    }

    suspend fun read(track: Track, duration: Long, source: (Track, Long, AnalysisJob) -> List<Float> = load,
                     report: ((WaveformProgress) -> Unit)? = null, timeoutMs: Long = 30_000L): List<Float> {
        if (closed || duration !in 1..3600000L) return emptyList()
        cache[track.id]?.let { return it }
        active?.cancel()
        val job = AnalysisJob(report)
        active = job
        try {
            // A blocking extractor or codec may not return in time to call job.check().
            // Bound the UI wait independently and keep at most one analysis on this worker.
            val result = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<List<Float>> { continuation ->
                    continuation.invokeOnCancellation { job.cancel() }
                    io.dispatch(continuation.context) {
                        val peaks = try {
                            job.check()
                            source(track, duration, job)
                        } catch (_: Exception) { emptyList() }
                        continuation.resume(peaks)
                    }
                }
            } ?: return emptyList()
            if (closed || active !== job) return emptyList()
            if (result.isNotEmpty()) {
                cache[track.id] = result
                if (cache.size > 32) cache.remove(cache.keys.first())
            }
            return result
        } finally {
            if (active === job) active = null
        }
    }
}

internal const val WAVEFORM_MAX_BYTES = 128L * 1024 * 1024

internal class WaveformAudio(
    private val directory: File, private val http: OkHttpClient, private val file: (String) -> File?,
    private val onlineQuality: () -> StreamQuality?, private val cached: (String) -> List<Float>? = { null },
    private val stream: (Track, StreamQuality) -> Request
) {
    private companion object {
        val swept = AtomicBoolean()
    }

    fun readSaved(track: Track, duration: Long, job: AnalysisJob): List<Float> =
        read(track, duration, job, savedOnly = true)

    fun read(track: Track, duration: Long, job: AnalysisJob): List<Float> =
        read(track, duration, job, savedOnly = false)

    private fun read(track: Track, duration: Long, job: AnalysisJob, savedOnly: Boolean): List<Float> {
        job.check()
        file(track.id)?.let { return cached(track.id) ?: decodeWaveform(it, duration, job) }
        if (savedOnly) return emptyList()
        val quality = checkNotNull(onlineQuality())
        if (swept.compareAndSet(false, true)) directory.listFiles { _, name ->
            name.startsWith("oh-wave-") && name.endsWith(".audio")
        }?.forEach { it.delete() }
        val temporary = File.createTempFile("oh-wave-", ".audio", directory)
        try {
            fun analyze(original: Boolean): List<Float>? {
                check(quality == onlineQuality())
                val request = stream(track, if (original) StreamQuality() else quality)
                job.open(http, request, null).use { response ->
                    if (!original && response.code == 409 && quality.codec != Codec.Original) return null
                    val body = checkNotNull(response.body)
                    val length = body.contentLength()
                    check(response.code == 200 && length <= WAVEFORM_MAX_BYTES)
                    job.report?.invoke(WaveformProgress.Reading(if (length > 0) 0 else null))
                    WaveformSpool(temporary, body.byteStream(), length, job) { onlineQuality() == quality }.use { spool ->
                        // Live conversions can omit Content-Length. Only give the extractor
                        // a seekable stream when we know its precise bounds.
                        if (length <= 0) {
                            spool.finish()
                            return decodeWaveform(temporary, duration, job)
                        }
                        val data = object : MediaDataSource() {
                            override fun getSize() = length
                            override fun readAt(position: Long, dst: ByteArray, offset: Int, size: Int) =
                                spool.readAt(position, dst, offset, size)
                            override fun close() = Unit // The enclosing use block owns the spool.
                        }
                        val peaks = decodeWaveform(duration, job) { it.setDataSource(data) }
                        spool.finish()
                        return peaks
                    }
                }
            }
            return analyze(false) ?: requireNotNull(analyze(true))
        } finally { temporary.delete() }
    }
}

internal fun decodeWaveform(file: File, duration: Long, job: AnalysisJob): List<Float> {
    job.check()
    require(file.length() in 1..WAVEFORM_MAX_BYTES)
    return decodeWaveform(duration, job) { extractor ->
        file.inputStream().use { extractor.setDataSource(it.fd) }
    }
}

private fun decodeWaveform(duration: Long, job: AnalysisJob, open: (MediaExtractor) -> Unit): List<Float> {
    val extractor = MediaExtractor()
    try {
        open(extractor)
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (!mime.startsWith("audio/")) continue
            val length = if (format.containsKey(MediaFormat.KEY_DURATION))
                format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0 } ?: duration * 1000 else duration * 1000
            job.report?.invoke(WaveformProgress.Decoding(emptyList()))
            val peaks = TrackPeaks(length, job.report)
            extractor.selectTrack(index)
            EdgeDecoder.readPcm(extractor, format, mime, length, 256L * 1024 * 1024, 64_000_000L, job) { data, decoded, at ->
                val encoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING))
                    decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                peaks.add(data, decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE), encoding, at)
            }
            job.check()
            return peaks.finish()
        }
        return emptyList()
    } finally { extractor.release() }
}
