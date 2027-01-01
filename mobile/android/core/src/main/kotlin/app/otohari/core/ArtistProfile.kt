package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest

enum class ArtistSection(val label: String) {
    Songs("Songs"), Popularity("By popularity"), Albums("Albums"), Appearances("Appears on"), Favorites("Favorites"), Rated("Rated"), Related("Similar artists");

    val collections get() = this == Albums || this == Appearances || this == Related
    val personal get() = this == Favorites || this == Rated
    internal val filter get() = TrackFilter(favorites = this == Favorites, rating = if (this == Rated) 1 else 0)
}

data class ArtistProfile(val summary: String, val tags: List<String>, val biography: String, val radio: Pin?, val catalog: CatalogArtist?,
                         val portrait: PortraitLink? = null, val albumCount: Int? = null, val trackCount: Int? = null)

enum class DiscographyGroup(val label: InterfaceLabel, internal val bucket: String) {
    Albums(InterfaceLabel.NavAlbums, "albums"),
    EPs(InterfaceLabel.ArtistEPs, "eps"),
    Singles(InterfaceLabel.ArtistSingles, "singles")
}

data class DiscographyRelease(
    val id: String?,
    val title: String,
    val artistName: String,
    val type: String,
    val year: Int?,
    val inLibrary: Boolean,
    val localAlbumId: String?,
    val requested: Boolean,
    val group: DiscographyGroup
) {
    val requestable: Boolean get() = !inLibrary && !requested && id != null
    val catalogItem: CatalogItem
        get() = CatalogItem(
            CatalogKind.Album, title, artistName,
            listOf(type, year?.toString().orEmpty()).filter(String::isNotEmpty).joinToString(" · "),
            requested, id, requestable
        )

    fun toArtistEntry(): ArtistEntry = ArtistEntry(
        catalogItem, id, inLibrary && (id != null || localAlbumId != null), localAlbumId
    )

    internal fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("artist_name", artistName)
        .put("type", type)
        .put("year", year)
        .put("in_library", inLibrary)
        .put("local_album_id", localAlbumId)
        .put("requested", requested)
}

data class ArtistDiscography(
    val albums: List<DiscographyRelease>,
    val eps: List<DiscographyRelease>,
    val singles: List<DiscographyRelease>,
    val warming: Boolean = false,
    val hasMore: Boolean = false,
    val nextOffset: Int? = null
) {
    fun entriesFor(group: DiscographyGroup): List<DiscographyRelease> = when (group) {
        DiscographyGroup.Albums -> albums
        DiscographyGroup.EPs -> eps
        DiscographyGroup.Singles -> singles
    }

    val isEmpty: Boolean get() = albums.isEmpty() && eps.isEmpty() && singles.isEmpty()

    fun append(more: ArtistDiscography): ArtistDiscography {
        fun merge(existing: List<DiscographyRelease>, incoming: List<DiscographyRelease>): List<DiscographyRelease> {
            val seenIds = existing.mapNotNullTo(mutableSetOf()) { it.id }
            val extra = incoming.filter { it.id == null || seenIds.add(it.id) }
            return existing + extra
        }
        return ArtistDiscography(
            albums = merge(albums, more.albums),
            eps = merge(eps, more.eps),
            singles = merge(singles, more.singles),
            warming = more.warming,
            hasMore = more.hasMore,
            nextOffset = more.nextOffset
        )
    }

    fun markRequested(releaseId: String): ArtistDiscography {
        fun update(list: List<DiscographyRelease>) = list.map {
            if (it.id == releaseId && !it.inLibrary) it.copy(requested = true) else it
        }
        return copy(albums = update(albums), eps = update(eps), singles = update(singles))
    }

    fun toJson(): JSONObject = JSONObject()
        .put("albums", JSONArray(albums.map { it.toJson() }))
        .put("eps", JSONArray(eps.map { it.toJson() }))
        .put("singles", JSONArray(singles.map { it.toJson() }))
        .put("warming", warming)
        .put("has_more", hasMore)
        .apply { if (nextOffset != null) put("next_offset", nextOffset) }
}

data class CachedArtistDiscography(val discography: ArtistDiscography, val savedAtMs: Long)

fun artistLibraryStats(albumCount: Int?, trackCount: Int?, fallbackTracks: Int? = null): String {
    val albums = albumCount?.takeIf { it >= 0 }
    val tracks = (trackCount ?: fallbackTracks)?.takeIf { it >= 0 }
    val parts = buildList {
        if (albums != null) add("$albums " + if (albums == 1) "album" else "albums")
        if (tracks != null) add("$tracks " + if (tracks == 1) "track" else "tracks")
    }
    if (parts.isEmpty()) return ""
    return parts.joinToString(" · ") + " in your library"
}

private fun JSONObject.field(name: String) = (opt(name) as? String)?.trim().orEmpty()
private fun JSONObject.safeLibraryId(key: String) = (opt(key) as? String)?.let { runCatching { identifier(it) }.getOrNull() }

private fun JSONObject.discographyRelease(artistName: String, group: DiscographyGroup): DiscographyRelease? {
    val title = field("title").ifEmpty { return null }
    val id = mbid("id")
    val inLibrary = opt("in_library") == true
    val localAlbumId = safeLibraryId("local_album_id") ?: if (inLibrary) safeLibraryId("local_id") else null
    val year = optInt("year").takeIf { it in 1..9999 }
    val requested = opt("requested") == true
    return DiscographyRelease(
        id = id,
        title = title,
        artistName = field("artist_name").ifEmpty { artistName },
        type = field("type"),
        year = year,
        inLibrary = inLibrary && (id != null || localAlbumId != null),
        localAlbumId = localAlbumId,
        requested = requested,
        group = group
    )
}

fun parseArtistDiscography(data: JSONObject, artistName: String, expectedOffset: Int? = null): ArtistDiscography {
    if (expectedOffset != null) require(data.optInt("offset", expectedOffset) == expectedOffset)
    fun bucket(group: DiscographyGroup): List<DiscographyRelease> =
        data.optJSONArray(group.bucket)?.objects()?.mapNotNull { it.discographyRelease(artistName, group) }.orEmpty()
    val hasMore = data.opt("has_more") == true
    val nextOffset = if (hasMore) data.optInt("next_offset", -1).takeIf { it >= 0 } else null
    return ArtistDiscography(
        albums = bucket(DiscographyGroup.Albums),
        eps = bucket(DiscographyGroup.EPs),
        singles = bucket(DiscographyGroup.Singles),
        warming = data.opt("warming") == true,
        hasMore = hasMore && nextOffset != null,
        nextOffset = nextOffset
    )
}

/** Per-account, per-artist disk cache for full discography JSON responses. */
class ArtistDiscographyCache(private val directory: File) {
    private val lock = Any()

    private fun fileFor(accountKey: String, artistId: String): File? {
        val cleanId = artistId.trim().lowercase()
        if (accountKey.isBlank() || !cleanId.matches(mbid)) return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$accountKey\u0000$cleanId".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return File(directory, "$digest.json")
    }

    fun read(accountKey: String, artistId: String, artistName: String): CachedArtistDiscography? = synchronized(lock) {
        val target = fileFor(accountKey, artistId) ?: return null
        return try {
            if (!target.isFile) return null
            val envelope = JSONObject(target.readText())
            val savedAt = envelope.optLong("saved_at", 0L)
            val payload = envelope.optJSONObject("payload") ?: return null
            CachedArtistDiscography(parseArtistDiscography(payload, artistName), savedAt)
        } catch (_: Exception) {
            null
        }
    }

    // Cache persistence is independent of the result of a server request. A failed
    // write must not trigger resubmission or truncate a good copy on disk.
    fun write(accountKey: String, artistId: String, discography: ArtistDiscography,
              savedAtMs: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val target = fileFor(accountKey, artistId) ?: return false
        try {
            if (!directory.isDirectory && !directory.mkdirs()) return false
            val envelope = JSONObject()
                .put("saved_at", savedAtMs)
                .put("payload", discography.toJson())
                .toString()
            val temp = File.createTempFile("discog-", ".tmp", directory)
            try {
                temp.writeText(envelope)
                temp.renameTo(target)
            } finally {
                temp.delete()
            }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun markRequested(accountKey: String, artistId: String, artistName: String, releaseId: String) {
        synchronized(lock) {
            val existing = read(accountKey, artistId, artistName) ?: return
            write(accountKey, artistId, existing.discography.markRequested(releaseId), existing.savedAtMs)
        }
    }
}

suspend fun DroppedNeedle.Session.artistDiscography(
    artistId: String,
    artistName: String,
    offset: Int = 0,
    limit: Int = 100
): ArtistDiscography {
    val cleanId = artistId.trim().lowercase()
    require(cleanId.matches(mbid) && offset >= 0 && limit in 1..100)
    val data = read("artists/$cleanId/releases", params = mapOf("offset" to offset.toString(), "limit" to limit.toString()))
    val parsed = parseArtistDiscography(data, artistName, offset)
    if (parsed.hasMore) require((parsed.nextOffset ?: -1) > offset)
    return parsed
}

suspend fun DroppedNeedle.Session.resolveDiscographyAlbum(release: DiscographyRelease): Pin {
    require(release.inLibrary)
    val album = release.localAlbumId ?: matchedAlbumID(requireNotNull(release.id))
    return Pin(
        Kind.Album, album, release.title, release.artistName,
        year = release.year, seed = release.id?.let { RadioSeed(null, it, null, null) }
    )
}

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
    val albumCount = local.optInt("album_count", -1).takeIf { it >= 0 }
    val trackCount = local.optInt("track_count", -1).takeIf { it >= 0 }
    val summary = buildList {
        add(info.field("disambiguation").ifEmpty { local.field("disambiguation").ifEmpty { catalog?.detail.orEmpty() } })
        add(info.field("type"))
        add(info.field("country"))
        if (albumCount != null) add("$albumCount " + if (albumCount == 1) "album" else "albums")
        if (trackCount != null) add("$trackCount " + if (trackCount == 1) "track" else "tracks")
    }.filter(String::isNotEmpty).joinToString(" · ")
    val tags = info.optJSONArray("tags")
    return ArtistProfile(
        summary,
        (0 until (tags?.length() ?: 0)).mapNotNull {
            (tags?.opt(it) as? String)?.trim()?.takeIf(String::isNotEmpty)
        }.distinct(),
        extended.field("description"),
        catalog?.radio,
        catalog,
        PortraitLink.parse(extended.field("image")),
        albumCount = albumCount,
        trackCount = trackCount
    )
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
        // Keep recording-wide listens distinct from plays on this server.
        val counts = songs.mapNotNull { song ->
            scores[song.seed?.recording]?.let { song.id to it }
        }.toMap()
        return TrackPage(songs.sortedByDescending { counts[it.id] ?: -1L }, null,
            serverPlays = plays, listenBrainzCounts = counts)
    } catch (e: CancellationException) { throw e }
    catch (e: SessionExpired) { throw e }
    catch (_: Exception) { currentCoroutineContext().ensureActive(); return first }
}

internal suspend fun DroppedNeedle.Session.artistCollections(pin: Pin, section: ArtistSection, cursor: String?): BrowsePage {
    require(pin.kind == Kind.Artist && section.collections)
    if (section == ArtistSection.Related) {
        val id = pin.seed?.artist ?: artistSummary(pin).mbid("artist_mbid") ?: return BrowsePage()
        val data = read("artists/$id/similar", params = mapOf("count" to "12"))
        val picks = data.optJSONArray("similar_artists")?.objects().orEmpty().mapNotNull { row ->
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
