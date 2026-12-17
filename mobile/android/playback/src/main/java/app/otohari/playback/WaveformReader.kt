package app.otohari.playback

import android.media.AudioFormat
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

/** Peak envelope, not a sum of channels. Opposite-polarity stereo must not appear silent. */
internal class TrackPeaks(private val durationUs: Long) {
    private val values = FloatArray(112)
    private var sampled = false
    init { require(durationUs in 1..EdgeDecoder.MAX_DURATION_US) }

    fun add(pcm: ByteBuffer, channels: Int, rate: Int, encoding: Int, timeUs: Long): Boolean {
        require(channels in 1..8 && rate in 8000..192000 && timeUs in -3601000000L..3601000000L)
        val stride = channels * EdgeDecoder.sampleBytes(encoding)
        require(pcm.remaining() % stride == 0 && pcm.remaining() <= 4194304)
        pcm.order(ByteOrder.LITTLE_ENDIAN)
        var frame = 0L
        while (pcm.hasRemaining()) {
            val at = timeUs + frame++ * 1000000L / rate
            if (at >= durationUs) break
            var peak = 0f
            repeat(channels) {
                val value = EdgeDecoder.sampleValue(pcm, encoding)
                require(value.isFinite())
                peak = maxOf(peak, abs(value))
            }
            if (at >= 0) {
                val bin = (at * values.size / durationUs).toInt()
                values[bin] = maxOf(values[bin], minOf(peak, 1f))
                sampled = true
            }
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

    suspend fun read(track: Track, duration: Long): List<Float> {
        if (closed || duration !in 1..3600000L) return emptyList()
        cache[track.id]?.let { return it }
        active?.cancel()
        val job = AnalysisJob()
        active = job
        try {
            val result = withContext(io) {
                suspendCancellableCoroutine { continuation ->
                    continuation.invokeOnCancellation { job.cancel() }
                    val peaks = try {
                        job.check()
                        load(track, duration, job)
                    } catch (_: Exception) { emptyList() }
                    continuation.resume(peaks)
                }
            }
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

private const val MAX_BYTES = 128L * 1024 * 1024

internal class WaveformAudio(
    private val directory: File, private val http: OkHttpClient, private val file: (String) -> File?,
    private val onlineQuality: () -> StreamQuality?, private val cached: (String) -> List<Float>? = { null },
    private val stream: (Track, StreamQuality) -> Request
) {
    private companion object {
        val swept = AtomicBoolean()
    }

    fun read(track: Track, duration: Long, job: AnalysisJob): List<Float> {
        job.check()
        file(track.id)?.let { return cached(track.id) ?: decodeWaveform(it, duration, job) }
        val quality = checkNotNull(onlineQuality())
        if (swept.compareAndSet(false, true)) directory.listFiles { _, name ->
            name.startsWith("oh-wave-") && name.endsWith(".audio")
        }?.forEach { it.delete() }
        val temporary = File.createTempFile("oh-wave-", ".audio", directory)
        try {
            fun copy(original: Boolean): Boolean {
                check(quality == onlineQuality())
                val request = stream(track, if (original) StreamQuality() else quality)
                job.open(http, request, null).use { response ->
                    if (!original && response.code == 409 && quality.codec != Codec.Original) return false
                    val body = checkNotNull(response.body)
                    check(response.code == 200 && body.contentLength() <= MAX_BYTES)
                    val input = body.byteStream()
                    temporary.outputStream().use { out ->
                        val buffer = ByteArray(65536)
                        var count = 0L
                        var checkAt = 0L
                        while (true) {
                            job.check()
                            val n = input.read(buffer)
                            if (n < 0) break
                            if (count >= checkAt) {
                                check(onlineQuality() == quality)
                                checkAt = count + 1048576
                            }
                            count += n
                            check(n > 0 && count <= MAX_BYTES)
                            out.write(buffer, 0, n)
                        }
                    }
                    return true
                }
            }
            if (!copy(false)) copy(true)
            job.check()
            return decodeWaveform(temporary, duration, job)
        } finally { temporary.delete() }
    }
}

internal fun decodeWaveform(file: File, duration: Long, job: AnalysisJob): List<Float> {
    job.check()
    require(file.length() in 1..MAX_BYTES)
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.absolutePath)
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
            if (!mime.startsWith("audio/")) continue
            val length = if (format.containsKey(MediaFormat.KEY_DURATION))
                format.getLong(MediaFormat.KEY_DURATION).takeIf { it > 0 } ?: duration * 1000 else duration * 1000
            val peaks = TrackPeaks(length)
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
