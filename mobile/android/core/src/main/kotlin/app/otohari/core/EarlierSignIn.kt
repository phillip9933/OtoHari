package app.otohari.core

import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.coroutineContext

/** A single active login from the shipping phone's protected storage. Never use the
 * editable address field or a new proxy with an old token. Reviewing is local. */
class EarlierSignIn private constructor(
    val address: String, val listener: String, private val owner: String, private val token: String,
    private val proxyId: String?, private val proxySecret: String?
) {
    val usesProxy get() = proxyId != null
    // Same per-server, per-listener key as 1.8 OfflineStore. No network lookup.
    val offlineKey get() = EarlierDownloads.digest(address + "\n" + owner)

    companion object {
        // Only the shipping app container can hold 1.8 settings and pins.
        fun hasLegacyContainer(packageName: String) = packageName == "app.droppedneedle.mobile"

        const val KEY = "capacitor-storage_dn.mobile.session"
        private const val PROXY = "capacitor-storage_dn.mobile.cloudflare."

        // SecureStorage wraps connection.ts's JSON string in a second JSON string.
        private fun unwrap(value: String): JSONObject {
            require(value.length in 1..65536)
            val outer = JSONTokener(value)
            val text = outer.nextValue() as String
            require(outer.nextClean() == '\u0000')
            val inner = JSONTokener(text)
            val row = inner.nextValue() as JSONObject
            require(inner.nextClean() == '\u0000')
            return row
        }

        fun review(read: (String) -> String?): EarlierSignIn? {
            val row = unwrap(read(KEY) ?: return null)
            val wrapped = row.has("revocations") || row.has("active")
            val pending = if (wrapped) row.getJSONArray("revocations") else null
            if (wrapped && row.isNull("active")) return null
            val active = if (wrapped) row.getJSONObject("active") else row
            val server = active.get("serverUrl") as String
            val token = active.get("token") as String
            val owner = identifier(active.get("userId") as String)
            require(token.matches(Regex("[!-~]{1,8192}")))
            require(server.length <= 2048 && server.startsWith("https://") &&
                server.all { it in '!'..'~' } && !server.endsWith('/') && '\\' !in server &&
                '@' !in server.substringAfter("://").substringBefore('/'))
            val client = DroppedNeedle(server, "otohari")
            require(client.serverAddress.removeSuffix("/") == server)
            if (pending != null) for (index in 0 until pending.length()) {
                val item = pending.getJSONObject(index)
                require(item.get("serverUrl") is String && item.get("token") is String)
                if (item.get("token") == token) return null
            }
            val proxy = read(PROXY + server)?.let(::unwrap)
            val id = proxy?.let { it.get("clientId") as String }
            val secret = proxy?.let { it.get("clientSecret") as String }
            if (id != null) client.withProxy(id, checkNotNull(secret))
            val label = (active.get("displayName") as String).ifBlank { owner }
            require(label.length <= 512 && label.none { it.isISOControl() })
            return EarlierSignIn(server, label, owner, token, id, secret)
        }
    }

    private fun recheck(read: (String) -> String?) {
        val current = checkNotNull(review(read))
        check(current.address == address && current.listener == listener && current.owner == owner &&
            current.token == token && current.proxyId == proxyId && current.proxySecret == proxySecret)
    }

    suspend fun confirm(name: String, read: (String) -> String?) =
        verify(name, read, DroppedNeedle(address, "otohari"))

    internal suspend fun verify(name: String, read: (String) -> String?, client: DroppedNeedle): DroppedNeedle.Session {
        coroutineContext.ensureActive()
        require(client.serverAddress.removeSuffix("/") == address)
        recheck(read)
        val source = if (proxyId == null) client else client.withProxy(proxyId, checkNotNull(proxySecret))
        val session = source.verifiedToken(token, name, owner)
        recheck(read)
        coroutineContext.ensureActive()
        return session
    }
}

