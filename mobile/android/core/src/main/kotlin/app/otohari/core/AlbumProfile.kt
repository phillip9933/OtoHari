package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

data class AlbumProfile(val artist: Pin?, val stats: String, val group: String?, val radio: Pin?,
                        val copyLabel: String, val release: String?, val credit: String = "", val trackCount: Int? = null,
                        val place: AlbumPlace? = null, val mineTrackCount: Int? = null) {
    val ownershipLabel: String? get() = mineTrackCount?.let { mine ->
        trackCount?.let { total -> "$mine of $total tracks in your library" }
    }
}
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
        (row.opt("artist_name") as? String)?.trim().orEmpty(), row.optInt("track_count").takeIf { it > 0 }, row.place(),
        (row.opt("mine_track_count") as? Int)?.takeIf { it >= 0 })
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

data class AlbumPopularity(
    val flames: Map<String, Flame> = emptyMap(),
    val listens: Map<String, Long> = emptyMap()
)

/** ListenBrainz only ranks a complete album. A reported zero still counts as data. */
enum class AlbumListenStatus(val label: InterfaceLabel, val canSort: Boolean = false) {
    Offline(InterfaceLabel.AlbumCountsOffline), Paged(InterfaceLabel.AlbumCountsPaged),
    Loading(InterfaceLabel.AlbumCountsLoading), Missing(InterfaceLabel.AlbumCountsMissing),
    Partial(InterfaceLabel.AlbumCountsPartial, true), Ready(InterfaceLabel.AlbumCountsReady, true);

    companion object {
        fun resolve(offline: Boolean, paged: Boolean, loading: Boolean, tracks: List<Track>,
                    listens: Map<String, Long>): AlbumListenStatus = when {
            offline -> Offline
            paged -> Paged
            loading -> Loading
            listens.isEmpty() || tracks.none { it.id in listens } -> Missing
            tracks.any { it.id !in listens } -> Partial
            else -> Ready
        }
    }
}

enum class AlbumTrackOrder(val title: InterfaceLabel) {
    Number(InterfaceLabel.AlbumNumber), Reverse(InterfaceLabel.AlbumReverse),
    Most(InterfaceLabel.AlbumMost), Fewest(InterfaceLabel.AlbumFewest);

    val label get() = AppLanguage.en[title]

    val byListens get() = this == Most || this == Fewest

    // Stable ties preserve disc/track order. A missing recording is not a zero.
    fun ordered(tracks: List<Track>, listens: Map<String, Long>): List<Track> = when (this) {
        Number -> tracks
        Reverse -> tracks.reversed()
        Most -> tracks.sortedByDescending { listens[it.id] }
        Fewest -> tracks.sortedBy { listens[it.id] ?: Long.MAX_VALUE }
    }
}

suspend fun DroppedNeedle.Session.albumFlames(tracks: List<Track>): Map<String, Flame> =
    albumPopularity(tracks, includeListens = false).flames

suspend fun DroppedNeedle.Session.albumPopularity(tracks: List<Track>, includeListens: Boolean): AlbumPopularity {
    val recordings = recordingPopularity(tracks.mapNotNull { it.seed?.recording }, includeListens)
    return AlbumPopularity(
        tracks.mapNotNull { song -> recordings.flames[song.seed?.recording]?.let { song.id to it } }.toMap(),
        tracks.mapNotNull { song -> recordings.listens[song.seed?.recording]?.let { song.id to it } }.toMap()
    )
}

suspend fun DroppedNeedle.Session.editionFlames(songs: List<EditionSong>): Map<String, Flame> =
    recordingPopularity(songs.mapNotNull { it.recording }, includeListens = false).flames

private suspend fun DroppedNeedle.Session.recordingPopularity(recordings: List<String>, includeListens: Boolean): AlbumPopularity {
    val ids = recordings.distinct().sorted()
    if (ids.size !in 2..1000) return AlbumPopularity()
    val mode = read("me/appearance").optString("track_popularity_flames")
    if (!includeListens && mode !in listOf("standouts", "all")) return AlbumPopularity()
    val data = preference("albums/track-popularity", JSONObject().put("recording_mbids", JSONArray(ids)), limit = 1_048_576)
    val counts = data.getJSONObject("recordings")
    val listens = ids.mapNotNull { id -> counts.optJSONObject(id)?.count("listens")?.let { id to it } }.toMap()
    return AlbumPopularity(popularity(ids, counts, mode), listens)
}
