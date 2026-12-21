package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

data class ApprovalAlbum(val id: String, val title: String, val artist: String, val songs: Int?, internal val askedAt: String? = null)

@ConsistentCopyVisibility
data class PlaylistApproval internal constructor(
    val id: String, val title: String, val requester: String, val albums: List<ApprovalAlbum>,
    private val created: String, private val viewer: String, internal val libraryUser: String? = null
)

suspend fun DroppedNeedle.Session.playlistApprovals(): List<PlaylistApproval> {
    val viewer = requireNotNull(requestViewer()?.takeIf { it.admin })
    val reply = read("requests/approvals/batches")
    val cards = reply.getJSONArray("cards")
    val playlists = List(cards.length()) { index ->
        val card = cards.getJSONObject(index)
        require(card.getString("source") == "playlist")
        val id = card.getString("id")
        require(id.lowercase().matches(mbid))
        val items = card.getJSONArray("items")
        require(items.length() > 0 && card.opt("waiting") == items.length())
        val albums = List(items.length()) { pos ->
            val item = items.getJSONObject(pos)
            val group = item.getString("musicbrainz_id")
            require(group.lowercase().matches(mbid))
            ApprovalAlbum(group, item.getString("title"), item.getString("artist_name"),
                (item.opt("song_count") as? Int)?.takeIf { it > 0 })
        }
        require(albums.distinctBy { it.id.lowercase() }.size == albums.size)
        PlaylistApproval(id, card.getString("name"), card.getString("requester_name"), albums,
            card.getString("created_at").also { require(it.isNotBlank()) }, viewer.id)
    }
    val adds = reply.optJSONArray("library_adds").objects().map { card ->
        val user = identifier(card.getString("user_id"))
        require(card.getString("id") == "adds:$user")
        val albums = card.getJSONArray("items").objects().map { item ->
            ApprovalAlbum(identifier(item.getString("album_id")), item.getString("title"), item.getString("artist_name"),
                null, item.getString("asked_at").also { require(it.isNotBlank()) })
        }
        require(albums.isNotEmpty() && albums.size == card.opt("waiting") && albums.distinctBy { it.id }.size == albums.size)
        PlaylistApproval("adds:$user", "Add from the server", card.getString("requester_name"), albums,
            card.getString("created_at"), viewer.id, user)
    }
    return (playlists + adds).also { require(it.distinctBy { card -> card.id.lowercase() }.size == it.size) }
}

// DN declines every waiting album omitted from approve. Recheck the entire card, not just the selection.
suspend fun DroppedNeedle.Session.decidePlaylist(card: PlaylistApproval, approved: Set<String>) {
    val ids = card.albums.map { it.id }.filter { it in approved }
    require(ids.size == approved.size)
    if (playlistApprovals().singleOrNull { it.id == card.id } != card) throw RequestChanged()
    val reply = if (card.libraryUser != null) {
        val rejected = card.albums.map { it.id }.filterNot { it in approved }
        mutate("POST", listOf("requests", "approvals", "library-adds", card.libraryUser, "decide"),
            JSONObject().put("approve_ids", JSONArray(ids)).put("reject_ids", JSONArray(rejected)))
    } else mutate("POST", listOf("requests", "approvals", "batches", card.id, "decide"),
        JSONObject().put("approve", JSONArray(ids)))
    if (reply.status != 200) throw RequestChanged()
    val data = reply.json()
    if (data.opt("approved") != ids.size || data.opt("rejected") != card.albums.size - ids.size ||
        data.opt("skipped") != 0) throw RequestChanged()
}
