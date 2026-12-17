package app.otohari.core

import org.json.JSONObject
import kotlin.math.pow

enum class ReplayGain { Off, Track, Album }

data class Loudness(val trackGain: Double? = null, val trackPeak: Double? = null,
                    val albumGain: Double? = null, val albumPeak: Double? = null) {
    fun filling(other: Loudness) = Loudness(trackGain ?: other.trackGain, trackPeak ?: other.trackPeak,
        albumGain ?: other.albumGain, albumPeak ?: other.albumPeak)

    fun factor(mode: ReplayGain): Double {
        if (mode == ReplayGain.Off) return 1.0
        val album = mode == ReplayGain.Album && albumGain != null
        val db = (if (album) albumGain else trackGain) ?: return 1.0
        val peak = if (album) albumPeak ?: trackPeak else trackPeak ?: albumPeak
        val scale = 10.0.pow(db.coerceIn(-60.0, 60.0) / 20)
        return if (peak != null && peak > 0) minOf(scale, 1 / peak) else scale
    }

    internal fun json() = if (this == Loudness()) null else JSONObject()
        .put("track_gain_db", trackGain).put("album_gain_db", albumGain)
        .put("track_peak", trackPeak).put("album_peak", albumPeak)

    companion object {
        fun fromTags(fields: Map<String, String>): Loudness {
            fun value(key: String) = fields["REPLAYGAIN_$key"]?.trim()?.lowercase()?.removeSuffix("db")
                ?.trim()?.toDoubleOrNull()?.takeIf(Double::isFinite)
            return Loudness(value("TRACK_GAIN"), value("TRACK_PEAK")?.takeIf { it > 0 },
                value("ALBUM_GAIN"), value("ALBUM_PEAK")?.takeIf { it > 0 })
        }
    }
}

internal fun JSONObject?.loudness(library: Boolean = false): Loudness {
    fun value(key: String) = (this?.opt(if (library) "replaygain_" + key.removeSuffix("_db") else key)
        as? Number)?.toDouble()?.takeIf(Double::isFinite)
    return Loudness(value("track_gain_db"), value("track_peak")?.takeIf { it > 0 },
        value("album_gain_db"), value("album_peak")?.takeIf { it > 0 })
}

data class SoundSettings(val gain: ReplayGain = ReplayGain.Off, val enabled: Boolean = false,
                         val levels: List<Int> = presets.getValue("Flat")) {
    init { require(levels.size == 10 && levels.all { it in -12..12 }) }
    val active get() = if (enabled) levels else presets.getValue("Flat")
    fun adjust(band: Int, delta: Int): SoundSettings {
        require(delta in -1..1)
        return copy(levels = levels.toMutableList().apply { this[band] = (this[band] + delta).coerceIn(-12, 12) })
    }

    companion object {
        val bands = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
        val presets = mapOf(
            "Flat" to listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
            "Rock" to listOf(5, 4, 3, 1, -1, 1, 3, 4, 5, 5),
            "Pop" to listOf(-1, 1, 3, 4, 3, 0, -1, -1, 2, 3),
            "Jazz" to listOf(3, 2, 1, 2, -1, -1, 0, 1, 3, 4),
            "Classical" to listOf(4, 3, 2, 1, -1, -1, 0, 2, 3, 4),
            "Bass Boost" to listOf(8, 6, 4, 2, 0, 0, 0, 0, 0, 0),
            "Treble Boost" to listOf(0, 0, 0, 0, 0, 0, 2, 4, 6, 8),
            "Vocal" to listOf(-2, -1, 0, 2, 4, 4, 3, 1, 0, -1),
            "Electronic" to listOf(5, 4, 2, 0, -2, 1, 3, 4, 5, 4),
            "Acoustic" to listOf(3, 2, 1, 1, 0, 0, 1, 2, 3, 2),
        )
    }
}
