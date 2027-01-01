package app.otohari.playback

import app.otohari.core.Track
import app.otohari.core.continuesAlbum

/** Identity is per queue entry, even when two entries refer to the same file. */
internal class AudioEntry(val track: Track) {
    val recovery = StreamRecovery()
    @Volatile var sourceMime: String? = null
    @Volatile var buffer: SongSpool? = null
    @Volatile var localFile = false
    @Volatile var localMeasurement: LocalLoudness.Measurement? = null
    @Volatile var converted = false
    @Volatile var compatibility: DecoderRecovery? = null
    @Volatile var signal: StreamInfo? = null
    // Only lengths published by the source seek map. Media3 may estimate the length of a short segment at EOF.
    @Volatile var mappedDurationMs: Long = 0
}

/** Immutable snapshot shared with the audio thread. Only automatic advances inherit a prepared intro. */
internal class AlbumJoins(
    private val current: AudioEntry? = null,
    private val upcoming: AudioEntry? = null,
    private val inherited: Boolean = false
) {
    fun prepare(from: AudioEntry?, to: AudioEntry?, shuffled: Boolean, smart: Boolean = false): AlbumJoins {
        val join = to?.takeIf { smart || from?.track?.continuesAlbum(it.track, shuffled) == true }
        return AlbumJoins(from, join, from === current && inherited)
    }

    fun arrive(entry: AudioEntry?, automatic: Boolean) =
        AlbumJoins(entry, null, automatic && entry != null && entry === upcoming)

    fun restarted() = AlbumJoins(current, upcoming, false)
    fun keepIntro(entry: AudioEntry) = entry === upcoming || entry === current && inherited
    fun keepTail(entry: AudioEntry) = entry === current && upcoming != null
}
