package app.otohari.playback

import app.otohari.core.CrossfeedMode
import app.otohari.core.SoundSettings
import org.json.JSONObject
import kotlin.math.abs

/**
 * Global audio DSP and USB DAC configuration persisted independently of per-output EQ curves.
 */
data class AudioDspConfig(
    val crossfeed: CrossfeedMode = CrossfeedMode.Off,
    val monoDownmix: Boolean = false,
    val balance: Float = 0.0f,
    val replayGainPreampDb: Float = 0f,
    val untaggedPreampDb: Float = 0f,
    val preventClipping: Boolean = true,
    val skipSilence: Boolean = false,
    val silenceThresholdDb: Float = -46f,
    val silenceMinMs: Int = 300,
    val usbExclusiveMode: Boolean = false
) {
    val sanitized: AudioDspConfig
        get() = copy(
            balance = if (balance.isFinite()) balance.coerceIn(-1.0f, 1.0f) else 0f,
            replayGainPreampDb = if (replayGainPreampDb.isFinite()) replayGainPreampDb.coerceIn(-12f, 12f) else 0f,
            untaggedPreampDb = if (untaggedPreampDb.isFinite()) untaggedPreampDb.coerceIn(-12f, 12f) else 0f,
            silenceThresholdDb = if (silenceThresholdDb.isFinite()) silenceThresholdDb.coerceIn(-60f, -30f) else -46f,
            silenceMinMs = silenceMinMs.coerceIn(150, 1000)
        )

    val effectiveCrossfeed: CrossfeedMode get() = if (monoDownmix) CrossfeedMode.Off else crossfeed

    val hasAnyDsp: Boolean
        get() = effectiveCrossfeed != CrossfeedMode.Off ||
            monoDownmix ||
            abs(balance) > 0.001f ||
            replayGainPreampDb != 0f ||
            untaggedPreampDb != 0f ||
            skipSilence

    fun applyTo(base: SoundSettings): SoundSettings {
        val clean = sanitized
        return base.copy(
            crossfeed = clean.crossfeed,
            monoDownmix = clean.monoDownmix,
            balance = clean.balance,
            replayGainPreampDb = clean.replayGainPreampDb,
            untaggedPreampDb = clean.untaggedPreampDb,
            preventClipping = clean.preventClipping,
            skipSilence = clean.skipSilence,
            silenceThresholdDb = clean.silenceThresholdDb,
            silenceMinMs = clean.silenceMinMs
        )
    }

    fun json(): JSONObject = JSONObject().apply {
        val clean = sanitized
        put("crossfeed", clean.crossfeed.name)
        put("monoDownmix", clean.monoDownmix)
        put("balance", clean.balance.toDouble())
        put("replayGainPreampDb", clean.replayGainPreampDb.toDouble())
        put("untaggedPreampDb", clean.untaggedPreampDb.toDouble())
        put("preventClipping", clean.preventClipping)
        put("skipSilence", clean.skipSilence)
        put("silenceThresholdDb", clean.silenceThresholdDb.toDouble())
        put("silenceMinMs", clean.silenceMinMs)
        put("usbExclusiveMode", clean.usbExclusiveMode)
    }

    companion object {
        fun fromJson(raw: String?): AudioDspConfig {
            if (raw.isNullOrBlank()) return AudioDspConfig()
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return AudioDspConfig()
            return fromJson(json)
        }

        fun fromJson(json: JSONObject?): AudioDspConfig {
            if (json == null) return AudioDspConfig()
            val crossfeed = CrossfeedMode.entries.firstOrNull { it.name == json.optString("crossfeed") }
                ?: CrossfeedMode.Off
            return AudioDspConfig(
                crossfeed = crossfeed,
                monoDownmix = json.optBoolean("monoDownmix", false),
                balance = json.optDouble("balance", 0.0).takeIf { it.isFinite() }?.toFloat() ?: 0f,
                replayGainPreampDb = json.optDouble("replayGainPreampDb", 0.0).takeIf { it.isFinite() }?.toFloat() ?: 0f,
                untaggedPreampDb = json.optDouble("untaggedPreampDb", 0.0).takeIf { it.isFinite() }?.toFloat() ?: 0f,
                preventClipping = json.optBoolean("preventClipping", true),
                skipSilence = json.optBoolean("skipSilence", false),
                silenceThresholdDb = json.optDouble("silenceThresholdDb", -46.0).takeIf { it.isFinite() }?.toFloat() ?: -46f,
                silenceMinMs = json.optInt("silenceMinMs", 300),
                usbExclusiveMode = json.optBoolean("usbExclusiveMode", false)
            ).sanitized
        }
    }
}

/**
 * Live USB DAC connection and bit-perfect handoff state surfaced to SignalPath and Settings UI.
 */
data class UsbDacState(
    val connected: Boolean = false,
    val deviceName: String? = null,
    val exclusiveRequested: Boolean = false,
    val bitPerfectActive: Boolean = false,
    val fallbackReason: String? = null,
    val sampleRateHz: Int = 0,
    val bitDepth: Int = 0,
    val encodingLabel: String? = null
) {
    fun formatSummary(): String? {
        if (sampleRateHz <= 0) return encodingLabel
        val rate = if (sampleRateHz % 1000 == 0) "${sampleRateHz / 1000} kHz"
        else String.format(java.util.Locale.US, "%.1f kHz", sampleRateHz / 1000.0)
        return listOfNotNull(rate, bitDepth.takeIf { it > 0 }?.let { "$it-bit" }, encodingLabel)
            .joinToString(" · ")
    }
}
