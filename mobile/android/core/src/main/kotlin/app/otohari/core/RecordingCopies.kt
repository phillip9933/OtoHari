package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

@ConsistentCopyVisibility
data class RecordingCopies internal constructor(val recording: String, val songs: List<Track>,
    val ratings: Map<String, Int>, val sharing: Boolean, internal val owner: Any)

suspend fun DroppedNeedle.Session.recordingCopies(track: Track): RecordingCopies? {
    val reply = mutate("GET", listOf("library", "tracks", identifier(track.id), "copies"))
    if (reply.status in listOf(403, 404, 405, 501)) return null
    require(reply.status == 200)
    val json = reply.json()
    val recording = json.mbid("recording_mbid") ?: return null
    val rows = json.getJSONArray("copies")
    if (rows.length() < 2) return null
    require(rows.length() <= 200)
    val songs = List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        require(row.opt("this_copy") == (index == 0))
        row.getJSONObject("track").libraryTrack()
    }
    require(songs.first().id == track.id && songs.distinctBy { it.id }.size == songs.size)
    return RecordingCopies(recording, songs, ratings(songs), json.get("sharing") as Boolean, sessionScope)
}

suspend fun DroppedNeedle.Session.rateCopies(review: RecordingCopies, stars: Int) {
    require(review.owner === sessionScope && !review.sharing && stars in 0..5)
    val track = review.songs.first()
    val current = recordingCopies(track)
    if (current == null || current.sharing || current.recording != review.recording || current.ratings != review.ratings)
        throw RequestChanged()
    val response = preference("ratings", JSONObject().put("rating", stars).put("include_recording_copies", true), track.id)
    val ids = response.getJSONArray("recording_copy_ids")
    if (response.opt("kind") != "track" || response.opt("rating") != stars ||
        List(ids.length()) { ids.getString(it) }.toSet() != review.ratings.keys) throw RequestChanged()
}

data class CopyWarning(val indexes: Set<Int>, val albums: List<String>)

internal fun copyWarning(rows: JSONObject, count: Int, playlist: String, membership: JSONObject = JSONObject()): CopyWarning? {
    val indexes = mutableSetOf<Int>()
    val albums = mutableSetOf<String>()
    for (key in membership.keys()) {
        val index = key.toInt()
        require(index in 0 until count && index.toString() == key)
        val matches = membership.getJSONArray(key)
        for (i in 0 until matches.length()) if ((matches.get(i) as String) == playlist) indexes += index
    }
    for (key in rows.keys()) {
        val index = key.toInt()
        require(index in 0 until count && index.toString() == key)
        for (row in rows.getJSONArray(key).objects()) {
            if (row.getString("playlist_id") != playlist) continue
            indexes += index
            (row.opt("album_title") as? String)?.takeIf { it.isNotBlank() }?.let { albums += it }
        }
    }
    return if (indexes.isEmpty()) null else CopyWarning(indexes, albums.toList())
}

// Request indexes are relative to each batch. Preserve input order, including intentional repeats.
suspend fun DroppedNeedle.Session.otherCopies(playlist: String, songs: List<Track>, recording: CatalogRecording?): CopyWarning? {
    if (libraryAccess == null) return null
    require(recording == null || (recording.owner === sessionScope && songs.isEmpty()))
    val inputs = recording?.let { listOf(it.playlistInput()) } ?: songs.map { it.playlistInput() }
    val indexes = mutableSetOf<Int>()
    val albums = mutableSetOf<String>()
    for ((batch, rows) in inputs.chunked(100).withIndex()) {
        val tracks = JSONArray()
        for (row in rows) tracks.put(JSONObject().put("track_name", row.getString("track_name"))
            .put("artist_name", row.getString("artist_name")).put("album_name", row.getString("album_name"))
            .put("local_track_id", row.opt("track_source_id")).put("recording_mbid", row.opt("recording_mbid")))
        val result = preference("playlists/check-tracks", JSONObject().put("tracks", tracks), limit = 8_388_608)
        val copies = if (result.has("other_copies")) result.getJSONObject("other_copies") else JSONObject()
        val warning = copyWarning(copies, rows.size, playlist, result.getJSONObject("membership")) ?: continue
        indexes += warning.indexes.map { batch * 100 + it }
        albums += warning.albums
    }
    return if (indexes.isEmpty()) null else CopyWarning(indexes, albums.toList())
}

@ConsistentCopyVisibility
data class SharingReview internal constructor(val enabled: Boolean, val conflicts: Int, internal val owner: Any)

suspend fun DroppedNeedle.Session.reviewSharing(): SharingReview {
    require(libraryAccess != null)
    val enabled = read("me/rating-sharing").get("enabled") as Boolean
    val conflicts = if (enabled) 0 else read("me/rating-sharing/conflicts").get("conflicts") as Int
    require(conflicts >= 0)
    return SharingReview(enabled, conflicts, sessionScope)
}

suspend fun DroppedNeedle.Session.changeSharing(before: SharingReview): Boolean {
    if (before.owner !== sessionScope || reviewSharing() != before) throw RequestChanged()
    val result = mutate("PUT", listOf("me", "rating-sharing"), JSONObject().put("enabled", !before.enabled))
    if (result.status != 200 || result.json().opt("enabled") != !before.enabled) throw RequestChanged()
    return !before.enabled
}
