package app.otohari.playback

import android.media.AudioFormat
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.media3.decoder.ffmpeg.AlacEdgeReader
import app.otohari.core.Codec
import app.otohari.core.StreamQuality
import app.otohari.core.Track
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.pow
import kotlin.math.sqrt
import kotlinx.coroutines.*
import okhttp3.OkHttpClient
import okhttp3.Request

/** Progress is scoped to one read. Only a completed waveform may enter the track cache. */
sealed interface WaveformProgress {
    data class Reading(val percent: Int?, val bytes: Long = 0) : WaveformProgress
    data class Decoding(val prefix: List<Float>) : WaveformProgress
    companion object { const val BINS = 112 }
}

/** Perceptual RMS-to-bar shaping so modern loud masters retain clear verse/chorus peaks and valleys. */
internal object WaveformEnvelope {
    private const val SILENCE_RMS = 0.002f
    private const val PROVISIONAL_REF = 0.35f
    private const val GAMMA = 1.35

    fun shapeProvisional(rms: Float): Float {
        if (!rms.isFinite() || rms < SILENCE_RMS) return 0f
        return (rms / PROVISIONAL_REF).coerceIn(0f, 1f).toDouble().pow(GAMMA).toFloat()
    }

    fun shape(rawRms: FloatArray): List<Float> {
        if (rawRms.isEmpty()) return emptyList()
        val active = ArrayList<Float>(rawRms.size)
        for (v in rawRms) {
            if (v.isFinite() && v >= SILENCE_RMS) active.add(v)
        }
        if (active.isEmpty()) return List(rawRms.size) { 0f }
        active.sort()
        val hi = percentile(active, 0.95)
        if (hi < 1e-4f) return List(rawRms.size) { 0f }
        val p5 = percentile(active, 0.05)
        val lo = minOf(p5 * 0.85f, hi * 0.60f)
        val span = maxOf(hi - lo, 1e-5f)
        val expanded = FloatArray(rawRms.size) { i ->
            val v = rawRms[i]
            if (!v.isFinite() || v < SILENCE_RMS) 0f
            else ((v - lo) / span).coerceIn(0f, 1f).toDouble().pow(GAMMA).toFloat()
        }
        if (expanded.size < 3) return expanded.toList()
        return List(expanded.size) { i ->
            val cur = expanded[i]
            if (cur <= 0f || i == 0 || i == expanded.lastIndex) cur
            else (0.15f * expanded[i - 1] + 0.70f * cur + 0.15f * expanded[i + 1]).coerceIn(0f, 1f)
        }
    }

    private fun percentile(sorted: List<Float>, q: Double): Float {
        if (sorted.size == 1) return sorted[0]
        val pos = q.coerceIn(0.0, 1.0) * (sorted.size - 1)
        val low = pos.toInt()
        val high = minOf(sorted.lastIndex, low + 1)
        val frac = (pos - low).toFloat()
        return sorted[low] + (sorted[high] - sorted[low]) * frac
    }
}

/** Persistent on-disk LRU cache (112 bytes per track) so streamed waveforms load instantly on repeat plays. */
internal class WaveformDiskCache(private val directory: File, private val scopeKey: String, private val maxEntries: Int = 2048) {
    private val lock = Any()

    private fun fileFor(trackId: String): File {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$scopeKey|$trackId".toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
            .take(32)
        return File(directory, "$digest.w2")
    }

    fun get(trackId: String): List<Float>? = synchronized(lock) {
        val file = fileFor(trackId)
        if (!file.isFile || file.length() != WaveformProgress.BINS.toLong()) return null
        val bytes = try { file.readBytes() } catch (_: IOException) { return null }
        if (bytes.size != WaveformProgress.BINS) return null
        file.setLastModified(System.currentTimeMillis())
        bytes.map { (it.toInt() and 255) / 255f }
    }

    fun put(trackId: String, peaks: List<Float>) {
        synchronized(lock) {
            if (peaks.size != WaveformProgress.BINS || peaks.any { !it.isFinite() || it !in 0f..1f }) return
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) return
            val file = fileFor(trackId)
            val temp = File(directory, file.name + ".tmp")
            try {
                temp.writeBytes(ByteArray(WaveformProgress.BINS) { (peaks[it] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte() })
                if (file.exists()) file.delete()
                if (!temp.renameTo(file)) temp.delete()
                trimIfNeeded()
            } catch (_: IOException) {
                temp.delete()
            }
        }
    }

    private fun trimIfNeeded() {
        val files = directory.listFiles { _, name -> name.endsWith(".w2") } ?: return
        if (files.size <= maxEntries) return
        files.sortBy { it.lastModified() }
        val drop = files.size - maxEntries
        for (i in 0 until drop) files[i].delete()
    }
}

/** RMS energy envelope across all channels. Opposite-polarity stereo squares positively and never cancels. */
internal class TrackPeaks(private val durationUs: Long, private val report: ((WaveformProgress) -> Unit)? = null) {
    private val sumSq = DoubleArray(WaveformProgress.BINS)
    private val counts = LongArray(WaveformProgress.BINS)
    private var published = 0
    private var sampled = false
    init { require(durationUs in 1..EdgeDecoder.MAX_DURATION_US) }

    private fun binRms(bin: Int): Float {
        val n = counts[bin]
        return if (n <= 0L) 0f else sqrt(sumSq[bin] / n).toFloat().coerceIn(0f, 1f)
    }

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
            val bin = (at * WaveformProgress.BINS / durationUs).toInt()
            // Don't stretch a partial waveform to fit the song. Publish finished bins only.
            if (report != null && (bin >= published + 4 || published == 0 && bin > 0)) {
                published = bin
                report(WaveformProgress.Decoding(List(bin) { WaveformEnvelope.shapeProvisional(binRms(it)) }))
            }
            val end = frameAt(((bin + 1) * durationUs + WaveformProgress.BINS - 1) / WaveformProgress.BINS)
            val totalSamples = (end - frame) * channels
            var acc = 0.0
            if (encoding == AudioFormat.ENCODING_PCM_16BIT) {
                repeat(totalSamples) {
                    val s = pcm.short.toDouble() / 32768.0
                    acc += s * s
                }
            } else {
                repeat(totalSamples) {
                    val value = EdgeDecoder.sampleValue(pcm, encoding)
                    require(value.isFinite())
                    val d = value.toDouble()
                    acc += d * d
                }
            }
            sumSq[bin] += acc
            counts[bin] += totalSamples.toLong()
            sampled = true
            frame = end
        }
        return sampled
    }

    internal fun rawRms(): FloatArray = FloatArray(WaveformProgress.BINS) { binRms(it) }

    fun finish(): List<Float> = if (sampled) WaveformEnvelope.shape(rawRms()) else emptyList()
}

/** The visible timeline owns the read. Leaving it cancels both the HTTP call and the decoder. */
internal class WaveformReader(
    private val load: (Track, Long, AnalysisJob) -> List<Float>
) {
    private val io = Dispatchers.IO.limitedParallelism(1)

    private val cache = LinkedHashMap<String, List<Float>>(64, .75f, true)
    private var active: AnalysisJob? = null
    private var closed = false

    fun hasCached(trackId: String): Boolean = cache.containsKey(trackId)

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
                if (cache.size > 64) cache.remove(cache.keys.first())
            }
            return result
        } finally {
            if (active === job) active = null
        }
    }

    /** Low-priority next-track preload that yields immediately if the foreground track requests a read. */
    suspend fun prefetch(track: Track, duration: Long, timeoutMs: Long = 20_000L) {
        if (closed || active != null || duration !in 1..3600000L || cache.containsKey(track.id)) return
        val job = AnalysisJob(null)
        active = job
        try {
            val result = withTimeoutOrNull(timeoutMs) {
                suspendCancellableCoroutine<List<Float>> { continuation ->
                    continuation.invokeOnCancellation { job.cancel() }
                    io.dispatch(continuation.context) {
                        val peaks = try {
                            job.check()
                            load(track, duration, job)
                        } catch (_: Exception) { emptyList() }
                        continuation.resume(peaks)
                    }
                }
            } ?: return
            if (closed || active !== job) return
            if (result.isNotEmpty()) {
                cache[track.id] = result
                if (cache.size > 64) cache.remove(cache.keys.first())
            }
        } finally {
            if (active === job) active = null
        }
    }
}

internal const val WAVEFORM_MAX_BYTES = 128L * 1024 * 1024

internal class WaveformAudio(
    private val directory: File, private val http: OkHttpClient, private val file: (String) -> File?,
    private val onlineQuality: () -> StreamQuality?, private val cached: (String) -> List<Float>? = { null },
    private val diskCache: WaveformDiskCache? = null,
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
        file(track.id)?.let { local ->
            cached(track.id)?.let { return it }
            diskCache?.get(track.id)?.let { return it }
            val result = decodeWaveform(local, duration, job)
            if (result.isNotEmpty()) diskCache?.put(track.id, result)
            return result
        }
        if (savedOnly) return emptyList()
        diskCache?.get(track.id)?.let { return it }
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
                        val peaks = decodeWaveform(data, duration, job)
                        spool.finish()
                        return peaks
                    }
                }
            }
            val result = analyze(false) ?: requireNotNull(analyze(true))
            if (result.isNotEmpty()) diskCache?.put(track.id, result)
            return result
        } finally { temporary.delete() }
    }
}

private fun isMp4Header(header: ByteArray): Boolean =
    header.size >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
        header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()

internal fun decodeWaveform(file: File, duration: Long, job: AnalysisJob): List<Float> {
    job.check()
    require(file.length() in 1..WAVEFORM_MAX_BYTES)
    return try {
        decodeWaveform(duration, job) { extractor ->
            file.inputStream().use { extractor.setDataSource(it.fd) }
        }
    } catch (unsupported: Exception) {
        val header = ByteArray(8)
        val ok = try {
            FileInputStream(file).use { it.read(header) == header.size && isMp4Header(header) }
        } catch (_: IOException) { false }
        if (!ok) throw unsupported
        decodeAlacWaveform(file, null, duration, job)
    }
}

private fun decodeWaveform(data: MediaDataSource, duration: Long, job: AnalysisJob): List<Float> {
    return try {
        decodeWaveform(duration, job) { it.setDataSource(data) }
    } catch (unsupported: Exception) {
        val header = ByteArray(8)
        val ok = try { data.readAt(0, header, 0, 8) == 8 && isMp4Header(header) } catch (_: IOException) { false }
        if (!ok) throw unsupported
        decodeAlacWaveform(null, data, duration, job)
    }
}

private fun decodeAlacWaveform(file: File?, data: MediaDataSource?, duration: Long, job: AnalysisJob): List<Float> {
    job.check()
    val reader = AlacEdgeReader()
    try {
        val measuredMs = reader.open(file, data, duration)
        val lengthUs = (if (measuredMs > 0) measuredMs else duration) * 1000L
        if (lengthUs !in 1..EdgeDecoder.MAX_DURATION_US) return emptyList()
        job.report?.invoke(WaveformProgress.Decoding(emptyList()))
        val peaks = TrackPeaks(lengthUs, job.report)
        reader.read(0L, lengthUs, Long.MAX_VALUE, Long.MAX_VALUE, job) { pcm, rate, channels, encoding, at ->
            peaks.add(pcm, channels, rate, encoding, at)
        }
        job.check()
        return peaks.finish()
    } finally {
        reader.close()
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
            // TrackPeaks accumulates O(1) memory (112 bins); time limit bounds CPU instead of a 256 MiB PCM cap.
            EdgeDecoder.readPcm(extractor, format, mime, length, Long.MAX_VALUE, Long.MAX_VALUE, job) { data, decoded, at ->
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
