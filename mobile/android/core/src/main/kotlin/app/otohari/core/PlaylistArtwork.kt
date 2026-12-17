package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext
import kotlin.io.encoding.Base64

val Pin.hasCoverEditor get() = kind == Kind.Playlist || kind == Kind.Smart || kind == Kind.LocalSmart

/** Never derive the target or the artwork URL from a server-provided link. */
class PlaylistArtwork internal constructor(
    val pin: Pin, val owned: Boolean, val art: CollectionArt,
    internal val version: Long, internal val session: Any, internal val original: ByteArray?
) {
    val custom get() = original != null
    fun photo() = original?.copyOf()

    companion object {
        const val MAX_BYTES = 5 * 1024 * 1024

        fun key(owner: String?, pin: Pin?): String? {
            if (owner.isNullOrBlank() || pin == null || !pin.hasCoverEditor || pin.id.isBlank()) return null
            val identity = "$owner\u0000cover:" + pin.key
            return MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }
}

suspend fun DroppedNeedle.Session.playlistArtwork(pin: Pin): PlaylistArtwork {
    require(pin.kind == Kind.Playlist)
    val id = identifier(pin.id)
    val tile = "playlist:$id"
    require(CollectionArt.path(tile) != null)
    val data = read("playlists", id)
    require(data.opt("id") == id && data.opt("is_redacted") == false && data.opt("is_owner") is Boolean)
    val name = (data.opt("name") as? String)?.takeIf { it.isNotBlank() } ?: throw PlaylistChanged()
    val stamp = data.opt("updated_at")
    require(stamp is Int || stamp is Long)
    val version = (stamp as Number).toLong()
    require(version >= 0 && data.has("custom_cover_url"))
    val image = if (data.isNull("custom_cover_url")) null else {
        require(data.opt("custom_cover_url") == "/api/v3/playlists/$id/cover")
        artwork(tile)?.takeIf { it.size in 1..PlaylistArtwork.MAX_BYTES } ?: throw PlaylistChanged()
    }
    return PlaylistArtwork(pin.copy(title = name), data.opt("is_owner") == true, CollectionArt.playlist(data, id),
        version, sessionScope, image)
}

/** Compare the bytes too. Replacements have the same URL and may have the same timestamp.
 * DN has no conditional cover update. Never replay a mutation after an uncertain result. */
suspend fun DroppedNeedle.Session.setPlaylistArtwork(before: PlaylistArtwork, png: ByteArray?): PlaylistArtwork {
    require(before.session === sessionScope && before.owned && (png != null || before.custom))
    val bytes = png?.also { require(it.size in 1..PlaylistArtwork.MAX_BYTES) }?.copyOf()
    val current = playlistArtwork(before.pin)
    if (!current.owned || before.version != current.version || before.pin != current.pin ||
        !before.original.contentEquals(current.original)) throw PlaylistChanged()
    coroutineContext.ensureActive()
    val id = before.pin.id
    val target = listOf(id, "cover")
    if (bytes != null) {
        val reply = writePlaylist("POST", target, JSONObject().put("content_type", "image/png")
            .put("image_base64", Base64.encode(bytes)))
        if (reply.opt("cover_url") != "/api/v3/playlists/$id/cover") throw PlaylistChanged()
    } else if (writePlaylist("DELETE", target).opt("status") != "ok") throw PlaylistChanged()
    val result = playlistArtwork(before.pin)
    if (!result.owned || !result.original.contentEquals(bytes)) throw PlaylistChanged()
    return result
}
