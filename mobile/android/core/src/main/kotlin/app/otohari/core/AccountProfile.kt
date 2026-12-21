package app.otohari.core

import java.io.IOException
import kotlin.coroutines.coroutineContext
import kotlin.io.encoding.Base64
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

enum class ProfileField(val label: String, internal val key: String) {
    Name("Display name", "display_name"), Username("Username", "username"), Email("Email", "email");

    fun normalized(raw: String): String? {
        val value = raw.trim()
        return when (this) {
            Name -> value.takeIf { it.codePointCount(0, it.length) in 1..64 }
            Username -> value.takeIf { it.matches(Regex("[A-Za-z0-9._-]{3,32}")) }
            Email -> value.lowercase().takeIf { it.isEmpty() || ('@' in it && it.toByteArray().size >= 5) }
        }
    }
}

class ProfileProblem(val explanation: String) : IOException(explanation)

/** A missing key is unsupported. An explicit null is a field the listener can fill. */
class AccountProfile internal constructor(internal val scope: Any, row: JSONObject) {
    val libraryAccess = LibraryAccess.from(row)
    internal val owner = identifier(row.get("id") as String)
    val name = row.get("display_name") as String
    private fun text(row: JSONObject, key: String): String? = when {
        !row.has(key) -> null
        row.isNull(key) -> ""
        else -> row.get(key) as String
    }

    private val username = text(row, "username")?.let { text(row, "username_display").orEmpty().ifEmpty { it } }
    private val email = text(row, "email")
    internal val avatar = text(row, "avatar_url")
    val photoSupported get() = avatar != null
    val hasPhoto get() = !avatar.isNullOrEmpty()
    fun avatarChanged(previous: AccountProfile) = avatar != previous.avatar
    fun value(field: ProfileField) = when (field) {
        ProfileField.Name -> name
        ProfileField.Username -> username
        ProfileField.Email -> email
    }
}

private const val photoLimit = 5 * 1024 * 1024
private const val changed = "Your DN profile changed. Refresh before editing again."
private const val unverified = "Couldn’t confirm the change. Refresh your profile before trying again."

private fun Reply.profile(scope: Any): AccountProfile {
    when (status) {
        401 -> throw SessionExpired()
        404, 405, 501 -> throw ProfileProblem("This DN server doesn’t support this profile option.")
        409 -> throw ProfileProblem("That username or email is already in use.")
        400, 422 -> throw ProfileProblem("DN couldn’t accept that value. Check it and try again.")
        200 -> return AccountProfile(scope, json())
        else -> throw IOException()
    }
}

suspend fun DroppedNeedle.Session.accountProfile() = mutate("GET", listOf("me")).profile(sessionScope)

private suspend fun DroppedNeedle.Session.checkProfile(before: AccountProfile, matches: (AccountProfile) -> Boolean) {
    require(before.scope === sessionScope)
    val latest = accountProfile()
    if (latest.owner != before.owner || !matches(latest)) throw ProfileProblem(changed)
    coroutineContext.ensureActive()
}

suspend fun DroppedNeedle.Session.isDisplayNameListed(profile: AccountProfile): Boolean {
    require(profile.scope === sessionScope)
    return listenerDirectory().any { it.id == profile.owner }
}

// DN has no conditional profile mutation. Compare only the edited field, send it once,
// and verify the account and result returned by the endpoint.
suspend fun DroppedNeedle.Session.updateProfile(before: AccountProfile, field: ProfileField, raw: String,
                                               shareCurrentName: Boolean = false): AccountProfile {
    val value = requireNotNull(field.normalized(raw))
    val previous = requireNotNull(before.value(field))
    // An explicit same-value PATCH is how DN marks an automatically
    // assigned name as chosen. Never do this on a routine no-op save.
    if (shareCurrentName) require(field == ProfileField.Name && previous == value)
    else require(previous != value)
    checkProfile(before) { it.value(field) == previous }
    val body = JSONObject().put(field.key, if (value.isEmpty()) JSONObject.NULL else value)
    val result = if (field == ProfileField.Name) mutate("PATCH", listOf("me"), body)
        else mutate("PUT", listOf("me", field.key), body)
    val saved = result.profile(sessionScope)
    if (saved.owner != before.owner || saved.value(field) != value) throw ProfileProblem(unverified)
    if (shareCurrentName && !isDisplayNameListed(saved)) throw ProfileProblem(unverified)
    return saved
}

suspend fun DroppedNeedle.Session.profilePhoto(profile: AccountProfile): ByteArray? {
    require(profile.scope === sessionScope)
    if (!profile.hasPhoto) return null
    // A provider's avatar URL may refer to another host. Always address our own DN user.
    val version = profile.avatar?.substringAfter("?v=", "")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
    val reply = mutate("GET", listOf("users", profile.owner, "avatar"),
        query = if (version == null) emptyMap() else mapOf("v" to version))
    if (reply.status == 401) throw SessionExpired()
    if (reply.status != 200 || reply.bytes.size !in 1..photoLimit) throw IOException()
    return reply.bytes
}

suspend fun DroppedNeedle.Session.setProfilePhoto(before: AccountProfile, png: ByteArray): AccountProfile {
    require(before.photoSupported && png.size in 1..photoLimit)
    val bytes = png.copyOf()
    checkProfile(before) { it.avatar == before.avatar }
    val body = JSONObject().put("content_type", "image/png").put("image_base64", Base64.encode(bytes))
    val saved = mutate("POST", listOf("me", "avatar"), body).profile(sessionScope)
    if (saved.owner != before.owner || !saved.hasPhoto || saved.avatar == before.avatar ||
        !bytes.contentEquals(profilePhoto(saved))) throw ProfileProblem(unverified)
    return saved
}
