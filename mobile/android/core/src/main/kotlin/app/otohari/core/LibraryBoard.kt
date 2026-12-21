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

    val heading: InterfaceLabel get() = when (this) {
        Albums -> InterfaceLabel.NavAlbums
        Artists -> InterfaceLabel.NavArtists
        Tracks -> InterfaceLabel.NavTracks
        Playlists -> InterfaceLabel.NavPlaylists
        Genres -> InterfaceLabel.NavGenres
        Favorites -> InterfaceLabel.SavedFavorites
        Added -> InterfaceLabel.SavedAdded
        Played -> InterfaceLabel.SavedPlayed
    }

    val category get() = this != Added && this != Played && this != Favorites
    val displayKey get() = "library.$key"
    companion object {
        val defaults = entries.filterNot { it == Genres || it == Favorites }
        val phoneOrder = listOf(Playlists, Artists, Albums, Tracks, Genres, Added, Played, Favorites)
    }
}

class LibraryLayout private constructor(private val keys: List<String>, val displays: Map<LibraryBlock, ShelfDisplay>,
                                        val titles: Map<LibraryBlock, String> = emptyMap(),
                                        val linksByDefault: Boolean = false) {
    constructor() : this(LibraryBlock.defaults.map { it.key }, emptyMap())
    // A heading edit alone must not start fetching previews or hide directory links.
    val usesDefaultLayout get() = !linksByDefault && displays.isEmpty() && keys == LibraryBlock.defaults.map { it.key }
    val order get() = keys.joinToString(",")
    val visible = keys.mapNotNull { id -> LibraryBlock.entries.find { it.key == id } }
    // Old phone installs rendered an unmodified six-shelf configuration as
    // eight links. Resolve that once on load so the editor sees the same rows.
    // An explicit choice survives reordering, hiding rows and adding filters.
    fun forPhone(savedLinks: Boolean?, hasFilters: Boolean): LibraryLayout = when {
        savedLinks == true -> LibraryLayout(keys, displays, titles, true)
        savedLinks == null && usesDefaultLayout && !hasFilters ->
            LibraryLayout(LibraryBlock.phoneOrder.map { it.key }, displays, titles, true)
        else -> this
    }

    val directory get() = linksByDefault && visible.none { displays[it]?.preview == true }
    val toolsIndex get() = visible.indexOfLast { it.category } + 1
    fun label(block: LibraryBlock, language: AppLanguage) = titles[block] ?: language[block.heading]
    fun renamed(block: LibraryBlock, name: String?) = LibraryLayout(keys, displays,
        HomeLayout.cleanTitle(name)?.let { titles + (block to it) } ?: (titles - block), linksByDefault)
    internal fun replacingVisible(blocks: List<LibraryBlock>): LibraryLayout {
        val next = blocks.map { it.key } + keys.filterNot { key -> visible.any { it.key == key } }
        require(blocks.isNotEmpty() && next.size <= 128)
        return LibraryLayout(next, displays, titles)
    }
    fun display(block: LibraryBlock, tv: Boolean) = displays[block] ?: if (tv)
        ShelfDisplay(true, columns = 5, rows = 1) else ShelfDisplay.suggested(block.displayKey).copy(preview = !linksByDefault)
    fun style(block: LibraryBlock, display: ShelfDisplay?) =
        LibraryLayout(keys, if (display == null) displays - block else displays + (block to display), titles, linksByDefault)
    fun toggle(block: LibraryBlock) =
        LibraryLayout(if (block in visible) keys - block.key else keys + block.key, displays, titles, linksByDefault)
    fun move(block: LibraryBlock, step: Int): LibraryLayout {
        val at = visible.indexOf(block)
        if (at < 0 || step !in listOf(-1, 1)) return this
        val other = visible.getOrNull(at + step) ?: return this
        val changed = keys.toMutableList()
        changed[keys.indexOf(block.key)] = other.key
        changed[keys.indexOf(other.key)] = block.key
        return LibraryLayout(changed, displays, titles, linksByDefault)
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
                      val note: InterfaceLabel? = null, val playlistsIncomplete: Boolean = false) {
    val count get() = picks.size + listens.size
    // Only known local album IDs can join the swipe sequence. Resolve other listens on demand.
    fun albumNeighbors(): List<Pin> = listens.mapNotNull { event ->
        if (!event.isAlbum) null else event.albumID?.let { Pin(Kind.Album, it, event.title, event.detail) }
    }
}

// DN 3.4 puts the release group in the relative cover path. Extract only
// the UUID from that route. Never follow an address supplied by a listen.
private val historyCover = Regex("/api/v3/covers/release-group/([a-fA-F0-9-]{36})(?:[?]size=[0-9]{1,4})?")

// DN uses RFC 3339. Keep the instant so the UI can use the listener's current time zone.
private val listenStamp = Regex("""([0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2})(?:[.][0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})""")

// Never confuse a partial board with an authoritative empty listening history.
// Retain immediately playable rows while DN builds unrelated recommendations.
internal fun historyPending(doc: org.json.JSONObject): Boolean {
    if (doc.opt("refreshing") != true) return false
    val row = doc.getJSONArray("sections").objects().firstOrNull { it.opt("key") == "recently_played" }
        ?: return true
    val shelf = row.optJSONObject("content")?.optJSONObject("shelf") ?: return false
    return shelf.opt("source") == "local" && shelf.opt("type") == "tracks" &&
        shelf.optJSONArray("items")?.length() == 0
}

internal suspend fun DroppedNeedle.Session.readHistory(albums: Boolean = false,
        wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }): LibraryContents {
    val initial = read("home")
    val doc = if (historyPending(initial)) awaitBoard("home", wait, historyOnly = true) ?: throw java.io.IOException() else initial
    val result = recentHistory(doc, albums)
    return if (result.note == InterfaceLabel.HistoryNoRecent) LibraryContents(note = missingHistoryNote()) else result
}

internal fun recentHistory(doc: org.json.JSONObject, albums: Boolean = false): LibraryContents {
    val section = doc.getJSONArray("sections").objects().firstOrNull { it.optString("key") == "recently_played" }
        ?: return LibraryContents(note = InterfaceLabel.HistoryNoRecent)
    val content = section.optJSONObject("content")
    val shelf = content?.optJSONObject("shelf")
    if (content?.optString("shape") != "shelf" || shelf?.optString("source") != "local" || shelf.optString("type") != "tracks")
        return LibraryContents(note = InterfaceLabel.ListenHistoryUnavailable)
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
    return LibraryContents(listens = if (albums) listens.distinctBy { it.albumKey } else listens,
        note = InterfaceLabel.HistoryEmpty.takeIf { listens.isEmpty() })
}

suspend fun DroppedNeedle.Session.librarySection(block: LibraryBlock, layout: HomeLayout = HomeLayout.restore()): LibraryContents {
    if (block == LibraryBlock.Played) return readHistory()
    val source = BrowseSource(requireNotNull(block.destination))
    val page = source.load(this, layout, includeSmartPlaylists = block == LibraryBlock.Playlists)
    if (block == LibraryBlock.Playlists) {
        val rows = page.picks.sortedWith(compareBy<Pick> { it.pin.title.lowercase() }.thenBy { it.pin.key })
        return LibraryContents(picks = rows, playlistsIncomplete = page.playlistsIncomplete)
    }
    val tracks = page.page?.tracks.orEmpty()
    return LibraryContents(if (tracks.isEmpty()) page.picks else tracks.map { Pick(it.pin(), block.title) },
        tracks, source.continuation(page.next, page.page?.extent))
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
