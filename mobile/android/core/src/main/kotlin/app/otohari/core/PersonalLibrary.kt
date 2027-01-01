package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

enum class AlbumPlace(val wire: String, val label: String) {
    Yours("yours", "In your library"), Server("on_server", "On the server"),
    Waiting("waiting", "Waiting for approval"), Missing("not_held", "Not on server");

    companion object {
        fun parse(value: Any?) = entries.firstOrNull { it.wire == value }
    }
}

enum class AlbumView(val wire: String, val label: String) {
    Mine("mine", "My library"), Server("server", "On the server"), Others("not_mine", "Not in my library"),
    Nobody("nobody", "In nobody’s library")
}

@ConsistentCopyVisibility
data class LibraryAccess internal constructor(val user: String, val own: Boolean, val restricted: Boolean, val admin: Boolean) {
    fun views() = AlbumView.entries.filter { admin || it != AlbumView.Nobody }
    // Only direct catalogue results. A shared playlist or a Jam has its own playback permission.
    fun direct(place: AlbumPlace?) = place != AlbumPlace.Waiting && place != AlbumPlace.Missing && (!restricted || place == AlbumPlace.Yours)
    companion object {
        internal fun from(me: JSONObject): LibraryAccess? {
            val id = (me.opt("id") as? String)?.takeIf { it.isNotBlank() } ?: return null
            val own = when (me.opt("library_mode")) { "own" -> true; "whole" -> false; else -> return null }
            val role = me.opt("role") as? String ?: return null
            if (role !in listOf("admin", "trusted", "user")) return null
            val approval = me.opt("adds_need_approval") as? Boolean ?: return null
            return LibraryAccess(id, own, own && role == "user" && approval, role == "admin")
        }
    }
}

internal fun JSONObject.place() = AlbumPlace.parse(opt("place"))
internal fun JSONObject.libraryDetail(credit: String) =
    place()?.takeIf { it == AlbumPlace.Server || it == AlbumPlace.Waiting }?.let {
        listOf(credit, it.label).filter(String::isNotBlank).joinToString(" · ")
    } ?: credit

suspend fun DroppedNeedle.Session.refreshAccess() = LibraryAccess.from(read("me"))

suspend fun DroppedNeedle.Session.albumPlace(id: String): AlbumPlace {
    val album = read("library/albums", identifier(id))
    require(album.getString("id") == id)
    return requireNotNull(album.place())
}

// Re-read the exact copy before a removal. A pending ask can have become a holding since the sheet opened.
suspend fun DroppedNeedle.Session.changeAlbum(id: String, before: AlbumPlace, access: LibraryAccess): AlbumPlace =
    updateAlbum(id, before, access).first

suspend fun DroppedNeedle.Session.updateAlbum(
    id: String, before: AlbumPlace, access: LibraryAccess, completingPart: Int? = null
): Pair<AlbumPlace, AlbumUndo?> {
    require(!offlineOnly && before != AlbumPlace.Missing)
    if (refreshAccess() != access) throw RequestChanged()
    if (completingPart == null) {
        if (albumPlace(id) != before) throw RequestChanged()
    } else {
        val album = read("library/albums", identifier(id))
        if (before != AlbumPlace.Yours || album.opt("id") != id || album.place() != before ||
            album.opt("mine_track_count") != completingPart) throw RequestChanged()
    }
    val add = before == AlbumPlace.Server || completingPart != null
    val result = mutate(if (add) "POST" else "DELETE", listOf("me", "library", "albums"),
        JSONObject().put("album_ids", JSONArray().put(id)))
    if (!add) return AlbumPlace.Server to removalResult(result, listOf(id), access, before).undo
    if (result.status != 200) throw IOException()
    val rows = result.json().getJSONArray("albums")
    require(rows.length() == 1)
    val row = rows.getJSONObject(0)
    require(row.getString("id").equals(id, ignoreCase = true))
    return requireNotNull(row.place()?.takeUnless { it == AlbumPlace.Server }) to null
}

// A view of an album may include playable songs outside this account’s library.
// Keep them visible for explicit taps but out of implicit album queues.
fun List<Track>.albumPlayback(partial: Boolean, serverView: Boolean = false): List<Track> {
    if (serverView) return this
    if (!partial && none { it.membership == AlbumPlace.Yours }) return this
    if (all { it.membership == AlbumPlace.Yours }) return this
    return filter { it.membership == AlbumPlace.Yours }
}

suspend fun DroppedNeedle.Session.trackPlace(id: String): AlbumPlace {
    val track = read("library/tracks", identifier(id))
    require(track.getString("id") == id)
    return requireNotNull(track.place())
}

suspend fun DroppedNeedle.Session.changeTrack(id: String, before: AlbumPlace, access: LibraryAccess): AlbumPlace {
    require(!offlineOnly && before != AlbumPlace.Missing)
    if (refreshAccess() != access || trackPlace(id) != before) throw RequestChanged()
    val add = before == AlbumPlace.Server
    val reply = mutate(if (add) "POST" else "DELETE", listOf("me", "library", "tracks"),
        JSONObject().put("track_ids", JSONArray().put(id)))
    if (reply.status != 200) throw IOException()
    val rows = reply.json().getJSONArray("tracks")
    require(rows.length() == 1)
    val row = rows.getJSONObject(0)
    require(row.getString("id") == id)
    return requireNotNull(row.place()?.takeUnless { it == before })
}

internal fun requestReceipt(place: AlbumPlace?, fallback: String) = when (place) {
    AlbumPlace.Yours -> "Added to your library"
    AlbumPlace.Waiting -> "Waiting for approval"
    else -> fallback
}
