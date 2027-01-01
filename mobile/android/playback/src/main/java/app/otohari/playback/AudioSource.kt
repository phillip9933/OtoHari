package app.otohari.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.datasource.*
import androidx.media3.datasource.okhttp.OkHttpDataSource
import app.otohari.core.*
import okhttp3.OkHttpClient
import java.io.IOException
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.spi.AbstractInterruptibleChannel
import java.util.concurrent.TimeUnit

/** A seek reuses byte offsets calculated by the original extractor. Even with
 * connectivity, deleting that file requires a fresh media period. */
internal fun checkDownloadBinding(previous: SavedTrack?, current: SavedTrack?) {
    if (previous != null && (current == null || current.file != previous.file || current.bytes != previous.bytes))
        throw IOException("The playing download was removed or replaced.")
}

/**
 * A seek outside Media3's buffer interrupts its loader. OkHttpDataSource cancels
 * an interrupted open, but a socket read on an open body can ignore interruption
 * until the read timeout. Attach cancellation only while reading that exact call.
 */
internal class InterruptibleStream(private val cancel: () -> Unit) : AbstractInterruptibleChannel() {
    override fun implCloseChannel() = cancel()

    fun read(source: DataReader, bytes: ByteArray, offset: Int, length: Int): Int {
        begin()
        try {
            if (!isOpen) throw ClosedByInterruptException()
            return source.read(bytes, offset, length)
        } finally {
            end(true)
        }
    }
}

/** Bind an occurrence to one representation so a network change cannot mix MP3 and raw offsets. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class AudioSource(
    private val http: OkHttpClient, private val session: DroppedNeedle.Session,
    private val entry: AudioEntry, private val downloads: SavedMusic?,
    private val timeline: ConversionSource.Timeline, private val song: PlayingSong, private val select: () -> StreamQuality
) : DataSource {
    private val listeners = mutableListOf<TransferListener>()
    private var opened: DataSource? = null
    private var networkRead: InterruptibleStream? = null
    private var selected: StreamQuality? = null
    // Unlike Timeline, this binding belongs to one DataSource / media period.
    // A fresh decoder retry can choose a stream after the user removed a file.
    private var localSelection: SavedTrack? = null
    private var wifi: Boolean? = null
    private val track = entry.track
    // A fresh MediaPeriod chooses the retry. Never change the bytes under a running extractor.
    private val compatibility = entry.compatibility
    private var fallback = false
    private var capture: PlaybackCapture? = null
    private var read: CaptureRead? = null
    private val binding = Any()
    private var buffer: SongSpool? = null
    private var cursor = 0L
    private var limit = 0L
    private var replayUri: Uri? = null
    private var replayHeaders = emptyMap<String, List<String>>()

    override fun addTransferListener(listener: TransferListener) {
        listeners.add(listener)
        opened?.addTransferListener(listener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val position = dataSpec.position
        val start = timeline.startMs(position)
        val physical = dataSpec.buildUpon().setPosition(position - timeline.base(position)).build()
        val saved = if (compatibility == null && selected == null) downloads?.playable(track.id) else null
        checkDownloadBinding(localSelection, saved)
        entry.localFile = saved != null
        // Snapshot at source open. A waveform completing mid-play must not change gain.
        if (saved == null) entry.localMeasurement = null
        else if (localSelection == null) entry.localMeasurement = downloads?.measuredGain(saved)
        if (saved != null) {
            entry.converted = false
            timeline.opened = ConversionSource.OpenedAudio(saved, false, null)
            return readFrom(FileDataSource(), physical.withUri(Uri.fromFile(saved.file))).also { localSelection = saved }
        }
        session.requireStreaming()
        val quality = selected ?: select().also {
            selected = it
            wifi = entry.recovery.openedOn?.wifi
        }
        val request = if (compatibility == null) session.stream(track, quality) else session.stream(track)
        val original = Uri.parse(request.url.toString())
        val address = compatibility?.request(original) ?: original
        if (compatibility == null && start == 0L) {
            song.resume(entry, binding)?.let { file ->
                if (position <= file.length) {
                    buffer = file
                    cursor = position
                    val remaining = file.length - position
                    val size = if (physical.length < 0) remaining else minOf(remaining, physical.length)
                    limit = position + size
                    entry.converted = false
                    return size
                }
                if (entry.buffer === file) entry.buffer = null
                file.close()
            }
        }
        val factory = OkHttpDataSource.Factory { spec ->
            http.newCall(spec).also { call -> networkRead = InterruptibleStream(call::cancel) }
        }.setDefaultRequestProperties(request.headers.toMap())
        val uri = when {
            fallback -> ConversionSource.original(address)
            start > 0 -> ConversionSource.streamAt(address, start)
            else -> address
        }
        val length = try {
            readFrom(factory.createDataSource(), physical.withUri(uri))
        } catch (error: HttpDataSource.InvalidResponseCodeException) {
            if (error.responseCode != 409 || !ConversionSource.requested(uri)) throw error
            // The original already failed. A declined conversion is terminal, not
            // a transient network failure or an invitation to retry the original.
            if (compatibility != null) conversionUnavailable()
            close()
            fallback = true
            readFrom(factory.createDataSource(), physical.withUri(ConversionSource.original(address)))
        }
        val live = !fallback && ConversionSource.requested(address) && ConversionSource.converted(responseHeaders)
        if (compatibility != null && !live) conversionUnavailable()
        entry.converted = live
        val response = (opened as? HttpDataSource)?.responseCode
        if (compatibility == null && downloads != null && response != null && start == 0L) {
            val ongoing = capture ?: downloads.capture(entry)?.also { capture = it }
            if (ongoing?.active == true) {
                read = CaptureRead.open(response, responseHeaders, physical.position, live, start,
                    bounded = physical.length != C.LENGTH_UNSET.toLong())
            }
        }
        if (!live && compatibility == null && start == 0L && position == 0L && physical.length < 0 &&
            response != null && CaptureRead.open(response, responseHeaders, 0L, false, 0L)?.total == length) {
            cursor = 0L
            limit = length
            replayUri = opened?.uri
            replayHeaders = responseHeaders
            buffer = song.open(entry, length, ::readNetwork)
        }
        if (live) timeline.recoverDuration(address) { lookupDuration() }
        val direct = responseHeaders.any { (key, values) ->
            key.equals("Accept-Ranges", ignoreCase = true) && values.any { it.trim().equals("bytes", ignoreCase = true) }
        }
        val delivery = StreamDelivery.opened(quality, wifi, live, fallback, direct)
        timeline.opened = ConversionSource.OpenedAudio(null, live, if (compatibility == null) delivery else
            delivery.copy(requested = compatibility.label + " · Audio compatibility"))
        return length
    }

    private fun conversionUnavailable(): Nothing {
        close()
        throw androidx.media3.common.ParserException.createForUnsupportedContainerFeature("Audio conversion unavailable.")
    }

    private fun lookupDuration(): Long {
        val request = session.durationLookup(track) ?: return C.TIME_UNSET
        return runCatching {
            val call = http.newCall(request)
            call.timeout().timeout(1500, TimeUnit.MILLISECONDS)
            call.execute().use { reply ->
                val source = reply.body?.source() ?: return C.TIME_UNSET
                if (reply.code != 200 || source.request(1_048_577)) return C.TIME_UNSET
                durationFromSearch(track.id, source.readByteArray()) ?: C.TIME_UNSET
            }
        }.getOrDefault(C.TIME_UNSET)
    }

    private fun readFrom(source: DataSource, spec: DataSpec): Long {
        opened = source
        listeners.forEach(source::addTransferListener)
        return source.open(spec)
    }

    override fun getUri(): Uri? = opened?.uri ?: replayUri.takeIf { buffer != null }
    override fun getResponseHeaders(): Map<String, List<String>> =
        opened?.responseHeaders ?: replayHeaders.takeIf { buffer != null }.orEmpty()

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val file = this.buffer ?: return readNetwork(buffer, offset, length)
        if (length == 0) return 0
        if (cursor >= limit) return -1
        val count = file.read(cursor, buffer, offset, minOf(length.toLong(), limit - cursor).toInt())
        if (count > 0) cursor += count
        return count
    }

    private fun readNetwork(buffer: ByteArray, offset: Int, length: Int): Int {
        val source = checkNotNull(opened)
        val count = networkRead?.read(source, buffer, offset, length) ?: source.read(buffer, offset, length)
        capture?.let { read?.append(it, buffer, offset, count) }
        return count
    }
    override fun close() {
        val source = opened
        buffer?.let { file ->
            if (!file.complete) {
                networkRead?.close()
                file.close()
            }
            file.finishReads()
            song.release(entry, binding, file)
        }
        buffer = null
        read = null
        opened = null
        networkRead = null
        source?.close()
    }
}
