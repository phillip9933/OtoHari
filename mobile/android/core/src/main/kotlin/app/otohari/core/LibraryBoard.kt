package app.otohari.core

import java.text.SimpleDateFormat
import java.util.Locale
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

enum class LibraryBlock(val key: String, val title: String, val destination: Destination?) {
    Albums("albums", "Albums", Destination.Albums),
    Artists("artists", "Artists", Destination.Artists),
    Tracks("tracks", "Tracks", Destination.Tracks),
    Playlists("playlists", "Playlists", Destination.Playlists),
    Genres("genres", "Genres", Destination.Genres),
    Favorites("favorites", "Favorites", Destination.Favorites),
    Added("recently-added", "Recently added", Destination.Added),
    Played("recently-played", "Recently played", null);

    val displayKey get() = "library.$key"
    companion object {
        val defaults = entries.filterNot { it == Genres || it == Favorites }
    }
}

class LibraryLayout private constructor(private val keys: List<String>, val displays: Map<LibraryBlock, ShelfDisplay>) {
    constructor() : this(LibraryBlock.defaults.map { it.key }, emptyMap())
    // A listener who edited the native shelves keeps that layout on the phone.
    val usesDefaultLayout get() = displays.isEmpty() && keys == LibraryBlock.defaults.map { it.key }
    val order get() = keys.joinToString(",")
    val visible = keys.mapNotNull { id -> LibraryBlock.entries.find { it.key == id } }
    fun display(block: LibraryBlock, tv: Boolean) = displays[block] ?: if (tv)
        ShelfDisplay(true, columns = 5, rows = 1) else ShelfDisplay.suggested(block.displayKey)
    fun style(block: LibraryBlock, display: ShelfDisplay?) =
        LibraryLayout(keys, if (display == null) displays - block else displays + (block to display))
    fun toggle(block: LibraryBlock) =
        LibraryLayout(if (block in visible) keys - block.key else keys + block.key, displays)
    fun move(block: LibraryBlock, step: Int): LibraryLayout {
        val at = visible.indexOf(block)
        if (at < 0 || step !in listOf(-1, 1)) return this
        val other = visible.getOrNull(at + step) ?: return this
        val changed = keys.toMutableList()
        changed[keys.indexOf(block.key)] = other.key
        changed[keys.indexOf(other.key)] = block.key
        return LibraryLayout(changed, displays)
    }

    companion object {
        fun restore(order: String?, style: (LibraryBlock) -> String? = { null }): LibraryLayout {
            val pattern = Regex("[a-z0-9_-]{1,64}")
            val keys = order?.split(',')?.filter(pattern::matches)?.distinct().orEmpty()
            val visible = keys.takeIf { it.size <= 128 && it.any { key -> LibraryBlock.entries.any { it.key == key } } }
            val displays = LibraryBlock.entries.mapNotNull { block ->
                ShelfDisplay.decode(style(block))?.let { block to it }
            }.toMap()
            return LibraryLayout(visible ?: LibraryBlock.defaults.map { it.key }, displays)
        }
    }
}

/** A listening event is a recording reference, never a playable file or a pin. */
data class RecentListen(val title: String, val detail: String, val albumID: String?, val recording: String?,
                        val group: String? = null, internal val sourceTrack: String? = null,
                        internal val trackArtist: String? = null, internal val trackAlbum: String? = null,
                        val playedAtMs: Long? = null) {
    val canShowActions get() = !isAlbum && canResolve
    internal val canResolve get() = isAlbum || recording != null || (trackArtist != null && trackAlbum != null)

    internal fun matches(song: Track): Boolean {
        if (recording != null) return song.seed?.recording == recording
        return song.title.trim() == title && song.artist.trim() == trackArtist && song.album.trim() == trackAlbum &&
            (albumID == null || albumID == song.albumId) && (group == null || group == song.seed?.album)
    }

    val isAlbum get() = sourceTrack != null
    val tile get() = group?.let { "group:$it" }
    val albumKey get() = albumID?.let { "album:$it" } ?: tile ?: "recording:$recording"
}
class ListenMatch(val track: Track? = null, val message: String = "")

class LibraryContents(val picks: List<Pick> = emptyList(), val songs: List<Track> = emptyList(),
                      val next: Continuation? = null, val listens: List<RecentListen> = emptyList(),
                      val note: String = "") {
    val count get() = picks.size + listens.size
}

// DN 3.4 puts the release group in the relative cover path. Extract only
// the UUID from that route. Never follow an address supplied by a listen.
private val historyCover = Regex("/api/v3/covers/release-group/([a-fA-F0-9-]{36})(?:[?]size=[0-9]{1,4})?")

// DN uses RFC 3339. Keep the instant so the UI can use the listener's current time zone.
private val listenStamp = Regex("""([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:[.][0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})""")

internal fun recentHistory(doc: org.json.JSONObject, albums: Boolean = false): LibraryContents {
    val section = doc.getJSONArray("sections").objects().firstOrNull { it.optString("key") == "recently_played" }
        ?: return LibraryContents(note = "No recent plays to show.")
    val content = section.optJSONObject("content")
    val shelf = content?.optJSONObject("shelf")
    if (content?.optString("shape") != "shelf" || shelf?.optString("source") != "local" || shelf.optString("type") != "tracks")
        return LibraryContents(note = "Listening history is unavailable on this server.")
    val clock = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply { isLenient = false }
    val listens = shelf.optJSONArray("items").objects().mapNotNull {
        val title = (it.opt("title") as? String)?.trim().orEmpty()
        if (it.optString("kind") != "track") return@mapNotNull null
        val album = (it.opt("album_name") as? String)?.trim().orEmpty()
        val artist = (it.opt("artist_name") as? String)?.trim().orEmpty()
        val local = it.optionalID("local_album_id")
        val recording = it.mbid("musicbrainz_id")
        val group = it.mbid("release_group_mbid") ?: historyCover.matchEntire(it.optString("cover_url"))
            ?.groupValues?.get(1)?.lowercase()?.takeIf { id -> mbid.matches(id) }
        if (albums) {
            if (album.isEmpty() || local == null && group == null && (recording == null || title.isEmpty())) return@mapNotNull null
            RecentListen(album, artist, local, recording, group, title)
        } else {
            if (title.isEmpty()) return@mapNotNull null
            val playedAt = listenStamp.matchEntire(it.optString("listened_at"))?.let { match ->
                clock.parse(match.groupValues[1] + match.groupValues[2], java.text.ParsePosition(0))?.time
            }
            val detail = listOf(artist, album).filter(String::isNotBlank).joinToString(" · ")
            // DN can omit the recording ID for untagged local files. Never parse the
            // display subtitle or treat malformed identifiers as missing.
            val useTags = it.isNull("musicbrainz_id") && artist.isNotEmpty() && album.isNotEmpty() &&
                (it.isNull("local_album_id") || local != null) && (it.isNull("release_group_mbid") || group != null)
            if (useTags) RecentListen(title, detail, local, null, group, trackArtist = artist, trackAlbum = album, playedAtMs = playedAt)
            else RecentListen(title, detail, local, recording, group, playedAtMs = playedAt)
        }
    }
    return LibraryContents(listens = if (albums) listens.distinctBy { it.albumKey } else listens)
}

suspend fun DroppedNeedle.Session.librarySection(block: LibraryBlock): LibraryContents {
    if (block == LibraryBlock.Played) return recentHistory(read("home"))
    val source = BrowseSource(requireNotNull(block.destination))
    val page = source.load(this, HomeLayout.restore())
    val tracks = page.page?.tracks.orEmpty()
    return LibraryContents(if (tracks.isEmpty()) page.picks else tracks.map { Pick(it.pin(), block.title) },
        tracks, source.continuation(page.next))
}

/** Resolve lazily. An album selection must never start the source song. */
suspend fun DroppedNeedle.Session.listenAlbum(listen: RecentListen): Pin? {
    val song = listen.sourceTrack ?: return null
    if (listen.group != null && !mbid.matches(listen.group)) return null
    listen.albumID?.let(::identifier)
    if (listen.albumID != null || listen.group != null) {
        val sample = CatalogItem(CatalogKind.Album, listen.title, listen.detail, "", false, listen.group)
        return libraryAlbum(ArtistEntry(sample, listen.group, true, listen.albumID))
    }
    val match = findListen(RecentListen(song, listen.detail, null, listen.recording)).track ?: return null
    if (!match.album.trim().equals(listen.title, ignoreCase = true)) return null
    return TrackLink.Album.target(match)
}

suspend fun DroppedNeedle.Session.findListen(listen: RecentListen): ListenMatch {
    if (listen.isAlbum) return ListenMatch(message = "Choose an individual song to play.")
    if (!listen.canResolve) return ListenMatch(message = "Local copy unknown.")
    var match: Track? = null
    var cursor: String? = null
    val seen = hashSetOf<String>()
    repeat(5) {
        coroutineContext.ensureActive()
        val page = tracks(false, cursor, term = listen.title, limit = 100)
        for (song in page.tracks) if (listen.matches(song)) {
            if (match != null && match?.id != song.id) return ListenMatch(message = "Multiple local copies. Choose one in Search.")
            match = song
        }
        val more = page.next ?: return match?.let { ListenMatch(track = it) }
            ?: ListenMatch(message = "No local copy available.")
        if (!seen.add(more) || page.tracks.isEmpty()) return ListenMatch(message = "Couldn’t verify the local copy.")
        cursor = more
    }
    return ListenMatch(message = "Couldn’t verify the local copy.")
}
