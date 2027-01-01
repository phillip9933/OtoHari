package app.otohari.core

import java.io.IOException
import java.util.UUID
import org.json.JSONObject

/** A confirmation is bound to a listener and a snapshot, never to a visible row number. */
class MissingPlaylistReview internal constructor(
    internal val owner: Any, internal val document: PlaylistDocument, val albums: Int,
    val rows: List<Row>, val songs: Int, val checkingSongs: Boolean, val songNotice: String?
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
    val bulkSongs get() = song && row == null
    val songCount get() = review.songs
    init {
        require(!review.checkingSongs)
        require(if (row == null) (if (song) review.songs else review.albums) > 0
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
    // Older DN servers only advertise album batches and individual songs.
    val songs = if (state.isNull("requestable_songs")) 0 else state.get("requestable_songs") as Int
    if (songs !in 0..rows.count { it.canAskSong }) throw PlaylistChanged()
    val job = if (state.isNull("track_request_job")) null else state.getJSONObject("track_request_job")
    val notice = if (job == null) null else when (job.get("state")) {
        "running" -> {
            val total = job.get("total") as Int
            val resolved = job.get("resolved") as Int
            if (resolved !in 0..total) throw PlaylistChanged()
            "Checked $resolved of $total songs. Refresh to see progress."
        }
        "failed" -> when (job.opt("reason")) {
            "unavailable" -> "Couldn’t reach MusicBrainz to check the songs. Try later."
            "storage_full" -> "Not enough storage for the requested songs."
            "quota_exceeded" -> "Your request quota is full."
            else -> "Couldn’t finish checking the songs."
        }
        else -> throw PlaylistChanged()
    }
    return MissingPlaylistReview(sessionScope, doc, albums, rows, songs, job?.opt("state") == "running", notice)
}

suspend fun DroppedNeedle.Session.requestMissing(ask: PlaylistAsk): String {
    val before = ask.review
    require(before.owner === sessionScope)
    val id = before.document.pin.id
    val now = reviewPlaylistRequests(id) ?: throw PlaylistChanged()
    if (now.document != before.document || now.albums != before.albums || now.rows != before.rows ||
        now.checkingSongs || now.songs != before.songs || now.songNotice != before.songNotice) throw PlaylistChanged()
    val path = listOf("playlists", id)
    val reply = if (ask.song && !ask.bulkSongs) {
        mutate("POST", path + listOf("tracks", requireNotNull(ask.row).entry.id, "request-song"))
    } else {
        val body = JSONObject().put("idempotency_key", ask.key)
        ask.row?.let { body.put("entry_id", it.entry.id) }
        mutate("POST", path + (if (ask.bulkSongs) "request-tracks" else "request-missing"), body)
    }
    when (reply.status) {
        403 -> return "DN could not accept the request. Check permissions and storage."
        400, 404 -> throw PlaylistChanged()
        409 -> if (ask.bulkSongs) return "DN is already checking songs for this playlist. Refresh to see progress."
            else throw PlaylistChanged()
        429 -> return "Your request quota is full."
        202 -> Unit
        else -> throw IOException()
    }
    val result = reply.json()
    if (ask.song && !ask.bulkSongs) return when (result.opt("status")) {
        "awaiting_approval" -> "Song awaiting approval"
        "queued", "pending", "downloading" -> "Song requested"
        "imported" -> requestReceipt(result.place(), "Song requested")
        else -> throw IOException()
    }
    fun count(name: String) = (result.get(name) as Int).also { require(it >= 0) }
    if (ask.bulkSongs) when (result.opt("state")) {
        "queued" -> {
            val total = count("total")
            return "DN is checking songs ($total). Refresh to see progress."
        }
        "completed" -> Unit
        else -> throw IOException()
    }
    val sent = count("requested")
    val unit = if (ask.bulkSongs) "song" else "album"
    return buildList {
        add(if (sent == 1) "1 $unit requested" else "$sent " + unit + "s requested")
        if (ask.bulkSongs) {
            val missing = count("unresolved")
            if (missing > 0) add("$missing unmatched")
        }
        val added = result.optInt("added")
        if (added > 0) add("$added added")
        if (sent > 0 && result.get("needs_approval") == true) add("Awaiting approval")
        for ((field, label) in listOf("in_library" to "in library", "already_requested" to "already requested",
            "rejected_before" to "previously rejected", "over_quota" to "over quota", "over_cap" to "over the 200-$unit limit")) {
            val n = count(field)
            if (n > 0) add("$n $label")
        }
    }.joinToString(" · ")
}
