package app.otohari.core

import org.json.JSONObject
import kotlin.math.roundToLong

enum class Codec { Original, MP3, Opus }

data class StreamQuality(val codec: Codec = Codec.Original, val kbps: Int = 192) {
    init { require(kbps in rates) }
    val key get() = "${codec.name}-$kbps"
    companion object {
        val rates = listOf(64, 96, 128, 160, 192, 256, 320)
        fun parse(key: String?) = runCatching {
            val parts = requireNotNull(key).split("-")
            require(parts.size == 2)
            StreamQuality(Codec.valueOf(parts[0]), parts[1].toInt())
        }.getOrDefault(StreamQuality())
    }
}

data class StreamProfiles(val wifi: StreamQuality = StreamQuality(), val cellular: StreamQuality = StreamQuality())

// Catalog, playlist and radio responses use different keys for seconds.
internal fun JSONObject.duration(): Double? {
    fun seconds(key: String) = optDouble(key, 0.0).takeIf { it > 0 && it <= 604800 }
    return seconds("duration_seconds") ?: seconds("duration") ?: seconds("duration_s")
}

fun durationFromSearch(id: String, data: ByteArray): Long? = runCatching {
    val rows = JSONObject(data.decodeToString()).getJSONArray("items")
    val seconds = rows.objects().firstOrNull { it.optString("id") == id }?.duration() ?: return null
    (seconds * 1_000_000).roundToLong()
}.getOrNull()
