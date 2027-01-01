package app.otohari.core

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/** Display a provider or catalog notice on an empty page without triggering a network retry. */
class QuickMenuNotice internal constructor(val text: String) : Exception(text)

/** A selection retains the exact occurrence and the cursor of the list it came from. */
class QuickSelection internal constructor(val tracks: List<Track>, val index: Int, val next: Continuation?,
                                          val station: Station?, val downloaded: Boolean) {
    val song get() = tracks[index]
    val startsMix get() = index == 0 && station?.pattern != null

    // A DN random ordering has its own cursor. Keep the filter and search, never the old cursor.
    suspend fun shuffledStart(session: DroppedNeedle.Session): QuickSelection {
        val origin = requireNotNull(next)
        require(index == 0 && station == null && !downloaded)
        val page = if (session.offlineOnly) return QuickSelection(tracks.shuffled(), 0, null, null, false)
        else session.tracks(origin.favorites, source = origin.source, term = origin.term,
            shuffle = true, filter = origin.filter)
        if (page.tracks.isEmpty()) throw IOException()
        val more = page.next?.let { origin.copy(cursor = it, recent = false, shuffle = true, extent = page.extent) }
        return QuickSelection(page.tracks, 0, more, null, false)
    }

    companion object {
        // The visible list can predate a removal. A row tap must still address
        // that occurrence. Only whole-list actions may skip a missing first song.
        fun fromDownloads(rows: List<Track>, at: Int?, lookup: (String) -> Track?): QuickSelection? {
            if (at != null && at !in rows.indices) return null
            val tracks = ArrayList<Track>(rows.size)
            var start = 0
            rows.forEachIndexed { i, row ->
                val song = lookup(row.id)
                if (i == at) {
                    if (song == null) return null
                    start = tracks.size
                }
                if (song != null) tracks.add(song)
            }
            if (tracks.isEmpty()) return null
            return QuickSelection(tracks, start, null, null, true)
        }
    }

    fun available(ids: Set<String>) = !downloaded || tracks.all { it.id in ids }
}

class QuickRow internal constructor(val title: String, val detail: String = "", val folder: QuickMusic? = null,
                                    val selection: QuickSelection? = null, val homePin: Pin? = null,
                                    private val offerExplore: Boolean = false, val sample: CatalogItem? = null,
                                    val weekly: WeeklyAlbum? = null, private val mixSeed: Track? = null,
                                    private val weeklyArtist: CatalogArtist? = null, val art: CollectionArt = CollectionArt()) {
    val exploreLabel get() = when {
        weeklyArtist != null -> "Artist"
        mixSeed != null -> "Sound mix"
        else -> "Explore"
    }
    val explore: QuickMusic? get() = when {
        weeklyArtist != null -> QuickMusic.artistMenu(weeklyArtist)
        mixSeed != null -> QuickMusic.mixOptions(mixSeed)
        offerExplore -> QuickMusic.options(selection, homePin)
        else -> null
    }
    init {
        require(weekly == null || sample != null)
        require(if (sample != null) folder == null && selection == null else (folder == null) != (selection == null))
    }
}

/** Apply this metadata only after the host verifies that the read is still current. */
class QuickRead internal constructor(val rows: List<QuickRow> = emptyList(), val picks: List<Pick> = emptyList(),
                                    val opened: Pin? = null, val mix: DailyMix? = null)

/** A small, screen-independent browser. Hosts retain these typed routes locally, never in links. */
sealed class QuickMusic(val title: String) {
    data object Pins : QuickMusic("Pinned to Home")
    private class PinWindow(val offset: Int) : QuickMusic(Pins.title)
    internal val pinOffset get() = when (this) {
        Pins -> 0
        is PinWindow -> offset
        else -> null
    }
    data object Library : QuickMusic("Library")
    data object Lists : QuickMusic("Playlists")
    data object Discover : QuickMusic("Discover")
    data object Queue : QuickMusic("Play Queue")
    // Presented by the TV host. Car browsers only receive playable folders.
    enum class Screen { Choices, Requests, Year, WeeklySettings, WeeklyPicks }
    private class Panel(title: String, val destination: Screen) : QuickMusic(title)
    val screen: Screen? get() = (this as? Panel)?.destination
    private class ListeningGroups(title: String) : QuickMusic(title)
    private class Members(val group: TasteGroup) : QuickMusic(group.name)
    private class ByEar(val seed: Track? = null, title: String = HomeShelf.ByEar.title) : QuickMusic(title)
    private class EarSeeds(val favorites: Boolean, val cursor: String? = null) :
        QuickMusic(if (favorites) "Favorite songs" else "Recently added songs")
    private class SoundMix(val seed: Track, val pattern: SoundPattern) : QuickMusic(pattern.label + " · " + seed.title)
    private class Matches(val seed: Track) : QuickMusic("Like " + seed.title)
    private class PlaylistChoices(title: String) : QuickMusic(title)
    private class ArtistReleases(val artist: CatalogArtist, val section: Discography, val offset: Int = 0) :
        QuickMusic(section.title + " · " + artist.name)
    private class ArtistAlbum(val entry: ArtistEntry) : QuickMusic(entry.sample.title)
    private class Suggestions(val seed: PlaylistSeed) : QuickMusic(seed.title)
    private class Chart(val section: ExploreSection, val period: ChartPeriod, title: String,
                        val offset: Int = 0) : QuickMusic(title)
    private class Board(val order: DiscoverLayout, val replace: Boolean = false) : QuickMusic("My Discover")
    private class Credits(val song: Track) : QuickMusic("Library credits")
    private class Group(title: String, val entries: List<QuickRow>, val icon: CarIcon = CarIcon.Discover) : QuickMusic(title)
    private class SongOptions(val choice: QuickSelection) : QuickMusic(choice.song.title)
    private class GenrePicks(val genre: Pin, val offset: Int = 0) : QuickMusic("Discover · " + genre.title)
    private class CollectionOptions(val pin: Pin) : QuickMusic(pin.title)
    private class LibrarySongs(val batch: GuideBatch) : QuickMusic(batch.title)
    private class Recommendation(val item: ExploreItem) : QuickMusic(item.title)
    private class Replay(val listen: RecentListen) : QuickMusic(listen.title)
    val emptyMessage get() = when (this) {
        Pins, is PinWindow -> "No pins here. Go back to choose music."
        is ListeningGroups -> "No listening groups yet."
        is SoundMix -> "No matches for this mix. Try another pattern or song."
        is Matches -> "No analyzed songs sound close to this one yet."
        is EarSeeds -> if (favorites) "No favorite songs yet." else "No recently added songs."
        is PlaylistChoices -> "No playlists of your own on this server."
        is Suggestions -> "No library matches for this playlist."
        is Catalog -> "No catalog matches. Try another title or artist."
        is GenrePicks -> "No albums or artists available for this genre."
        is Credits -> "No unique library match for this song."
        is NextPick -> "No new pick right now. Check This week for the current set."
        is Arrivals -> "No albums available here yet."
        is ArtistReleases -> "No releases or songs available here yet."
        is Chart -> if (section == ExploreSection.Concerts) "No upcoming concerts with artist details." else "No library matches here yet."
        is Board -> "No library matches in these Discover sections."
        is LibrarySongs -> "No unique library matches. Try Search."
        is Recommendation -> "No matching song in your library."
        is Replay -> "No unique library match. Try Search."
        is Shelf -> when {
            shelf == HomeShelf.Loved -> "No artists marked as loved yet."
            shelf in recent -> "No recent library matches."
            shelf in charts -> "No library matches here yet."
            else -> "No music here yet."
        }
        else -> "No music here yet."
    }
    class Shelf(val shelf: HomeShelf, title: String = shelf.title) : QuickMusic(title)
    class Files(val block: LibraryBlock? = null) : QuickMusic(block?.title ?: "Downloads")
    class Search(val term: String, val block: LibraryBlock = LibraryBlock.Tracks) : QuickMusic("Search · " + block.title)
    private class Catalog(val term: String, val replace: Boolean = false, val page: CatalogPage? = null) :
        QuickMusic(page?.let { it.bucket.name + " · Page " + it.number }
            ?: if (SongLink.present(term)) "Song matches" else "Beyond your library")
    internal val replacesPage get() = (this is Catalog && replace) || (this is Board && replace)
    internal val isWindow get() = this is More
    private class Arrivals(val tab: WeeklyTab = WeeklyTab.Kept, val cursor: String? = null, title: String = tab.label) : QuickMusic(title)
    private class NextPick(title: String) : QuickMusic(title)
    private class Arrival(val album: WeeklyAlbum) : QuickMusic(album.title)
    private class Browse(title: String, val source: BrowseSource, val cursor: String? = null) : QuickMusic(title)
    private class Songs(title: String, val tracks: List<Track>, val downloaded: Boolean, val kind: Kind) : QuickMusic(title)
    private class More(val remaining: List<QuickRow>) : QuickMusic("More")

    val isDownloadedCollection get() = this is Songs && downloaded

    // Titles can be translated or renamed by the listener. Identify each car folder by its route.
    enum class CarIcon { Home, Library, Playlists, Pinned, Discover, Queue, Downloads, Favorites, Recent,
        Albums, Artists, Tracks, Genres, Rated, Shuffle, Mixes, Radio, More }

    val carIcon: CarIcon get() = when (this) {
        Library -> CarIcon.Library
        Pins -> CarIcon.Pinned
        Lists, is PlaylistChoices -> CarIcon.Playlists
        Queue -> CarIcon.Queue
        is Group -> icon
        is More, is Later, is PinWindow -> CarIcon.More
        is Files -> block?.destination?.icon() ?: if (block == null) CarIcon.Downloads else CarIcon.Recent
        is Songs -> kind.icon()
        is Browse -> if (cursor != null) CarIcon.More else source.detail?.kind?.icon() ?: source.destination.icon()
        is Shelf -> when (shelf) {
            HomeShelf.Playlists, HomeShelf.Smart -> CarIcon.Playlists
            HomeShelf.Played, HomeShelf.Listens, HomeShelf.Added -> CarIcon.Recent
            HomeShelf.Favorites, HomeShelf.Artists, HomeShelf.Loved -> CarIcon.Favorites
            HomeShelf.Rated -> CarIcon.Rated
            HomeShelf.Shuffle -> CarIcon.Shuffle
            HomeShelf.Mixes, HomeShelf.SavedMixes -> CarIcon.Mixes
            HomeShelf.Stations -> CarIcon.Radio
            HomeShelf.LibraryAlbums, HomeShelf.Top, HomeShelf.Popular, HomeShelf.Latest -> CarIcon.Albums
            HomeShelf.LibraryArtists, HomeShelf.Trending -> CarIcon.Artists
            HomeShelf.LibraryGenres, HomeShelf.Genres -> CarIcon.Genres
            HomeShelf.Tracks -> CarIcon.Tracks
            else -> CarIcon.Discover
        }
        else -> CarIcon.Discover
    }

    private fun Kind.icon() = when (this) {
        Kind.Album, Kind.CatalogAlbum -> CarIcon.Albums
        Kind.Artist, Kind.CatalogArtist -> CarIcon.Artists
        Kind.Playlist, Kind.Smart, Kind.LocalSmart -> CarIcon.Playlists
        Kind.Radio -> CarIcon.Radio
        Kind.Mix, Kind.CustomMix -> CarIcon.Mixes
        Kind.Genre -> CarIcon.Genres
        Kind.Track, Kind.Similar -> CarIcon.Tracks
    }

    private fun Destination.icon() = when (this) {
        Destination.Albums -> CarIcon.Albums
        Destination.Artists -> CarIcon.Artists
        Destination.Playlists -> CarIcon.Playlists
        Destination.Favorites -> CarIcon.Favorites
        Destination.Genres -> CarIcon.Genres
        Destination.Tracks -> CarIcon.Tracks
        Destination.Added, Destination.Home -> CarIcon.Recent
        Destination.Downloads -> CarIcon.Downloads
        Destination.Discover -> CarIcon.Discover
        Destination.Queue -> CarIcon.Queue
        Destination.Library, Destination.All -> CarIcon.Library
    }

    // Record only the first page of a submitted TV search, never a selected collection or continuation.
    val searchHint: SearchHint? get() = when {
        this is Browse && cursor == null && source.detail == null ->
            SearchHint.create(source.query, source.destination, source.artistScope)
        this is Search -> block.destination?.let { SearchHint.create(term, it) }
        else -> null
    }

    companion object {
        fun searchAll(input: String): QuickMusic? = searchTerm(input)?.let {
            Browse("Search · All", BrowseSource(Destination.All, query = it), null)
        }

        // Only the explicit catalog action opens this route. Never add it to recent searches.
        fun catalog(input: String): QuickMusic? {
            val term = if (SongLink.present(input)) SongLink.extract(input) else searchTerm(input)
            return term?.let { Catalog(it) }
        }

        fun repeatSearch(hint: SearchHint): QuickMusic? {
            val term = searchTerm(hint.term) ?: return null
            return Browse("Search · " + hint.label,
                BrowseSource(hint.destination, query = term, artistScope = hint.scope), null)
        }

        val searchBlocks = listOf(LibraryBlock.Tracks, LibraryBlock.Albums, LibraryBlock.Artists,
            LibraryBlock.Playlists, LibraryBlock.Genres, LibraryBlock.Favorites)

        fun searchTerm(input: String): String? = input.trim().takeIf { query ->
            query.length in 1..128 && query.none { it.isISOControl() } && !SongLink.present(query)
        }

        fun voice(query: String): QuickMusic {
            require(query.length <= 128 && query.none { it.isISOControl() })
            return if (query.isBlank()) Shelf(HomeShelf.Shuffle) else Search(query)
        }

        private val sections = listOf(HomeShelf.Favorites, HomeShelf.Rated, HomeShelf.Shuffle, HomeShelf.Tracks,
            HomeShelf.Mixes, HomeShelf.Stations, HomeShelf.Playlists, HomeShelf.Smart, HomeShelf.SavedMixes)
        private val recent = listOf(HomeShelf.Listens, HomeShelf.Played)
        private val discovery = listOf(HomeShelf.Rediscover, HomeShelf.NeverPlayed)
        private val charts = listOf(HomeShelf.Top, HomeShelf.Popular, HomeShelf.Trending, HomeShelf.Artists,
            HomeShelf.Highlights, HomeShelf.NewReleases) + ShelfCategory.Recommendations.shelves
        private val supported = sections + recent + discovery + charts + listOf(HomeShelf.LibraryAlbums,
            HomeShelf.LibraryArtists, HomeShelf.LibraryGenres, HomeShelf.Genres, HomeShelf.Added, HomeShelf.Latest, HomeShelf.Anniversaries)
        private val library = listOf(LibraryBlock.Added, LibraryBlock.Albums, LibraryBlock.Artists,
            LibraryBlock.Genres, LibraryBlock.Tracks)

        private fun folders(routes: List<QuickMusic>) = routes.map { QuickRow(it.title, folder = it) }
        private fun chartMenu(interactive: Boolean, title: String): QuickMusic {
            val periods = listOf(HomeShelf.PopularMonth, HomeShelf.TrendingMonth, HomeShelf.TopMonth).map { shelf ->
                val section = requireNotNull(shelf.explore)
                Group(section.title, ChartPeriod.entries.map { period ->
                    QuickRow(period.title, folder = Chart(section, period, shelf.titleFor(period)))
                })
            }
            val following = listOf(HomeShelf.Following, HomeShelf.FollowedReleases, HomeShelf.Concerts)
                .mapNotNull { preview(it, null, interactive) }
            return Group(title, folders(periods + following))
        }

        // Carry a local heading on this particular route. The same chart or weekly
        // shelf can have a different name in Home, Discover and the default menu.
        private fun preview(shelf: HomeShelf, display: ShelfDisplay?, interactive: Boolean = false,
                            heading: String? = null): QuickMusic? {
            val title = heading ?: shelf.title
            if (shelf == HomeShelf.Told) return Panel(title, Screen.Choices).takeIf { interactive }
            if (shelf == HomeShelf.Requests) return Panel(title, Screen.Requests).takeIf { interactive }
            if (shelf == HomeShelf.Groups) return ListeningGroups(title).takeIf { interactive }
            if (shelf == HomeShelf.Taste && interactive)
                return Group(title, folders(listOf(ListeningGroups(HomeShelf.Groups.title), Shelf(HomeShelf.Loved),
                    Panel(HomeShelf.Told.title, Screen.Choices))))
            if (shelf == HomeShelf.Loved) return Shelf(shelf, title).takeIf { interactive }
            if (shelf == HomeShelf.NextPick) return NextPick(title).takeIf { interactive }
            if (shelf == HomeShelf.ForPlaylist) return PlaylistChoices(title)
            if (shelf == HomeShelf.ByEar) return ByEar(title = title)
            if (display?.preview == false) shelf.librarySource()?.let { return Browse(title, it) }
            shelf.weekly?.let { return Arrivals(it, title = heading ?: it.label) }
            val section = shelf.explore?.takeIf { interactive || it != ExploreSection.Concerts } ?: return null
            val period = display?.period ?: ChartPeriod.Month
            return Chart(section, period, heading ?: shelf.titleFor(period))
        }

        // Keep the selected recording as the anchor even if playback advances while browsing.
        fun fromSong(song: Track) = QuickRow("Explore this song", song.title, Group(song.title, songRows(song)),
            homePin = song.pin().takeIf { it.id.isNotBlank() && it.title.isNotBlank() })

        internal fun options(choice: QuickSelection?, pin: Pin?): QuickMusic? = when {
            choice != null -> if (!choice.downloaded && choice.song.id.isNotBlank() && choice.song.title.isNotBlank())
                SongOptions(choice) else null
            pin != null && (pin.kind == Kind.Artist || pin.libraryRadio != null) -> CollectionOptions(pin)
            else -> null
        }

        private fun artistRows(pin: Pin) = ArtistSection.entries.map { section ->
            val source = BrowseSource(Destination.Library, detail = pin, artistSection = section)
            QuickRow(section.label, pin.title, Browse(section.label + " · " + pin.title, source),
                homePin = pin.takeIf { section == ArtistSection.Songs })
        }

        private fun collectionOptions(pin: Pin, interactive: Boolean) = buildList {
            if (pin.kind == Kind.Artist) addAll(artistRows(pin))
            else add(QuickRow("Songs", pin.title, Browse(pin.title, BrowseSource(Destination.Library, detail = pin)), homePin = pin))
            pin.libraryRadio?.let { radio ->
                val label = pin.label + " radio"
                add(QuickRow(label, pin.title, Browse(label + " · " + pin.title,
                    BrowseSource(Destination.Library, detail = radio)), homePin = radio))
            }
            if (interactive && pin.kind == Kind.Genre && genreGuide(pin.id)?.title == pin.id)
                add(QuickRow("Discover genre", pin.title, GenrePicks(pin)))
        }

        internal fun mixOptions(seed: Track): QuickMusic = Group("Sound mix · " + seed.title, SoundPattern.entries.map {
            QuickRow(it.label, it.hint, SoundMix(seed, it))
        })

        private fun songRows(song: Track, creditsOnly: Boolean = false): List<QuickRow> {
            val choices = mutableListOf<QuickRow>()
            fun browse(title: String, detail: String, pin: Pin) {
                val source = BrowseSource(Destination.Library, detail = pin)
                val heading = if (detail.isBlank()) title else "$title · $detail"
                choices += QuickRow(title, detail, Browse(heading, source), homePin = pin.takeIf { it.title.isNotBlank() },
                    offerExplore = pin.kind == Kind.Genre)
            }
            fun artist(label: String, id: String?, name: String) {
                if (id.isNullOrBlank()) return
                val pin = Pin(Kind.Artist, id, name.ifBlank { label },
                    seed = song.seed?.takeIf { id == song.artistId })
                choices += QuickRow(label, pin.title, Group(pin.title, artistRows(pin)), homePin = pin)
            }
            song.albumPin?.let { browse("Album", it.title, it) }
            artist("Artist", song.artistId, song.artist)
            if (song.albumArtistId != song.artistId) artist("Album artist", song.albumArtistId, song.albumArtistName.orEmpty())
            val genre = song.seed?.genre?.let { Pin(Kind.Genre, it, it) }
            genre?.let { browse("Genre", it.title, it) }
            if (!creditsOnly && song.id.isNotBlank()) {
                if (song.artistId == null || song.albumPin == null)
                    choices += QuickRow("Look up credits", song.title, Credits(song))
                browse("Similar songs", song.title, song.similarPin)
                song.pin().libraryRadio?.let { browse("Song radio", song.title, it) }
                song.soundRadio?.let {
                    browse("Radio by sound", song.title, it)
                    choices += QuickRow("Sound mix", song.title, mixOptions(song))
                }
            }
            song.albumPin?.libraryRadio?.let { browse("Album radio", song.album, it) }
            TrackLink.Artist.target(song)?.libraryRadio?.let { browse("Artist radio", song.artist, it) }
            genre?.libraryRadio?.let { browse("Genre radio", genre.title, it) }
            return choices
        }

        fun shortcuts(layout: HomeLayout, filters: List<FilteredSection> = emptyList(), displays: Map<String, ShelfDisplay> = emptyMap()) =
            window(homeRows(layout, filters, displays, includeFallback = true), 41)

        private fun homeRows(layout: HomeLayout, filters: List<FilteredSection>, displays: Map<String, ShelfDisplay>,
                             includeFallback: Boolean): List<QuickRow> {
            fun visible(shelf: HomeShelf) = (shelf in supported || preview(shelf, null, includeFallback) != null) &&
                (shelf != HomeShelf.SavedMixes || layout.mixes.isNotEmpty())
            val preferred = layout.shelves.filter(::visible)
            val slots = filters.onBoard(true).filter { it.valid }.groupBy { filter ->
                layout.shelves.take(filter.home!!.after).count(::visible)
            }
            return buildList {
                fun folder(route: QuickMusic) { add(QuickRow(route.title, folder = route)) }
                if (layout.pins.isNotEmpty()) folder(Pins)
                for (index in 0..preferred.size) {
                    slots[index]?.forEach { folder(Browse(it.name, it.source(onHome = true))) }
                    preferred.getOrNull(index)?.let {
                        val heading = layout.titles[it]
                        folder(preview(it, displays[it.key], includeFallback, heading) ?: Shelf(it, heading ?: it.title))
                    }
                }
                if (layout.recent) folder(Browse("Recently added tracks", BrowseSource(Destination.Home)))
                if (!includeFallback) return@buildList
                for (shelf in sections) if (shelf !in preferred && visible(shelf)) folder(Shelf(shelf))
                folder(Discover)
                folder(Library)
            }
        }

        // The TV mirrors the Library editor. Keep hidden categories reachable without
        // mixing them into the listener's saved order or changing car host defaults.
        private fun remoteLibrary(board: LibraryLayout, filters: List<FilteredSection>): List<QuickRow> {
            fun route(block: LibraryBlock): QuickMusic = when (block) {
                LibraryBlock.Played -> Shelf(HomeShelf.Listens)
                LibraryBlock.Playlists -> Lists
                else -> Browse(block.title, BrowseSource(requireNotNull(block.destination)))
            }
            val slots = filters.onBoard(false).filter { it.valid }.groupBy {
                minOf(it.library!!.after, board.visible.size)
            }
            return buildList {
                for (index in 0..board.visible.size) {
                    slots[index]?.forEach { add(QuickRow(it.name, it.kind.name, Browse(it.name, it.source(onHome = false)))) }
                    board.visible.getOrNull(index)?.let { add(QuickRow(it.title, folder = route(it))) }
                }
                val other = LibraryBlock.entries.filterNot { it in board.visible }.map(::route) +
                    listOf(Pins, Shelf(HomeShelf.Played), Shelf(HomeShelf.Rated), Shelf(HomeShelf.Shuffle),
                        Shelf(HomeShelf.Mixes), Shelf(HomeShelf.Stations), Discover)
                add(QuickRow("Other sections", folder = Group("Other sections", folders(other))))
            }
        }

        fun forCarTab(tab: CarTab): QuickMusic = when (tab) {
            CarTab.Library -> Library
            CarTab.Playlists -> Lists
            CarTab.Favorites -> Shelf(HomeShelf.Favorites)
            CarTab.Downloads -> Files()
            CarTab.Pinned -> Pins
            CarTab.Queue -> Queue
            CarTab.Recent -> Shelf(HomeShelf.Played)
            CarTab.Discover -> Discover
        }

        fun carRoots(limit: Int, downloads: Boolean, offlineOnly: Boolean = false,
                     layout: CarLayout = CarLayout()): List<QuickRow> {
            val effective = layout.effectiveTabs(limit, downloads, sessionOffline = offlineOnly)
            if (effective.isEmpty()) return emptyList()
            return folders(effective.map(::forCarTab))
        }

        fun queueRows(tracks: List<Track>, currentIndex: Int, limit: Int = 50): List<QuickRow> {
            if (tracks.isEmpty()) return emptyList()
            val start = currentIndex.coerceIn(0, tracks.lastIndex)
            return songs(tracks, start = start).take(limit.coerceAtLeast(1))
        }

        private fun songs(tracks: List<Track>, next: Continuation? = null, station: Station? = null,
                          downloaded: Boolean = false, start: Int = 0) = (start until tracks.size).map { index ->
            val song = tracks[index]
            QuickRow(song.title, song.artist, selection = QuickSelection(tracks, index, next, station, downloaded), offerExplore = true)
        }

        // Only the interactive player can present a sample. Cars and downloaded lists stay library-only.
        private fun mixRows(mix: DailyMix): List<QuickRow> {
            val playable = songs(mix.tracks)
            return mix.entries.mapNotNull { entry ->
                entry.queueIndex?.let { playable[it] } ?: entry.sample?.let {
                    QuickRow(entry.title, entry.subtitle, sample = it)
                }
            }
        }

        private fun collections(picks: List<Pick>, downloaded: Boolean = false,
                                includeSamples: Boolean = false): List<QuickRow> = picks.mapNotNull { pick ->
            val pin = pick.pin
            val subtitle = pin.detail.ifBlank { pin.label }
            val direct = pin.directTrack
            val art = if (pick.art.parts.isEmpty() && pick.tracks.isNotEmpty()) CollectionArt.from(pick.tracks) else pick.art
            when {
                direct != null -> QuickRow(pin.title, subtitle, selection = QuickSelection(listOf(direct), 0, null, null, downloaded),
                    offerExplore = true, art = art)
                includeSamples && !downloaded && pick.mix != null -> {
                    val rows = mixRows(pick.mix)
                    if (rows.isEmpty()) null else QuickRow(pin.title, pick.mix.summary, Group(pin.title, rows),
                        homePin = pin.takeIf { it.id.isNotBlank() && it.title.isNotBlank() }, art = art)
                }
                pick.tracks.isNotEmpty() -> QuickRow(pin.title, subtitle, Songs(pin.title, pick.tracks, downloaded, pin.kind),
                    homePin = pin.takeIf { !downloaded && it.id.isNotBlank() && it.title.isNotBlank() }, art = art)
                downloaded || pick.mix != null -> null
                pin.catalogOnly && !includeSamples -> null
                pin.kind == Kind.CatalogAlbum -> QuickRow(pin.title, subtitle, sample = pin.catalogAlbum, homePin = pin, art = art)
                pin.kind == Kind.CatalogArtist -> QuickRow(pin.title, subtitle, artistMenu(requireNotNull(pin.catalogArtist)), homePin = pin, art = art)
                else -> collection(pin, subtitle, art)
            }
        }

        fun fromPin(pin: Pin): QuickMusic = Browse(pin.title, BrowseSource(Destination.Library, detail = pin))

        private fun collection(pin: Pin, subtitle: String, art: CollectionArt = CollectionArt()) = QuickRow(pin.title, subtitle, fromPin(pin),
            homePin = pin.takeIf { it.id.isNotBlank() && it.title.isNotBlank() }, offerExplore = true, art = art)

        private fun weeklyRow(album: WeeklyAlbum, includeSamples: Boolean): QuickRow? {
            val detail = listOf(album.artist, album.heading, album.status).filter(String::isNotBlank).joinToString(" · ")
            val artist = if (includeSamples) album.catalogArtist else null
            if (album.playable) return QuickRow(album.title, detail, Arrival(album), weeklyArtist = artist)
            if (!includeSamples) return null
            val clip = album.sampleItem() ?: return null
            return QuickRow(album.title, detail, sample = clip, weekly = album, weeklyArtist = artist)
        }

        private fun ExploreItem.previewRow(): QuickRow? {
            val clip = trackPreview ?: album?.takeUnless { it.owned }?.sample ?: return null
            if (clip.artist.isBlank() || clip.title.isBlank()) return null
            return QuickRow(title, subtitle, sample = clip)
        }

        private fun catalogRows(matches: CatalogMatches, term: String): List<QuickRow> = buildList {
            matches.notice?.let { throw QuickMenuNotice(it) }
            val artists = matches.artists.map { artist ->
                val detail = listOf(artist.detail, if (artist.local != null) "In library" else "")
                    .filter(String::isNotBlank).joinToString(" · ")
                QuickRow(artist.name, detail, artistMenu(artist))
            }
            val page = matches.page
            val flat = page != null || SongLink.present(term)
            if (flat) {
                addAll(artists)
                for (pin in matches.collections) add(collection(pin, listOf("In library", pin.detail)
                    .filter(String::isNotBlank).joinToString(" · ")))
                addAll(songs(matches.local))
            } else group("Artists", artists)?.let { add(it) }
            for (kind in CatalogKind.entries) {
                val samples = matches.items.filter { it.kind == kind }.map { item ->
                    val detail = listOf(item.artist, item.context, if (item.requested) "Requested" else "")
                        .filter(String::isNotBlank).joinToString(" · ")
                    QuickRow(item.title, detail, sample = item)
                }
                if (flat) addAll(samples)
                else group(if (kind == CatalogKind.Album) "Albums" else "Tracks", samples)?.let { add(it) }
            }
            val categories = matches.categories.map { bucket ->
                QuickRow("All " + bucket.name.lowercase(), "Library and catalog", Catalog(term, page = CatalogPage(bucket)))
            }
            if (categories.size == 1) add(categories.single())
            else group("Browse by category", categories)?.let { add(it) }
            if (matches.incomplete) add(QuickRow("Refresh results", "Some results are unavailable.",
                Catalog(term, replace = true, page = page)))
            matches.next?.let { add(QuickRow("Next page", "Page " + it.number, Catalog(term, true, it))) }
            page?.previous?.let {
                val detail = if (isEmpty()) "No more results · Page " + it.number else "Page " + it.number
                add(QuickRow("Previous page", detail, Catalog(term, true, it)))
            }
        }

        internal fun artistMenu(artist: CatalogArtist): QuickMusic = Group(artist.name, buildList {
            artist.local?.let { local ->
                add(QuickRow("In your library", artist.name, Group(local.title, artistRows(local)), homePin = local))
            }
            val radio = artist.radio
            add(QuickRow("Artist radio", artist.name, Browse(artist.name, BrowseSource(Destination.Library, detail = radio)), homePin = radio))
            for (section in listOf(Discography.TopSongs, Discography.TopAlbums, Discography.All,
                Discography.Albums, Discography.EPs, Discography.Singles)) {
                add(QuickRow(section.title, artist.name, ArtistReleases(artist, section)))
            }
        })

        private fun releaseRows(page: ArtistPage, artist: CatalogArtist, section: Discography): List<QuickRow> {
            // Preserve chart order. Only locally resolved songs contribute queue positions.
            val playable = songs(page.entries.mapNotNull { it.song }).iterator()
            val rows = page.entries.map { entry ->
                val sample = entry.sample
                when {
                    entry.song != null -> playable.next()
                    entry.owned && sample.kind == CatalogKind.Album -> {
                        val detail = listOf(sample.context, "In library").filter(String::isNotBlank).joinToString(" · ")
                        QuickRow(sample.title, detail, ArtistAlbum(entry))
                    }
                    else -> QuickRow(sample.title, sample.context, sample = sample)
                }
            }
            if (page.next != null) return rows + QuickRow("More", page.notice, ArtistReleases(artist, section, page.next))
            if (rows.isEmpty() && page.notice.isNotEmpty()) throw QuickMenuNotice(page.notice)
            return rows
        }

        private fun recommendations(items: List<ExploreItem>, includeSamples: Boolean): List<QuickRow> {
            val batches = GuideBatch.choices(items).map { QuickRow(it.title, "Review exact matches", LibrarySongs(it)) }
            return batches + items.mapNotNull { recommendation(it, includeSamples) ?: if (includeSamples) it.previewRow() else null }
        }

        private fun recommendation(item: ExploreItem, interactive: Boolean): QuickRow? =
            when {
                item.canPlay || item.canLookUp || item.album?.owned == true ->
                    QuickRow(item.title, if (item.canLookUp) "Find in library · " + item.subtitle else item.subtitle,
                        Recommendation(item), art = CollectionArt(listOfNotNull(item.tile)))
                interactive && item.artist != null -> QuickRow(item.title, item.subtitle, artistMenu(item.artist))
                item.local != null -> collection(item.local, item.local.detail.ifBlank { item.local.label })
                else -> null
            }

        private fun group(name: String, rows: List<QuickRow>) = if (rows.isEmpty()) null else
            QuickRow(name, if (rows.size == 1) "1 item" else rows.size.toString() + " items", Group(name, rows))

        // Pin pages follow the live device layout. Song lists keep their original occurrence order.
        internal fun pinRows(pins: List<Pin>, offset: Int, limit: Int): List<QuickRow> {
            require(limit in 2..100)
            if (offset >= pins.size) return emptyList()
            val end = if (pins.size - offset > limit) offset + limit - 1 else pins.size
            val items = collections(pins.subList(offset, end).map { Pick(it, Pins.title) }, includeSamples = true)
            return if (end == pins.size) items else items + QuickRow("More", folder = PinWindow(end))
        }

        private val offlineShelves = setOf(
            HomeShelf.Shuffle, HomeShelf.Tracks, HomeShelf.Favorites, HomeShelf.Rated,
            HomeShelf.Listens, HomeShelf.Played, HomeShelf.LibraryAlbums, HomeShelf.LibraryArtists,
            HomeShelf.LibraryGenres, HomeShelf.Genres, HomeShelf.Added, HomeShelf.Playlists,
            HomeShelf.Smart, HomeShelf.SavedMixes
        )

        private fun offlinePlaylists(saved: DownloadedLibrary, layout: HomeLayout,
                                     smartMatches: Map<String, List<String>> = emptyMap()): LibraryContents {
            val base = saved.contents(LibraryBlock.Playlists).picks
            val page = saved.playlistPage(layout.smart, smartMatches)
            val combined = (page.picks + base).distinctBy { it.pin.key }
                .sortedWith(compareBy({ it.pin.title.lowercase() }, { it.pin.key }))
            return LibraryContents(combined, note = if (combined.isEmpty()) InterfaceLabel.SavedPlaylistHint else null)
        }

        private fun offlineAlbumGroups(tracks: List<Track>, saved: DownloadedLibrary, shelf: String): List<Pick> {
            val groups = linkedMapOf<String, MutableList<Track>>()
            for (track in tracks) {
                val artist = track.albumArtistName?.takeIf { it.isNotBlank() } ?: track.artist
                val key = track.albumId.takeIf(String::isNotEmpty)?.let { "id:$it" }
                    ?: "name:${artist.length}:$artist${track.album}"
                groups.getOrPut(key) { mutableListOf() }.add(track)
            }
            return groups.map { (id, group) ->
                val first = group.first()
                val artist = (first.albumArtistName ?: first.artist).ifBlank { "Unknown artist" }
                Pick(Pin(Kind.Album, id, first.album.ifBlank { "Unknown album" }, artist), shelf, group.sortedWith(saved.albumOrder))
            }.sortedWith(compareBy({ it.pin.title.lowercase() }, { it.pin.key }))
        }

        /** Search downloaded + playback-cached tracks, collections, and local smart playlists with zero network calls. */
        suspend fun offlineCatalogSearch(
            query: String,
            downloads: DownloadedLibrary?,
            page: CatalogPage? = null,
            lists: List<DeviceList> = emptyList(),
            smartMatches: Map<String, List<String>> = emptyMap()
        ): CatalogMatches {
            val term = query.trim()
            if (term.isEmpty()) return CatalogMatches(emptyList(), false, page = page)
            if (SongLink.present(term)) return CatalogMatches(emptyList(), false, notice = "Go online to look up song links.")
            if (downloads == null) return CatalogMatches(emptyList(), false, page = page)
            val playlists = LibraryContents(
                (downloads.playlistPage(lists, smartMatches).picks + downloads.contents(LibraryBlock.Playlists).picks)
                    .distinctBy { it.pin.key }
                    .sortedWith(compareBy({ it.pin.title.lowercase() }, { it.pin.key }))
            )
            val hits = DownloadSearch.build(downloads, playlists).results(term)
            val tracks = hits[LibraryBlock.Tracks]?.songs.orEmpty()
            val artists = hits[LibraryBlock.Artists]?.picks.orEmpty()
            val albums = hits[LibraryBlock.Albums]?.picks.orEmpty()
            val genres = hits[LibraryBlock.Genres]?.picks.orEmpty()
            val playlistHits = hits[LibraryBlock.Playlists]?.picks.orEmpty()
            fun normalize(pin: Pin) = if ((pin.kind == Kind.Album || pin.kind == Kind.Artist) && pin.id.startsWith("id:"))
                pin.copy(id = pin.id.removePrefix("id:")) else pin
            if (page != null) {
                val (local, collections, size) = when (page.bucket) {
                    CatalogBucket.Tracks -> {
                        val slice = if (page.offset >= tracks.size) emptyList() else tracks.drop(page.offset).take(CatalogPage.SIZE)
                        Triple(slice, emptyList<Pin>(), slice.size)
                    }
                    CatalogBucket.Albums -> {
                        val slice = if (page.offset >= albums.size) emptyList() else albums.drop(page.offset).take(CatalogPage.SIZE)
                        Triple(emptyList<Track>(), slice.map { normalize(it.pin) }, slice.size)
                    }
                    CatalogBucket.Artists -> {
                        val slice = if (page.offset >= artists.size) emptyList() else artists.drop(page.offset).take(CatalogPage.SIZE)
                        Triple(emptyList<Track>(), slice.map { normalize(it.pin) }, slice.size)
                    }
                }
                return CatalogMatches(emptyList(), false, local = local, collections = collections,
                    page = page, next = page.next(size))
            }
            val collections = (artists + albums + playlistHits + genres).map { normalize(it.pin) }
            val categories = buildList {
                if (artists.isNotEmpty()) add(CatalogBucket.Artists)
                if (albums.isNotEmpty()) add(CatalogBucket.Albums)
                if (tracks.isNotEmpty()) add(CatalogBucket.Tracks)
            }
            return CatalogMatches(emptyList(), false, local = tracks, collections = collections, categories = categories)
        }

        private fun offlinePinRows(saved: DownloadedLibrary, layout: HomeLayout, displays: Map<String, ShelfDisplay>,
                                   filters: List<FilteredSection>, smartMatches: Map<String, List<String>>,
                                   offset: Int, limit: Int): List<QuickRow> {
            require(limit in 2..100)
            val picks = saved.home(layout, displays, filters, smartMatches)
                .firstOrNull { it.key == ShelfDisplay.PINS }?.page?.picks.orEmpty()
            if (offset >= picks.size) return emptyList()
            val end = if (picks.size - offset > limit) offset + limit - 1 else picks.size
            val items = collections(picks.subList(offset, end), downloaded = true)
            return if (end == picks.size) items else items + QuickRow("More", folder = PinWindow(end))
        }

        /** Limit the browser surface without truncating playback of long playlists. */
        fun window(rows: List<QuickRow>, limit: Int): List<QuickRow> {
            require(limit in 2..100)
            if (rows.size <= limit) return rows
            return rows.take(limit - 1) + QuickRow("More", folder = More(rows.subList(limit - 1, rows.size)))
        }
    }

    // Play from the first page with automatic continuation. Never enqueue just its visible rows.
    fun pagedStart(rows: List<QuickRow>): QuickSelection? {
        if (this is SongOptions || this is More || this is Later || this is Browse && cursor != null) return null
        return rows.firstOrNull()?.selection?.takeIf {
            it.index == 0 && it.next != null && it.station == null && !it.downloaded
        }
    }

    // Adding an entire collection to an existing queue needs all the tracks up front.
    fun completeTracks(rows: List<QuickRow>): List<Track> {
        if (this is SongOptions || this is More || this is Later || this is Browse && cursor != null) return emptyList()
        // A mix may start with a whole window of samples. More owns the rest of the same snapshot.
        val row = rows.firstOrNull { it.sample == null } ?: return emptyList()
        val first = row.selection ?: (row.folder as? More)?.remaining?.firstNotNullOfOrNull { it.selection }
            ?: return emptyList()
        if (first.index != 0 || first.next != null || first.station != null || first.tracks.size < 2) return emptyList()
        if (rows.any { it.folder != null && it.folder !is More }) return emptyList()
        return first.tracks
    }

    private fun QuickRow.isServerOnly(): Boolean {
        if (sample != null) return true
        return when (val route = folder) {
            is Credits, is SoundMix, is Matches, is ArtistReleases, is ArtistAlbum,
            is Chart, is GenrePicks, is ListeningGroups, is Members, is PlaylistChoices,
            is Suggestions, is ByEar, is EarSeeds, is NextPick, is Arrivals, is Arrival,
            is Replay, is Recommendation, is LibrarySongs, is Discover, is Board, is Later, is Catalog -> true
            is Shelf -> route.shelf !in offlineShelves
            is Browse -> route.source.destination == Destination.Discover ||
                route.source.detail?.kind == Kind.Radio ||
                route.source.detail?.kind == Kind.Similar ||
                route.source.artistSection == ArtistSection.Related
            is Group -> route.entries.isNotEmpty() && route.entries.all { it.isServerOnly() }
            is More -> route.remaining.isNotEmpty() && route.remaining.all { it.isServerOnly() }
            else -> false
        }
    }

    private suspend fun offlineBrowse(source: BrowseSource, saved: DownloadedLibrary, layout: HomeLayout,
                                      smartMatches: Map<String, List<String>>): List<QuickRow> {
        if (source.section != null) {
            val filtered = saved.filtered(source.section) ?: return emptyList()
            return filtered.grouped?.let { collections(it.picks, downloaded = true) }
                ?: songs(filtered.songs(), downloaded = true)
        }
        if (source.historyShelf != null) {
            return when (source.historyShelf) {
                HomeShelf.Listens -> songs(saved.recentPlays, downloaded = true)
                HomeShelf.Played -> {
                    val order = saved.recentPlays.map { it.albumId }.filter { it.isNotEmpty() }.distinct()
                    if (order.isEmpty()) emptyList() else {
                        val groups = saved.contents(LibraryBlock.Albums).picks.associateBy { it.tracks.first().albumId }
                        collections(order.mapNotNull(groups::get), downloaded = true)
                    }
                }
                else -> emptyList()
            }
        }
        val pin = source.detail
        if (pin != null) {
            return when (pin.kind) {
                Kind.Track -> songs(listOfNotNull(saved.byID[pin.id]), downloaded = true)
                Kind.Album -> {
                    val rawId = pin.id.removePrefix("id:")
                    val tracks = saved.saved.filter { track ->
                        track.albumId == rawId || (track.albumId.isEmpty() && run {
                            val artist = track.albumArtistName?.takeIf { it.isNotBlank() } ?: track.artist
                            "name:${artist.length}:$artist${track.album}" == pin.id || track.album == pin.title
                        })
                    }.sortedWith(saved.albumOrder)
                    songs(tracks, downloaded = true)
                }
                Kind.CatalogAlbum -> songs(saved.saved.filter { it.seed?.album.equals(pin.id, true) }.sortedWith(saved.albumOrder), downloaded = true)
                Kind.CatalogArtist -> songs(saved.saved.filter { it.seed?.artist.equals(pin.id, true) }.sortedWith(saved.sequence), downloaded = true)
                Kind.Artist -> {
                    if (source.artistSection == ArtistSection.Related) return emptyList()
                    val rawId = pin.id.removePrefix("id:")
                    val memberTracks = DownloadCollection.from(pin)?.key?.let { saved.index?.members?.get(it) }
                        ?.filterNot { saved.index?.excludes(it) == true }?.mapNotNull(saved.byID::get)
                    val tracks = memberTracks ?: saved.artistPage(ArtistScope.All).picks.find {
                        it.pin.id == pin.id || it.pin.id == "id:$rawId" || it.pin.id.removePrefix("id:") == rawId
                    }?.tracks ?: saved.saved.filter { it.artistId == rawId || it.albumArtistId == rawId }.sortedWith(saved.sequence)
                    when (source.artistSection) {
                        ArtistSection.Albums -> collections(offlineAlbumGroups(tracks, saved, pin.title), downloaded = true)
                        ArtistSection.Appearances -> {
                            val appearances = tracks.filter { track ->
                                if (track.albumArtistId != null && rawId.isNotEmpty()) track.albumArtistId != rawId && track.artistId == rawId
                                else track.albumArtistName?.let { !track.artist.equals(it, ignoreCase = true) } == true
                            }
                            collections(offlineAlbumGroups(appearances, saved, pin.title), downloaded = true)
                        }
                        ArtistSection.Favorites -> songs(tracks.filter { saved.feedback[it.id, FeedbackField.Favorite]?.value == 1 }, downloaded = true)
                        ArtistSection.Rated -> songs(tracks.filter { (saved.feedback[it.id, FeedbackField.Rating]?.value ?: 0) >= 1 }, downloaded = true)
                        else -> songs(tracks, downloaded = true)
                    }
                }
                Kind.Genre -> songs(saved.saved.filter { it.seed?.genre.equals(pin.id, true) }.sortedWith(saved.sequence), downloaded = true)
                Kind.Playlist, Kind.Smart, Kind.LocalSmart ->
                    songs(offlinePlaylists(saved, layout, smartMatches).picks.find { it.pin.key == pin.key }?.tracks.orEmpty(), downloaded = true)
                Kind.CustomMix ->
                    songs(layout.mixes.find { it.id == pin.id }?.let { DownloadedMixIndex(saved.byID).songs(it) }.orEmpty(), downloaded = true)
                Kind.Mix -> songs(pin.lastBatch.mapNotNull(saved.byID::get), downloaded = true)
                Kind.Radio, Kind.Similar -> emptyList()
            }
        }
        val term = if (source.searchable) source.query.trim() else ""
        val folded = DownloadSearch.fold(term)
        return when (source.destination) {
            Destination.All -> {
                val hits = DownloadSearch.build(saved, offlinePlaylists(saved, layout, smartMatches)).results(term)
                val picks = listOf(LibraryBlock.Artists, LibraryBlock.Albums, LibraryBlock.Genres, LibraryBlock.Playlists)
                    .flatMap { hits[it]?.picks.orEmpty() }
                collections(picks, downloaded = true) + songs(hits[LibraryBlock.Tracks]?.songs.orEmpty(), downloaded = true)
            }
            Destination.Tracks -> {
                val tracks = if (source.rules.count > 0 && source.playlistRules.canEvaluateSaved()) {
                    source.playlistRules.savedIDs(saved.saved, saved.feedback, term, favoritesOnly = false, checkMissing = false) { false }
                        .mapNotNull(saved.byID::get)
                } else saved.saved.filter(DownloadSearch.matchesSong(term)).sortedBy { it.title.lowercase() }
                songs(tracks, downloaded = true)
            }
            Destination.Favorites -> {
                val tracks = if (source.rules.count > 0 && source.playlistRules.canEvaluateSaved()) {
                    source.playlistRules.savedIDs(saved.saved, saved.feedback, term, favoritesOnly = true, checkMissing = false) { false }
                        .mapNotNull(saved.byID::get)
                } else saved.contents(LibraryBlock.Favorites).songs.filter(DownloadSearch.matchesSong(term))
                songs(tracks, downloaded = true)
            }
            Destination.Albums -> {
                val hits = DownloadSearch.build(saved).results(term, LibraryBlock.Albums)[LibraryBlock.Albums]?.picks.orEmpty()
                collections(hits, downloaded = true)
            }
            Destination.Added -> {
                val picks = saved.contents(LibraryBlock.Added).picks.filter {
                    folded.isEmpty() || DownloadSearch.fold(it.pin.title).contains(folded) || DownloadSearch.fold(it.pin.detail).contains(folded)
                }
                collections(picks, downloaded = true)
            }
            Destination.Artists -> {
                val picks = saved.artistPage(source.artistScope).picks.filter {
                    folded.isEmpty() || DownloadSearch.fold(it.pin.title).contains(folded)
                }
                collections(picks, downloaded = true)
            }
            Destination.Genres -> {
                val hits = DownloadSearch.build(saved).results(term, LibraryBlock.Genres)[LibraryBlock.Genres]?.picks.orEmpty()
                collections(hits, downloaded = true)
            }
            Destination.Playlists -> {
                val picks = offlinePlaylists(saved, layout, smartMatches).picks.filter {
                    folded.isEmpty() || DownloadSearch.fold(it.pin.title).contains(folded)
                }
                collections(picks, downloaded = true)
            }
            Destination.Home -> songs(saved.saved.filter { it.dateAdded != null }.sortedByDescending { it.dateAdded }, downloaded = true)
            Destination.Discover, Destination.Library, Destination.Queue, Destination.Downloads -> emptyList()
        }
    }

    private fun offlineShelf(shelf: HomeShelf, saved: DownloadedLibrary, layout: HomeLayout,
                             smartMatches: Map<String, List<String>>): List<QuickRow> = when (shelf) {
        HomeShelf.Shuffle -> songs(saved.saved.shuffled(), downloaded = true)
        HomeShelf.Tracks -> songs(saved.contents(LibraryBlock.Tracks).songs, downloaded = true)
        HomeShelf.Favorites -> songs(saved.contents(LibraryBlock.Favorites).songs, downloaded = true)
        HomeShelf.Rated -> songs(saved.saved.filter { (saved.feedback[it.id, FeedbackField.Rating]?.value ?: 0) >= 4 }
            .sortedBy { it.title.lowercase() }, downloaded = true)
        HomeShelf.Listens -> songs(saved.recentPlays, downloaded = true)
        HomeShelf.Played -> {
            val order = saved.recentPlays.map { it.albumId }.filter { it.isNotEmpty() }.distinct()
            if (order.isEmpty()) emptyList() else {
                val groups = saved.contents(LibraryBlock.Albums).picks.associateBy { it.tracks.first().albumId }
                collections(order.mapNotNull(groups::get), downloaded = true)
            }
        }
        HomeShelf.LibraryAlbums -> collections(saved.contents(LibraryBlock.Albums).picks, downloaded = true)
        HomeShelf.LibraryArtists -> collections(saved.contents(LibraryBlock.Artists).picks, downloaded = true)
        HomeShelf.Genres, HomeShelf.LibraryGenres -> collections(saved.contents(LibraryBlock.Genres).picks, downloaded = true)
        HomeShelf.Added -> collections(saved.contents(LibraryBlock.Added).picks, downloaded = true)
        HomeShelf.Playlists -> collections(saved.contents(LibraryBlock.Playlists).picks.filter { it.pin.kind == Kind.Playlist }, downloaded = true)
        HomeShelf.Smart -> {
            val device = layout.smart.mapNotNull { list ->
                saved.deviceTracks(list, smartMatches[list.id].orEmpty()).takeIf { it.isNotEmpty() }
                    ?.let { Pick(list.pin, HomeShelf.Smart.title, it) }
            }
            val synced = saved.contents(LibraryBlock.Playlists).picks.filter { it.pin.kind == Kind.Smart }
            collections(device + synced, downloaded = true)
        }
        HomeShelf.SavedMixes -> {
            val mixIndex = DownloadedMixIndex(saved.byID)
            val mixes = layout.mixes.mapNotNull { mix ->
                mixIndex.songs(mix).takeIf { it.isNotEmpty() }?.let { Pick(mix.pin, HomeShelf.SavedMixes.title, it) }
            }
            collections(mixes, downloaded = true)
        }
        else -> emptyList()
    }

    suspend fun load(session: DroppedNeedle.Session, layout: HomeLayout, downloads: DownloadedLibrary? = null,
                     limit: Int = 41, discover: DiscoverLayout = DiscoverLayout(),
                     filters: List<FilteredSection> = emptyList(), displays: Map<String, ShelfDisplay> = emptyMap(),
                     playing: Track? = null, libraryLayout: LibraryLayout? = null,
                     includeSamples: Boolean = false,
                     smartMatches: Map<String, List<String>> = emptyMap()): List<QuickRow> {
        return read(session, layout, downloads, limit, discover, filters, displays, playing, libraryLayout, includeSamples,
            smartMatches = smartMatches).rows
    }

    suspend fun read(session: DroppedNeedle.Session, layout: HomeLayout, downloads: DownloadedLibrary? = null,
                     limit: Int = 41, discover: DiscoverLayout = DiscoverLayout(),
                     filters: List<FilteredSection> = emptyList(), displays: Map<String, ShelfDisplay> = emptyMap(),
                     playing: Track? = null, libraryLayout: LibraryLayout? = null,
                     includeSamples: Boolean = false, language: AppLanguage = AppLanguage.en,
                     smartMatches: Map<String, List<String>> = emptyMap()): QuickRead {
        var picks = emptyList<Pick>()
        var opened: Pin? = null
        var mix: DailyMix? = null
        if (session.offlineOnly) {
            val saved = downloads ?: return when (this) {
                is Songs -> QuickRead(window(songs(tracks, downloaded = downloaded), limit))
                is More -> QuickRead(window(remaining.filterNot { it.isServerOnly() }, limit))
                is Group -> QuickRead(window(entries.filterNot { it.isServerOnly() }, limit))
                is SongOptions -> {
                    val song = choice.song
                    QuickRead(window((listOf(QuickRow("Play from here", song.artist, selection = choice, homePin = song.pin())) +
                        songRows(song)).filterNot { it.isServerOnly() }, limit))
                }
                is CollectionOptions -> QuickRead(window(collectionOptions(pin, false).filterNot { it.isServerOnly() }, limit))
                Lists -> QuickRead(window(folders(buildList {
                    add(Browse("Saved playlists", BrowseSource(Destination.Playlists)))
                    add(Shelf(HomeShelf.Smart))
                    if (layout.mixes.isNotEmpty()) add(Shelf(HomeShelf.SavedMixes))
                }), limit))
                else -> QuickRead()
            }
            when (this) {
                Library -> return Files().read(session, layout, saved, limit, smartMatches = smartMatches)
                Discover, is Board, is Panel, is ListeningGroups, is Members, is PlaylistChoices, is Suggestions,
                is ByEar, is EarSeeds, is SoundMix, is Matches, is ArtistReleases, is ArtistAlbum, is Chart,
                is GenrePicks, is Credits, is LibrarySongs, is Recommendation, is NextPick, is Arrivals, is Arrival,
                is Replay, is Later, Queue -> return QuickRead()
                Lists -> return QuickRead(window(folders(buildList {
                    add(Browse("Saved playlists", BrowseSource(Destination.Playlists)))
                    add(Shelf(HomeShelf.Smart))
                    if (layout.mixes.isNotEmpty()) add(Shelf(HomeShelf.SavedMixes))
                }), limit))
                Pins -> return QuickRead(offlinePinRows(saved, layout, displays, filters, smartMatches, 0, limit))
                is PinWindow -> return QuickRead(offlinePinRows(saved, layout, displays, filters, smartMatches, offset, limit))
                is Shelf -> return QuickRead(window(offlineShelf(shelf, saved, layout, smartMatches), limit))
                is Search -> {
                    val query = requireNotNull(searchTerm(term))
                    require(block in searchBlocks)
                    val rows = when (block) {
                        LibraryBlock.Tracks -> songs(saved.saved.filter(DownloadSearch.matchesSong(query)), downloaded = true)
                        LibraryBlock.Favorites -> songs(saved.contents(LibraryBlock.Favorites).songs.filter(DownloadSearch.matchesSong(query)), downloaded = true)
                        LibraryBlock.Playlists -> {
                            val hits = DownloadSearch.build(saved, offlinePlaylists(saved, layout, smartMatches)).results(query, block)[block]?.picks.orEmpty()
                            collections(hits, downloaded = true)
                        }
                        else -> {
                            val hits = DownloadSearch.build(saved).results(query, block)[block]?.picks.orEmpty()
                            collections(hits, downloaded = true)
                        }
                    }
                    return QuickRead(window(rows, limit))
                }
                is Browse -> return QuickRead(window(offlineBrowse(source, saved, layout, smartMatches), limit))
                is Catalog -> {
                    if (!includeSamples) return QuickRead()
                    val hits = offlineCatalogSearch(term, saved, page, layout.smart, smartMatches)
                    hits.notice?.let { throw QuickMenuNotice(it) }
                    val playlists = offlinePlaylists(saved, layout, smartMatches)
                    val searchHits = DownloadSearch.build(saved, playlists).results(term)
                    val pickByKey = searchHits.values.flatMap { it.picks }.associateBy {
                        val p = it.pin
                        val normalized = if ((p.kind == Kind.Album || p.kind == Kind.Artist) && p.id.startsWith("id:"))
                            p.copy(id = p.id.removePrefix("id:")) else p
                        normalized.key
                    }
                    val folderRows = collections(hits.collections.mapNotNull { pickByKey[it.key] }, downloaded = true)
                    return QuickRead(window(folderRows + songs(hits.local, downloaded = true), limit))
                }
                is Group -> return QuickRead(window(entries.filterNot { it.isServerOnly() }, limit))
                is More -> return QuickRead(window(remaining.filterNot { it.isServerOnly() }, limit))
                is SongOptions -> {
                    val song = choice.song
                    return QuickRead(window((listOf(QuickRow("Play from here", song.artist, selection = choice, homePin = song.pin())) +
                        songRows(song)).filterNot { it.isServerOnly() }, limit))
                }
                is CollectionOptions -> return QuickRead(window(collectionOptions(pin, false).filterNot { it.isServerOnly() }, limit))
                is Files, is Songs -> Unit
            }
        }
        suspend fun browse(source: BrowseSource, cursor: String? = null): List<QuickRow> {
            val page = source.load(session, layout, cursor)
            if (source.destination == Destination.All) {
                // Keep albums and artists browsable. Only the song bucket belongs in playback.
                return collections(page.picks) + songs(page.page?.tracks.orEmpty())
            }
            if (includeSamples) page.page?.mix?.let {
                opened = page.page.dailyMix
                mix = it
                return mixRows(it)
            }
            val radio = source.detail?.takeIf { it.kind == Kind.Radio }?.let(::Station)
            val next = source.continuation(page.next, page.page?.extent)
            val rows = page.page?.let { songs(it.tracks, next, radio) } ?: collections(page.picks)
            // Release and collection cursors still belong to Browse, never the track queue.
            if (next != null && page.page != null && radio == null)
                return rows + QuickRow("More", folder = Later(title, next, page.page.tracks))
            if (page.next == null || page.next == cursor || (rows.isEmpty() && source.artistSection != ArtistSection.Appearances)) return rows
            return rows + QuickRow("More", folder = Browse(title, source, page.next))
        }
        val rows = when (this) {
            Library -> if (libraryLayout != null) remoteLibrary(libraryLayout, filters) else folders(buildList {
                val home = homeRows(layout, filters, displays, includeFallback = false)
                if (home.any { it.folder !== Pins }) add(Group("Home", home, CarIcon.Home))
                add(Pins)
                addAll(recent.map(::Shelf))
                add(Discover)
                addAll(library.map { Browse(it.title, BrowseSource(requireNotNull(it.destination))) })
                addAll(listOf(Lists, Shelf(HomeShelf.Favorites), Shelf(HomeShelf.Rated), Shelf(HomeShelf.Shuffle),
                    Shelf(HomeShelf.Mixes), Shelf(HomeShelf.Stations)))
                if (downloads != null) add(Files())
            })
            Discover -> folders(buildList {
                add(Board(discover))
                add(Shelf(HomeShelf.Mixes))
                add(Shelf(HomeShelf.Stations))
                if (includeSamples && !session.offlineOnly) add(Panel("Weekly picks", Screen.WeeklyPicks))
                add(Arrivals())
                addAll((discovery + listOf(HomeShelf.Top, HomeShelf.Popular, HomeShelf.Trending)).map(::Shelf))
            })
            is Board -> {
                // A layout with just chart or weekly shortcuts needs no Discover document.
                var unavailable = false
                val page = if (order.sections.none { it.preview == null }) BrowsePage() else try {
                    BrowseSource(Destination.Discover).load(session, layout, includeDeck = DiscoverBlock.Deck in order.sections,
                        includeLounge = DiscoverBlock.Lounge in order.sections)
                } catch (e: CancellationException) { throw e }
                  catch (e: SessionExpired) { throw e }
                  catch (e: Exception) {
                    coroutineContext.ensureActive()
                    // A failed retry must keep the previous board available via Back.
                    if (!includeSamples || replace || session.offlineOnly) throw e
                    unavailable = true
                    BrowsePage()
                }
                picks = page.picks
                val inline = order.sections.mapNotNull { it.preview }.toSet()
                val shortcuts = order.shortcuts.mapNotNull { block ->
                    val heading = order.titles[block]
                    val link = when (block) {
                        DiscoverBlock.Taste -> preview(HomeShelf.Taste, null, includeSamples, heading)
                        DiscoverBlock.Year -> if (includeSamples) Panel(heading ?: block.title, Screen.Year) else null
                        DiscoverBlock.Settings -> if (includeSamples) Panel(heading ?: block.title, Screen.WeeklySettings) else null
                        DiscoverBlock.Requests -> preview(HomeShelf.Requests, null, includeSamples, heading)
                        DiscoverBlock.Playlist -> PlaylistChoices(heading ?: HomeShelf.ForPlaylist.title)
                        DiscoverBlock.Charts -> chartMenu(includeSamples, heading ?: DiscoverBlock.Charts.title)
                        DiscoverBlock.ByEar -> ByEar(page.soundSeed, heading ?: HomeShelf.ByEar.title)
                        else -> HomeShelf.entries.firstOrNull { it.key == block.key && it.weekly != null && it !in inline }
                            ?.let { preview(it, null, heading = heading) }
                    }
                    link?.let { QuickRow(it.title, folder = it) }
                }
                val sections = order.rows(page.picks, page.guides, onDemand = true).mapNotNull { row ->
                    if (row.block == DiscoverBlock.Anniversaries && row.rows.isEmpty())
                        return@mapNotNull QuickRow(row.title, folder = Shelf(HomeShelf.Anniversaries, row.title))
                    val link = row.block.preview?.let { preview(it, order.displays[row.block], includeSamples, order.titles[row.block]) }
                    if (link != null) QuickRow(link.title, folder = link)
                    else group(row.title, collections(row.rows, includeSamples = includeSamples) + recommendations(row.guides.flatMap { it.items }, includeSamples))
                }
                val notice = if (unavailable) "Couldn’t load recommendations."
                    else if (includeSamples) page.progress?.notice(order, sections.isEmpty()) else null
                val retry = notice?.let {
                    QuickRow(if (unavailable) "Retry recommendations" else "Check again", it, Board(order, replace = true))
                }
                shortcuts + listOfNotNull(retry) + sections
            }
            is Panel -> emptyList()
            is ListeningGroups -> {
                val taste = session.discoverTaste()
                val groups = taste.groups.filter { it.artists.isNotEmpty() }.map { group ->
                    QuickRow(group.name, group.shareLabel, Members(group))
                }
                if (groups.isEmpty() && taste.updating) throw QuickMenuNotice("DroppedNeedle is updating your taste.")
                groups
            }
            is Members -> group.artists.map { artist ->
                // A taste MBID can open radio or charts, but it is not a local artist ID.
                val catalog = CatalogArtist(artist.id, artist.name, "", null)
                QuickRow(artist.name, artist.listeningSummary, artistMenu(catalog))
            }
            is PlaylistChoices -> session.playlistSeeds().map { seed ->
                QuickRow(seed.title, seed.category, Suggestions(seed))
            }
            is Suggestions -> recommendations(session.suggestionsFor(seed).items, includeSamples)
            is ByEar -> buildList {
                fun offer(label: String, song: Track?) {
                    if (song == null || song.id.isBlank() || song.title.isBlank()) return
                    add(QuickRow(label, listOf(song.title, song.artist).filter(String::isNotBlank).joinToString(" · "), Matches(song), mixSeed = song.takeIf { includeSamples }))
                }
                offer("Now playing", playing)
                if (seed?.id != playing?.id) offer("Discover pick", seed)
                addAll(folders(listOf(EarSeeds(true), EarSeeds(false))))
            }
            is EarSeeds -> {
                val page = session.tracks(favorites, cursor, recent = !favorites)
                val candidates = page.tracks.map { QuickRow(it.title, it.artist, Matches(it), mixSeed = it.takeIf { includeSamples }) }
                if (page.next == null || page.next == cursor || candidates.isEmpty()) candidates
                else candidates + QuickRow("More", folder = EarSeeds(favorites, page.next))
            }
            is SoundMix -> {
                // Opening the preview never changes playback. The first row starts the
                // continuous station. Any later row starts it at that exact occurrence.
                val station = Station(pattern, seed)
                val matches = station.next(session, emptyList())
                if (matches.isEmpty()) return QuickRead()
                val batch = listOf(seed) + matches
                val start = QuickSelection(batch, 0, null, station, false)
                listOf(QuickRow("Start mix", seed.title + " · " + seed.artist, selection = start)) +
                    songs(batch, station = station, start = 1)
            }
            is Matches -> {
                val matches = session.soundMatches(seed.id, place = seed.membership)
                val tracks = matches.map { it.track }
                matches.mapIndexed { index, match ->
                    val detail = listOf(match.track.artist, match.closeness(language)) + match.tags.take(2)
                    QuickRow(match.track.title.ifBlank { "Untitled song" }, detail.filter(String::isNotBlank).joinToString(" · "),
                        selection = QuickSelection(tracks, index, null, null, false), homePin = match.track.pin().takeIf { it.title.isNotBlank() }, offerExplore = true)
                }
            }
            is ArtistReleases -> releaseRows(session.artistPage(artist, section, offset), artist, section)
            is ArtistAlbum -> browse(BrowseSource(Destination.Library, detail = session.libraryAlbum(entry)))
            is Chart -> {
                val page = session.explore(section, period, offset)
                if (section == ExploreSection.Concerts && page.items.isEmpty() && page.notice.isNotEmpty())
                    throw QuickMenuNotice(page.notice)
                val matches = recommendations(page.items, includeSamples)
                if (page.next == null) matches else matches + QuickRow("More", folder = Chart(section, period, title, page.next))
            }
            is SongOptions -> {
                val song = choice.song
                listOf(QuickRow("Play from here", song.artist, selection = choice, homePin = song.pin())) + songRows(song)
            }
            is CollectionOptions -> collectionOptions(pin, includeSamples && !session.offlineOnly)
            is GenrePicks -> {
                if (!includeSamples || session.offlineOnly) return QuickRead()
                val page = session.genrePage(genre, offset)
                val owned = requireNotNull(page.genreLibraryCount)
                val (albums, artists) = page.items.drop(owned).partition { it.album != null }
                listOfNotNull(
                    group("In your library", recommendations(page.items.take(owned), true)),
                    group("Popular albums", recommendations(albums, true)),
                    group("Popular artists", recommendations(artists, true)),
                    page.next?.let { QuickRow("More", genre.title, GenrePicks(genre, it)) }
                )
            }
            is Group -> entries
            is Credits -> {
                val match = LibraryDetails.batches(listOf(song)).single().resolve(session)[song.id]
                if (match == null) emptyList() else songRows(match, creditsOnly = true)
            }
            is LibrarySongs -> songs(batch.resolve(session))
            is Recommendation -> {
                val album = item.album
                if (album != null) browse(BrowseSource(Destination.Library, detail = session.libraryAlbum(album)))
                else {
                    val match = session.guideTrack(item)
                    if (match == null && includeSamples) listOfNotNull(item.previewRow()) else songs(listOfNotNull(match))
                }
            }
            Lists -> folders(buildList {
                add(Browse("Saved playlists", BrowseSource(Destination.Playlists)))
                add(Shelf(HomeShelf.Smart))
                if (layout.mixes.isNotEmpty()) add(Shelf(HomeShelf.SavedMixes))
                add(Shelf(HomeShelf.Mixes))
            })
            Pins -> if (includeSamples) pinRows(layout.pins, 0, limit) else collections(layout.pins.map { Pick(it, title) })
            is PinWindow -> pinRows(layout.pins, offset, limit)
            is NextPick -> {
                // A phone may have answered the teaser while TV was open. Never resolve by row number.
                val board = session.homePicks(listOf(HomeShelf.NextPick), layout)
                if (board.unavailable.isNotEmpty()) throw IOException("Section unavailable")
                val teaser = board.previews[HomeShelf.NextPick]?.cards?.singleOrNull()?.weekly ?: return QuickRead()
                val current = session.weekly(WeeklyTab.Week).selected(teaser).albums.singleOrNull() ?: return QuickRead()
                if (current.state.isNotEmpty() && current.state != "open") return QuickRead()
                listOfNotNull(weeklyRow(current, includeSamples))
            }
            is Arrivals -> {
                val page = session.weekly(tab, cursor)
                val ready = page.albums.mapNotNull { weeklyRow(it, includeSamples) }
                if (page.next == null) ready else ready + QuickRow("More", folder = Arrivals(tab, page.next, title))
            }
            is Arrival -> browse(BrowseSource(Destination.Discover, detail = session.weeklyPin(album)))
            is Replay -> {
                // History does not provide playable file IDs. Resolve only the selected row.
                if (listen.isAlbum) {
                    val album = session.listenAlbum(listen) ?: return QuickRead()
                    browse(BrowseSource(Destination.Library, detail = album))
                } else songs(listOfNotNull(session.findListen(listen).track))
            }
            is Shelf -> {
                require(shelf in supported || shelf == HomeShelf.Loved)
                val board = session.homePicks(listOf(shelf), layout)
                if (board.unavailable.isNotEmpty() && board.picks.isEmpty()) throw IOException("Section unavailable")
                picks = board.picks
                val history = board.history ?: board.albumHistory
                if (history != null) {
                    val choices = history.listens.filter { it.canResolve }
                        .map { listen ->
                            val key = listen.albumID?.let { "album:$it" } ?: listen.tile
                            QuickRow(listen.title, listen.detail, Replay(listen), art = CollectionArt(listOfNotNull(key)))
                        }
                    return QuickRead(window(choices, limit))
                }
                val tracks = board.songs(shelf)
                if (tracks.isNotEmpty()) {
                    val next = board.continuation(shelf)
                    val rows = songs(tracks, next)
                    if (next == null) rows else rows + QuickRow("More", folder = Later(title, next, tracks))
                } else {
                    val guides = board.guides(shelf)
                    if (guides.size > 1) guides.mapNotNull { group(it.title, recommendations(it.items, includeSamples)) }
                    else collections(board.picks, includeSamples = includeSamples) + recommendations(guides.flatMap { it.items }, includeSamples)
                }
            }
            is Later -> {
                // Show only the new rows, but Previous and Play from here need the entire list.
                val page = next.upcomingPage({ previous }) { it.load(session) }
                val tracks = previous + page.additions
                val rows = songs(tracks, page.next, start = previous.size)
                val more = page.next
                if (more == null) rows else rows + QuickRow("More", folder = Later(title, more, tracks))
            }
            is Queue -> emptyList()
            is Files -> {
                val saved = downloads ?: return QuickRead()
                if (block == null) {
                    val history = if (saved.recentPlays.isEmpty()) emptyList() else listOf(LibraryBlock.Played)
                    folders((history + listOf(LibraryBlock.Favorites, LibraryBlock.Playlists) + library).map { Files(it) })
                }
                else {
                    val page = if (block == LibraryBlock.Playlists) offlinePlaylists(saved, layout, smartMatches) else saved.contents(block)
                    if (block == LibraryBlock.Tracks || block == LibraryBlock.Favorites || block == LibraryBlock.Played)
                        songs(page.picks.mapNotNull { it.pin.directTrack }, downloaded = true)
                    else collections(page.picks, downloaded = true)
                }
            }
            is Songs -> songs(tracks, downloaded = downloaded)
            is Browse -> browse(source, cursor)
            is More -> remaining
            is Catalog -> if (includeSamples && !session.offlineOnly) catalogRows(session.catalogSearch(term, page), term)
                else emptyList()
            is Search -> {
                val query = requireNotNull(searchTerm(term))
                require(block in searchBlocks)
                browse(BrowseSource(requireNotNull(block.destination), query = query, artistScope = ArtistScope.All))
            }
        }
        return QuickRead(window(rows, limit), picks, opened, mix)
    }

    private class Later(title: String, val next: Continuation, val previous: List<Track>) : QuickMusic(title)
}
