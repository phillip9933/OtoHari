package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.home.HomeEditor
import app.otohari.home.DiscoverEditor
import app.otohari.home.LibraryEditor
import app.otohari.home.LocalLayoutIcons
import app.otohari.home.LayoutIcons
import app.otohari.home.FilterCreator
import app.otohari.home.rememberHome
import app.otohari.home.rememberLibraryPages
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private enum class FilterSupport { Checking, Available, Unsupported, Retry }

private data class PinPlayback(val plan: HomeLayout.PinnedPlan, val play: LibraryPlayer.PlayRequest,
                               val songs: List<Track>? = null, val message: InterfaceLabel? = InterfaceLabel.PinPreparing)

private class ShuffleRequest(val source: BrowseSource, val shelf: HomeShelf?, val play: LibraryPlayer.PlayRequest)

private data class ReturnPage(
    val source: BrowseSource, val page: BrowsePage, val scroll: LazyListState,
    val shelf: String?, val key: String, val guide: DiscoverGuide?, val releasePages: List<GuideCursor> = emptyList(),
    val run: DetailSequence? = null, val anchor: ShelfPosition? = null, val reload: Boolean = false, val fromSmart: Boolean = false,
    val byEar: ByEarVisit? = null
)

// Park the parent sequence for Back and swipes. A scrolled list also needs its
// loaded pages and cursor, otherwise the loading row clamps the offset to zero.
private data class LibraryVisit(
    val source: BrowseSource, val parents: List<ReturnPage>, val draft: String,
    val list: ScrolledList?
)
private data class ScrolledList(val page: BrowsePage, val scroll: LazyListState)

@Composable
internal fun ColumnScope.Library(account: DroppedNeedle.Session, library: LibraryPlayer, television: Boolean, foreground: Boolean,
                                 onSurface: (ArtworkSurface) -> Unit, playlists: PlaylistLaunch, openPlayer: Boolean,
                                 playerOpened: () -> Unit, onSignOut: () -> Unit, fromMedia: Boolean = false) {
    val home = rememberHome(account, phone = !television)
    val context = LocalContext.current
    val portraits = remember(home.storageKey, context) { home.storageKey?.let { Portraits(context, it) } }
    val offline by library.preferences.offlineOnly.collectAsState()
    // Reset online browse data when switching modes, but keep the listener in
    // the same settings page. Closing settings still resets the next visit.
    val settingsOpen = remember(account) { mutableStateOf(false) }
    // Signal path chooses the topic while opening Settings. Reset it only on exit.
    val settingsTopic = remember(account) { mutableStateOf<SettingsTopic?>(null) }
    val settingsTab = remember(account, settingsOpen.value) { mutableStateOf(SettingsTab.Audio) }
    val handoff = rememberHandoff(home.storageKey, account, library, foreground && !offline, television)
    CompositionLocalProvider(LocalPortraits provides portraits, LocalLanguage provides rememberLanguage(),
        LocalHandoff provides handoff,
        LocalCatalogHome provides home,
        LocalOpenSetting provides { topic -> settingsTopic.value = topic; settingsOpen.value = true },
        LocalLayoutIcons provides remember { LayoutIcons(R.drawable.oh_symbol, R.drawable.oh_arrow_left,
            R.drawable.oh_sliders_horizontal, R.drawable.oh_plus, R.drawable.oh_chevron_down, R.drawable.oh_x,
            R.drawable.oh_grip_vertical, R.drawable.oh_ellipsis_vertical) }) {
        PhoneInterface(account, library, television) {
            key(offline) {
                // The output sheet must also open over a detail or editor that defers player navigation.
                var showOutput by remember(library) { mutableStateOf(false) }
                val openOutput = openPlayer && !television && PlayerLaunch.showOutput(fromMedia,
                    library.speakers?.connected == true, library.preview.status.value != null)
                LaunchedEffect(openOutput) {
                    if (openOutput) {
                        showOutput = true
                        playerOpened()
                    }
                }
                LibraryContent(account, library, television, foreground, onSurface, playlists, openPlayer && !openOutput,
                    playerOpened, onSignOut, home, settingsOpen, settingsTopic, settingsTab)
                if (showOutput) SpeakerDialog(library) { showOutput = false }
            }
        }
    }
}

@Composable
private fun ColumnScope.LibraryContent(account: DroppedNeedle.Session, library: LibraryPlayer, television: Boolean, foreground: Boolean,
                                       onSurface: (ArtworkSurface) -> Unit, playlists: PlaylistLaunch, openPlayer: Boolean,
                                       playerOpened: () -> Unit, onSignOut: () -> Unit, home: app.otohari.home.HomeModel,
                                       settingsOpen: MutableState<Boolean>, settingsTopic: MutableState<SettingsTopic?>,
                                       settingsTab: MutableState<SettingsTab>) {
    val context = LocalContext.current
    val signOut = {
        if (!television) home.storageKey?.let { PlaylistLaunch.remove(context, it) }
        home.forgetSession(account)
        onSignOut()
    }
    val board = remember(account) { BoardState() }
    val queueStore by library.savedQueues.collectAsState()
    // Null while browsing. Capture the Library availability filter when entering Saved queues.
    var libraryQueueFilter by remember(account) { mutableStateOf<Boolean?>(null) }
    var fileSearch by remember(account) { mutableStateOf<BoardState?>(null) }
    fun openFiles(term: String = "") {
        fileSearch = BoardState().apply { saved = true; search(term, null) }
    }
    val downloadedBoard = remember(account) { BoardState() }
    var savedHome by remember(account) { mutableStateOf<Boolean?>(true.takeIf { account.offlineOnly }) }
    val layout = home.layout
    val store = library.downloads
    val offline = store?.status?.collectAsState()?.value
    val ledger = store?.feedback?.collectAsState()?.value
    val applied = store?.feedbackStatus?.collectAsState()?.value?.applied ?: 0
    var lastApplied by remember(store) { mutableIntStateOf(applied) }
    LaunchedEffect(store, foreground, offline?.ready) {
        if (store != null && foreground && offline?.ready == true) {
            while (true) {
                store.syncFeedback()
                kotlinx.coroutines.delay(15000)
            }
        }
    }
    var downloadDraft by remember(account) { mutableStateOf<DownloadPolicy?>(null) }
    LaunchedEffect(store, foreground, home.storageKey, layout.smart, home.filters, offline?.ready, downloadDraft == null) {
        if (store != null && foreground && offline?.ready == true && home.storageKey != null && downloadDraft == null) {
            while (true) {
                store.syncIfDue(layout.smart, home.filters)
                kotlinx.coroutines.delay(60000)
            }
        }
    }
    var releasePages by remember(account) { mutableStateOf(emptyList<GuideCursor>()) }
    var guide by remember(account) { mutableStateOf<DiscoverGuide?>(null) }
    var allDiscoverLinks by remember(account) { mutableStateOf(false) }
    var genreSearch by remember(account) { mutableStateOf(false) }
    var playlistDiscovery by remember(account) { mutableStateOf(false) }
    var playlistChoices by remember(account) { mutableStateOf<List<PlaylistSeed>?>(null) }
    var lastSeed by remember(account) { mutableStateOf<String?>(null) }
    var exploring by remember(account) { mutableStateOf(false) }
    var chartPeriod by remember(account) { mutableStateOf(ChartPeriod.Month) }
    var chartStart by remember(account) { mutableStateOf(ExploreSection.Popular) }
    val guideVisit = remember(account, guide, exploring) {
        if (guide != null || exploring) ExploreVisit(chartStart, chartPeriod) else null
    }
    var selectedPick by remember(account) { mutableStateOf<WeeklyAlbum?>(null) }
    var initialArtist by remember(account) { mutableStateOf<CatalogArtist?>(null) }
    var pendingSong by remember(account) { mutableStateOf<String?>(null) }
    var restoreSearch by remember(account) { mutableStateOf(false) }
    var lookup by remember(account) { mutableStateOf<String?>(null) }
    var catalog by remember(account) { mutableStateOf(false) }
    val showRequests = serverRequestsAllowed
    var requests by remember(account) { mutableStateOf(false) }
    var smartTarget by remember(account) { mutableStateOf<Pin?>(null) }
    var newPlaylist by remember(account) { mutableStateOf(false) }
    var playlistFilter by remember(account) { mutableStateOf<String?>(null) }
    var smart by remember(account) { mutableStateOf(false) }
    var managingSections by remember(account) { mutableStateOf(false) }
    var sectionDraft by remember(account) { mutableStateOf<FilteredSection?>(null) }
    var smartInitial by remember(account) { mutableStateOf<SmartRules?>(null) }
    var builder by remember(account) { mutableStateOf<MixSource?>(null) }
    var byEar by remember(account) { mutableStateOf<ByEarVisit?>(null) }
    var choices by remember(account) { mutableStateOf<String?>(null) }
    var groupFirst by remember(account) { mutableStateOf<String?>(null) }
    var taste by remember(account) { mutableStateOf(false) }
    var filtering by remember { mutableStateOf(false) }
    val filterArtists = remember(account) { mutableStateMapOf<String, String>() }
    var dnDraft by remember(account) { mutableStateOf<AccountRules?>(null) }
    var serverPlaysAvailable by remember(account) { mutableStateOf<Boolean?>(null) }
    var dnFilters by remember(account) { mutableStateOf(FilterSupport.Checking) }
    var albumTransfers by remember(account) { mutableStateOf<String?>(null) }
    var editions by remember(account) { mutableStateOf(false) }
    var recap by remember(account) { mutableStateOf<Int?>(null) }
    var weeklySettings by remember(account) { mutableStateOf(false) }
    var weekly by remember(account) { mutableStateOf<WeeklyTab?>(null) }
    var historyOpen by remember(account) { mutableStateOf(false) }
    var settings by settingsOpen
    fun closeSettings() {
        settingsTopic.value = null
        settings = false
    }
    var gridTarget by remember(account) { mutableStateOf<LayoutTarget?>(null) }
    var fullPreview by remember(gridTarget) { mutableStateOf(false) }
    val overrideTarget by library.preferences.layoutOverride.collectAsState()
    val activeLayout = overrideTarget ?: windowTarget(television)
    val adaptive = rememberAdaptiveLayoutMetrics(television)
    var confirmLogout by remember { mutableStateOf(false) }
    LaunchedEffect(offline?.expired) { if (offline?.expired == true) signOut() }
    if (confirmLogout) AlertDialog(onDismissRequest = { confirmLogout = false },
        title = { Text("Sign out?") }, text = { Text("Downloads, pending listens and unsynced song changes for this sign-in will be removed from this device.") },
        confirmButton = { Key("Sign out") { confirmLogout = false; signOut() } },
        dismissButton = { Key("Cancel") { confirmLogout = false } })
    var editing by remember(account) { mutableStateOf(false) }
    var arrangingPins by remember(account) { mutableStateOf(false) }
    var returnToPins by remember(account) { mutableStateOf(false) }
    fun closePins() {
        returnToPins = television && arrangingPins
        arrangingPins = false
        editing = false
    }
    var opened by remember(account) { mutableStateOf(emptySet<String>()) }
    fun toggleSection(id: String) {
        opened = if (id in opened) opened - id else opened + id
    }
    var source by remember { mutableStateOf(BrowseSource(Destination.Home)) }
    // Establish TV focus once. Returning from details must leave it with the shelf.
    var initialFocus by remember(account) { mutableStateOf(television) }
    val downloadedHome = source.isHome && store != null && savedHome == true
    LaunchedEffect(account, home.storageKey, foreground, source.isHome, historyOpen, downloadedHome) {
        if (foreground && source.isHome && !historyOpen && !downloadedHome) {
            try { home.checkYear(account) }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { signOut() }
            catch (_: Exception) { /* Optional. Home remains usable offline. */ }
        }
    }
    val tab = source.destination
    val detail = source.detail
    var showingSongs by remember(source.detail?.id, source.artistSection) { mutableStateOf(false) }
    var artistRevision by remember(account) { mutableIntStateOf(0) }
    val artistPersonal = remember(account) {
        val rated = !television && context.getSharedPreferences("install", android.content.Context.MODE_PRIVATE)
            .getBoolean("interface.artist.rated", false)
        mutableStateOf(if (rated) ArtistSection.Rated else ArtistSection.Favorites)
    }
    val onBoard = tab == Destination.Library && detail == null
    val localOnly = tab == Destination.Downloads && detail == null
    var retry by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf(BrowsePage()) }
    var smartPreview by remember(account, retry) { mutableStateOf(0 to emptyList<Track>()) }
    val turnScope = rememberCoroutineScope()
    val albumTurn = remember(account) { AlbumTurn(turnScope, account) }
    DisposableEffect(albumTurn, retry) {
        val revision = retry
        onDispose { albumTurn.discard(revision) }
    }
    val history = remember(account) { mutableStateListOf<ReturnPage>() }
    var scroll by remember { mutableStateOf(LazyListState()) }
    var restored by remember { mutableStateOf<ReturnPage?>(null) }
    var restoredRevision by remember { mutableIntStateOf(-1) }
    var expanded by remember { mutableStateOf(false) }
    var playerOrigin by remember(account, source) { mutableStateOf<PlayerOrigin?>(null) }
    var playerQueue by remember(account, expanded) { mutableStateOf(false) }
    fun playerPane(pane: PlayerPane) {
        expanded = pane != PlayerPane.Mini
        playerQueue = pane == PlayerPane.Queue
    }
    val collapsePlayer = playerReturn(expanded && !playerQueue && !television) { playerPane(PlayerPane.Mini) }
    val launchPlayer by rememberUpdatedState(openPlayer)
    var queueConnected by remember(library) { mutableStateOf(library.current != null) }
    var timerOpen by remember(library, expanded) { mutableStateOf(false) }
    var artwork by remember(library, expanded) { mutableStateOf(false) }
    val musicHistory = remember(library, artwork) { mutableStateOf(QuickHistory()) }
    val pages = rememberLibraryPages(home)
    val playlistGrid = pages[Destination.Playlists].grid
    var descendingPlaylists by remember(account) { mutableStateOf(false) }
    var availability by remember(account, detail?.key, offline?.ready) { mutableStateOf(PlaylistAvailability.All) }
    var tool by remember(account) { mutableStateOf<PlaylistTool?>(null) }
    var collections by remember(account) { mutableStateOf<CollectionSelection?>(null) }
    var startSelecting by remember(source) { mutableStateOf(false) }
    var selection by remember(account) { mutableStateOf<TrackSelection?>(null) }
    var batch by remember { mutableStateOf<List<Track>?>(null) }
    var ratingTrack by remember(account) { mutableStateOf<Track?>(null) }
    var radioTrack by remember { mutableStateOf<Track?>(null) }
    var actions by remember { mutableStateOf<Track?>(null) }
    var words by remember { mutableStateOf(false) }
    fun openPlayerFrom(control: PlayerOrigin) {
        if (television) playerOrigin = control
        if (control == PlayerOrigin.Lyrics) words = true else expanded = true
    }
    var search by remember(account) { mutableStateOf("") }
    // Keep the last submitted request separate from any unsubmitted edits in the field.
    var searchReturn by remember(account) { mutableStateOf<Pair<BrowseSource, String>?>(null) }
    var libraryOnly by remember(account) { mutableStateOf(false) }
    var searchCategory by remember(account) { mutableStateOf<Destination?>(null) }
    val fromSearch = !television && !account.offlineOnly && (tab == Destination.All || tab == searchCategory)
    val phoneSearch = fromSearch && source.searchable && source.section == null
    val inlineCatalogEnabled = phoneSearch && !libraryOnly && detail == null &&
        source.query.isNotBlank() && !SongLink.present(source.query) && tab.supportsInlineCatalog()
    val inlineCatalog = rememberInlineCatalog(account, inlineCatalogEnabled, source.query, tab, signOut)
    var inlineCatalogAlbum by remember(account) { mutableStateOf<CatalogItem?>(null) }
    var inlineCatalogSongRequest by remember(account) { mutableStateOf<CatalogRecording?>(null) }
    val focus = LocalFocusManager.current
    var smartLimit by remember(retry) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var now by remember { mutableIntStateOf(library.player.currentMediaItemIndex) }
    var suggestions by remember(account) { mutableStateOf(false) }
    val allowSuggestions = library.allowsSuggestions()
    var quickQueue by remember(account) { mutableStateOf(false) }
    PhoneRouteMotion(tab, detail?.key, settings, requests, playerQueue, quickQueue, expanded)
    var restoreShortcut by remember(account) { mutableStateOf(false) }
    var rendering by remember(library.player) { mutableStateOf(library.player.isPlaying) }
    var playing by remember { mutableStateOf(library.player.playWhenReady && library.player.playbackState != Player.STATE_ENDED) }
    var queue by remember { mutableStateOf(library.queue) }
    val player = library.player
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                rendering = p.isPlaying
                playing = p.playWhenReady && p.playbackState != Player.STATE_ENDED && p.playerError == null
                queue = library.queue
                now = p.currentMediaItemIndex
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    var refocus by remember { mutableIntStateOf(0) }
    fun go(section: Destination, item: Pin? = null, shelf: String? = null, replaceCopy: Boolean = false,
           neighbors: List<Pin> = emptyList(), columns: Int = 0, returnKey: String? = null, fromSmart: Boolean = false,
           fromDock: Boolean = false) {
        fileSearch = null
        catalog = false
        initialArtist = null
        lookup = null
        requests = false
        recap = null
        val localBrowse = account.offlineOnly || (!television && savedHome == true)
        if (phoneSearch && !localBrowse) {
            searchReturn = if (SongLink.present(search) || SongLink.present(source.query)) null else source to search
        }
        val openingSearch = !television && !localBrowse && section == Destination.All && item == null
        val resume = if (openingSearch) searchReturn else null
        if (item == null) searchCategory = resume?.first?.destination
        if (!television && localBrowse && section == Destination.All && item == null) {
            quickQueue = false
            openFiles()
            return
        }
        if (localBrowse && (item != null || section !in listOf(Destination.Library,
                Destination.Downloads, Destination.Queue, Destination.Home))) {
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
        playerOrigin = null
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
            history.add(ReturnPage(source, page, scroll, shelf, returnKey ?: item.key, guide, releasePages, run, anchor, reload = !ready || failed && page.next == null, fromSmart = fromSmart, byEar = byEar))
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
        source = resume?.first ?: BrowseSource(section, item, if (!openingSearch && keepQuery) source.query else "", source.artistScope,
            collectionSort = if (!television && item == null && section == Destination.Genres) LibrarySort(LibraryField.Genre) else null)
        expanded = false
        editing = false
        arrangingPins = false
        returnToPins = false
        retry++
    }
    val dockTabs = LocalInterface.current.tabs
    val visits = remember(account, dockTabs) { mutableMapOf<Destination, LibraryVisit>() }
    fun selectRoot(destination: Destination) {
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
                !SongLink.present(source.query) && !SongLink.present(draft)) {
                val list = if (detail == null && ready && !failed && scroll.canScrollBackward &&
                    !source.usesPlayHistory && !source.hasLibraryFilters && source.account == null &&
                    tab in listOf(Destination.Albums, Destination.Artists, Destination.Genres, Destination.Tracks))
                    ScrolledList(page, scroll) else null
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
    val sequence = if (detail != null) history.lastOrNull()?.run else null
    val continuation = sequence?.takeIf { it.nearEnd }?.request
    var pageRetry by remember(continuation) { mutableStateOf(false) }
    var pageFailed by remember(continuation) { mutableStateOf(false) }
    val pending = continuation?.takeIf { foreground && !expanded && !settings && !pageFailed && (it.automatic || pageRetry) }
    LaunchedEffect(account, pending) {
        val request = pending ?: return@LaunchedEffect
        val parent = history.lastOrNull() ?: return@LaunchedEffect
        if (parent.run?.request !== request) return@LaunchedEffect
        try {
            val more = parent.source.load(account, home.layout, request.cursor, parent.page.owned)
            ensureActive()
            // A swipe within the loaded page can move the selection while this read is in flight.
            val latest = history.lastOrNull() ?: return@LaunchedEffect
            val update = latest.run?.extending(request, more) ?: return@LaunchedEffect
            history[history.lastIndex] = latest.copy(run = update.run, page = latest.page.append(update.additions))
            if (pageRetry && update.run.next != null) refocus = 1
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { signOut() }
          catch (_: Exception) { pageFailed = true }
    }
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
        val parent = history.removeLastOrNull() ?: return go(tab)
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
    // Only an explicit refresh of the current board can reuse its rows. Navigation,
    // account changes and history removal start a different load.
    var boardRefresh by remember(account, retry) { mutableIntStateOf(0) }
    // Board pagination resets on navigation. A theme refresh belongs to the listener.
    var themeRefresh by remember(account) { mutableIntStateOf(0) }
    val follow by library.preferences.followsTheme.collectAsState()
    val offlineMode by library.preferences.offlineOnly.collectAsState()
    if (foreground && follow && !offlineMode && !account.offlineOnly) {
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        val offlineRoute = rememberConnection() == DeviceReport.Connection.Offline
        LaunchedEffect(account, offlineRoute, themeRefresh, dark) {
            if (offlineRoute) return@LaunchedEffect
            try {
                val theme = account.followedTheme(dark)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                library.preferences.applyAccountTheme(theme)
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { kotlinx.coroutines.currentCoroutineContext().ensureActive(); signOut() }
            catch (_: Exception) { /* Keep the last usable theme through outages. */ }
        }
    }
    var refreshing by remember(account, retry) { mutableStateOf(false) }
    var refreshNotice by remember(account, retry) { mutableStateOf<InterfaceLabel?>(null) }
    var access by remember(account) { mutableStateOf(account.libraryAccess) }
    var membershipRevision by remember(account) { mutableIntStateOf(0) }
    fun libraryChanged() {
        visits.clear()
        for (i in history.indices) history[i] = history[i].copy(reload = true)
        if (source.albumView !in access?.views().orEmpty()) source = source.copy(albumView = AlbumView.Mine)
        restored = null
        membershipRevision++
        if (!account.offlineOnly && source.destination != Destination.Downloads && !editing) retry++
    }
    LaunchedEffect(account, foreground, account.offlineOnly) {
        if (!foreground || account.offlineOnly) return@LaunchedEffect
        suspend fun reconcile(refresh: Boolean) {
            try {
                val latest = account.refreshAccess()
                val different = access != latest
                access = latest
                if (refresh || different) libraryChanged()
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { signOut() }
              catch (_: Exception) { /* Retain the last online account while reconnecting. */ }
        }
        reconcile(membershipRevision > 0)
        while (access != null && !account.offlineOnly) {
            account.libraryEvents().collect { reconcile(true) }
            kotlinx.coroutines.delay(60_000)
            reconcile(false)
        }
    }
    val recorded by library.historyRevision.collectAsState()
    var smartRead by remember(account, retry) { mutableLongStateOf(recorded) }
    var rebuildAccepted by remember(account, retry) { mutableStateOf(false) }
    LaunchedEffect(account, retry, boardRefresh) {
        if (restoredRevision == retry && boardRefresh == 0) return@LaunchedEffect
        val manual = boardRefresh > 0
        val keepRows = manual && ready && (!failed || page.next != null)
        if (!manual) {
            ready = false
            if (!albumTurn.committed(retry)) page = BrowsePage()
        }
        failed = false
        if (localOnly) { ready = true; return@LaunchedEffect }
        try {
            val profile = home.connect(account, rememberedPhone = store != null)
            home.storageKey?.let(library::connectQueue)
            queueConnected = true
            if (store != null && savedHome == null && (profile?.offline ?: !store.online)) savedHome = true
            if (!manual && retry == 0 && source.isHome) {
                val opening = library.preferences.startScreen.value
                if (opening == StartScreen.Player || launchPlayer) library.awaitQueueRestore()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (retry == 0 && source.isHome && !editing && !expanded && !settings) {
                    val local = (account.offlineOnly || profile?.offline == true) && store != null
                    val target = if (launchPlayer && library.current != null) StartScreen.Player
                        else opening.resolve(local, library.current != null, television)
                    when (target) {
                        StartScreen.Library, StartScreen.Player -> {
                            go(Destination.Library)
                            if (local) board.saved = true
                            expanded = target == StartScreen.Player
                            return@LaunchedEffect
                        }
                        StartScreen.Discover -> { go(if (account.offlineOnly) Destination.Library else Destination.Discover); return@LaunchedEffect }
                        else -> Unit
                    }
                }
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { signOut(); return@LaunchedEffect }
          catch (_: Exception) { queueConnected = true /* Browsing remains available without pin storage. */ }
        try {
            if (source.isHome && store != null && savedHome == true) {
                refreshing = false
                ready = true
                return@LaunchedEffect
            }
            val selected = source
            if (manual && selected.destination == Destination.Discover && selected.detail == null && !rebuildAccepted) {
                rebuildAccepted = account.requestDiscoverRefresh()
            }
            val mix = home.layout.mixes.firstOrNull { it.pin.key == selected.detail?.key }
            val smartList = home.layout.smart.firstOrNull { it.pin.key == selected.detail?.key }
            val atStart = library.historyRevision.value
            val loaded = (if (!manual) albumTurn.load(selected.detail, retry) else null)
                ?: selected.load(account, home.layout, includeDeck = DiscoverBlock.Deck in home.discover.sections,
                includeLounge = DiscoverBlock.Lounge in home.discover.sections,
                includeSmartPlaylists = true,
                smartPreview = if (!manual && !television && selected.isSmartPlaylist) { count, sample ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
                        ensureActive()
                        if (source == selected) smartPreview = count to sample
                    }
                } else null,
                radioExclude = if (manual && selected.detail?.kind == Kind.Radio)
                    page.page?.tracks.orEmpty().map { it.id } else emptyList())
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (selected.isSmartPlaylist) smartRead = atStart
            // A rebuild can acknowledge the request before any replacement rows exist.
            page = if (keepRows && loaded.progress?.refreshing == true) page.copy(progress = loaded.progress) else loaded
            if (rebuildAccepted) {
                if (loaded.progress?.refreshing != true) refreshNotice = InterfaceLabel.DiscoverRequested
                rebuildAccepted = false
            }
            val currentMix = loaded.page?.dailyMix
            if (currentMix != null) source = selected.copy(detail = currentMix)
            if (currentMix != null || selected.destination == Destination.Discover && selected.detail == null)
                home.refreshDailyMixes(loaded.picks, currentMix)
            home.rememberArt(loaded.picks, currentMix ?: selected.detail, loaded.page?.tracks.orEmpty(), loaded.page?.mix)
            if (smartList != null) store?.rememberMatches(smartList, loaded.page?.tracks.orEmpty())
            if (mix != null && store != null) home.rememberMix(mix, loaded.page?.tracks.orEmpty())
            if (store != null) (currentMix ?: selected.detail)?.let { home.rememberBatch(it, loaded.page?.tracks.orEmpty()) }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { signOut() }
          catch (_: SmartLimit) { failed = true; smartLimit = true }
          catch (_: Exception) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (keepRows) {
                refreshNotice = InterfaceLabel.HomeRefreshPrevious
                if (source.account?.usesClock == true && page.next != null) failed = true
            } else failed = true
        }
        refreshing = false
        ready = true
    }
    // Append to the same list so existing rows and their D-pad focus survive paging.
    var loadingMore by remember(retry) { mutableStateOf(false) }
    LaunchedEffect(retry, loadingMore) {
        val old = page
        val after = old.next
        if (loadingMore && after != null) {
            try {
                val selected = source
                val addition = selected.load(account, home.layout, after, old.owned, visibleTracks = old.page?.tracks)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                page = old.append(addition)
                failed = false
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { signOut() }
              catch (_: Exception) { failed = true }
            loadingMore = false
        }
    }
    // Home stays mounted under discovery pages. Cancel a pending pin when its
    // controls disappear, including a response racing the next composition.
    fun boardVisible() = !downloadedHome && !account.offlineOnly && foreground &&
        !settings && !editing && !expanded && !historyOpen && !requests && !quickQueue &&
        guide == null && !exploring && !catalog && !playlistDiscovery && byEar == null &&
        weekly == null && !weeklySettings && choices == null && !taste && recap == null
    fun pinsVisible() = source.isHome && boardVisible()
    val pinsActive = pinsVisible()
    var pinPlayback by remember(account, retry, pinsActive) { mutableStateOf<PinPlayback?>(null) }
    LaunchedEffect(pinPlayback?.play) {
        val request = pinPlayback ?: return@LaunchedEffect
        val plan = request.plan
        val songs = try {
            plan.load(account)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) {
              ensureActive()
              if (pinPlayback === request) signOut()
              return@LaunchedEffect
          } catch (_: Exception) { null }
        ensureActive()
        if (pinPlayback !== request) return@LaunchedEffect
        if (!pinsVisible() || !library.acceptPlay(request.play) || home.layout.playbackPlan(plan.pin) != plan ||
            library.listeningAlong.value != null || store?.online == false) {
            pinPlayback = null
            return@LaunchedEffect
        }
        if (songs.isNullOrEmpty()) {
            pinPlayback = request.copy(message = if (songs == null) InterfaceLabel.PinLoadError else InterfaceLabel.PinNoSongs)
            return@LaunchedEffect
        }
        if (plan.mix != null) {
            if (store != null) home.rememberMix(requireNotNull(plan.mix), songs)
        } else {
            home.rememberBatch(plan.pin, songs)
        }
        pinPlayback = request.copy(songs = songs, message = null)
        if (plan.mix == null && plan.pin.kind == Kind.Radio) library.startStation(Station(plan.pin), songs)
        else library.play(songs, 0)
    }
    var shuffling by remember(retry) { mutableStateOf<ShuffleRequest?>(null) }
    var observed by remember(library) { mutableLongStateOf(recorded) }
    LaunchedEffect(recorded, shuffling == null) {
        if (observed == recorded || shuffling != null) return@LaunchedEffect
        observed = recorded
        for (i in history.indices) {
            val parent = history[i]
            if (parent.source.usesPlayHistory || parent.source.isSmartPlaylist) history[i] = parent.copy(reload = true)
        }
        // Reload results from the first cursor. Already queued tracks retain their own snapshot.
        if (source.usesPlayHistory && !account.offlineOnly) retry++
    }
    var shuffleError by remember(retry) { mutableStateOf<ShuffleRequest?>(null) }
    fun shuffleControl(shelf: HomeShelf?) = when {
        shuffling?.let { it.shelf == shelf } == true -> ShuffleControl.Cancel
        shuffleError?.let { it.shelf == shelf } == true -> ShuffleControl.Retry
        else -> ShuffleControl.Start
    }
    fun shuffle(songs: List<Track>, query: BrowseSource?, shelf: HomeShelf? = null) {
        val cancel = shuffling?.let { it.shelf == shelf } == true
        shuffleError = null
        shuffling = if (cancel || query == null) null else ShuffleRequest(query, shelf, library.requestPlay())
        if (!cancel && query == null) library.playShuffled(songs)
    }
    LaunchedEffect(retry, shuffling) {
        val request = shuffling ?: return@LaunchedEffect
        try {
            val (selection, next) = request.source.shuffled(account)
            ensureActive()
            if (shuffling === request && library.acceptPlay(request.play))
                library.playShuffled(selection, next, server = true)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { signOut() }
          catch (_: Exception) { if (shuffling === request) shuffleError = request }
        if (shuffling === request) shuffling = null
    }
    val current = queue.getOrNull(now)
    val grids by library.preferences.grids.collectAsState()
    val timeline by library.preferences.timeline.collectAsState()
    val custom = remember(activeLayout, grids, timeline, television) {
        if (television) activeLayout.resolve(grids) else PlayerGrid.defaultGrid(activeLayout, grids, timeline)
    }
    val visual by library.preferences.visualizer.collectAsState()
    var fullVisual by remember(library, custom, current != null) { mutableStateOf<Visualizer?>(null) }
    val lyricPanel = remember(account, expanded, custom, visual, television) {
        LyricPanel(custom?.item(PlayerField.Lyrics)?.lyricsMode ?: LyricsMode.Artwork, television)
    }
    val overlayHeader = !television && custom?.overlayHeader == true && visual == Visualizer.None && !lyricPanel.open
    SideEffect {
        val visible = expanded && !playerQueue && !settings && gridTarget == null
        val finish = if (visible) custom?.item(PlayerField.Artwork)?.playerFinish else null
        val playerVisible = visible && current != null && !artwork && !words && !timerOpen && !suggestions && radioTrack == null
        onSurface(ArtworkSurface(current?.artworkId.orEmpty(), visible,
            !settings && (playerQueue || !expanded && (source.isQueue || quickQueue)), finish ?: PlayerFinish.Theme,
            fullPreview || playerVisible && (custom?.immersive == true || overlayHeader),
            fullscreenFireplace = playerVisible && custom?.immersive == true && !television))
    }
    var localFilter by remember(localOnly) { mutableStateOf<FeedbackField?>(null) }
    val phoneOffline = localOnly && !television
    var shelf by remember(localOnly) { mutableStateOf(OfflineShelf.Saved) }
    var offlineFilter by remember(localOnly, source.query) { mutableStateOf(source.query) }
    var downloadTools by remember(localOnly) { mutableStateOf(false) }
    val localSongs = if (localOnly) remember(offline?.songs, shelf, television) {
        offline?.songs.orEmpty().mapNotNull { if (television || shelf.includes(it)) it.track else null }
    } else emptyList()
    val localQuery = when {
        phoneOffline -> offlineFilter.trim()
        localOnly -> source.query.trim()
        else -> ""
    }
    var matches by remember(localSongs, localQuery) {
        mutableStateOf<List<Track>?>(localSongs.takeIf { localQuery.isEmpty() })
    }
    if (localQuery.isNotEmpty()) LaunchedEffect(localSongs, localQuery) {
        kotlinx.coroutines.delay(100)
        matches = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            DownloadSearch.savedSongs(localSongs, localQuery)
        }
    }
    val tracks = if (localOnly) remember(matches, localFilter, ledger) {
        val field = localFilter
        if (field == null) matches.orEmpty() else matches.orEmpty().filter { (ledger?.get(it.id, field)?.value ?: 0) > 0 }
    } else page.page?.tracks.orEmpty()
    val (album, showRatings) = rememberAlbumDetails(account, source, tracks, ready && !failed && page.next == null, signOut)
    val more = source.continuation(page.next, page.page?.extent)
    val discover = tab == Destination.Discover && detail == null
    val pendingBuild = page.progress?.takeIf {
        it.refreshing && discover && ready && foreground && !failed && !refreshing && refreshNotice == null &&
            !expanded && !settings && !editing && !historyOpen && !account.offlineOnly
    }
    LaunchedEffect(account, retry, boardRefresh, pendingBuild) {
        val build = pendingBuild ?: return@LaunchedEffect
        val generation = retry
        val manual = boardRefresh
        fun current() = generation == retry && manual == boardRefresh && page.progress === build && !refreshing
        try {
            val result = build.settled(account, DiscoverBlock.Deck in home.discover.sections,
                includeLounge = DiscoverBlock.Lounge in home.discover.sections)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!current() || account.offlineOnly) return@LaunchedEffect
            if (result == null) {
                refreshNotice = InterfaceLabel.DiscoverStillUpdating
            } else {
                page = result
                home.refreshDailyMixes(result.picks)
                home.rememberArt(result.picks)
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); if (current()) signOut() }
          catch (_: Exception) {
            ensureActive()
            if (current() && !account.offlineOnly) refreshNotice = InterfaceLabel.DiscoverUpdateFailed
        }
    }
    var importStage by remember(account, home.storageKey, discover) { mutableStateOf<ImportStage?>(null) }
    val mayOffer = discover && foreground && !home.importDismissed && home.canEdit && !settings && !historyOpen &&
        !expanded && !editing && !offlineMode && !account.offlineOnly && store?.online != false
    LaunchedEffect(account, home.storageKey, mayOffer, retry, boardRefresh) {
        if (!mayOffer) return@LaunchedEffect
        try {
            while (true) {
                val following = importStage != null && importStage != ImportStage.None
                val stage = account.discoverImportStage(following)
                ensureActive()
                if (importStage?.active == true && stage == ImportStage.Current) home.invalidateHistory()
                importStage = stage
                if (stage?.active != true) break
                kotlinx.coroutines.delay(30_000)
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); signOut() }
          catch (_: Exception) { ensureActive(); importStage = null }
    }
    val requested = when {
        downloadedHome -> emptyList()
        source.isHome -> layout.shelves
        discover && !ready && DiscoverBlock.Anniversaries in home.discover.sections -> emptyList()
        discover -> buildList {
            addAll(home.discover.sections.mapNotNull { it.preview })
            if (ready && home.discover.needsAnniversaries(page.picks)) add(HomeShelf.Anniversaries)
        }
        else -> emptyList()
    }
    val headings = if (discover) home.discover.sections.mapNotNull { block ->
        block.preview?.takeIf { home.discover.displays[block]?.preview == false }
    }.toSet() else requested.filter { it.canDeferPreview && home.displays[it.key]?.preview == false }.toSet()
    // Do not make a decorative refresh part of the board's loading state.
    val pinCovers = if (source.isHome && foreground && !account.offlineOnly && !downloadedHome && store?.online != false)
        PinnedCovers.needed(layout, headings) else null
    LaunchedEffect(account, home.storageKey, pinCovers, retry, boardRefresh) {
        val owner = home.storageKey ?: return@LaunchedEffect
        if (pinCovers == null) return@LaunchedEffect
        try {
            val baseline = home.layout
            val covers = pinCovers.load(account)
            ensureActive()
            if (home.storageKey == owner) {
                if (!editing) home.refreshPlaylistTitles(covers, baseline)
                home.rememberArt(covers.filter { it.pin in home.layout })
            }
        } catch (e: SessionExpired) {
            ensureActive()
            if (home.storageKey == owner) signOut()
        }
    }
    val periods = requested.filter { it.explore?.chart == true }.associateWith { shelf ->
        val style = if (discover) {
            home.discover.displays[DiscoverBlock.entries.firstOrNull { it.preview == shelf }]
        } else home.displays[shelf.key]
        style?.period ?: ChartPeriod.Month
    }
    var loadedPeriods by remember(account) { mutableStateOf(emptyMap<HomeShelf, ChartPeriod>()) }
    var loadedHeadings by remember(account) { mutableStateOf(emptySet<HomeShelf>()) }
    var loadedShelves by remember(account) { mutableStateOf(emptyList<HomeShelf>()) }
    var extras by remember(account) { mutableStateOf(HomePicks()) }
    var weeklyNotice by remember(account, extras.previews[HomeShelf.Week]?.weeklyRefresh) {
        mutableStateOf<InterfaceLabel?>(null)
    }
    var refreshShelves by remember(account, requested, retry) { mutableStateOf(emptyList<HomeShelf>()) }
    var shelfRevision by remember(account, requested, retry) { mutableIntStateOf(0) }
    var loadingShelves by remember(account, requested, retry, shelfRevision) { mutableStateOf(requested.isNotEmpty()) }
    fun reloadShelves(rows: List<HomeShelf>) {
        // If a fetch is still outstanding, restart it with both sets of requests.
        refreshShelves = if (!loadingShelves) rows else if (refreshShelves.isEmpty()) requested
            else (refreshShelves + rows).distinct()
        shelfRevision++
    }
    val coverStore = LocalPortraits.current
    fun refreshBoard() {
        if (refreshing || loadingShelves || loadingMore || !ready) return
        restored = null
        shuffling = null
        shuffleError = null
        refreshNotice = null
        refreshing = true
        boardRefresh++
        if (source.isHome || discover) themeRefresh++
        if (source.isHome && coverStore != null) coverStore.sharedCoverRevision++
        if (requested.isNotEmpty()) reloadShelves(requested)
    }
    LaunchedEffect(account, requested, headings, periods, retry, shelfRevision) {
        if (requested.isEmpty() || shelfRevision == 0 && restoredRevision == retry && requested == loadedShelves && headings == loadedHeadings && periods == loadedPeriods && extras.unavailable.isEmpty()) {
            loadingShelves = false
            return@LaunchedEffect
        }
        try {
            loadingShelves = true
            val subset = refreshShelves.takeIf { it.isNotEmpty() && requested == loadedShelves && headings == loadedHeadings && periods == loadedPeriods }
            val owner = home.storageKey
            val baseline = home.layout
            val result = account.homeBoard(subset ?: requested, baseline, headings, periods)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (home.storageKey != owner) return@LaunchedEffect
            if (!editing) home.refreshPlaylistTitles(result.picks, baseline)
            extras = if (subset == null) result else extras.replacing(result, keepUnavailable = true)
            home.refreshDailyMixes(result.picks)
            home.rememberArt(result.picks)
            loadedPeriods = periods
            loadedHeadings = headings
            loadedShelves = requested
        }
        catch (e: SessionExpired) { signOut() }
        finally { loadingShelves = false }
    }
    val shelfUpdates = source.isHome && !downloadedHome && !account.offlineOnly && foreground &&
        !settings && !editing && !expanded && !historyOpen && !loadingShelves && !refreshing &&
        requested == loadedShelves && headings == loadedHeadings && periods == loadedPeriods
    // The two server pages can finish in either order. Merge into the latest board,
    // including any songs paged into another shelf since this request began.
    if (shelfUpdates) {
        for (build in listOf(extras.homeBuild, extras.discoverBuild)) {
            LaunchedEffect(account, retry, shelfRevision, build) {
                if (build == null) return@LaunchedEffect
                val generation = shelfRevision
                try {
                    val result = build.settled(account)
                    ensureActive()
                    if (generation != shelfRevision || account.offlineOnly || loadingShelves) return@LaunchedEffect
                    extras = extras.replacing(result, keepUnavailable = true)
                    home.refreshDailyMixes(result.picks)
                    home.rememberArt(result.picks)
                } catch (_: SessionExpired) { ensureActive(); if (generation == shelfRevision) signOut() }
            }
        }
    }
    var focusedPager by remember(account, requested) { mutableStateOf<HomeShelf?>(null) }
    var paging by remember(account, requested, retry, shelfRevision) { mutableStateOf<HomeShelf?>(null) }
    var pageError by remember(account, requested, retry, shelfRevision) { mutableStateOf<HomeShelf?>(null) }
    LaunchedEffect(paging, retry, requested, shelfRevision) {
        val shelf = paging ?: return@LaunchedEffect
        val before = extras
        val generation = shelfRevision
        try {
            val cursor = before.continuation(shelf) ?: return@LaunchedEffect
            val visible = before.songs(shelf)
            val next = cursor.loadShelfPage(account, visible)
            ensureActive()
            if (generation == shelfRevision && extras.continuation(shelf) == cursor) {
                extras = extras.appending(shelf, cursor, next)
                // A slow page must not pull the remote back from a different control.
                if (television && focusedPager == shelf && shelf.key in opened) {
                    val songs = extras.songs(shelf)
                    val target = songs.getOrNull(visible.size)
                        ?: songs.lastOrNull()?.takeIf { extras.continuation(shelf) == null }
                    if (target != null) restored = ReturnPage(source, page, scroll, "rows:" + shelf.title, target.pin().key, null)
                }
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { signOut() }
          catch (_: Exception) { pageError = shelf }
          finally { paging = null }
    }
    var categoryPanel by remember(tab, phoneSearch) { mutableStateOf<CategoryPanel?>(null) }
    var searchSongActions by remember(source, phoneSearch) { mutableStateOf(false) }
    val searchDisplay = if (phoneSearch) rememberSearchDisplay(home.storageKey, tab, pages[tab]) else null
    val resultDisplay = searchDisplay?.value ?: pages[tab]
    val categoryGrid = resultDisplay.grid
    fun sortCategory(next: LibrarySort) {
        focus.clearFocus()
        categoryPanel = null
        source = source.withSort(next)
        restored = null
        page = BrowsePage()
        ready = false
        failed = false
        scroll = LazyListState()
        retry++
    }
    // DN returns the complete genre index. Filter it before selection, playback and display.
    var genreMinimum by remember(tab, phoneSearch) { mutableIntStateOf(0) }
    val picks = if (source.isHome) {
        if (requested != loadedShelves) emptyList() else extras.picks
    } else if (!television && !phoneSearch && tab == Destination.Genres && detail == null && genreMinimum > 0) {
        remember(page.picks, genreMinimum) { page.picks.filter { (it.genreTrackCount ?: 0) >= genreMinimum } }
    } else page.picks
    val genreSuggestion = if ((phoneSearch || television) && ready && !failed && tab == Destination.Genres &&
        search.trim() == source.query) {
        val offlineSearch = account.offlineOnly || store?.online == false
        remember(source, picks, libraryOnly, offlineSearch) {
            source.genreSearchGuide(picks, libraryOnly, offlineSearch)
        }
    } else null
    val boardLanguage = LocalLanguage.current.active
    val discoverNotice = if (discover) refreshNotice?.let { boardLanguage[it] } ?: page.progress?.notice(home.discover,
        empty = picks.isEmpty() && page.guides.isEmpty(), language = boardLanguage) else null
    val selectable = remember(picks, source.isHome, discover) {
        if (source.isHome || discover) null else CollectionSelection.from(picks)
    }
    val visible = if (source.isHome && requested.isNotEmpty())
        extras.sections(requested).filter { showRequests || it != HomeShelf.Requests } else emptyList()
    fun choose(position: Int, shelf: String, rows: List<Pick>, columns: Int = 0) {
        val pick = rows[position]
        shuffling = null
        if ((source.isHome || tab == Destination.Discover) && detail == null && pick.pin.kind == Kind.Radio) {
            val candidates = if (source.isHome) extras.stations else page.guides
            candidates.firstOrNull { it.station?.key == pick.pin.key }?.let { guide = it; return }
        }
        if (pick.pin.kind == Kind.Genre && (discover || source.isHome && pick.shelf == HomeShelf.Genres.title)) {
            genreGuide(pick.pin.id)?.let { guide = it; return }
        }
        if (pick.pin.directTrack == null) {
            go(tab, pick.pin, shelf, neighbors = rows.map { it.pin }, columns = columns)
            if (source.detail == pick.pin) pick.dailyMixPage?.let { selected ->
                // Reuse the normal Back path so opening a live shelf needs no second read.
                page = BrowsePage(selected)
                ready = true
                restoredRevision = retry
                if (store != null) home.rememberBatch(pick.pin, selected.tracks)
            }
            return
        }
        val next = visible.firstOrNull { it.title == pick.shelf }?.let(extras::continuation)
        shelfSong(rows, position, picks, next)?.let { library.play(it.tracks, it.index, it.next) }
    }

    fun submitSearch(scope: ArtistScope = source.artistScope, rules: SmartRules = source.rules,
                     category: Destination = tab, rememberTerm: Boolean = false,
                     group: AccountRules? = source.account.takeIf { category == tab },
                     order: ServerOrder? = source.serverOrder.takeIf { category == tab }) {
        if (!television) focus.clearFocus()
        if (SongLink.present(search)) {
            if (phoneSearch && libraryOnly) return
            search = SongLink.extract(search).orEmpty()
            pendingSong = search
            return
        }
        if (phoneSearch) searchCategory = category
        if (rememberTerm) home.rememberSearch(search, category, scope)
        scroll = LazyListState()
        restored = null
        if (!source.returnHome) history.clear()
        page = BrowsePage()
        ready = false
        failed = false
        source = BrowseSource(category, query = search.trim(), artistScope = scope, filter = rules.filter,
            matchAny = rules.any, conditions = rules.extras, groups = rules.groups, returnHome = source.returnHome, account = group, serverOrder = order,
            collectionSort = source.collectionSort.takeIf { category == tab },
            albumView = if (category == tab) source.albumView else AlbumView.Mine)
        retry++
    }
    @Composable
    fun showLibraryEditors(): Boolean {
        val creator: FilterCreator? = if (television) null else { rows, onHome, update ->
            NewLayoutFilter(home, rows, onHome, update)
        }
        if (managingSections || sectionDraft != null) {
            FilterManager(home, sectionDraft) { managingSections = false; sectionDraft = null }
            return true
        }
        if (editing && onBoard) {
            BackHandler { editing = false }
            LibraryEditor(home, { title, click -> Key(title, click = click) }, phone = !television, language = LocalLanguage.current.active,
                filterCreator = creator, pages = pages.takeUnless { television }) { editing = false }
            return true
        }
        if (editing && discover) {
            BackHandler { editing = false }
            DiscoverEditor(home, { title, click -> Key(title, click = click) }, language = LocalLanguage.current.active, showRequests = showRequests, phone = !television) { saved ->
                editing = false
                if (saved) {
                    if (DiscoverBlock.Deck in home.discover.sections && page.guides.none { it.block == DiscoverBlock.Deck }) retry++
                    opened = opened.filterNot { it.startsWith("discover.") }.toSet()
                    scroll = LazyListState()
                    restored = null
                }
            }
            return true
        }
        if (editing) {
            BackHandler { closePins() }
            HomeEditor(home, { title, click -> Key(title, click = click) }, { code, review ->
                HomeLayoutTransfer(code, television, review)
            }, phone = !television, filterCreator = creator,
                pinsOnly = arrangingPins, showRequests = showRequests, language = LocalLanguage.current.active) { saved ->
                val onlyPins = arrangingPins
                closePins()
                if (saved && !onlyPins) {
                    opened = emptySet()
                    scroll = LazyListState()
                    if (layout.recent != home.layout.recent) retry++
                }
            }
            return true
        }
        val draft = downloadDraft
        if (draft != null && store != null) {
            DownloadOptions(store, draft, layout.smart, home.filters, television, account) { downloadDraft = null }
            return true
        }
        dnDraft?.let { draft ->
            AccountEditor(account, draft, "", filterArtists.toMap(), "", signOut, { dnDraft = null },
                { next, _ -> dnDraft = next }, {
                    dnDraft = null
                    submitSearch(group = draft, rules = SmartRules())
                }, tab, phoneFilter = !television) { artist -> filterArtists[artist.id] = artist.title }
            return true
        }
        if (filtering) {
            TrackFilters(source.rules, tab == Destination.Favorites, { filtering = false }, advanced = true) {
                filtering = false
                submitSearch(rules = it, order = null)
            }
            return true
        }
        return false
    }
    if (showLibraryEditors()) return
    val showDiscoveryPage = television || (!expanded && !quickQueue && !settings && !requests)
    @Composable
    fun ColumnScope.discoveryDock(leave: () -> Unit) {
        if (current != null) MiniPlayer(account, library, current, playing, foreground, touch = true,
            expand = { expanded = true }, queue = { quickQueue = true }, restoreShortcut = false, restored = {})
        if (!adaptive.isTabletLayout) {
            PhoneNavigation(if (fromSearch) Destination.All else tab, account.offlineOnly,
                requests = { leave(); requests = true }, settings = { settings = true },
                downloads = store != null) { leave(); selectRoot(it) }
        }
    }

    @Composable
    fun showCategoryDetails(): Boolean {
        albumTransfers?.let { group ->
            ServerDownloadList(account, library, television, foreground, signOut, group) { albumTransfers = null }
            return true
        }
        if (editions && detail?.kind == Kind.Album) {
            AlbumVersions(account, library, tracks, detail, album.profile, television, signOut, {
                editions = false
                go(tab, it, replaceCopy = true)
            }) { editions = false }
            return true
        }
        if (genreSearch) {
            FindGenre(picks.filter { it.pin.kind == Kind.Genre }, television, {
                genreSearch = false
                guide = it
            }) { genreSearch = false }
            return true
        }
        if (playlistDiscovery && showDiscoveryPage && !expanded) {
            fun leave() { playlistDiscovery = false; playlistChoices = null }
            @Composable
            fun ColumnScope.selector() {
                PlaylistDiscovery(account, television, lastSeed, playlistChoices, { playlistChoices = it }, signOut, { id, result ->
                    lastSeed = id
                    playlistDiscovery = false
                    guide = result
                }, ::leave)
            }
            if (television) selector()
            else AdaptiveLibraryShell(adaptive, if (fromSearch) Destination.All else tab, account.offlineOnly,
                store != null, inSettings = settings, requests = { leave(); requests = true },
                settings = { settings = true }, go = { leave(); selectRoot(it) }) {
                BrowseDock(LocalInterface.current.floating, controls = { discoveryDock(::leave) }) { selector() }
            }
            return true
        }
        if (guideVisit != null && showDiscoveryPage && !expanded) {
            fun leave() {
                if (television && detail == null) guide?.genre?.let { genre ->
                    val shelf = if (discover) DiscoverBlock.Genres.displayKey else HomeShelf.Genres.title
                    if (picks.any { it.pin.key == genre.key }) restored = ReturnPage(source, page, scroll, "rows:$shelf", genre.key, null)
                }
                if (television) guide?.station?.let { station ->
                    val shelf = if (discover) DiscoverBlock.Stations.displayKey else picks.firstOrNull { it.pin.key == station.key }?.shelf
                    if (shelf != null) restored = ReturnPage(source, page, scroll, "rows:$shelf", station.key, null)
                }
                val affected = requested.filter { it.explore != null }
                if (affected.isNotEmpty() && (exploring || guide?.items?.any { it.artist != null } == true)) reloadShelves(affected)
                exploring = false
                guide = null
                releasePages = emptyList()
            }
            val openExplore: @Composable ColumnScope.() -> Unit = {
                Explore(account, library, television, guide, chartStart, chartPeriod, releasePages, { releasePages = it }, home, { expanded = true }, signOut,
                    { pin ->
                        if (guide?.genre != null && pin.key == detail?.key) leave()
                        else { exploring = false; go(tab, pin) }
                    },
                    { songs, index -> library.play(songs, index); expanded = true },
                    { songs -> leave(); tool = PlaylistTool.Add(songs) },
                    trackActions = { leave(); shuffling = null; actions = it },
                    recommendationsChanged = { leave(); restored = null; retry++ },
                    close = {
                        playlistDiscovery = guide?.block == DiscoverBlock.Playlist
                        leave()
                    }, visit = guideVisit, dock = if (television) null else ({ discoveryDock(::leave) }))
            }
            if (adaptive.isTabletLayout) {
                AdaptiveLibraryShell(adaptive, if (fromSearch) Destination.All else tab, account.offlineOnly,
                    store != null, inSettings = settings, requests = { leave(); requests = true },
                    settings = { settings = true }, go = { leave(); selectRoot(it) }) { openExplore() }
            } else openExplore()
            return true
        }
        return false
    }
    if (showCategoryDetails()) return
    @Composable
    fun showCatalog(): Boolean {
        pendingSong?.let { link ->
            val readyToLookUp = link.isNotEmpty() && !account.offlineOnly
            AlertDialog(onDismissRequest = { pendingSong = null },
                title = { Text(if (readyToLookUp) "Look up song?" else "Song link") },
                text = { Text(when {
                    link.isEmpty() -> "Unsupported song link. Search by title and artist instead."
                    account.offlineOnly -> "Go online to look up song links."
                    else -> "DN may contact the music provider to identify this song.\n\n$link"
                }) },
                dismissButton = { SongCancelKey(television, if (readyToLookUp) "Cancel" else "Close") { pendingSong = null } },
                confirmButton = {
                    if (readyToLookUp) Key("Look up") {
                        pendingSong = null
                        lookup = link
                        catalog = true
                    }
                })
        }
        inlineCatalogAlbum?.let { item ->
            CatalogAlbumDialog(account, library, item, television, signOut) { inlineCatalogAlbum = null }
        }
        inlineCatalogSongRequest?.let { song ->
            InlineCatalogSongRequestDialog(account, inlineCatalog, song, signOut) { inlineCatalogSongRequest = null }
        }
        if (catalog) {
            fun leave() {
                restoreSearch = television && lookup != null
                if (television && source.isHome) initialArtist?.homePin?.takeIf { it in layout }?.let {
                    restored = ReturnPage(source, page, scroll, "pins", it.key, null)
                }
                initialArtist = null
                catalog = false
                lookup = null
            }
            val query = lookup ?: source.query
            val scope = rememberCoroutineScope()
            val visit = remember(account, query, initialArtist) { CatalogVisit(initialArtist, scope) }
            if (showDiscoveryPage && !expanded) {
                val openCatalog: @Composable ColumnScope.() -> Unit = {
                    CatalogSearch(account, library, query, initialArtist, television, signOut,
                        { leave(); go(tab, it) }, { songs, index -> library.play(songs, index); expanded = true },
                        { leave(); tool = PlaylistTool.Recording(it) },
                        ArtistSelectionActions(layout) { leave(); tool = PlaylistTool.Add(it) }, visit,
                        dock = if (television) null else ({ discoveryDock(::leave) }), close = ::leave)
                }
                if (adaptive.isTabletLayout) {
                    AdaptiveLibraryShell(adaptive, if (fromSearch) Destination.All else tab, account.offlineOnly,
                        store != null, inSettings = settings, requests = { leave(); requests = true },
                        settings = { settings = true }, go = { leave(); selectRoot(it) }) { openCatalog() }
                } else openCatalog()
                return true
            }
        }
        return false
    }
    if (showCatalog()) return
    if (requests && television) {
        RequestList(account, library, television, foreground, signOut) { requests = false }
        return
    }
    collections?.let { draft ->
        CollectionPicker(draft, account, layout, library, television, signOut, { chosen ->
            smart = false
            smartInitial = null
            collections = null
            tool = PlaylistTool.Add(chosen)
        }) { collections = null }
        return
    }
    fun managePlaylist(pin: Pin) {
        if (pin.kind == Kind.Playlist) {
            if (television) tool = PlaylistTool.ManageOnTV(pin) else go(tab, pin)
        }
        else if (pin.hasCoverEditor) {
            smartTarget = pin
            smart = true
        }
    }
    @Composable
    fun showPlaylistManager(): Boolean {
        if (smart || newPlaylist) {
            fun closeSmart() {
                newPlaylist = false
                smart = false
                smartInitial = null
                smartTarget = null
            }
            @Composable
            fun ColumnScope.content(creation: PlaylistCreation?) {
                SmartPlaylists(account, home, library, smartInitial, signOut, { shuffling = null; collections = it }, { pin ->
                    val fromManager = smartTarget == null
                    closeSmart()
                    if (detail?.key != pin.key) go(tab, pin, fromSmart = fromManager)
                }, smartTarget, { pin, deleted ->
                    visits.values.removeAll { it.source.destination == Destination.Playlists }
                    for (i in history.indices) {
                        val parent = history[i]
                        if (parent.source.destination == Destination.Playlists || parent.source.isHome)
                            history[i] = parent.copy(reload = true)
                    }
                    if (creation != null) {
                        board.invalidate(LibraryBlock.Playlists)
                        if (newPlaylist && !phoneSearch) {
                            playlistFilter = null
                            search = ""
                            source = source.copy(query = "")
                        }
                        closeSmart()
                    }
                    if (smartTarget?.key == pin.key && deleted) closeSmart()
                    if (detail?.key == pin.key) {
                        if (deleted) backToList()
                        else { source = source.copy(detail = pin); retry++ }
                    } else if (detail == null && (tab == Destination.Playlists || source.isHome)) retry++
                }, ::closeSmart, initialDN = source.accountPlaylist.takeIf { creation == null },
                    initialNames = filterArtists.toMap(), television = television, creation = creation, add = {
                        closeSmart()
                        tool = PlaylistTool.Add(it)
                    })
            }
            if (newPlaylist || !television && smartTarget != null) {
                PlaylistEditorSheet(smartTarget, ::closeSmart) { content(it) }
                return false
            }
            content(null)
            return true
        }
        val mixSource = builder
        if (mixSource != null) {
            MixBuilder(account, library, home, television, signOut, { builder = null; go(tab, it) }, mixSource) { builder = null }
            return true
        }
        val visit = byEar
        if (visit != null && showDiscoveryPage && !expanded) {
            val openByEar: @Composable ColumnScope.() -> Unit = {
                ByEar(account, library, current, visit, television, signOut, { songs, index ->
                    library.play(songs, index)
                    if (television) visit.restoreFocus = ByEarVisit.Control.Play
                    expanded = true
                }, { pin -> go(tab, pin) }, { byEar = null },
                    dock = if (television) null else ({ discoveryDock { byEar = null } }))
            }
            if (adaptive.isTabletLayout) {
                AdaptiveLibraryShell(adaptive, if (fromSearch) Destination.All else tab, account.offlineOnly,
                    store != null, inSettings = settings, requests = { byEar = null; requests = true },
                    settings = { settings = true }, go = { byEar = null; selectRoot(it) }) { openByEar() }
            } else openByEar()
            return true
        }
        return false
    }
    if (showPlaylistManager()) return
    fun refreshPreferences() {
        val affected = requested.filter { it.weekly != null || it.personal }
        if (affected.isNotEmpty()) reloadShelves(affected)
    }
    @Composable
    fun showDiscoveryPages(): Boolean {
        choices?.let { first ->
            DiscoverChoicesScreen(account, first, television, signOut) {
                choices = null
                refreshPreferences()
            }
            return true
        }
        if (taste) {
            Taste(account, emptyList(), television, signOut, groupFirst) {
                taste = false
                groupFirst = null
                refreshPreferences()
            }
            return true
        }
        if (television) recap?.let { year ->
            YearReview(account, library, home, year, true, foreground, signOut, { go(tab, it) }, { recap = null })
            if (current != null) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(current.title, Modifier.weight(1f), color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Key(if (playing) "Pause" else "Play", click = library::toggle)
                Key("Skip") { library.next() }
            }
            return true
        }
        if (weeklySettings) {
            WeeklySettings(account, television, signOut) { weeklySettings = false }
            return true
        }
        weekly?.let { initial ->
            val origin = restored?.takeIf { selectedPick != null }
            fun leaveWeekly() {
                weekly = null
                selectedPick = null
                refreshPreferences()
            }
            WeeklyPicks(account, library, television, foreground, initial, selectedPick, signOut, {
                go(tab, it, shelf = origin?.shelf, returnKey = origin?.key)
            }, actions = ArtistSelectionActions(layout) { leaveWeekly(); tool = PlaylistTool.Add(it) }, close = ::leaveWeekly)
            return true
        }
        return false
    }
    if (showDiscoveryPages()) return
    libraryQueueFilter?.let { downloadsOnly ->
        val names = queueStore
        if (names != null) {
            SavedQueueList(library, names, account, signOut, { tracks, _ -> tool = PlaylistTool.Add(tracks) }, television, downloadsOnly) {
                libraryQueueFilter = null
            }
            // The phone sheet dims the source screen. Only TV replaces that screen.
            if (television) return
        }
    }
    fun playlistEdited(dirty: Boolean) {
        if (dirty) {
            visits.values.removeAll { it.source.destination == Destination.Playlists }
            board.invalidate(LibraryBlock.Playlists)
        }
        if (dirty && (tab == Destination.Playlists || tab == Destination.All || detail?.kind == Kind.Playlist || source.isHome)) {
            history.clear()
            restored = null
            retry++
        }
    }
    @Composable
    fun coverAction(pin: Pin, pencil: Boolean = false) {
        PlaylistCoverButton(account, pin, tracks, television, signOut, menu = !television, pencil = pencil) { result ->
            home.rememberArt(listOf(result))
            visits.values.removeAll { it.source.destination == Destination.Playlists }
            board.invalidate(LibraryBlock.Playlists)
            for (i in history.indices) {
                val parent = history[i]
                if (parent.page.picks.none { it.pin.key == pin.key }) continue
                val updated = parent.page.picks.map { if (it.pin.key == pin.key) it.copy(art = result.art) else it }
                history[i] = parent.copy(page = parent.page.copy(picks = updated))
            }
        }
    }
    val playlistEdits = remember(account, detail?.key, retry) { PhonePlaylistEditing() }
    var smartDeletion by remember(account, detail?.key) { mutableStateOf<SmartDeletion?>(null) }
    smartDeletion?.let { item ->
        SmartDeleteDialog(item, account, home, library, signOut, { smartDeletion = null }) { pin ->
            smartDeletion = null
            home.storageKey?.let { PlaylistLaunch.reconcile(context, it, pin, true) }
            board.invalidate(LibraryBlock.Playlists)
            visits.values.removeAll { it.source.destination in listOf(Destination.Playlists, Destination.All) || it.source.detail?.key == pin.key }
            for (index in history.indices) {
                val parent = history[index]
                if (parent.source.destination in listOf(Destination.Playlists, Destination.All) || parent.source.isHome ||
                    parent.page.picks.any { it.pin.key == pin.key }) history[index] = parent.copy(reload = true)
            }
            backToList()
        }
    }
    val document = page.page?.playlistDocument?.takeIf {
        !television && !account.offlineOnly && store?.online != false && ready && !failed && detail?.key == it.pin.key
    }
    if (document != null) {
        playlistEdits.Dialogs(account, document, scroll, signOut, { retry++ }) { updated ->
            val pin = updated?.playlistDocument?.pin ?: document.pin
            val deleted = updated == null
            home.storageKey?.let { owner ->
                PlaylistLaunch.reconcile(context, owner, pin, deleted)
                if (deleted) {
                    val prefs = context.getSharedPreferences("playlist-destinations", 0)
                    if (prefs.getString(owner, null) == pin.id) prefs.edit().remove(owner).apply()
                }
            }
            home.reconcilePlaylist(pin, deleted)
            visits.values.removeAll { it.source.destination in listOf(Destination.Playlists, Destination.All) || it.source.detail?.key == pin.key }
            board.invalidate(LibraryBlock.Playlists)
            for (i in history.indices) {
                val parent = history[i]
                if (parent.source.destination == Destination.Playlists || parent.source.isHome ||
                    parent.page.picks.any { it.pin.key == pin.key }) history[i] = parent.copy(reload = true)
            }
            if (updated == null) backToList()
            else {
                source = source.copy(detail = pin)
                page = page.copy(page = updated)
                home.rememberArt(emptyList(), pin, updated.tracks)
                if (store != null) home.rememberBatch(pin, updated.tracks)
            }
        }
    }
    @Composable
    fun showPlaylistTools(): Boolean {
        tool?.let { task ->
            PlaylistTools(account, task, home.storageKey, television, signOut, { pin, deleted ->
                if (!television) home.storageKey?.let { PlaylistLaunch.reconcile(context, it, pin, deleted) }
                home.reconcilePlaylist(pin, deleted)
                if (detail?.key == pin.key) source = source.copy(detail = pin.takeUnless { deleted })
            }) { dirty ->
                tool = null
                playlistEdited(dirty)
            }
            return true
        }
        selection?.let { draft ->
            TrackPicker(draft, library, television, { chosen -> selection = null; tool = PlaylistTool.Add(chosen) }) { selection = null }
            return true
        }
        batch?.let { songs ->
            val remoteQueue = if (television) remember(library) { RemoteQueueTarget(library) } else null
            @Composable fun queueActions() {
                if (songs.isEmpty()) return
                if (remoteQueue != null) {
                    RemoteDialogAction("Select tracks", initial = true) { selection = TrackSelection(songs); batch = null }
                    remoteQueue.Choices(songs) { batch = null }
                    RemoteDialogAction("Add to playlist") { tool = PlaylistTool.Add(songs); batch = null }
                    return
                }
                if (detail != null || songs == tracks) MenuAction(false, R.drawable.oh_list_checks, "Select tracks") {
                    startSelecting = true
                    batch = null
                }
                MenuAction(television, R.drawable.oh_skip_forward, "Play next") { library.enqueue(songs, QueuePlacement.Next); batch = null }
                MenuAction(television, R.drawable.oh_list_video, "Add to Up Next") { library.enqueue(songs, QueuePlacement.UpNext); batch = null }
                MenuAction(television, R.drawable.oh_list_end, "Add to queue") { library.enqueue(songs, QueuePlacement.End); batch = null }
                MenuAction(television, R.drawable.oh_list_music, "Add to playlist") { tool = PlaylistTool.Add(songs); batch = null }
            }
            if (!television && detail?.hasCoverEditor == true) {
                PhonePlaylistSheet({ batch = null }) {
                    PinButton(detail, home) { _, click ->
                        MenuAction(false, R.drawable.oh_pin, LocalLanguage.current.active[if (detail in home.layout) InterfaceLabel.UnpinHome else InterfaceLabel.PinHome], click = click)
                    }
                    if (source.isSmartPlaylist) MenuAction(false, R.drawable.oh_pencil, "Edit smart playlist") {
                        batch = null
                        managePlaylist(detail)
                    }
                    if (document != null && document.canEdit && document.entries.isNotEmpty()) {
                        MenuAction(false, R.drawable.oh_grip_vertical, "Edit tracks") {
                            batch = null
                            playlistEdits.editing = true
                        }
                    }
                    coverAction(detail)
                    if (document?.canShare == true) MenuAction(false, R.drawable.oh_users_round, LocalLanguage.current.active[InterfaceLabel.SharePlaylist]) {
                        batch = null; tool = PlaylistTool.Sharing(detail, leave = false)
                    }
                    if (detail.kind == Kind.Playlist && !account.offlineOnly && store?.online != false) {
                        MenuAction(false, R.drawable.oh_download, LocalLanguage.current.active[InterfaceLabel.ExportPlaylist]) {
                            batch = null; tool = PlaylistTool.Export(detail)
                        }
                    }
                    WebDetail(account.webPage(detail), "Open playlist in web app") { batch = null }
                    detail.libraryRadio?.let { station ->
                        MenuAction(false, R.drawable.oh_radio, "Playlist radio") { batch = null; go(tab, station) }
                    }
                    queueActions()
                    if (store != null) {
                        home.storageKey?.let { PlaylistShortcutButton(it, detail, menu = true) }
                        if (tracks.isNotEmpty()) {
                            if (songs.isNotEmpty()) DownloadControl(store, songs, menu = true)
                            val policy = offline?.index?.policy
                            val collection = DownloadCollection.from(detail)
                            if (policy != null && collection != null && !offline.busy) {
                                CollectionAction(policy, collection, menu = true) { batch = null; downloadDraft = it }
                            }
                        }
                    }
                    if (source.isSmartPlaylist) SmartDeleteAction(detail, account, home, library, signOut) {
                        batch = null
                        smartDeletion = it
                    }
                    if (document?.canLeave == true) {
                        HorizontalDivider()
                        MenuAction(false, R.drawable.oh_log_out, LocalLanguage.current.active[InterfaceLabel.LeavePlaylist]) {
                            batch = null; tool = PlaylistTool.Sharing(detail, leave = true)
                        }
                    }
                    if (document?.canDelete == true) {
                        HorizontalDivider()
                        MenuAction(false, R.drawable.oh_trash, "Delete playlist") {
                            batch = null
                            playlistEdits.delete = true
                        }
                    }
                }
            } else if (!television && detail?.kind == Kind.Album) {
                PhoneAlbumActions({ batch = null }) {
                    @Composable fun pinRow(pin: Pin) {
                        PinButton(pin, home) { _, click ->
                            val pinned = pin in home.layout
                            val label = LocalLanguage.current.active[if (pin.kind == Kind.Radio) {
                                if (pinned) InterfaceLabel.UnpinStation else InterfaceLabel.PinStation
                            } else if (pinned) InterfaceLabel.UnpinAlbum else InterfaceLabel.PinAlbum]
                            MenuAction(false, R.drawable.oh_pin, label, click = click)
                        }
                    }
                    album.profile?.stats?.takeIf { it.isNotBlank() }?.let { Text(it, color = muted) }
                    pinRow(if (store != null && ready && !failed) detail.remembering(tracks) else detail)
                    (album.profile?.radio ?: detail.libraryRadio)?.let { radio ->
                        MenuAction(false, R.drawable.oh_radio, "Play album radio") { batch = null; go(tab, radio) }
                        pinRow(radio)
                    }
                    MenuAction(false, R.drawable.oh_disc_3, "Copies & editions") { batch = null; editions = true }
                    WebDetail(account.webPage(detail), "Open album in web app") { batch = null }
                    if (showRequests && !account.offlineOnly) album.profile?.group?.let { group ->
                        MenuAction(false, R.drawable.oh_download, "DN downloads") { batch = null; albumTransfers = group }
                    }
                    queueActions()
                    if (store != null && tracks.isNotEmpty()) {
                        DownloadControl(store, tracks, menu = true)
                        val policy = offline?.index?.policy
                        val collection = DownloadCollection.from(detail)
                        if (policy != null && collection != null && !offline.busy) {
                            CollectionAction(policy, collection, menu = true) { batch = null; downloadDraft = it }
                        }
                    }
                    MenuAction(false, R.drawable.oh_list_music, "Play queue") { batch = null; quickQueue = true }
                }
            } else AlertDialog(onDismissRequest = { batch = null },
                title = { Text(if (songs.size == 1) "1 loaded track" else "${songs.size} loaded tracks") },
                text = { Column(Modifier.verticalScroll(rememberScrollState())) { queueActions() } },
                confirmButton = {
                    if (remoteQueue != null) RemoteDialogAction(LocalLanguage.current.active[InterfaceLabel.Close],
                        remoteQueue.changed || songs.isEmpty()) { batch = null }
                    else Key("Close") { batch = null }
                })
        }
        return false
    }
    if (showPlaylistTools()) return
    gridTarget?.let { target ->
        GridEditor(library.preferences, target, television, onFullPreview = { fullPreview = it }) { gridTarget = null }
        return
    }
    if (historyOpen) {
        PhoneEdgeBack(SettingsTopic.Discover)
        HistoryScreen(account, television, foreground, signOut, started = { importStage = it }) { changed ->
            historyOpen = false
            if (changed) {
                home.invalidateHistory()
                extras = HomePicks()
                loadedShelves = emptyList()
                if (source.isHome || discover) retry++
            }
        }
        return
    }
    if (settings) {
        BackHandler { closeSettings() }
        PlaybackSettings(account, library, television, settingsTopic, settingsTab, ::closeSettings, signOut, { gridTarget = it },
            history = { historyOpen = true },
            navigate = { destination ->
                closeSettings()
                if (destination == null) {
                    quickQueue = false
                    playerPane(PlayerPane.Mini)
                    byEar = null
                    exploring = false
                    guide = null
                    releasePages = emptyList()
                    requests = true
                } else selectRoot(destination)
            },
            layoutEditor = if (home.canEdit) ({ destination -> go(destination); editing = true }) else null,
            downloadOptions = offline?.index?.policy?.let { policy -> { downloadDraft = policy } }) {
            if (store != null) confirmLogout = true
            else signOut()
        }
        return
    }
    val inSection = source.section != null || source.returnHome
    BackHandler(quickQueue || expanded || words || tab != Destination.Home || detail != null || inSection) {
        when {
            words -> words = false
            playerQueue -> playerPane(if (current == null) PlayerPane.Mini else PlayerPane.Playing)
            expanded -> collapsePlayer()
            quickQueue -> quickQueue = false
            detail != null -> backToList()
            source.searchable && source.section == null && search.trim() != source.query -> {
                search = source.query
                restoreSearch = television
            }
            source.section != null || source.returnHome -> leaveSection()
            source.query.isNotEmpty() -> { search = ""; submitSearch() }
            tab in Destination.library || tab == Destination.Added || tab == Destination.Downloads -> go(Destination.Library)
            else -> go(Destination.Home)
        }
    }
    var pendingLink by remember(account) { mutableStateOf<Pair<Track, TrackLink>?>(null) }
    fun follow(song: Track, link: TrackLink) {
        actions = null
        val target = link.target(song)
        if (target != null) {
            expanded = false
            playerQueue = false
            go(tab, target)
        } else pendingLink = song to link
    }
    pendingLink?.let { request ->
        val (song, link) = request
        var failedLookup by remember(request) { mutableStateOf(false) }
        LaunchedEffect(request) {
            try {
                val pin = account.resolveLink(song, link)
                ensureActive()
                if (pendingLink == request) {
                    if (pin == null) failedLookup = true
                    else { pendingLink = null; go(tab, pin) }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { ensureActive(); if (pendingLink == request) signOut() }
            catch (_: Exception) { failedLookup = true }
        }
        AlertDialog(onDismissRequest = { pendingLink = null }, title = { Text(link.label) },
            text = { Text(if (failedLookup) "Couldn’t find this credit in your library." else "Finding this track in your library…") },
            confirmButton = { Key(if (failedLookup) "Close" else "Cancel") { pendingLink = null } })
    }
    fun openShortcut(action: DiscoverBlock) {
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
            DiscoverBlock.Requests -> if (showRequests) requests = true
            else -> Unit
        }
    }

    fun feedbackChanged() {
        if (!television && detail?.kind == Kind.Artist) artistRevision++
        board.invalidate(LibraryBlock.Favorites)
        if (detail?.kind == Kind.Album) album.ratingRevision++
        else if (source.isHome) {
            val rows = requested.filter { it == HomeShelf.Favorites || it == HomeShelf.Rated }
            if (rows.isNotEmpty()) reloadShelves(rows)
        } else if (detail?.kind == Kind.Smart || detail?.kind == Kind.LocalSmart || tab == Destination.Favorites ||
            source.rules.active || source.account != null || source.artistSection.personal) retry++
    }
    LaunchedEffect(applied) {
        if (applied != lastApplied) {
            lastApplied = applied
            feedbackChanged()
        }
    }
    if (suggestions) {
        SuggestionList(account, library, queue, television, signOut) { suggestions = false }
        return
    }
    ratingTrack?.let { track ->
        AlertDialog(onDismissRequest = { ratingTrack = null },
            title = { Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(track.artist, color = muted, maxLines = 1)
                    Feedback(account, track, store, ::feedbackChanged)
                }
            }, confirmButton = { Key("Close") { ratingTrack = null } })
    }
    radioTrack?.let { track ->
        BackHandler { radioTrack = null }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (television) Key("Back") { radioTrack = null }
            else PhoneIcon("Back", R.drawable.oh_chevron_left) { radioTrack = null }
            Text("Track radio", color = lime, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SoundMixPicker(account, library, track, signOut, standalone = true, phoneMenu = !television) { started ->
                radioTrack = null
                if (started) playerPane(PlayerPane.Playing)
            }
        }
        return
    }
    actions?.let { track ->
        val fromPlayer = expanded && !playerQueue
        val phonePlayer = !television && fromPlayer
        val active = current?.id == track.id
        val close = { actions = null }
        val remoteQueue = if (television) remember(library, track.id) { RemoteQueueTarget(library) } else null
        val details: @Composable () -> Unit = {
            val show = trackDetailsAction(account, library, track, television)
            if (television) RemoteDialogAction(LocalLanguage.current.active[InterfaceLabel.SignalTrackDetails], initial = true, click = show)
            else MenuAction(false, R.drawable.oh_info, LocalLanguage.current.active[InterfaceLabel.SignalTrackDetails], click = show)
        }
        val layoutAction: @Composable () -> Unit = {
            if (active && library.preferences.hasListener)
                MenuAction(television, R.drawable.oh_pencil, LocalLanguage.current.active[InterfaceLabel.SignalEditPlayer]) { actions = null; gridTarget = activeLayout }
        }
        val queueActions: @Composable () -> Unit = {
            MenuAction(television, R.drawable.oh_skip_forward, "Play next") { library.enqueue(listOf(track), QueuePlacement.Next); actions = null }
            MenuAction(television, R.drawable.oh_list_video, "Add to Up Next") { library.enqueue(listOf(track), QueuePlacement.UpNext); actions = null }
            MenuAction(television, R.drawable.oh_list_end, "Add to queue") { library.enqueue(listOf(track), QueuePlacement.End); actions = null }
        }
        val playerDiscovery: @Composable () -> Unit = {
            if (fromPlayer && !account.offlineOnly) {
                MenuAction(television, R.drawable.oh_radio, "Track radio") { actions = null; radioTrack = track }
                if (active && allowSuggestions) MenuAction(television, R.drawable.oh_list_plus, LocalLanguage.current.active[InterfaceLabel.FindSimilarTracks]) {
                    actions = null
                    suggestions = true
                }
            }
        }
        val soundActions: @Composable () -> Unit = {
            if (fromPlayer && !account.offlineOnly) {
                track.pin().libraryRadio?.let { station ->
                    MenuAction(television, R.drawable.oh_radio, "Library radio") { go(tab, station); actions = null }
                }
                MenuAction(television, R.drawable.oh_audio_lines, "Songs like this one") { go(tab, track.similarPin); actions = null }
            }
            if (!account.offlineOnly) track.soundRadio?.let { station -> MenuAction(television, R.drawable.oh_audio_lines, "Radio by sound") { go(tab, station); actions = null } }
            if (!fromPlayer && !account.offlineOnly) SoundMixPicker(account, library, track, signOut, phoneMenu = !television) { started ->
                actions = null
                if (started) expanded = true
            }
        }
        val playbackActions: @Composable () -> Unit = {
            if (phonePlayer) {
                if (active) SignalShortcut(account, library, track, television) { _, show ->
                    MenuAction(false, R.drawable.oh_audio_lines, LocalLanguage.current.active[InterfaceLabel.SignalPath], click = show)
                }
                queueActions()
                soundActions()
            }
            if (active) {
                if (expanded && custom?.immersive == true) {
                    MenuAction(television, R.drawable.oh_list_music, "Play queue") { actions = null; playerPane(PlayerPane.Queue) }
                    MenuAction(television, R.drawable.oh_timer, "Sleep timer") { actions = null; timerOpen = true }
                    if (television) Key("Artwork") { actions = null; artwork = true }
                }
                if (!fromPlayer && allowSuggestions && !account.offlineOnly) MenuAction(television, R.drawable.oh_list_music, LocalLanguage.current.active[InterfaceLabel.QueueSuggestions]) { actions = null; suggestions = true }
                PlaybackSpeed(library, phoneMenu = !television)
                if (!television && expanded && custom?.immersive != true) PhonePlaybackExtras(library, track) { actions = null }
                VisualChoices(library, phoneMenu = !television,
                    fullVisual = if (custom != null && custom.item(PlayerField.Artwork) == null)
                        { style -> fullVisual = style } else null) { actions = null; expanded = true; playerQueue = false }
                ScreenSetting(library.preferences, television)
                if (!phonePlayer) layoutAction()
            }
            if (!phonePlayer || !active) SignalPath(account, library, track, active, phoneMenu = !television)
            if (phonePlayer) SongFadeControls(library, track.id, television)
        }
        val radio: @Composable () -> Unit = {
            if (!account.offlineOnly) track.pin().libraryRadio?.let { station -> MenuAction(television, R.drawable.oh_radio, "Track radio") { go(tab, station); actions = null } }
        }
        val similar: @Composable () -> Unit = {
            if (!account.offlineOnly) MenuAction(television, R.drawable.oh_list_plus, "Find similar tracks") { go(tab, track.similarPin); actions = null }
        }
        val addToPlaylist: @Composable () -> Unit = {
            MenuAction(television, R.drawable.oh_list_music, "Add to playlist") { actions = null; tool = PlaylistTool.Add(listOf(track)) }
        }
        val links: @Composable () -> Unit = {
            MenuAction(television, R.drawable.oh_user_round, TrackLink.Artist.label) { follow(track, TrackLink.Artist) }
            MenuAction(television, R.drawable.oh_disc_3, TrackLink.Album.label) { follow(track, TrackLink.Album) }
        }
        val libraryActions: @Composable () -> Unit = {
            if (phonePlayer && store != null) DownloadControl(store, listOf(track), single = true, menu = true)
            if (remoteQueue != null) remoteQueue.Choices(listOf(track), close)
            else if (!phonePlayer) queueActions()
            addToPlaylist()
            if (!account.offlineOnly) JamButton(account, library, signOut, song = track, phoneMenu = !television)
            if (!fromPlayer) radio()
            if (!phonePlayer) soundActions()
            if (!fromPlayer) similar()
            links()
            PinButton(track.pin(), home, specifyKind = true) { label, click -> MenuAction(television, R.drawable.oh_pin, label, click = click) }
            if (phonePlayer) track.albumPin?.let { album ->
                PinButton(album, home, specifyKind = true) { label, click -> MenuAction(false, R.drawable.oh_pin, label, click = click) }
            } else SongFadeControls(library, track.id, television)
            Feedback(account, track, store, ::feedbackChanged)
        }
        if (phonePlayer) {
            PhonePlayerMenu(
                track = track,
                dismiss = close,
                artwork = { Cover(account, track, Modifier.fillMaxSize(), store) },
                feedback = { Feedback(account, track, store, ::feedbackChanged, compact = true) },
                queueBar = {
                    QueuePillButton("Play next", R.drawable.oh_skip_forward) {
                        library.enqueue(listOf(track), QueuePlacement.Next); actions = null
                    }
                    QueuePillButton("Up Next", R.drawable.oh_list_video) {
                        library.enqueue(listOf(track), QueuePlacement.UpNext); actions = null
                    }
                    QueuePillButton("Add to queue", R.drawable.oh_list_end) {
                        library.enqueue(listOf(track), QueuePlacement.End); actions = null
                    }
                },
                songActions = {
                    if (!account.offlineOnly) addToPlaylist()
                    if (store != null) DownloadControl(store, listOf(track), single = true, menu = true)
                    links()
                    PinButton(track.pin(), home, specifyKind = true) { label, click ->
                        MenuAction(false, R.drawable.oh_pin, label, click = click)
                    }
                    track.albumPin?.let { album ->
                        PinButton(album, home, specifyKind = true) { label, click ->
                            MenuAction(false, R.drawable.oh_pin, label, click = click)
                        }
                    }
                    if (!account.offlineOnly) JamButton(account, library, signOut, song = track, phoneMenu = true)
                    details()
                },
                mixActions = {
                    GuestDJCard(library, account.offlineOnly)
                    if (account.offlineOnly) {
                        MenuSectionCard {
                            Text(
                                "Connect to DroppedNeedle to start a radio or sonic mix.",
                                Modifier.padding(14.dp),
                                color = muted,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    } else {
                        MenuSectionCard {
                            playerDiscovery()
                        }
                        MenuSectionCard {
                            soundActions()
                        }
                    }
                },
                audioActions = {
                    // Card 1: Signal path / Audio quality
                    MenuSectionCard {
                        if (active) SignalShortcut(account, library, track, false) { _, show ->
                            MenuAction(false, R.drawable.oh_audio_lines, LocalLanguage.current.active[InterfaceLabel.SignalPath], click = show)
                        } else {
                            Box(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                                SignalPath(account, library, track, false, phoneMenu = true)
                            }
                        }
                    }
                    if (active) {
                        // Card 2: Playback controls
                        val hasImmersiveControls = expanded && custom?.immersive == true
                        val hasSpeed = library.speakers?.state?.collectAsState()?.value?.destination == null
                        val hasSeekExtras = expanded && custom?.immersive != true && library.seekable && library.duration > 0
                        if (hasImmersiveControls || hasSpeed || hasSeekExtras) {
                            MenuSectionCard {
                                if (hasImmersiveControls) {
                                    MenuAction(false, R.drawable.oh_list_music, "Play queue") { actions = null; playerPane(PlayerPane.Queue) }
                                    MenuRowDivider()
                                    MenuAction(false, R.drawable.oh_timer, "Sleep timer") { actions = null; timerOpen = true }
                                    if (hasSpeed || hasSeekExtras) MenuRowDivider()
                                }
                                if (hasSpeed) {
                                    PlaybackSpeed(library, phoneMenu = true)
                                    if (hasSeekExtras) MenuRowDivider()
                                }
                                if (hasSeekExtras) {
                                    PhonePlaybackExtras(library, track, divider = true) { actions = null }
                                }
                            }
                        }
                        // Card 3: Display & visualizer
                        MenuSectionCard {
                            VisualChoices(library, phoneMenu = true,
                                fullVisual = if (custom != null && custom.item(PlayerField.Artwork) == null)
                                    { style -> fullVisual = style } else null) { actions = null; expanded = true; playerQueue = false }
                            MenuRowDivider()
                            Box(Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) {
                                ScreenSetting(library.preferences, false)
                            }
                        }
                    }
                    // Card 4: Transitions / Song fades
                    if (library.preferences.hasListener && track.id.isNotBlank() && track.id.length <= 256) {
                        MenuSectionCard {
                            Box(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                                SongFadeControls(library, track.id, false)
                            }
                        }
                    }
                },
                edit = layoutAction,
                collapse = { actions = null; collapsePlayer() }
            )
        } else if (!television && !expanded) {
            PhoneTrackMenu(track, close, actions = {
                PinButton(track.pin(), home) { _, click ->
                    MenuAction(false, R.drawable.oh_pin, LocalLanguage.current.active[if (track.pin() in home.layout) InterfaceLabel.UnpinHome else InterfaceLabel.PinHome], click = click)
                }
                radio()
                queueActions()
                addToPlaylist()
                if (store != null) DownloadControl(store, listOf(track), single = true, menu = true)
                Feedback(account, track, store, ::feedbackChanged, compact = true)
            }, extra = {
                CopyActions(account, track, signOut, ::feedbackChanged)
                details()
                links()
                if (!account.offlineOnly) JamButton(account, library, signOut, song = track, phoneMenu = true)
                soundActions()
                similar()
                playbackActions()
                SongFadeControls(library, track.id, television)
            })
        } else AlertDialog(onDismissRequest = close, title = { Text(track.title, maxLines = 2) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    details()
                    playerDiscovery()
                    if (store != null) DownloadControl(store, listOf(track), single = true)
                    playbackActions()
                    libraryActions()
                }
            }, confirmButton = {
                if (remoteQueue != null) RemoteDialogAction(LocalLanguage.current.active[InterfaceLabel.Close], remoteQueue.changed, close)
                else Key("Close", click = close)
            })
    }
    LaunchedEffect(playlists.sharedSong, foreground) {
        if (!television && foreground) playlists.sharedSong?.let {
            pendingSong = it
            playlists.dismissSong()
        }
    }
    LaunchedEffect(playlists.downloads, foreground) {
        if (!foreground || television || !playlists.downloads) return@LaunchedEffect
        playlists.dismiss()
        if (store != null) {
            words = false
            closeSettings()
            search = ""
            source = source.copy(query = "")
            history.clear()
            go(Destination.Downloads)
        }
    }
    LaunchedEffect(playlists.pending, home.storageKey, foreground) {
        if (!foreground || television || playlists.pending == null) return@LaunchedEffect
        val owner = home.storageKey ?: return@LaunchedEffect
        val pin = playlists.take(context, owner) ?: return@LaunchedEffect
        val target = if (pin.kind == Kind.LocalSmart) layout.smart.firstOrNull { it.id == pin.id }?.pin else pin
        if (target != null) {
            words = false
            search = ""
            source = source.copy(query = "")
            history.clear()
            go(Destination.Playlists, target, replaceCopy = true)
        }
    }
    // Wait for the listener's queue and any in-progress editor. Opening never starts or restarts audio.
    LaunchedEffect(openPlayer, queueConnected, library) {
        if (!openPlayer || !queueConnected) return@LaunchedEffect
        library.awaitQueueRestore()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        playerOpened()
        if (library.current != null) {
            words = false
            artwork = false
            playerQueue = false
            expanded = true
        }
    }
    if (expanded && !playerQueue && current != null && foreground && actions == null && ratingTrack == null && (!television || rendering)) {
        KeepPlayerAwake(library.preferences)
    }
    val signal = fullVisual
    if (signal != null && current != null && expanded) {
        FullVisual(account, library, current, signal, playing, foreground, television,
            change = { fullVisual = it; library.preferences.rememberSignal(it) }, close = { fullVisual = null })
        return
    }
    if (words && current != null) {
        Lyrics(account, current, library, television) { words = false }
        return
    }
    if (expanded && playerQueue) {
        val label = if (current == null) "Back to music" else if (artwork) "Back to artwork" else "Now Playing"
        val back = { playerPane(if (current == null) PlayerPane.Mini else PlayerPane.Playing) }
        if (television) Row(Modifier.fillMaxWidth()) { Key(label, click = back) }
        Queue(library, queue, now, television, account, signOut, { tool = PlaylistTool.Add(it) },
            jamLayout = home.layout, back = back, backLabel = label, headerModifier = Modifier.playerSwipe(PlayerPane.Queue, !television && current != null, ::playerPane)) {
            shuffling = null
            actions = it
        }
        return
    }
    @Composable
    fun ColumnScope.expandedPlayer(current: Track) {
        if (timerOpen) {
            SleepPanel(library, television) { timerOpen = false }
            return
        }
        if (television && artwork) {
            BackHandler { artwork = false }
            ArtworkDisplay(account, library, queue, now, playing, foreground, signOut, home, musicHistory,
                fullQueue = { playerQueue = true }, playlistEdited = ::playlistEdited) { ratingTrack = it }
            return
        }
        val visualActive = foreground && actions == null && ratingTrack == null
        val sleep by library.sleep.label.collectAsState()
        if (television && custom?.immersive != true) Row(Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Key("Back to music") { expanded = false }
            Spacer(Modifier.weight(1f))
            if (custom != null && custom.item(PlayerField.Queue) == null && custom.item(PlayerField.QueuePanel) == null && custom.item(PlayerField.UpNext) == null)
                TransportKey(LocalLanguage.current.active[InterfaceLabel.Queue], Transport.Queue) { playerQueue = true }
            if (allowSuggestions && !account.offlineOnly) Key(LocalLanguage.current.active[InterfaceLabel.Suggestions]) { suggestions = true }
            Key("Artwork") { artwork = true }
            Key(sleep?.let { "Sleep · $it" } ?: "Sleep timer", sleep != null) { timerOpen = true }
            if (custom?.item(PlayerField.Output) == null) SpeakerButton(library, compact = true)
        }
        if (custom != null) {
            GridPlayer(custom, account, library, current, queue, now, playing, television, visualActive, lyricPanel,
                lyrics = { words = true }, actions = { actions = current }, showQueue = { playerQueue = true },
                rate = { ratingTrack = current }, feedbackChanged = ::feedbackChanged, settings = { settings = true }, timer = { timerOpen = true },
                close = collapsePlayer, playlist = { tool = PlaylistTool.Add(listOf(current)) },
                soundMix = { radioTrack = current }, follow = ::follow, fullVisual = { fullVisual = it },
                waveformActive = foreground)
        } else {
            TelevisionPlayer(account, library, home, queue, now, visualActive, lyricPanel, { words = true },
                { shuffling = null; actions = current }, { playerQueue = true }, { ratingTrack = current }, ::follow, ::feedbackChanged,
                waveformActive = foreground)
        }
    }
    if (expanded && current != null) {
        expandedPlayer(current)
        return
    }
    // Keep the existing source, page, query and scroll position behind a temporary queue.
    if (quickQueue) {
        if (television) Key("Back to music") { quickQueue = false }
        Queue(library, queue, now, television, account, signOut, { tool = PlaylistTool.Add(it) },
            jamLayout = home.layout, back = { quickQueue = false }, backLabel = "Back to music") { shuffling = null; actions = it }
        return
    }
    var pendingListen by remember(account, source) { mutableStateOf<RecentListen?>(null) }
    var listenRequest by remember(account, source) { mutableStateOf<LibraryPlayer.PlayRequest?>(null) }
    var listenAction by remember(account, source) { mutableStateOf(ListenAction.Open) }
    fun lookupListen(event: RecentListen, action: ListenAction) {
        listenAction = action
        listenRequest = if (event.isAlbum || action == ListenAction.Options) null else library.requestPlay()
        pendingListen = event
    }
    pendingListen?.let { event ->
        ListenLookup(account, event, signOut, dismiss = { pendingListen = null }, openAlbum = { pin ->
            if (pendingListen == event) {
                pendingListen = null
                go(tab, pin, shelf = "rows:" + HomeShelf.Played.title, returnKey = event.albumKey,
                    neighbors = page.recentPlays?.albumNeighbors().orEmpty())
            }
        }) { track ->
            if (pendingListen == event) {
                pendingListen = null
                if (listenAction == ListenAction.Options) {
                    shuffling = null
                    actions = track
                } else if (listenRequest?.let(library::acceptPlay) == true) library.play(listOf(track), 0)
            }
        }
    }
    val categoryHeader = !television && !requests && !phoneSearch && source.searchable && source.section == null &&
        fileSearch == null && tab in pages.settings
    val categoryMode = categoryHeader && tab != Destination.Playlists
    val searchPage = phoneSearch && tab in listOf(Destination.Artists, Destination.Albums, Destination.Tracks, Destination.Genres)
    val playlistBrowser = categoryHeader && tab == Destination.Playlists
    val playlistShelves = when {
        playlistBrowser -> rememberPlaylistShelves(picks, descendingPlaylists, playlistFilter)
        phoneSearch && tab == Destination.Playlists -> rememberPlaylistShelves(picks, false)
        else -> null
    }
    val playlistSelection = playlistShelves?.ordered.orEmpty()
    val playPlaylist = if ((playlistBrowser || phoneSearch && tab == Destination.Playlists) && !account.offlineOnly && store?.online != false)
        playlistPlayer(account, layout, library, signOut) else null
    val phoneArtist = !television && !requests && detail?.kind == Kind.Artist
    val artistOverview = phoneArtist && source.artistSection == ArtistSection.Songs
    fun changeArtist(section: ArtistSection, release: LibraryRelease) {
        page = BrowsePage()
        ready = false
        failed = false
        source = source.copy(artistSection = section, release = release)
        scroll = LazyListState()
        restored = null
        retry++
    }
    @Composable
    fun phoneArtistContent(pin: Pin) {
        PhoneArtistHeader(account, pin, home, source, page.owned?.partial == true, tracks.size, shuffleControl(null),
            signOut, { go(tab, it) }, { artist -> initialArtist = artist; catalog = true },
            play = { shuffling = null; library.play(tracks, 0, more) },
            shuffle = { shuffle(tracks, source.takeIf { more != null }) },
            more = { shuffling = null; batch = tracks },
            queue = { quickQueue = true },
            downloads = { dismiss ->
                if (store != null && tracks.isNotEmpty()) {
                    DownloadControl(store, tracks, dropdown = dismiss)
                    val collection = DownloadCollection.from(pin)
                    val policy = offline?.index?.policy
                    if (policy != null && collection != null && !offline.busy)
                        CollectionAction(policy, collection, dropdown = dismiss) { downloadDraft = it }
                }
            }, change = ::changeArtist)
        if (artistOverview) {
            PhoneArtistOverview(account, source, layout, artistPersonal, artistRevision, current?.id, signOut,
                open = { albumPin, neighbors -> go(tab, albumPin, neighbors = neighbors) }, change = ::changeArtist,
                play = { songs, index, next -> shuffling = null; library.play(songs, index, next) },
                more = { shuffling = null; actions = it })
            if (tracks.isNotEmpty()) TextButton(onClick = { showingSongs = !showingSongs }) {
                Text(if (showingSongs) "Hide all songs" else "All songs")
            }
        }
    }
    val phoneAlbum = !television && !requests && fileSearch == null && detail?.kind == Kind.Album
    var descendingAlbum by remember(account, detail?.key) { mutableStateOf(false) }
    val compareAlbum = detail?.kind == Kind.Album && album.profileLoaded && ready && !failed &&
        !refreshing && page.next == null && !account.offlineOnly && store?.online != false && tracks.isNotEmpty()
    val missingAlbum by key(album, tracks, compareAlbum) {
        produceState(emptyList<MissingAlbumSong>()) {
            if (compareAlbum && detail != null) value = optional(signOut) {
                account.missingAlbumSongs(detail, album.profile, tracks)
            }.orEmpty()
        }
    }
    val songRequests = rememberSongRequests(account, detail?.takeIf {
        it.kind == Kind.Album || it.kind == Kind.Mix
    }, television, signOut)
    val albumRows = if (phoneAlbum) rememberPlaylistRows(tracks, offline, availability) else null
    val displayedAlbum = remember(albumRows, descendingAlbum) {
        val songs = albumRows?.songs.orEmpty()
        if (descendingAlbum) songs.reversed() else songs
    }
    val albumNext = more.takeIf { !descendingAlbum && availability == PlaylistAvailability.All }
    val phonePlaylist = !television && detail?.hasCoverEditor == true
    val playlist = if (phonePlaylist) rememberPlaylistRows(tracks, offline, availability) else null
    val playlistRows = playlist?.songs.orEmpty()
    val savedCount = if (store != null && detail != null && offline?.ready == true &&
        (!ready || failed) && page.next == null && tracks.isEmpty()) {
        remember(store, detail, layout, offline.index, offline.songs) {
            store.downloaded(layout.savedBatch(detail, offline.index)).size
        }
    } else 0
    val playlistOrder = page.page?.playlistOrder?.takeIf {
        detail?.kind == Kind.Playlist && !localOnly && (television || availability == PlaylistAvailability.All)
    }
    val reviewMissing = remember(playlistOrder) { playlistOrder?.any { it is PlaylistSlot.Missing && it.mayReview } == true }
    val playlistNext = more.takeIf { availability == PlaylistAvailability.All }
    val daily = page.page?.mix?.takeIf { detail?.kind == Kind.Mix }
    val phoneDaily = !television && detail?.kind == Kind.Mix
    val phoneRadio = !television && detail?.kind == Kind.Radio
    val shownSongs = when {
        daily != null -> daily.tracks
        phonePlaylist -> playlistRows
        phoneAlbum -> displayedAlbum
        else -> tracks
    }
    val inlineSongs = remember(shownSongs, localOnly, if (phoneOffline) offline?.songs else null) {
        InlineRows(shownSongs, offline = localOnly)
    }
    val collectionRows = remember(selectable, playlistSelection) {
        (if (playlistShelves != null) CollectionSelection.from(playlistSelection) else selectable)?.let(::InlineRows)
    }
    val selectedBoard = fileSearch ?: if (downloadedHome) downloadedBoard else if (onBoard) board else null
    val selectionScroll = selectedBoard?.let { state ->
        state.block?.let { state.listPosition(it, state.selected ?: state.filtered) } ?: state.scroll
    } ?: scroll
    val inline = if (television) null else remember(source, selectionScroll, inlineSongs, collectionRows,
        selectedBoard?.selected, selectedBoard?.block, selectedBoard?.deviceQuery, requests) { InlineSelection(selectionScroll) }
    if (startSelecting && inline != null) LaunchedEffect(inline, inlineSongs) {
        if (inlineSongs.size > 0) {
            if (artistOverview) showingSongs = true
            inline.activate(inlineSongs)
        }
        startSelecting = false
    }
    val playingRow = remember(shownSongs, queue, now) { shownSongs.playingRow(queue, now) }
    val categoryOptions = (!categoryMode && !phoneSearch) || categoryPanel == CategoryPanel.Options
    val saveAccountPlaylist = source.accountPlaylist?.takeIf { access != null || !it.extended }
    val savePlaylistOptions = when {
        phoneSearch -> categoryPanel == CategoryPanel.Filters
        categoryMode && source.account != null -> categoryPanel == CategoryPanel.Filters || categoryOptions
        else -> categoryOptions
    }
    val quickFilters = categoryMode && categoryPanel == CategoryPanel.Filters && source.filterable && source.account == null
    val categoryColumns = if (categoryGrid) adaptive.effectiveGridColumns(resultDisplay.width) else resultDisplay.width
    fun resizePage(columns: Int) {
        pages.save(mapOf(tab to pages[tab].copy(columns = columns)))
        scroll = LazyListState()
    }
    // Saved sections support local rules, search and artist scope, but cannot encode DN rule groups.
    val canSaveFilter = home.filtersAvailable && home.filters.size < 64 && source.canSaveSection &&
        (source.rules.count > 0 || source.query.isNotBlank() ||
            tab == Destination.Artists && source.artistScope != ArtistScope.Albums)
    val shelfSongMenu: @Composable (Track) -> Unit = { song ->
        ShelfSongMenu(library, song) { shuffling = null; actions = it }
    }
    val headerFocus = remember { FocusRequester() }
    @Composable
    fun browseHeader() {
        if (phoneAlbum) return
        val recent = source.historyShelf
        if (!television && recent != null && !requests && fileSearch == null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AlbumIcon(boardLanguage[InterfaceLabel.Back], R.drawable.oh_chevron_left, raised = false, click = ::leaveSection)
                Text(layout.title(recent, boardLanguage), Modifier.weight(1f), color = lime, fontWeight = FontWeight.Bold,
                    fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        } else if (phoneArtist) ArtistTitle(detail, ::backToList) { settings = true }
        else if (categoryHeader) LibraryCategoryHeader(tab, store != null,
            back = { if (source.returnHome) leaveSection() else go(Destination.Library) },
            choose = { go(it) }, queue = { quickQueue = true }, settings = { settings = true },
            downloads = { openFiles(search) }, year = { recap = 0 })
        else if (!television) {
            if (source.isHome && detail == null && !requests && fileSearch == null) {
                PhoneHeader(account.offlineOnly || savedHome == true,
                    title = if (downloadedHome) null else LocalLanguage.current.active[InterfaceLabel.Home],
                    showBrand = !adaptive.isTabletLayout,
                    showSettings = !adaptive.isTabletLayout,
                    settings = { settings = true })
            } else return
        }
        else Row(verticalAlignment = Alignment.CenterVertically) {
            if (current != null) {
                Box(Modifier.focusRequester(headerFocus)) {
                    Key(LocalLanguage.current.active[InterfaceLabel.NowPlaying]) { openPlayerFrom(PlayerOrigin.Header) }
                }
            } else Text(if (account.offlineOnly) "OtoHari · Offline" else "OtoHari", color = lime, fontSize = 23.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.weight(1f))
            val start = remember { FocusRequester() }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TelevisionNavigation(tab, start) { go(it) }
            }
            val activeWindow = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
            val inputMode = androidx.compose.ui.platform.LocalInputModeManager.current
            LaunchedEffect(account, activeWindow) {
                if (initialFocus && activeWindow) {
                    // A TV can enter the library in touch mode after the sign-in keyboard.
                    inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
                    withFrameNanos { }
                    initialFocus = false
                    if (source.isHome) start.requestFocus()
                }
            }
            Spacer(Modifier.weight(1f))
            Key(LocalLanguage.current.active[InterfaceLabel.Settings]) { settings = true }
        }
        Spacer(Modifier.height(if (television) 8.dp else 4.dp))
    }
    val floatingDock = !television && LocalInterface.current.floating
    // The recap belongs to the phone's browse stack, below playback and settings.
    if (!television) recap?.let { year ->
        PhoneEdgeBack(year)
        val body: @Composable ColumnScope.() -> Unit = {
            BrowseDock(floatingDock, controls = {
                if (current != null) MiniPlayer(account, library, current, playing, foreground, touch = true,
                    expand = { expanded = true }, queue = { quickQueue = true }, restoreShortcut = false, restored = {})
                if (!adaptive.isTabletLayout) {
                    PhoneNavigation(if (fromSearch) Destination.All else tab, account.offlineOnly,
                        requests = { recap = null; requests = true }, settings = { settings = true }, downloads = store != null) { selectRoot(it) }
                }
            }) {
                YearReview(account, library, home, year, false, foreground, signOut,
                    open = { go(tab, it) }, close = { recap = null },
                    phone = YearActions({ settings = true }, { recap = it }))
            }
        }
        if (adaptive.isTabletLayout) {
            AdaptiveLibraryShell(adaptive, if (fromSearch) Destination.All else tab, account.offlineOnly,
                store != null, inSettings = settings, requests = { recap = null; requests = true },
                settings = { settings = true }, go = { selectRoot(it) }) { body() }
        } else body()
        return
    }
    if (!television) {
        val childPage = detail != null || inSection || selectedBoard?.block != null || fileSearch != null ||
            (!phoneSearch && (tab in Destination.library || tab == Destination.Added || tab == Destination.Downloads))
        if (childPage && !requests) {
            PhoneEdgeBack(Triple(source, selectedBoard?.block, selectedBoard?.selected)) {
                categoryPanel == null && inline?.rows == null && !playlistEdits.editing
            }
        }
        val style = LocalInterface.current
        val dockOffline = account.offlineOnly || savedHome == true
        val allDockTabs = style.visiblePhoneTabs(downloads = store != null)
        val swipeTabs = if (dockOffline) allDockTabs.filterNot { it == PhoneTab.Discover || it == PhoneTab.Requests } else allDockTabs
        val onMainSection = detail == null && fileSearch == null && source.section == null && !source.returnHome &&
            selectedBoard?.block == null && selectedBoard?.selected == null && selectedBoard?.deviceQuery == null &&
            categoryPanel == null && inline?.rows == null && !playlistEdits.editing && !editing && sequence == null
        val activeDockTab = when {
            requests -> PhoneTab.Requests
            onMainSection -> swipeTabs.firstOrNull { it.route == (if (fromSearch) Destination.All else tab) }
            else -> null
        }
        BrowseGesture(account, source, requests, picks, if (downloadedHome) null else home,
            currentTab = activeDockTab, tabs = swipeTabs, offline = dockOffline,
            blocked = activeDockTab == null) { nextTab ->
            when (nextTab) {
                PhoneTab.Requests -> requests = true
                PhoneTab.Settings -> settings = true
                else -> selectRoot(checkNotNull(nextTab.route))
            }
        }
    }
    if (requests) {
        val body: @Composable ColumnScope.() -> Unit = {
            BrowseDock(floatingDock, controls = {
                if (current != null) MiniPlayer(account, library, current, playing, foreground, touch = true,
                    expand = { expanded = true }, queue = { quickQueue = true }, restoreShortcut = false, restored = {})
                if (!adaptive.isTabletLayout) {
                    PhoneNavigation(null, false, requests = {}, settings = { settings = true }, downloads = store != null) { selectRoot(it) }
                }
            }) {
                RequestList(account, library, television, foreground, signOut) { requests = false }
            }
        }
        if (adaptive.isTabletLayout) {
            AdaptiveLibraryShell(adaptive, null, account.offlineOnly,
                store != null, inSettings = settings, requests = {},
                settings = { settings = true }, go = { selectRoot(it) }) { body() }
        } else body()
        return
    }
    // Separate composition scopes keep the toolbar, list builder and adaptive shell
    // out of the same generated DEX method. ART rejected the combined lambda on launch.
    val browseControls: @Composable ColumnScope.() -> Unit = {
        if (playlistBrowser) PhonePlaylistBar(
            playlistSelection.size, playlistGrid, descendingPlaylists, search, { search = it },
            shelves = picks.map { it.shelf }.distinct(), shelf = playlistFilter,
            chooseShelf = { playlistFilter = it; scroll = LazyListState() },
            submit = { submitSearch(rememberTerm = true) },
            clear = { search = ""; if (source.query.isNotEmpty()) submitSearch() },
            sort = { descendingPlaylists = !descendingPlaylists; scroll = LazyListState() },
            view = { pages.toggle(Destination.Playlists); scroll = LazyListState() },
            create = { newPlaylist = true }, mix = { builder = MixSource.Library },
            importFile = if (account.offlineOnly) null else ({ PlaylistImportButton(account, signOut, it) { playlistEdited(true) } }),
            columns = categoryColumns, resize = ::resizePage)
        if (!phoneOffline && fileSearch == null && source.searchable && source.section == null) {
            if (phoneSearch) {
                PhoneSearchHeader(search, { search = it }, libraryOnly, { libraryOnly = it },
                    submit = { submitSearch(rememberTerm = true) },
                    clear = { search = ""; submitSearch() },
                    choose = { destination ->
                        if (destination == Destination.Downloads || destination == Destination.Favorites) {
                            go(destination)
                        } else if (!SongLink.present(search)) {
                            submitSearch(category = destination, rules = SmartRules(), rememberTerm = search.isNotBlank())
                        }
                    },
                    downloads = if (store == null) null else ({ openFiles(search) }),
                    year = { recap = 0 }, mixes = { builder = MixSource.Library }, category = tab) { dismiss ->
                    if (searchDisplay != null) {
                        fun toggle(panel: CategoryPanel) {
                            dismiss()
                            searchSongActions = false
                            categoryPanel = panel.takeUnless { it == categoryPanel }
                            scroll = LazyListState()
                        }
                        DropdownMenuItem(text = { Text("Result display") }, leadingIcon = {
                            Icon(painterResource(R.drawable.oh_grid_2x2), null)
                        }, onClick = { toggle(CategoryPanel.Options) })
                        if (searchPage) DropdownMenuItem(text = { Text(boardLanguage[InterfaceLabel.SortMenu] + " · " + source.librarySort.title(boardLanguage)) }, leadingIcon = {
                            Icon(painterResource(R.drawable.oh_arrow_down_up), null)
                        }, onClick = { toggle(CategoryPanel.Sort) })
                        if (source.supportsAccountFilter) DropdownMenuItem(text = { Text("Filters") }, leadingIcon = {
                            Icon(painterResource(R.drawable.oh_filter), null)
                        }, onClick = { toggle(CategoryPanel.Filters) })
                        HorizontalDivider()
                    }
                    if (tab == Destination.Playlists) DropdownMenuItem(text = { Text("New playlist") },
                        onClick = { dismiss(); newPlaylist = true })
                    if (tracks.isNotEmpty()) DropdownMenuItem(text = { Text(if (searchSongActions) "Hide song actions" else "Song actions") },
                        onClick = {
                            dismiss()
                            categoryPanel = null
                            searchSongActions = !searchSongActions
                            scroll = LazyListState()
                        })
                }
            } else if (!categoryHeader) {
                val selectedTab = remember { BringIntoViewRequester() }
                Row(Modifier.ownHorizontalDrag().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    val sections = if (store == null) emptyList() else listOf(Destination.Downloads)
                    val online = if (account.offlineOnly) emptyList() else Destination.library
                    for (section in sections + online) {
                        Box(if (section == tab) Modifier.bringIntoViewRequester(selectedTab) else Modifier) {
                            Key(section.name, section == tab) { go(section) }
                        }
                    }
                    if (store != null) Key("Search downloads") { openFiles(search) }
                    if (!account.offlineOnly) Key("Your Year") { recap = 0 }
                }
                LaunchedEffect(tab, store) {
                    if (!television) selectedTab.bringIntoView()
                }
            }
            val eligible = source.supportsAccountFilter
            if (eligible && dnFilters == FilterSupport.Checking) LaunchedEffect(account) {
                try {
                    val supported = account.supportsRuleGroups()
                    ensureActive()
                    dnFilters = if (supported) FilterSupport.Available else FilterSupport.Unsupported
                } catch (e: CancellationException) { throw e }
                  catch (_: SessionExpired) { signOut() }
                  catch (_: Exception) { dnFilters = FilterSupport.Retry }
            }
            val totals = source.supportsServerOrder
            if (totals && serverPlaysAvailable == null) LaunchedEffect(account) {
                try { serverPlaysAvailable = account.supportsServerPlays() }
                catch (e: CancellationException) { throw e }
                catch (_: SessionExpired) { signOut() }
                catch (_: Exception) { serverPlaysAvailable = false }
            }
            if (source.supportsCollection && !account.offlineOnly) {
                access?.let { viewer ->
                    PhoneChoice("Collection", viewer.views(), source.albumView, { it.label }) { view ->
                        if (source.albumView != view) {
                            source = source.copy(albumView = view)
                            restored = null
                            page = BrowsePage()
                            ready = false
                            scroll = LazyListState()
                            retry++
                        }
                    }
                }
            }
            val categorySort = (categoryMode || searchPage) && categoryPanel == CategoryPanel.Sort
            val categoryFilters = (categoryMode || searchPage) && categoryPanel == CategoryPanel.Filters
            if (searchDisplay != null && categoryPanel != null) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(when (categoryPanel) {
                        CategoryPanel.Sort -> "Sort by"
                        CategoryPanel.Filters -> "Filters"
                        else -> "Result display"
                    }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    AlbumIcon("Close options", R.drawable.oh_x, raised = false) { categoryPanel = null }
                }
                if (categoryOptions) app.otohari.home.LibraryDisplayFields(tab, resultDisplay, LocalLanguage.current.active) {
                    searchDisplay.save(it)
                    scroll = LazyListState()
                }
                if (categoryFilters && tab == Destination.Albums && dnFilters == FilterSupport.Unsupported)
                    Text("This server doesn’t support smart album filters.", color = muted)
            }
            if (categoryMode) {
                var batchAction by remember(source, selectable) { mutableStateOf<CategoryAction?>(null) }
                CategoryActionsSlot(inline?.rows != null, bar = {
                    if (inline != null) SelectionBar(inline, account, layout, library, signOut, { tool = PlaylistTool.Add(it) })
                }) {
                    CategoryToolbar(source, picks.size + tracks.size, page.next != null, shuffleControl(null), categoryGrid, categoryColumns, ::resizePage, {
                        pages.toggle(tab)
                        if (categoryPanel == CategoryPanel.Options) categoryPanel = null
                        scroll = LazyListState()
                    }, { sortCategory(source.librarySort.reversed) }, categoryPanel, { selected ->
                        if (categoryPanel == CategoryPanel.Search && search.trim() != source.query) search = source.query
                        categoryPanel = selected.takeUnless { it == categoryPanel }
                        if (selected == CategoryPanel.Options || selected == CategoryPanel.Filters && source.filterable && categoryPanel != null) scroll = LazyListState()
                    }, genreMinimum, { minimum ->
                        genreMinimum = minimum
                        categoryPanel = null
                        scroll = LazyListState()
                    }) { action ->
                        if (action != CategoryAction.Shuffle) shuffling = null
                        if (tracks.isNotEmpty()) when (action) {
                            CategoryAction.Play, CategoryAction.ShuffleAlbums -> library.play(tracks, 0, more)
                            CategoryAction.Shuffle -> shuffle(tracks, source.takeIf { more != null })
                            CategoryAction.Next -> library.enqueue(tracks, QueuePlacement.Next)
                            CategoryAction.End -> library.enqueue(tracks, QueuePlacement.End)
                        } else if (selectable != null) batchAction = action
                    }
                }
                if (categoryFilters && tab == Destination.Albums) {
                    when (dnFilters) {
                        FilterSupport.Checking -> Text("Checking smart filter support…", color = muted)
                        FilterSupport.Unsupported -> Text("This server doesn’t support smart album filters.",
                            Modifier.padding(bottom = 12.dp), color = muted)
                        FilterSupport.Retry -> Unit // Retry action below.
                        FilterSupport.Available -> LaunchedEffect(source) {
                            categoryPanel = null
                            dnDraft = source.account ?: source.initialAccountRules
                        }
                    }
                }
                batchAction?.let { action ->
                    if (selectable != null) CategoryBatch(action, selectable, account, home.layout, library, signOut) { batchAction = null }
                }
            }
            if (categorySort) CategorySortOptions(source, serverPlaysAvailable == true, ::sortCategory)
            if (!categoryMode && !phoneSearch && totals && (serverPlaysAvailable == true || source.serverOrder != null)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key("Server plays", source.serverOrder != null) {
                        submitSearch(order = if (source.serverOrder == null) ServerOrder.Most else null)
                    }
                    source.serverOrder?.let { order ->
                        Key(order.title) { submitSearch(order = if (order == ServerOrder.Most) ServerOrder.Least else ServerOrder.Most) }
                    }
                }
            }
            if (!quickFilters && (!categoryMode && !phoneSearch || categoryFilters) && (source.filterable || eligible && (dnFilters == FilterSupport.Available || dnFilters == FilterSupport.Retry))) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (source.filterable && source.account == null) Key(if (categoryMode) "Track filters" else if (source.hasLibraryFilters) "Filtered · Edit" else "Filter and sort", source.hasLibraryFilters) {
                    filtering = true
                }
                if (eligible && dnFilters == FilterSupport.Retry) {
                    Key("Retry DN filters") { dnFilters = FilterSupport.Checking }
                }
                if (eligible && dnFilters == FilterSupport.Available && !source.hasLibraryFilters) {
                    Key(if (source.account == null) "DN smart filter" else "Edit DN filter", source.account != null) {
                        dnDraft = source.account ?: source.initialAccountRules
                    }
                    if (source.account != null) Key("Clear filter") { submitSearch(group = null) }
                }
            }
            source.account?.let { active ->
                Row(Modifier.ownHorizontalDrag().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(active.matchLabel, color = muted)
                    active.groups.forEachIndexed { index, group ->
                        val label = group.label(filterArtists)
                        LabeledKey("$label  ×", "Remove $label") { submitSearch(group = active.removingGroup(index)) }
                    }
                    active.rules.forEachIndexed { index, rule ->
                        val label = rule.label(filterArtists, albums = tab == Destination.Albums)
                        LabeledKey("$label  ×", "Remove $label") {
                            submitSearch(group = active.removing(index))
                        }
                    }
                }
            }
            if (tab == Destination.Artists && (!categoryMode && !phoneSearch || categoryFilters)) {
                ArtistScopeChoices(source.artistScope) { submitSearch(it) }
            }
            if (!phoneSearch && !categoryHeader || categoryMode && categoryPanel == CategoryPanel.Search) Row(
                Modifier.padding(bottom = if (categoryMode) 14.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(search, { search = it }, singleLine = true,
                    modifier = Modifier.weight(1f).remoteSearchNavigation(television),
                    placeholder = { Text(if (tab == Destination.All) "Search your library" else "Search " + tab.name.lowercase()) },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { submitSearch(rememberTerm = true) }))
                val submit = remember { FocusRequester() }
                Box(Modifier.focusRequester(submit)) {
                    PageAction(television, LocalLanguage.current.active[InterfaceLabel.Search], R.drawable.oh_search) {
                        submitSearch(rememberTerm = true)
                    }
                }
                LaunchedEffect(restoreSearch) {
                    if (restoreSearch) {
                        submit.requestFocus()
                        restoreSearch = false
                    }
                }
                if (source.query.isNotEmpty()) Key("Clear") { search = ""; submitSearch() }
            }
        }
    }
    val browseBody: @Composable ColumnScope.(Boolean) -> Unit = { shelves ->
        val searchingFiles = fileSearch
        val swipe = Modifier.detailSwipe(if (television) null else sequence, albumTurn) { step -> advance(step) }
        if (searchingFiles != null || onBoard || downloadedHome) key(searchingFiles, downloadedHome) {
            LibraryBoard(account, home, library, television, searchingFiles ?: if (downloadedHome) downloadedBoard else board,
            queue = queue, now = now,
            showAllHome = if (searchingFiles != null || !downloadedHome) null else ({ savedHome = false; retry++ }),
            searchDownloads = { openFiles() }, closeSearch = { fileSearch = null },
            edit = { editing = true }, manage = { managingSections = true }, filtered = ::browseSection,
            browse = { if (!television && it == Destination.Queue) quickQueue = true else go(it) }, open = { pin, pins -> go(tab, pin, neighbors = pins) },
            more = { actions = it }, chooseTracks = { selection = it }, year = { recap = 0 },
            mixes = { builder = it },
            queues = if (queueStore != null) ({ libraryQueueFilter = it }) else null,
            listen = ::lookupListen, expired = signOut)
        } else if (!phoneOffline && (!categoryMode || categoryPanel == CategoryPanel.Search) && home.searches.showHints(source, search)) {
            SearchHints(account, home, source, search, foreground && store?.online != false, clear = {
                home.clearSearches()
                restoreSearch = television
                if (search.isBlank() && source.query.isNotEmpty()) submitSearch()
            }) { hint ->
                search = hint.term
                restoreSearch = television
                val scope = if (hint.destination == Destination.Artists) hint.scope else source.artistScope
                submitSearch(scope, if (hint.destination == tab) source.rules else SmartRules(),
                    hint.destination, rememberTerm = true)
            }
        } else if (source.isQueue) Queue(library, queue, now, television, account, signOut, { tool = PlaylistTool.Add(it) },
            back = null, jamLayout = home.layout) { shuffling = null; actions = it }
        else key(retry) {
            val custom = rememberFilteredRows(account, home, library, true, television, source.isHome, board.revision + boardRefresh, signOut)
            val positions = if (source.isHome) home.filters.onBoard(true).groupBy { row ->
                requested.take(row.home!!.after).count { it in visible }
            } else emptyMap()
            @Composable fun discoverLinks() {
                val language = LocalLanguage.current.active
                val findGenre = ready && DiscoverBlock.Genres in home.discover.sections && picks.none { it.pin.kind == Kind.Genre }
                val links = home.discover.shortcuts.filter { showRequests || it != DiscoverBlock.Requests }
                val limit = if (findGenre) 3 else 4
                if (!television && links.size > limit) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(language[InterfaceLabel.BoardShortcuts], Modifier.weight(1f), color = lime,
                            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        TextButton({ allDiscoverLinks = !allDiscoverLinks }) {
                            Text(language[if (allDiscoverLinks) InterfaceLabel.HomeShowLess else InterfaceLabel.HomeShowAll])
                        }
                    }
                }
                ShortcutGrid(television) {
                    if (findGenre) {
                        LibraryShortcut(television, language[InterfaceLabel.DiscoverFindGenre], R.drawable.oh_tags) { genreSearch = true }
                    }
                    val visibleLinks = if (television || allDiscoverLinks) links else links.take(limit)
                    for (action in visibleLinks) LibraryShortcut(television, home.discover.label(action, language), action.glyph) {
                        openShortcut(action)
                    }
                }
            }
            val editingList = document?.takeIf { playlistEdits.editing && it.canEdit }
            val moves = if (editingList != null && editingList.entries.size > 1) remember(scroll, editingList) {
                // Only the playlist title precedes the rows in edit mode.
                RowMoves(scroll, 1, editingList.entries.indices) { from, to ->
                    playlistEdits.submit(editingList, PlaylistChange.Move(editingList.entries[from].id, to))
                }
            } else null
            if (editingList != null) {
                BackHandler { playlistEdits.editing = false }
                PlaylistEditBar(moves != null) { playlistEdits.editing = false }
            }
            val alphabet = categoryMode && !refreshing && ready &&
                AlphabetJump.enabled(source.librarySort, picks.size + tracks.size)
            val browseLanguage = LocalLanguage.current.active
            BrowseViewport(!television && (source.isHome || discover), refreshing || loadingShelves, ::refreshBoard) {
            LazyColumn(Modifier.fillMaxSize().padding(end = if (alphabet) 32.dp else 0.dp)
                .then(moves?.surface() ?: swipe), state = scroll,
                contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
                if (editingList != null) {
                    item { PhonePlaylistTitle(account, home, editingList.pin) }
                    itemsIndexed(editingList.entries, key = { _, row -> row.id }) { index, row ->
                        PlaylistEditRow(row, index, playlistEdits, moves, page.page?.playlistOrder?.getOrNull(index) is PlaylistSlot.Missing)
                    }
                    return@LazyColumn
                }
                if (quickFilters) item(key = "track-filters") {
                    PhoneTrackFilters(source.rules, favoritesPage = tab == Destination.Favorites, apply = { submitSearch(rules = it, order = null) },
                        edit = { filtering = true },
                        saveSmart = source.devicePlaylist?.takeIf { source.hasLibraryFilters || source.query.isNotBlank() }?.let { draft ->
                            { smartInitial = draft; smart = true }
                        },
                        addTracks = if (ready && !failed && !account.offlineOnly && page.next == null && page.picks.isEmpty() && tracks.isNotEmpty() &&
                            (source.hasLibraryFilters || source.query.isNotBlank())) ({ tool = PlaylistTool.Add(tracks) }) else null) {
                        if (source.supportsAccountFilter && !source.hasLibraryFilters) {
                            if (dnFilters == FilterSupport.Available) Key("DN smart filter") {
                                dnDraft = source.initialAccountRules
                            }
                            if (dnFilters == FilterSupport.Retry) Key("Retry DN filters") { dnFilters = FilterSupport.Checking }
                        }
                    }
                }
                if (!categoryHeader && detail == null && source.returnHome && source.section == null &&
                    (television || source.historyShelf == null)) item {
                    Key(boardLanguage[InterfaceLabel.PinBackHome], click = ::leaveSection)
                    source.historyShelf?.let { Heading(layout.title(it, boardLanguage)) }
                }
                page.recentPlays?.let { data ->
                    val anchor = "rows:" + (source.historyShelf ?: HomeShelf.Played).title
                    listenRows(account, home, data, television, preview = null, anchor = anchor, restoreKey = restored?.takeIf { it.shelf == anchor }?.key,
                        restored = { restored = null }, listen = ::lookupListen)
                }
                if (tab == Destination.Added && detail == null) item {
                    if (!source.returnHome) Key(LocalLanguage.current.active[InterfaceLabel.PinBackLibrary]) { go(Destination.Library) }
                    Heading(LocalLanguage.current.active[InterfaceLabel.SavedAdded])
                }
                if (source.isHome) {
                    val offer = home.yearOffer
                    if (offer != null && offer.year > home.dismissedYear) item(key = "year") {
                        if (television) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MusicRow("Your Year " + offer.year, "${offer.plays} plays · ${offer.label}", true) { recap = offer.year }
                                Key("Dismiss") { home.dismissYear(offer.year) }
                            }
                        } else HomeTicket(offer.year, { recap = offer.year }, { home.dismissYear(offer.year) })
                    }
                }
                if (genreSuggestion != null) item(key = "browse-genre") {
                    val label = boardLanguage[InterfaceLabel.GenreSearchAction].replace("{term}", genreSuggestion.title)
                    LibraryShortcut(television, label, R.drawable.oh_tags) {
                        focus.clearFocus()
                        guide = genreSuggestion
                    }
                }
                if (!phoneSearch && tab == Destination.All && detail == null && source.query.isNotBlank()) item {
                    Key("Search beyond library") { catalog = true }
                }
                if (discover) {
                    item {
                        Row(Modifier.fillMaxWidth().padding(top = if (television) 0.dp else 2.dp, bottom = if (television) 0.dp else 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            val language = LocalLanguage.current.active
                            PageTitle(television, language[InterfaceLabel.Discover])
                            Spacer(Modifier.weight(1f))
                            if (television && ready) PageAction(television, language[if (refreshing || loadingShelves) InterfaceLabel.DiscoverRefresh else InterfaceLabel.Refresh], R.drawable.oh_refresh_cw, ::refreshBoard)
                            if (television && home.canEdit) PageAction(true, language[InterfaceLabel.EditCommand], R.drawable.oh_pencil) { editing = true }
                        }
                        discoverNotice?.let { Text(it, color = muted) }
                        if (mayOffer) importStage?.let { stage ->
                            HistoryBanner(stage, television, { historyOpen = true }, home::dismissImport)
                        }
                        if (television) discoverLinks()
                    }
                }
                source.section?.let { section ->
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Key(if (source.returnHome) LocalLanguage.current.active[InterfaceLabel.PinBackHome] else LocalLanguage.current.active[InterfaceLabel.PinBackLibrary], click = ::leaveSection)
                            Text(section.name, Modifier.weight(1f).padding(start = 8.dp), color = lime)
                        }
                        val policy = offline?.index?.policy
                        if (store != null && policy != null && !offline.busy) {
                            CollectionAction(policy, DownloadCollection.from(section)) { downloadDraft = it }
                        }
                    }
                }
                if (canSaveFilter && (television || !source.filterable) && !quickFilters && (!categoryMode && !phoneSearch ||
                    categoryPanel == CategoryPanel.Filters || categoryPanel == CategoryPanel.Search)) item {
                    Key("Save filters as section") { sectionDraft = FilteredSection.from(source) }
                }
                if ((savePlaylistOptions || categoryPanel == CategoryPanel.Sort) && source.serverOrder != null) item {
                    Text("Saved filters and playlists keep their own sort order.", style = MaterialTheme.typography.bodySmall)
                }
                if (savePlaylistOptions && saveAccountPlaylist != null) item {
                    Key("Save as smart playlist") { smart = true }
                } else if (savePlaylistOptions && source.filterable && source.account != null) item {
                    Text(if (source.query.isNotEmpty()) "Clear the search to save these rules as a playlist."
                        else if (source.albumView != AlbumView.Mine) "Switch to My library to save a smart playlist."
                        else if (access != null) "Saving Favorites requires space for a Favorite rule and at most one level of groups."
                        else "To save Favorites as a playlist, use Match all with up to 7 rules.", color = muted)
                }
                if (savePlaylistOptions) source.devicePlaylist?.let { draft ->
                    item { Key("Save as smart playlist") { smartInitial = draft; smart = true } }
                }
                if ((tab == Destination.Playlists || tab == Destination.All) && detail == null) item {
                    if (!playlistBrowser && !phoneSearch) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (tab == Destination.Playlists) Key("New playlist") {
                            if (television) tool = PlaylistTool.Create else newPlaylist = true
                        }
                        if (television) Key("Smart playlists") { smart = true }
                        Key("Mix Builder") { builder = MixSource.Library }
                    }
                    if (playlistBrowser && picks.isNotEmpty() && playlistSelection.isEmpty())
                        Text("No playlists match this filter.", color = muted)
                    if (page.playlistsIncomplete) {
                        Text("Some playlists couldn’t load.", color = muted)
                        Key("Retry playlists") { retry++ }
                    }
                }
                detail?.let { pin ->
                    item {
                        if (phonePlaylist || phoneDaily || phoneRadio) PhonePlaylistTitle(account, home,
                            document?.pin ?: if ((phoneDaily || phoneRadio) && store != null && ready && !failed) pin.remembering(tracks) else pin, when {
                            history.lastOrNull()?.fromSmart == true -> LocalLanguage.current.active[InterfaceLabel.PinBackSmart]
                            fromSearch -> LocalLanguage.current.active[InterfaceLabel.PinBackSearch]
                            tab == Destination.Home -> LocalLanguage.current.active[InterfaceLabel.PinBackHome]
                            tab == Destination.Playlists -> LocalLanguage.current.active[InterfaceLabel.PinBackPlaylists]
                            phoneDaily && tab == Destination.Discover -> LocalLanguage.current.active[InterfaceLabel.PinBackDiscover]
                            else -> LocalLanguage.current.active[InterfaceLabel.Back]
                        }, ::backToList, daily, rename = if (document?.canRename == true) ({
                            playlistEdits.rename = true
                        }) else null, artwork = if (phonePlaylist) ({ coverAction(pin, pencil = true) }) else null)
                        else if (!phoneAlbum && !phoneArtist) Row(verticalAlignment = Alignment.CenterVertically) {
                            Key("Back", click = ::backToList)
                            Text(pin.title, Modifier.weight(1f).padding(start = 10.dp), color = lime,
                                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val candidate = if (store != null && ready && !failed) pin.remembering(tracks) else pin
                            PinButton(candidate, home) { label, click -> Key(label, click = click) }
                        }
                        if (!phonePlaylist) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (pin.hasCoverEditor) {
                                CollectionCover(account, home.gallery.art(pin.key).parts, Modifier.size(48.dp), pin = pin)
                                coverAction(pin)
                            }
                            if (pin.kind != Kind.Artist && pin.kind != Kind.Album) pin.libraryRadio?.let { station ->
                                Key(if (pin.kind == Kind.Genre) boardLanguage[InterfaceLabel.ExploreGenreRadio]
                                    else "${pin.kind.name} radio") { go(tab, station) }
                            }
                            if (pin.kind == Kind.Genre) genreGuide(pin.id)?.let { target ->
                                Key(boardLanguage[InterfaceLabel.ExploreGenre]) { guide = target }
                            }
                            if (pin.hasCoverEditor) Key("Manage playlist") { managePlaylist(pin) }
                            if (television) WebDetail(account.webPage(pin), "Open in web app", television = true)
                            if (source.isSmartPlaylist && ready && !failed && !account.offlineOnly) {
                                val refreshLabel = boardLanguage[if (refreshing) InterfaceLabel.DiscoverRefresh else InterfaceLabel.HomeRefreshMatches]
                                Key(refreshLabel, click = ::refreshBoard)
                            }
                        }
                        // A full list can take many pages. Don't replace the rows under the remote on every play.
                        if (source.isSmartPlaylist && ready && !failed && !refreshing && !account.offlineOnly) {
                            val depends = pin.kind == Kind.Smart ||
                                layout.smart.firstOrNull { it.pin.key == pin.key }?.rules?.usesPlayHistory == true
                            val notice = refreshNotice ?: InterfaceLabel.HomeHistoryChange
                                .takeIf { depends && smartRead != recorded }
                            if (notice != null) Text(boardLanguage[notice], color = muted)
                        }
                        if (!television && !phonePlaylist && store != null && pin.kind in listOf(Kind.Playlist, Kind.Smart, Kind.LocalSmart)) {
                            home.storageKey?.let { PlaylistShortcutButton(it, pin) }
                        }
                        if (sequence != null) {
                            val moreLabel = if (pageFailed) "Retry loading more" else "Load more"
                            val loadNext = { pageFailed = false; pageRetry = true }
                            if (television && (sequence.size > 1 || continuation != null))
                                DetailControls(sequence, refocus, { step -> advance(step) }, pending != null, moreLabel, loadNext) { refocus = 0 }
                            else if (continuation != null && sequence.next == null) {
                                if (pending != null) Text("Loading more…", color = muted)
                                else Key(moreLabel, click = loadNext)
                            }
                        }
                        if (pin.kind == Kind.Album && !account.offlineOnly) access?.let {
                            AlbumMembership(account, it, pin, membershipRevision, signOut, ::libraryChanged)
                        }
                        if (phoneAlbum) {
                            PhoneAlbumHeader(account, pin, album, showRatings, tracks, displayedAlbum.size,
                                page.next != null, descendingAlbum,
                                reverse = { descendingAlbum = !descendingAlbum; shuffling = null; shuffleError = null },
                                savedCount = albumRows?.savedCount, availability = availability,
                                filter = { availability = it; shuffling = null; shuffleError = null },
                                shuffleControl = shuffleControl(null), back = ::backToList, settings = { settings = true },
                                download = if (store == null || tracks.isEmpty()) null else ({
                                    if (offline?.ready == true && !offline.busy && !store.offlineOnly && page.next != null)
                                        store.savePagedAlbum(pin, tracks)
                                    else if (offline?.ready == true && !offline.busy && !store.offlineOnly && albumRows?.savedCount != tracks.size)
                                        store.save(tracks)
                                    else batch = displayedAlbum
                                }),
                                versions = { editions = true }, open = { go(tab, it) },
                                play = { shuffling = null; library.play(displayedAlbum, 0, albumNext) },
                                shuffle = { shuffle(displayedAlbum, source.takeIf { albumNext != null && !it.isHome }) },
                                more = { shuffling = null; batch = displayedAlbum },
                                artwork = albumTurn.artwork(pin, retry))
                        } else if (pin.kind == Kind.Album) {
                            AlbumHeader(account, pin, album, showRatings, tracks, page.next != null, television, { editions = true },
                                { albumTransfers = it }) { go(tab, it) }
                        }
                        if (phoneArtist) phoneArtistContent(pin)
                        else if (pin.kind == Kind.Artist) {
                            ArtistHeader(account, pin, source.artistSection, source.release, page.owned?.partial == true,
                                television, signOut, { go(tab, it) }, { artist -> initialArtist = artist; catalog = true }, ::changeArtist)
                        }
                        if (pin.kind == Kind.Radio && ready && !failed) {
                            val startStation: () -> Unit = {
                                shuffling = null
                                library.startStation(Station(pin), tracks)
                                expanded = true
                            }
                            val newMix: () -> Unit = {
                                if (!refreshing) {
                                    if (tracks.isNotEmpty()) home.rememberBatch(pin, tracks)
                                    refreshBoard()
                                }
                            }
                            if (!phoneRadio) Text(pin.caption(boardLanguage), color = muted)
                            if (refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                            refreshNotice?.let { Text(boardLanguage[it], color = muted) }
                            if (phoneRadio) PhoneRadioControls(tracks.size, shuffleControl(null), startStation, newMix,
                                play = { shuffling = null; library.play(tracks, 0, more) },
                                shuffle = { shuffle(tracks, source.takeIf { more != null }) },
                                more = { shuffling = null; batch = tracks })
                            else {
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    if (tracks.isNotEmpty()) Key(boardLanguage[InterfaceLabel.ExploreStationStart], click = startStation)
                                    Key(boardLanguage[InterfaceLabel.MixRadioNew], click = newMix)
                                }
                                Text(boardLanguage[if (tracks.isEmpty()) InterfaceLabel.ExploreStationEmpty else InterfaceLabel.RadioInfo], color = muted)
                            }
                        }
                    }
                }
                if (source.isHome) {
                    val id = ShelfDisplay.PINS
                    val display = home.displays[id]?.let { adaptive.adaptShelfDisplay(it) }
                    val pins = layout.pins.map { Pick(it, "Pinned") }
                    val restorePin = restored?.takeIf { it.shelf == "pins" }?.key
                    fun browsePin(pin: Pin, batch: List<Track>? = null) {
                        val preview = display?.takeIf { id !in opened }
                        val shown = if (preview == null) layout.pins else layout.pins.take(preview.capacity)
                        go(tab, pin, "pins", neighbors = shown, columns = preview?.width ?: if (television) 0 else 1)
                        // The station may give a different result on the next request.
                        if (batch != null && source.detail == pin) {
                            page = BrowsePage(TrackPage(batch, null))
                            ready = true
                            restoredRevision = retry
                        }
                    }
                    fun activate(pin: Pin) {
                        pinPlayback = null
                        shuffling = null
                        // A release group or artist MBID belongs to Discover, never a library detail request.
                        if (pin.catalogOnly) {
                            pin.catalogAlbum?.let { inlineCatalogAlbum = it }
                            pin.catalogArtist?.let { initialArtist = it; catalog = true }
                            return
                        }
                        val plan = layout.playbackPlan(pin)
                        if (pinsActive && plan != null && store?.online != false && library.listeningAlong.value == null) {
                            pinPlayback = PinPlayback(plan, library.requestPlay())
                        } else pin.directTrack?.let { library.play(listOf(it), 0) } ?: browsePin(pin)
                    }
                    item(key = "home-editor") {
                        if (television || (!home.canEdit && ready)) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (television) {
                                if (display != null && pins.isNotEmpty()) {
                                    SectionKey(LocalLanguage.current.active[InterfaceLabel.HomePinned], id in opened) { toggleSection(id) }
                                } else Heading(LocalLanguage.current.active[InterfaceLabel.HomePinned])
                            }
                            if (television && ready && home.canEdit && (requested.isNotEmpty() || layout.recent || positions.isNotEmpty() || pinCovers != null)) {
                                PageAction(television, LocalLanguage.current.active[if (refreshing || loadingShelves || loadingMore) InterfaceLabel.DiscoverRefresh else InterfaceLabel.Refresh], R.drawable.oh_refresh_cw, ::refreshBoard)
                            }
                            if (television && store != null) PageAction(television, "Downloaded only", R.drawable.oh_download) {
                                downloadedBoard.reset()
                                savedHome = true
                                retry++
                            }
                            if (television && home.canEdit) {
                                val focus = remember { FocusRequester() }
                                val canArrange = television && home.canPin && pins.isNotEmpty()
                                Box(if (!canArrange) Modifier.focusRequester(focus) else Modifier) {
                                    PageAction(television, LocalLanguage.current.active[InterfaceLabel.SavedEditHome], R.drawable.oh_pencil) { editing = true }
                                }
                                if (canArrange) Box(Modifier.focusRequester(focus)) {
                                    Key(LocalLanguage.current.active[InterfaceLabel.PinArrange]) { arrangingPins = true; editing = true }
                                }
                                if (returnToPins) LaunchedEffect(canArrange) {
                                    withFrameNanos { }
                                    focus.requestFocus()
                                    returnToPins = false
                                }
                            } else if (!home.canEdit && ready) Key(LocalLanguage.current.active[InterfaceLabel.PinRetry]) { retry++ }
                        }
                        refreshNotice?.let { Text(boardLanguage[it], color = muted) }
                        if (shelfUpdates && (extras.homeBuild != null || extras.discoverBuild != null)) {
                            Text(LocalLanguage.current.active[InterfaceLabel.PinUpdating], color = muted)
                        }
                        if (home.canEdit && !home.canPin) Text(LocalLanguage.current.active[InterfaceLabel.PinUnavailable], color = muted)
                        else if (pins.isEmpty() && (television || requested.isEmpty() && !layout.recent && positions.isEmpty()))
                            Text(LocalLanguage.current.active[InterfaceLabel.PinHint], color = muted)
                        if (!television && pins.isNotEmpty()) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.weight(1f)) {
                                    if (display != null) PhoneSection(LocalLanguage.current.active[InterfaceLabel.HomePinned], id in opened) { toggleSection(id) }
                                    else Heading(LocalLanguage.current.active[InterfaceLabel.HomePinned])
                                }
                                if (home.canPin) TextButton({ arrangingPins = true; editing = true }) {
                                    Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(17.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(LocalLanguage.current.active[InterfaceLabel.PinArrange])
                                }
                            }
                        }
                        pinPlayback?.let { result ->
                            val language = LocalLanguage.current.active
                            val pin = result.plan.pin
                            val pending = result.message == InterfaceLabel.PinPreparing
                            val songs = result.songs
                            if (songs != null) {
                                PinBatchActions(pin.title, television, { browsePin(pin, songs) }, { pinPlayback = null })
                            } else {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    result.message?.let {
                                        Text(language[it].replace("{title}", pin.title), Modifier.align(Alignment.CenterVertically))
                                    }
                                    Key(language[if (pending) InterfaceLabel.Cancel else InterfaceLabel.Close]) { pinPlayback = null }
                                }
                            }
                        }
                    }
                    if (display != null && id !in opened) {
                        shelfPreview(account, home, display, television, pins, shelf = "pins", restoreKey = restorePin, songMenu = shelfSongMenu,
                            restored = { restored = null }) { activate(pins[it].pin) }
                    } else if (shelves && pins.isNotEmpty()) item {
                        TelevisionShelf(account, pins, home, showPin = false, restoreKey = restorePin, songMenu = shelfSongMenu,
                            onRestored = { restored = null }) { _, pin -> activate(pin) }
                    } else itemsIndexed(layout.pins, key = { i, _ -> lineKey("pins", i) }) { _, pin ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            when (pin.kind) {
                                Kind.CatalogAlbum, Kind.CatalogArtist -> Cover(account, "", Modifier.size(48.dp), tile = pin.catalogTile)
                                Kind.Artist -> Cover(account, pin.id, Modifier.size(48.dp), artist = pin)
                                Kind.Album -> Cover(account, pin.id, Modifier.size(48.dp))
                                Kind.Track -> Cover(account, pin.track(), Modifier.size(48.dp))
                                else -> CollectionCover(account, home.gallery.art(pin.key).parts, Modifier.size(48.dp), pin = pin)
                            }
                            MusicRow(pin.title, pin.caption(LocalLanguage.current.active, includeKind = true), false) {
                                activate(pin)
                            }
                        }
                    }
                }
                if (television && selectable != null) item {
                    Key("Select music") { shuffling = null; collections = selectable }
                }
                val groups = if (discover) emptyMap() else if (playlistShelves != null) playlistShelves.groups else picks.groupBy { it.shelf }
                val discoverRows = if (discover) home.discover.rows(picks, page.guides, if (requested == loadedShelves) extras else HomePicks(),
                    phone = !television).associateBy { it.id } else emptyMap()
                val names = when {
                    discover -> discoverRows.keys
                    source.isHome -> visible.map { it.title }
                    else -> groups.keys
                }
                fun filteredAt(position: Int) {
                    custom.show(this, positions[position], restored?.shelf, restored?.key, { restored = null }, ::browseSection, shelfSongMenu) { key, pin, neighbors, width ->
                        go(tab, pin, key, neighbors = neighbors, columns = width)
                    }
                }
                for ((position, rowID) in names.withIndex()) {
                    if (source.isHome) filteredAt(position)
                    val row = discoverRows[rowID]
                    // Use the original group for data and focus. Headings can be renamed or duplicated.
                    val all = row?.rows ?: groups[rowID].orEmpty()
                    if (row?.block == DiscoverBlock.Genres) item {
                        Key(LocalLanguage.current.active[InterfaceLabel.DiscoverFindGenre]) { genreSearch = true }
                    }
                    val shelf = visible.firstOrNull { it.title == rowID }
                    val customName = shelf?.let { layout.titles[it] }
                        ?: row?.block?.takeUnless { it == DiscoverBlock.Albums }?.let { home.discover.titles[it] }
                    val name = when {
                        customName != null -> customName
                        row == null -> shelf?.label(browseLanguage) ?: rowID
                        row.block == DiscoverBlock.Albums -> row.title
                        else -> row.block.label(browseLanguage)
                    }
                    val id = row?.id ?: shelf?.key
                    val cards = row?.guides ?: shelf?.takeIf { requested == loadedShelves }?.let { extras.guides(it) }.orEmpty()
                    val dedicated = row?.block?.recommendation != null || shelf?.guidePreview == true
                    val single = cards.singleOrNull()?.takeIf { dedicated }
                    val style = if (row != null) home.discover.displays[row.block] else home.displays[id]
                    val display = (style ?: if (dedicated || !television && shelf == HomeShelf.Added)
                        discoveryDisplay(television) else null)?.let { adaptive.adaptShelfDisplay(it) }
                    val shortcut = shelf?.shortcut
                    if (shortcut != null) {
                        item(key = "shortcut:" + shortcut.key) {
                            if (television) Key("$name  ›") { openShortcut(shortcut) }
                            else PhoneSection(name) { openShortcut(shortcut) }
                        }
                        continue
                    }
                    val historyPage = shelf?.let(extras::historyFor)
                    if (requested == loadedShelves && display?.preview != false && shelf != null &&
                        historyPage != null && historyPage.listens.isNotEmpty()) {
                        listenShelf(account, home, historyPage, television, display, shelf.key in opened, shelf,
                            restoreKey = restored?.takeIf { it.shelf == "rows:$rowID" }?.key, restored = { restored = null },
                            toggle = { toggleSection(shelf.key) }, listen = ::lookupListen)
                        continue
                    }
                    val feature = row?.block?.preview ?: shelf?.takeIf { it.discovery }
                    if (feature != null || single != null) {
                        val styleForCards = adaptive.adaptShelfDisplay(display ?: discoveryDisplay(television))
                        val heading = customName ?: feature?.titleFor(styleForCards.period, browseLanguage) ?: name
                        val data = single?.preview(styleForCards.capacity)
                            ?: if (requested == loadedShelves && periods[feature] == loadedPeriods[feature]) extras.previews[feature] else null
                        val anchor = "rows:$rowID"
                        val headingID = "heading:$anchor"
                        item(key = headingID) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                val show = {
                                    if (television) restored = ReturnPage(source, page, scroll, headingID, "", null)
                                    if (single != null) guide = single
                                    if (feature == HomeShelf.Told) choices = ""
                                    if (feature == HomeShelf.Groups) taste = true
                                    feature?.weekly?.let { weekly = it }
                                    feature?.explore?.let { chartStart = it; chartPeriod = styleForCards.period; exploring = true }
                                    Unit
                                }
                                if (television) {
                                    DiscoveryHeading(heading, restored?.shelf == headingID, { restored = null }, show)
                                } else PhoneSection(heading, click = show)
                            }
                            if (display?.preview != false && data != null) {
                                val build = data.weeklyRefresh
                                val notice = if (build != null) weeklyNotice else null
                                if (notice == InterfaceLabel.ShowNewPicks) {
                                    val update = { reloadShelves(listOf(HomeShelf.Week)) }
                                    if (television) Key(boardLanguage[notice], click = update)
                                    else TextButton(onClick = update) { Text(boardLanguage[notice], color = lime) }
                                } else {
                                    val summary = notice?.let { boardLanguage[it] } ?: data.summary(LocalLanguage.current.active)
                                    if (summary.isNotBlank()) Text(summary, color = muted)
                                    else if (data.cards.isEmpty()) Text(boardLanguage[InterfaceLabel.EmptyGuide], color = muted)
                                }
                                if (build != null && notice == null) WatchWeeklySet(account, build,
                                    boardVisible() && !loadingShelves && !refreshing && store?.online != false, signOut) { fresh ->
                                    if (extras.previews[HomeShelf.Week]?.weeklyRefresh === build && !loadingShelves) {
                                        when {
                                            fresh == null -> weeklyNotice = InterfaceLabel.DiscoverStillUpdating
                                            data.cards.isNotEmpty() -> weeklyNotice = InterfaceLabel.ShowNewPicks
                                            else -> extras = extras.replacingWeek(build, fresh)
                                        }
                                    }
                                }
                            }
                        }
                        if (data != null && styleForCards.preview) {
                            shelfPreview(account, home, styleForCards, television, emptyList(),
                                restoreKey = restored?.takeIf { it.shelf == anchor }?.key, restored = { restored = null },
                                cards = data.cards, foreground = foreground, shelf = anchor,
                                refreshingCards = loadingShelves,
                                preview = if (account.offlineOnly || store?.online == false) null else { item, album ->
                                    SampleButton(item, library, television, signOut, headphones = true, weekly = album)
                                }) { index ->
                                val card = data.cards[index]
                                if (television) restored = ReturnPage(source, page, scroll, anchor, card.returnKey(index), null)
                                if (feature == HomeShelf.Told) choices = card.preference.orEmpty()
                                if (feature == HomeShelf.Groups) { groupFirst = card.preference; taste = true }
                                selectedPick = card.weekly
                                weekly = feature?.weekly
                                val entry = card.guide?.items?.singleOrNull()
                                val direct = entry?.local
                                if (!television && direct != null && !entry.canPlay && entry.recommendation == null)
                                    go(tab, direct, shelf = anchor)
                                else guide = card.guide
                            }
                        }
                        continue
                    }
                    val hasMore = shelf != null && extras.continuation(shelf) != null
                    val songSection = shelf != null && all.firstOrNull()?.pin?.kind == Kind.Track
                    val linked = shelf?.headingSource(source.artistScope, preview = display?.preview != false && all.isNotEmpty())
                    val controls = id != null && (linked != null || display != null || hasMore || songSection || shelf != null && all.size > ShelfDisplay.STANDARD)
                    val rows = if (shelf != null && controls && id !in opened && display == null) shelf.standardPreview(all) else all
                    if (controls) {
                        if (linked != null) {
                            item(key = shelf.anchor) {
                                val requester = remember { FocusRequester() }
                                Box(Modifier.focusRequester(requester)) {
                                    if (television) Key("$name  ›") { browseList(linked, shelf.anchor) }
                                    else PhoneSection(if (shelf == HomeShelf.Added && customName == null) LocalLanguage.current.active[InterfaceLabel.SavedAdded] else name) {
                                        browseList(linked, shelf.anchor)
                                    }
                                }
                                if (restored?.shelf == shelf.anchor) LaunchedEffect(restored) {
                                    if (television) {
                                        withFrameNanos { }
                                        requester.requestFocus()
                                    }
                                    restored = null
                                }
                            }
                            if (display?.preview == false) continue
                            if (all.isEmpty() && cards.isEmpty()) {
                                if (!loadingShelves && requested == loadedShelves && headings == loadedHeadings && extras.emptyPreview(shelf)) {
                                    item { Text(boardLanguage[historyPage?.note ?: InterfaceLabel.EmptyGuide], color = muted) }
                                }
                                continue
                            }
                        } else item {
                            if (television) SectionKey(name, id in opened) { toggleSection(id) }
                            else PhoneSection(name, id in opened) { toggleSection(id) }
                        }
                        if (songSection && id in opened) item {
                            val songs = remember(extras, shelf) { extras.songs(shelf) }
                            if (songs.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Key(boardLanguage[InterfaceLabel.Play]) { shuffling = null; library.play(songs, 0, extras.continuation(shelf)) }
                                if (songs.size > 1 || hasMore) Key(boardLanguage[shuffleControl(shelf).label]) {
                                    shuffle(songs, extras.shuffleSource(shelf), shelf)
                                }
                                Key(boardLanguage[InterfaceLabel.MorePick]) { shuffling = null; batch = songs }
                            }
                        }
                        if (id !in opened && display != null) {
                            shelfPreview(account, home, display, television, rows,
                                cards, restored?.takeIf { it.shelf == "rows:$rowID" }?.key, { restored = null },
                                shelf = "rows:$rowID", songMenu = shelfSongMenu) { i ->
                                if (cards.isNotEmpty()) guide = cards[i]
                                else choose(i, "rows:$rowID", rows.take(display.capacity), display.width)
                            }
                            continue
                        }
                    }
                    if (cards.isNotEmpty()) item {
                        if (!controls) Heading(name)
                        val one = cards.singleOrNull()
                        if (one != null && one.title == (row?.title ?: rowID)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                one.items.firstNotNullOfOrNull { it.tile }?.let { tile ->
                                    Cover(account, "", Modifier.size(56.dp), tile = tile)
                                }
                                MusicRow(one.hint, "Browse", false) { guide = one }
                            }
                        } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (group in cards) Key(group.title) { guide = group }
                        }
                    } else if (playlistBrowser || phoneSearch && tab == Destination.Playlists) {
                        val width = if (categoryGrid) adaptive.effectiveGridColumns(resultDisplay.width) else resultDisplay.width
                        if (name != "Playlists") item { Heading(name) }
                        items((rows.size + width - 1) / width, key = { lineKey("rows:$rowID", it) }) { line ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                repeat(width) { column ->
                                    val pick = rows.getOrNull(line * width + column)
                                    Box(Modifier.weight(1f)) {
                                        SelectionCell(collectionRows, pick?.pin?.let { collectionRows?.index(it) }) { hold ->
                                            if (pick != null) PhonePlaylistCard(account, home, pick, categoryGrid, compact = resultDisplay.compact, play = playPlaylist,
                                                select = if (selectable != null && pick.pin.selectableCollection) hold else null, manage = { managePlaylist(pick.pin) },
                                                open = { choose(line * width + column, "rows:$rowID", rows, width) })
                                        }
                                    }
                                }
                            }
                        }
                    } else if (shelves) item {
                        if (!controls) Heading(name.ifBlank { tab.name })
                        TelevisionShelf(account, rows, home, songMenu = shelfSongMenu, playMix = { library.play(it, 0) },
                            restoreKey = restored?.takeIf { it.shelf == "rows:$rowID" }?.key,
                            onRestored = { restored = null }, manage = if (tab == Destination.Playlists) ::managePlaylist else null
                        ) { index, _ -> choose(index, "rows:$rowID", rows) }
                    } else if (categoryMode || phoneSearch) {
                        val top = phoneSearch && tab == Destination.All
                        if (top) item { Heading(name) }
                        items((rows.size + categoryColumns - 1) / categoryColumns, key = { lineKey("rows:$rowID", it) }) { line ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                repeat(categoryColumns) { cell ->
                                    Box(Modifier.weight(1f)) {
                                        val pick = rows.getOrNull(line * categoryColumns + cell)
                                        if (pick != null) {
                                            SelectionCell(collectionRows, collectionRows?.index(pick.pin), grid = if (top) resultDisplay.grid else categoryGrid) { hold ->
                                                val open = { choose(line * categoryColumns + cell, "rows:$rowID", rows, categoryColumns) }
                                                if (top) PhoneLibraryHit(account, home, pick.pin, resultDisplay,
                                                    hold.takeIf { selectable != null && pick.pin.selectableCollection }, open)
                                                else CategoryCollection(account, pick, categoryGrid, home, resultDisplay.compact, hold, open)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else itemsIndexed(rows, key = { i, _ -> lineKey("rows:$rowID", i) }) { index, pick ->
                        if (index == 0 && !controls) Heading(name)
                        SelectionCell(collectionRows, collectionRows?.index(pick.pin)) { hold ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (pick.pin.isCollection) CollectionCover(account,
                                    pick.art.parts.ifEmpty { home.gallery.art(pick.pin.key).parts }, Modifier.size(48.dp), pin = pick.pin)
                                if (pick.pin.kind == Kind.Artist) Cover(account, pick.pin.id, Modifier.size(48.dp), artist = pick.pin)
                                if (pick.pin.kind == Kind.Album) Cover(account, pick.pin.id, Modifier.size(48.dp))
                                pick.pin.directTrack?.let { Cover(account, it, Modifier.size(48.dp)) }
                                MusicRow(pick.pin.title, pick.mix?.summary(LocalLanguage.current.active) ?: if (pick.tracks.isEmpty()) pick.subtitle
                                    else "${pick.tracks.size} in your library", false,
                                    hold = if (selectable == null || !pick.pin.selectableCollection) null else if (!television) hold else ({
                                        shuffling = null
                                        collections = CollectionSelection.from(picks, pick.pin)
                                    }), holdLabel = "Select music") { choose(index, "rows:$rowID", rows, 1) }
                                if (tab == Destination.Playlists && pick.pin.hasCoverEditor)
                                    LabeledKey("⋯", "Manage " + pick.pin.title) { managePlaylist(pick.pin) }
                                PinButton(if (store != null) pick.pin.remembering(pick.tracks) else pick.pin, home) { label, click -> Key(label, click = click) }
                            }
                        }
                    }
                    if (hasMore && id in opened) item(key = "more:" + shelf.key) {
                        val busy = paging == shelf || loadingShelves
                        if (busy && !television) Text(LocalLanguage.current.active[InterfaceLabel.SavedLoading], color = muted)
                        else Box(Modifier.onFocusChanged {
                            if (it.hasFocus) focusedPager = shelf
                            else if (focusedPager == shelf) focusedPager = null
                        }) {
                            val label = when {
                                busy -> LocalLanguage.current.active[InterfaceLabel.SavedLoading]
                                pageError == shelf -> boardLanguage[InterfaceLabel.HomeRetryShelf].replace("{title}", name)
                                else -> boardLanguage[InterfaceLabel.HomeLoadShelf].replace("{title}", name)
                            }
                            Key(label) {
                                if (!busy && paging == null) { pageError = null; paging = shelf }
                            }
                        }
                    }
                }
                if (source.isHome) filteredAt(names.size)
                if (discover && !television) item(key = "discover-links") { discoverLinks() }
                val recentDisplay = if (source.isHome && layout.recent) home.displays[ShelfDisplay.RECENT]?.let { adaptive.adaptShelfDisplay(it) } else null
                val previewRecent = recentDisplay != null && ShelfDisplay.RECENT !in opened
                if (source.isHome || discover && requested.isNotEmpty()) {
                    if (loadingShelves) item { Text(boardLanguage[InterfaceLabel.HomeLoadingSections], color = muted) }
                    if (!loadingShelves && requested == loadedShelves && extras.unavailable.isNotEmpty()) item {
                        val names = extras.unavailable.joinToString { if (source.isHome) layout.title(it, boardLanguage) else it.label(boardLanguage) }
                        Text(boardLanguage[InterfaceLabel.HomeSectionFailure].replace("{title}", names), color = muted)
                        Key(boardLanguage[InterfaceLabel.HomeRetrySections]) { reloadShelves(extras.unavailable) }
                    }
                    if (source.isHome && layout.recent) item {
                        if (recentDisplay == null) Heading(LocalLanguage.current.active[InterfaceLabel.SavedAdded])
                        else SectionKey(LocalLanguage.current.active[InterfaceLabel.SavedAdded], !previewRecent) { toggleSection(ShelfDisplay.RECENT) }
                    }
                }
                if (localOnly && offline != null) item {
                    Column(Modifier.fillMaxWidth().padding(bottom = if (phoneOffline) 12.dp else 0.dp),
                        verticalArrangement = Arrangement.spacedBy(if (phoneOffline) 12.dp else 0.dp)) {
                        if (phoneOffline) PhoneOfflineHeader(shelf, localSongs.size, { shelf = it }, offlineFilter, { offlineFilter = it }) {
                            downloadTools = !downloadTools
                        }
                        TransferStatus(store, offline)
                        UnfinishedDownloads(store, offline)
                        EditStatus(store)
                        offline.message?.let { Text(it, color = muted) }
                        if (television || downloadTools) {
                            @Composable fun tools() {
                                Text("${offline.songs.size} saved · ${storageSize(offline.songs.sumOf { it.bytes })}", color = muted)
                                if (phoneOffline) MenuAction(false, R.drawable.oh_search, "Search downloads") { openFiles(offlineFilter) }
                                DownloadCollections(store, layout.smart, home.filters, television, { downloadDraft = it }) { library.play(it, 0) }
                                DownloadMaintenance(store, offline, television)
                            }
                            if (phoneOffline) StoragePanel { tools() } else tools()
                        }
                        if (offline.songs.isNotEmpty()) {
                            if (phoneOffline) OfflineSongFilter(localFilter) { localFilter = it }
                            else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Key("All", localFilter == null) { localFilter = null }
                                Key("Favorites", localFilter == FeedbackField.Favorite) { localFilter = FeedbackField.Favorite }
                                Key("Rated", localFilter == FeedbackField.Rating) { localFilter = FeedbackField.Rating }
                            }
                        }
                    }
                }
                if (store != null && detail != null && savedCount > 0) item {
                    if (phonePlaylist) Text("Only downloaded tracks from the last sync will play.",
                        color = muted, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        PrimaryButton(onClick = {
                            val available = store.downloaded(home.layout.savedBatch(detail, store.status.value.index))
                            if (available.isNotEmpty()) library.play(available, 0)
                        }, modifier = Modifier.weight(1f, fill = false)) {
                            Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                            Text(LocalLanguage.current.active[InterfaceLabel.MixPlayDownloaded].replace("{n}", savedCount.toString()), Modifier.padding(start = 6.dp))
                        }
                        if (phonePlaylist) AlbumIcon("More", R.drawable.oh_ellipsis_vertical) {
                            shuffling = null
                            batch = emptyList()
                        }
                    }
                }
                if (failed && page.next == null) item {
                    if (smartLimit) Text("More than 10,000 matches. Narrow the rules to continue.")
                    if (phoneSearch) PhoneSearchFailure({ retry++ },
                        if (store == null) null else ({ openFiles(source.query) }))
                    else Key(LocalLanguage.current.active[InterfaceLabel.PinLoadRetry]) { retry++ }
                    if (store != null && !smartLimit) layout.smart.firstOrNull { it.pin.key == detail?.key }?.let { list ->
                        OfflineSmartButton(store, list) { library.play(it, 0) }
                    }
                    layout.mixes.firstOrNull { it.pin.key == detail?.key }?.let { mix ->
                        val local = remember(offline?.songs, mix) {
                            DownloadedMixIndex(offline?.songs.orEmpty().associate { it.track.id to it.track }).songs(mix)
                        }
                        if (local.isNotEmpty()) Key(LocalLanguage.current.active[InterfaceLabel.MixPlayDownloaded].replace("{n}", local.size.toString())) { library.play(local, 0) }
                    }
                    if (store != null && !phoneSearch) {
                        if (source.searchable) Key("Search downloads") { openFiles(source.query) }
                        else Key("Open downloads") { go(Destination.Downloads) }
                    }
                }
                else if (!ready && phonePlaylist && source.isSmartPlaylist) {
                    item {
                        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(if (smartPreview.first == 0) LocalLanguage.current.active[InterfaceLabel.SavedLoading] else LocalLanguage.current.active[InterfaceLabel.SavedLoading] + " · " + smartPreview.first,
                                color = muted, style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(Modifier.fillMaxWidth(), color = lime)
                        }
                    }
                    itemsIndexed(smartPreview.second) { index, track ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text((index + 1).toString(), Modifier.widthIn(min = 38.dp).padding(horizontal = 6.dp), color = muted)
                            Column {
                                Text(track.title, color = lettering, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(track.artist, color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                else if (!ready) item { Text(LocalLanguage.current.active[InterfaceLabel.SavedLoading], color = muted) }
                else if (discover && discoverNotice == null && discoverRows.isEmpty() && (requested.isEmpty() || !loadingShelves && requested == loadedShelves && extras.unavailable.isEmpty())) item {
                    Text(LocalLanguage.current.active[InterfaceLabel.DiscoverEmpty], color = muted)
                }
                else if (detail?.kind == Kind.Mix && tracks.isEmpty()) item {
                    Text(LocalLanguage.current.active[InterfaceLabel.MixDailyEmpty], color = muted)
                    Key(LocalLanguage.current.active[InterfaceLabel.MixRefresh]) { retry++ }
                }
                else if (categoryMode && tab == Destination.Favorites && tracks.isEmpty() && page.next == null) item {
                    EmptyFavorites(source.query.isNotEmpty() || source.hasLibraryFilters || source.account != null) {
                        search = ""
                        categoryPanel = null
                        submitSearch(rules = SmartRules(), group = null, order = null)
                    }
                }
                else if (genreSuggestion == null && !discover && detail?.kind != Kind.Radio && !(phoneSearch && tab == Destination.All && source.query.isBlank()) &&
                    !(inlineCatalogEnabled && (inlineCatalog.loading || inlineCatalog.hasResults)) &&
                    page.recentPlays == null && tracks.isEmpty() && playlistOrder == null && picks.isEmpty() && page.guides.isEmpty() && visible.isEmpty() && (!source.isHome || layout.recent)) item {
                    Text(when {
                        page.owned != null && page.next != null -> "Load more to check the remaining releases."
                        page.owned != null -> "No library releases of this type."
                        detail?.kind == Kind.Artist -> "No matches in your library for " + source.artistSection.label + "."
                        tab == Destination.All && detail == null && source.query.isBlank() -> "Search artists, albums and tracks together."
                        localOnly && (offline?.ready != true || matches == null) -> "Checking downloads…"
                        localOnly && localFilter != null -> "No matches in saved ratings and favorites."
                        phoneOffline -> if (localQuery.isEmpty()) shelf.empty else "No matching songs."
                        localOnly && source.query.isEmpty() -> "Use More on a song to save it here."
                        source.query.isNotEmpty() -> LocalLanguage.current.active[InterfaceLabel.SearchNoMatch]
                        else -> LocalLanguage.current.active[InterfaceLabel.HomeNoMusic]
                    }, color = muted)
                }
                if (previewRecent && tracks.isNotEmpty()) {
                    shelfPreview(account, home, recentDisplay, television,
                        tracks.take(recentDisplay.capacity).map { Pick(it.pin(), "Recently added") }, songMenu = shelfSongMenu) { index ->
                        shuffling = null
                        library.play(tracks, index, more)
                    }
                    return@LazyColumn
                }
                if (phonePlaylist && savedCount == 0) item {
                    PhonePlaylistActions(tracks.size, playlistRows.isNotEmpty(), page.next != null, playlist?.savedCount, availability,
                        filter = { availability = it; shuffling = null; shuffleError = null },
                        shuffleControl = shuffleControl(null),
                        play = { shuffling = null; library.play(playlistRows, 0, playlistNext) },
                        shuffle = { shuffle(playlistRows, source.takeIf { playlistNext != null }) },
                        refresh = if (source.isSmartPlaylist && ready && !failed && !account.offlineOnly) ::refreshBoard else null,
                        refreshing = refreshing, more = { shuffling = null; batch = playlistRows })
                } else if (categoryMode && categoryOptions && tracks.isNotEmpty()) item {
                    MenuAction(false, R.drawable.oh_ellipsis_vertical, "More") { shuffling = null; batch = tracks }
                }
                if (artistOverview && !showingSongs) return@LazyColumn
                if (detail?.kind == Kind.Artist && source.artistSection == ArtistSection.Popularity && tracks.isNotEmpty()) item {
                    Text("ListenBrainz top 50 first when available. Other songs stay in library order.", color = muted)
                }
                if (phoneSearch && tab == Destination.All && tracks.isNotEmpty()) item { Heading(if (access == null) "Songs in your library" else "Songs on the server") }
                if (!categoryMode && (!phoneSearch || searchSongActions) && !phonePlaylist && !phoneRadio && !phoneAlbum && !phoneArtist && tracks.isNotEmpty()) item {
                    if (source.artistSection == ArtistSection.Appearances) Heading("Guest tracks")
                    if (!phoneSearch && tab == Destination.All && detail == null) Heading("Tracks")
                    if (phoneSearch || phoneOffline || (phoneDaily && daily != null)) {
                        PlaylistTransport(tracks.size, true, shuffleControl(null),
                            play = { shuffling = null; library.play(tracks, 0, more) },
                            shuffle = { shuffle(tracks, source.takeIf { more != null }) },
                            refresh = null, refreshing = false, more = { shuffling = null; batch = tracks })
                    } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Key(boardLanguage[InterfaceLabel.Play]) { shuffling = null; library.play(tracks, 0, more) }
                        Key(boardLanguage[shuffleControl(null).label]) {
                            shuffle(tracks, source.takeIf { more != null && !it.isHome })
                        }
                        if (daily == null) {
                            Text(if (tracks.size == 1) "1 track" else "${tracks.size} tracks", Modifier.weight(1f), color = muted, fontSize = 13.sp)
                        } else Spacer(Modifier.weight(1f))
                        Key(boardLanguage[InterfaceLabel.MorePick]) { shuffling = null; batch = tracks }
                    }
                }
                if (!phonePlaylist && !phoneAlbum && !phoneArtist && (if (phoneSearch) searchSongActions else categoryOptions) && store != null && !localOnly && tracks.isNotEmpty()) item {
                    DownloadControl(store, tracks)
                    val collection = detail?.let { DownloadCollection.from(it) }
                    val policy = offline?.index?.policy
                    if (policy != null && collection != null && !offline.busy) {
                        CollectionAction(policy, collection) { downloadDraft = it }
                    }
                }
                if (reviewMissing && detail != null && !account.offlineOnly && store?.online != false) item {
                    if (showRequests) {
                        MenuAction(television, R.drawable.oh_list_music, "Review missing songs") { tool = PlaylistTool.Missing(detail) }
                    }
                }
                if (daily != null) {
                    mixRows(daily, account, library, television, playingRow, signOut, songRequests,
                        restored?.shelf, { restored = null }, { pin, anchor -> go(tab, pin, anchor) },
                        { shuffling = null; library.play(daily.tracks, it) },
                        inlineSongs, { shuffling = null; selection = TrackSelection(daily.tracks, it) },
                        { shuffling = null; actions = it })
                } else if (shelves && tracks.isNotEmpty()) item {
                    TelevisionShelf(account, tracks.map { Pick(it.pin(), if (source.isHome) "Recently added" else "Tracks") }, home,
                        showPin = false, songMenu = shelfSongMenu) { index, _ -> library.play(tracks, index, more) }
                } else if (phoneAlbum) itemsIndexed(displayedAlbum) { index, track ->
                    val info = album.trackInfo(track, detail, showRatings.value, page.page?.serverPlays?.get(track.id))
                    val position = track.trackNumber ?: (tracks.indexOf(track) + 1)
                    SelectionCell(inlineSongs, index) { hold ->
                        PhoneAlbumTrack(track, position, index == playingRow, info, album,
                            play = { shuffling = null; library.play(displayedAlbum, index, albumNext) },
                            select = hold,
                            more = { shuffling = null; actions = track })
                    }
                } else if (playlistOrder != null) items(playlistOrder.size) { position ->
                    when (val slot = playlistOrder[position]) {
                        is PlaylistSlot.Missing -> UnavailablePlaylistRow(slot, position, library,
                            !account.offlineOnly && store?.online != false, television, signOut)
                        is PlaylistSlot.Playable -> {
                            val index = slot.queueIndex
                            val track = tracks[index]
                            val play = { shuffling = null; library.play(tracks, index, more); Unit }
                            val select = { shuffling = null; selection = TrackSelection(tracks, index) }
                            val menu = { shuffling = null; actions = track }
                            SelectionCell(inlineSongs, index) { hold ->
                                if (phonePlaylist) PhonePlaylistTrack(track, position, index == playingRow,
                                    playlist?.downloadedIds?.contains(track.id), player = library, play = play, select = hold, more = menu)
                                else Row(verticalAlignment = Alignment.CenterVertically) {
                                    MusicRow("${position + 1}  " + track.title, track.artist, index == playingRow,
                                        hold = select, click = play)
                                    Key("More", click = menu)
                                }
                            }
                        }
                    }
                } else if (phonePlaylist) itemsIndexed(playlistRows) { index, track ->
                    SelectionCell(inlineSongs, index) { hold ->
                        PhonePlaylistTrack(track, index, index == playingRow, playlist?.downloadedIds?.contains(track.id), player = library,
                            play = { shuffling = null; library.play(playlistRows, index, playlistNext) },
                            select = hold,
                            more = { shuffling = null; actions = track })
                    }
                } else if (phoneRadio) itemsIndexed(tracks) { index, song ->
                    SelectionCell(inlineSongs, index) { hold ->
                        CategoryTrack(account, song, song.artist, index == playingRow, grid = false,
                            open = { shuffling = null; library.play(tracks, index, more) },
                            hold = hold, more = { shuffling = null; actions = song })
                    }
                } else if (categoryMode || phoneSearch) {
                    items((tracks.size + categoryColumns - 1) / categoryColumns) { line ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            repeat(categoryColumns) { cell ->
                                Box(Modifier.weight(1f)) {
                                    val index = line * categoryColumns + cell
                                    val song = tracks.getOrNull(index)
                                    if (song != null) {
                                        val plays = page.page?.serverPlays?.get(song.id)
                                        val label = when (plays) {
                                            null -> song.artist
                                            1L -> "1 server play · " + song.artist
                                            else -> "$plays server plays · " + song.artist
                                        }
                                        SelectionCell(inlineSongs, index, grid = categoryGrid) { hold ->
                                            CategoryTrack(account, song, label, index == playingRow, categoryGrid, compact = resultDisplay.compact,
                                                open = { shuffling = null; library.play(tracks, index, more) },
                                                hold = hold,
                                                more = { shuffling = null; actions = song })
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else itemsIndexed(tracks) { index, track ->
                    SelectionCell(inlineSongs, index) { hold ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            val active = index == playingRow
                            val isAlbum = detail?.kind == Kind.Album
                            if (isAlbum && album.flames.isNotEmpty()) FlameIcon(album.flames[track.id])
                            val number = track.trackNumber ?: index + 1
                            val disc = track.discNumber?.takeIf { it > 1 }?.let { "$it." }.orEmpty()
                            val title = if (isAlbum) "$disc$number  " + track.title else track.title
                            val subtitle = buildList {
                                page.page?.serverPlays?.get(track.id)?.let { add(if (it == 1L) "1 server play" else "$it server plays") }
                                if (source.artistSection == ArtistSection.Appearances) add(track.album)
                                if (isAlbum) track.durationSeconds?.let { add(clockText((it * 1000).toLong())) }
                                if (isAlbum && showRatings.value || source.artistSection == ArtistSection.Rated) {
                                    album.ratings[track.id]?.takeIf { it > 0 }?.let { add("★".repeat(it)) }
                                }
                                if (localOnly) ledger?.summary(track.id)?.takeIf { it.isNotEmpty() }?.let { add(it) }
                                if (localOnly) add(DownloadSearch.songDetail(track))
                                else if (!isAlbum || track.artist != detail?.detail) add(track.artist)
                            }.joinToString("  ·  ")
                            MusicRow(title, subtitle, active, hold = if (!television) hold else ({
                                shuffling = null
                                selection = TrackSelection(tracks, index)
                            })) {
                                shuffling = null
                                library.play(tracks, index, more)
                            }
                            if (phoneArtist || phoneOffline) AlbumIcon("More", R.drawable.oh_ellipsis_vertical, raised = false) {
                                shuffling = null
                                actions = track
                            } else Key(boardLanguage[InterfaceLabel.MorePick]) { shuffling = null; actions = track }
                        }
                    }
                }
                if (page.next != null && !refreshing) item {
                    Key(if (loadingMore) LocalLanguage.current.active[InterfaceLabel.SavedLoading] else if (failed) "Retry page" else "Load more") {
                        refreshNotice = null
                        loadingMore = true
                    }
                    // DN expires the history filter clock after 24 hours. Let the listener
                    // replace the results instead of silently appending a different snapshot.
                    if (failed && !loadingMore && source.account?.usesClock == true) {
                        Text(boardLanguage[refreshNotice ?: InterfaceLabel.HomeExpiredPage], color = muted)
                        Key(boardLanguage[InterfaceLabel.HomeFirstPage], click = ::refreshBoard)
                    }
                } else if (detail?.kind == Kind.Album && ready && !failed) {
                    if (compareAlbum && missingAlbum.isNotEmpty() && (!phoneAlbum || availability == PlaylistAvailability.All)) {
                        item { Heading("Missing tracks") }
                        val rows = if (phoneAlbum && descendingAlbum) missingAlbum.asReversed() else missingAlbum
                        itemsIndexed(rows) { _, song ->
                            MissingSongRow(song, library, songRequests, television, signOut)
                        }
                    }
                    item { AlbumFooter(album.notes, tracks, phoneAlbum) }
                }
                if (inlineCatalogEnabled) {
                    val libraryArtistIds = picks.mapNotNullTo(mutableSetOf()) { pick ->
                        if (pick.pin.kind == Kind.Artist) pick.pin.id else null
                    }
                    inlineCatalogSections(
                        account = account,
                        player = library,
                        state = inlineCatalog,
                        tab = tab,
                        display = if (categoryGrid && adaptive.isTabletLayout) resultDisplay.copy(columns = categoryColumns) else resultDisplay,
                        libraryArtistIds = libraryArtistIds,
                        expired = signOut,
                        openArtist = { artist -> initialArtist = artist; catalog = true },
                        openAlbum = { album -> inlineCatalogAlbum = album },
                        requestSong = { song -> inlineCatalogSongRequest = song },
                        addRecording = { song -> tool = PlaylistTool.Recording(song) },
                    )
                }
            }
            if (alphabet && inline?.rows == null) key(source, retry) {
                AlphabetRail(source.librarySort, picks, tracks, categoryColumns, scroll, page.next, loadingMore, failed) {
                    loadingMore = true
                }
            }
            }
        }
    }
    AdaptiveLibraryShell(
        adaptive = adaptive,
        tab = if (fromSearch || fileSearch != null) Destination.All else tab,
        offline = account.offlineOnly || savedHome == true,
        downloads = store != null,
        inSettings = settings,
        requests = { requests = true },
        settings = { settings = true },
        go = { selectRoot(it) }
    ) {
        browseHeader()
        BoxWithConstraints(Modifier.weight(1f)) {
            val availableWidth = maxWidth
            val shelves = television && (onBoard || source.artistCollections || detail == null &&
                (source.isHome || tab == Destination.All || tab == Destination.Discover || tab == Destination.Artists || tab == Destination.Albums || tab == Destination.Added || tab == Destination.Playlists))
            // The outer constraints now include the phone tab bar. The split deck
            // sits above it and still needs 370 dp of its own for all actions.
            val wideSplit = !shelves && current != null && !television && adaptive.hasSplitPlayerPanel
            val compactTabletSplit = !shelves && current != null && !television && !wideSplit &&
                adaptive.isTabletLayout && adaptive.isLandscape && maxHeight >= 450.dp
            val tvSplit = !shelves && current != null && television && maxWidth >= 760.dp && maxHeight >= 370.dp
            val split = wideSplit || compactTabletSplit || tvSplit
            val selecting = !categoryMode && inline?.rows != null
            Column(Modifier.fillMaxSize()) {
                PlayerReturnFocus(playerOrigin, split, current != null, headerFocus, consumed = { playerOrigin = null }) {
                    BrowseDock(floatingDock && !split && !selecting, controls = {
                        if (!split && current != null) MiniPlayer(account, library, current, playing, foreground, touch = !television,
                            expand = { openPlayerFrom(PlayerOrigin.Mini) }, queue = { restoreShortcut = television; quickQueue = true },
                            restoreShortcut = restoreShortcut, restored = { restoreShortcut = false })
                        if (!categoryMode && inline?.rows != null) {
                            val removal = if (document != null && !localOnly && inline.rows === inlineSongs)
                                remember(document, inlineSongs, playlistEdits) {
                                    document.visibleEntries(page.page?.playlistOrder, tracks, shownSongs)?.let { entries ->
                                        PlaylistRemoval(document.pin.title, entries) { ids ->
                                            playlistEdits.submit(document, PlaylistChange.RemoveRows(ids))
                                        }
                                    }
                                } else null
                            SelectionBar(inline, account, layout, library, signOut, { tool = PlaylistTool.Add(it) }, removal,
                                manageDownloads = phoneOffline && inline.rows === inlineSongs)
                        }
                        else if (!television && !adaptive.isTabletLayout) PhoneNavigation(if (fromSearch || fileSearch != null) Destination.All else tab, account.offlineOnly || savedHome == true,
                            requests = { requests = true }, settings = { settings = true }, downloads = store != null) { selectRoot(it) }
                    }, allowDockedOverlay = !split && !selecting) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            Column(Modifier.weight(1.12f)) {
                                browseControls()
                                SelectionViewport(inline) { browseBody(shelves) }
                            }
                            if (wideSplit) {
                                current?.let { track ->
                                    TabletSplitPlayerPanel(
                                        account = account,
                                        library = library,
                                        home = home,
                                        track = track,
                                        queue = queue,
                                        index = now,
                                        foreground = foreground,
                                        quickQueue = quickQueue,
                                        onExpand = { openPlayerFrom(PlayerOrigin.Expand) },
                                        onLyrics = { openPlayerFrom(PlayerOrigin.Lyrics) },
                                        onActions = { shuffling = null; actions = it },
                                        onRate = { ratingTrack = it },
                                        onFollow = ::follow,
                                        onFeedbackChanged = ::feedbackChanged,
                                        onSavePlaylist = { tool = PlaylistTool.Add(it) },
                                        onSignOut = signOut,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            } else if (split) {
                                val panelModifier = if (compactTabletSplit && availableWidth < 740.dp) Modifier.width(356.dp)
                                    else Modifier.weight(1f)
                                Column(panelModifier, horizontalAlignment = Alignment.CenterHorizontally) {
                                    current?.let { track ->
                                        Deck(account, library, track, home, false, { openPlayerFrom(PlayerOrigin.Expand) }, { openPlayerFrom(PlayerOrigin.Lyrics) },
                                            { shuffling = null; actions = track }, rate = { ratingTrack = track }, follow = ::follow, feedbackChanged = ::feedbackChanged, touch = !television, visualActive = foreground && !quickQueue)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.BrowseViewport(pull: Boolean, refreshing: Boolean, refresh: () -> Unit, content: @Composable () -> Unit) {
    if (pull) androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing, onRefresh = refresh, modifier = Modifier.weight(1f)
    ) { content() }
    else Box(Modifier.weight(1f)) { content() }
}

@Composable
private fun TelevisionNavigation(tab: Destination, homeFocus: FocusRequester, go: (Destination) -> Unit) {
    val language = LocalLanguage.current.active
    Box(Modifier.focusRequester(homeFocus)) {
        Key(language[InterfaceLabel.Home], tab == Destination.Home) { go(Destination.Home) }
    }
    Key(language[InterfaceLabel.Discover], tab == Destination.Discover) { go(Destination.Discover) }
    Key(language[InterfaceLabel.Search], tab == Destination.All) { go(Destination.All) }
    Key(language[InterfaceLabel.Library], (tab in Destination.library && tab != Destination.All) ||
        tab == Destination.Downloads || tab == Destination.Library || tab == Destination.Added) { go(Destination.Library) }
    Key(language[InterfaceLabel.Queue], tab == Destination.Queue) { go(Destination.Queue) }
}

private fun GuestDJMode.icon(): Int = when (this) {
    GuestDJMode.Off -> R.drawable.oh_minus
    GuestDJMode.Twofer -> R.drawable.oh_repeat
    GuestDJMode.Stretch -> R.drawable.oh_audio_lines
    GuestDJMode.DeepCuts -> R.drawable.oh_compass
    GuestDJMode.ArtistMix -> R.drawable.oh_users_round
    GuestDJMode.OfflineLocal -> R.drawable.oh_download
}

@Composable
private fun GuestDJCard(library: LibraryPlayer, offlineOnly: Boolean) {
    val activeMode by library.guestDJ.collectAsState()
    val hasDownloads = library.downloads?.status?.collectAsState()?.value?.songs?.isNotEmpty() == true
    MenuSectionCard {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(20.dp), tint = lime)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Guest DJ",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = lettering
                )
                Text(
                    if (activeMode.active) activeMode.description else "Shape upcoming songs automatically as you listen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Surface(
                color = if (activeMode.active) actionFill else phoneRaised,
                contentColor = if (activeMode.active) actionInk else muted,
                shape = CircleShape
            ) {
                Text(
                    activeMode.label,
                    Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        MenuRowDivider()
        GuestDJMode.entries.forEachIndexed { index, mode ->
            val available = !offlineOnly || !mode.requiresNetwork
            val selected = mode == activeMode
            val subtitle = when {
                !available -> "Connect to DroppedNeedle to use"
                mode == GuestDJMode.OfflineLocal && !hasDownloads -> "Needs downloaded tracks on this device"
                else -> mode.description
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable(enabled = available, role = Role.RadioButton) {
                        library.setGuestDJ(mode)
                    }
                    .semantics { this.selected = selected }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    painterResource(mode.icon()),
                    null,
                    Modifier.size(19.dp),
                    tint = when {
                        selected -> lime
                        available -> lettering
                        else -> muted.copy(alpha = 0.45f)
                    }
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        mode.label,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = when {
                            selected -> lime
                            available -> lettering
                            else -> muted.copy(alpha = 0.55f)
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (available) muted else muted.copy(alpha = 0.45f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (selected) {
                    Icon(
                        painterResource(R.drawable.oh_check),
                        contentDescription = "Active",
                        modifier = Modifier.size(18.dp),
                        tint = lime
                    )
                }
            }
            if (index < GuestDJMode.entries.lastIndex) MenuRowDivider()
        }
    }
}
