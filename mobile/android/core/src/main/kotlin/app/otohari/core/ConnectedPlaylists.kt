package app.otohari.core

import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

enum class ConnectedPlaylist(val key: String, val title: String) {
    Public("include_public_playlists", "Other listeners’ public playlists"),
    Smart("include_smart_playlists", "My smart playlists (read-only)")
}

class ConnectedPlaylists internal constructor(internal val scope: Any, internal val values: Map<ConnectedPlaylist, Boolean>) {
    operator fun get(option: ConnectedPlaylist) = values[option]
}

private val connectedPath = listOf("me", "connect-apps")

private fun Reply.playlistFlags(): Map<ConnectedPlaylist, Boolean> {
    if (status == 401) throw SessionExpired()
    if (status in listOf(409, 412)) throw ProfileProblem("Your playlist preferences changed. Refresh before editing again.")
    if (status != 200) throw ProfileProblem("Couldn’t confirm playlist preferences. Refresh to try again.")
    val row = json()
    // PUT replaces the whole document. Reject unexpected fields rather than clearing them.
    val flags = ConnectedPlaylist.entries.mapNotNull { flag ->
        (row.opt(flag.key) as? Boolean)?.let { flag to it }
    }.toMap()
    require(ConnectedPlaylist.Public in flags && flags.size == row.length())
    return flags
}

suspend fun DroppedNeedle.Session.connectedPlaylists(): ConnectedPlaylists? {
    val reply = mutate("GET", connectedPath)
    if (reply.status in listOf(403, 404, 405, 501)) return null
    return ConnectedPlaylists(sessionScope, reply.playlistFlags())
}

suspend fun DroppedNeedle.Session.setConnectedPlaylist(
    original: ConnectedPlaylists, option: ConnectedPlaylist, enabled: Boolean
): ConnectedPlaylists {
    require(original.scope === sessionScope && option in original.values)
    if (original[option] == enabled) return original
    if (connectedPlaylists()?.values != original.values)
        throw ProfileProblem("Your playlist preferences changed. Refresh before editing again.")
    val desired = original.values + (option to enabled)
    val body = JSONObject()
    desired.forEach { (flag, value) -> body.put(flag.key, value) }
    coroutineContext.ensureActive()
    val saved = mutate("PUT", connectedPath, body).playlistFlags()
    if (saved != desired) throw ProfileProblem("Couldn’t confirm playlist preferences. Refresh to check them.")
    return ConnectedPlaylists(sessionScope, saved)
}
