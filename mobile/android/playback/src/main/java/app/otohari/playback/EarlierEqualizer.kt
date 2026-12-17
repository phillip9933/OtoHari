package app.otohari.playback

import android.content.SharedPreferences
import app.otohari.core.EarlierPlaybackOwner
import app.otohari.core.SoundSettings
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID
import kotlin.math.ln
import kotlin.math.roundToInt

/** Read-only. Never install audio boosts just because an older store exists. */
data class EarlierEqualizer internal constructor(
    val music: String?, val defaults: EarlierCurve?, val output: EarlierCurve?
) {
    internal companion object {
        fun read(old: SharedPreferences, owner: EarlierPlaybackOwner?, device: AudioOutput?): EarlierEqualizer? {
            val rows = old.all
            val music = owner?.let {
                val bytes = (it.server.trimEnd('/') + "\n" + it.user).toByteArray()
                val id = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { b -> "%02x".format(b) }
                val raw = rows["music.$id"] as? String ?: return@let null
                preset(raw)
            }
            fun curve(prefix: String, output: String?): EarlierCurve? {
                val raw = rows[prefix + "curve"] as? String ?: return null
                val enabled = rows[prefix + "enabled"] as? Boolean ?: return null
                return EarlierCurve.read(raw, enabled, output)
            }
            val defaults = curve("", null)
            val route = device?.earlierId?.let { curve("$it.", device.key) }
            return if (music == null && defaults == null && route == null) null
                else EarlierEqualizer(music, defaults, route)
        }

        fun preset(raw: String): String? {
            if (raw.length > 1024) return null
            val row = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val name = row.opt("preset") as? String ?: return null
            val bands = SoundSettings.presets[name] ?: return null
            val values = row.optJSONArray("levels") ?: return null
            return name.takeIf {
                values.length() == bands.size && bands.indices.all { values.opt(it) == bands[it] * 100 }
            }
        }

        // 1.8 used the untrimmed product when Android withheld the address.
        fun routeId(type: Int, address: String, product: String) =
            UUID.nameUUIDFromBytes(("$type:" + address.ifEmpty { product }).toByteArray()).toString()
    }
}

data class EarlierCurve internal constructor(
    val settings: SoundSettings, val estimated: Boolean, internal val outputKey: String?
) {
    internal companion object {
        /** Android 1.8 used hardware-dependent center frequencies (mHz) and millibels.
         * Interpolate gain in octaves. Never exceed the saved range or the native ±12 dB. */
        fun read(raw: String, enabled: Boolean, output: String?): EarlierCurve? {
            if (raw.length > 4096) return null
            val row = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            // Assigning a separate output before the first edit saved an empty flat curve.
            if (output != null && row.length() == 0 && !enabled) return EarlierCurve(SoundSettings(), false, output)
            if (row.length() !in 1..64) return null
            val samples = java.util.TreeMap<Int, Int>()
            for (key in row.keys()) {
                val hz = key.toIntOrNull()?.takeIf { it in 1..100_000_000 && it.toString() == key } ?: return null
                val gain = row.opt(key) as? Int ?: return null
                if (gain !in -2400..2400) return null
                samples[hz] = gain
            }
            val centers = SoundSettings.bands.map { it * 1000 }
            val exact = centers == samples.keys.toList() && samples.values.all { it % 100 == 0 && it in -1200..1200 }
            val levels = centers.map { hz ->
                val left = samples.floorKey(hz) ?: samples.firstKey()
                val right = samples.ceilingKey(hz) ?: samples.lastKey()
                val start = samples.getValue(left)
                val mix = if (left == right) 0.0 else ln(hz.toDouble() / left) / ln(right.toDouble() / left)
                ((start + (samples.getValue(right) - start) * mix) / 100.0).roundToInt().coerceIn(-12, 12)
            }
            return EarlierCurve(SoundSettings(enabled = enabled, levels = levels), !exact, output)
        }
    }
}
