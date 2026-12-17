package app.otohari.core

import org.json.JSONObject

enum class TrackSort(val key: String, val label: String) {
    Default("", "Default"), Title("title", "Title"), Artist("artist", "Artist"), Album("album", "Album"),
    Added("date_added", "Date added"), Plays("server_plays", "Server plays")
}

internal const val LOSSLESS_FORMATS = "flac,alac,wav,ape,wv"

enum class Encoding(val label: String) { Any("Any"), Lossless("Lossless"), Lossy("Lossy") }

/** An immutable snapshot travels with the playback cursor, independent of the current browse screen. */
data class TrackFilter(val favorites: Boolean = false, val rating: Int = 0, val atMost: Boolean = false,
                       val encoding: Encoding = Encoding.Any, val sort: TrackSort = TrackSort.Default,
                       val descending: Boolean = false, val oldestFavorites: Boolean = false) {
    init { require(rating in 0..5) }
    val active get() = favorites || rating > 0 || encoding != Encoding.Any || sort != TrackSort.Default || oldestFavorites

    internal fun parameters(ordered: Boolean): Map<String, String> = buildMap {
        if (rating > 0) {
            put("rating", rating.toString())
            put("rating_mode", if (atMost) "at_most" else "at_least")
        }
        // DN 3.4 silently ignores the newer lossless flag.
        if (encoding != Encoding.Any) {
            put("formats", LOSSLESS_FORMATS)
            put("format_mode", if (encoding == Encoding.Lossless) "with" else "without")
        }
        // DN's favorites list uses the date favorited only when the sort key is omitted.
        if (ordered && sort == TrackSort.Default && oldestFavorites) put("order", "asc")
        if (ordered && sort != TrackSort.Default) {
            put("sort", sort.key)
            put("order", if (descending) "desc" else "asc")
        }
    }

    internal fun encode() = JSONObject().put("favorites", favorites).put("rating", rating)
        .put("atMost", atMost).put("encoding", encoding.name).put("sort", sort.key).put("descending", descending)
        .apply { if (oldestFavorites) put("oldestFavorites", true) }

    companion object {
        internal fun decode(row: JSONObject) = TrackFilter(row.getBoolean("favorites"), row.getInt("rating"),
            row.getBoolean("atMost"), Encoding.valueOf(row.getString("encoding")),
            TrackSort.entries.single { it.key == row.getString("sort") }, row.getBoolean("descending"), row.optBoolean("oldestFavorites"))
    }
}
