package app.otohari.core

import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

enum class HandoffAction { Play, Pause, Next, Previous, Transfer }
data class HandoffDevice(val id: String, val name: String, val playing: Boolean, val canTransfer: Boolean,
                         val busy: Boolean, val title: String?, val error: String?)
data class HandoffReceipt(val id: String, val queue: HandoffQueue? = null, val error: String? = null)
data class HandoffCommand(val id: String, val action: HandoffAction, val queue: HandoffQueue?, val invalid: Boolean = false)
data class HandoffUpdate(val devices: List<HandoffDevice>, val command: HandoffCommand?)

private val localID = Regex("[A-Za-z0-9_-]{1,128}")
private const val maxTracks = 2000
private const val maxBytes = 700_000
private const val maxMs = 604_800_000L

private fun String.uuid(): String = lowercase().also { require(it.matches(mbid)) }
private fun String.bounded(limit: Int): String = also {
    require(length <= limit && encodeToByteArray(throwOnInvalidSequence = true).size <= limit)
}

// Status text is advisory. Truncate it on a complete character without rejecting a long track title.
private fun String.statusText(limit: Int): String {
    val bytes = take(limit).dropLastWhile { it.isHighSurrogate() }.encodeToByteArray()
    var end = minOf(limit, bytes.size)
    while (end < bytes.size && (bytes[end].toInt() and 0xc0) == 0x80) end--
    return bytes.decodeToString(endIndex = end)
}

private fun JSONObject.optional(key: String): String? =
    if (isNull(key)) null else requireNotNull(opt(key) as? String)
private fun JSONObject.text(key: String) = requireNotNull(optional(key)).bounded(1024)
private fun JSONObject.flag(key: String) = requireNotNull(opt(key) as? Boolean)
private fun JSONObject.integer(key: String): Long {
    val value = requireNotNull(opt(key) as? Number)
    return value.toLong().also { require(it.toDouble() == value.toDouble()) }
}
private fun JSONObject.number(key: String): Int? = if (isNull(key)) null else
    integer(key).also { require(it in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) }.toInt()
private fun JSONObject.measure(key: String): Double? = if (isNull(key)) null else
    requireNotNull(opt(key) as? Number).toDouble().also { require(it.isFinite()) }
private fun String.local(): String = also { require(matches(localID)) }
private fun JSONObject.transferID(key: String, musicBrainz: Boolean = false) =
    optional(key)?.takeUnless { it.isEmpty() }?.let { if (musicBrainz) it.uuid() else it.local() }
private fun String?.transferMbid() = this?.lowercase()?.takeIf(mbid::matches)

// Explicit allowlist in both directions. Never send stream URLs, artwork, device paths or credentials.
private fun Track.transferRow(): JSONObject {
    val duration = durationSeconds?.also { require(it in 0.0..604800.0) }
    val row = JSONObject().put("id", id.local()).put("title", title.bounded(1024))
        .put("artist", artist.bounded(1024)).put("album", album.bounded(1024))
        .put("album_id", albumId.takeIf { it.isNotEmpty() }?.local())
        .put("artist_id", artistId?.takeIf { it.isNotEmpty() }?.local())
        .put("artist_mbid", seed?.artist.transferMbid())
        .put("release_group_mbid", seed?.album.transferMbid())
        .put("recording_mbid", seed?.recording.transferMbid())
        .put("duration", duration).put("format", format?.bounded(64))
        .put("track_number", trackNumber).put("disc_number", discNumber)
    fun gain(key: String, value: Double?) {
        if (value != null) {
            require(value.isFinite())
            row.put(key, value)
        }
    }
    gain("replaygain_track_gain", loudness.trackGain)
    gain("replaygain_track_peak", loudness.trackPeak)
    gain("replaygain_album_gain", loudness.albumGain)
    gain("replaygain_album_peak", loudness.albumPeak)
    return row
}

private fun JSONObject.transferTrack(): Track {
    val artist = transferID("artist_mbid", true)
    val album = transferID("release_group_mbid", true)
    val recording = transferID("recording_mbid", true)
    val seed = if (artist == null && album == null && recording == null) null else RadioSeed(artist, album, recording, null)
    return Track(text("id").local(), text("title"), text("artist"), text("album"), transferID("album_id").orEmpty(),
        measure("duration")?.also { require(it in 0.0..604800.0) },
        Loudness(measure("replaygain_track_gain"), measure("replaygain_track_peak"),
            measure("replaygain_album_gain"), measure("replaygain_album_peak")),
        seed, number("track_number"), number("disc_number"), transferID("artist_id"), format = optional("format")?.bounded(64))
}

/** A complete, bounded playback snapshot. Keep occurrence order even when track IDs repeat. */
class HandoffQueue private constructor(val snapshot: QueueSnapshot, val playing: Boolean) {
    internal fun payload(): JSONObject {
        val tracks = JSONArray()
        for (track in snapshot.tracks) tracks.put(track.transferRow())
        return JSONObject().put("index", snapshot.index).put("playing", playing)
            .put("position_ms", snapshot.offsetMs).put("tracks", tracks)
    }

    companion object {
        fun capture(snapshot: QueueSnapshot, playing: Boolean): HandoffQueue? {
            if (snapshot.next != null || snapshot.windowStart != 0 || snapshot.station != null ||
                snapshot.tracks.size !in 1..maxTracks || snapshot.index !in snapshot.tracks.indices ||
                snapshot.offsetMs !in 0..maxMs) return null
            return try {
                val copy = HandoffQueue(snapshot.copy(tracks = snapshot.tracks.toList()), playing)
                copy.payload().toString().bounded(maxBytes)
                copy
            } catch (_: Exception) { null }
        }

        internal fun read(queue: JSONObject): HandoffQueue {
            val rows = queue.getJSONArray("tracks")
            require(rows.length() in 1..maxTracks)
            queue.toString().bounded(maxBytes)
            val index = queue.integer("index")
            val ms = queue.integer("position_ms")
            require(index in 0L until rows.length().toLong() && ms in 0..maxMs)
            val songs = List(rows.length()) { rows.getJSONObject(it).transferTrack() }
            return HandoffQueue(QueueSnapshot(songs, index.toInt(), ms, 0, null), queue.flag("playing"))
        }
    }
}

private fun JSONObject.handoffCommand(): HandoffCommand {
    val id = text("id").uuid()
    val name = text("action")
    val action = HandoffAction.entries.first { it.name.lowercase() == name }
    // Only an absent or null queue asks the source to release playback. A broken destination
    // payload must get an error receipt instead of pausing and exporting this listener's queue.
    if (isNull("queue")) return HandoffCommand(id, action, null)
    val incoming = if (action != HandoffAction.Transfer) null else try {
        HandoffQueue.read(getJSONObject("queue"))
    } catch (_: Exception) { null }
    return HandoffCommand(id, action, incoming, invalid = incoming == null)
}

private fun HandoffReceipt.payload(): JSONObject {
    require(queue == null || error == null)
    return JSONObject().put("id", id.uuid()).put("error", error?.statusText(180)).put("queue", queue?.payload())
}

// No background registration. The opted-in player owns the session ID, polling and receipts.
suspend fun DroppedNeedle.Session.handoffSync(id: String, name: String, playing: Boolean, canTransfer: Boolean,
                                              title: String?, receipt: HandoffReceipt? = null,
                                              disconnect: Boolean = false): HandoffUpdate? = withContext(Dispatchers.Default) {
    val deviceName = name.trim().statusText(60)
    require(deviceName.isNotBlank())
    val body = JSONObject().put("id", id.uuid()).put("name", deviceName)
        .put("playing", !disconnect && playing).put("can_transfer", !disconnect && canTransfer)
    if (disconnect) body.put("disconnect", true)
    else body.put("title", title?.statusText(1024)).put("receipt", receipt?.payload())
    val response = mutate("POST", listOf("playback", "devices", "sync"), body)
    ensureActive()
    when (response.status) {
        403, 404, 405, 501 -> return@withContext null
        401 -> throw SessionExpired()
        200 -> Unit
        else -> throw IOException()
    }
    val result = response.json()
    val rows = result.getJSONArray("devices")
    val devices = List(rows.length()) {
        val device = rows.getJSONObject(it)
        HandoffDevice(device.text("id").uuid(), device.text("name").statusText(60), device.flag("playing"),
            device.flag("can_transfer"), device.flag("busy"), device.optional("title")?.statusText(1024),
            device.optional("error")?.statusText(180))
    }
    require(devices.distinctBy { it.id }.size == devices.size)
    val command = if (disconnect || result.isNull("command")) null else result.getJSONObject("command").handoffCommand()
    HandoffUpdate(devices, command)
}

suspend fun DroppedNeedle.Session.handoffControl(target: String, action: HandoffAction,
                                                 destination: String? = null): Unit = withContext(Dispatchers.Default) {
    val source = target.uuid()
    val receiver = destination?.uuid()
    require((action == HandoffAction.Transfer) == (receiver != null) && receiver != source)
    val body = JSONObject().put("id", UUID.randomUUID().toString()).put("target", source)
        .put("action", action.name.lowercase()).put("destination", receiver)
    val response = mutate("POST", listOf("playback", "devices", "control"), body)
    ensureActive()
    if (response.status == 401) throw SessionExpired()
    if (response.status != 204) throw IOException()
}
