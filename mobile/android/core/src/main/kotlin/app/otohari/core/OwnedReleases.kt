package app.otohari.core

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

enum class LibraryRelease(val label: String) {
    All("All releases"), Albums("Albums"), EPs("EPs"), Singles("Singles"),
    Compilations("Compilations"), Other("Other"), Unknown("Unknown")
}

/** Keep one snapshot of the artist's metadata while walking the local album cursor. */
class OwnedReleases internal constructor(internal val artist: String, json: JSONObject) {
    val partial = json.opt("complete") != true || json.optJSONArray("items") == null
    private val types = buildMap {
        for (row in json.optJSONArray("items").objects()) {
            val id = row.mbid("id") ?: continue
            val secondary = row.optJSONArray("secondary_types")
            val tags = (0 until (secondary?.length() ?: 0)).mapNotNull {
                (secondary?.opt(it) as? String)?.trim()?.lowercase()?.takeIf(String::isNotBlank)
            }
            put(id, when {
                "compilation" in tags -> LibraryRelease.Compilations
                tags.isNotEmpty() -> LibraryRelease.Other
                else -> when ((row.opt("primary_type") as? String)?.trim()?.lowercase()) {
                    null, "" -> LibraryRelease.Unknown
                    "album" -> LibraryRelease.Albums
                    "ep" -> LibraryRelease.EPs
                    "single" -> LibraryRelease.Singles
                    else -> LibraryRelease.Other
                }
            })
        }
    }

    internal fun type(row: JSONObject): LibraryRelease {
        if (row.opt("is_compilation") == true) return LibraryRelease.Compilations
        return row.mbid("release_group_mbid")?.let { types[it] } ?: LibraryRelease.Unknown
    }
}

internal suspend fun DroppedNeedle.Session.filteredAlbums(pin: Pin, type: LibraryRelease, cursor: String?,
                                                        previous: OwnedReleases?): BrowsePage {
    val path = "library/artists/" + identifier(pin.id) + "/albums"
    val metadata = previous?.takeIf { cursor != null && it.artist == pin.id } ?: run {
        val id = pin.seed?.artist?.takeIf { it.matches(mbid) }
            ?: optionalInfo("library/artists/" + pin.id).takeIf { it.opt("id") == pin.id }?.mbid("artist_mbid")
        OwnedReleases(pin.id, if (id != null) optionalInfo("artists/$id/owned-releases") else JSONObject())
    }
    val seen = mutableSetOf<String>()
    var after = cursor
    if (cursor != null) seen.add(cursor)
    // Skip sparse pages without launching an unbounded scan on a TV.
    repeat(10) {
        currentCoroutineContext().ensureActive()
        val params = mutableMapOf("limit" to "40")
        after?.let { params["after"] = it }
        val data = read(path, params = params)
        val page = BrowseSource(Destination.Albums).collections(data, after)
        val rows = data.getJSONArray("items")
        require(rows.length() == page.picks.size)
        val matches = page.picks.filterIndexed { i, _ -> metadata.type(rows.getJSONObject(i)) == type }.distinctBy { it.pin.key }
        val next = page.next
        require(next == null || seen.add(next))
        if (matches.isNotEmpty() || next == null || it == 9)
            return BrowsePage(picks = matches, next = next, owned = metadata)
        after = next
    }
    error("Unreachable")
}
