package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject

class CatalogArtist internal constructor(val id: String, val name: String, val detail: String, val local: Pin?) {
    init { require(id.matches(mbid) && name.isNotBlank()) }
    val radio get() = Pin(Kind.Radio, "artist:$id", name, "Library radio")
}

private fun JSONObject.string(key: String) = (opt(key) as? String)?.trim().orEmpty()
private fun JSONObject.libraryID(key: String) = (opt(key) as? String)?.let { runCatching { identifier(it) }.getOrNull() }

internal fun JSONObject.catalogArtist(): CatalogArtist? {
    val id = mbid("musicbrainz_id") ?: return null
    val title = string("title")
    if (title.isBlank() || string("kind") != "artist") return null
    val detail = listOf(string("disambiguation"), string("type_info")).filter(String::isNotEmpty).joinToString(" · ")
    val local = if (opt("in_library") == true) libraryID("id")?.let {
        Pin(Kind.Artist, it, title, detail, seed = RadioSeed(id, null, null, null))
    } else null
    return CatalogArtist(id, title, detail, local)
}

enum class Discography(val title: String) {
    All("All releases"), Albums("Albums"), EPs("EPs"), Singles("Singles"), TopAlbums("Top albums"), TopSongs("Top songs")
}

class ArtistEntry internal constructor(val sample: CatalogItem, val group: String?, val owned: Boolean,
                                       val albumID: String? = null, val song: Track? = null)
class ArtistPage internal constructor(val entries: List<ArtistEntry>, val next: Int?, val notice: String)

private fun JSONObject.albumEntry(artist: CatalogArtist, chart: Boolean): ArtistEntry? {
    val title = string("title").ifEmpty { return null }
    val group = mbid(if (chart) "musicbrainz_id" else "id")
    val local = opt("in_library") == true
    val album = if (chart && local) libraryID("local_id") else null
    val context = listOf(string(if (chart) "release_type" else "type"),
        optInt("year").takeIf { it in 1..9999 }?.toString().orEmpty()).filter(String::isNotEmpty).joinToString(" · ")
    return ArtistEntry(CatalogItem(CatalogKind.Album, title, string("artist_name").ifEmpty { artist.name },
        context, opt("requested") == true, group, opt("in_library") == false && opt("requested") == false), group, local && (group != null || album != null), album)
}

suspend fun DroppedNeedle.Session.libraryAlbum(entry: ArtistEntry): Pin {
    require(entry.owned && entry.sample.kind == CatalogKind.Album)
    val album = entry.albumID ?: matchedAlbumID(requireNotNull(entry.group))
    return Pin(Kind.Album, album, entry.sample.title, entry.sample.artist, seed = entry.group?.let { RadioSeed(null, it, null, null) })
}

internal suspend fun DroppedNeedle.Session.matchedAlbumID(id: String): String {
    require(id.matches(mbid))
    val file = read("library/albums/match/$id", params = mapOf("limit" to "1", "offset" to "0"))
        .getJSONArray("items").getJSONObject(0)
    require(file.isNull("release_group_mbid") || file.mbid("release_group_mbid") == id)
    return requireNotNull(file.libraryID("album_id"))
}

suspend fun DroppedNeedle.Session.artistPage(artist: CatalogArtist, section: Discography, offset: Int = 0): ArtistPage {
    require(offset >= 0)
    if (section == Discography.TopAlbums || section == Discography.TopSongs) {
        require(offset == 0)
        return artistChart(artist, section == Discography.TopSongs)
    }
    val buckets = if (section == Discography.All) listOf("albums", "eps", "singles") else listOf(section.name.lowercase())
    var start = offset
    // DN pages all three types together. Limit the work when an artist has very few EPs or singles.
    repeat(5) { page ->
        currentCoroutineContext().ensureActive()
        val data = read("artists/${artist.id}/releases", params = mapOf("offset" to start.toString(),
            "limit" to if (section == Discography.All) "24" else "100"))
        require(data.optInt("offset", start) == start)
        val entries = buckets.flatMap { data.getJSONArray(it).objects() }.mapNotNull { it.albumEntry(artist, false) }
        val next = if (data.opt("has_more") == true) data.optInt("next_offset", -1).also { require(it > start) } else null
        val warming = data.opt("warming") == true
        if (entries.isNotEmpty() || next == null || page == 4 || warming)
            return ArtistPage(entries, next, if (warming) "DN is building this catalog. Refresh in a moment." else "")
        start = next
    }
    error("Unreachable page")
}

private data class Position(val group: String, val disc: Int, val track: Int) {
    fun json() = JSONObject().put("release_group_mbid", group).put("disc_number", disc).put("track_number", track)
}

private fun JSONObject.position(): Position? {
    val group = mbid("release_group_mbid") ?: return null
    val disc = if (isNull("disc_number")) 1 else opt("disc_number") as? Int ?: return null
    val track = opt("track_number") as? Int ?: return null
    return if (disc > 0 && track > 0) Position(group, disc, track) else null
}

/** Keep the provider’s order. Unlinked titles are still available in the full chart. */
suspend fun DroppedNeedle.Session.artistHighlights(artist: CatalogArtist): List<ArtistEntry> =
    artistChart(artist, songs = false, count = 3).entries
        .filter { it.group != null || it.albumID != null }
        .distinctBy { it.group?.let { id -> "group:$id" } ?: "album:" + it.albumID }

private suspend fun DroppedNeedle.Session.artistChart(artist: CatalogArtist, songs: Boolean, count: Int = 20): ArtistPage {
    val key = if (songs) "songs" else "albums"
    val data = read("artists/${artist.id}/top-$key", params = mapOf("count" to count.toString()))
    var notice = when {
        (data.optJSONArray("needs_account")?.length() ?: 0) > 0 -> "Link a listening account in DN to see this chart."
        data.opt("configured") == false -> "No listening service configured on this server."
        (data.optJSONArray("unavailable_sources")?.length() ?: 0) > 0 -> "Some listening sources are unavailable."
        else -> ""
    }
    val rows = data.getJSONArray(key).objects().take(count)
    if (!songs) return ArtistPage(rows.mapNotNull { it.albumEntry(artist, true) }, null, notice)
    val positions = rows.mapNotNull { it.position() }.distinct()
    val files = if (positions.isEmpty()) emptyList() else try {
        val reply = mutate("POST", listOf("library", "resolve-tracks"),
            JSONObject().put("items", JSONArray(positions.map { it.json() })))
        require(reply.status == 200)
        reply.json().getJSONArray("items").objects().filter { it.string("source") == "local" }
    } catch (e: SessionExpired) { throw e }
      catch (e: CancellationException) { throw e }
      catch (_: Exception) { notice = "Couldn’t check your library. Previews are still available."; emptyList() }
    val entries = rows.mapNotNull { row ->
        val title = row.string("title").ifEmpty { return@mapNotNull null }
        val name = row.string("artist_name").ifEmpty { artist.name }
        val album = row.string("release_name")
        val file = row.position()?.let { pos -> files.firstOrNull { it.position() == pos } }
        val track = file?.libraryID("track_source_id")?.let { id ->
            Track(id, title, name, album, "", file.optDouble("duration").takeIf { it > 0 && it <= 604800 }, seed = row.seed())
        }
        ArtistEntry(CatalogItem(CatalogKind.Track, title, name, album, false), row.mbid("release_group_mbid"),
            track != null, song = track)
    }
    return ArtistPage(entries, null, notice)
}

data class FollowState internal constructor(val artist: String, val followed: Boolean, val autoDownload: Boolean)

private fun JSONObject.followState(artist: CatalogArtist): FollowState {
    require(mbid("artist_mbid") == artist.id)
    return FollowState(artist.id, get("followed") as Boolean, get("auto_download") as Boolean)
}

suspend fun DroppedNeedle.Session.followStatus(artist: CatalogArtist) =
    read("artists/${artist.id}/follow-status").followState(artist)

suspend fun DroppedNeedle.Session.toggleFollow(artist: CatalogArtist, previous: FollowState): FollowState {
    require(previous == followStatus(artist))
    val reply = mutate("PUT", listOf("artists", artist.id, "follow"), JSONObject().put("followed", !previous.followed))
    require(reply.status == 200)
    return reply.json().followState(artist).also { require(it.followed != previous.followed) }
}
