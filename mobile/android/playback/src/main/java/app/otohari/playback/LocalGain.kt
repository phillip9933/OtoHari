package app.otohari.playback

import android.media.AudioFormat
import app.otohari.core.ReplayGain
import app.otohari.core.SavedTrack
import java.nio.ByteBuffer
import kotlin.math.roundToLong

/** A saved song folder is immutable. Replacing its bytes always gets a fresh UUID. */
private val revision = Regex("song-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
private fun SavedTrack.version(): String? {
    if (file.name != "audio" || bytes <= 0L || track.sourceAudio?.bytes?.let { it != bytes } == true) return null
    return file.parentFile?.name?.takeIf { revision.matches(it) }
}

internal class LocalGain(private val enabled: () -> Boolean) {
    private val cache = LocalLoudness.Cache()
    fun clear() = cache.clear()

    fun lookup(saved: SavedTrack): LocalLoudness.Measurement? =
        if (enabled()) saved.version()?.let { cache.snapshot(saved.track.id, it) } else null

    fun begin(saved: SavedTrack, mode: ReplayGain): Scan? {
        if (mode != ReplayGain.Track) return null
        val version = saved.version() ?: return null
        // Check opt-in and issue the ticket together so clear() cannot let a pending
        // scan enter the next session. File I/O stays outside the cache lock.
        val ticket = synchronized(cache) {
            cache.begin(enabled(), mode, saved.track.loudness, LocalLoudness.Cache.Source.ORIGINAL_DOWNLOAD,
                saved.track.id, version)
        } ?: return null
        if (saved.file.length() != saved.bytes) return null
        return Scan(cache, ticket)
    }

    // Lives only on the existing whole-file waveform worker. Never open a socket or
    // start a separate decode. MP3, AAC and ALAC padding are not inferred here.
    class Scan(private val cache: LocalLoudness.Cache, private val ticket: LocalLoudness.Cache.Ticket) {
        private var meter: LocalLoudness? = null
        private var sampleRate = 0
        private var valid = true

        fun append(data: ByteBuffer, channels: Int, rate: Int, encoding: Int, atUs: Long) {
            if (!valid) return
            val kind = when (encoding) {
                AudioFormat.ENCODING_PCM_16BIT -> LocalLoudness.PCM.S16
                AudioFormat.ENCODING_PCM_24BIT_PACKED -> LocalLoudness.PCM.S24
                AudioFormat.ENCODING_PCM_FLOAT -> LocalLoudness.PCM.F32
                else -> null
            }
            if (kind == null || atUs !in 0L..7_200_000_000L) { valid = false; return }
            val reader = meter ?: LocalLoudness(rate, channels).also { meter = it; sampleRate = rate }
            valid = reader.append(data, kind, rate, channels, (atUs * rate / 1e6).roundToLong())
        }

        fun finish(endOfStream: Boolean, durationUs: Long) {
            if (!valid || !endOfStream || durationUs !in 1L..7_200_000_000L) return
            val result = meter?.finish(true, (durationUs * sampleRate / 1e6).roundToLong()) ?: return
            cache.put(ticket, result)
        }
    }
}
