package app.otohari.core

import org.json.JSONObject

/** DN totals cover the library. Favorites and play counts belong to the caller. */
data class LibraryStatistics(
    val artists: Long, val albums: Long, val tracks: Long, val bytes: Long,
    val favoriteArtists: Long, val favoriteAlbums: Long, val favoriteTracks: Long,
    val formats: Map<String, Long>, val plays: Long?, val lossless: Long?
)

private fun JSONObject.total(key: String): Long {
    val count = get(key)
    require(count is Int || count is Long)
    return (count as Number).toLong().also { require(it >= 0) }
}

suspend fun DroppedNeedle.Session.libraryStatistics(): LibraryStatistics {
    check(!offlineOnly)
    val row = read("library/stats")
    val formats = row.getJSONObject("format_breakdown")
    val counts = formats.keys().asSequence().associateWith { formats.total(it) }
    return LibraryStatistics(
        row.total("total_artists"), row.total("total_albums"), row.total("total_tracks"), row.total("total_size_bytes"),
        row.total("favorite_artists"), row.total("favorite_albums"), row.total("favorite_tracks"),
        counts, if (row.has("your_plays")) row.total("your_plays") else null,
        if (row.has("lossless_tracks")) row.total("lossless_tracks") else null
    )
}
