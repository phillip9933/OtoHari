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
import kotlinx.coroutines.flow.MutableStateFlow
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
            .toHexString(0, 16)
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
            if (maxEntries <= 0 || peaks.size != WaveformProgress.BINS || peaks.any { !it.isFinite() || it !in 0f..1f }) return
            if (!directory.exists() && !directory.mkdirs() && !directory.isDirectory) return
            val file = fileFor(trackId)
            val temp = File(directory, file.name + ".tmp")
            try {
                temp.writeBytes(ByteArray(WaveformProgress.BINS) { (peaks[it] * 255f + 0.5f).toInt().coerceIn(0, 255).toByte() })
                if (temp.renameTo(file)) trimIfNeeded(file.name) else temp.delete()
            } catch (_: IOException) {
                temp.delete()
            }
        }
    }

    private fun trimIfNeeded(current: String) {
        val names = directory.list { _, name -> name.endsWith(".w2") && !name.startsWith('.') } ?: return
        if (names.size <= maxEntries) return
        // Keep the newest write even on coarse file timestamps. Reclaim a small
        // batch so subsequent songs don't all wait for a full metadata sort.
        val target = maxEntries - maxEntries / 32
        val oldest = names.asSequence().filter { it != current }
            .map { File(directory, it) }.filter { it.isFile }
            .map { it to it.lastModified() }.sortedBy { it.second }
        oldest.take(names.size - target).forEach { it.first.delete() }
    }
}

/** RMS energy envelope across all channels. Opposite-polarity stereo squares positively and never cancels. */
internal class TrackPeaks(private val durationUs: Long, private val report: ((WaveformProgress) -> Unit)? = null) {
    private val sumSq = DoubleArray(WaveformProgress.BINS)
    private val counts = LongArray(WaveformProgress.BINS)
    private var shortScratch: ShortArray? = null
    private var byteScratch: ByteArray? = null
    private var floatScratch: FloatArray? = null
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
                // Bulk copy into a primitive ShortArray so ART compiles a tight
                // NEON loop instead of millions of direct ByteBuffer getShort calls.
                val scratch = shortScratch ?: ShortArray(16384).also { shortScratch = it }
                val shorts = pcm.asShortBuffer()
                var energy = 0L
                var remaining = totalSamples
                while (remaining > 0) {
                    val chunk = minOf(remaining, scratch.size)
                    shorts.get(scratch, 0, chunk)
                    var i = 0
                    while (i < chunk) {
                        val s = scratch[i].toInt()
                        energy += s * s
                        i++
                    }
                    remaining -= chunk
                }
                pcm.position(pcm.position() + totalSamples * 2)
                acc = energy / (32768.0 * 32768.0)
            } else if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) {
                // Bulk copy packed 24-bit samples in chunks of up to 16,384 samples.
                // Max chunk energy: 16384 * (2^23)^2 = 2^60 < Long.MAX_VALUE (exact).
                val scratch = byteScratch ?: ByteArray(16384 * 3).also { byteScratch = it }
                var remaining = totalSamples
                while (remaining > 0) {
                    val chunk = minOf(remaining, 16384)
                    val byteCount = chunk * 3
                    pcm.get(scratch, 0, byteCount)
                    var energy = 0L
                    var off = 0
                    while (off < byteCount) {
                        val s = ((scratch[off].toInt() and 0xFF) or
                            ((scratch[off + 1].toInt() and 0xFF) shl 8) or
                            (scratch[off + 2].toInt() shl 16)).toLong()
                        energy += s * s
                        off += 3
                    }
                    acc += energy / (8388608.0 * 8388608.0)
                    remaining -= chunk
                }
            } else if (encoding == AudioFormat.ENCODING_PCM_FLOAT) {
                val scratch = floatScratch ?: FloatArray(16384).also { floatScratch = it }
                val floats = pcm.asFloatBuffer()
                var remaining = totalSamples
                while (remaining > 0) {
                    val chunk = minOf(remaining, scratch.size)
                    floats.get(scratch, 0, chunk)
                    var i = 0
                    while (i < chunk) {
                        val s = scratch[i].toDouble()
                        acc += s * s
                        i++
                    }
                    remaining -= chunk
                }
                pcm.position(pcm.position() + totalSamples * 4)
                // A non-finite sample also makes the sum non-finite.
                require(acc.isFinite())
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
    // Keep single-active cancellation semantics while allowing a new track scan
    // to begin immediately if a cancelled decode or HTTP stream is still unwinding.
    private val io = Dispatchers.IO.limitedParallelism(2)

    private val cache = LinkedHashMap<String, List<Float>>(64, .75f, true)
    // Multiple visible bars (e.g. during a layout transition) share one
    // extraction. UI callers own the scan, the worker only publishes values.
    private class Scan(val key: String, val source: (Track, Long, AnalysisJob) -> List<Float>) {
        val progress = MutableStateFlow<WaveformProgress?>(null)
        val job = AnalysisJob { progress.value = it }
        val result = CompletableDeferred<List<Float>>()
        var viewers = 0
        fun cancel() {
            job.cancel()
            result.complete(emptyList())
        }
    }
    private var active: Scan? = null
    private var closed = false

    fun hasCached(track: Track, duration: Long): Boolean = cache.containsKey(track.waveformKey(duration))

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
        val key = track.waveformKey(duration)
        cache[key]?.let { return it }
        val scan = active?.takeIf { it.key == key && it.source === source }
            ?: Scan(key, source).also { next ->
                active?.cancel()
                active = next
                io.dispatch(currentCoroutineContext()) {
                    val peaks = try {
                        next.job.check()
                        source(track, duration, next.job)
                    } catch (_: Exception) { emptyList() }
                    next.result.complete(peaks)
                }
            }
        scan.viewers++
        try {
            // The codec can block past cancellation. Bound each viewer's wait.
            val result = withTimeoutOrNull(timeoutMs) {
                val updates = if (report == null) null else launch {
                    scan.progress.collect { if (it != null && active === scan) report(it) }
                }
                try { scan.result.await() } finally { updates?.cancel() }
            } ?: return emptyList()
            if (closed || active !== scan) return emptyList()
            if (result.isNotEmpty()) {
                cache[key] = result
                if (cache.size > 64) cache.remove(cache.keys.first())
            }
            return result
        } finally {
            if (--scan.viewers == 0 && active === scan) {
                active = null
                if (!scan.result.isCompleted) scan.cancel()
            }
        }
    }

    suspend fun prefetch(track: Track, duration: Long, saved: (Track, Long, AnalysisJob) -> List<Float>) {
        if (active == null) read(track, duration, source = saved, timeoutMs = 20_000L)
    }
}

internal const val WAVEFORM_MAX_BYTES = 128L * 1024 * 1024

internal class WaveformAudio(
    private val directory: File, private val http: OkHttpClient, private val file: (String) -> File?,
    private val onlineQuality: () -> StreamQuality?, private val cached: (String) -> List<Float>? = { null },
    private val diskCache: WaveformDiskCache? = null,
    private val playing: (String) -> SongSpool? = { null },
    private val decodePlaying: (SongSpool, Long, AnalysisJob) -> List<Float> = { file, duration, job ->
        decodeWaveform(file.decoderSource(job), duration, job)
    },
    private val measurement: (String, File) -> LocalGain.Scan? = { _, _ -> null },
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
        val key = track.waveformKey(duration)
        file(track.id)?.let { local ->
            cached(track.id)?.let { return it }
            diskCache?.get(key)?.let { return it }
            val result = decodeWaveform(local, duration, job, measurement(track.id, local))
            if (result.isNotEmpty()) diskCache?.put(key, result)
            return result
        }
        // Previously streamed songs can have a saved envelope without any audio on disk.
        diskCache?.get(key)?.let { return it }
        // Keep the original profile across decoder fallback, but avoid
        // consulting connectivity when the local file is sufficient.
        val initialQuality by lazy(LazyThreadSafetyMode.NONE) { if (savedOnly) null else onlineQuality() }
        val buffered = playing(track.id)
        // A completed transfer is usable even after losing the network. Only
        // an online foreground scan may follow an unfinished transfer.
        if (buffered != null && buffered.length <= WAVEFORM_MAX_BYTES &&
            (buffered.complete || initialQuality != null)) {
            val peaks = try { decodePlaying(buffered, duration, job) } catch (_: Exception) { emptyList() }
            job.check()
            // The decoder can finish before trailing tags or padding arrive.
            // Wait for the existing transfer instead of downloading the song twice.
            if (peaks.isNotEmpty() && buffered.awaitComplete(job)) {
                diskCache?.put(key, peaks)
                return peaks
            }
        }
        val quality = initialQuality ?: return emptyList()
        if (swept.compareAndSet(false, true)) directory.listFiles { _, name ->
            name.startsWith("oh-wave-") && name.endsWith(".audio")
        }?.forEach { it.delete() }
        val temporary = File.createTempFile("oh-wave-", ".audio", directory)
        try {
            fun analyze(original: Boolean): List<Float>? {
                if (quality != onlineQuality()) return emptyList()
                val request = stream(track, if (original) StreamQuality() else quality)
                job.open(http, request, null).use { response ->
                    if (!original && response.code == 409 && quality.codec != Codec.Original) return null
                    val body = checkNotNull(response.body)
                    val length = body.contentLength()
                    check(response.code == 200 && length <= WAVEFORM_MAX_BYTES)
                    job.report?.invoke(WaveformProgress.Reading(if (length > 0) 0 else null))
                    val allowed = { onlineQuality() == quality }
                    // Unknown lengths must finish staging before decoding. Only overlap
                    // network and codec work on streams with known, seekable bounds.
                    if (length <= 0) {
                        WaveformSpool(temporary, body.byteStream(), length, job, allowed).use { it.finish() }
                        return decodeWaveform(temporary, duration, job)
                    }
                    return withWaveformInput(body.source(), length, job, allowed) { input ->
                        WaveformSpool(temporary, input, length, job, allowed).use { spool ->
                            val data = object : MediaDataSource() {
                                override fun getSize() = length
                                override fun readAt(position: Long, dst: ByteArray, offset: Int, size: Int) =
                                    spool.readAt(position, dst, offset, size)
                                override fun close() = Unit // The enclosing use block owns the spool.
                            }
                            val peaks = decodeWaveform(data, duration, job)
                            spool.finish()
                            peaks
                        }
                    }
                }
            }
            val result = analyze(false) ?: requireNotNull(analyze(true))
            if (result.isNotEmpty()) diskCache?.put(key, result)
            return result
        } finally { temporary.delete() }
    }
}

private fun isMp4Header(header: ByteArray): Boolean =
    header.size >= 8 && header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
        header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()

internal fun decodeWaveform(file: File, duration: Long, job: AnalysisJob, measurement: LocalGain.Scan? = null): List<Float> {
    job.check()
    require(file.length() in 1..WAVEFORM_MAX_BYTES)
    return try {
        decodeWaveform(duration, job, measurement) { extractor ->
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

private fun decodeWaveform(duration: Long, job: AnalysisJob, measurement: LocalGain.Scan? = null, open: (MediaExtractor) -> Unit): List<Float> {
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
            val meter = measurement?.takeIf {
                (mime == "audio/flac" || mime == "audio/raw") && format.containsKey(MediaFormat.KEY_DURATION) &&
                    format.getLong(MediaFormat.KEY_DURATION) > 0 &&
                    (!format.containsKey(MediaFormat.KEY_ENCODER_DELAY) || format.getInteger(MediaFormat.KEY_ENCODER_DELAY) == 0) &&
                    (!format.containsKey(MediaFormat.KEY_ENCODER_PADDING) || format.getInteger(MediaFormat.KEY_ENCODER_PADDING) == 0)
            }
            val complete = EdgeDecoder.readWaveformPcm(extractor, format, mime, length, job) { data, decoded, at ->
                val encoding = if (decoded.containsKey(MediaFormat.KEY_PCM_ENCODING))
                    decoded.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                val channels = decoded.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val rate = decoded.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                meter?.append(data, channels, rate, encoding, at)
                peaks.add(data, channels, rate, encoding, at)
            }
            job.check()
            return peaks.finish().also { if (it.isNotEmpty()) meter?.finish(complete, length) }
        }
        return emptyList()
    } finally { extractor.release() }
}
