package app.otohari.listening

import android.content.Context
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.home.LibraryPageDisplay
import app.otohari.home.LibraryPagePreferences
import app.otohari.playback.DownloadState
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.SavedMusic

internal enum class FilterSupport { Checking, Available, Unsupported, Retry }

internal data class PinPlayback(
    val plan: HomeLayout.PinnedPlan,
    val play: LibraryPlayer.PlayRequest,
    val songs: List<Track>? = null,
    val message: InterfaceLabel? = InterfaceLabel.PinPreparing,
)

internal class ShuffleRequest(val source: BrowseSource, val shelf: HomeShelf?, val play: LibraryPlayer.PlayRequest)

internal data class ReturnPage(
    val source: BrowseSource, val page: BrowsePage, val scroll: LazyListState,
    val shelf: String?, val key: String, val guide: DiscoverGuide?, val releasePages: List<GuideCursor> = emptyList(),
    val run: DetailSequence? = null, val anchor: ShelfPosition? = null, val reload: Boolean = false, val fromSmart: Boolean = false,
    val byEar: ByEarVisit? = null,
)

// Park the parent sequence for Back and swipes. A scrolled list also needs its
// loaded pages and cursor, otherwise the loading row clamps the offset to zero.
internal data class LibraryVisit(
    val source: BrowseSource, val parents: List<ReturnPage>, val draft: String,
    val list: ScrolledList?,
)

internal data class ScrolledList(val page: BrowsePage, val scroll: LazyListState)

@Stable
internal class LibraryState(
    val account: DroppedNeedle.Session,
    val library: LibraryPlayer,
    val television: Boolean,
    val home: HomeModel,
    val store: SavedMusic?,
    val settingsOpen: MutableState<Boolean>,
    val settingsTopic: MutableState<SettingsTopic?>,
    val settingsTab: MutableState<SettingsTab>,
    val signOut: () -> Unit,
    val context: Context,
    val albumTurn: AlbumTurn,
    var pages: LibraryPagePreferences,
    var visits: MutableMap<Destination, LibraryVisit>,
) {
    val layout: HomeLayout get() = home.layout
    var settings by settingsOpen

    val board = BoardState()
    var libraryQueueFilter by mutableStateOf<Boolean?>(null)
    var fileSearch by mutableStateOf<BoardState?>(null)
    val downloadedBoard = BoardState()
    var savedHome by mutableStateOf<Boolean?>(true.takeIf { account.offlineOnly })
    var downloadDraft by mutableStateOf<DownloadPolicy?>(null)

    var releasePages by mutableStateOf(emptyList<GuideCursor>())
    var guide by mutableStateOf<DiscoverGuide?>(null)
    var allDiscoverLinks by mutableStateOf(false)
    var genreSearch by mutableStateOf(false)
    var playlistDiscovery by mutableStateOf(false)
    var playlistChoices by mutableStateOf<List<PlaylistSeed>?>(null)
    var lastSeed by mutableStateOf<String?>(null)
    var exploring by mutableStateOf(false)
    var chartPeriod by mutableStateOf(ChartPeriod.Month)
    var chartStart by mutableStateOf(ExploreSection.Popular)

    var selectedPick by mutableStateOf<WeeklyAlbum?>(null)
    var initialArtist by mutableStateOf<CatalogArtist?>(null)
    var pendingSong by mutableStateOf<String?>(null)
    var restoreSearch by mutableStateOf(false)
    var lookup by mutableStateOf<String?>(null)
    var catalog by mutableStateOf(false)
    var requests by mutableStateOf(false)
    var smartTarget by mutableStateOf<Pin?>(null)
    var newPlaylist by mutableStateOf(false)
    val folders = PhonePlaylistFolders(this)
    var playlistFilter by mutableStateOf<String?>(null)
    var smart by mutableStateOf(false)
    var managingSections by mutableStateOf(false)
    var sectionDraft by mutableStateOf<FilteredSection?>(null)
    var smartInitial by mutableStateOf<SmartRules?>(null)
    var builder by mutableStateOf<MixSource?>(null)
    var byEar by mutableStateOf<ByEarVisit?>(null)
    var choices by mutableStateOf<String?>(null)
    var groupFirst by mutableStateOf<String?>(null)
    var taste by mutableStateOf(false)
    var filtering by mutableStateOf(false)
    val filterArtists = mutableStateMapOf<String, String>()
    var dnDraft by mutableStateOf<AccountRules?>(null)
    var serverPlaysAvailable by mutableStateOf<Boolean?>(null)
    var dnFilters by mutableStateOf(FilterSupport.Checking)
    var albumTransfers by mutableStateOf<String?>(null)
    var editions by mutableStateOf(false)
    var recap by mutableStateOf<Int?>(null)
    var weeklySettings by mutableStateOf(false)
    var weekly by mutableStateOf<WeeklyTab?>(null)
    var historyOpen by mutableStateOf(false)
    var gridTarget by mutableStateOf<LayoutTarget?>(null)
    var confirmLogout by mutableStateOf(false)
    var editing by mutableStateOf(false)
    var arrangingPins by mutableStateOf(false)
    var returnToPins by mutableStateOf(false)
    var opened by mutableStateOf(emptySet<String>())

    var source by mutableStateOf(BrowseSource(Destination.Home))
    // Establish TV focus once. Returning from details must leave it with the shelf.
    var initialFocus by mutableStateOf(television)
    var artistRevision by mutableIntStateOf(0)
    val artistPersonal = run {
        val rated = !television && context.getSharedPreferences("install", Context.MODE_PRIVATE)
            .getBoolean("interface.artist.rated", false)
        mutableStateOf(if (rated) ArtistSection.Rated else ArtistSection.Favorites)
    }

    var retry by mutableIntStateOf(0)
    var page by mutableStateOf(BrowsePage())
    val history = mutableStateListOf<ReturnPage>()
    var scroll by mutableStateOf(LazyListState())
    var restored by mutableStateOf<ReturnPage?>(null)
    var restoredRevision by mutableIntStateOf(-1)
    var expanded by mutableStateOf(false)
    var descendingPlaylists by mutableStateOf(false)
    var tool by mutableStateOf<PlaylistTool?>(null)
    var collections by mutableStateOf<CollectionSelection?>(null)
    var selection by mutableStateOf<TrackSelection?>(null)
    var batch by mutableStateOf<List<Track>?>(null)
    var ratingTrack by mutableStateOf<Track?>(null)
    var radioTrack by mutableStateOf<Track?>(null)
    var actions by mutableStateOf<Track?>(null)
    var words by mutableStateOf(false)

    var search by mutableStateOf("")
    // Keep the last submitted request separate from any unsubmitted edits in the field.
    var searchReturn by mutableStateOf<Pair<BrowseSource, String>?>(null)
    var libraryOnly by mutableStateOf(false)
    var searchCategory by mutableStateOf<Destination?>(null)
    var inlineCatalogAlbum by mutableStateOf<CatalogItem?>(null)
    var inlineCatalogSongRequest by mutableStateOf<CatalogRecording?>(null)

    var failed by mutableStateOf(false)
    var ready by mutableStateOf(false)
    var suggestions by mutableStateOf(false)
    var quickQueue by mutableStateOf(false)
    var restoreShortcut by mutableStateOf(false)
    var refocus by mutableIntStateOf(0)
    var themeRefresh by mutableIntStateOf(0)
    var access by mutableStateOf(account.libraryAccess)
    var membershipRevision by mutableIntStateOf(0)

    var loadedPeriods by mutableStateOf(emptyMap<HomeShelf, ChartPeriod>())
    var loadedHeadings by mutableStateOf(emptySet<HomeShelf>())
    var loadedShelves by mutableStateOf(emptyList<HomeShelf>())
    var extras by mutableStateOf(HomePicks())
    var pendingLink by mutableStateOf<Pair<Track, TrackLink>?>(null)

    var onResetPlayerOrigin: (() -> Unit)? = null

    fun openFiles(term: String = "") {
        fileSearch = BoardState().apply { saved = true; search(term, null) }
    }

    fun closeSettings() {
        settingsTopic.value = null
        settings = false
    }

    fun closePins() {
        returnToPins = television && arrangingPins
        arrangingPins = false
        editing = false
    }

    fun toggleSection(id: String) {
        opened = if (id in opened) opened - id else opened + id
    }

    fun go(
        section: Destination, item: Pin? = null, shelf: String? = null, replaceCopy: Boolean = false,
        neighbors: List<Pin> = emptyList(), columns: Int = 0, returnKey: String? = null, fromSmart: Boolean = false,
        fromDock: Boolean = false,
    ) {
        fileSearch = null
        catalog = false
        initialArtist = null
        lookup = null
        requests = false
        recap = null
        val tab = source.destination
        val fromSearch = !television && !account.offlineOnly && (tab == Destination.All || tab == searchCategory)
        val phoneSearch = fromSearch && source.searchable && source.section == null
        val localBrowse = account.offlineOnly || (!television && savedHome == true)
        if (phoneSearch && !localBrowse) {
            searchReturn = if (SongLink.present(search) || SongLink.present(source.query)) null else source to search
        }
        val openingSearch = !television && !localBrowse && section == Destination.All && item == null
        val resume = if (openingSearch) searchReturn else null
        if (item == null) {
            if (section == Destination.Playlists || tab == Destination.Playlists) folders.clear()
            searchCategory = resume?.first?.destination
        }
        if (!television && localBrowse && section == Destination.All && item == null) {
            quickQueue = false
            openFiles()
            return
        }
        if (localBrowse && (item != null || section !in listOf(
                Destination.Library, Destination.Downloads, Destination.Queue, Destination.Home
            ))
        ) {
            go(Destination.Library)
            board.saved = true
            board.block = when (item?.kind) {
                Kind.Album -> LibraryBlock.Albums
                Kind.Artist -> LibraryBlock.Artists
                Kind.Genre -> LibraryBlock.Genres
                Kind.Playlist, Kind.Smart, Kind.LocalSmart -> LibraryBlock.Playlists
                null -> LibraryBlock.entries.firstOrNull { it.destination == section } ?: LibraryBlock.Tracks
                else -> LibraryBlock.Tracks
            }
            board.selected = when (item?.kind) {
                Kind.Album, Kind.Artist -> item.copy(id = "id:" + item.id).key
                Kind.Genre -> item.copy(id = item.id.lowercase()).key
                Kind.Playlist, Kind.Smart, Kind.LocalSmart -> item.key
                else -> null
            }
            return
        }
        refocus = 0
        quickQueue = false
        restoreShortcut = false
        onResetPlayerOrigin?.invoke()
        if (section == Destination.Home && item == null) {
            downloadedBoard.reset()
            if (store != null && !store.online) savedHome = true
        }
        if (section == Destination.Library && tab in listOf(Destination.Home, Destination.Queue, Destination.Discover)) {
            board.reset()
            board.online.clear()
        }
        if (!replaceCopy && item != null && tab == section && (fromSmart || ready && !failed || neighbors.isNotEmpty())) {
            if (history.size == 8) history.removeAt(0)
            val run = DetailSequence.start(item, neighbors, source, page.picks, page.next)
            val anchor = if (shelf != null && columns > 0 && run != null)
                ShelfPosition.capture(scroll, shelf, columns, run.sourceIndex) else null
            history.add(
                ReturnPage(
                    source, page, scroll, shelf, returnKey ?: item.key, guide, releasePages, run, anchor,
                    reload = !ready || failed && page.next == null, fromSmart = fromSmart, byEar = byEar
                )
            )
        } else if (!replaceCopy) history.clear()
        byEar = null
        exploring = false
        guide = null
        releasePages = emptyList()
        restored = null
        scroll = LazyListState()
        // A pinned category can share its destination with Search while owning a different query.
        val keepQuery = !fromDock && (tab == section || source.searchable && source.section == null &&
            tab in Destination.library && (section in Destination.library || section == Destination.Downloads))
        if (openingSearch) search = resume?.second.orEmpty()
        else if (fromDock || tab != section) search = if (keepQuery) source.query else ""
        page = BrowsePage()
        ready = false
        failed = false
        source = resume?.first ?: BrowseSource(
            section, item, if (!openingSearch && keepQuery) source.query else "", source.artistScope,
            collectionSort = if (!television && item == null && section == Destination.Genres) LibrarySort(LibraryField.Genre) else null
        )
        expanded = false
        editing = false
        arrangingPins = false
        returnToPins = false
        retry++
    }

    fun selectRoot(destination: Destination) {
        val tab = source.destination
        val detail = source.detail
        val fromSearch = !television && !account.offlineOnly && (tab == Destination.All || tab == searchCategory)
        val phoneSearch = fromSearch && source.searchable && source.section == null
        if (television || account.offlineOnly || savedHome == true) {
            visits.clear()
            go(destination)
            return
        }
        val category = !source.returnHome && source.section == null &&
            (tab in Destination.library || tab == Destination.Added)
        if (category && fromSearch) {
            val root = Destination.All
            if (root == destination && (requests || recap != null)) {
                requests = false
                recap = null
                return
            }
            val draft = if (phoneSearch) search else source.query
            if (root != destination && history.none { it.fromSmart } &&
                !SongLink.present(source.query) && !SongLink.present(draft)
            ) {
                val list = if (detail == null && ready && !failed && scroll.canScrollBackward &&
                    !source.usesPlayHistory && !source.hasLibraryFilters && source.account == null &&
                    tab in listOf(Destination.Albums, Destination.Artists, Destination.Genres, Destination.Tracks)
                ) ScrolledList(page, scroll) else null
                visits[root] = LibraryVisit(source, history.toList(), draft, list)
            } else visits.remove(root)
        }
        val visit = visits.remove(destination)
        go(destination, fromDock = true)
        if (visit != null) {
            history.addAll(visit.parents.map { parent ->
                if (parent.source.usesPlayHistory || parent.source.isSmartPlaylist || parent.source.destination == Destination.Favorites)
                    parent.copy(reload = true) else parent
            })
            source = visit.source
            search = visit.draft
            if (destination == Destination.All) searchCategory = visit.source.destination
            visit.list?.let {
                page = it.page
                scroll = it.scroll
                ready = true
                restoredRevision = retry
            }
        }
    }

    fun browseList(next: BrowseSource, anchor: String) {
        if (account.offlineOnly) return
        val parent = ReturnPage(source, page, scroll, anchor, anchor, guide, reload = !ready || failed)
        go(next.destination)
        history.add(parent)
        source = next
    }

    fun browseSection(section: FilteredSection) = browseList(section.source(source.isHome), section.key)

    fun advance(step: Int) {
        val parent = history.lastOrNull() ?: return
        val next = parent.run?.moved(step) ?: return
        // Read both sides from live state. A remembered callback can outlive the detail it first rendered.
        if (parent.run.current.key != source.detail?.key) return
        history[history.lastIndex] = parent.copy(key = next.current.key, run = next)
        val position = source
        go(position.destination, next.current, replaceCopy = true)
        source = position.copy(detail = next.current)
        albumTurn.commit(next.current, retry)?.let { page = it }
        refocus = step
    }

    fun backToList() {
        refocus = 0
        val parent = history.removeLastOrNull() ?: return go(source.destination)
        if (parent.fromSmart) smart = true
        source = parent.source
        page = parent.page
        guide = parent.guide
        byEar = parent.byEar?.also { if (television) it.restoreFocus = ByEarVisit.Control.Browse }
        releasePages = parent.releasePages
        scroll = parent.run?.let { parent.anchor?.returning(parent.scroll, it.sourceIndex) } ?: parent.scroll
        if (parent.source.destination == Destination.Library && parent.source.detail == null && parent.run != null)
            board.returning(parent.run)
        ready = true
        failed = false
        restored = parent.takeIf { it.shelf != null }
        retry++
        if (!parent.reload) restoredRevision = retry
    }

    fun leaveSection() {
        val key = source.section?.key ?: if (source.returnHome) history.lastOrNull()?.shelf else null
        if (key == null || history.lastOrNull()?.shelf != key) {
            go(if (source.returnHome) Destination.Home else Destination.Library)
            return
        }
        if (!source.returnHome) {
            board.from = null
            board.filtered = key
            board.focus = key
        }
        backToList()
    }

    fun libraryChanged() {
        visits.clear()
        for (i in history.indices) history[i] = history[i].copy(reload = true)
        if (source.albumView !in access?.views().orEmpty()) source = source.copy(albumView = AlbumView.Mine)
        restored = null
        membershipRevision++
        if (!account.offlineOnly && source.destination != Destination.Downloads && !editing) retry++
    }

    // Home stays mounted under discovery pages. Cancel a pending pin when its
    // controls disappear, including a response racing the next composition.
    fun boardVisible() = !(source.isHome && store != null && savedHome == true) && !account.offlineOnly &&
        !settings && !editing && !expanded && !historyOpen && !requests && !quickQueue &&
        guide == null && !exploring && !catalog && !playlistDiscovery && byEar == null &&
        weekly == null && !weeklySettings && choices == null && !taste && recap == null

    fun pinsVisible(foreground: Boolean) = source.isHome && foreground && boardVisible()

    fun managePlaylist(pin: Pin) {
        if (pin.kind == Kind.Playlist) {
            if (television) tool = PlaylistTool.ManageOnTV(pin) else go(source.destination, pin)
        } else if (pin.hasCoverEditor) {
            smartTarget = pin
            smart = true
        }
    }

    fun playlistEdited(dirty: Boolean) {
        if (dirty) {
            visits.values.removeAll { it.source.destination == Destination.Playlists }
            board.invalidate(LibraryBlock.Playlists)
        }
        if (dirty && (source.destination == Destination.Playlists || source.destination == Destination.All ||
                source.detail?.kind == Kind.Playlist || source.isHome)
        ) {
            history.clear()
            restored = null
            retry++
        }
    }

    fun openShortcut(action: DiscoverBlock, requestsAllowed: Boolean) {
        when (action) {
            DiscoverBlock.Week -> weekly = WeeklyTab.Week
            DiscoverBlock.Further -> weekly = WeeklyTab.Further
            DiscoverBlock.Later -> weekly = WeeklyTab.Later
            DiscoverBlock.Past -> weekly = WeeklyTab.Past
            DiscoverBlock.Year -> recap = 0
            DiscoverBlock.Settings -> weeklySettings = true
            DiscoverBlock.Playlist -> { playlistChoices = null; playlistDiscovery = true }
            DiscoverBlock.Charts -> { chartStart = ExploreSection.Popular; chartPeriod = ChartPeriod.Month; exploring = true }
            DiscoverBlock.ByEar -> byEar = ByEarVisit(page.soundSeed ?: library.current)
            DiscoverBlock.Taste -> taste = true
            DiscoverBlock.Requests -> if (requestsAllowed) requests = true
            else -> Unit
        }
    }
}

internal class LibraryFrame(
    val state: LibraryState,
    val foreground: Boolean,
    val adaptive: AdaptiveLayoutMetrics,
    val offline: DownloadState?,
    val ledger: FeedbackLedger?,
    val queueStore: SavedQueues?,
    val focus: FocusManager,
    val coverStore: Portraits?,
    val boardLanguage: AppLanguage,
    val current: Track?,
    val queue: List<Track>,
    val now: Int,
    val playing: Boolean,
    val custom: PlayerGrid?,
    val activeLayout: LayoutTarget,
    val lyricPanel: LyricPanel,
    val showRequests: Boolean,
    val allowSuggestions: Boolean,
    val fromSearch: Boolean,
    val phoneSearch: Boolean,
    val inlineCatalogEnabled: Boolean,
    val inlineCatalog: InlineCatalogState,
    val downloadedHome: Boolean,
    val onBoard: Boolean,
    val localOnly: Boolean,
    val phoneOffline: Boolean,
    val discover: Boolean,
    val tab: Destination,
    val detail: Pin?,
    val sequence: DetailSequence?,
    val continuation: DetailSequence.Request?,
    val pending: DetailSequence.Request?,
    val tracks: List<Track>,
    val album: AlbumDetails,
    val showRatings: MutableState<Boolean>,
    val more: Continuation?,
    val requested: List<HomeShelf>,
    val headings: Set<HomeShelf>,
    val periods: Map<HomeShelf, ChartPeriod>,
    val pinCovers: PinnedCovers?,
    val shelfUpdates: Boolean,
    val picks: List<Pick>,
    val visible: List<HomeShelf>,
    val selectable: CollectionSelection?,
    val genreSuggestion: DiscoverGuide?,
    val discoverNotice: String?,
    val resultDisplay: LibraryPageDisplay,
    val searchDisplay: SearchDisplayPreference?,
    val categoryGrid: Boolean,
    val categoryHeader: Boolean,
    val categoryMode: Boolean,
    val searchPage: Boolean,
    val playlistBrowser: Boolean,
    val playlistShelves: PlaylistShelves?,
    val playlistSelection: List<Pick>,
    val playPlaylist: ((Pin, Boolean) -> Unit)?,
    val phoneArtist: Boolean,
    val artistOverview: Boolean,
    val phoneAlbum: Boolean,
    val compareAlbum: Boolean,
    val missingAlbum: List<MissingAlbumSong>,
    val songRequests: SongRequests?,
    val albumRows: PlaylistRows?,
    val displayedAlbum: List<Track>,
    val albumNext: Continuation?,
    val phonePlaylist: Boolean,
    val playlist: PlaylistRows?,
    val playlistRows: List<Track>,
    val savedBatch: List<Track>,
    val playlistOrder: List<PlaylistSlot>?,
    val reviewMissing: Boolean,
    val playlistNext: Continuation?,
    val daily: DailyMix?,
    val phoneDaily: Boolean,
    val phoneRadio: Boolean,
    val shownSongs: List<Track>,
    val inlineSongs: InlineRows,
    val collectionRows: InlineRows?,
    val inline: InlineSelection?,
    val playingRow: Int?,
    val categoryOptions: Boolean,
    val saveAccountPlaylist: AccountRules?,
    val savePlaylistOptions: Boolean,
    val quickFilters: Boolean,
    val categoryColumns: Int,
    val canSaveFilter: Boolean,
    val document: PlaylistDocument?,
    val playlistEdits: PhonePlaylistEditing,
    val guideVisit: ExploreVisit?,
    val showDiscoveryPage: Boolean,
    val floatingDock: Boolean,
    val musicHistory: MutableState<QuickHistory>,
    val localSongs: List<Track>,
    val localQuery: String,
    val matches: List<Track>?,
    val mayOffer: Boolean,
    val importStage: ImportStage?,
    val headerFocus: FocusRequester,
    val recorded: Long,
    val smartRead: Long,
    val collapsePlayer: () -> Unit,
    val playerOriginState: MutableState<PlayerOrigin?>,
    val playerQueueState: MutableState<Boolean>,
    val timerOpenState: MutableState<Boolean>,
    val artworkState: MutableState<Boolean>,
    val availabilityState: MutableState<PlaylistAvailability>,
    val startSelectingState: MutableState<Boolean>,
    val shufflingState: MutableState<ShuffleRequest?>,
    val shuffleErrorState: MutableState<ShuffleRequest?>,
    val loadingMoreState: MutableState<Boolean>,
    val smartPreviewState: MutableState<Pair<Int, List<Track>>>,
    val smartLimitState: MutableState<Boolean>,
    val boardRefreshState: MutableIntState,
    val refreshingState: MutableState<Boolean>,
    val refreshNoticeState: MutableState<InterfaceLabel?>,
    val fullVisualState: MutableState<Visualizer?>,
    val refreshShelvesState: MutableState<List<HomeShelf>>,
    val shelfRevisionState: MutableIntState,
    val loadingShelvesState: MutableState<Boolean>,
    val focusedPagerState: MutableState<HomeShelf?>,
    val pagingState: MutableState<HomeShelf?>,
    val pageErrorState: MutableState<HomeShelf?>,
    val categoryPanelState: MutableState<CategoryPanel?>,
    val searchSongActionsState: MutableState<Boolean>,
    val genreMinimumState: MutableIntState,
    val smartDeletionState: MutableState<SmartDeletion?>,
    val showingSongsState: MutableState<Boolean>,
    val localFilterState: MutableState<FeedbackField?>,
    val shelfState: MutableState<OfflineShelf>,
    val offlineFilterState: MutableState<String>,
    val downloadToolsState: MutableState<Boolean>,
    val pinPlaybackState: MutableState<PinPlayback?>,
    val pageRetryState: MutableState<Boolean>,
    val pageFailedState: MutableState<Boolean>,
    val weeklyNoticeState: MutableState<InterfaceLabel?>,
    val pendingListenState: MutableState<RecentListen?>,
    val listenRequestState: MutableState<LibraryPlayer.PlayRequest?>,
    val listenActionState: MutableState<ListenAction>,
    val shelfSongMenu: @Composable (Track) -> Unit,
) {
    var playerOrigin by playerOriginState
    var playerQueue by playerQueueState
    var timerOpen by timerOpenState
    var artwork by artworkState
    var availability by availabilityState
    var startSelecting by startSelectingState
    var shuffling by shufflingState
    var shuffleError by shuffleErrorState
    var loadingMore by loadingMoreState
    val smartPreview by smartPreviewState
    val smartLimit by smartLimitState
    var boardRefresh by boardRefreshState
    var refreshing by refreshingState
    var refreshNotice by refreshNoticeState
    var fullVisual by fullVisualState
    var refreshShelves by refreshShelvesState
    var shelfRevision by shelfRevisionState
    val loadingShelves by loadingShelvesState
    var focusedPager by focusedPagerState
    var paging by pagingState
    var pageError by pageErrorState
    var categoryPanel by categoryPanelState
    var searchSongActions by searchSongActionsState
    var genreMinimum by genreMinimumState
    var smartDeletion by smartDeletionState
    var showingSongs by showingSongsState
    var localFilter by localFilterState
    var shelf by shelfState
    var offlineFilter by offlineFilterState
    var downloadTools by downloadToolsState
    var pinPlayback by pinPlaybackState
    var pageRetry by pageRetryState
    var pageFailed by pageFailedState
    var weeklyNotice by weeklyNoticeState
    var pendingListen by pendingListenState
    var listenRequest by listenRequestState
    var listenAction by listenActionState

    fun go(
        section: Destination, item: Pin? = null, shelf: String? = null, replaceCopy: Boolean = false,
        neighbors: List<Pin> = emptyList(), columns: Int = 0, returnKey: String? = null, fromSmart: Boolean = false,
        fromDock: Boolean = false,
    ) = state.go(section, item, shelf, replaceCopy, neighbors, columns, returnKey, fromSmart, fromDock)

    fun playerPane(pane: PlayerPane) {
        state.expanded = pane != PlayerPane.Mini
        playerQueue = pane == PlayerPane.Queue
    }

    fun openPlayerFrom(control: PlayerOrigin) {
        if (state.television) playerOrigin = control
        if (control == PlayerOrigin.Lyrics) state.words = true else state.expanded = true
    }

    fun reloadShelves(rows: List<HomeShelf>) {
        // If a fetch is still outstanding, restart it with both sets of requests.
        refreshShelves = if (!loadingShelves) rows else if (refreshShelves.isEmpty()) requested
        else (refreshShelves + rows).distinct()
        shelfRevision++
    }

    fun refreshPreferences() {
        val affected = requested.filter { it.weekly != null || it.personal }
        if (affected.isNotEmpty()) reloadShelves(affected)
    }

    fun refreshBoard() {
        if (refreshing || loadingShelves || loadingMore || !state.ready) return
        state.restored = null
        shuffling = null
        shuffleError = null
        refreshNotice = null
        refreshing = true
        boardRefresh++
        if (state.source.isHome || discover) state.themeRefresh++
        if (state.source.isHome && coverStore != null) coverStore.sharedCoverRevision++
        if (requested.isNotEmpty()) reloadShelves(requested)
    }

    fun sortCategory(next: LibrarySort) {
        focus.clearFocus()
        categoryPanel = null
        state.source = state.source.withSort(next)
        state.restored = null
        state.page = BrowsePage()
        state.ready = false
        state.failed = false
        state.scroll = LazyListState()
        state.retry++
    }

    fun shuffleControl(shelf: HomeShelf?) = when {
        shuffling?.let { it.shelf == shelf } == true -> ShuffleControl.Cancel
        shuffleError?.let { it.shelf == shelf } == true -> ShuffleControl.Retry
        else -> ShuffleControl.Start
    }

    fun shuffle(songs: List<Track>, query: BrowseSource?, shelf: HomeShelf? = null) {
        val cancel = shuffling?.let { it.shelf == shelf } == true
        shuffleError = null
        shuffling = if (cancel || query == null) null else ShuffleRequest(query, shelf, state.library.requestPlay())
        if (!cancel && query == null) state.library.playShuffled(songs)
    }

    fun choose(position: Int, shelf: String, rows: List<Pick>, columns: Int = 0) {
        val pick = rows[position]
        shuffling = null
        if ((state.source.isHome || tab == Destination.Discover) && detail == null && pick.pin.kind == Kind.Radio) {
            val candidates = if (state.source.isHome) state.extras.stations else state.page.guides
            candidates.firstOrNull { it.station?.key == pick.pin.key }?.let { state.guide = it; return }
        }
        if (pick.pin.kind == Kind.Genre && (discover || state.source.isHome && pick.shelf == HomeShelf.Genres.title)) {
            genreGuide(pick.pin.id)?.let { state.guide = it; return }
        }
        if (pick.pin.directTrack == null) {
            go(tab, pick.pin, shelf, neighbors = rows.map { it.pin }, columns = columns)
            if (state.source.detail == pick.pin) pick.dailyMixPage?.let { selected ->
                // Reuse the normal Back path so opening a live shelf needs no second read.
                state.page = BrowsePage(selected)
                state.ready = true
                state.restoredRevision = state.retry
                if (state.store != null) state.home.rememberBatch(pick.pin, selected.tracks)
            }
            return
        }
        val next = visible.firstOrNull { it.title == pick.shelf }?.let(state.extras::continuation)
        shelfSong(rows, position, picks, next)?.let { state.library.play(it.tracks, it.index, it.next) }
    }

    fun submitSearch(
        scope: ArtistScope = state.source.artistScope, rules: SmartRules = state.source.rules,
        category: Destination = tab, rememberTerm: Boolean = false,
        group: AccountRules? = state.source.account.takeIf { category == tab },
        order: ServerOrder? = state.source.serverOrder.takeIf { category == tab },
    ) {
        if (!state.television) focus.clearFocus()
        if (SongLink.present(state.search)) {
            if (phoneSearch && state.libraryOnly) return
            state.search = SongLink.extract(state.search).orEmpty()
            state.pendingSong = state.search
            return
        }
        if (phoneSearch) state.searchCategory = category
        if (rememberTerm) state.home.rememberSearch(state.search, category, scope)
        state.scroll = LazyListState()
        state.restored = null
        if (!state.source.returnHome) state.history.clear()
        state.page = BrowsePage()
        state.ready = false
        state.failed = false
        state.source = BrowseSource(
            category, query = state.search.trim(), artistScope = scope, filter = rules.filter,
            matchAny = rules.any, conditions = rules.extras, groups = rules.groups,
            returnHome = state.source.returnHome, account = group, serverOrder = order,
            collectionSort = state.source.collectionSort.takeIf { category == tab },
            albumView = if (category == tab) state.source.albumView else AlbumView.Mine
        )
        state.retry++
    }

    fun follow(song: Track, link: TrackLink) {
        state.actions = null
        val target = link.target(song)
        if (target != null) {
            state.expanded = false
            playerQueue = false
            go(tab, target)
        } else state.pendingLink = song to link
    }

    fun feedbackChanged() {
        if (!state.television && detail?.kind == Kind.Artist) state.artistRevision++
        state.board.invalidate(LibraryBlock.Favorites)
        if (detail?.kind == Kind.Album) album.ratingRevision++
        else if (state.source.isHome) {
            val rows = requested.filter { it == HomeShelf.Favorites || it == HomeShelf.Rated }
            if (rows.isNotEmpty()) reloadShelves(rows)
        } else if (detail?.kind == Kind.Smart || detail?.kind == Kind.LocalSmart || tab == Destination.Favorites ||
            state.source.rules.active || state.source.account != null || state.source.artistSection.personal
        ) state.retry++
    }

    fun lookupListen(event: RecentListen, action: ListenAction) {
        listenAction = action
        listenRequest = if (event.isAlbum || action == ListenAction.Options) null else state.library.requestPlay()
        pendingListen = event
    }

    fun changeArtist(section: ArtistSection, release: LibraryRelease) {
        state.page = BrowsePage()
        state.ready = false
        state.failed = false
        state.source = state.source.copy(artistSection = section, release = release)
        state.scroll = LazyListState()
        state.restored = null
        state.retry++
    }

    fun resizePage(columns: Int) {
        val page = tab.categoryDisplayPage
        state.pages.save(mapOf(page to state.pages[page].copy(columns = columns)))
        state.scroll = LazyListState()
    }
}
