package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * One per paired phone session. A watch sees labels and ephemeral positions.
 * The phone keeps the exact original Pins and must still recheck availability
 * and the active session when it starts playback.
 */
class WearLibrary(private val monotonicMs: () -> Long) {
    private data class Page(val owner: Any, val ticket: String, val issued: Long, val rows: List<Pin>)
    private var page: Page? = null

    @Synchronized fun clear() { page = null }

    // Call when the watch opens the library or explicitly refreshes it. Playback
    // clock updates don't invalidate the list while the user is choosing a row.
    @Synchronized fun snapshot(session: Any, pins: List<Pin>, recent: List<Pin>): String {
        val rows = (pins.asSequence() + recent.asSequence()).filter {
            kind(it) != null && it.id.isNotBlank() && label(it.title) != null
        }.distinctBy { it.kind to it.id }.take(MAX_ROWS).toList()
        val snapshot = Page(session, UUID.randomUUID().toString(), monotonicMs(), rows)
        val items = JSONArray()
        rows.forEach { pin -> items.put(JSONObject().put("kind", kind(pin)).put("title", label(pin.title))) }
        page = snapshot
        return JSONObject().put("ticket", snapshot.ticket).put("items", items).toString()
    }

    // No automatic playback on malformed, stale or repeated messages. A valid
    // command consumes its ticket before any asynchronous work can begin.
    @Synchronized fun resolve(session: Any, command: String): Pin? {
        val view = page ?: return null
        if (view.owner !== session || monotonicMs() - view.issued !in 0L until LIFETIME_MS) {
            clear()
            return null
        }
        if (command.length !in 1..128 || !commandShape.matches(command)) return null
        val body = runCatching { JSONObject(command) }.getOrNull() ?: return null
        if (body.length() != 2 || !(body.opt("ticket") as? String).equals(view.ticket, ignoreCase = true)) return null
        val index = body.opt("index") as? Int ?: return null
        val result = view.rows.getOrNull(index) ?: return null
        clear()
        return result
    }

    private fun kind(pin: Pin) = when (pin.kind) {
        Kind.Album -> "album"
        Kind.Playlist -> "playlist"
        Kind.Smart -> "smart"
        else -> null
    }

    private val ticket = """"ticket"\s*:\s*"[a-fA-F0-9-]{36}""""
    private val index = """"index"\s*:\s*(?:[0-9]|1[01])"""
    private val commandShape = Regex("""\s*\{\s*(?:$ticket\s*,\s*$index|$index\s*,\s*$ticket)\s*}\s*""")
    class Selection internal constructor(private val ticket: String, val rows: List<Row>) {
        fun command(index: Int): String? = if (index !in rows.indices) null else
            JSONObject().put("ticket", ticket).put("index", index).toString()
    }

    data class Row(val title: String, val kind: Kind)

    companion object {
        // Live MessageClient paths. Never write a page into the persisted Data Layer.
        const val REQUEST = "/otohari/wear/library/request/"
        const val RESPONSE = "/otohari/wear/library/response/"
        const val OPEN = "open"
        const val PLAYING = "playing"
        const val STALE = "stale"
        const val OFFLINE = "offline"
        const val UNAVAILABLE = "unavailable"
        const val MAX_BYTES = 4096
        const val MAX_ROWS = 12
        const val LIFETIME_MS = 120_000L
        val requestID = Regex("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}")

        // Reject the entire page if any row is malformed. Dropping one would
        // shift every later index and could play the wrong album on the phone.
        fun decode(raw: String): Selection? {
            if (raw.length > MAX_BYTES || raw.toByteArray().size > MAX_BYTES) return null
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val ticket = json.opt("ticket") as? String ?: return null
            val items = json.optJSONArray("items") ?: return null
            if (!requestID.matches(ticket) || json.length() != 2 || items.length() > MAX_ROWS) return null
            val rows = List(items.length()) { index ->
                val item = items.optJSONObject(index) ?: return null
                val title = item.opt("title") as? String ?: return null
                if (item.length() != 2 || title != label(title)) return null
                val kind = when (item.opt("kind")) {
                    "album" -> Kind.Album
                    "playlist" -> Kind.Playlist
                    "smart" -> Kind.Smart
                    else -> return null
                }
                Row(title, kind)
            }
            return Selection(ticket, rows)
        }

        private val privateText = Regex("""(?i)(://|www\.|@|token\s*[:=]|password\s*[:=]|bearer\s|api[ _-]?key\s*[:=]|[a-z0-9_-]{32,})""")

        private fun label(title: String): String? {
            if (title.length > 512 || title.toByteArray().size > 512 ||
                title.any(Char::isISOControl) || privateText.containsMatchIn(title)) return null
            val short = WearCodec.sanitizeText(title, 80).trimEnd { it.isHighSurrogate() }
            var end = short.length
            while (end > 0 && short.substring(0, end).toByteArray().size > 80) {
                end = short.offsetByCodePoints(end, -1)
            }
            return short.substring(0, end).trimEnd().takeIf { it.isNotBlank() }
        }
    }
}
