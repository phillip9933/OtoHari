package app.otohari.listening

import app.otohari.core.QuickRow
import java.util.UUID

/** Opaque handles are scoped to one signed-in browser. Never parse IDs as paths or track IDs. */
internal class CarRows {
    private val prefix = UUID.randomUUID().toString()
    private var serial = 0L
    private val roots = mutableMapOf<String, QuickRow>()
    private val entries = LinkedHashMap<String, QuickRow>(256, 0.75f, true)

    fun publish(rows: List<QuickRow>, root: Boolean = false): List<Pair<String, QuickRow>> {
        require(rows.size <= 100)
        return rows.mapIndexed { index, row ->
            val key = if (root) "$prefix.root.$index" else "$prefix.${++serial}"
            if (root) roots[key] = row
            else {
                if (entries.size >= 512) entries.remove(entries.keys.first())
                entries[key] = row
            }
            key to row
        }
    }

    operator fun get(id: String): QuickRow? = if (id.length > 80) null else roots[id] ?: entries[id]
    fun clear() { roots.clear(); entries.clear() }
}
