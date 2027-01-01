package app.otohari.core

import org.json.JSONObject

/** AlbumView has a version, TrackView often does not. Share only within a signed-in library. */
internal class AlbumCoverVersions {
    private val versions = LinkedHashMap<String, Long>(256, 0.75f, true)

    @Synchronized operator fun get(id: String): Long? = versions[id]

    fun observe(path: String, response: JSONObject) {
        if (path != "library/albums" && !path.startsWith("library/albums/") &&
            !(path.startsWith("library/artists/") && (path.endsWith("/albums") || path.endsWith("/appearances")))) return
        record(response)
        val items = response.optJSONArray("items") ?: return
        for (i in 0 until minOf(items.length(), 4096)) items.optJSONObject(i)?.let(::record)
    }

    private fun record(row: JSONObject) {
        if (!row.has("cover_version")) return
        val id = row.optionalID("id")?.takeIf { it.length <= 256 } ?: return
        val number = row.opt("cover_version")
        synchronized(this) {
            when (number) {
                JSONObject.NULL -> versions.remove(id)
                is Long, is Int -> versions[id] = (number as Number).toLong()
            }
            if (versions.size > 4096) versions.remove(versions.keys.first())
        }
    }
}
