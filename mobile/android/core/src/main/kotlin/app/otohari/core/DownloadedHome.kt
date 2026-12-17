package app.otohari.core

/** Local projection of the saved layout. Nothing here writes back to Home or opens a stream URL. */
class DownloadedHomeRow internal constructor(
    val key: String, val title: String, val display: ShelfDisplay,
    val files: FilteredDownloads? = null, val page: LibraryContents? = files?.grouped
) {
    // The pin preview is the playback shortcut. The expanded shelf is always
    // available for browsing, even for collections that play from Home.
    fun playbackPin(index: Int): Pick? {
        if (key != ShelfDisplay.PINS) return null
        val pick = page?.picks?.getOrNull(index) ?: return null
        if (pick.tracks.isEmpty()) return null
        return when (pick.pin.kind) {
            Kind.Radio, Kind.CustomMix, Kind.Playlist, Kind.Album, Kind.Artist, Kind.Genre -> pick
            else -> null
        }
    }

    fun preview() = page?.picks?.take(display.capacity) ?: files?.preview(display.capacity).orEmpty()
}

/** One snapshot of completed files, shared by Home and Mix Builder.
 * Never substitute a title or local ID for a MusicBrainz seed. */
class DownloadedMixIndex(private val files: Map<String, Track>,
                         private val shuffleSeed: Int = kotlin.random.Random.nextInt()) {
    private val artists by lazy { files.values.groupBy { it.seed?.artist } }
    private val albums by lazy { files.values.groupBy { it.seed?.album } }

    fun songs(mix: LibraryMix): List<Track> {
        val previous = mix.downloaded(files)
        if (previous.isNotEmpty()) return previous
        val groups = if (mix.mode == MixMode.Artists) artists else albums
        val matches = mix.seeds.flatMap { groups[it.id].orEmpty() }
        return matches.shuffled(kotlin.random.Random(shuffleSeed)).take(25)
    }
}

fun DownloadedLibrary.home(
    layout: HomeLayout, displays: Map<String, ShelfDisplay> = emptyMap(),
    filters: List<FilteredSection> = emptyList(), matches: Map<String, List<String>> = emptyMap(),
    shuffleSeed: Int = kotlin.random.Random.nextInt()
): List<DownloadedHomeRow> {
    val rows = mutableListOf<DownloadedHomeRow>()
    fun display(key: String) = displays[key] ?: ShelfDisplay.suggested(key)
    fun songs(key: String, title: String, tracks: List<Track>) {
        if (tracks.isNotEmpty()) rows += DownloadedHomeRow(key, title, display(key),
            FilteredDownloads(title, tracks.map { it.id }, byID, ""))
    }
    fun collections(key: String, title: String, picks: List<Pick>) {
        if (picks.isNotEmpty()) rows += DownloadedHomeRow(key, title, display(key), page = LibraryContents(picks))
    }

    val playlists by lazy { contents(LibraryBlock.Playlists).picks }
    val smart by lazy {
        val lists = playlists.filter { it.pin.kind == Kind.LocalSmart }.associateBy { it.pin.id }
        layout.smart.mapNotNull { list ->
            val tracks = lists[list.id]?.tracks ?: matches[list.id].orEmpty().mapNotNull(byID::get)
            if (tracks.isEmpty()) null else Pick(list.pin, HomeShelf.Smart.title, tracks)
        } + playlists.filter { it.pin.kind == Kind.Smart }
    }
    val mixIndex by lazy { DownloadedMixIndex(byID, shuffleSeed) }
    val mixes by lazy {
        layout.mixes.mapNotNull { mix ->
            mixIndex.songs(mix).takeIf { it.isNotEmpty() }?.let { Pick(mix.pin, HomeShelf.SavedMixes.title, it) }
        }
    }
    val alphabetical by lazy { saved.sortedWith(compareBy({ it.title.lowercase() }, { it.id })) }
    val recent by lazy { alphabetical.filter { it.dateAdded != null }.sortedByDescending { it.dateAdded } }
    val ordered by lazy { saved.sortedWith(sequence) }
    val albums by lazy { ordered.groupBy { it.albumId } }
    val genres by lazy { ordered.groupBy { it.seed?.genre?.lowercase() } }
    val credits by lazy {
        val ids = mutableMapOf<String, MutableList<Track>>()
        for (track in ordered) for (id in setOfNotNull(track.artistId, track.albumArtistId))
            ids.getOrPut(id) { mutableListOf() }.add(track)
        ids
    }
    val radioArtists by lazy { ordered.groupBy { it.seed?.artist } }
    val radioAlbums by lazy { ordered.groupBy { it.seed?.album } }
    val pins = layout.pins.mapNotNull { pin ->
        val tracks = when (pin.kind) {
            Kind.Track -> listOfNotNull(byID[pin.id])
            Kind.Album -> albums[pin.id]
            Kind.Artist -> {
                val key = DownloadCollection.from(pin)?.key
                val members = key?.let { index?.members?.get(it) }
                members?.mapNotNull(byID::get) ?: credits[pin.id]
            }
            Kind.Genre -> genres[pin.id.lowercase()]
            Kind.Playlist -> playlists.find { it.pin.key == pin.key }?.tracks
            Kind.LocalSmart, Kind.Smart -> smart.find { it.pin.key == pin.key }?.tracks
            Kind.CustomMix -> mixes.find { it.pin.key == pin.key }?.tracks
            Kind.Mix -> pin.lastBatch.mapNotNull(byID::get)
            Kind.Radio -> pin.lastBatch.mapNotNull(byID::get).ifEmpty {
                // A seed is a MusicBrainz ID or genre. Never match by display name or local artist ID.
                val seed = pin.id.substringAfter(':', "").lowercase()
                when (pin.id.substringBefore(':')) {
                    "genre" -> genres[seed]
                    "artist" -> radioArtists[seed]
                    "album" -> radioAlbums[seed]
                    else -> null
                }
            }
            Kind.Similar -> null
        }
        if (tracks.isNullOrEmpty()) null else Pick(pin, "Pinned", tracks)
    }
    collections(ShelfDisplay.PINS, "Pinned", pins)

    // Count the original slots, including hidden or online-only shelves, before omitting empty rows.
    val custom = filters.onBoard(true).groupBy { minOf(it.home!!.after, layout.shelves.size) }
    for (i in 0..layout.shelves.size) {
        for (section in custom[i].orEmpty()) {
            val files = filtered(section) ?: continue
            if (files.count > 0) rows += DownloadedHomeRow(section.key, section.name, section.home!!.style(section.kind, false), files)
        }
        val shelf = layout.shelves.getOrNull(i) ?: break
        when (shelf) {
            HomeShelf.Listens -> songs(shelf.key, layout.title(shelf), recentPlays)
            HomeShelf.Played -> {
                val order = recentPlays.map { it.albumId }.filter { it.isNotEmpty() }.distinct()
                if (order.isNotEmpty()) {
                    val groups = contents(LibraryBlock.Albums).picks.associateBy { it.tracks.first().albumId }
                    collections(shelf.key, layout.title(shelf), order.mapNotNull(groups::get))
                }
            }
            HomeShelf.Tracks -> songs(shelf.key, layout.title(shelf), alphabetical)
            HomeShelf.Shuffle -> songs(shelf.key, layout.title(shelf), saved.shuffled(kotlin.random.Random(shuffleSeed)))
            HomeShelf.Favorites -> songs(shelf.key, layout.title(shelf), alphabetical.filter { feedback[it.id, FeedbackField.Favorite]?.value == 1 })
            HomeShelf.Rated -> songs(shelf.key, layout.title(shelf), alphabetical.filter { (feedback[it.id, FeedbackField.Rating]?.value ?: 0) >= 4 })
            HomeShelf.Playlists -> collections(shelf.key, layout.title(shelf), playlists.filter { it.pin.kind == Kind.Playlist })
            HomeShelf.Smart -> collections(shelf.key, layout.title(shelf), smart)
            HomeShelf.SavedMixes -> collections(shelf.key, layout.title(shelf), mixes)
            HomeShelf.LibraryAlbums -> collections(shelf.key, layout.title(shelf), contents(LibraryBlock.Albums).picks)
            HomeShelf.LibraryArtists -> collections(shelf.key, layout.title(shelf), contents(LibraryBlock.Artists).picks)
            HomeShelf.Genres, HomeShelf.LibraryGenres -> if (shelf == HomeShelf.LibraryGenres || HomeShelf.LibraryGenres !in layout.shelves)
                collections(shelf.key, layout.title(shelf), contents(LibraryBlock.Genres).picks)
            HomeShelf.Added -> collections(shelf.key, layout.title(shelf), contents(LibraryBlock.Added).picks)
            else -> Unit
        }
    }
    if (layout.recent) songs(ShelfDisplay.RECENT, "Recently added", recent)
    return rows
}
