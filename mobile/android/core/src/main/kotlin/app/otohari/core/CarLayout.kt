package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

enum class CarTab(val key: String, val title: String) {
    Library("library", "Library"),
    Playlists("playlists", "Playlists"),
    Favorites("favorites", "Favorites"),
    Downloads("downloads", "Downloads"),
    Pinned("pinned", "Pinned"),
    Queue("queue", "Play Queue"),
    Recent("recent", "Recently played"),
    Discover("discover", "Discover");

    val prefersGrid: Boolean
        get() = this == Playlists || this == Pinned || this == Discover
}

enum class CarAction(val key: String, val title: String) {
    Favorite("favorite", "Favorite"),
    Rate("rate", "Star rating"),
    Shuffle("shuffle", "Shuffle"),
    Repeat("repeat", "Repeat"),
    TrackRadio("radio", "Track radio / Queue Mix"),
    Speed("speed", "Playback speed");
}

/** Per-listener customization for Android Auto and CarPlay browse tabs and Now Playing controls. */
data class CarLayout(
    val tabs: List<CarTab> = defaultTabs,
    val gridBrowse: Boolean = true,
    val showArtwork: Boolean = true,
    val offlineOnly: Boolean = false,
    val actions: List<CarAction> = defaultActions,
) {
    val normalizedTabs: List<CarTab> = sanitizeTabs(tabs)
    val normalizedActions: List<CarAction> = sanitizeActions(actions)

    fun effectiveTabs(limit: Int, downloads: Boolean, sessionOffline: Boolean = false): List<CarTab> {
        val cap = if (limit > 0) limit else MAX_TABS
        if (sessionOffline || offlineOnly) {
            val offlineTabs = buildList {
                if (downloads) add(CarTab.Downloads)
                if (CarTab.Queue in normalizedTabs) add(CarTab.Queue)
            }
            return offlineTabs.take(cap)
        }
        val filtered = normalizedTabs.filter { downloads || it != CarTab.Downloads }
        val result = if (filtered.isEmpty()) listOf(CarTab.Library) else filtered
        return result.take(cap)
    }

    fun toggleTab(tab: CarTab): CarLayout {
        val current = normalizedTabs
        val next = if (tab in current) {
            if (current.size <= 1) return this
            current - tab
        } else {
            if (current.size >= MAX_TABS) return this
            current + tab
        }
        return copy(tabs = next)
    }

    fun moveTab(tab: CarTab, delta: Int): CarLayout {
        val current = normalizedTabs.toMutableList()
        val index = current.indexOf(tab)
        val target = index + delta
        if (index < 0 || target !in current.indices) return this
        current.add(target, current.removeAt(index))
        return copy(tabs = current)
    }

    fun toggleAction(action: CarAction): CarLayout {
        val current = normalizedActions
        val next = if (action in current) {
            current - action
        } else {
            if (current.size >= MAX_ACTIONS) return this
            current + action
        }
        return copy(actions = next)
    }

    fun moveAction(action: CarAction, delta: Int): CarLayout {
        val current = normalizedActions.toMutableList()
        val index = current.indexOf(action)
        val target = index + delta
        if (index < 0 || target !in current.indices) return this
        current.add(target, current.removeAt(index))
        return copy(actions = current)
    }

    fun encode(): String = JSONObject()
        .put("tabs", JSONArray(normalizedTabs.map { it.key }))
        .put("gridBrowse", gridBrowse)
        .put("showArtwork", showArtwork)
        .put("offlineOnly", offlineOnly)
        .put("actions", JSONArray(normalizedActions.map { it.key }))
        .toString()

    companion object {
        const val MAX_TABS = 4
        const val MAX_ACTIONS = 4
        val defaultTabs = listOf(CarTab.Library, CarTab.Playlists, CarTab.Favorites, CarTab.Downloads)
        val defaultActions = listOf(CarAction.Favorite, CarAction.Rate, CarAction.TrackRadio, CarAction.Repeat)

        private fun sanitizeTabs(raw: List<CarTab>): List<CarTab> {
            val unique = raw.distinct().take(MAX_TABS)
            return unique.ifEmpty { defaultTabs }
        }

        private fun sanitizeActions(raw: List<CarAction>): List<CarAction> =
            raw.distinct().take(MAX_ACTIONS)

        fun restore(raw: String?): CarLayout {
            val row = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return CarLayout()
            val tabs = row.optJSONArray("tabs")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val key = arr.optString(i)
                    CarTab.entries.find { it.key == key }
                }
            } ?: defaultTabs
            val actions = row.optJSONArray("actions")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val key = arr.optString(i)
                    CarAction.entries.find { it.key == key }
                }
            } ?: defaultActions
            return CarLayout(
                tabs = sanitizeTabs(tabs),
                gridBrowse = row.opt("gridBrowse") != false,
                showArtwork = row.opt("showArtwork") != false,
                offlineOnly = row.opt("offlineOnly") == true,
                actions = sanitizeActions(actions),
            )
        }
    }
}
