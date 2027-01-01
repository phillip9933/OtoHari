package app.otohari.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// Kept only in the host's temporary dialog. Never attach the join code to the URL.
class JamDoor internal constructor(val qr: String? = null, val code: String? = null,
                                   val waiting: Boolean = false, val restricted: Boolean = false) {
    internal fun matches(other: JamDoor) = code == other.code && qr == other.qr &&
        restricted == other.restricted && waiting == other.waiting
}
enum class DoorChange { Issue, Disable }

private suspend fun DroppedNeedle.Session.readDoor(id: String, method: String = "GET"): JamDoor {
    val reply = mutate(method, listOf("jam", "guests"))
    if (method == "GET" && reply.status == 403) return JamDoor(restricted = true)
    if (reply.status != 200) throw JamChanged()
    val doc = reply.json()
    if (doc.has("link") && doc.isNull("link")) return JamDoor()
    val link = doc.getJSONObject("link")
    val code = link.get("code") as String
    val path = link.get("path") as String
    val prefix = "/share/jam/$id?sig="
    if (!code.matches(Regex("[0-9]{6}")) || !id.matches(Regex("[a-zA-Z0-9_-]+")) ||
        !path.startsWith(prefix) || !path.substring(prefix.length).matches(Regex("[0-9a-f]{32}"))) throw JamChanged()
    // Build on the listener's verified HTTPS base including its proxy prefix.
    return JamDoor(jamOrigin + path, code, link.get("guests_wait") as Boolean)
}

// Deciding whether to show the shortcut must not request a guest code.
fun DroppedNeedle.Session.canManageJamGuests(page: JamPage): Boolean =
    page.session === sessionScope && page.jam?.host == true && !offlineOnly

suspend fun DroppedNeedle.Session.guestDoor(page: JamPage, change: DoorChange? = null, expected: JamDoor? = null): JamDoor {
    val jam = page.jam ?: throw JamChanged()
    if (!canManageJamGuests(page)) throw JamChanged()
    val before = readDoor(jam.id)
    if (change == null) return before
    // DN can rotate the code without incrementing the Jam revision.
    if (expected == null || !before.matches(expected)) throw JamChanged()
    val latest = jams(following = page)?.jam ?: throw JamChanged()
    if (!latest.host || latest.id != jam.id ||
        latest.revision != jam.revision || offlineOnly) throw JamChanged()
    currentCoroutineContext().ensureActive()
    when (change) {
        DoorChange.Issue -> {
            if (before.restricted) throw JamChanged()
            val issued = readDoor(jam.id, "POST")
            if (issued.code == null || !issued.matches(readDoor(jam.id))) throw JamChanged()
            return issued
        }
        DoorChange.Disable -> {
            // DN still permits revocation after a host loses sharing rights.
            if (before.code == null && !before.restricted) throw JamChanged()
            val reply = mutate("DELETE", listOf("jam", "guests"))
            if (reply.status != 200 || reply.json().getString("id") != jam.id) throw JamChanged()
            return readDoor(jam.id).also { if (it.code != null) throw JamChanged() }
        }
    }
}
