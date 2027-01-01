package app.otohari.core

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Keep the review bound to this login, even if another server uses identical IDs. */
class AlbumBatch internal constructor(
    internal val session: DroppedNeedle.Session,
    internal val access: LibraryAccess,
    val selected: Int,
    val before: AlbumPlace,
    val rows: List<Entry>
) {
    // Even a malformed receipt can follow a successful mutation. Never retry the same review.
    private val consumed = java.util.concurrent.atomic.AtomicBoolean()
    internal fun claim() = consumed.compareAndSet(false, true)

    @ConsistentCopyVisibility
    data class Entry internal constructor(val id: String, val place: AlbumPlace, val title: String, val artist: String,
        val tracks: Int?, val expected: Int?, internal val revision: Long?, val mine: Int?) {
        val partial get() = expected != null && tracks != null && expected > tracks
    }
    val needsApproval get() = access.restricted
}

data class AlbumChanges(val added: Int, val waiting: Int, val unavailable: Int, val removalRequested: Int, val undo: AlbumUndo? = null)

private suspend fun DroppedNeedle.Session.albumEntries(ids: List<String>) = coroutineScope {
    // Album detail has both membership and the edition totals. Bound fan-out even on Select loaded.
    ids.chunked(4).flatMap { group ->
        group.map { id -> async {
            val album = read("library/albums", identifier(id))
            require(album.opt("id") == id)
            val place = requireNotNull(album.place())
            if (place == AlbumPlace.Missing) return@async null
            AlbumBatch.Entry(id, place, (album.opt("title") as? String)?.takeIf { it.isNotBlank() } ?: throw IOException(),
                (album.opt("artist_name") as? String).orEmpty(), (album.opt("track_count") as? Int)?.takeIf { it >= 0 },
                (album.opt("expected_track_count") as? Int)?.takeIf { it >= 0 },
                (album.opt("listing_revision") as? Number)?.toLong(), album.opt("mine_track_count") as? Int)
        } }.awaitAll().filterNotNull()
    }
}

suspend fun DroppedNeedle.Session.reviewAlbums(selected: List<Pin>): List<AlbumBatch> {
    require(!offlineOnly && selected.size in 1..100)
    val ids = selected.map { require(it.kind == Kind.Album); identifier(it.id) }
    require(ids.distinctBy { it.lowercase() }.size == ids.size)
    val access = libraryAccess ?: throw RequestChanged()
    if (refreshAccess() != access) throw RequestChanged()
    val groups = albumEntries(ids).groupBy { it.place }
    return listOf(AlbumPlace.Server, AlbumPlace.Yours, AlbumPlace.Waiting).mapNotNull { place ->
        groups[place]?.let { AlbumBatch(this, access, ids.size, place, it) }
    }
}

suspend fun DroppedNeedle.Session.applyAlbums(review: AlbumBatch): AlbumChanges {
    if (review.session !== this || offlineOnly || review.rows.size !in 1..100) throw RequestChanged()
    val ids = review.rows.map { it.id }
    if (refreshAccess() != review.access || albumEntries(ids) != review.rows ||
        offlineOnly || libraryAccess != review.access || !review.claim()) throw RequestChanged()
    val add = review.before == AlbumPlace.Server
    val reply = mutate(if (add) "POST" else "DELETE", listOf("me", "library", "albums"),
        JSONObject().put("album_ids", JSONArray(ids)))
    if (!add) return removalResult(reply, ids, review.access, review.before)
    if (reply.status != 200) throw IOException()
    val result = reply.json().getJSONArray("albums")
    require(result.length() == ids.size)
    val places = ids.mapIndexed { index, id ->
        val row = result.getJSONObject(index)
        require((row.opt("id") as? String)?.equals(id, ignoreCase = true) == true)
        requireNotNull(row.place()?.takeUnless { it == AlbumPlace.Server })
    }
    return AlbumChanges(places.count { it == AlbumPlace.Yours }, places.count { it == AlbumPlace.Waiting },
        places.count { it == AlbumPlace.Missing }, 0)
}

// DN 3.6 returns the exact prior holding. For a whole album track_ids are exclusions,
// for a partial one they are inclusions. Re-adding an album would lose that distinction.
class AlbumUndo internal constructor(
    internal val session: DroppedNeedle.Session, internal val access: LibraryAccess,
    internal val ids: List<String>, internal val body: String
) {
    private val consumed = java.util.concurrent.atomic.AtomicBoolean()
    internal fun claim() = consumed.compareAndSet(false, true)
}

internal fun DroppedNeedle.Session.removalResult(
    reply: Reply, ids: List<String>, access: LibraryAccess, before: AlbumPlace
): AlbumChanges {
    if (reply.status == 204) return AlbumChanges(0, 0, 0, ids.size)
    if (reply.status != 200) throw IOException()
    val removed = reply.json().getJSONArray("removed")
    val known = ids.map { it.lowercase() }.toSet()
    val seen = mutableSetOf<String>()
    val albums = JSONArray()
    val keys = List(removed.length()) { index ->
        val row = removed.getJSONObject(index)
        val key = row.get("album_id") as String
        if (key.lowercase() !in known || !seen.add(key.lowercase())) throw RequestChanged()
        val songs = row.getJSONArray("track_ids")
        val tracks = List(songs.length()) { identifier(songs.get(it) as String) }
        require(tracks.distinct().size == tracks.size)
        albums.put(JSONObject().put("album_id", key).put("whole", row.get("whole") as Boolean)
            .put("track_ids", songs))
        key
    }
    // Cancelling an ask can legitimately return no holdings.
    if (before == AlbumPlace.Waiting) return AlbumChanges(0, 0, 0, ids.size)
    if (keys.isEmpty()) throw RequestChanged()
    val undo = if (access.restricted) null else AlbumUndo(this, access, keys,
        JSONObject().put("albums", albums).toString())
    return AlbumChanges(0, 0, ids.size - keys.size, keys.size, undo)
}

suspend fun DroppedNeedle.Session.restoreAlbums(undo: AlbumUndo) {
    if (undo.session !== this || offlineOnly || refreshAccess() != undo.access) throw RequestChanged()
    val check = albumEntries(undo.ids)
    if (check.size != undo.ids.size || check.any { it.place != AlbumPlace.Server } ||
        offlineOnly || libraryAccess != undo.access || !undo.claim()) throw RequestChanged()
    val reply = mutate("POST", listOf("me", "library", "restore"), JSONObject(undo.body))
    if (reply.status != 200) throw RequestChanged()
    val rows = reply.json().getJSONArray("albums")
    if (rows.length() != undo.ids.size || undo.ids.withIndex().any { (index, id) ->
            val row = rows.getJSONObject(index)
            row.opt("id") != id || row.place() != AlbumPlace.Yours
        }) throw RequestChanged()
}
