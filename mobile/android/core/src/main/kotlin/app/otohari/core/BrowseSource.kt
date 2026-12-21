package app.otohari.core

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

enum class ServerOrder(val value: String, val title: String) {
    Most("desc", "Most played"), Least("asc", "Least played")
}

// DN cursors are scoped to the sort key and direction. A new sort starts a new walk.
enum class LibraryField(val key: String, val label: String, val descendingFirst: Boolean = false) {
    AlbumTitle("name", "Album title"), ArtistName("name", "Artist name"), Genre("name", "Name"),
    TrackTitle("title", "Track title"), Artist("artist", "Artist"), Album("album", "Album"),
    Added("date_added", "Date added", true), Year("year", "Release year", true),
    AlbumCount("album_count", "Album count", true), TrackCount("count", "Track count", true),
    Favorited("", "Date favorited", true), Plays("server_plays", "Server plays", true)
}

val LibraryField.heading: InterfaceLabel
    get() = when (this) {
        LibraryField.Artist -> InterfaceLabel.MiniArtist
        LibraryField.Album -> InterfaceLabel.MiniAlbum
        LibraryField.AlbumTitle -> InterfaceLabel.SortAlbumTitle
        LibraryField.ArtistName -> InterfaceLabel.SortArtistName
        LibraryField.Genre -> InterfaceLabel.SortGenre
        LibraryField.TrackTitle -> InterfaceLabel.SortTrackTitle
        LibraryField.Added -> InterfaceLabel.SortAdded
        LibraryField.Year -> InterfaceLabel.SortYear
        LibraryField.AlbumCount -> InterfaceLabel.SortAlbumCount
        LibraryField.TrackCount -> InterfaceLabel.SortTrackCount
        LibraryField.Favorited -> InterfaceLabel.SortFavorited
        LibraryField.Plays -> InterfaceLabel.SortPlays
    }

data class LibrarySort(val field: LibraryField, val descending: Boolean = field.descendingFirst) {
    val reversed get() = copy(descending = !descending)
    private val arrow get() = if (descending) " ↓" else " ↑"
    val title get() = field.label + arrow
    fun title(language: AppLanguage) = language[field.heading] + arrow
    val order get() = if (descending) "desc" else "asc"
}

// Only probe the aggregate field after DN confirms the signed-in account is an administrator.
suspend fun DroppedNeedle.Session.supportsServerPlays(): Boolean {
    val me = read("me")
    if (me.optString("id").isBlank() || me.opt("role") != "admin") return false
    return read("library/albums", params = mapOf("limit" to "1", "include_server_plays" to "true"))
        .optJSONObject("server_plays") != null
}

// DN omits individual zeroes. A missing table is an unsupported response.
internal fun JSONObject.serverTotal(id: String): Long {
    if (!has(id)) return 0L
    val value = get(id)
    require(value is Long || value is Int)
    return (value as Number).toLong().also { require(it >= 0) }
}

enum class ArtistScope(val key: String, val title: String) {
    Albums("album_artists", "Album artists"), Contributors("contributors", "Contributors"), All("all", "All");

    fun label(language: AppLanguage) = language[when (this) {
        Albums -> InterfaceLabel.ScopeAlbumArtists
        Contributors -> InterfaceLabel.ScopeContributors
        All -> InterfaceLabel.SavedAll
    }]
}

enum class Destination {
    Home, Discover, Library, Added, All, Albums, Artists, Genres, Tracks, Playlists, Favorites, Downloads, Queue;
    val searchable get() = this in listOf(All, Albums, Artists, Genres, Tracks, Favorites, Playlists, Downloads)
    companion object {
        val library = listOf(All, Albums, Artists, Genres, Tracks, Playlists, Favorites)
    }
}

data class BrowsePage(val page: TrackPage? = null, val picks: List<Pick> = emptyList(), val next: String? = page?.next, val soundSeed: Track? = null,
                      val guides: List<DiscoverGuide> = emptyList(), val owned: OwnedReleases? = null, val playlistsIncomplete: Boolean = false,
                      val progress: DiscoverProgress? = null, val recentPlays: LibraryContents? = null) {
    fun append(more: BrowsePage) = BrowsePage(
        more.page?.let {
            val joined = page?.tracks.orEmpty() + it.tracks
            TrackPage(if (more.picks.isEmpty()) joined else joined.distinctBy { song -> song.id }, it.next,
                serverPlays = page?.serverPlays.orEmpty() + it.serverPlays, extent = page?.extent?.appending(it.extent))
        },
        if (owned != null || more.page != null && more.picks.isNotEmpty() && more.picks.all { it.pin.kind == Kind.Album }) (picks + more.picks).distinctBy { it.pin.key } else picks + more.picks,
        more.next, soundSeed, guides, owned, playlistsIncomplete || more.playlistsIncomplete, progress
    )
}

/** The query belongs to the parent list. A selection opens the whole collection. */
data class BrowseSource(val destination: Destination, val detail: Pin? = null, val query: String = "",
                        val artistScope: ArtistScope = ArtistScope.Albums, val filter: TrackFilter = TrackFilter(),
                        val artistSection: ArtistSection = ArtistSection.Songs, val release: LibraryRelease = LibraryRelease.All,
                        val matchAny: Boolean = false, val conditions: Map<Condition, String> = emptyMap(),
                        val groups: List<SmartRules> = emptyList(),
                        val section: FilteredSection? = null, val returnHome: Boolean = false, val account: AccountRules? = null,
                        val serverOrder: ServerOrder? = null, val collectionSort: LibrarySort? = null,
                        val historyShelf: HomeShelf? = null,
                        val albumView: AlbumView = AlbumView.Mine) {
    val hasLibraryFilters get() = rules.count > 0
    val initialAccountRules get() = if (filterable && filter.sort in AccountRules.sorts)
        AccountRules(sort = filter.sort, descending = filter.descending) else AccountRules()
    private val sortsByFavoriteDate get() = destination == Destination.Favorites && account == null && !resolved
    val librarySort: LibrarySort get() {
        if (serverOrder != null) return LibrarySort(LibraryField.Plays, serverOrder == ServerOrder.Most)
        if (filterable) {
            if (sortsByFavoriteDate && filter.sort == TrackSort.Default)
                return collectionSort?.takeIf { it.field == LibraryField.Favorited } ?: LibrarySort(LibraryField.Favorited)
            val field = when (account?.sort ?: filter.sort) {
                TrackSort.Artist -> LibraryField.Artist
                TrackSort.Album -> LibraryField.Album
                TrackSort.Added -> LibraryField.Added
                TrackSort.Plays -> LibraryField.Plays
                else -> LibraryField.TrackTitle
            }
            return LibrarySort(field, account?.descending ?: filter.descending)
        }
        return collectionSort ?: LibrarySort(when (destination) {
            Destination.Albums -> LibraryField.AlbumTitle
            Destination.Artists -> LibraryField.ArtistName
            else -> LibraryField.Genre
        })
    }

    fun sortChoices(serverPlays: Boolean): List<LibraryField> = buildList {
        when (destination) {
            Destination.Albums -> addAll(listOf(LibraryField.AlbumTitle, LibraryField.Artist, LibraryField.Added, LibraryField.Year))
            Destination.Artists -> addAll(listOf(LibraryField.ArtistName, LibraryField.AlbumCount, LibraryField.Added))
            Destination.Genres -> addAll(listOf(LibraryField.Genre, LibraryField.TrackCount))
            Destination.Tracks, Destination.Favorites -> {
                if (sortsByFavoriteDate) add(LibraryField.Favorited)
                addAll(listOf(LibraryField.TrackTitle, LibraryField.Artist, LibraryField.Album, LibraryField.Added))
            }
            else -> return@buildList
        }
        if (supportsServerOrder && (serverPlays || serverOrder != null)) add(LibraryField.Plays)
    }

    fun withSort(next: LibrarySort): BrowseSource {
        if (detail != null || section != null || next.field !in sortChoices(true)) return this
        if (next.field == LibraryField.Plays) return copy(serverOrder = if (next.descending) ServerOrder.Most else ServerOrder.Least)
        if (!filterable) return copy(serverOrder = null, collectionSort = next)
        if (next.field == LibraryField.Favorited) return copy(serverOrder = null, collectionSort = next,
            filter = filter.copy(sort = TrackSort.Default, descending = false))
        val key = TrackSort.entries.single { it.key == next.field.key }
        return if (account != null) copy(serverOrder = null, account = account.copy(sort = key, descending = next.descending))
        else copy(serverOrder = null, collectionSort = null, filter = filter.copy(sort = key, descending = next.descending))
    }

    val rules get() = SmartRules(filter, matchAny, conditions, groups = groups)
    val playlistRules get() = rules.within(destination == Destination.Favorites, term)
    // Device playlists and saved sections cannot encode a server collection or a DN rule group.
    val canSaveSection get() = supportsAccountFilter && account == null && albumView == AlbumView.Mine
    val devicePlaylist get() = if (filterable && account == null && albumView == AlbumView.Mine)
        playlistRules.takeIf { it.valid } else null
    private val resolved get() = filterable && rules.advanced
    val filterable get() = detail == null && (destination == Destination.Tracks || destination == Destination.Favorites)
    val supportsServerOrder get() = detail == null && section == null && !resolved &&
        (filterable || destination == Destination.Artists || destination == Destination.Albums)
    val artistCollections get() = detail?.kind == Kind.Artist && artistSection.collections
    private val trackFilter get() = when {
        detail?.kind == Kind.Artist -> artistSection.filter
        filterable && librarySort == LibrarySort(LibraryField.Favorited, false) -> filter.copy(oldestFavorites = true)
        filterable -> filter
        else -> TrackFilter()
    }
    val isHome get() = destination == Destination.Home && detail == null && historyShelf == null
    val isSmartPlaylist get() = detail?.kind == Kind.Smart || detail?.kind == Kind.LocalSmart
    val usesPlayHistory get() = historyShelf != null || filterable && (rules.usesPlayHistory ||
        account?.allRules?.any { it.field == RuleField.Plays || it.field == RuleField.Last } == true)
    val supportsCollection get() = detail == null && section == null &&
        destination in listOf(Destination.Albums, Destination.Artists, Destination.Tracks)
    private val trackView get() = if (destination == Destination.Tracks && supportsCollection) albumView else AlbumView.Mine
    val supportsAccountFilter get() = section == null && detail == null &&
        (filterable || destination == Destination.Albums || destination == Destination.Artists)

    // Favorites is an outer AND. Only wrap an ANY filter when doing so preserves the one-level limit.
    val accountPlaylist: AccountRules? get() {
        val group = account ?: return null
        if (albumView != AlbumView.Mine || !filterable || term.isNotEmpty() || !group.valid) return null
        return if (destination == Destination.Tracks) group else group.withFavorites()
    }
    val isQueue get() = destination == Destination.Queue && detail == null
    val searchable get() = detail == null && destination.searchable
    private val term get() = if (searchable) query.trim() else ""

    fun continuation(cursor: String?, extent: QueueExtent? = null) = cursor?.takeIf {
        !resolved && !artistCollections && (detail != null || isHome || destination == Destination.Tracks || destination == Destination.Favorites)
    }?.let { Continuation(it, detail == null && destination == Destination.Favorites, isHome, detail, term, filter = trackFilter, account = account, serverOrder = serverOrder, view = trackView, extent = extent) }

    // DN embeds the random order in the cursor. Never reuse the ordered browse cursor.
    suspend fun shuffled(session: DroppedNeedle.Session): Pair<List<Track>, Continuation?> {
        require(!artistCollections && !resolved)
        val first = session.tracks(destination == Destination.Favorites && detail == null,
            source = detail, term = term, shuffle = true, filter = trackFilter, account = account, view = trackView)
        require(first.tracks.isNotEmpty())
        return first.tracks to continuation(first.next, first.extent)?.copy(shuffle = true, recent = false, serverOrder = null)
    }

    // Home and car menus already have independent smart shelves. Merge only in Library.
    private suspend fun playlists(session: DroppedNeedle.Session, layout: HomeLayout, includeSmart: Boolean): BrowsePage {
        var incomplete = false
        suspend fun readGroup(load: suspend () -> List<Pick>): List<Pick> {
            currentCoroutineContext().ensureActive()
            return try { load() }
            catch (e: CancellationException) { throw e }
            catch (e: SessionExpired) { throw e }
            catch (e: Exception) {
                if (!includeSmart) throw e
                incomplete = true
                emptyList()
            }
        }
        val saved = readGroup { session.playlistCards() }
        val account = if (!includeSmart) emptyList() else readGroup {
            session.smartSummaries().orEmpty().map { (list, art) -> Pick(list.pin, "DN smart playlists", art = art) }
        }
        currentCoroutineContext().ensureActive()
        val rows = buildList {
            addAll(saved.filter { it.shelf == "Playlists" })
            if (includeSmart) layout.smart.mapTo(this) { Pick(it.pin, "Smart playlists on this device") }
            addAll(account)
            addAll(saved.filter { it.shelf != "Playlists" })
        }
        return BrowsePage(picks = rows.filter { it.pin.title.contains(term, true) }, playlistsIncomplete = incomplete)
    }

    suspend fun load(session: DroppedNeedle.Session, layout: HomeLayout, cursor: String? = null, owned: OwnedReleases? = null,
                     includeDeck: Boolean = false, visibleTracks: List<Track>? = null, includeSmartPlaylists: Boolean = false,
                     smartPreview: (suspend (Int, List<Track>) -> Unit)? = null,
                     radioExclude: List<String> = emptyList(), includeLounge: Boolean = false): BrowsePage {
        if (historyShelf != null) {
            require(historyShelf.isHistory && destination == Destination.Home && detail == null && cursor == null)
            return BrowsePage(recentPlays = session.readHistory(albums = historyShelf == HomeShelf.Played))
        }
        if (serverOrder != null) require(supportsServerOrder)
        if (account != null) require(supportsAccountFilter && !rules.active)
        if (section != null) {
            require(section.valid && section.destination == destination && detail == null)
            if (section.kind != SectionKind.Songs) return collections(session.read(
                "library/" + destination.name.lowercase(), params = section.collectionParams(cursor)), cursor)
        }
        if (resolved) {
            require(cursor == null && Condition.Query !in conditions && rules.valid)
            val page = session.smartResults(rules = playlistRules, view = trackView)
            return BrowsePage(page, page.approvalAlbums)
        }
        // Only a library track cursor can refill a queue. Leave release paging and
        // complete lists (including repeated playlist entries) with their own loaders.
        if (trackView == AlbumView.Mine && visibleTracks != null && (!isHome || layout.recent)) {
            continuation(cursor)?.let { return BrowsePage(it.loadShelfPage(session, visibleTracks)) }
        }
        if (detail?.kind == Kind.Artist) {
            if (artistSection == ArtistSection.Albums && release != LibraryRelease.All)
                return session.filteredAlbums(detail, release, cursor, owned)
            if (artistSection == ArtistSection.Popularity && cursor == null) return BrowsePage(session.popularArtistSongs(detail))
            if (artistSection.collections) return session.artistCollections(detail, artistSection, cursor)
            return BrowsePage(session.tracks(false, cursor, detail, filter = trackFilter))
        }
        if (detail?.kind == Kind.Smart && smartPreview != null)
            return BrowsePage(TrackPage(session.resolveSmart(id = detail.id, preview = smartPreview), null))
        if (detail?.kind == Kind.LocalSmart) {
            val list = layout.smart.single { it.id == detail.id }
            return BrowsePage(TrackPage(session.resolveSmart(rules = list.rules, preview = smartPreview), null))
        }
        if (detail?.kind == Kind.CustomMix) {
            val mix = layout.mixes.single { it.id == detail.id }
            return BrowsePage(TrackPage(session.buildMix(mix), null))
        }
        if (detail?.kind == Kind.Radio) {
            val excluded = if (radioExclude.isNotEmpty()) radioExclude else layout.savedBatch(detail)
            return BrowsePage(TrackPage(session.openRadio(detail, excluded), null))
        }
        if (detail != null) return BrowsePage(session.open(detail, cursor))
        return when (destination) {
            Destination.Home -> BrowsePage(if (layout.recent) session.tracks(false, cursor, recent = true) else null)
            Destination.All -> session.librarySearch(term)
            Destination.Discover -> session.discoverPage(session.read("discover"), includeDeck, includeLounge)
            Destination.Playlists -> playlists(session, layout, includeSmartPlaylists)
            Destination.Tracks, Destination.Favorites -> {
                val songs = session.tracks(destination == Destination.Favorites, cursor, term = term, filter = trackFilter,
                    account = account, serverOrder = serverOrder, view = trackView)
                val visible = if (visibleTracks == null) songs else songs.copy(tracks = extendQueue(visibleTracks, songs))
                BrowsePage(visible, songs.approvalAlbums)
            }
            Destination.Albums, Destination.Added, Destination.Artists, Destination.Genres -> {
                val params = buildMap {
                    if (supportsCollection && albumView != AlbumView.Mine) {
                        require(session.libraryAccess?.views()?.contains(albumView) == true)
                        put("view", albumView.wire)
                    }
                    if (destination != Destination.Genres) {
                        put("limit", "40")
                        if (term.isNotEmpty()) put("q", term)
                        if (cursor != null) put("after", cursor)
                    }
                    serverOrder?.let {
                        put("include_server_plays", "true")
                        put("sort", "server_plays")
                        put("order", it.value)
                    }
                    if (serverOrder == null && collectionSort != null && destination in listOf(Destination.Albums, Destination.Artists)) {
                        put("sort", collectionSort.field.key)
                        put("order", collectionSort.order)
                    }
                    account?.let { put("rule_group", it.browseQuery(destination)) }
                    if (destination == Destination.Artists) put("scope", artistScope.key)
                }
                val json = if (destination == Destination.Added)
                    session.read("library/albums", params = params + mapOf("sort" to "date_added", "order" to "desc"))
                else session.read("library/" + destination.name.lowercase(), params = params)
                collections(json, cursor)
            }
            Destination.Library, Destination.Queue, Destination.Downloads -> BrowsePage()
        }
    }

    internal fun collections(json: JSONObject, cursor: String?): BrowsePage {
        val rows = json.getJSONArray("items")
        require(destination == Destination.Genres || rows.length() <= 40)
        val next = if (destination == Destination.Genres || json.isNull("next")) null else json.getString("next")
        require(next == null || (next.length in 1..8192 && next != cursor))
        val counts = serverOrder?.let { json.getJSONObject("server_plays") }
        // Genres arrive as one complete index. Never reorder individual pages of albums or artists.
        val entries = rows.objects()
        val ordered = if (destination == Destination.Genres && collectionSort != null) {
            val names = compareBy<JSONObject, String>(String.CASE_INSENSITIVE_ORDER) { it.getString("name") }
            val comparator = if (librarySort.field == LibraryField.TrackCount)
                compareBy<JSONObject> { it.optInt("track_count") }.then(names) else names
            entries.sortedWith(if (librarySort.descending) comparator.reversed() else comparator)
        } else entries
        val results = ordered.mapNotNull { row ->
            val count = row.optInt("track_count")
            val amount = if (count == 1) "1 track" else "$count tracks"
            val pin = when (destination) {
                Destination.Albums, Destination.Added -> Pin(Kind.Album, identifier(row.getString("id")), row.getString("title"), row.libraryDetail(row.getString("artist_name")), seed = row.seed())
                Destination.Artists -> Pin(Kind.Artist, identifier(row.getString("id")), row.getString("name"), amount, seed = row.seed())
                Destination.Genres -> {
                    val name = row.getString("name")
                    if (name.isBlank() || !name.contains(term, true)) return@mapNotNull null
                    Pin(Kind.Genre, name, name, amount)
                }
                else -> error("Expected a library collection")
            }
            val total = counts?.serverTotal(pin.id)
            Pick(pin, destination.name, serverPlays = total, genreTrackCount = count.takeIf { destination == Destination.Genres })
        }
        return BrowsePage(picks = results, next = next)
    }
}
