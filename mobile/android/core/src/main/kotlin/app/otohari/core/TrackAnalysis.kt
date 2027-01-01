package app.otohari.core

import java.util.Locale
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Optional DN 3.6 measurements of the library file, never the decoded output or Smart Fade edges. */
class TrackAnalysis internal constructor(row: JSONObject) {
    val loudness = row.loudness()
    val waveform: List<Float>
    private val dr = row.measurement("dr_score", 0.0..100.0)
    private val range = row.measurement("lra_lu", 0.0..150.0)
    private val peak = row.measurement("true_peak_dbtp", -200.0..50.0)
    private val depth = row.measurement("effective_bit_depth", 1.0..64.0)?.takeIf { it % 1 == 0.0 }?.toInt()
    private val integrity = when (row.opt("flac_md5_status")) {
        "pass" -> InterfaceLabel.SignalFlacVerified
        "fail" -> InterfaceLabel.SignalFlacMismatch
        else -> null
    }

    init {
        val peaks = row.envelope("waveform_peaks")
        val rms = row.envelope("waveform_rms")
        waveform = if (peaks != null && rms != null) peaks.indices.map { (peaks[it] + rms[it]) / 2 }
            else peaks ?: rms ?: emptyList()
    }

    fun summary(language: AppLanguage): String {
        fun decimal(value: Double) = String.format(Locale.forLanguageTag(language.name), "%.1f", value)
        return listOfNotNull(
            dr?.let { language[InterfaceLabel.SignalDynamicRange] + " DR " + decimal(it) },
            range?.let { "LRA " + decimal(it) + " LU" },
            peak?.let { language[InterfaceLabel.SignalTruePeak] + " " + decimal(it) + " dBTP" },
            depth?.let { language[InterfaceLabel.SignalEffectiveDepth] + " " + it },
            integrity?.let { language[it] }
        ).joinToString(" · ")
    }
}

private fun JSONObject.measurement(key: String, limits: ClosedFloatingPointRange<Double>) =
    (opt(key) as? Number)?.toDouble()?.takeIf { it in limits }

private fun JSONObject.envelope(key: String): List<Float>? {
    val values = optJSONArray(key)?.takeIf { it.length() == 80 } ?: return null
    return List(80) {
        val value = (values.opt(it) as? Number)?.toDouble() ?: return null
        if (value !in 0.0..255.0 || value % 1 != 0.0) return null
        value.toFloat() / 255f
    }
}

// Share the short, authenticated lookup across ReplayGain, the waveform and Signal Path.
// A different track can load independently and a rescan is picked up after a minute.
internal class TrackAnalysisCache {
    private class Entry(val lock: Mutex = Mutex(), var loaded: Long = 0L, var value: TrackAnalysis? = null)
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    suspend fun read(id: String, fetch: suspend () -> TrackAnalysis): TrackAnalysis {
        val entry = synchronized(entries) {
            val item = entries.getOrPut(id) { Entry() }
            if (entries.size > 16) entries.remove(entries.keys.first())
            item
        }
        return entry.lock.withLock {
            entry.value?.takeIf { System.nanoTime() - entry.loaded < 60_000_000_000L }
                ?: fetch().also { entry.value = it; entry.loaded = System.nanoTime() }
        }
    }
}
