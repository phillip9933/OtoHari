package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** A recap is one owner-scoped snapshot. Only this device may populate its own empty draft. */
suspend fun DroppedNeedle.Session.saveYear(review: ListeningYear, draft: String): Pin {
    val year = review.summary.year
    val songs = review.tracks
    val name = "Your Year $year"
    val ref = "otohari-year:$year"
    require(year in 1..9999 && songs.size in 1..10 && draft.matches(Regex("$name \\[OH-[a-f0-9]{8}-[a-f0-9]{4}]")))
    suspend fun find(): JSONObject? {
        val owned = read("playlists").getJSONArray("playlists").objects()
            .filter { it.opt("is_owner") == true && it.opt("source_ref") == ref }
        if (owned.size > 1) throw PlaylistChanged()
        return owned.singleOrNull()
    }
    fun verify(row: JSONObject): Pin {
        val id = identifier(row.getString("id"))
        require(row.opt("is_owner") == true && row.opt("source_ref") == ref && row.opt("is_redacted") == false)
        require(row.opt("name") is String && row.getString("name").isNotBlank())
        return Pin(Kind.Playlist, id, row.getString("name"))
    }
    val target = find() ?: try {
        writePlaylist("POST", emptyList(), JSONObject().put("name", draft).put("source_ref", ref))
    } catch (e: PlaylistChanged) { find() ?: throw e }
    val pin = verify(target)
    if (!Regex(" \\[OH-[a-f0-9]{8}-[a-f0-9]{4}]$").containsMatchIn(pin.title)) return pin
    if (pin.title != draft) throw PlaylistChanged()
    suspend fun checkedDraft(): List<String> {
        val doc = read("playlists", pin.id)
        if (verify(doc) != pin || doc.opt("is_public") != false || doc.opt("is_shared") != false ||
            doc.opt("can_edit") != true || doc.opt("kind") !in setOf("own", "imported") || !doc.isNull("rotation")) throw PlaylistChanged()
        val rows = doc.getJSONArray("tracks")
        require(doc.opt("track_count") == rows.length())
        return List(rows.length()) { i ->
            val row = rows.getJSONObject(i)
            require(row.opt("source_type") == "local" && row.opt("position") == i)
            row.getString("track_source_id")
        }
    }
    val expected = songs.map { it.id }
    var existing = checkedDraft()
    if (existing.isEmpty()) {
        val body = JSONObject().put("tracks", JSONArray(songs.map { it.playlistInput() }))
        writePlaylist("POST", listOf(pin.id, "tracks"), body)
        existing = checkedDraft()
    }
    if (existing != expected) throw PlaylistChanged()
    val final = verify(writePlaylist("PUT", listOf(pin.id), JSONObject().put("name", name)))
    if (final.id != pin.id || final.title != name) throw PlaylistChanged()
    return final
}
