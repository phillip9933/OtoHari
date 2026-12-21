package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONArray
import org.json.JSONObject

/** A reordered shelf may repeat a page. Apply the same bounded skip as playback. */
suspend fun Continuation.loadShelfPage(session: DroppedNeedle.Session, visible: List<Track>): TrackPage {
    var counts = emptyMap<String, Long>()
    val result = upcomingPage({ visible }) { request ->
        request.load(session).also { counts = it.serverPlays }
    }
    val ids = result.additions.mapTo(hashSetOf()) { it.id }
    return TrackPage(result.additions, result.next?.cursor, serverPlays = counts.filterKeys { it in ids }, extent = result.fetched)
}

/** Optional rows between pins and recent tracks. Persist stable keys, never response payloads. */
enum class HomeShelf(val key: String, val title: String, internal val endpoint: String = "home",
                     val weekly: WeeklyTab? = null, val explore: ExploreSection? = null) {
    Mixes("daily_mixes", "Daily mixes", "discover"),
    Stations("radio_sections", "Radio stations", "discover"),
    Playlists("playlists", "Playlists", "playlists"),
    Smart("smart_playlists", "Smart playlists", "smart"),
    SavedMixes("saved_mixes", "Saved mixes", "saved"),
    Top("your_top_albums", "Your top albums"),
    Popular("popular_albums", "Popular albums"),
    Trending("trending_artists", "Trending artists"),
    // DN's historical favorite_artists key carries loved tracks on current servers.
    Artists("favorite_artists", "Your favorites"),
    Loved("stated_artists", "Artists you love", "stated"),
    Genres("genre_list", "Genres"),
    LibraryGenres("library_genres", "Library genres", "library/genres"),
    Favorites("favorite_tracks", "Favorite songs", "favorites"),
    Rated("rated_tracks", "Four stars and up", "rated"),
    Shuffle("shuffle_tracks", "Library shuffle", "shuffle"),
    Played("recently_played", "Recently played albums"),
    Added("recently_added", "Recently added albums"),
    LibraryArtists("library_artists", "Library artists"),
    LibraryAlbums("library_albums", "Library albums"),
    Latest("latest_releases", "Latest releases"),
    Anniversaries("anniversaries", "Anniversaries"),
    NewReleases("new_from_your_artists", "New from your artists", "discover"),
    Rediscover("played_a_lot", "Rediscover", "discover"),
    NeverPlayed("never_played", "Never played", "discover"),
    Highlights("discover_highlights", "Discover highlights", "discover"),
    NextPick("discover_preview", "Next Discover pick", weekly = WeeklyTab.Week),
    Week("weekly_set", "This week", "week", weekly = WeeklyTab.Week),
    Further("further", "Dig further", "further", weekly = WeeklyTab.Further),
    Later("later", "Later", "later", weekly = WeeklyTab.Later),
    Past("past_weeks", "Past weeks", "past", weekly = WeeklyTab.Past),
    Kept("kept_picks", "Kept picks", "kept", weekly = WeeklyTab.Kept),
    Following("following", "Followed artists", "following", explore = ExploreSection.Following),
    FollowedReleases("releases", "Releases from followed artists", "releases", explore = ExploreSection.Releases),
    Concerts("concerts", "Upcoming concerts", "concerts", explore = ExploreSection.Concerts),
    Tracks("library_tracks", "Library tracks", "tracks"),
    Listens("recent_listens", "Recently played tracks"),
    PopularMonth("popular_month", "Popular albums by period", "popular_month", explore = ExploreSection.Popular),
    TrendingMonth("trending_month", "Trending artists by period", "trending_month", explore = ExploreSection.Trending),
    TopMonth("top_month", "Your top albums by period", "top_month", explore = ExploreSection.Top),
    Exploration("weekly_exploration", "Weekly exploration", "discover"),
    Gaps("gaps_in_your_artists", "Gaps in artists you collect", "discover"),
    Deck("discover_queue", "Discover queue", "discover"),
    Fresh("fresh_releases", "Fresh releases", "discover"),
    NewFollowed("new_from_followed", "New from artists you follow", "discover"),
    TopPicks("top_picks", "Top picks for you", "discover"),
    Lounge("listeners_like_you", "Listening lounge", "discover"),
    Because("because_you_listen_to", "Because you listened", "discover"),
    MoreArtists("artists_you_might_like", "Artists you might like", "discover"),
    GenrePicks("popular_in_your_genres", "Popular in your genres", "discover"),
    Essentials("missing_essentials", "Missing essentials", "discover"),
    Unexplored("unexplored_genres", "Unexplored genres", "discover"),
    Worldwide("globally_trending", "Globally trending", "discover"),
    Scrobbles("lastfm_recent_scrobbles", "Recent scrobbles", "discover"),
    WeeklyArtists("lastfm_weekly_artist_chart", "Last.fm weekly artists", "discover"),
    WeeklyAlbums("lastfm_weekly_album_chart", "Last.fm weekly albums", "discover"),
    ByEar("sound_bench", "By ear", "shortcut"),
    Taste("taste", "Your taste", "shortcut"),
    ForPlaylist("playlist_discovery", "For a playlist", "shortcut"),
    Requests("requests", "Requests", "shortcut"),
    Told("told", "What you told Discover", "told"),
    Groups("taste_groups", "Listening groups", "taste_groups");

    // Collection previews are bounded by DN. Opening the heading uses the paged library.
    val isHistory get() = this == Listens || this == Played
    val canDeferPreview get() = discovery || libraryDestination != null || isHistory

    fun headingSource(scope: ArtistScope, preview: Boolean): BrowseSource? =
        if (isHistory && !preview) BrowseSource(Destination.Home, returnHome = true, historyShelf = this)
        else librarySource(scope, preview)

    val libraryDestination: Destination? get() = when (this) {
        Tracks, Rated -> Destination.Tracks
        Favorites -> Destination.Favorites
        LibraryAlbums -> Destination.Albums
        Added -> Destination.Added
        LibraryArtists -> Destination.Artists
        Playlists -> Destination.Playlists
        Genres, LibraryGenres -> Destination.Genres
        else -> null
    }
    val anchor get() = "browse:$key"
    fun librarySource(scope: ArtistScope = ArtistScope.Albums, preview: Boolean = false): BrowseSource? {
        val destination = libraryDestination ?: return null
        // Expanded song previews have their own Play, Shuffle and paging controls.
        // Only a heading-only song row needs a separate Library destination.
        if (preview && (destination == Destination.Tracks || destination == Destination.Favorites)) return null
        val filter = when (this) {
            Tracks -> TrackFilter(sort = TrackSort.Title)
            Rated -> TrackFilter(rating = 4, sort = TrackSort.Added, descending = true)
            else -> TrackFilter()
        }
        return BrowseSource(destination, artistScope = scope, filter = filter, returnHome = true)
    }

    val shortcut: DiscoverBlock? get() = if (endpoint == "shortcut") DiscoverBlock.entries.single { it.key == key } else null

    // Keep title as the stable grouping key for returned rows and focus.
    fun label(language: AppLanguage) = language[when (this) {
        Mixes -> InterfaceLabel.DiscoverDaily
        Stations -> InterfaceLabel.DiscoverRadio
        Playlists -> InterfaceLabel.NavPlaylists
        Smart -> InterfaceLabel.HomeSmart
        SavedMixes -> InterfaceLabel.HomeMixes
        Top -> InterfaceLabel.ExploreTop
        Popular -> InterfaceLabel.HomePopular
        Trending -> InterfaceLabel.ExploreTrending
        Artists -> InterfaceLabel.HomeArtists
        Loved -> InterfaceLabel.HomeLoved
        Genres -> InterfaceLabel.NavGenres
        LibraryGenres -> InterfaceLabel.HomeLibraryGenres
        Favorites -> InterfaceLabel.HomeFavorites
        Rated -> InterfaceLabel.HomeRated
        Shuffle -> InterfaceLabel.HomeShuffle
        Played -> InterfaceLabel.HomePlayed
        Added -> InterfaceLabel.HomeAdded
        LibraryArtists -> InterfaceLabel.HomeLibraryArtists
        LibraryAlbums -> InterfaceLabel.HomeLibraryAlbums
        Latest -> InterfaceLabel.HomeLatest
        Anniversaries -> InterfaceLabel.HomeAnniversaries
        NewReleases -> InterfaceLabel.NewFromArtists
        Rediscover -> InterfaceLabel.HomeRediscover
        NeverPlayed -> InterfaceLabel.HomeNeverPlayed
        Highlights -> InterfaceLabel.HomeHighlights
        NextPick -> InterfaceLabel.HomeNextPick
        Week -> InterfaceLabel.ThisWeek
        Further -> InterfaceLabel.DigFurther
        Later -> InterfaceLabel.Later
        Past -> InterfaceLabel.PastWeeks
        Kept -> InterfaceLabel.KeptPicks
        Following -> InterfaceLabel.DiscoverFollowing
        FollowedReleases -> InterfaceLabel.DiscoverReleases
        Concerts -> InterfaceLabel.DiscoverConcerts
        Tracks -> InterfaceLabel.ExploreGenreTracks
        Listens -> InterfaceLabel.HomeListens
        PopularMonth -> InterfaceLabel.HomePopularMonth
        TrendingMonth -> InterfaceLabel.HomeTrendingMonth
        TopMonth -> InterfaceLabel.HomeTopMonth
        Exploration -> InterfaceLabel.HomeExploration
        Gaps -> InterfaceLabel.DiscoverGaps
        Deck -> InterfaceLabel.HomeDeck
        Fresh -> InterfaceLabel.HomeFresh
        NewFollowed -> InterfaceLabel.HomeNewFollowed
        TopPicks -> InterfaceLabel.HomeTopPicks
        Lounge -> InterfaceLabel.HomeLounge
        Because -> InterfaceLabel.HomeBecause
        MoreArtists -> InterfaceLabel.HomeMoreArtists
        GenrePicks -> InterfaceLabel.HomeGenrePicks
        Essentials -> InterfaceLabel.HomeEssentials
        Unexplored -> InterfaceLabel.HomeUnexplored
        Worldwide -> InterfaceLabel.HomeWorldwide
        Scrobbles -> InterfaceLabel.HomeScrobbles
        WeeklyArtists -> InterfaceLabel.HomeWeeklyArtists
        WeeklyAlbums -> InterfaceLabel.HomeWeeklyAlbums
        ByEar -> InterfaceLabel.DiscoverByEar
        Taste -> InterfaceLabel.DiscoverTaste
        ForPlaylist -> InterfaceLabel.DiscoverPlaylist
        Requests -> InterfaceLabel.Requests
        Told -> InterfaceLabel.HomeTold
        Groups -> InterfaceLabel.HomeGroups
    }]

    fun titleFor(period: ChartPeriod, language: AppLanguage = AppLanguage.en): String {
        if (explore?.chart != true) return label(language)
        val heading = if (explore == ExploreSection.Popular) language[InterfaceLabel.HomePopular] else explore.label(language)
        return heading + " · " + period.label(language)
    }

    internal val catalog get() = this == Popular || this == Trending || this == Top || this == Artists || this == NewReleases
    val guidePreview get() = catalog || this == Loved || this in ShelfCategory.Recommendations.shelves
    val personal get() = this == Told || this == Groups
    val discovery get() = weekly != null || explore != null || personal

    internal fun matches(key: String) = when (this) {
        Rediscover, NeverPlayed -> key == "from_your_shelves" || key == "rediscover"
        NewReleases -> key == this.key || key == "fresh_releases" || key == "new_from_followed"
        else -> key == this.key
    }

    companion object {
        fun decode(value: String) = value.split(',').mapNotNull { id -> entries.find { it.key == id } }.distinct()
    }
}

/** Editor grouping does not affect the stored order or layout codes. */
enum class ShelfCategory(val title: String, val shelves: List<HomeShelf>) {
    Library("Library", listOf(
        HomeShelf.Tracks, HomeShelf.LibraryAlbums, HomeShelf.LibraryArtists, HomeShelf.LibraryGenres,
        HomeShelf.Added, HomeShelf.Played, HomeShelf.Listens)),
    Collections("Playlists & mixes", listOf(
        HomeShelf.Playlists, HomeShelf.Smart, HomeShelf.SavedMixes, HomeShelf.Mixes, HomeShelf.Stations)),
    Picks("Your music", listOf(
        HomeShelf.Favorites, HomeShelf.Rated, HomeShelf.Artists, HomeShelf.Loved, HomeShelf.Shuffle,
        HomeShelf.Rediscover, HomeShelf.NeverPlayed)),
    Discover("Discover", listOf(
        HomeShelf.Genres, HomeShelf.Highlights, HomeShelf.NextPick, HomeShelf.Week, HomeShelf.Further, HomeShelf.Later, HomeShelf.Past, HomeShelf.Kept,
        HomeShelf.NewReleases, HomeShelf.Latest, HomeShelf.Anniversaries,
        HomeShelf.ByEar, HomeShelf.Taste, HomeShelf.Groups, HomeShelf.Told, HomeShelf.ForPlaylist, HomeShelf.Requests)),
    Recommendations("Recommendations", listOf(
        HomeShelf.Exploration, HomeShelf.Gaps, HomeShelf.TopPicks, HomeShelf.Lounge,
        HomeShelf.Because, HomeShelf.MoreArtists, HomeShelf.GenrePicks, HomeShelf.Essentials,
        HomeShelf.Unexplored, HomeShelf.Worldwide, HomeShelf.Scrobbles, HomeShelf.WeeklyArtists,
        HomeShelf.WeeklyAlbums, HomeShelf.Fresh, HomeShelf.NewFollowed, HomeShelf.Deck)),
    Following("Following", listOf(
        HomeShelf.Following, HomeShelf.FollowedReleases, HomeShelf.Concerts)),
    Charts("Charts", listOf(
        HomeShelf.Popular, HomeShelf.Trending, HomeShelf.Top, HomeShelf.PopularMonth,
        HomeShelf.TrendingMonth, HomeShelf.TopMonth))
}

fun ShelfCategory.label(language: AppLanguage): String = language[when (this) {
    ShelfCategory.Library -> InterfaceLabel.Library
    ShelfCategory.Collections -> InterfaceLabel.BoardCollections
    ShelfCategory.Picks -> InterfaceLabel.BoardPicks
    ShelfCategory.Discover -> InterfaceLabel.Discover
    ShelfCategory.Recommendations -> InterfaceLabel.DiscoverSuggestions
    ShelfCategory.Following -> InterfaceLabel.ExploreFollowing
    ShelfCategory.Charts -> InterfaceLabel.BoardCharts
}]

// Local Home rows are already current even while DN builds the provider charts.
private val HomeShelf.background get() = endpoint == "discover" || when (this) {
    HomeShelf.Popular, HomeShelf.Trending, HomeShelf.Top, HomeShelf.Artists, HomeShelf.Genres -> true
    else -> false
}

/** One pending server page, regardless of the number of visible shelves it supplies. */
@ConsistentCopyVisibility
data class ShelfBuild internal constructor(private val shelves: List<HomeShelf>) {
    suspend fun settled(session: DroppedNeedle.Session,
                        wait: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) }): HomePicks {
        val path = shelves.first().endpoint
        val document = try {
            session.awaitBoard(path, wait, historyOnly = shelves.all { it.isHistory })
        } catch (e: CancellationException) { throw e }
          catch (e: SessionExpired) { throw e }
          catch (_: Exception) { null }
        if (document == null) return HomePicks(shelves, emptyMap(), shelves)
        return session.loadHomePicks(shelves, HomeLayout.restore(), emptySet(), emptyMap(), document)
    }
}

/** A partial refresh replaces complete shelves by stable key, including newly empty ones. */
class HomePicks internal constructor(
    private val order: List<HomeShelf>,
    private val groups: Map<HomeShelf, List<Pick>>,
    val unavailable: List<HomeShelf>,
    private val guidesByShelf: Map<HomeShelf, List<DiscoverGuide>> = emptyMap(),
    val stations: List<DiscoverGuide> = emptyList(),
    private val cursors: Map<HomeShelf, Continuation> = emptyMap(),
    val previews: Map<HomeShelf, DiscoveryPreview> = emptyMap(),
    val history: LibraryContents? = null, val albumHistory: LibraryContents? = null,
    private val building: List<HomeShelf> = emptyList()
) {
    private fun buildAt(path: String) = building.filter { it.endpoint == path }.takeIf { it.isNotEmpty() }?.let(::ShelfBuild)
    val homeBuild = buildAt("home")
    val discoverBuild = buildAt("discover")
    constructor() : this(emptyList(), emptyMap(), emptyList())
    val highlights = guidesByShelf[HomeShelf.Highlights].orEmpty().filterNot {
        it.block.recommendation in order || it.releases && HomeShelf.NewReleases in guidesByShelf
    }
    fun guides(shelf: HomeShelf) = if (shelf == HomeShelf.Highlights) highlights else guidesByShelf[shelf].orEmpty()
    val visible = order.filter {
        it.shortcut != null || it in previews || when (it) {
            HomeShelf.Highlights -> highlights.isNotEmpty()
            HomeShelf.Listens -> history != null
            HomeShelf.Played -> albumHistory != null || !groups[it].isNullOrEmpty()
            else -> guides(it).isNotEmpty() || !groups[it].isNullOrEmpty()
        }
    }
    // Preview contents are also used to merge refreshed data. Keep navigation
    // independent so a failed or empty preview cannot remove a saved link.
    fun sections(requested: List<HomeShelf>): List<HomeShelf> {
        val populated = if (requested == order) visible.toSet() else emptySet()
        return requested.filter { it.canDeferPreview || it.shortcut != null || it in populated }
    }

    fun historyFor(shelf: HomeShelf) = when (shelf) {
        HomeShelf.Listens -> history
        HomeShelf.Played -> albumHistory
        else -> null
    }

    fun emptyPreview(shelf: HomeShelf) = shelf in order && (shelf !in visible || historyFor(shelf)?.count == 0) &&
        shelf !in unavailable && shelf !in building

    internal val anniversaries get() = groups[HomeShelf.Anniversaries].orEmpty()
    val picks = order.flatMap { groups[it].orEmpty() }

    /** Exclude mixed collections and unresolved history events from batch actions. */
    fun songs(shelf: HomeShelf): List<Track> {
        val rows = groups[shelf].orEmpty()
        if (rows.firstOrNull()?.pin?.kind != Kind.Track) return emptyList()
        return rows.map { it.pin.directTrack ?: return emptyList() }
    }

    fun continuation(shelf: HomeShelf) = cursors[shelf]

    /** Reuse the filter, never the ordered cursor, for a fresh server shuffle. */
    fun shuffleSource(shelf: HomeShelf): BrowseSource? {
        val next = cursors[shelf] ?: return null
        if (next.source != null || shelf !in listOf(HomeShelf.Tracks, HomeShelf.Favorites, HomeShelf.Rated, HomeShelf.Shuffle)) return null
        return BrowseSource(if (next.favorites) Destination.Favorites else Destination.Tracks,
            query = next.term, filter = next.filter)
    }

    /** A stale page must never splice songs into a different shuffle or a refreshed favorites list. */
    fun appending(shelf: HomeShelf, expected: Continuation, page: TrackPage): HomePicks {
        if (expected != cursors[shelf]) return this
        val existing = groups[shelf].orEmpty()
        val fresh = extendQueue(existing.mapNotNull { it.pin.directTrack }, page).map { Pick(it.pin(), shelf.title) }
        val more = cursors.toMutableMap()
        more.remove(shelf)
        if (page.next != null && page.next != expected.cursor) {
            more[shelf] = expected.copy(cursor = page.next, extent = expected.extent?.appending(page.extent))
        }
        return HomePicks(order, groups + (shelf to existing + fresh), unavailable, guidesByShelf, stations, more, previews, history, albumHistory, building)
    }

    // A manual refresh or a layout change invalidates only its own pending preview.
    fun replacingWeek(build: WeeklyRefresh, page: WeeklyPage): HomePicks {
        if (previews[HomeShelf.Week]?.weeklyRefresh !== build || page.updating) return this
        return replacing(HomePicks(listOf(HomeShelf.Week), emptyMap(), emptyList(),
            previews = mapOf(HomeShelf.Week to page.shelfPreview(WeeklyTab.Week))))
    }

    // Only retain failed reads on the same screen. Successful empty reads clear old data.
    fun replacing(update: HomePicks, keepUnavailable: Boolean = false): HomePicks {
        val requested = update.order.toSet()
        val refreshed = if (keepUnavailable) requested - update.unavailable.toSet() - update.building.intersect(visible.toSet()) else requested
        val pending = order.filter { if (it in requested) it in update.building else it in building }
        val next = order.associateWith { if (it in refreshed) update.groups[it].orEmpty() else groups[it].orEmpty() }
        return HomePicks(order, next, order.filter { if (it in requested) it in update.unavailable else it in unavailable },
            (guidesByShelf - refreshed) + update.guidesByShelf.filterKeys { it in order && it in refreshed },
            if (HomeShelf.Stations in refreshed) update.stations else stations,
            (cursors - refreshed) + update.cursors.filterKeys { it in order && it in refreshed },
            (previews - refreshed) + update.previews.filterKeys { it in order && it in refreshed },
            if (HomeShelf.Listens in refreshed) update.history else history,
            if (HomeShelf.Played in refreshed) update.albumHistory else albumHistory, pending)
    }
}

/** Run independent reads together. Merge by saved order, never by response timing. */
suspend fun DroppedNeedle.Session.homeBoard(shelves: List<HomeShelf>, layout: HomeLayout = HomeLayout.restore(),
                                           headings: Set<HomeShelf> = emptySet(),
                                           periods: Map<HomeShelf, ChartPeriod> = emptyMap()): HomePicks = coroutineScope {
    val order = shelves.distinct()
    val sources = order.groupBy { it.endpoint }.values
    if (sources.size <= 1) return@coroutineScope homePicks(order, layout, headings, periods)
    val permits = Semaphore(3)
    val results = sources.map { rows ->
        async {
            permits.withPermit {
                ensureActive()
                homePicks(rows, layout, headings, periods)
            }
        }
    }.awaitAll()
    results.fold(HomePicks(order, emptyMap(), emptyList())) { board, part -> board.replacing(part) }
}

/** An unavailable service should not hide the other rows. */
suspend fun DroppedNeedle.Session.homePicks(shelves: List<HomeShelf>, layout: HomeLayout = HomeLayout.restore(),
                                            headings: Set<HomeShelf> = emptySet(),
                                            periods: Map<HomeShelf, ChartPeriod> = emptyMap()): HomePicks {
    return loadHomePicks(shelves, layout, headings, periods, null)
}

private suspend fun DroppedNeedle.Session.loadHomePicks(
    shelves: List<HomeShelf>, layout: HomeLayout, headings: Set<HomeShelf>,
    periods: Map<HomeShelf, ChartPeriod>, completed: JSONObject?
): HomePicks {
    val building = mutableListOf<HomeShelf>()
    val groups = mutableMapOf<HomeShelf, List<Pick>>()
    val cursors = mutableMapOf<HomeShelf, Continuation>()
    val previews = mutableMapOf<HomeShelf, DiscoveryPreview>()
    val failed = mutableListOf<HomeShelf>()
    var history: LibraryContents? = null
    var albumHistory: LibraryContents? = null
    val guidesByShelf = mutableMapOf<HomeShelf, List<DiscoverGuide>>()
    var stations = emptyList<DiscoverGuide>()
    for ((path, requested) in shelves.distinct().groupBy { it.endpoint }) {
        if (path == "shortcut") continue
        val (hidden, rows) = requested.partition { it.canDeferPreview && it in headings }
        for (heading in hidden) previews[heading] = DiscoveryPreview(emptyList(), "")
        if (rows.isEmpty()) continue
        try {
            val feature = rows.singleOrNull()?.takeIf { it.discovery && it != HomeShelf.NextPick }
            if (feature != null) {
                previews[feature] = discoveryPreview(feature, periods[feature] ?: ChartPeriod.Month)
                continue
            }
            if (path == HomeShelf.LibraryGenres.endpoint) {
                val shelf = HomeShelf.LibraryGenres
                val page = BrowseSource(Destination.Genres).load(this, layout)
                groups[shelf] = page.picks.map { it.copy(shelf = shelf.title) }
                continue
            }
            if (path == "stated") {
                val artists = lovedArtists().items.map {
                    ExploreItem(it.name, "", artist = CatalogArtist(it.id, it.name, "", null))
                }
                if (artists.isNotEmpty()) guidesByShelf[HomeShelf.Loved] = listOf(DiscoverGuide(HomeShelf.Loved.title, artists))
                continue
            }
            if (path == "saved") {
                groups[HomeShelf.SavedMixes] = layout.mixes.map { Pick(it.pin, HomeShelf.SavedMixes.title) }
                continue
            }
            if (path == "smart") {
                val local = layout.smart.map { Pick(it.pin, HomeShelf.Smart.title) }
                groups[HomeShelf.Smart] = local
                val account = smartSummaries().orEmpty().map { (list, art) ->
                    Pick(list.pin, HomeShelf.Smart.title, art = art)
                }
                groups[HomeShelf.Smart] = local + account
                continue
            }
            if (path in listOf("favorites", "rated", "shuffle", "tracks")) {
                val shelf = rows.single()
                val filter = when (shelf) {
                    HomeShelf.Rated -> TrackFilter(rating = 4)
                    HomeShelf.Tracks -> TrackFilter(sort = TrackSort.Title)
                    else -> TrackFilter()
                }
                val page = tracks(shelf == HomeShelf.Favorites, recent = shelf == HomeShelf.Rated,
                    shuffle = shelf == HomeShelf.Shuffle, filter = filter)
                groups[shelf] = page.tracks.map { Pick(it.pin(), shelf.title) }
                page.next?.let {
                    cursors[shelf] = Continuation(it, shelf == HomeShelf.Favorites, shelf == HomeShelf.Rated,
                        null, shuffle = shelf == HomeShelf.Shuffle, filter = filter, extent = page.extent)
                }
                continue
            }
            if (path == "playlists") {
                groups[HomeShelf.Playlists] = playlistCards().map { it.copy(shelf = HomeShelf.Playlists.title) }
                continue
            }
            val document = completed ?: read(path)
            val sections = document.getJSONArray("sections").objects()
            if (document.opt("refreshing") == true) building.addAll(rows.filter { it.background })
            if (path == "discover") {
                val guides = boardGuides(document, HomeShelf.Deck in rows)
                if (HomeShelf.Stations in rows) stations = guides.filter { it.station != null }
                val charts = guides.filter { it.station == null }
                if (HomeShelf.Highlights in rows) guidesByShelf[HomeShelf.Highlights] = charts.filterNot { it.localOnly }
                val selected = if (HomeShelf.Lounge in rows) withLounge(document, charts) else charts
                for (shelf in rows.filter { it in ShelfCategory.Recommendations.shelves }) {
                    guidesByShelf[shelf] = selected.filter { it.block.recommendation == shelf }
                }
            }
            // Share one visibility lookup and one pending Home read between
            // the song and album views. Hidden previews are already excluded.
            val histories = rows.filter { it.isHistory }
            val pendingHistory = histories.isNotEmpty() && historyPending(document)
            if (pendingHistory) building.addAll(histories)
            val missing = if (!pendingHistory && histories.isNotEmpty() && sections.none { it.opt("key") == "recently_played" })
                LibraryContents(note = missingHistoryNote()) else null
            for (shelf in rows) {
                if (shelf in guidesByShelf) continue
                if (shelf.isHistory && pendingHistory) continue
                if (shelf.isHistory && missing != null) {
                    if (shelf == HomeShelf.Listens) history = missing else albumHistory = missing
                    continue
                }
                if (shelf == HomeShelf.NextPick) {
                    previews[shelf] = nextDiscoverPick(document, libraryAccess)
                    continue
                }
                if (shelf == HomeShelf.Listens) {
                    history = recentHistory(document)
                    continue
                }
                if (shelf == HomeShelf.Played) {
                    val data = recentHistory(document, albums = true)
                    // Older responses with only local album IDs retain ordinary album browsing and swipes.
                    if (data.listens.any { it.albumID == null }) {
                        albumHistory = data
                        continue
                    }
                }
                val selected = JSONArray()
                sections.filter { shelf.matches(it.optString("key")) }.forEach { selected.put(it) }
                val source = JSONObject().put("sections", selected)
                // Keep library-only shelves directly browsable. Mixed charts need
                // catalog actions for every entry, in the original chart order.
                if (shelf.catalog) {
                    val charts = discoverGuides(source, includeLocal = true).filter { it.station == null }
                    if (charts.any { chart -> chart.items.any { it.needsCatalog } }) {
                        // Loved tracks can be remote. One bounded read supplies artwork hints,
                        // never a playable ID. A tap still checks the full set for ambiguity.
                        if (shelf == HomeShelf.Artists) {
                            val missing = charts.flatMap { it.items }.filter { it.canLookUp && it.tile == null }
                            if (missing.isNotEmpty()) {
                                val favorites = try { tracks(true, limit = 100).tracks }
                                catch (e: CancellationException) { throw e }
                                catch (e: SessionExpired) { throw e }
                                catch (_: Exception) { emptyList() }
                                missing.forEach { row ->
                                    row.match(favorites)?.let { row.songArt = CollectionArt.from(listOf(it)).parts.firstOrNull() }
                                }
                            }
                        }
                        guidesByShelf[shelf] = charts
                        continue
                    }
                }
                groups[shelf] = discoverRows(source, owner = sessionScope).filter {
                    when (shelf) {
                        HomeShelf.Stations -> it.pin.kind == Kind.Radio
                        HomeShelf.Mixes -> it.pin.kind == Kind.Mix
                        HomeShelf.Rediscover, HomeShelf.NeverPlayed -> it.shelf == shelf.title
                        HomeShelf.Played, HomeShelf.Added, HomeShelf.LibraryAlbums, HomeShelf.NewReleases,
                        HomeShelf.Latest, HomeShelf.Anniversaries -> it.pin.kind == Kind.Album
                        else -> true
                    }
                }.map { it.copy(shelf = shelf.title) }
            }
        } catch (e: CancellationException) { throw e }
          catch (e: SessionExpired) { throw e }
          catch (_: Exception) { failed.addAll(rows) }
    }
    return HomePicks(shelves.distinct(), groups, failed, guidesByShelf, stations, cursors, previews, history, albumHistory, building - failed.toSet())
}
