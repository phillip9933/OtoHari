package app.otohari.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

/** DN can serve a partial board while a background build finishes. */
class DiscoverProgress internal constructor(document: JSONObject) {
    val refreshing = document.opt("refreshing") == true
    private val states = document.optJSONArray("section_states").objects().associate {
        it.optString("key") to it.optString("state")
    }

    fun notice(layout: DiscoverLayout, empty: Boolean): String? {
        if (refreshing) return "Updating recommendations…"
        for (block in layout.sections) {
            val title = layout.titles[block] ?: block.title
            when (states[block.key]) {
                "kept" -> return "Showing an earlier version of $title."
                "source_down" -> return "Temporarily unavailable · $title"
                "building" -> return "Preparing $title…"
                "needs_taste" -> if (empty) return "Play more music to help DN build $title."
                "needs_link" -> if (empty) return "Link a listening service in DN for $title."
            }
        }
        return null
    }

    /** Only read the existing build. Never request a second rebuild or replace rows on timeout. */
    suspend fun settled(session: DroppedNeedle.Session, includeDeck: Boolean,
                        wait: suspend (Long) -> Unit = { delay(it) }): BrowsePage? {
        if (!refreshing) return null
        val document = session.awaitBoard("discover", wait) ?: return null
        return session.discoverPage(document, includeDeck)
    }
}

internal suspend fun DroppedNeedle.Session.awaitBoard(path: String, wait: suspend (Long) -> Unit): JSONObject? {
    for (seconds in listOf(2L, 3L, 5L, 8L, 12L)) {
        if (offlineOnly) return null
        wait(seconds * 1000)
        currentCoroutineContext().ensureActive()
        if (offlineOnly) return null
        val document = read(path)
        currentCoroutineContext().ensureActive()
        val sections = requireNotNull(document.optJSONArray("sections"))
        require(document.opt("refreshing") is Boolean && (0 until sections.length()).all { sections.optJSONObject(it) != null })
        if (!document.getBoolean("refreshing")) return document
    }
    return null
}

internal suspend fun DroppedNeedle.Session.discoverPage(document: JSONObject, includeDeck: Boolean) =
    BrowsePage(picks = discoverRows(document, separateStations = true, owner = sessionScope), soundSeed = soundSeed(document),
        guides = boardGuides(document, includeDeck), progress = DiscoverProgress(document))
