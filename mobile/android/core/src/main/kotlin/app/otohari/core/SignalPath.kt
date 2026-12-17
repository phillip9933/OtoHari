package app.otohari.core

import org.json.JSONObject
import org.json.JSONArray

/** Admin-only DN 3.5 aggregate. A successful empty map means zero. */
suspend fun DroppedNeedle.Session.serverPlays(track: Track): Long? {
    if (offlineOnly || read("me").opt("role") != "admin") return null
    val body = JSONObject().put("tracks", JSONArray(listOf(identifier(track.id))))
    val reply = mutate("POST", listOf("library", "play-totals"), body)
    if (reply.status != 200) return null
    val counts = reply.json().getJSONObject("tracks")
    if (!counts.has(track.id)) return 0L
    return when (val value = counts.get(track.id)) {
        is Int -> value.toLong()
        is Long -> value
        else -> null
    }?.takeIf { it >= 0 }
}

/** Only actual file, decoder or output metadata belongs here. A requested bitrate is a ceiling. */
fun audioDescription(codec: String?, rate: Int = 0, channels: Int = 0, depth: Int = 0, kbps: Int = 0): String =
    listOfNotNull(
        codec?.takeIf { it.isNotBlank() },
        depth.takeIf { it in 1..64 }?.let { "$it-bit" },
        rate.takeIf { it in 1..1_000_000 }?.let { "$it Hz" },
        when (channels) { 1 -> "Mono"; 2 -> "Stereo"; in 3..64 -> "$channels ch"; else -> null },
        kbps.takeIf { it in 1..100_000 }?.let { "$it kbps" }
    ).joinToString(" · ")

/** A read-only view of a single file. The current stream may be converted. */
class TrackReport internal constructor(track: Track, stored: Track?, row: JSONObject?) {
    constructor(track: Track, stored: Track? = null) : this(track, stored, null)

    private val saved = stored?.takeIf { it.id == track.id &&
        (track.albumId.isBlank() || it.albumId.isBlank() || it.albumId == track.albumId) }

    private fun text(vararg values: String?) = values.firstNotNullOfOrNull { it?.trim()?.takeIf(String::isNotEmpty) }
    private fun number(value: Any?, max: Int = Int.MAX_VALUE) = (value as? Number)?.toDouble()
        ?.takeIf { it >= 1 && it <= max && it % 1.0 == 0.0 }?.toInt()

    val artist = text(row?.opt("artist_name") as? String, track.artist, saved?.artist)
    val album = text(row?.opt("album_title") as? String, track.album, saved?.album)
    val albumArtist = text(row?.albumArtistName(), track.albumArtistName, saved?.albumArtistName)
    val genre = text(row.seed()?.genre, track.seed?.genre, saved?.seed?.genre)
    val year = row?.releaseYear() ?: track.year ?: saved?.year
    val disc = number(row?.opt("disc_number")) ?: track.discNumber ?: saved?.discNumber
    val number = number(row?.opt("track_number")) ?: track.trackNumber ?: saved?.trackNumber
    val added = (row?.dateAdded() ?: track.dateAdded ?: saved?.dateAdded)?.takeIf { it > 0 && it < 253402300800.0 }
    val duration = row?.duration() ?: track.durationSeconds ?: saved?.durationSeconds
    val bytes = (row?.opt("file_size_bytes") as? Number)?.toDouble()
        ?.takeIf { it > 0 && it < Long.MAX_VALUE.toDouble() && it % 1.0 == 0.0 }?.toLong()
    val codec = listOf(row?.opt("format"), row?.opt("file_format"), track.format, saved?.format)
        .firstNotNullOfOrNull { (it as? String)?.trim()?.takeIf { label -> label.matches(Regex("[a-zA-Z0-9+._ -]{1,32}")) } }
        ?.uppercase()
    val sampleRate = number(row?.opt("sample_rate"), 1_000_000)
    val channels = number(row?.opt("channels"), 64)
    val depth = number(row?.opt("bit_depth"), 64)
    val bitrate = number(row?.opt("bit_rate"), 100_000)
    val audio get() = audioDescription(codec, sampleRate ?: 0, channels ?: 0, depth ?: 0, bitrate ?: 0)
}

suspend fun DroppedNeedle.Session.trackReport(track: Track, saved: Track? = null): TrackReport? {
    if (offlineOnly) return null
    val row = trackDetails(track) ?: return null
    if (track.albumId.isNotBlank() && !row.isNull("album_id") && row.opt("album_id") != track.albumId) return null
    return TrackReport(track, saved, row)
}

suspend fun DroppedNeedle.Session.libraryAudio(track: Track): String? =
    trackReport(track)?.audio?.takeIf { it.isNotBlank() }
