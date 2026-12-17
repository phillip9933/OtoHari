package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

class SignOutPending : IOException("This device session is signing out. Use a new sign-in.")

/** The vault commits active sign-in and pending logouts as one authenticated value.
 * A queued session can only perform logout. Never expose it as a restorable login. */
class SessionJournal private constructor(
    initial: DroppedNeedle.Session?,
    private val work: MutableList<Logout>
) {
    var active: DroppedNeedle.Session? = initial
        private set

    class Logout internal constructor(
        val id: UUID, internal val queued: Long, private val session: DroppedNeedle.Session
    ) {
        val page get() = session.sessionsPage
        suspend fun revoke() = session.revoke()
        internal fun matches(other: DroppedNeedle.Session) = other.offlineScope == session.offlineScope
        internal fun record() = JSONObject().put("id", id.toString()).put("queued", queued)
            .put("session", session.record())
    }

    val pending: List<Logout> get() = work.toList()

    fun pair(session: DroppedNeedle.Session, remember: Boolean) {
        if (work.any { it.matches(session) }) throw SignOutPending()
        check(active == null)
        if (remember) {
            check(work.size < MAX_ITEMS)
            active = session
        }
    }

    fun signOut(expected: DroppedNeedle.Session, now: Long) {
        val saved = checkNotNull(active)
        check(saved.offlineScope == expected.offlineScope)
        work.add(0, Logout(UUID.randomUUID(), now, saved))
        active = null
    }

    fun complete(id: UUID) = work.removeAll { it.id == id }

    // v3 sessions expire absolutely 30 days after issuance, even if the reply was lost.
    fun prune(now: Long) = work.removeAll { it.queued <= now - LIFETIME }

    fun write(store: (ByteArray?) -> Unit) {
        val saved = active
        if (work.isEmpty()) {
            if (saved == null) store(null) else saved.saveToVault(store)
            return
        }
        val entries = JSONArray()
        work.forEach { entries.put(it.record()) }
        val data = JSONObject().put("version", 2).put("active", saved?.record() ?: JSONObject.NULL)
            .put("pending", entries).toString().toByteArray()
        try {
            require(data.size <= MAX_BYTES)
            store(data)
        } finally { data.fill(0) }
    }

    companion object {
        private const val MAX_ITEMS = 16
        private const val LIFETIME = 30L * 24 * 60 * 60 * 1000
        const val MAX_BYTES = 1024 * 1024

        private fun DroppedNeedle.Session.record(): JSONObject {
            lateinit var value: JSONObject
            saveToVault { value = JSONObject(it.decodeToString()) }
            return value
        }

        fun read(data: ByteArray?, client: String): SessionJournal {
            if (data == null) return SessionJournal(null, mutableListOf())
            require(data.size in 1..MAX_BYTES)
            val root = JSONObject(data.decodeToString(throwOnInvalidSequence = true))
            if (!root.has("version")) return SessionJournal(DroppedNeedle.restore(data, client), mutableListOf())
            require(root.get("version") == 2 && root.has("active"))
            fun restore(row: JSONObject): DroppedNeedle.Session {
                val bytes = row.toString().toByteArray()
                return try { DroppedNeedle.restore(bytes, client) } finally { bytes.fill(0) }
            }
            val active = if (root.isNull("active")) null else restore(root.getJSONObject("active"))
            val items = root.getJSONArray("pending")
            require(items.length() in 1..(if (active == null) MAX_ITEMS else MAX_ITEMS - 1))
            val work = MutableList(items.length()) { index ->
                val item = items.getJSONObject(index)
                Logout(UUID.fromString(item.getString("id")), item.getLong("queued"), restore(item.getJSONObject("session")))
            }
            require(work.distinctBy { it.id }.size == work.size)
            require(active == null || work.none { it.matches(active) })
            return SessionJournal(active, work)
        }
    }
}
