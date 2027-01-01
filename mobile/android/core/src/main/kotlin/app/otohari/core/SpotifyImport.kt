package app.otohari.core

import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

enum class SpotifyImportMode { Create, Replace, Sync }

/** The session is part of equality. Never transfer an import choice to another account. */
@ConsistentCopyVisibility
data class SpotifySource internal constructor(
    internal val session: Any,
    val spotifyId: String?,
    val name: String,
    val owner: String,
    val count: Long?,
    val importedId: String?,
    val synced: Boolean,
    val needsReconnect: Boolean,
) {
    val mode get() = when {
        synced -> SpotifyImportMode.Sync
        importedId != null -> SpotifyImportMode.Replace
        else -> SpotifyImportMode.Create
    }
}

class SpotifySourcesChanged : IOException()
class SpotifyAccessError(val reason: Reason) : IOException() {
    enum class Reason { Link, Reconnect, Denied, Unsupported, Busy }
}

private val spotifyRoute = listOf("acquire", "spotify")
private val spotifyKey = Regex("[A-Za-z0-9_-]{1,64}")

private fun JSONObject.source(session: Any, liked: Boolean): SpotifySource {
    val id = if (liked) null else (get("id") as String).also { require(spotifyKey.matches(it) && it != "liked") }
    val title = if (liked) "Liked Songs" else (get("name") as String).also { require(it.isNotBlank()) }
    val reconnect = if (!liked) false else when (get("access")) {
        "ready" -> false
        "needs_reconnect" -> true
        else -> throw IOException()
    }
    val count = if (liked && isNull("track_count")) null else when (val n = get("track_count")) {
        is Long -> n
        is Int -> n.toLong()
        else -> throw IOException()
    }
    require(count == null || count >= 0)
    // An omitted replacement flag is ambiguous on an older server. Never
    // turn a potentially destructive re-import into an apparent new import.
    require(has("imported_playlist_id"))
    val imported = if (isNull("imported_playlist_id")) null else identifier(get("imported_playlist_id") as String)
    val synced = get("synced") as Boolean
    require(!synced || imported != null)
    return SpotifySource(session, id, title, opt("owner") as? String ?: "", count, imported, synced, reconnect)
}

/** The phone talks only to DroppedNeedle. It never receives Spotify credentials or follows cover URLs. */
suspend fun DroppedNeedle.Session.spotifySources(): List<SpotifySource> {
    val reply = mutate("GET", spotifyRoute + "playlists")
    when (reply.status) {
        400 -> throw SpotifyAccessError(SpotifyAccessError.Reason.Link)
        401 -> throw SessionExpired()
        403 -> throw SpotifyAccessError(SpotifyAccessError.Reason.Denied)
        404, 405 -> throw SpotifyAccessError(SpotifyAccessError.Reason.Unsupported)
        429, 503 -> throw SpotifyAccessError(SpotifyAccessError.Reason.Busy)
        200 -> Unit
        else -> throw IOException()
    }
    return withContext(Dispatchers.Default) {
        val data = reply.json()
        val playlists = data.getJSONArray("playlists")
        val rows = buildList {
            add(data.getJSONObject("liked_songs").source(sessionScope, liked = true))
            repeat(playlists.length()) { add(playlists.getJSONObject(it).source(sessionScope, liked = false)) }
        }
        require(rows.distinctBy { it.spotifyId }.size == rows.size)
        rows
    }
}

/** POST starts a DN background job. Its reply acknowledges the playlist, not finished tracks. */
suspend fun DroppedNeedle.Session.queueSpotifyImport(source: SpotifySource): String {
    require(source.session === sessionScope && !source.needsReconnect)
    // A web import or sync change can turn an add into replacement. Always
    // re-check the exact source that was reviewed, even if its name is unchanged.
    if (source !in spotifySources()) throw SpotifySourcesChanged()
    coroutineContext.ensureActive()
    val id = source.spotifyId
    val reply = if (id == null) mutate("POST", spotifyRoute + listOf("liked-songs", "import"))
        else mutate("POST", spotifyRoute + listOf("playlists", id, "import"), JSONObject().put("name", source.name))
    when (reply.status) {
        401 -> throw SessionExpired()
        403 -> throw SpotifyAccessError(SpotifyAccessError.Reason.Denied)
        409 -> if (id == null) throw SpotifyAccessError(SpotifyAccessError.Reason.Reconnect) else throw IOException()
        200 -> Unit
        else -> throw IOException()
    }
    val playlistId = identifier(reply.json().get("playlist_id") as String)
    require(source.importedId == null || source.importedId == playlistId)
    return playlistId
}
