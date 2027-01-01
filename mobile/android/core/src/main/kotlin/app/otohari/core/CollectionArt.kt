package app.otohari.core

import org.json.JSONObject

// Persist only canonical library keys. DN can send absolute and proxy URLs in
// cover_urls. Never follow these or reuse their query strings with credentials.
private val safeArtID = Regex("[A-Za-z0-9_-]{1,160}")
private val localArt = Regex("/api/v3/library/albums/([A-Za-z0-9_-]{1,160})/artwork")
private val albumArt = Regex("/api/v3/covers/album/([A-Za-z0-9_-]{1,160})")
private val releaseArt = Regex("/api/v3/covers/release/([A-Za-z0-9_-]{1,160})")
private val groupArt = Regex("/api/v3/covers/release-group/([A-Za-z0-9_-]{1,160})")

data class CollectionArt(val parts: List<String> = emptyList()) {
    companion object {
        fun from(songs: List<Track>) = CollectionArt(songs.asSequence().mapNotNull { song ->
            song.playlistArt ?: song.albumId.takeIf(safeArtID::matches)?.let { "album:$it" }
        }.distinct().take(4).toList())

        // A playlist entry can point to an edition or release group rather than a
        // local album. Keep only a typed key, never a supplied URL or its query.
        internal fun songKey(url: String): String? {
            val path = url.substringBefore('?')
            (albumArt.matchEntire(path) ?: localArt.matchEntire(path))?.let { return "album:" + it.groupValues[1] }
            groupArt.matchEntire(path)?.let { return "group:" + it.groupValues[1] }
            releaseArt.matchEntire(path)?.let { return "release:" + it.groupValues[1] }
            return null
        }

        internal fun songPath(key: String?): String? {
            if (key == null) return null
            return when (key.substringBefore(':')) {
                "album", "group", "release" -> path(key)
                else -> null
            }
        }

        internal fun playlist(row: JSONObject, id: String): CollectionArt {
            if (!row.isNull("custom_cover_url") && row.optString("custom_cover_url").isNotBlank() && safeArtID.matches(id))
                return CollectionArt(listOf("playlist:$id"))
            val urls = row.optJSONArray("cover_urls") ?: return CollectionArt()
            val keys = linkedSetOf<String>()
            for (index in 0 until urls.length()) {
                songKey(urls.optString(index))?.let { keys.add(it) }
                if (keys.size == 4) break
            }
            return CollectionArt(keys.toList())
        }

        internal fun path(key: String): String? {
            val id = key.substringAfter(':', "")
            if (!safeArtID.matches(id)) return null
            return when (key.substringBefore(':')) {
                "artist" -> if (id.matches(mbid)) "covers/artist/$id" else null
                "album" -> "covers/album/$id"
                "group" -> "covers/release-group/$id"
                "release" -> "covers/release/$id"
                "playlist" -> "playlists/$id/cover"
                else -> null
            }
        }
    }
}

val Pin.isCollection get() = when (kind) {
    Kind.Playlist, Kind.Smart, Kind.LocalSmart, Kind.Mix, Kind.CustomMix, Kind.Radio -> true
    else -> false
}

internal fun playlistPicks(json: JSONObject, ownedOnly: Boolean = false) = json.optJSONArray("playlists").objects().mapNotNull { row ->
    if (ownedOnly && (row.opt("is_owner") != true || row.opt("id") !is String)) return@mapNotNull null
    if (row.optBoolean("is_redacted") || row.optString("name").isBlank() || row.isNull("name") || row.isNull("id")) return@mapNotNull null
    val id = runCatching { identifier(row.getString("id")) }.getOrNull() ?: return@mapNotNull null
    val pin = Pin(Kind.Playlist, id, row.getString("name"), if (row.isNull("owner_name")) "" else row.optString("owner_name"))
    val generated = row.optJSONObject("rotation") != null || row.optString("kind") in listOf("rotation", "weekly_mix", "discover") ||
        row.optString("source_ref").substringBefore(':') in listOf("personal-mix", "discover-list", "otohari-year") && ':' in row.optString("source_ref")
    Pick(pin, if (generated) "Generated playlists" else "Playlists", art = CollectionArt.playlist(row, id),
        playlistTrackCount = (row.opt("track_count") as? Int)?.takeIf { it >= 0 })
}

/** Read only the missing summary lists, independently of the visible Home rows.
 * A heading-only shortcut has no data. Device rules never require a DN request. */
@ConsistentCopyVisibility
data class PinnedCovers private constructor(val shelves: List<HomeShelf>, val keys: Set<String>) {
    companion object {
        fun needed(layout: HomeLayout, headings: Set<HomeShelf>): PinnedCovers? {
            val keys = linkedSetOf<String>()
            val needed = linkedSetOf<HomeShelf>()
            for (pin in layout.pins) {
                val shelf = when (pin.kind) {
                    Kind.Playlist -> HomeShelf.Playlists
                    Kind.Smart -> HomeShelf.Smart
                    else -> continue
                }
                if (shelf in layout.shelves && shelf !in headings) continue
                keys.add(pin.key)
                needed.add(shelf)
            }
            return if (keys.isEmpty()) null else PinnedCovers(needed.toList(), keys)
        }
    }

    suspend fun load(session: DroppedNeedle.Session): List<Pick> =
        if (session.offlineOnly) emptyList() else session.homeBoard(shelves).picks.filter { it.pin.key in keys }
}

/** Reuse the last observed covers on pins. Never resolve whole playlists to draw Home. */
class CollectionGallery private constructor(private val rows: List<Pair<String, CollectionArt>>) {
    constructor() : this(emptyList())
    fun art(key: String) = rows.firstOrNull { it.first == key }?.second ?: CollectionArt()

    fun updating(picks: List<Pick>, detail: Pin? = null, songs: List<Track> = emptyList(),
                 mix: DailyMix? = null, pinned: Set<String> = emptySet()): CollectionGallery {
        // Beyond the gallery limit only pins can displace another cover.
        val updates = mutableListOf<Pair<String, CollectionArt>>()
        for ((pin, _, _, cover) in picks) {
            if (!pin.isCollection || updates.size >= 64 && pin.key !in pinned) continue
            // A fresh summary can remove a shared cover without replacement.
            if (cover.parts.isNotEmpty() ||
                pin.kind == Kind.Playlist && art(pin.key).parts.firstOrNull()?.startsWith("playlist:") == true) {
                updates.add(pin.key to cover)
                if (updates.size == 64 && pinned.isEmpty()) break
            }
        }
        if (detail?.isCollection == true && art(detail.key).parts.none { it.startsWith("playlist:") }) {
            updates.add(0, detail.key to (mix?.art ?: CollectionArt.from(songs)))
        }
        if (updates.isEmpty()) return this
        val candidates = (updates + rows).distinctBy { it.first }.filter { it.second.parts.isNotEmpty() }
        val (pins, others) = candidates.partition { it.first in pinned }
        val next = (pins + others).take(64)
        return if (next == rows) this else CollectionGallery(next)
    }

    fun encode() = org.json.JSONArray().apply {
        for ((key, art) in rows) put(org.json.JSONArray().put(key).put(org.json.JSONArray(art.parts)))
    }.toString()

    companion object {
        fun decode(value: String): CollectionGallery = runCatching {
            val rows = org.json.JSONArray(value)
            CollectionGallery(List(minOf(64, rows.length())) {
                val row = rows.getJSONArray(it)
                val parts = row.getJSONArray(1)
                row.getString(0) to CollectionArt(List(minOf(4, parts.length())) { index -> parts.getString(index) }
                    .filter { key -> CollectionArt.path(key) != null })
            })
        }.getOrElse { CollectionGallery() }
    }
}
