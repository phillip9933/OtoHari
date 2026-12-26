package app.otohari.core

import org.json.JSONArray
import org.json.JSONObject

/** Modular sections available on the phone artist page. */
enum class ArtistWidget(val key: String, val title: String, val subtitle: String) {
    InLibrary("in_library", "In your library", "Horizontal strip of albums you own"),
    TrackSpotlight("track_spotlight", "Top songs & tracks", "Swipe between Top Songs, My Favorites, and My Rated"),
    FullDiscography("full_discography", "Full discography", "All albums, EPs, and singles with MusicBrainz status"),
    Bio("bio", "Artist bio", "Biography, origin, and tags"),
    TopSongs("top_songs", "Top Songs", "Standalone list ranked by ListenBrainz when available"),
    Favorites("favorites", "My favorites", "Standalone list of your favorite tracks"),
    Rated("rated", "My rated", "Standalone list of your rated tracks"),
    SimilarArtists("similar_artists", "Similar artists", "Related artists in your library");

    companion object {
        fun fromKey(raw: String?): ArtistWidget? {
            if (raw.isNullOrBlank()) return null
            val clean = raw.trim()
            return entries.find {
                it.key.equals(clean, ignoreCase = true) || it.name.equals(clean, ignoreCase = true)
            }
        }
    }
}

/** Per-device ordered and toggleable layout for the stacked phone artist page. */
data class ArtistPageLayout(
    val widgets: List<ArtistWidget> = defaultWidgets,
    val hidden: Set<ArtistWidget> = emptySet()
) {
    val visibleWidgets: List<ArtistWidget>
        get() = widgets.filter { it !in hidden }

    val allOrderedWidgets: List<ArtistWidget>
        get() = widgets + ArtistWidget.entries.filter { it !in widgets }

    fun isVisible(widget: ArtistWidget): Boolean = widget in widgets && widget !in hidden

    fun toggle(widget: ArtistWidget): ArtistPageLayout = when {
        widget !in widgets -> copy(widgets = widgets + widget, hidden = hidden - widget)
        widget in hidden -> copy(hidden = hidden - widget)
        else -> copy(hidden = hidden + widget)
    }

    fun setVisible(widget: ArtistWidget, visible: Boolean): ArtistPageLayout = when {
        visible && widget !in widgets -> copy(widgets = widgets + widget, hidden = hidden - widget)
        visible -> copy(hidden = hidden - widget)
        widget in widgets -> copy(hidden = hidden + widget)
        else -> this
    }

    fun move(widget: ArtistWidget, step: Int): ArtistPageLayout {
        val current = widgets.toMutableList()
        val from = current.indexOf(widget)
        val to = from + step
        if (from < 0 || to !in current.indices || from == to) return this
        current.add(to, current.removeAt(from))
        return copy(widgets = current)
    }

    fun moveUp(widget: ArtistWidget): ArtistPageLayout = move(widget, -1)

    fun moveDown(widget: ArtistWidget): ArtistPageLayout = move(widget, 1)

    fun reset(): ArtistPageLayout = default()

    fun encode(): String = JSONObject()
        .put("widgets", JSONArray(widgets.distinct().map { it.key }))
        .put("hidden", JSONArray(hidden.map { it.key }))
        .toString()

    companion object {
        const val PREFS_NAME = "install"
        const val PREFS_KEY = "interface.artist.layout"

        val defaultWidgets: List<ArtistWidget> = listOf(
            ArtistWidget.InLibrary,
            ArtistWidget.TrackSpotlight,
            ArtistWidget.FullDiscography,
            ArtistWidget.Bio,
            ArtistWidget.SimilarArtists
        )

        fun default(): ArtistPageLayout = ArtistPageLayout(defaultWidgets, emptySet())

        fun decode(raw: String?): ArtistPageLayout {
            val row = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return default()
            val decoded = row.optJSONArray("widgets")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    ArtistWidget.fromKey(arr.opt(i) as? String)
                }.distinct()
            }
            val widgets = if (decoded.isNullOrEmpty()) defaultWidgets else decoded
            val hidden = row.optJSONArray("hidden")?.let { arr ->
                (0 until arr.length()).mapNotNullTo(mutableSetOf()) { i ->
                    ArtistWidget.fromKey(arr.opt(i) as? String)
                }
            }.orEmpty()
            return ArtistPageLayout(widgets, hidden.intersect(widgets.toSet()))
        }
    }
}
