package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import org.json.JSONObject

class SoundUnavailable(disabled: Boolean = false) : IOException(
    AppLanguage.en[if (disabled) InterfaceLabel.EarOff else InterfaceLabel.EarNoData]
) {
    val label = if (disabled) InterfaceLabel.EarOff else InterfaceLabel.EarNoData
}

data class SoundMatch(val track: Track, private val similarity: InterfaceLabel?, val tags: List<String>) {
    fun closeness(language: AppLanguage) = similarity?.let { language[it] }.orEmpty()
    val closeness get() = closeness(AppLanguage.en)
}

private fun benchTrack(row: JSONObject): Track? {
    fun local(key: String) = (row.opt(key) as? String)?.let { runCatching { identifier(it) }.getOrNull() }
    val id = local("track_id") ?: return null
    return Track(id, row.opt("title") as? String ?: "", row.opt("artist_name") as? String ?: "",
        row.opt("album_title") as? String ?: "", local("album_id").orEmpty(), row.duration(), row.loudness(true), row.seed(),
        year = row.releaseYear(), format = row.sourceFormat(), sourceAudio = row.sourceAudio())
}

internal fun soundSeed(document: JSONObject): Track? {
    val section = document.optJSONArray("sections").objects().mapNotNull { it.optJSONObject("content") }
        .firstOrNull { it.optString("shape") == "sound_bench" } ?: return null
    return section.optJSONObject("sound_bench")?.optJSONObject("seed")?.let(::benchTrack)
}

internal fun similarMatches(seed: String, response: JSONObject) = response.getJSONArray("tracks").objects().mapNotNull { row ->
    val song = benchTrack(row)?.takeUnless { it.id == seed } ?: return@mapNotNull null
    val closeness = when (row.optString("closeness")) {
        "very_close" -> InterfaceLabel.EarVeryClose
        "close" -> InterfaceLabel.EarClose
        "further" -> InterfaceLabel.EarFurther
        else -> null
    }
    val tags = row.optJSONArray("shared_tags")
    SoundMatch(song, closeness, (0 until (tags?.length() ?: 0)).mapNotNull {
        (tags?.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty)
    }.distinct().take(6))
}.distinctBy { it.track.id }

// Normalize both tracks together. The values are model measurements, not a timeline or EQ bands.
class SoundComparison internal constructor(first: List<Double>, second: List<Double>) {
    val seed: List<Float>
    val match: List<Float>
    init {
        val values = first + second
        require(first.size == 200 && second.size == 200 && values.all(Double::isFinite))
        val low = values.min()
        val range = values.max() - low
        require(range.isFinite())
        fun normalized(row: List<Double>) = row.map { if (range == 0.0) .5f else ((it - low) / range).toFloat() }
        seed = normalized(first)
        match = normalized(second)
    }
}

suspend fun DroppedNeedle.Session.compareSound(first: String, second: String) = coroutineScope {
    suspend fun measures(id: String): List<Double> {
        val raw = read("library/tracks/" + identifier(id) + "/sound").getJSONArray("measures")
        require(raw.length() == 200)
        return List(200) { (raw.get(it) as Number).toDouble() }
    }
    val a = async { measures(first) }
    val b = async { measures(second) }
    SoundComparison(a.await(), b.await())
}
