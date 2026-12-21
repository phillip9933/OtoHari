package app.otohari.core

import java.io.IOException
import java.util.UUID
import org.json.JSONObject

/** A confirmation is bound to a listener and a snapshot, never to a visible row number. */
class MissingPlaylistReview internal constructor(
    internal val owner: Any, internal val document: PlaylistDocument, val albums: Int,
    val rows: List<Row>
) {
    data class Row(val entry: PlaylistEntry, val status: String) {
        val canAskAlbum get() = status == "requestable"
        val canAskSong get() = canAskAlbum || status == "album_in_library"
        val label get() = when (status) {
            "requestable" -> "Available to request"
            "album_in_library" -> "Album in library"
            "no_album_yet" -> "No album found"
            "finding_album" -> "Finding album…"
            "awaiting_approval" -> "Awaiting approval"
            "downloading" -> "Downloading"
            "awaiting_review" -> "Awaiting review"
            "rejected" -> "Rejected"
            "queued" -> "Queued"
            else -> "Unavailable"
        }
    }
}

class PlaylistAsk(val review: MissingPlaylistReview, val row: MissingPlaylistReview.Row? = null, val song: Boolean = false) {
    internal val key = UUID.randomUUID().toString()
    init {
        require(if (row == null) !song && review.albums > 0
                else row in review.rows && (if (song) row.canAskSong else row.canAskAlbum))
    }
}

suspend fun DroppedNeedle.Session.reviewPlaylistRequests(id: String): MissingPlaylistReview? {
    val doc = playlistDetail(id)
    if (!doc.canEdit && !doc.canRename) return null
    val reply = mutate("GET", listOf("playlists", id, "request-state"))
    if (reply.status in listOf(403, 404, 405, 501)) return null
    if (reply.status != 200) throw IOException()
    val state = reply.json()
    val entries = state.getJSONArray("entries")
    val states = mutableMapOf<String, String>()
    for (i in 0 until entries.length()) {
        val row = entries.getJSONObject(i)
        val key = identifier(row.get("entry_id") as String)
        if (states.put(key, row.get("state") as String) != null) throw PlaylistChanged()
    }
    val rows = doc.entries.mapNotNull { entry ->
        val status = states[entry.id] ?: return@mapNotNull null
        if (entry.source.isNotEmpty() || entry.fileID.isNotEmpty()) throw PlaylistChanged()
        MissingPlaylistReview.Row(entry, status)
    }
    val albums = state.get("requestable_albums") as Int
    if (rows.size != states.size || albums !in 0..rows.count { it.canAskAlbum }) throw PlaylistChanged()
    return MissingPlaylistReview(sessionScope, doc, albums, rows)
}

suspend fun DroppedNeedle.Session.requestMissing(ask: PlaylistAsk): String {
    val before = ask.review
    require(before.owner === sessionScope)
    val id = before.document.pin.id
    val now = reviewPlaylistRequests(id) ?: throw PlaylistChanged()
    if (now.document != before.document || now.albums != before.albums || now.rows != before.rows) throw PlaylistChanged()
    val path = listOf("playlists", id)
    val reply = if (ask.song) {
        mutate("POST", path + listOf("tracks", requireNotNull(ask.row).entry.id, "request-song"))
    } else {
        val body = JSONObject().put("idempotency_key", ask.key)
        ask.row?.let { body.put("entry_id", it.entry.id) }
        mutate("POST", path + "request-missing", body)
    }
    when (reply.status) {
        403 -> return "DN could not accept the request. Check permissions and storage."
        404, 409 -> throw PlaylistChanged()
        429 -> return "Your request quota is full."
        202 -> Unit
        else -> throw IOException()
    }
    val result = reply.json()
    if (ask.song) return when (result.opt("status")) {
        "awaiting_approval" -> "Song awaiting approval"
        "queued", "pending", "downloading" -> "Song requested"
        "imported" -> requestReceipt(result.place(), "Song requested")
        else -> throw IOException()
    }
    fun count(name: String) = (result.get(name) as Int).also { require(it >= 0) }
    val sent = count("requested")
    return buildList {
        add(if (sent == 1) "1 album requested" else "$sent albums requested")
        val added = result.optInt("added")
        if (added > 0) add("$added added")
        if (sent > 0 && result.get("needs_approval") == true) add("Awaiting approval")
        for ((field, label) in listOf("in_library" to "in library", "already_requested" to "already requested",
            "rejected_before" to "previously rejected", "over_quota" to "over quota", "over_cap" to "over the 200-album limit")) {
            val n = count(field)
            if (n > 0) add("$n $label")
        }
    }.joinToString(" · ")
}
