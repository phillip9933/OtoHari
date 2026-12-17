package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

data class AlbumProfile(val artist: Pin?, val stats: String, val group: String?, val radio: Pin?,
                        val copyLabel: String, val release: String?, val credit: String = "", val trackCount: Int? = null)
data class AlbumNotes(val summary: String, val tags: List<String>)
enum class Flame { Standout, WidelyPlayed }

suspend fun DroppedNeedle.Session.albumProfile(pin: Pin): AlbumProfile {
    require(pin.kind == Kind.Album)
    val row = read("library/albums", pin.id)
    require(row.getString("id") == pin.id)
    val seed = row.seed()
    val artist = (row.opt("artist_id") as? String)?.takeIf { runCatching { identifier(it) }.isSuccess }?.let {
        val name = (row.opt("artist_name") as? String)?.trim().orEmpty()
        if (name.isEmpty()) null else Pin(Kind.Artist, it, name, seed = seed?.artist?.let { id -> RadioSeed(id, null, null, null) })
    }
    val stats = buildList {
        row.optInt("year").takeIf { it in 1..9999 }?.let { add(it.toString()) }
        row.optInt("track_count").takeIf { it > 0 }?.let { add(if (it == 1) "1 track" else "$it tracks") }
        row.optDouble("total_duration_seconds").takeIf { it in 60.0..604800.0 }?.let { add((it / 60).toInt().toString() + " min") }
        (row.opt("edition_label") as? String)?.takeIf { it.isNotBlank() }?.let { add(it) }
    }.joinToString(" · ")
    return AlbumProfile(artist, stats, seed?.album, pin.copy(seed = seed).libraryRadio, row.copyLabel(), row.mbid("release_mbid"),
        (row.opt("artist_name") as? String)?.trim().orEmpty(), row.optInt("track_count").takeIf { it > 0 })
}

suspend fun DroppedNeedle.Session.albumNotes(group: String): AlbumNotes {
    require(group.matches(mbid))
    // Newer servers expose plain tags under about, older ones used Last.fm objects.
    val reply = mutate("GET", listOf("albums", group, "about"))
    val info = when (reply.status) {
        200 -> reply.json()
        404 -> read("albums/$group/lastfm")
        else -> throw java.io.IOException()
    }
    val tags = info.optJSONArray("tags") ?: JSONArray()
    return AlbumNotes((info.opt("summary") as? String)?.trim().orEmpty(), (0 until tags.length()).mapNotNull {
        val value = tags.opt(it)
        ((if (value is JSONObject) value.opt("name") else value) as? String)?.trim()?.takeIf(String::isNotEmpty)
    }.distinctBy { it.lowercase() })
}

private data class Counts(val id: String, val plays: Long, val listeners: Long)

private fun JSONObject.count(key: String): Long? {
    val value = opt(key) as? Number ?: return null
    return value.toLong().takeIf { it in 0..9007199254740991L && it.toDouble() == value.toDouble() }
}

/** Score distinct recordings across the complete album, matching DN's listener thresholds. */
internal fun popularity(ids: List<String>, counts: JSONObject, mode: String): Map<String, Flame> {
    if (ids.size < 2 || mode !in listOf("standouts", "all")) return emptyMap()
    val known = ids.mapNotNull { id ->
        val row = counts.optJSONObject(id) ?: return@mapNotNull null
        Counts(id, row.count("listens") ?: return@mapNotNull null, row.count("listeners") ?: return@mapNotNull null)
    }
    val result = mutableMapOf<String, Flame>()
    known.filter { it.plays > 0 && it.listeners >= 10 }
        .sortedWith(compareByDescending<Counts> { it.plays }.thenByDescending { it.listeners }.thenBy { it.id })
        .take(minOf(3, (ids.size + 3) / 4)).forEach { result[it.id] = Flame.Standout }
    val values = known.map { it.listeners }.filter { it > 0 }.sorted()
    if (mode == "all" && values.size >= 3) {
        val threshold = maxOf(10000L, values[values.size / 2] + values[(values.size - 1) / 2])
        known.filter { it.listeners >= threshold }.forEach { result[it.id] = Flame.WidelyPlayed }
    }
    return result
}

suspend fun DroppedNeedle.Session.albumFlames(tracks: List<Track>): Map<String, Flame> {
    val tiers = recordingFlames(tracks.mapNotNull { it.seed?.recording })
    return tracks.mapNotNull { song -> tiers[song.seed?.recording]?.let { song.id to it } }.toMap()
}

suspend fun DroppedNeedle.Session.editionFlames(songs: List<EditionSong>): Map<String, Flame> =
    recordingFlames(songs.mapNotNull { it.recording })

private suspend fun DroppedNeedle.Session.recordingFlames(recordings: List<String>): Map<String, Flame> {
    val ids = recordings.distinct().sorted()
    if (ids.size !in 2..1000) return emptyMap()
    val mode = read("me/appearance").optString("track_popularity_flames")
    if (mode !in listOf("standouts", "all")) return emptyMap()
    val data = preference("albums/track-popularity", JSONObject().put("recording_mbids", JSONArray(ids)), limit = 1_048_576)
    return popularity(ids, data.getJSONObject("recordings"), mode)
}
