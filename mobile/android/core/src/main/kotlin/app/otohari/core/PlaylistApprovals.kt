package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

data class ApprovalItem(
    val id: String, val title: String, val artist: String, val songs: Int?,
    internal val askedAt: String? = null, val albumTitle: String? = null, internal val releaseGroup: String? = null
) {
    val partialAdd: Boolean get() = askedAt != null && songs != null
}

@ConsistentCopyVisibility
data class PlaylistApproval internal constructor(
    val id: String, val title: String, val requester: String, val items: List<ApprovalItem>,
    private val created: String, private val viewer: String, internal val libraryUser: String? = null,
    val tracks: Boolean = false, private val source: String = "playlist"
)

suspend fun DroppedNeedle.Session.playlistApprovals(): List<PlaylistApproval> {
    val viewer = requireNotNull(requestViewer()?.takeIf { it.admin })
    return playlistApprovals(viewer)
}

internal suspend fun DroppedNeedle.Session.playlistApprovals(viewer: RequestViewer): List<PlaylistApproval> {
    require(viewer.admin)
    val reply = read("requests/approvals/batches")
    val cards = reply.getJSONArray("cards")
    val playlists = List(cards.length()) { index ->
        val card = cards.getJSONObject(index)
        val source = card.get("source") as String
        require(source in setOf("playlist", "import", "discover"))
        // Before DN added song cards, every batch was for albums.
        val kind = if (card.has("request_kind")) card.get("request_kind") as String else "album"
        require(kind == "album" || kind == "track")
        val tracks = kind == "track"
        val id = card.getString("id")
        require(id.lowercase().matches(mbid))
        val items = card.getJSONArray("items")
        require(items.length() > 0 && card.opt("waiting") == items.length())
        val pending = List(items.length()) { pos ->
            val item = items.getJSONObject(pos)
            // The group is only context. A song decision always sends the recording ID.
            val key = item.get("musicbrainz_id") as String
            require(key.lowercase().matches(mbid))
            val group = if (item.has("release_group_mbid")) item.get("release_group_mbid") as String else null
            if (tracks) require(group != null && group.lowercase().matches(mbid))
            else require((group == null || group.equals(key, ignoreCase = true)) && item.isNull("album_title"))
            ApprovalItem(key, item.getString("title"), item.getString("artist_name"),
                if (tracks) null else (item.opt("song_count") as? Int)?.takeIf { it > 0 },
                albumTitle = (item.opt("album_title") as? String)?.takeIf { it.isNotBlank() }, releaseGroup = group)
        }
        require(pending.distinctBy { it.id.lowercase() }.size == pending.size)
        PlaylistApproval(id, card.getString("name"), card.getString("requester_name"), pending,
            card.getString("created_at").also { require(it.isNotBlank()) }, viewer.id, tracks = tracks, source = source)
    }
    val adds = reply.optJSONArray("library_adds").objects().map { card ->
        val user = identifier(card.getString("user_id"))
        require(card.getString("id") == "adds:$user")
        val albums = card.getJSONArray("items").objects().map { item ->
            ApprovalItem(identifier(item.getString("album_id")), item.getString("title"), item.getString("artist_name"),
                if (item.isNull("songs")) null else (item.opt("songs") as? Int)?.takeIf { it > 0 } ?: throw RequestChanged(),
                item.getString("asked_at").also { require(it.isNotBlank()) })
        }
        require(albums.isNotEmpty() && albums.size == card.opt("waiting") && albums.distinctBy { it.id }.size == albums.size)
        PlaylistApproval("adds:$user", "Add from the server", card.getString("requester_name"), albums,
            card.getString("created_at"), viewer.id, user)
    }
    return (playlists + adds).also { require(it.distinctBy { card -> card.id.lowercase() }.size == it.size) }
}

// DN declines every waiting item omitted from approve. Recheck the entire card, not just the selection.
suspend fun DroppedNeedle.Session.decidePlaylist(card: PlaylistApproval, approved: Set<String>) {
    val ids = card.items.map { it.id }.filter { it in approved }
    require(ids.size == approved.size)
    if (playlistApprovals().singleOrNull { it.id == card.id } != card) throw RequestChanged()
    val reply = if (card.libraryUser != null) {
        val rejected = card.items.map { it.id }.filterNot { it in approved }
        mutate("POST", listOf("requests", "approvals", "library-adds", card.libraryUser, "decide"),
            JSONObject().put("approve_ids", JSONArray(ids)).put("reject_ids", JSONArray(rejected)))
    } else mutate("POST", listOf("requests", "approvals", "batches", card.id, "decide"),
        JSONObject().put("approve", JSONArray(ids)))
    if (reply.status != 200) throw RequestChanged()
    val data = reply.json()
    if (data.opt("approved") != ids.size || data.opt("rejected") != card.items.size - ids.size ||
        data.opt("skipped") != 0) throw RequestChanged()
}
