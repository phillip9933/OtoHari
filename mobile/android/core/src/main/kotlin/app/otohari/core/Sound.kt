package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.pow

enum class ReplayGain { Off, Track, Album }

enum class CrossfeedMode(
    val title: String,
    val feedDb: Double,
    val cutoffHz: Double,
    val delayUs: Int
) {
    Off("Off", 0.0, 0.0, 0),
    Subtle("Subtle (Bauer)", -9.5, 700.0, 260),
    Natural("Natural (Chu Moy)", -6.0, 700.0, 260),
    Strong("Strong (Jan Meier)", -4.5, 650.0, 300)
}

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

    /**
     * Computes ReplayGain + preamp scale factor with optional peak headroom clamping.
     * Tracks with applicable RG tags receive [SoundSettings.replayGainPreampDb];
     * untagged tracks receive [SoundSettings.untaggedPreampDb].
     */
    fun factor(settings: SoundSettings): Double {
        if (settings.gain == ReplayGain.Off) return 1.0
        val album = settings.gain == ReplayGain.Album && albumGain != null
        val db = if (album) albumGain else trackGain
        val peak = if (album) albumPeak ?: trackPeak else trackPeak ?: albumPeak
        val totalDb = if (db != null) db + settings.replayGainPreampDb else settings.untaggedPreampDb.toDouble()
        val scale = 10.0.pow(totalDb.coerceIn(-60.0, 60.0) / 20.0)
        return if (settings.preventClipping && peak != null && peak > 0) minOf(scale, 1.0 / peak) else scale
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

data class SoundSettings @JvmOverloads constructor(
    val gain: ReplayGain = ReplayGain.Off,
    val enabled: Boolean = false,
    val levels: List<Int> = presets.getValue("Flat"),
    val crossfeed: CrossfeedMode = CrossfeedMode.Off,
    val monoDownmix: Boolean = false,
    val balance: Float = 0.0f,
    val replayGainPreampDb: Float = 0f,
    val untaggedPreampDb: Float = 0f,
    val preventClipping: Boolean = true,
    val skipSilence: Boolean = false,
    val silenceThresholdDb: Float = -46f,
    val silenceMinMs: Int = 300,
    val parametric: ParametricEQ? = null
) {
    init {
        require(levels.size == 10 && levels.all { it in -12..12 })
        require(balance.isFinite() && balance in -1.0f..1.0f)
        require(replayGainPreampDb.isFinite() && replayGainPreampDb in -12f..12f)
        require(untaggedPreampDb.isFinite() && untaggedPreampDb in -12f..12f)
        require(silenceThresholdDb.isFinite() && silenceThresholdDb in -60f..-30f)
        require(silenceMinMs in 150..1000)
    }

    val active get() = if (enabled) levels else presets.getValue("Flat")
    val effectiveCrossfeed get() = if (monoDownmix) CrossfeedMode.Off else crossfeed
    val hasActiveEqualizer get() = parametric != null || (enabled && levels.any { it != 0 })
    val hasActiveDsp: Boolean
        get() = hasActiveEqualizer || gain != ReplayGain.Off || effectiveCrossfeed != CrossfeedMode.Off ||
            monoDownmix || abs(balance) > 0.001f || skipSilence

    fun adjust(band: Int, delta: Int): SoundSettings {
        require(delta in -1..1)
        return copy(levels = levels.toMutableList().apply { this[band] = (this[band] + delta).coerceIn(-12, 12) })
    }

    fun json(): JSONObject = JSONObject().apply {
        put("gain", gain.name)
        put("enabled", enabled)
        put("levels", JSONArray(levels))
        put("crossfeed", crossfeed.name)
        put("monoDownmix", monoDownmix)
        put("balance", balance.toDouble())
        put("replayGainPreampDb", replayGainPreampDb.toDouble())
        put("untaggedPreampDb", untaggedPreampDb.toDouble())
        put("preventClipping", preventClipping)
        put("skipSilence", skipSilence)
        put("silenceThresholdDb", silenceThresholdDb.toDouble())
        put("silenceMinMs", silenceMinMs)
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

        fun fromJson(json: JSONObject?): SoundSettings {
            if (json == null) return SoundSettings()
            val gain = ReplayGain.entries.firstOrNull { it.name == json.optString("gain") } ?: ReplayGain.Off
            val enabled = json.optBoolean("enabled", false)
            val arr = json.optJSONArray("levels")
            val levels = if (arr != null && arr.length() == 10) {
                List(10) { idx -> (arr.optInt(idx, 0)).coerceIn(-12, 12) }
            } else presets.getValue("Flat")
            val crossfeed = CrossfeedMode.entries.firstOrNull { it.name == json.optString("crossfeed") } ?: CrossfeedMode.Off
            val monoDownmix = json.optBoolean("monoDownmix", false)
            val balance = json.optDouble("balance", 0.0).takeIf { it.isFinite() }?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
            val rgPreamp = json.optDouble("replayGainPreampDb", 0.0).takeIf { it.isFinite() }?.toFloat()?.coerceIn(-12f, 12f) ?: 0f
            val untaggedPreamp = json.optDouble("untaggedPreampDb", 0.0).takeIf { it.isFinite() }?.toFloat()?.coerceIn(-12f, 12f) ?: 0f
            val preventClipping = json.optBoolean("preventClipping", true)
            val skipSilence = json.optBoolean("skipSilence", false)
            val silenceThresholdDb = json.optDouble("silenceThresholdDb", -46.0).takeIf { it.isFinite() }?.toFloat()?.coerceIn(-60f, -30f) ?: -46f
            val silenceMinMs = json.optInt("silenceMinMs", 300).coerceIn(150, 1000)
            return SoundSettings(
                gain = gain,
                enabled = enabled,
                levels = levels,
                crossfeed = crossfeed,
                monoDownmix = monoDownmix,
                balance = balance,
                replayGainPreampDb = rgPreamp,
                untaggedPreampDb = untaggedPreamp,
                preventClipping = preventClipping,
                skipSilence = skipSilence,
                silenceThresholdDb = silenceThresholdDb,
                silenceMinMs = silenceMinMs
            )
        }
    }
}
