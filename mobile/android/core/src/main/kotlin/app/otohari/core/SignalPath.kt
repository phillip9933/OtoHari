package app.otohari.core

import org.json.JSONObject
import org.json.JSONArray

private val signalValues = listOf(InterfaceLabel.SignalManual, InterfaceLabel.SignalAuto, InterfaceLabel.SignalCache,
    InterfaceLabel.SignalConverted, InterfaceLabel.SignalOriginal, InterfaceLabel.SignalNetwork, InterfaceLabel.SignalDN,
    InterfaceLabel.SignalMobile, InterfaceLabel.SignalUnknownMobile, InterfaceLabel.SignalRequestOriginal,
    InterfaceLabel.SignalFileDirect, InterfaceLabel.SignalFileLive, InterfaceLabel.SignalFileDeclined,
    InterfaceLabel.SignalDisabled, InterfaceLabel.PinTrack, InterfaceLabel.MiniAlbum)
    .associateBy { it.text(AppLanguage.en) }

fun AppLanguage.signalValue(source: String) = signalValues[source]?.let { this[it] } ?: source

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

/** DN library measurements. Never infer these from the currently playing stream. */
@ConsistentCopyVisibility
data class SourceAudio internal constructor(
    val sampleRate: Int?, val depth: Int?, val bitrate: Int?, val channels: Int?, val bytes: Long?
) {
    internal fun write(row: JSONObject) {
        row.put("sample_rate", sampleRate).put("bit_depth", depth).put("bit_rate", bitrate)
            .put("channels", channels).put("file_size_bytes", bytes)
    }
}

internal fun JSONObject.sourceAudio(): SourceAudio? {
    fun tag(name: String, max: Int): Int? = (opt(name) as? Number)?.toDouble()
        ?.takeIf { it in 1.0..max.toDouble() && it % 1.0 == 0.0 }?.toInt()
    val rate = tag("sample_rate", 1_000_000)
    val depth = tag("bit_depth", 64)
    val bitrate = tag("bit_rate", 100_000)
    val channels = tag("channels", 64)
    val bytes = when (val size = opt("file_size_bytes")) {
        is Long -> size.takeIf { it > 0 }
        is Int -> size.toLong().takeIf { it > 0 }
        else -> null
    }
    if (rate == null && depth == null && bitrate == null && channels == null && bytes == null) return null
    return SourceAudio(rate, depth, bitrate, channels, bytes)
}

private val losslessAlbumFormats = setOf("FLAC", "ALAC", "WAV", "PCM", "AIFF", "APE", "WAVPACK-LOSSLESS")

/** Evaluate each file or decoder format independently, before its measurements become display text. */
enum class SignalFidelity {
    Unknown, Standard, Lossless, HiRes;

    val isLossless get() = this == Lossless || this == HiRes

    companion object {
        fun from(codec: String?, rate: Int?, depth: Int?): SignalFidelity = when (codec?.trim()?.uppercase()) {
            in losslessAlbumFormats, "DSD" ->
                if ((depth ?: 0) in 17..64 || (rate ?: 0) in 48_001..1_000_000) HiRes else Lossless
            "MP3", "AAC", "OPUS", "VORBIS" -> Standard
            else -> Unknown
        }
    }
}

/** A partial page or the first song alone cannot establish album-wide quality. */
fun albumQuality(tracks: List<Track>, language: AppLanguage, paged: Boolean, total: Int?): String? {
    if (paged || tracks.isEmpty() || (total != null && total > tracks.size)) return null
    val formats = tracks.map { it.format?.trim()?.uppercase()?.takeIf(String::isNotEmpty) }.toSet()
    if (formats.any { it !in losslessAlbumFormats }) return formats.singleOrNull()
    val high = tracks.all { (it.sourceAudio?.depth ?: 0) > 16 || (it.sourceAudio?.sampleRate ?: 0) > 48_000 }
    return language[if (high) InterfaceLabel.AlbumHiRes else InterfaceLabel.AlbumLossless]
}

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
    val codec = listOf(row?.opt("format"), row?.opt("file_format"), track.format, saved?.format)
        .firstNotNullOfOrNull { (it as? String)?.trim()?.takeIf { label -> label.matches(Regex("[a-zA-Z0-9+._ -]{1,32}")) } }
        ?.uppercase()
    // Avoid combining measurements from two different encodings of the same ID.
    private fun metadata(song: Track?): SourceAudio? = song?.sourceAudio?.takeIf {
        codec == null || song.format?.trim()?.uppercase() == codec
    }
    private val original = row?.sourceAudio() ?: metadata(track) ?: metadata(saved)
    val bytes = original?.bytes
    val sampleRate = original?.sampleRate
    val channels = original?.channels
    val depth = original?.depth
    val bitrate = original?.bitrate
    val hasCredits get() = artist != null || album != null || albumArtist != null || genre != null ||
        year != null || disc != null || number != null || added != null
    val fidelity get() = SignalFidelity.from(codec, sampleRate, depth)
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
