package app.otohari.core

import org.json.JSONObject
import java.io.IOException

/** An exact catalog recording is not a local playback source. */
class CatalogRecording internal constructor(
    internal val owner: Any, val id: String, val title: String, val artist: String,
    private val album: String, private val group: String?, private val release: String?,
    private val credit: String?, private val seconds: Long?, val canRequest: Boolean
) {
    internal fun intake() = JSONObject().put("recording_mbid", id).put("track_title", title)
        .put("artist_name", artist).put("album_title", album.ifBlank { null })
        .put("artist_mbid", credit).put("release_group_mbid", group).put("release_mbid", release)
        .put("duration_seconds", seconds)

    internal fun playlistInput() = JSONObject().put("recording_mbid", id).put("track_name", title)
        .put("artist_name", artist).put("album_name", album.ifBlank { "Unknown Album" })
        .put("album_id", group).put("duration", seconds).put("source_type", "")
}

internal fun JSONObject.recording(owner: Any, title: String, artist: String): CatalogRecording? {
    if (!isNull("track") || !isNull("id") || opt("in_library") != false || opt("kind") != "track") return null
    val info = optJSONObject("remote_track") ?: return null
    return CatalogRecording(owner, mbid("musicbrainz_id") ?: return null, title, artist,
        (info.opt("album_title") as? String)?.trim().orEmpty(), info.mbid("release_group_mbid"),
        info.mbid("release_mbid"), info.mbid("artist_mbid"), info.duration()?.toLong()?.takeIf { it > 0 },
        opt("requested") == false)
}

suspend fun DroppedNeedle.Session.requestRecording(song: CatalogRecording): String {
    require(song.owner === sessionScope && song.canRequest)
    val reply = mutate("POST", listOf("requests", "tracks"), song.intake())
    return when (reply.status) {
        401 -> throw SessionExpired()
        409 -> "Already in your library. Refresh to check."
        403 -> "This account can’t request songs."
        404, 405, 501 -> "This server doesn’t support song requests."
        202 -> when (reply.json().optString("status")) {
            "awaiting_approval" -> "Awaiting approval"
            "queued", "pending", "downloading" -> "Requested"
            "imported" -> requestReceipt(reply.json().place(), "Requested")
            else -> throw IOException()
        }
        else -> throw IOException()
    }
}
