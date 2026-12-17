package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

internal val mbid = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
internal fun JSONObject.mbid(key: String) = optString(key).lowercase().takeIf { it.matches(mbid) }

@ConsistentCopyVisibility
data class RadioSeed internal constructor(val artist: String?, val album: String?, val recording: String?, val genre: String?) {
    internal fun json() = JSONObject().put("artist_mbid", artist).put("release_group_mbid", album)
        .put("recording_mbid", recording).put("genre", genre)
}

internal fun JSONObject?.seed(mixAlbum: JSONObject? = null): RadioSeed? {
    if (this == null) return null
    val value = RadioSeed(mbid("artist_mbid"), mbid("release_group_mbid") ?: mbid("album_mbid")
        ?: mixAlbum?.mbid("musicbrainz_id"),
        mbid("recording_mbid"), (opt("genre") as? String)?.trim()?.takeIf { it.length in 1..512 && it.none(Char::isISOControl) })
    return value.takeUnless { it == RadioSeed(null, null, null, null) }
}

internal fun radioPlan(queue: List<Track>): JSONObject? {
    val last = queue.lastOrNull()?.seed
    val items = JSONArray()
    for (track in queue.takeLast(25).asReversed()) {
        val artist = track.seed?.artist ?: continue
        items.put(JSONObject().put("artist_mbid", artist).put("artist_name", track.artist)
            .put("album_mbid", track.seed.album).put("album_name", track.album))
    }
    val plan = JSONObject().put("mode", "library").put("count", 25)
    return when {
        items.length() > 0 -> plan.put("seed_type", "items").put("items", items)
        last?.album != null -> plan.put("seed_type", "album").put("seed_id", last.album)
        last?.genre != null -> plan.put("seed_type", "genre").put("seed_id", last.genre)
        else -> null
    }
}

/** The two released v3 planners read different history keys and ignore unknown fields. */
internal fun JSONObject.withRadioHistory(queue: List<Track>): JSONObject {
    val recent = queue.takeLast(500)
    val history = JSONArray()
    for (song in recent) {
        history.put(JSONObject().put("local_track_id", song.id).put("track_name", song.title)
            .put("artist_name", song.artist).put("artist_mbid", song.seed?.artist)
            .put("recording_mbid", song.seed?.recording))
    }
    put("station_tracks", history)
    val recordings = recent.mapNotNull { it.seed?.recording }.distinct()
    if (recordings.isNotEmpty()) put("exclude_recording_mbids", JSONArray(recordings))
    return this
}

/** Queue pages and earlier picks may arrive while suggestions are on screen. */
class QueueSuggestions(val tracks: List<Track>) {
    fun available(queue: List<Track>): List<Track> =
        if (queue.isEmpty()) emptyList() else newSongs(queue, tracks)
}

internal fun newSongs(queue: List<Track>, songs: List<Track>): List<Track> {
    val ids = queue.mapTo(hashSetOf()) { it.id }
    val recordings = queue.mapNotNullTo(hashSetOf()) { it.seed?.recording }
    return songs.filter { ids.add(it.id) && it.seed?.recording?.let(recordings::add) != false }.take(25)
}
