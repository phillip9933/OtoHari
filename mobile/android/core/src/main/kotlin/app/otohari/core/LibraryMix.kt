package app.otohari.core

import org.json.JSONObject
import org.json.JSONArray
import java.util.UUID

enum class MixMode { Artists, Albums }
private const val VARIOUS = "89ad4ac3-39f7-470e-963a-56509c546377"

data class MixSeed(val id: String, val title: String, val artist: String, val artistId: String) {
    internal fun valid(mode: MixMode) = id.matches(mbid) && title.isNotBlank() &&
        if (mode == MixMode.Artists) id == artistId && id != VARIOUS else artistId.isEmpty() || artistId.matches(mbid)
}
data class MixResults(val seeds: List<MixSeed>, val next: String?)

data class LibraryMix(val title: String, val mode: MixMode, val seeds: List<MixSeed>,
                      val id: String = UUID.randomUUID().toString(), internal val lastPlan: List<String> = emptyList()) {
    init {
        require(lastPlan.size <= 25 && lastPlan.distinct().size == lastPlan.size)
        require(id.matches(mbid) && title.isNotBlank() && title.length <= 120)
        require(seeds.size in 1..8 && seeds.distinctBy { it.id }.size == seeds.size && seeds.all { it.valid(mode) })
    }

    fun downloaded(available: Map<String, Track>) = lastPlan.mapNotNull { available[it] }

    val pin get() = Pin(Kind.CustomMix, id, title, "Mix · On this device")

    internal fun request(): JSONObject {
        val items = JSONArray()
        for (seed in seeds) {
            val row = JSONObject().put("artist_mbid", seed.artistId).put("artist_name", seed.artist)
            if (mode == MixMode.Albums) row.put("album_mbid", seed.id).put("album_name", seed.title)
            items.put(row)
        }
        return JSONObject().put("seed_type", "items").put("items", items).put("count", 25).put("mode", "library")
    }

    companion object {
        fun encode(mixes: List<LibraryMix>) = JSONArray().apply {
            mixes.forEach { mix ->
                val seeds = JSONArray()
                mix.seeds.forEach { seeds.put(JSONObject().put("id", it.id).put("title", it.title)
                    .put("artist", it.artist).put("artistId", it.artistId)) }
                put(JSONObject().put("id", mix.id).put("title", mix.title).put("mode", mix.mode.name).put("seeds", seeds).put("lastPlan", JSONArray(mix.lastPlan)))
            }
        }.toString()

        fun decode(value: String): List<LibraryMix> {
            val rows = JSONArray(value)
            return List(rows.length()) { i ->
                val row = rows.getJSONObject(i)
                val seeds = row.getJSONArray("seeds")
                require(seeds.length() in 1..8)
                LibraryMix(row.getString("title"), MixMode.valueOf(row.getString("mode")), List(seeds.length()) {
                    val seed = seeds.getJSONObject(it)
                    MixSeed(seed.getString("id"), seed.getString("title"), seed.getString("artist"), seed.getString("artistId"))
                }, row.getString("id"), row.optJSONArray("lastPlan")?.let { ids ->
                    require(ids.length() <= 25)
                    List(ids.length()) { ids.getString(it) }
                }.orEmpty())
            }.also { require(it.distinctBy { mix -> mix.id }.size == it.size) }
        }
    }
}

suspend fun DroppedNeedle.Session.mixSeeds(mode: MixMode, query: String, after: String? = null): MixResults {
    require(query.isNotBlank())
    val params = buildMap {
        put("q", query.trim())
        put("limit", "40")
        if (after != null) put("after", after)
    }
    val artists = mode == MixMode.Artists
    val data = read(if (artists) "library/artists" else "library/albums", params = params)
    val rows = data.getJSONArray("items")
    require(rows.length() <= 40)
    val next = if (data.isNull("next")) null else data.getString("next")
    require(next == null || next.length in 1..8192 && next != after)
    val seeds = rows.objects().mapNotNull {
        val artist = it.mbid("artist_mbid")
        val id = (if (artists) artist else it.mbid("release_group_mbid")) ?: return@mapNotNull null
        val name = (it.opt(if (artists) "name" else "title") as? String)?.trim() ?: return@mapNotNull null
        MixSeed(id, name, if (artists) name else (it.opt("artist_name") as? String).orEmpty(), artist.orEmpty())
            .takeIf { seed -> seed.valid(mode) }
    }.distinctBy { it.id }
    return MixResults(seeds, next)
}

suspend fun DroppedNeedle.Session.buildMix(mix: LibraryMix) = planRadio(mix.request())
