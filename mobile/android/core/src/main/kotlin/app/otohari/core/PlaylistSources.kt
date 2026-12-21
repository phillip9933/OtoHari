package app.otohari.core

import kotlinx.coroutines.CancellationException
import org.json.JSONObject

/** Resolve imported entries only on the owner's playlist. The map identifies rows, not playable file IDs. */
internal suspend fun DroppedNeedle.Session.playablePlaylist(id: String, automatic: Boolean = false): TrackPage {
    suspend fun load(): JSONObject {
        val data = read("playlists", id)
        require(data.getString("id") == id && !data.optBoolean("is_redacted"))
        if (automatic) {
            require(data.opt("is_owner") is Boolean && playlistDocument(data).pin.id == id)
        }
        return data
    }
    var detail = load()
    val rows = detail.optJSONArray("tracks").objects()
    val unresolved = rows.filter { it.place() != AlbumPlace.Waiting && it.opt("source_type") == "" && it.isNull("library_file_id") &&
        (it.opt("album_id") as? String)?.isNotBlank() == true }
    if (detail.opt("is_owner") == true && unresolved.isNotEmpty()) {
        try {
            val before = playlistDocument(detail)
            val response = mutate("POST", listOf("playlists", id, "resolve-sources"), JSONObject())
            require(response.status == 200)
            val sources = response.json().getJSONObject("sources")
            val linked = before.entries.filter { entry ->
                val types = sources.getJSONArray(entry.id)
                val values = List(types.length()) { types.get(it) as String }
                "local" in values && entry.source.isEmpty()
            }.map { it.id }.toSet()
            if (linked.isNotEmpty()) {
                val refreshed = load()
                val after = playlistDocument(refreshed)
                require(refreshed.opt("is_owner") == true && before.entries.map { it.id } == after.entries.map { it.id })
                val confirmed = refreshed.getJSONArray("tracks").objects().filter { it.getString("id") in linked }
                val playable = confirmed.filter { it.place() != AlbumPlace.Waiting }
                require(confirmed.size == linked.size &&
                    playlistTracks(JSONObject().put("tracks", org.json.JSONArray(playable))).size == playable.size)
                detail = refreshed
            }
        } catch (e: CancellationException) { throw e }
          catch (e: SessionExpired) { throw e }
          catch (e: Exception) { if (automatic) throw e }
    }
    return playlistPage(detail).also { page ->
        // Older servers and partially populated responses remain playable without edit controls.
        // Private shared listeners can leave even if the owner didn't allow track editing.
        val shared = detail.opt("is_owner") == false && detail.opt("is_public") == false
        if (!automatic && (shared || detail.opt("is_owner") == true || detail.opt("can_edit") == true || detail.opt("can_delete") == true)) {
            page.playlistDocument = runCatching { playlistDocument(detail) }.getOrNull()
        }
    }
}
