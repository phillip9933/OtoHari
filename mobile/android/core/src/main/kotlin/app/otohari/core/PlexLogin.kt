package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

// Match DN v3's complete Plex authorization URL. No additional parameters, return
// targets, arbitrary hosts or URLs containing the private polling proof.
private val plexPage = Regex(
    """https://app\.plex\.tv/auth#\?clientID=[a-zA-Z0-9._~-]{1,128}&code=[a-zA-Z0-9._~-]{1,128}&context%5Bdevice%5D%5Bproduct%5D=DroppedNeedle"""
)

private fun Reply.plexBody(): JSONObject {
    when (status) {
        200 -> return runCatching { json() }.getOrNull() ?: invalidPlex()
        401, 403 -> throw LinkFailure("Plex sign-in was declined or expired.")
        429 -> throw LinkFailure("Too many attempts. Try again later.")
        else -> throw LinkFailure("Plex sign-in is unavailable. Check your server.")
    }
}

private fun invalidPlex(): Nothing = throw LinkFailure("Couldn’t verify the Plex sign-in response.")

/** Only DN receives the PIN proof. A cancelled or expired attempt cannot publish a session. */
internal suspend fun plexLogin(
    address: String, clock: () -> Long, wait: suspend (Long) -> Unit,
    show: (Approval) -> Unit, post: suspend (String?) -> Reply
): String {
    val start = post(null).plexBody()
    coroutineContext.ensureActive()
    val id = when (val number = start.opt("pin_id")) {
        is Int -> number.toLong()
        is Long -> number
        else -> invalidPlex()
    }
    val secret = start.opt("pin_secret") as? String ?: invalidPlex()
    val page = start.opt("authorize_url") as? String ?: invalidPlex()
    if (id <= 0 || !secret.matches(Regex("[A-Za-z0-9_-]{32,128}={0,2}")) ||
        !plexPage.matches(page) || page.contains(secret.trimEnd('='))) invalidPlex()
    val claim = JSONObject().put("pin_id", id).put("pin_secret", secret).put("transport", "bearer").toString()
    val deadline = clock() + 300_000
    show(Approval("", address, page))
    var interval = 3_000L
    while (clock() < deadline) {
        wait(interval.coerceAtMost((deadline - clock()).coerceAtLeast(0)))
        coroutineContext.ensureActive()
        if (clock() >= deadline) break
        val reply = post(claim)
        coroutineContext.ensureActive()
        if (clock() >= deadline) break
        if (reply.status == 429) {
            interval = (interval + 5_000).coerceAtMost(30_000)
            continue
        }
        val body = reply.plexBody()
        when (body.opt("completed")) {
            false -> if (!body.isNull("token") || !body.isNull("user")) invalidPlex()
            true -> {
                val token = body.opt("token") as? String ?: invalidPlex()
                val user = body.optJSONObject("user")?.opt("id") as? String
                if (user.isNullOrBlank() || !token.matches(Regex("[!-~]{1,8192}")) || token == secret) invalidPlex()
                return token
            }
            else -> invalidPlex()
        }
    }
    throw LinkFailure("Plex sign-in timed out. Start again.")
}
