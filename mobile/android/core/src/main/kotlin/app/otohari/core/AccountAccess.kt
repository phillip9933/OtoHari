package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

suspend fun DroppedNeedle.signInWithToken(raw: String, name: String): DroppedNeedle.Session =
    verifiedToken(raw, name, null)

internal suspend fun DroppedNeedle.verifiedToken(raw: String, name: String, owner: String?): DroppedNeedle.Session {
    val token = raw.trim()
    if (!token.matches(Regex("[!-~]{1,8192}"))) throw LinkFailure("Enter a valid device token.")
    val session = Session(token, name)
    val me = try { session.read("me") }
        catch (_: SessionExpired) { throw LinkFailure("DN rejected this token. Check the server and token.") }
    coroutineContext.ensureActive()
    if ((me.opt("id") as? String).isNullOrBlank() || me.opt("display_name") !is String ||
        (owner != null && me.opt("id") != owner))
        throw LinkFailure("Couldn’t verify your DN account.")
    return session
}

// Not a data class. The action must refer to an unmodified row returned by this sign-in.
class LoginDevice internal constructor(
    internal val scope: Any, internal val id: String, val kind: String, val label: String,
    val createdAt: Long, val lastSeenAt: Long, val expiresAt: Long, val current: Boolean
) {
    val canRevoke get() = !current && (kind == "standard" || kind == "companion")
}

class LinkedService internal constructor(val service: String, val username: String, val enabled: Boolean)

private suspend fun DroppedNeedle.Session.accountRows(path: String, key: String): List<JSONObject>? {
    val reply = mutate("GET", path.split('/'))
    return when (reply.status) {
        404, 405, 501 -> null
        200 -> {
            val rows = reply.json().getJSONArray(key)
            List(rows.length()) { rows.getJSONObject(it) }
        }
        else -> throw IOException()
    }
}

private fun JSONObject.seconds(key: String): Long = when (val number = get(key)) {
    is Long -> number
    is Int -> number.toLong()
    else -> throw IOException()
}.also { if (it !in 0..253402300799L) throw IOException() }

suspend fun DroppedNeedle.Session.loginDevices(): List<LoginDevice>? {
    val devices = accountRows("auth/sessions", "sessions")?.map {
        LoginDevice(sessionScope, identifier(it.get("id") as String), it.get("kind") as String,
            it.get("label") as String, it.seconds("created_at"), it.seconds("last_seen_at"),
            it.seconds("expires_at"), it.get("current") as Boolean)
    } ?: return null
    if (devices.count { it.current } != 1 || devices.distinctBy { it.id }.size != devices.size) throw IOException()
    return devices
}

suspend fun DroppedNeedle.Session.linkedServices(): List<LinkedService>? =
    accountRows("me/connections", "connections")?.map {
        LinkedService(it.get("service") as String, it.get("username") as String, it.get("enabled") as Boolean)
    }

suspend fun DroppedNeedle.Session.revokeDevice(target: LoginDevice): List<LoginDevice> {
    if (target.scope !== sessionScope || !target.canRevoke) throw IOException()
    // Last use can change while the confirmation is open.
    val fresh = loginDevices()?.singleOrNull { it.id == target.id } ?: throw IOException()
    if (!fresh.canRevoke || fresh.kind != target.kind || fresh.label != target.label ||
        fresh.createdAt != target.createdAt) throw IOException()
    coroutineContext.ensureActive()
    if (mutate("DELETE", listOf("auth", "sessions", target.id)).status != 204) throw IOException()
    return loginDevices()?.takeIf { rows -> rows.none { it.id == target.id } } ?: throw IOException()
}
