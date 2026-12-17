package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

class AlbumCoverTarget internal constructor(
    internal val scope: Any, internal val admin: String, internal val pin: Pin, internal val profile: AlbumProfile
)

suspend fun DroppedNeedle.Session.albumCoverTarget(pin: Pin, profile: AlbumProfile): AlbumCoverTarget? {
    if (pin.kind != Kind.Album || (profile.group == null && profile.release == null) || offlineOnly) return null
    val user = read("me")
    val admin = (user.opt("id") as? String)?.takeIf { it.isNotBlank() && user.opt("role") == "admin" } ?: return null
    return AlbumCoverTarget(sessionScope, admin, pin, profile)
}

suspend fun DroppedNeedle.Session.refreshAlbumCover(target: AlbumCoverTarget): String {
    if (target.scope !== sessionScope || albumCoverTarget(target.pin, target.profile)?.admin != target.admin)
        throw RequestChanged()
    val latest = albumProfile(target.pin)
    if (latest.group != target.profile.group || latest.release != target.profile.release) throw RequestChanged()
    coroutineContext.ensureActive()
    val reply = mutate("POST", listOf("covers", "refresh"), JSONObject().put("local_album_id", target.pin.id))
    if (reply.status in setOf(404, 405, 501)) return "DN couldn’t find this album or doesn’t support cover refresh."
    if (reply.status != 200) throw RequestChanged()
    val result = reply.json()
    return when (result.getString("outcome")) {
        "unlinked" -> "This album isn’t linked to MusicBrainz."
        "missing" -> "No front cover found in Cover Art Archive."
        "unavailable" -> "Cover Art Archive is unavailable. Try again later."
        "found" -> {
            require(result.getString("cover_hash").matches(Regex("[0-9a-fA-F]{64}")))
            // Re-read DN’s preferred image, which may still be a local file. Keep other covers intact.
            val cover = image("covers/album/" + identifier(target.pin.id), refresh = true)
            when {
                cover.status != 200 -> "DN refreshed the cover but the image couldn’t be loaded."
                result.opt("has_local_art") == true && result.opt("prefer_local_cover_art") == true ->
                    "Archive cover refreshed. DN still prefers local artwork."
                else -> "Album cover refreshed."
            }
        }
        else -> throw RequestChanged()
    }
}
