package app.otohari.core

import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/** Remote metadata is deliberately separate from a playable library Track or Pin. */
enum class CatalogKind(val key: String) { Album("album"), Track("track") }

class CatalogItem internal constructor(
    val kind: CatalogKind, val title: String, val artist: String, val context: String,
    val requested: Boolean, val group: String? = null, val requestable: Boolean = false, internal val heldID: Long? = null,
    val recording: CatalogRecording? = null, internal val highlights: Boolean = false,
    internal val librarySource: LibraryPreviewSource? = null,
    internal val releaseDate: String? = null
) {
    val previewLabel get() = if (librarySource == null) InterfaceLabel.PreviewMusic else InterfaceLabel.LibraryPreview
}

fun WeeklyAlbum.detailsItem() = group?.let {
    CatalogItem(CatalogKind.Album, title, artist, "", state == "asked", group = it)
}

fun WeeklyAlbum.sampleItem() = if (!playable && artist.isNotBlank())
    CatalogItem(CatalogKind.Album, title, artist, "", false, highlights = true) else null

// Expanded weekly picks can audition owned tracks. Compact shelves keep their album shortcut.
fun WeeklyAlbum.expandedSample() = if (playable) librarySample(title, artist, local?.id, group) else sampleItem()

val ExploreItem.libraryPreview: CatalogItem? get() {
    val entry = album?.takeIf { it.owned && recommendation != null } ?: return null
    return librarySample(title, entry.sample.artist, entry.albumID, entry.group)
}

internal sealed interface LibraryPreviewSource {
    class Local(val id: String) : LibraryPreviewSource
    class Group(val mbid: String) : LibraryPreviewSource
}

private fun librarySample(title: String, artist: String, id: String?, group: String?): CatalogItem? {
    val source = when {
        id != null -> LibraryPreviewSource.Local(id)
        group != null -> LibraryPreviewSource.Group(group)
        else -> return null
    }
    return CatalogItem(CatalogKind.Album, title, artist, "", false, librarySource = source)
}

enum class CatalogBucket { Artists, Albums, Tracks }

data class CatalogPage(val bucket: CatalogBucket, val offset: Int = 0) {
    init { require(offset >= 0 && offset % SIZE == 0) }
    val number get() = offset / SIZE + 1
    val previous get() = if (offset == 0) null else copy(offset = offset - SIZE)
    internal fun next(count: Int) = if (count >= SIZE && offset <= Int.MAX_VALUE - SIZE) copy(offset = offset + SIZE) else null

    internal companion object { const val SIZE = 24 }
}

data class CatalogMatches(val items: List<CatalogItem>, val incomplete: Boolean, val artists: List<CatalogArtist> = emptyList(),
                          val local: List<Track> = emptyList(), val notice: String? = null,
                          val collections: List<Pin> = emptyList(), val page: CatalogPage? = null, val next: CatalogPage? = null,
                          val categories: List<CatalogBucket> = emptyList())

private fun JSONObject.label(key: String) = (opt(key) as? String)?.trim().orEmpty()

/** Called only on explicit opt-in. DN may send this query to MusicBrainz. */
suspend fun DroppedNeedle.Session.catalogSearch(query: String, page: CatalogPage? = null): CatalogMatches {
    if (query.isBlank()) return CatalogMatches(emptyList(), false)
    val link = SongLink.extract(query)
    if (link == null && SongLink.present(query)) return CatalogMatches(emptyList(), false, notice = "Unsupported song link.")
    // A bucket mixes local and remote rows. Keep the server offset independent
    // of how many previews survive filtering and never send a shared link here.
    var next: CatalogPage? = null
    val result = if (page != null) {
        require(link == null)
        val bucket = page.bucket.name.lowercase()
        val data = read("search/$bucket", params = mapOf("q" to query.trim(), "limit" to CatalogPage.SIZE.toString(),
            "offset" to page.offset.toString()))
        require(data.opt("bucket") == bucket && data.opt("offset") == page.offset && data.opt("limit") == CatalogPage.SIZE)
        val rows = data.getJSONArray("results")
        next = page.next(rows.length())
        JSONObject().put("artists", JSONArray()).put("albums", JSONArray()).put("tracks", JSONArray())
            .put(bucket, rows).put(bucket.dropLast(1) + "_status", data.label("status"))
    } else read("search", params = if (link != null) mapOf("q" to link, "scope" to "all",
        "buckets" to "tracks", "limit_tracks" to "24") else mapOf("q" to query.trim(), "scope" to "all",
        "buckets" to "artists,albums,tracks", "limit_artists" to "24", "limit_albums" to "40", "limit_tracks" to "24"))
    if (link != null) {
        SongLink.notice(result.label("link"))?.let { return CatalogMatches(emptyList(), false, notice = it) }
        result.put("artists", JSONArray()).put("albums", JSONArray())
    }
    val hits = CatalogKind.entries.flatMap { kind ->
        result.getJSONArray(kind.key + "s").objects().mapNotNull { row ->
            val title = row.label("title")
            val artist = row.label("artist")
            if (row.opt("in_library") != false || row.label("kind") != kind.key ||
                artist.isBlank() || title.isBlank()) return@mapNotNull null
            val context = when (kind) {
                CatalogKind.Album -> listOf(row.label("type_info"), row.optInt("year").takeIf { it in 1..9999 }?.toString().orEmpty())
                    .filter { it.isNotBlank() }.joinToString(" · ")
                CatalogKind.Track -> row.optJSONObject("remote_track")?.label("album_title").orEmpty()
            }
            CatalogItem(kind, title, artist, context, row.opt("requested") == true,
                if (kind == CatalogKind.Album) row.mbid("musicbrainz_id") else null, row.opt("requested") == false,
                recording = row.recording(sessionScope, title, artist), releaseDate = row.catalogDate())
        }.take(if (kind == CatalogKind.Album) 40 else 24)
    }
    val artists = result.optJSONArray("artists").objects().mapNotNull { it.catalogArtist() }.distinctBy { it.id }.take(if (page == null) 24 else CatalogPage.SIZE * 2)
    val partial = listOf("artist", "album", "track").any { result.label(it + "_status") !in listOf("", "ok") }
    val local = if (page != null || link != null) libraryMatches(result, libraryAccess) else null
    val profiles = artists.mapNotNull { it.local?.key }.toSet()
    val collections = local?.picks.orEmpty().map { it.pin }.filterNot { it.key in profiles }
    // A category can have only library hits and no top previews.
    val categories = if (page == null && link == null) CatalogBucket.entries.filter {
        (result.optJSONArray(it.name.lowercase())?.length() ?: 0) > 0
    } else emptyList()
    return CatalogMatches(hits, partial, artists, local?.page?.tracks.orEmpty(), collections = collections,
        page = page, next = next, categories = categories)
}

private const val MAX_CLIP = 2_097_152
private fun deliveryURL(value: String): HttpUrl? {
    if (!value.startsWith("https://", ignoreCase = true) || value.length > 8192 ||
        value.any { it == '\\' || it.isISOControl() } || '@' in value.drop(8).substringBefore('/').substringBefore('?')) return null
    return value.toHttpUrlOrNull()?.takeIf {
        it.isHttps && it.username.isEmpty() && it.password.isEmpty() && it.fragment == null && it.port == 443 &&
            (it.host.endsWith(".dzcdn.net") || it.host.endsWith(".mzstatic.com") || it.host == "audio-ssl.itunes.apple.com")
    }
}

private const val ALBUM_SAMPLE_LIMIT = 8

internal class LibrarySample(val track: Track, val owner: Any) : LibraryPreviewSource

// Keep the exact library recording, even if a similarly named song exists in the catalog.
fun DroppedNeedle.Session.suggestionPreview(song: Track) = libraryTrackSample(song, sessionScope)

internal fun libraryTrackSample(song: Track, owner: Any) =
    CatalogItem(CatalogKind.Track, song.title, song.artist, song.album, false,
        librarySource = LibrarySample(song, owner))

class PreviewClip internal constructor(
    val title: String, val artist: String, internal val address: String, internal val heldID: Long? = null,
    val position: Int? = null, val role: InterfaceLabel? = null, internal val library: LibrarySample? = null
) {
    fun rowTitle(index: Int) = (position ?: (index + 1)).toString() + " · " + title
}

private fun JSONObject.previewRole() = when (opt("role")) {
    "opener" -> InterfaceLabel.PreviewOpener
    "best_known" -> InterfaceLabel.PreviewBestKnown
    "deep_cut" -> InterfaceLabel.PreviewDeepCut
    else -> null
}

suspend fun DroppedNeedle.Session.previews(item: CatalogItem): List<PreviewClip> {
    item.heldID?.let { return listOf(PreviewClip(item.title, item.artist, "", it)) }
    item.librarySource?.let { source ->
        // Older picks can report an arrival before they receive a local album ID.
        val id = when (source) {
            is LibrarySample -> {
                require(source.owner === sessionScope && !offlineOnly)
                return listOf(PreviewClip(source.track.title, source.track.artist, "", library = source))
            }
            is LibraryPreviewSource.Local -> source.id
            is LibraryPreviewSource.Group -> matchedAlbumID(source.mbid)
        }
        val pin = Pin(Kind.Album, id, item.title, item.artist)
        val songs = tracks(false, source = pin, limit = ALBUM_SAMPLE_LIMIT).tracks
        require(songs.all { it.albumId == pin.id })
        return songs.map { song ->
            PreviewClip(song.title, song.artist.ifBlank { item.artist }, "", position = song.trackNumber,
                library = LibrarySample(song, sessionScope))
        }
    }
    require(item.title.isNotBlank() && item.artist.isNotBlank())
    val key = item.kind.key
    val params = mutableMapOf("artist" to item.artist, key to item.title)
    val album = item.kind == CatalogKind.Album
    if (album) params["count"] = ALBUM_SAMPLE_LIMIT.toString()
    val path = "discover/$key-preview"
    // DN 3.5 chooses highlights for weekly picks. Older servers may ignore or reject mode.
    val reply = if (album && item.highlights) {
        val result = mutate("GET", path.split('/'), query = params + ("mode" to "audition"))
        when (result.status) {
            200 -> result.json()
            400, 422 -> read(path, params = params)
            else -> throw java.io.IOException()
        }
    } else read(path, params = params)
    val rows = if (item.kind == CatalogKind.Album) reply.optJSONArray("tracks").objects() else listOf(reply)
    return rows.mapNotNull { row ->
        val url = row.label("preview_url")
        if (deliveryURL(url) == null) null else PreviewClip(row.label("title").ifBlank { item.title },
            row.label("artist_name").ifBlank { item.artist }, url,
            position = if (album) row.positiveNumber("position") else null,
            role = if (album) row.previewRole() else null)
    }.distinctBy { it.address }.take(ALBUM_SAMPLE_LIMIT)
}

/** The player receives bounded bytes, never a URL it could follow or reuse for the queue. */
internal suspend fun PreviewClip.load(fetch: suspend (Request, Long) -> Reply): ByteArray {
    val url = requireNotNull(deliveryURL(address))
    val call = Request.Builder().url(url).header("Accept", "audio/*, application/octet-stream")
        .header("Cache-Control", "no-store").build()
    coroutineContext.ensureActive()
    val reply = fetch(call, MAX_CLIP.toLong())
    coroutineContext.ensureActive()
    val mime = reply.type.substringBefore(';').trim().lowercase()
    require(reply.status in setOf(200, 206) && reply.bytes.size in 1..MAX_CLIP &&
        (mime.startsWith("audio/") || mime in setOf("application/octet-stream", "application/flac", "application/ogg")))
    return reply.bytes
}
