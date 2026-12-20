package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.coroutineContext

fun List<Pin>.playlistDestinations(recent: String?): List<Pin> {
    val names = java.text.Collator.getInstance().apply { strength = java.text.Collator.SECONDARY }
    return sortedWith(compareBy<Pin> { it.id != recent }.thenBy(names) { it.title }.thenBy { it.id })
}

/** A playlist row has its own ID. File IDs can repeat and remote-only rows still occupy positions. */
data class PlaylistEntry(val id: String, val title: String, val artist: String, val album: String,
                         val source: String, val sourceID: String, val fileID: String,
                         val albumID: String, val recordingMBID: String)
@ConsistentCopyVisibility
data class PlaylistDocument internal constructor(
    val pin: Pin, val entries: List<PlaylistEntry>, val canEdit: Boolean, val canRename: Boolean,
    val canDelete: Boolean, val canShare: Boolean, val canLeave: Boolean, internal val updated: Long, internal val kind: String, internal val origin: String
)
/** Availability filters hide every copy of a file together. Only offer removal
 * if the visible sequence maps exactly to this document's playable occurrences. */
fun PlaylistDocument.visibleEntries(order: List<PlaylistSlot>?, tracks: List<Track>, visible: List<Track>): List<String>? {
    if (!canEdit || visible.isEmpty() || (order != null && order.size != entries.size)) return null
    val ids = visible.mapTo(hashSetOf()) { it.id }
    val result = ArrayList<String>(visible.size)
    var index = 0
    for ((position, row) in entries.withIndex()) {
        val slot = order?.get(position)
        if (slot is PlaylistSlot.Missing) continue
        if (slot is PlaylistSlot.Playable && slot.queueIndex != index) return null
        val file = tracks.getOrNull(index++)?.id ?: return null
        if (file in ids) {
            if (visible.getOrNull(result.size)?.id != file) return null
            result.add(row.id)
        }
    }
    return result.takeIf { index == tracks.size && it.size == visible.size }
}

class PlaylistChanged : IOException()
sealed interface PlaylistChange {
    data class Move(val row: String, val to: Int) : PlaylistChange
    data class Remove(val row: String) : PlaylistChange
    data class RemoveRows(val rows: List<String>) : PlaylistChange
    data class AddRecording(val recording: CatalogRecording) : PlaylistChange
    data class Append(val songs: List<Track>) : PlaylistChange
    data class Rename(val name: String) : PlaylistChange
    data object Delete : PlaylistChange
}

private fun JSONObject.field(key: String) = opt(key) as? String ?: ""
private fun JSONObject.ordinary(): Boolean {
    val ref = field("source_ref")
    return field("kind") in setOf("own", "imported") && isNull("rotation") &&
        listOf("personal-mix:", "discover-list:", "otohari-year:").none { ref.startsWith(it) }
}

private fun JSONObject.entryID() = identifier(field("id"))
private fun JSONObject.playlistPin() = Pin(Kind.Playlist, entryID(), field("name").also { require(it.isNotBlank()) },
    field("owner_name"))

internal fun playlistDocument(json: JSONObject): PlaylistDocument {
    require(json.opt("is_redacted") == false)
    val pin = json.playlistPin()
    val rows = json.getJSONArray("tracks")
    require(rows.length() == json.opt("track_count"))
    val seen = hashSetOf<String>()
    val entries = List(rows.length()) { index ->
        val row = rows.getJSONObject(index)
        val id = row.entryID()
        require(row.opt("position") == index && seen.add(id))
        require(listOf("track_name", "artist_name", "album_name", "source_type").all { row.opt(it) is String })
        PlaylistEntry(id, row.field("track_name"), row.field("artist_name"), row.field("album_name"),
            row.field("source_type"), row.field("track_source_id"), row.field("library_file_id"),
            row.field("album_id"), row.field("recording_mbid"))
    }
    val updated = (json.opt("updated_at") as? Number)?.toLong() ?: -1
    val allowed = json.ordinary() && updated >= 0 && json.opt("is_owner") is Boolean
    return PlaylistDocument(pin, entries, allowed && json.opt("can_edit") == true,
        allowed && json.opt("is_owner") == true, allowed && json.opt("can_delete") == true,
        json.opt("is_owner") == true && json.opt("is_public") is Boolean,
        json.opt("is_owner") == false && json.opt("is_public") == false && json.opt("can_delete") == false,
        updated, json.field("kind"), json.field("source_ref"))
}

suspend fun DroppedNeedle.Session.editablePlaylists(): List<Pin> =
    read("playlists").getJSONArray("playlists").objects().mapNotNull {
        if (it.opt("can_edit") != true || it.opt("is_redacted") != false || !it.ordinary()) null
        else runCatching { it.playlistPin() }.getOrNull()
    }

suspend fun DroppedNeedle.Session.playlistDetail(id: String) =
    playlistDocument(read("playlists", identifier(id))).also { require(it.pin.id == id) }

private fun playlistName(name: String) = name.trim().also { require(it.isNotBlank() && it.none(Char::isISOControl)) }

suspend fun DroppedNeedle.Session.createPlaylist(name: String): PlaylistDocument {
    val title = playlistName(name)
    val result = playlistDocument(writePlaylist("POST", emptyList(), JSONObject().put("name", title)))
    require(result.canRename && result.pin.title == title && result.entries.isEmpty())
    return result
}

internal fun Track.playlistInput() = JSONObject()
    .put("track_name", title.trim().ifBlank { "Untitled track" })
    .put("artist_name", artist.trim().ifBlank { "Unknown artist" })
    .put("album_name", album.trim().ifBlank { "Unknown album" })
    .put("source_type", "local").put("track_source_id", identifier(id))
    .put("available_sources", JSONArray().put("local"))
    .put("cover_url", CollectionArt.songPath(playlistArt ?: "album:$albumId")?.let { "/api/v3/$it" })
    .put("album_id", albumId.takeIf { it.isNotBlank() }?.let(::identifier))
    .put("track_number", trackNumber?.takeIf { it > 0 })
    .put("disc_number", discNumber?.takeIf { it > 0 })
    .put("duration", durationSeconds?.takeIf { it.isFinite() && it > 0 })

private class PlaylistResult(val json: JSONObject) {
    val document = playlistDocument(json)
}

suspend fun DroppedNeedle.Session.changePlaylist(before: PlaylistDocument, change: PlaylistChange): PlaylistDocument? =
    submitPlaylistChange(before, change)?.document

/** Rebuild the visible tracks from the verified response without another fetch or matching by file ID. */
suspend fun DroppedNeedle.Session.changePlaylistPage(before: PlaylistDocument, change: PlaylistChange): TrackPage? {
    val result = submitPlaylistChange(before, change) ?: return null
    return playlistPage(result.json).also { it.playlistDocument = result.document }
}

/** No compare-and-swap in v3. Re-read membership even if updated_at (whole seconds) didn't change.
 * Use targeted requests, then reconcile with DN. Never repeat an uncertain write. */
private suspend fun DroppedNeedle.Session.submitPlaylistChange(before: PlaylistDocument, change: PlaylistChange): PlaylistResult? {
    val id = before.pin.id
    val expected = before.entries.map { it.id }.toMutableList()
    if (playlistDetail(id) != before) throw PlaylistChanged()
    coroutineContext.ensureActive()
    when (change) {
        PlaylistChange.Delete -> {
            require(before.canDelete)
            require(writePlaylist("DELETE", listOf(id)).field("status") == "ok")
            return null
        }
        is PlaylistChange.Rename -> {
            require(before.canRename)
            val title = playlistName(change.name)
            val result = PlaylistResult(writePlaylist("PUT", listOf(id), JSONObject().put("name", title)))
            val renamed = result.document
            if (renamed.pin.id != id || renamed.pin.title != title || renamed.entries != before.entries) throw PlaylistChanged()
            return result
        }
        is PlaylistChange.Move -> {
            require(before.canEdit && change.to in expected.indices && expected.remove(change.row))
            expected.add(change.to, change.row)
            val result = writePlaylist("PATCH", listOf(id, "tracks", "reorder"),
                JSONObject().put("track_id", change.row).put("new_position", change.to))
            if (result.field("status") != "ok" || result.opt("actual_position") != change.to) throw PlaylistChanged()
        }
        is PlaylistChange.Remove -> {
            require(before.canEdit && expected.remove(change.row))
            require(writePlaylist("DELETE", listOf(id, "tracks", change.row)).field("status") == "ok")
        }
        is PlaylistChange.RemoveRows -> {
            val rows = change.rows.toSet()
            require(before.canEdit && rows.isNotEmpty() && rows.size == change.rows.size &&
                expected.toHashSet().containsAll(rows))
            expected.removeAll(rows)
            val result = writePlaylist("POST", listOf(id, "tracks", "remove"), JSONObject().put("track_ids", JSONArray(change.rows)))
            if (result.field("status") != "ok" || result.opt("removed") != rows.size) throw PlaylistChanged()
        }
        is PlaylistChange.AddRecording -> {
            val song = change.recording
            require(before.canEdit && song.owner === sessionScope)
            val payload = JSONObject().put("tracks", JSONArray().put(song.playlistInput()))
            val rows = writePlaylist("POST", listOf(id, "tracks"), payload).getJSONArray("tracks")
            if (rows.length() != 1 || rows.getJSONObject(0).mbid("recording_mbid") != song.id) throw PlaylistChanged()
            expected.add(rows.getJSONObject(0).entryID())
        }
        is PlaylistChange.Append -> {
            require(before.canEdit && change.songs.isNotEmpty())
            val tracks = JSONArray().apply { change.songs.forEach { put(it.playlistInput()) } }
            val result = writePlaylist("POST", listOf(id, "tracks"), JSONObject().put("tracks", tracks))
            val added = result.getJSONArray("tracks")
            if (added.length() != change.songs.size) throw PlaylistChanged()
            change.songs.forEachIndexed { index, song ->
                val row = added.getJSONObject(index)
                if (row.field("track_source_id") != song.id || row.field("source_type") != "local") throw PlaylistChanged()
                expected.add(row.entryID())
            }
        }
    }
    val actual = PlaylistResult(read("playlists", identifier(id)))
    if (actual.document.pin.id != id || expected != actual.document.entries.map { it.id }) throw PlaylistChanged()
    return actual
}
