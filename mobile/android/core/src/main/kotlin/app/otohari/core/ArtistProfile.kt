package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

enum class ArtistSection(val label: String) {
    Songs("Songs"), Popularity("By popularity"), Albums("Albums"), Appearances("Appears on"), Favorites("Favorites"), Rated("Rated"), Related("Similar artists");

    val collections get() = this == Albums || this == Appearances || this == Related
    val personal get() = this == Favorites || this == Rated
    internal val filter get() = TrackFilter(favorites = this == Favorites, rating = if (this == Rated) 1 else 0)
}

data class ArtistProfile(val summary: String, val tags: List<String>, val biography: String, val radio: Pin?, val catalog: CatalogArtist?,
                         val portrait: PortraitLink? = null)

private fun JSONObject.field(name: String) = (opt(name) as? String)?.trim().orEmpty()

private suspend fun DroppedNeedle.Session.artistSummary(pin: Pin): JSONObject {
    require(pin.kind == Kind.Artist)
    return read("library/artists", pin.id).also { require(it.field("id") == pin.id) }
}

internal suspend fun DroppedNeedle.Session.optionalInfo(path: String) = try { read(path) }
    catch (e: CancellationException) { throw e }
    catch (e: SessionExpired) { throw e }
    catch (_: Exception) { JSONObject() }

suspend fun DroppedNeedle.Session.artistProfile(pin: Pin): ArtistProfile {
    val local = artistSummary(pin)
    val id = local.mbid("artist_mbid") ?: pin.seed?.artist?.takeIf { it.matches(mbid) }
    return artistDetails(local, id?.let { CatalogArtist(it, pin.title, pin.detail, pin) })
}

suspend fun DroppedNeedle.Session.catalogProfile(artist: CatalogArtist) = artistDetails(JSONObject(), artist)

private suspend fun DroppedNeedle.Session.artistDetails(local: JSONObject, catalog: CatalogArtist?): ArtistProfile {
    val id = catalog?.id
    val info = if (id == null) JSONObject() else optionalInfo("artists/$id")
    val extended = if (id == null) JSONObject() else optionalInfo("artists/$id/extended")
    val summary = buildList {
        add(info.field("disambiguation").ifEmpty { local.field("disambiguation").ifEmpty { catalog?.detail.orEmpty() } })
        add(info.field("type"))
        add(info.field("country"))
        for (name in listOf("album", "track")) {
            val count = local.optInt(name + "_count", -1)
            if (count >= 0) add("$count " + if (count == 1) name else name + "s")
        }
    }.filter(String::isNotEmpty).joinToString(" · ")
    val tags = info.optJSONArray("tags")
    return ArtistProfile(summary, (0 until (tags?.length() ?: 0)).mapNotNull {
        (tags?.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty)
    }.distinct(), extended.field("description"), catalog?.radio, catalog, PortraitLink.parse(extended.field("image")))
}

// Rank only owned occurrences, never the remote chart entries themselves. Fetch
// extra pages only on explicit request. A partial ranking would misorder later hits.
internal suspend fun DroppedNeedle.Session.popularArtistSongs(pin: Pin): TrackPage {
    val first = tracks(false, source = pin, limit = 100)
    if (first.tracks.isEmpty()) return first
    try {
        val id = pin.seed?.artist?.takeIf { it.matches(mbid) } ?: artistSummary(pin).mbid("artist_mbid") ?: return first
        val chart = read("artists/$id/top-songs", params = mapOf("source" to "listenbrainz", "count" to "50"))
        if (chart.field("source") != "listenbrainz") return first
        val rows = chart.optJSONArray("songs") ?: return first
        val scores = mutableMapOf<String, Long>()
        for (index in 0 until minOf(50, rows.length())) {
            val row = rows.optJSONObject(index) ?: continue
            val key = row.mbid("recording_mbid") ?: continue
            val count = (row.opt("listen_count") as? Number)?.toString()?.toLongOrNull() ?: continue
            if (count >= 0) scores[key] = maxOf(scores[key] ?: 0L, count)
        }
        if (scores.isEmpty()) return first
        val songs = first.tracks.toMutableList()
        val plays = first.serverPlays.toMutableMap()
        val seen = mutableSetOf<String>()
        var next = first.next
        while (next != null) {
            // Fall back to ordinary paging for giant libraries or broken cursors.
            if (seen.size >= 19 || !seen.add(next)) return first
            val page = tracks(false, cursor = next, source = pin, limit = 100)
            songs.addAll(page.tracks)
            plays.putAll(page.serverPlays)
            next = page.next
        }
        return TrackPage(songs.sortedByDescending { scores[it.seed?.recording] ?: -1L }, null, serverPlays = plays)
    } catch (e: CancellationException) { throw e }
    catch (e: SessionExpired) { throw e }
    catch (_: Exception) { currentCoroutineContext().ensureActive(); return first }
}

internal suspend fun DroppedNeedle.Session.artistCollections(pin: Pin, section: ArtistSection, cursor: String?): BrowsePage {
    require(pin.kind == Kind.Artist && section.collections)
    if (section == ArtistSection.Related) {
        val id = pin.seed?.artist ?: artistSummary(pin).mbid("artist_mbid") ?: return BrowsePage()
        val data = read("artists/$id/similar", params = mapOf("count" to "12"))
        val picks = data.getJSONArray("similar_artists").objects().mapNotNull { row ->
            val local = row.field("local_id")
            val name = row.field("name")
            if (local == pin.id || name.isEmpty() || runCatching { identifier(local) }.isFailure) return@mapNotNull null
            val seed = row.mbid("musicbrainz_id")?.let { RadioSeed(it, null, null, null) }
            Pick(Pin(Kind.Artist, local, name, seed = seed), "Similar artists in your library")
        }.distinctBy { it.pin.key }
        return BrowsePage(picks = picks)
    }
    val params = buildMap {
        put("limit", if (section == ArtistSection.Appearances) "6" else "40")
        if (cursor != null) put("after", cursor)
    }
    val path = "library/artists/" + identifier(pin.id) + "/" + section.name.lowercase()
    val albums = BrowseSource(Destination.Albums).collections(read(path, params = params), cursor)
    if (section == ArtistSection.Albums) return albums
    require(albums.picks.size <= 6)
    val songs = mutableListOf<Track>()
    for (album in albums.picks) {
        val visited = mutableSetOf<String>()
        var after: String? = null
        do {
            currentCoroutineContext().ensureActive()
            val rows = tracks(false, after, source = album.pin, contributor = pin.id)
            songs.addAll(rows.tracks.filter { it.albumId == album.pin.id })
            after = rows.next
            require(after == null || visited.size < 100 && visited.add(after))
        } while (after != null)
    }
    // The cursor belongs to the release list. Only the loaded guest tracks form a queue.
    return BrowsePage(TrackPage(songs.distinctBy { it.id }, null), albums.picks, albums.next)
}
