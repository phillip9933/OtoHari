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
suspend fun DroppedNeedle.Session.changeAlbum(id: String, before: AlbumPlace, access: LibraryAccess): AlbumPlace {
    require(before != AlbumPlace.Missing)
    if (refreshAccess() != access || albumPlace(id) != before) throw RequestChanged()
    val add = before == AlbumPlace.Server
    val result = mutate(if (add) "POST" else "DELETE", listOf("me", "library", "albums"),
        JSONObject().put("album_ids", JSONArray().put(id)))
    if (!add && result.status == 204) return AlbumPlace.Server
    if (!add || result.status != 200) throw IOException()
    val rows = result.json().getJSONArray("albums")
    require(rows.length() == 1)
    val row = rows.getJSONObject(0)
    require(row.getString("id").equals(id, ignoreCase = true))
    return requireNotNull(row.place()?.takeUnless { it == AlbumPlace.Server })
}

internal fun requestReceipt(place: AlbumPlace?, fallback: String) = when (place) {
    AlbumPlace.Yours -> "Added to your library"
    AlbumPlace.Waiting -> "Waiting for approval"
    else -> fallback
}
