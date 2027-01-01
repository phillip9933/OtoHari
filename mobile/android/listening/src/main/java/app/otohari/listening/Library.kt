package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.home.LayoutIcons
import app.otohari.home.LocalLayoutIcons
import app.otohari.home.rememberHome
import app.otohari.home.rememberLibraryPages
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun ColumnScope.Library(
    account: DroppedNeedle.Session, library: LibraryPlayer, television: Boolean, foreground: Boolean,
    onSurface: (ArtworkSurface) -> Unit, playlists: PlaylistLaunch, openPlayer: Boolean,
    playerOpened: () -> Unit, onSignOut: () -> Unit, fromMedia: Boolean = false,
) {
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
    CompositionLocalProvider(
        LocalPortraits provides portraits, LocalLanguage provides rememberLanguage(),
        LocalHandoff provides handoff,
        LocalCatalogHome provides home,
        LocalOpenSetting provides { topic -> settingsTopic.value = topic; settingsOpen.value = true },
        LocalLayoutIcons provides remember {
            LayoutIcons(
                R.drawable.oh_symbol, R.drawable.oh_arrow_left,
                R.drawable.oh_sliders_horizontal, R.drawable.oh_plus, R.drawable.oh_chevron_down, R.drawable.oh_x,
                R.drawable.oh_grip_vertical, R.drawable.oh_ellipsis_vertical
            )
        }
    ) {
        PhoneInterface(account, library, television) {
            key(offline) {
                // The output sheet must also open over a detail or editor that defers player navigation.
                var showOutput by remember(library) { mutableStateOf(false) }
                val openOutput = openPlayer && !television && PlayerLaunch.showOutput(
                    fromMedia,
                    library.speakers?.connected == true, library.preview.status.value != null
                )
                LaunchedEffect(openOutput) {
                    if (openOutput) {
                        showOutput = true
                        playerOpened()
                    }
                }
                LibraryContent(
                    account, library, television, foreground, onSurface, playlists, openPlayer && !openOutput,
                    playerOpened, onSignOut, home, settingsOpen, settingsTopic, settingsTab
                )
                if (showOutput) SpeakerDialog(library) { showOutput = false }
            }
        }
    }
}

@Composable
private fun ColumnScope.LibraryContent(
    account: DroppedNeedle.Session, library: LibraryPlayer, television: Boolean, foreground: Boolean,
    onSurface: (ArtworkSurface) -> Unit, playlists: PlaylistLaunch, openPlayer: Boolean,
    playerOpened: () -> Unit, onSignOut: () -> Unit, home: HomeModel,
    settingsOpen: MutableState<Boolean>, settingsTopic: MutableState<SettingsTopic?>,
    settingsTab: MutableState<SettingsTab>,
) {
    val context = LocalContext.current
    val dockTabs = LocalInterface.current.tabs
    val visits = remember(account, dockTabs) { mutableMapOf<Destination, LibraryVisit>() }
    val store = library.downloads
    val turnScope = rememberCoroutineScope()
    val albumTurn = remember(account) { AlbumTurn(turnScope, account) }
    val pages = rememberLibraryPages(home)
    val state = remember(account) {
        val signOut = {
            if (!television) home.storageKey?.let { PlaylistLaunch.remove(context, it) }
            home.forgetSession(account)
            onSignOut()
        }
        LibraryState(
            account, library, television, home, store, settingsOpen, settingsTopic, settingsTab,
            signOut, context, albumTurn, pages, visits
        )
    }
    state.pages = pages
    state.visits = visits
    LaunchedEffect(account, foreground, account.offlineOnly) {
        if (!foreground || account.offlineOnly) return@LaunchedEffect
        suspend fun reconcile(libraryEvent: Boolean = false) {
            try {
                val latest = account.refreshAccess()
                ensureActive()
                if (!libraryEvent && state.access == latest) return
                state.access = latest
                state.libraryChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                state.signOut()
            } catch (_: Exception) {
                /* Retain the last online account while reconnecting. */
            }
        }
        // A prior local revision says nothing about changes while away. Keep the visible rows and scroll position.
        reconcile()
        while (state.access != null && !account.offlineOnly) {
            account.libraryEvents().collect { reconcile(libraryEvent = true) }
            delay(60_000)
            reconcile()
        }
    }

    val queueStore by library.savedQueues.collectAsState()
    val layout = home.layout
    val offline = store?.status?.collectAsState()?.value
    val ledger = store?.feedback?.collectAsState()?.value
    val applied = store?.feedbackStatus?.collectAsState()?.value?.applied ?: 0
    var lastApplied by remember(store) { mutableIntStateOf(applied) }
    LaunchedEffect(store, foreground, offline?.ready) {
        if (store != null && foreground && offline?.ready == true) {
            while (true) {
                store.syncFeedback()
                delay(15000)
            }
        }
    }
    LaunchedEffect(store, foreground, home.storageKey, layout.smart, home.filters, offline?.ready, state.downloadDraft == null) {
        if (store != null && foreground && offline?.ready == true && home.storageKey != null && state.downloadDraft == null) {
            while (true) {
                store.syncIfDue(layout.smart, home.filters)
                delay(60000)
            }
        }
    }

    val guideVisit = remember(account, state.guide, state.exploring) {
        if (state.guide != null || state.exploring) ExploreVisit(state.chartStart, state.chartPeriod) else null
    }
    val showRequests = serverRequestsAllowed
    val gridTarget = state.gridTarget
    val fullPreviewState = remember(gridTarget) { mutableStateOf(PhoneHeaderMode.Separate) }
    // Subscribe here. Reading this only inside SideEffect left the editor insets
    // in place until the next unrelated playback update.
    val fullPreview = fullPreviewState.value
    val overrideTarget by library.preferences.layoutOverride.collectAsState()
    val activeLayout = overrideTarget ?: windowTarget(television)
    val adaptive = rememberAdaptiveLayoutMetrics(television)

    LaunchedEffect(offline?.expired) { if (offline?.expired == true) state.signOut() }
    if (state.confirmLogout) AlertDialog(
        onDismissRequest = { state.confirmLogout = false },
        title = { Text("Sign out?") },
        text = { Text("Downloads, pending listens and unsynced song changes for this sign-in will be removed from this device.") },
        confirmButton = { Key("Sign out") { state.confirmLogout = false; state.signOut() } },
        dismissButton = { Key("Cancel") { state.confirmLogout = false } }
    )

    val downloadedHome = state.source.isHome && store != null && state.savedHome == true
    LaunchedEffect(account, home.storageKey, foreground, state.source.isHome, state.historyOpen, downloadedHome) {
        if (foreground && state.source.isHome && !state.historyOpen && !downloadedHome) {
            try {
                home.checkYear(account)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                state.signOut()
            } catch (_: Exception) {
                /* Optional. Home remains usable offline. */
            }
        }
    }
    val tab = state.source.destination
    val detail = state.source.detail
    val showingSongsState = remember(state.source.detail?.id, state.source.artistSection) { mutableStateOf(false) }
    val onBoard = tab == Destination.Library && detail == null
    val localOnly = tab == Destination.Downloads && detail == null
    val smartPreviewState = remember(account, state.retry) { mutableStateOf(0 to emptyList<Track>()) }
    var smartPreview by smartPreviewState
    DisposableEffect(albumTurn, state.retry) {
        val revision = state.retry
        onDispose { albumTurn.discard(revision) }
    }
    val playerOriginState = remember(account, state.source) { mutableStateOf<PlayerOrigin?>(null) }
    state.onResetPlayerOrigin = { playerOriginState.value = null }
    val playerQueueState = remember(account, state.expanded) { mutableStateOf(false) }
    val playerQueue = playerQueueState.value
    fun playerPane(pane: PlayerPane) {
        state.expanded = pane != PlayerPane.Mini
        playerQueueState.value = pane == PlayerPane.Queue
    }
    if (RequestAlerts.preview && !television && serverRequestsAllowed) {
        LaunchedEffect(playlists.requestLane, foreground) {
            if (!foreground || playlists.requestLane == null) return@LaunchedEffect
            if (!account.mayCheckRequests) {
                playlists.dismiss()
                return@LaunchedEffect
            }
            state.words = false
            state.closeSettings()
            state.quickQueue = false
            playerPane(PlayerPane.Mini)
            state.recap = null
            state.byEar = null
            state.exploring = false
            state.guide = null
            state.releasePages = emptyList()
            state.requests = true
        }
    }
    val collapsePlayer = playerReturn(state.expanded && !playerQueue && !television) { playerPane(PlayerPane.Mini) }
    val launchPlayer by rememberUpdatedState(openPlayer)
    var queueConnected by remember(library) { mutableStateOf(library.current != null) }
    val timerOpenState = remember(library, state.expanded) { mutableStateOf(false) }
    val timerOpen = timerOpenState.value
    val artworkState = remember(library, state.expanded) { mutableStateOf(false) }
    val artwork = artworkState.value
    val musicHistory = remember(library, artwork) { mutableStateOf(QuickHistory()) }
    val availabilityState = remember(account, detail?.key, offline?.ready) { mutableStateOf(PlaylistAvailability.All) }
    val startSelectingState = remember(state.source) { mutableStateOf(false) }

    val fromSearch = !television && !account.offlineOnly && (tab == Destination.All || tab == state.searchCategory)
    val phoneSearch = fromSearch && state.source.searchable && state.source.section == null
    val inlineCatalogEnabled = phoneSearch && !state.libraryOnly && detail == null &&
        state.source.query.isNotBlank() && !SongLink.present(state.source.query) && tab.supportsInlineCatalog()
    val inlineCatalog = rememberInlineCatalog(account, inlineCatalogEnabled, state.source.query, tab, state.signOut)
    val focus = LocalFocusManager.current
    val smartLimitState = remember(state.retry) { mutableStateOf(false) }
    var smartLimit by smartLimitState
    var now by remember { mutableIntStateOf(library.player.currentMediaItemIndex) }
    val allowSuggestions = library.allowsSuggestions()
    PhoneRouteMotion(tab, detail?.key, state.settings, state.requests, playerQueue, state.quickQueue, state.expanded)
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

    val sequence = if (detail != null) state.history.lastOrNull()?.run else null
    val continuation = sequence?.takeIf { it.nearEnd }?.request
    val pageRetryState = remember(continuation) { mutableStateOf(false) }
    val pageFailedState = remember(continuation) { mutableStateOf(false) }
    var pageFailed by pageFailedState
    val pending = continuation?.takeIf { foreground && !state.expanded && !state.settings && !pageFailed && (it.automatic || pageRetryState.value) }
    LaunchedEffect(account, pending) {
        val request = pending ?: return@LaunchedEffect
        val parent = state.history.lastOrNull() ?: return@LaunchedEffect
        if (parent.run?.request !== request) return@LaunchedEffect
        try {
            val more = parent.source.load(account, home.layout, request.cursor, parent.page.owned)
            ensureActive()
            // A swipe within the loaded page can move the selection while this read is in flight.
            val latest = state.history.lastOrNull() ?: return@LaunchedEffect
            val update = latest.run?.extending(request, more) ?: return@LaunchedEffect
            state.history[state.history.lastIndex] = latest.copy(run = update.run, page = latest.page.append(update.additions))
            if (pageRetryState.value && update.run.next != null) state.refocus = 1
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            state.signOut()
        } catch (_: Exception) {
            pageFailed = true
        }
    }

    val boardRefreshState = remember(account, state.retry) { mutableIntStateOf(0) }
    val boardRefresh by boardRefreshState
    val follow by library.preferences.followsTheme.collectAsState()
    val offlineMode by library.preferences.offlineOnly.collectAsState()
    if (foreground && follow && !offlineMode && !account.offlineOnly) {
        val dark = androidx.compose.foundation.isSystemInDarkTheme()
        val offlineRoute = rememberConnection() == DeviceReport.Connection.Offline
        LaunchedEffect(account, offlineRoute, state.themeRefresh, dark) {
            if (offlineRoute) return@LaunchedEffect
            try {
                val theme = account.followedTheme(dark)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                library.preferences.applyAccountTheme(theme)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                kotlinx.coroutines.currentCoroutineContext().ensureActive(); state.signOut()
            } catch (_: Exception) {
                /* Keep the last usable theme through outages. */
            }
        }
    }
    val refreshingState = remember(account, state.retry) { mutableStateOf(false) }
    var refreshing by refreshingState
    val refreshNoticeState = remember(account, state.retry) { mutableStateOf<InterfaceLabel?>(null) }
    var refreshNotice by refreshNoticeState
    val recorded by library.historyRevision.collectAsState()
    val smartReadState = remember(account, state.retry) { mutableLongStateOf(recorded) }
    var smartRead by smartReadState
    val rebuildAcceptedState = remember(account, state.retry) { mutableStateOf(false) }
    var rebuildAccepted by rebuildAcceptedState
    LaunchedEffect(account, state.retry, boardRefresh) {
        if (state.restoredRevision == state.retry && boardRefresh == 0) return@LaunchedEffect
        val manual = boardRefresh > 0
        val keepRows = manual && state.ready && (!state.failed || state.page.next != null)
        if (!manual) {
            state.ready = false
            if (!albumTurn.committed(state.retry)) state.page = BrowsePage()
        }
        state.failed = false
        if (localOnly) { state.ready = true; return@LaunchedEffect }
        try {
            val profile = home.connect(account, rememberedPhone = store != null)
            home.storageKey?.let(library::connectQueue)
            queueConnected = true
            if (store != null && state.savedHome == null && (profile?.offline ?: !store.online)) state.savedHome = true
            if (!manual && state.retry == 0 && state.source.isHome) {
                val opening = library.preferences.startScreen.value
                if (opening == StartScreen.Player || launchPlayer) library.awaitQueueRestore()
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                if (state.retry == 0 && state.source.isHome && !state.editing && !state.expanded && !state.settings) {
                    val local = (account.offlineOnly || profile?.offline == true) && store != null
                    val target = if (launchPlayer && library.current != null) StartScreen.Player
                    else opening.resolve(local, library.current != null, television)
                    when (target) {
                        StartScreen.Library, StartScreen.Player -> {
                            state.go(Destination.Library)
                            if (local) state.board.saved = true
                            state.expanded = target == StartScreen.Player
                            return@LaunchedEffect
                        }
                        StartScreen.Discover -> {
                            state.go(if (account.offlineOnly) Destination.Library else Destination.Discover)
                            return@LaunchedEffect
                        }
                        else -> Unit
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            state.signOut(); return@LaunchedEffect
        } catch (_: Exception) {
            queueConnected = true /* Browsing remains available without pin storage. */
        }
        try {
            if (state.source.isHome && store != null && state.savedHome == true) {
                refreshing = false
                state.ready = true
                return@LaunchedEffect
            }
            val selected = state.source
            if (manual && selected.destination == Destination.Discover && selected.detail == null && !rebuildAccepted) {
                rebuildAccepted = account.requestDiscoverRefresh()
            }
            val mix = home.layout.mixes.firstOrNull { it.pin.key == selected.detail?.key }
            val smartList = home.layout.smart.firstOrNull { it.pin.key == selected.detail?.key }
            val atStart = library.historyRevision.value
            val loaded = (if (!manual) albumTurn.load(selected.detail, state.retry) else null)
                ?: selected.load(
                    account, home.layout,
                    includeDeck = DiscoverBlock.Deck in home.discover.sections,
                    includeLounge = DiscoverBlock.Lounge in home.discover.sections,
                    includeSmartPlaylists = true,
                    smartPreview = if (!manual && !television && selected.isSmartPlaylist) { count, sample ->
                        withContext(Dispatchers.Main.immediate) {
                            ensureActive()
                            if (state.source == selected) smartPreview = count to sample
                        }
                    } else null,
                    radioExclude = if (manual && selected.detail?.kind == Kind.Radio)
                        state.page.page?.tracks.orEmpty().map { it.id } else emptyList()
                )
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (selected.isSmartPlaylist) smartRead = atStart
            // A rebuild can acknowledge the request before any replacement rows exist.
            state.page = if (keepRows && loaded.progress?.refreshing == true) state.page.copy(progress = loaded.progress) else loaded
            if (rebuildAccepted) {
                if (loaded.progress?.refreshing != true) refreshNotice = InterfaceLabel.DiscoverRequested
                rebuildAccepted = false
            }
            val currentMix = loaded.page?.dailyMix
            if (currentMix != null) state.source = selected.copy(detail = currentMix)
            if (currentMix != null || selected.destination == Destination.Discover && selected.detail == null)
                home.refreshDailyMixes(loaded.picks, currentMix)
            home.rememberArt(loaded.picks, currentMix ?: selected.detail, loaded.page?.tracks.orEmpty(), loaded.page?.mix)
            if (smartList != null) store?.rememberMatches(smartList, loaded.page?.tracks.orEmpty())
            if (mix != null && store != null) home.rememberMix(mix, loaded.page?.tracks.orEmpty())
            if (store != null) (currentMix ?: selected.detail)?.let { home.rememberBatch(it, loaded.page?.tracks.orEmpty()) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            state.signOut()
        } catch (_: SmartLimit) {
            state.failed = true; smartLimit = true
        } catch (_: Exception) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (keepRows) {
                refreshNotice = InterfaceLabel.HomeRefreshPrevious
                if (state.source.account?.usesClock == true && state.page.next != null) state.failed = true
            } else state.failed = true
        }
        refreshing = false
        state.ready = true
    }

    // Append to the same list so existing rows and their D-pad focus survive paging.
    val loadingMoreState = remember(state.retry) { mutableStateOf(false) }
    var loadingMore by loadingMoreState
    LaunchedEffect(state.retry, loadingMore) {
        val old = state.page
        val after = old.next
        if (loadingMore && after != null) {
            try {
                val selected = state.source
                val addition = selected.load(account, home.layout, after, old.owned, visibleTracks = old.page?.tracks)
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                state.page = old.append(addition)
                state.failed = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                state.signOut()
            } catch (_: Exception) {
                state.failed = true
            }
            loadingMore = false
        }
    }

    val pinsActive = state.pinsVisible(foreground)
    val pinPlaybackState = remember(account, state.retry, pinsActive) { mutableStateOf<PinPlayback?>(null) }
    var pinPlayback by pinPlaybackState
    LaunchedEffect(pinPlayback?.play) {
        val request = pinPlayback ?: return@LaunchedEffect
        val plan = request.plan
        val songs = try {
            plan.load(account)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            ensureActive()
            if (pinPlayback === request) state.signOut()
            return@LaunchedEffect
        } catch (_: Exception) {
            null
        }
        ensureActive()
        if (pinPlayback !== request) return@LaunchedEffect
        if (!state.pinsVisible(foreground) || !library.acceptPlay(request.play) || home.layout.playbackPlan(plan.pin) != plan ||
            library.listeningAlong.value != null || store?.online == false
        ) {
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

    val shufflingState = remember(state.retry) { mutableStateOf<ShuffleRequest?>(null) }
    var shuffling by shufflingState
    var observed by remember(library) { mutableLongStateOf(recorded) }
    LaunchedEffect(recorded, shuffling == null) {
        if (observed == recorded || shuffling != null) return@LaunchedEffect
        observed = recorded
        for (i in state.history.indices) {
            val parent = state.history[i]
            if (parent.source.usesPlayHistory || parent.source.isSmartPlaylist) state.history[i] = parent.copy(reload = true)
        }
        // Reload results from the first cursor. Already queued tracks retain their own snapshot.
        if (state.source.usesPlayHistory && !account.offlineOnly) state.retry++
    }
    val shuffleErrorState = remember(state.retry) { mutableStateOf<ShuffleRequest?>(null) }
    var shuffleError by shuffleErrorState
    LaunchedEffect(state.retry, shuffling) {
        val request = shuffling ?: return@LaunchedEffect
        try {
            val (selection, next) = request.source.shuffled(account)
            ensureActive()
            if (shuffling === request && library.acceptPlay(request.play))
                library.playShuffled(selection, next, server = true)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            state.signOut()
        } catch (_: Exception) {
            if (shuffling === request) shuffleError = request
        }
        if (shuffling === request) shuffling = null
    }

    val current = queue.getOrNull(now)
    val grids by library.preferences.grids.collectAsState()
    val timeline by library.preferences.timeline.collectAsState()
    val custom = remember(activeLayout, grids, timeline, television) {
        if (television) activeLayout.resolve(grids) else PlayerGrid.defaultGrid(activeLayout, grids, timeline)
    }
    val visual by library.preferences.visualizer.collectAsState()
    val fullVisualState = remember(library, custom, current != null) { mutableStateOf<Visualizer?>(null) }
    val lyricPanel = remember(account, state.expanded, custom, visual, television) {
        LyricPanel(custom?.item(PlayerField.Lyrics)?.lyricsMode ?: LyricsMode.Artwork, television)
    }
    val playerHeader = custom?.phoneHeader(windowTarget(television), lyricPanel.open) ?: PhoneHeaderMode.Separate
    SideEffect {
        val visible = state.expanded && !playerQueue && !state.settings && gridTarget == null
        val finish = if (visible) custom?.item(PlayerField.Artwork)?.playerFinish else null
        val playerVisible = visible && current != null && !artwork && !state.words && !timerOpen &&
            !state.suggestions && state.radioTrack == null
        val header = if (playerVisible) playerHeader else fullPreview
        onSurface(
            ArtworkSurface(
                current?.artworkId.orEmpty(), visible,
                !state.settings && (playerQueue || !state.expanded && (state.source.isQueue || state.quickQueue)),
                finish ?: PlayerFinish.Theme,
                header != PhoneHeaderMode.Separate || playerVisible && custom?.immersive == true,
                landscapeSkin = header == PhoneHeaderMode.Corner,
                fullscreenFireplace = playerVisible && custom?.immersive == true && !television
            )
        )
    }

    val localFilterState = remember(localOnly) { mutableStateOf<FeedbackField?>(null) }
    val phoneOffline = localOnly && !television
    val shelfState = remember(localOnly) { mutableStateOf(OfflineShelf.Saved) }
    val offlineFilterState = remember(localOnly, state.source.query) { mutableStateOf(state.source.query) }
    val downloadToolsState = remember(localOnly) { mutableStateOf(false) }
    val localSongs = if (localOnly) remember(offline?.songs, shelfState.value, television) {
        offline?.songs.orEmpty().mapNotNull { if (television || shelfState.value.includes(it)) it.track else null }
    } else emptyList()
    val localQuery = when {
        phoneOffline -> offlineFilterState.value.trim()
        localOnly -> state.source.query.trim()
        else -> ""
    }
    var matches by remember(localSongs, localQuery) {
        mutableStateOf<List<Track>?>(localSongs.takeIf { localQuery.isEmpty() })
    }
    if (localQuery.isNotEmpty()) LaunchedEffect(localSongs, localQuery) {
        delay(100)
        matches = withContext(Dispatchers.Default) {
            DownloadSearch.savedSongs(localSongs, localQuery)
        }
    }
    val tracks = if (localOnly) remember(matches, localFilterState.value, ledger) {
        val field = localFilterState.value
        if (field == null) matches.orEmpty() else matches.orEmpty().filter { (ledger?.get(it.id, field)?.value ?: 0) > 0 }
    } else state.page.page?.tracks.orEmpty()
    val (album, showRatings) = rememberAlbumDetails(
        account, state.source, tracks, state.ready && !state.failed && state.page.next == null,
        television, state.membershipRevision, state.signOut
    )
    val more = state.source.continuation(state.page.next, state.page.page?.extent)
    val discover = tab == Destination.Discover && detail == null
    val pendingBuild = state.page.progress?.takeIf {
        it.refreshing && discover && state.ready && foreground && !state.failed && !refreshing && refreshNotice == null &&
            !state.expanded && !state.settings && !state.editing && !state.historyOpen && !account.offlineOnly
    }
    LaunchedEffect(account, state.retry, boardRefresh, pendingBuild) {
        val build = pendingBuild ?: return@LaunchedEffect
        val generation = state.retry
        val manual = boardRefresh
        fun current() = generation == state.retry && manual == boardRefresh && state.page.progress === build && !refreshing
        try {
            val result = build.settled(
                account, DiscoverBlock.Deck in home.discover.sections,
                includeLounge = DiscoverBlock.Lounge in home.discover.sections
            )
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (!current() || account.offlineOnly) return@LaunchedEffect
            if (result == null) {
                refreshNotice = InterfaceLabel.DiscoverStillUpdating
            } else {
                state.page = result
                home.refreshDailyMixes(result.picks)
                home.rememberArt(result.picks)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            ensureActive(); if (current()) state.signOut()
        } catch (_: Exception) {
            ensureActive()
            if (current() && !account.offlineOnly) refreshNotice = InterfaceLabel.DiscoverUpdateFailed
        }
    }

    val importStageState = remember(account, home.storageKey, discover) { mutableStateOf<ImportStage?>(null) }
    var importStage by importStageState
    val mayOffer = discover && foreground && !home.importDismissed && home.canEdit && !state.settings && !state.historyOpen &&
        !state.expanded && !state.editing && !offlineMode && !account.offlineOnly && store?.online != false
    LaunchedEffect(account, home.storageKey, mayOffer, state.retry, boardRefresh) {
        if (!mayOffer) return@LaunchedEffect
        try {
            while (true) {
                val following = importStage != null && importStage != ImportStage.None
                val stage = account.discoverImportStage(following)
                ensureActive()
                if (importStage?.active == true && stage == ImportStage.Current) home.invalidateHistory()
                importStage = stage
                if (stage?.active != true) break
                delay(30_000)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            ensureActive(); state.signOut()
        } catch (_: Exception) {
            ensureActive(); importStage = null
        }
    }

    val requested = when {
        downloadedHome -> emptyList()
        state.source.isHome -> layout.shelves
        discover && !state.ready && DiscoverBlock.Anniversaries in home.discover.sections -> emptyList()
        discover -> buildList {
            addAll(home.discover.sections.mapNotNull { it.preview })
            if (state.ready && home.discover.needsAnniversaries(state.page.picks)) add(HomeShelf.Anniversaries)
        }
        else -> emptyList()
    }
    val headings = if (discover) home.discover.sections.mapNotNull { block ->
        block.preview?.takeIf { home.discover.displays[block]?.preview == false }
    }.toSet() else requested.filter { it.canDeferPreview && home.displays[it.key]?.preview == false }.toSet()
    // Do not make a decorative refresh part of the board's loading state.
    val pinCovers = if (state.source.isHome && foreground && !account.offlineOnly && !downloadedHome && store?.online != false)
        PinnedCovers.needed(layout, headings) else null
    LaunchedEffect(account, home.storageKey, pinCovers, state.retry, boardRefresh) {
        val owner = home.storageKey ?: return@LaunchedEffect
        if (pinCovers == null) return@LaunchedEffect
        try {
            val baseline = home.layout
            val covers = pinCovers.load(account)
            ensureActive()
            if (home.storageKey == owner) {
                if (!state.editing) home.refreshPlaylistTitles(covers, baseline)
                home.rememberArt(covers.filter { it.pin in home.layout })
            }
        } catch (_: SessionExpired) {
            ensureActive()
            if (home.storageKey == owner) state.signOut()
        }
    }
    val periods = requested.filter { it.explore?.chart == true }.associateWith { shelf ->
        val style = if (discover) {
            home.discover.displays[DiscoverBlock.entries.firstOrNull { it.preview == shelf }]
        } else home.displays[shelf.key]
        style?.period ?: ChartPeriod.Month
    }
    val weeklyNoticeState = remember(account, state.extras.previews[HomeShelf.Week]?.weeklyRefresh) {
        mutableStateOf<InterfaceLabel?>(null)
    }
    val refreshShelvesState = remember(account, requested, state.retry) { mutableStateOf(emptyList<HomeShelf>()) }
    val shelfRevisionState = remember(account, requested, state.retry) { mutableIntStateOf(0) }
    val shelfRevision by shelfRevisionState
    val loadingShelvesState = remember(account, requested, state.retry, shelfRevision) { mutableStateOf(requested.isNotEmpty()) }
    var loadingShelves by loadingShelvesState
    val coverStore = LocalPortraits.current
    LaunchedEffect(account, requested, headings, periods, state.retry, shelfRevision) {
        if (requested.isEmpty() || shelfRevision == 0 && state.restoredRevision == state.retry &&
            requested == state.loadedShelves && headings == state.loadedHeadings &&
            periods == state.loadedPeriods && state.extras.unavailable.isEmpty()
        ) {
            loadingShelves = false
            return@LaunchedEffect
        }
        try {
            loadingShelves = true
            val subset = refreshShelvesState.value.takeIf {
                it.isNotEmpty() && requested == state.loadedShelves && headings == state.loadedHeadings && periods == state.loadedPeriods
            }
            val owner = home.storageKey
            val baseline = home.layout
            val result = account.homeBoard(subset ?: requested, baseline, headings, periods)
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            if (home.storageKey != owner) return@LaunchedEffect
            if (!state.editing) home.refreshPlaylistTitles(result.picks, baseline)
            state.extras = if (subset == null) result else state.extras.replacing(result, keepUnavailable = true)
            home.refreshDailyMixes(result.picks)
            home.rememberArt(result.picks)
            state.loadedPeriods = periods
            state.loadedHeadings = headings
            state.loadedShelves = requested
        } catch (_: SessionExpired) {
            state.signOut()
        } finally {
            loadingShelves = false
        }
    }
    val shelfUpdates = state.source.isHome && !downloadedHome && !account.offlineOnly && foreground &&
        !state.settings && !state.editing && !state.expanded && !state.historyOpen && !loadingShelves && !refreshing &&
        requested == state.loadedShelves && headings == state.loadedHeadings && periods == state.loadedPeriods
    if (shelfUpdates) {
        for (build in listOf(state.extras.homeBuild, state.extras.discoverBuild)) {
            LaunchedEffect(account, state.retry, shelfRevision, build) {
                if (build == null) return@LaunchedEffect
                val generation = shelfRevision
                try {
                    val result = build.settled(account)
                    ensureActive()
                    if (generation != shelfRevision || account.offlineOnly || loadingShelves) return@LaunchedEffect
                    state.extras = state.extras.replacing(result, keepUnavailable = true)
                    home.refreshDailyMixes(result.picks)
                    home.rememberArt(result.picks)
                } catch (_: SessionExpired) {
                    ensureActive(); if (generation == shelfRevision) state.signOut()
                }
            }
        }
    }

    val focusedPagerState = remember(account, requested) { mutableStateOf<HomeShelf?>(null) }
    val pagingState = remember(account, requested, state.retry, shelfRevision) { mutableStateOf<HomeShelf?>(null) }
    val pageErrorState = remember(account, requested, state.retry, shelfRevision) { mutableStateOf<HomeShelf?>(null) }
    LaunchedEffect(pagingState.value, state.retry, requested, shelfRevision) {
        val shelf = pagingState.value ?: return@LaunchedEffect
        val before = state.extras
        val generation = shelfRevision
        try {
            val cursor = before.continuation(shelf) ?: return@LaunchedEffect
            val visible = before.songs(shelf)
            val next = cursor.loadShelfPage(account, visible)
            ensureActive()
            if (generation == shelfRevision && state.extras.continuation(shelf) == cursor) {
                state.extras = state.extras.appending(shelf, cursor, next)
                // A slow page must not pull the remote back from a different control.
                if (television && focusedPagerState.value == shelf && shelf.key in state.opened) {
                    val songs = state.extras.songs(shelf)
                    val target = songs.getOrNull(visible.size)
                        ?: songs.lastOrNull()?.takeIf { state.extras.continuation(shelf) == null }
                    if (target != null) {
                        state.restored = ReturnPage(state.source, state.page, state.scroll, "rows:" + shelf.title, target.pin().key, null)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            state.signOut()
        } catch (_: Exception) {
            pageErrorState.value = shelf
        } finally {
            pagingState.value = null
        }
    }

    val categoryPanelState = remember(tab, phoneSearch, state.source.section?.key) { mutableStateOf<CategoryPanel?>(null) }
    val searchSongActionsState = remember(state.source, phoneSearch) { mutableStateOf(false) }
    val searchDisplay = if (phoneSearch) rememberSearchDisplay(home.storageKey, tab, pages[tab]) else null
    val displayPage = when {
        !television && state.source.artistCollections ->
            if (state.source.artistSection == ArtistSection.Related) Destination.Artists else Destination.Albums
        else -> tab.categoryDisplayPage
    }
    val resultDisplay = searchDisplay?.value ?: pages[displayPage]
    val categoryGrid = resultDisplay.grid
    // DN returns the complete genre index. Filter it before selection, playback and display.
    val genreMinimumState = remember(tab, phoneSearch) { mutableIntStateOf(0) }
    val picks = if (state.source.isHome) {
        if (requested != state.loadedShelves) emptyList() else state.extras.picks
    } else if (!television && !phoneSearch && tab == Destination.Genres && detail == null && genreMinimumState.intValue > 0) {
        remember(state.page.picks, genreMinimumState.intValue) {
            state.page.picks.filter { (it.genreTrackCount ?: 0) >= genreMinimumState.intValue }
        }
    } else state.page.picks
    val genreSuggestion = if ((phoneSearch || television) && state.ready && !state.failed && tab == Destination.Genres &&
        state.search.trim() == state.source.query
    ) {
        val offlineSearch = account.offlineOnly || store?.online == false
        remember(state.source, picks, state.libraryOnly, offlineSearch) {
            state.source.genreSearchGuide(picks, state.libraryOnly, offlineSearch)
        }
    } else null
    val boardLanguage = LocalLanguage.current.active
    val discoverNotice = if (discover) refreshNotice?.let { boardLanguage[it] } ?: state.page.progress?.notice(
        home.discover, empty = picks.isEmpty() && state.page.guides.isEmpty(), language = boardLanguage
    ) else null
    val selectable = remember(picks, state.source.isHome, discover) {
        if (state.source.isHome || discover) null else CollectionSelection.from(picks)
    }
    val visible = if (state.source.isHome && requested.isNotEmpty())
        state.extras.sections(requested).filter { showRequests || it != HomeShelf.Requests } else emptyList()

    val showDiscoveryPage = television || (!state.expanded && !state.quickQueue && !state.settings && !state.requests)
    val playlistEdits = remember(account, detail?.key, state.retry) { PhonePlaylistEditing() }
    val smartDeletionState = remember(account, detail?.key) { mutableStateOf<SmartDeletion?>(null) }
    val document = state.page.page?.playlistDocument?.takeIf {
        !television && !account.offlineOnly && store?.online != false && state.ready && !state.failed && detail?.key == it.pin.key
    }

    val pendingListenState = remember(account, state.source) { mutableStateOf<RecentListen?>(null) }
    val listenRequestState = remember(account, state.source) { mutableStateOf<LibraryPlayer.PlayRequest?>(null) }
    val listenActionState = remember(account, state.source) { mutableStateOf(ListenAction.Open) }

    val categoryHeader = !television && !state.requests && !phoneSearch && detail == null &&
        state.fileSearch == null && tab.categoryDisplayPage in pages.settings
    val categoryMode = categoryHeader && tab != Destination.Playlists
    val searchPage = phoneSearch && tab in listOf(Destination.Artists, Destination.Albums, Destination.Tracks, Destination.Genres)
    val playlistBrowser = categoryHeader && tab == Destination.Playlists
    val playlistShelves = when {
        playlistBrowser -> rememberPlaylistShelves(picks, state.folders.descending, state.playlistFilter, state.folders)
        phoneSearch && tab == Destination.Playlists -> rememberPlaylistShelves(picks, false)
        else -> null
    }
    val playlistSelection = playlistShelves?.ordered.orEmpty()
    val playPlaylist = if ((playlistBrowser || phoneSearch && tab == Destination.Playlists) && !account.offlineOnly && store?.online != false)
        playlistPlayer(account, layout, library, state.signOut) else null
    val phoneArtist = !television && !state.requests && detail?.kind == Kind.Artist
    val artistOverview = phoneArtist && state.source.artistSection == ArtistSection.Songs
    val phoneAlbum = !television && !state.requests && state.fileSearch == null && detail?.kind == Kind.Album
    val compareAlbum = detail?.kind == Kind.Album && album.profileLoaded && state.ready && !state.failed &&
        !refreshing && state.page.next == null && !account.offlineOnly && store?.online != false && tracks.isNotEmpty()
    val missingAlbum by key(album, tracks, compareAlbum) {
        produceState(emptyList<MissingAlbumSong>()) {
            if (compareAlbum) value = optional(state.signOut) {
                account.missingAlbumSongs(detail, album.profile, tracks)
            }.orEmpty()
        }
    }
    val songRequests = rememberSongRequests(
        account, detail?.takeIf { it.kind == Kind.Album || it.kind == Kind.Mix }, television, state.signOut
    )
    val albumRows = if (phoneAlbum) rememberPlaylistRows(tracks, offline, availabilityState.value) else null
    val displayedAlbum = remember(albumRows, album.order, album.listens) {
        album.order.ordered(albumRows?.songs.orEmpty(), album.listens)
    }
    val albumNext = more.takeIf { album.order == AlbumTrackOrder.Number && availabilityState.value == PlaylistAvailability.All }
    val phonePlaylist = !television && detail?.hasCoverEditor == true
    val playlist = if (phonePlaylist) rememberPlaylistRows(tracks, offline, availabilityState.value) else null
    val playlistRows = playlist?.songs.orEmpty()
    val savedBatch = if (store != null && detail != null && offline?.ready == true &&
        (!state.ready || state.failed) && state.page.next == null && tracks.isEmpty()
    ) {
        remember(store, detail, layout, offline.index, offline.songs) {
            store.downloaded(layout.savedBatch(detail, offline.index))
        }
    } else emptyList()
    val playlistOrder = state.page.page?.playlistOrder?.takeIf {
        detail?.kind == Kind.Playlist && !localOnly && (television || availabilityState.value == PlaylistAvailability.All)
    }
    val reviewMissing = remember(playlistOrder) { playlistOrder?.any { it is PlaylistSlot.Missing && it.mayReview } == true }
    val playlistNext = more.takeIf { availabilityState.value == PlaylistAvailability.All }
    val daily = state.page.page?.mix?.takeIf { detail?.kind == Kind.Mix }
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
    val selectedBoard = state.fileSearch ?: if (downloadedHome) state.downloadedBoard else if (onBoard) state.board else null
    val selectionScroll = selectedBoard?.let { boardState ->
        boardState.block?.let { boardState.listPosition(it, boardState.selected ?: boardState.filtered) } ?: boardState.scroll
    } ?: state.scroll
    val inline = if (television) null else remember(
        state.source, selectionScroll, inlineSongs, collectionRows,
        selectedBoard?.selected, selectedBoard?.block, selectedBoard?.deviceQuery, state.requests
    ) { InlineSelection(selectionScroll) }
    if (startSelectingState.value && inline != null) LaunchedEffect(inline, inlineSongs) {
        if (inlineSongs.size > 0) {
            if (artistOverview) showingSongsState.value = true
            inline.activate(inlineSongs)
        }
        startSelectingState.value = false
    }
    val displayedSongs = if (phonePlaylist && state.failed && savedBatch.isNotEmpty()) savedBatch else shownSongs
    val playingRow = remember(displayedSongs, queue, now) { displayedSongs.playingRow(queue, now) }
    val categoryOptions = (!categoryMode && !phoneSearch) || categoryPanelState.value == CategoryPanel.Options
    val saveAccountPlaylist = state.source.accountPlaylist?.takeIf { state.access != null || !it.extended }
    val savePlaylistOptions = when {
        phoneSearch -> categoryPanelState.value == CategoryPanel.Filters
        categoryMode && state.source.account != null -> categoryPanelState.value == CategoryPanel.Filters || categoryOptions
        else -> categoryOptions
    }
    val quickFilters = categoryMode && categoryPanelState.value == CategoryPanel.Filters && state.source.filterable && state.source.account == null
    val categoryColumns = if (categoryGrid) adaptive.effectiveGridColumns(resultDisplay.width) else resultDisplay.width
    // Saved sections support local rules, search and artist scope, but cannot encode DN rule groups.
    val canSaveFilter = home.filtersAvailable && home.filters.size < 64 && state.source.canSaveSection &&
        (state.source.rules.count > 0 || state.source.query.isNotBlank() ||
            tab == Destination.Artists && state.source.artistScope != ArtistScope.Albums)
    val shelfSongMenu: @Composable (Track) -> Unit = { song ->
        ShelfSongMenu(library, song) { shuffling = null; state.actions = it }
    }
    val headerFocus = remember { FocusRequester() }
    val floatingDock = !television && LocalInterface.current.floating

    val frame = LibraryFrame(
        state = state,
        foreground = foreground,
        adaptive = adaptive,
        offline = offline,
        ledger = ledger,
        queueStore = queueStore,
        focus = focus,
        coverStore = coverStore,
        boardLanguage = boardLanguage,
        current = current,
        queue = queue,
        now = now,
        playing = playing,
        custom = custom,
        activeLayout = activeLayout,
        lyricPanel = lyricPanel,
        showRequests = showRequests,
        allowSuggestions = allowSuggestions,
        fromSearch = fromSearch,
        phoneSearch = phoneSearch,
        inlineCatalogEnabled = inlineCatalogEnabled,
        inlineCatalog = inlineCatalog,
        downloadedHome = downloadedHome,
        onBoard = onBoard,
        localOnly = localOnly,
        phoneOffline = phoneOffline,
        discover = discover,
        tab = tab,
        detail = detail,
        sequence = sequence,
        continuation = continuation,
        pending = pending,
        tracks = tracks,
        album = album,
        showRatings = showRatings,
        more = more,
        requested = requested,
        headings = headings,
        periods = periods,
        pinCovers = pinCovers,
        shelfUpdates = shelfUpdates,
        picks = picks,
        visible = visible,
        selectable = selectable,
        genreSuggestion = genreSuggestion,
        discoverNotice = discoverNotice,
        resultDisplay = resultDisplay,
        searchDisplay = searchDisplay,
        categoryGrid = categoryGrid,
        categoryHeader = categoryHeader,
        categoryMode = categoryMode,
        searchPage = searchPage,
        playlistBrowser = playlistBrowser,
        playlistShelves = playlistShelves,
        playlistSelection = playlistSelection,
        playPlaylist = playPlaylist,
        phoneArtist = phoneArtist,
        artistOverview = artistOverview,
        phoneAlbum = phoneAlbum,
        compareAlbum = compareAlbum,
        missingAlbum = missingAlbum,
        songRequests = songRequests,
        albumRows = albumRows,
        displayedAlbum = displayedAlbum,
        albumNext = albumNext,
        phonePlaylist = phonePlaylist,
        playlist = playlist,
        playlistRows = playlistRows,
        savedBatch = savedBatch,
        playlistOrder = playlistOrder,
        reviewMissing = reviewMissing,
        playlistNext = playlistNext,
        daily = daily,
        phoneDaily = phoneDaily,
        phoneRadio = phoneRadio,
        shownSongs = shownSongs,
        inlineSongs = inlineSongs,
        collectionRows = collectionRows,
        inline = inline,
        playingRow = playingRow,
        categoryOptions = categoryOptions,
        saveAccountPlaylist = saveAccountPlaylist,
        savePlaylistOptions = savePlaylistOptions,
        quickFilters = quickFilters,
        categoryColumns = categoryColumns,
        canSaveFilter = canSaveFilter,
        document = document,
        playlistEdits = playlistEdits,
        guideVisit = guideVisit,
        showDiscoveryPage = showDiscoveryPage,
        floatingDock = floatingDock,
        musicHistory = musicHistory,
        localSongs = localSongs,
        localQuery = localQuery,
        matches = matches,
        mayOffer = mayOffer,
        importStage = importStage,
        headerFocus = headerFocus,
        recorded = recorded,
        smartRead = smartRead,
        collapsePlayer = collapsePlayer,
        playerOriginState = playerOriginState,
        playerQueueState = playerQueueState,
        timerOpenState = timerOpenState,
        artworkState = artworkState,
        availabilityState = availabilityState,
        startSelectingState = startSelectingState,
        shufflingState = shufflingState,
        shuffleErrorState = shuffleErrorState,
        loadingMoreState = loadingMoreState,
        smartPreviewState = smartPreviewState,
        smartLimitState = smartLimitState,
        boardRefreshState = boardRefreshState,
        refreshingState = refreshingState,
        refreshNoticeState = refreshNoticeState,
        fullVisualState = fullVisualState,
        refreshShelvesState = refreshShelvesState,
        shelfRevisionState = shelfRevisionState,
        loadingShelvesState = loadingShelvesState,
        focusedPagerState = focusedPagerState,
        pagingState = pagingState,
        pageErrorState = pageErrorState,
        categoryPanelState = categoryPanelState,
        searchSongActionsState = searchSongActionsState,
        genreMinimumState = genreMinimumState,
        smartDeletionState = smartDeletionState,
        showingSongsState = showingSongsState,
        localFilterState = localFilterState,
        shelfState = shelfState,
        offlineFilterState = offlineFilterState,
        downloadToolsState = downloadToolsState,
        pinPlaybackState = pinPlaybackState,
        pageRetryState = pageRetryState,
        pageFailedState = pageFailedState,
        weeklyNoticeState = weeklyNoticeState,
        pendingListenState = pendingListenState,
        listenRequestState = listenRequestState,
        listenActionState = listenActionState,
        shelfSongMenu = shelfSongMenu
    )

    val motion = LocalPhoneMotion.current
    if (!television && motion != null) {
        // Use the saved layout throughout the drag, without starting another visualizer.
        SideEffect {
            motion.playerPreview = if (current == null) null else {
                { LibraryExpandedPlayerOverlay(frame, current, preview = true) }
            }
        }
        DisposableEffect(motion) { onDispose { motion.playerPreview = null } }
    }
    if (LibraryEditorsOverlay(frame)) return
    if (LibraryCategoryDetailsOverlay(frame)) return
    if (LibraryCatalogOverlay(frame)) return
    if (state.requests && television) {
        RequestList(account, library, television, foreground, state.signOut) { state.requests = false }
        return
    }
    state.collections?.let { draft ->
        CollectionPicker(draft, account, layout, library, television, state.signOut, { chosen ->
            state.smart = false
            state.smartInitial = null
            state.collections = null
            state.tool = PlaylistTool.Add(chosen)
        }) { state.collections = null }
        return
    }
    if (LibraryPlaylistManagerOverlay(frame)) return
    if (LibraryDiscoveryPagesOverlay(frame)) return
    state.libraryQueueFilter?.let { downloadsOnly ->
        val names = queueStore
        if (names != null) {
            SavedQueueList(library, names, account, state.signOut, { songs, _ -> state.tool = PlaylistTool.Add(songs) }, television, downloadsOnly) {
                state.libraryQueueFilter = null
            }
            // The phone sheet dims the source screen. Only TV replaces that screen.
            if (television) return
        }
    }
    LibraryPlaylistDialogs(frame)
    if (LibraryPlaylistTools(frame)) return
    gridTarget?.let { target ->
        GridEditor(library.preferences, target, television, onFullPreview = { fullPreviewState.value = it },
            fromPlayer = !state.settings) { state.gridTarget = null }
        return
    }
    if (state.historyOpen) {
        PhoneEdgeBack(SettingsTopic.Discover)
        HistoryScreen(account, television, foreground, state.signOut, started = { importStage = it }) { changed ->
            state.historyOpen = false
            if (changed) {
                home.invalidateHistory()
                state.extras = HomePicks()
                state.loadedShelves = emptyList()
                if (state.source.isHome || discover) state.retry++
            }
        }
        return
    }
    if (state.settings) {
        BackHandler { state.closeSettings() }
        PlaybackSettings(
            account, library, television, settingsTopic, settingsTab, state::closeSettings, state.signOut,
            { state.gridTarget = it },
            history = { state.historyOpen = true },
            navigate = { destination ->
                state.closeSettings()
                if (destination == null) {
                    state.quickQueue = false
                    playerPane(PlayerPane.Mini)
                    state.byEar = null
                    state.exploring = false
                    state.guide = null
                    state.releasePages = emptyList()
                    state.requests = true
                } else state.selectRoot(destination)
            },
            layoutEditor = if (home.canEdit) ({ destination -> state.go(destination); state.editing = true }) else null,
            downloadOptions = offline?.index?.policy?.let { policy -> { state.downloadDraft = policy } }
        ) {
            if (store != null) state.confirmLogout = true
            else state.signOut()
        }
        return
    }
    val inSection = state.source.section != null || state.source.returnHome
    BackHandler(state.quickQueue || state.expanded || state.words || tab != Destination.Home || detail != null || inSection) {
        when {
            state.words -> state.words = false
            playerQueue -> playerPane(if (current == null) PlayerPane.Mini else PlayerPane.Playing)
            state.expanded -> collapsePlayer()
            state.quickQueue -> state.quickQueue = false
            detail != null -> state.backToList()
            state.source.searchable && state.source.section == null && state.search.trim() != state.source.query -> {
                state.search = state.source.query
                state.restoreSearch = television
            }
            playlistBrowser && state.folders.scoped -> state.folders.back()
            state.source.section != null || state.source.returnHome -> state.leaveSection()
            state.source.query.isNotEmpty() -> { state.search = ""; frame.submitSearch() }
            tab in Destination.library || tab == Destination.Added || tab == Destination.Downloads -> state.go(Destination.Library)
            else -> state.go(Destination.Home)
        }
    }
    LibraryPendingDialogs(frame)
    LaunchedEffect(applied) {
        if (applied != lastApplied) {
            lastApplied = applied
            frame.feedbackChanged()
        }
    }
    if (state.suggestions) {
        SuggestionList(account, library, queue, television, state.signOut) { state.suggestions = false }
        return
    }
    LibraryRatingAndListenDialogs(frame)
    state.radioTrack?.let { track ->
        LibraryRadioTrackScreen(frame, track)
        return
    }
    if (!television && timerOpen) SleepPanel(library, false) { timerOpenState.value = false }
    state.actions?.let { track -> LibraryTrackActionsMenu(frame, track) }
    LaunchedEffect(playlists.sharedSong, foreground) {
        if (!television && foreground) playlists.sharedSong?.let {
            state.pendingSong = it
            playlists.dismissSong()
        }
    }
    LaunchedEffect(playlists.downloads, foreground) {
        if (!foreground || television || !playlists.downloads) return@LaunchedEffect
        playlists.dismiss()
        if (store != null) {
            state.words = false
            state.closeSettings()
            state.search = ""
            state.source = state.source.copy(query = "")
            state.history.clear()
            state.go(Destination.Downloads)
        }
    }
    LaunchedEffect(playlists.pending, home.storageKey, foreground) {
        if (!foreground || television || playlists.pending == null) return@LaunchedEffect
        val owner = home.storageKey ?: return@LaunchedEffect
        val pin = playlists.take(context, owner) ?: return@LaunchedEffect
        val target = if (pin.kind == Kind.LocalSmart) layout.smart.firstOrNull { it.id == pin.id }?.pin else pin
        if (target != null) {
            state.words = false
            state.search = ""
            state.source = state.source.copy(query = "")
            state.history.clear()
            state.go(Destination.Playlists, target, replaceCopy = true)
        }
    }
    // Wait for the listener's queue and any in-progress editor. Opening never starts or restarts audio.
    LaunchedEffect(openPlayer, queueConnected, library) {
        if (!openPlayer || !queueConnected) return@LaunchedEffect
        library.awaitQueueRestore()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        playerOpened()
        if (library.current != null) {
            state.words = false
            artworkState.value = false
            playerQueueState.value = false
            state.expanded = true
        }
    }
    if (state.expanded && !playerQueue && current != null && foreground && state.actions == null && state.ratingTrack == null && (!television || rendering)) {
        KeepPlayerAwake(library.preferences)
    }
    val signal = fullVisualState.value
    if (signal != null && current != null && state.expanded) {
        FullVisual(
            account, library, current, signal, playing, foreground, television,
            change = { fullVisualState.value = it; library.preferences.rememberSignal(it) },
            close = { fullVisualState.value = null }
        )
        return
    }
    if (state.words && current != null) {
        Lyrics(account, current, library, television) { state.words = false }
        return
    }
    if (state.expanded && playerQueue) {
        val label = if (current == null) "Back to music" else if (artwork) "Back to artwork" else "Now Playing"
        val back = { playerPane(if (current == null) PlayerPane.Mini else PlayerPane.Playing) }
        if (television) Row(Modifier.fillMaxWidth()) { Key(label, click = back) }
        Queue(
            library, queue, now, television, account, state.signOut, { state.tool = PlaylistTool.Add(it) },
            jamLayout = home.layout, back = back, backLabel = label,
            swipeToPlayer = !television && current != null
        ) {
            shuffling = null
            state.actions = it
        }
        return
    }
    if (state.expanded && current != null) {
        LibraryExpandedPlayerOverlay(frame, current)
        return
    }
    // Keep the existing source, page, query and scroll position behind a temporary queue.
    if (state.quickQueue) {
        if (television) Key("Back to music") { state.quickQueue = false }
        Queue(
            library, queue, now, television, account, state.signOut, { state.tool = PlaylistTool.Add(it) },
            jamLayout = home.layout, back = { state.quickQueue = false }, backLabel = "Back to music"
        ) { shuffling = null; state.actions = it }
        return
    }
    frame.pendingListen?.let { event ->
        ListenLookup(account, event, state.signOut, dismiss = { frame.pendingListen = null }, openAlbum = { pin ->
            if (frame.pendingListen == event) {
                frame.pendingListen = null
                state.go(
                    tab, pin, shelf = "rows:" + HomeShelf.Played.title, returnKey = event.albumKey,
                    neighbors = state.page.recentPlays?.albumNeighbors().orEmpty()
                )
            }
        }) { track ->
            if (frame.pendingListen == event) {
                frame.pendingListen = null
                if (frame.listenAction == ListenAction.Options) {
                    shuffling = null
                    state.actions = track
                } else if (frame.listenRequest?.let(library::acceptPlay) == true) library.play(listOf(track), 0)
            }
        }
    }

    // The recap belongs to the phone's browse stack, below playback and settings.
    if (!television) state.recap?.let { year ->
        LibraryRecapPage(frame, year)
        return
    }
    if (!television) {
        val childPage = detail != null || inSection || selectedBoard?.block != null || state.fileSearch != null ||
            (!phoneSearch && (tab in Destination.library || tab == Destination.Added || tab == Destination.Downloads))
        if (childPage && !state.requests) {
            PhoneEdgeBack(Triple(state.source, selectedBoard?.block, selectedBoard?.selected)) {
                categoryPanelState.value == null && inline?.rows == null && !playlistEdits.editing
            }
        }
        val style = LocalInterface.current
        val dockOffline = account.offlineOnly || state.savedHome == true
        val allDockTabs = style.visiblePhoneTabs(downloads = store != null)
        val swipeTabs = if (dockOffline) allDockTabs.filterNot { it == PhoneTab.Discover || it == PhoneTab.Requests } else allDockTabs
        val onMainSection = detail == null && state.fileSearch == null && state.source.section == null && !state.source.returnHome &&
            selectedBoard?.block == null && selectedBoard?.selected == null && selectedBoard?.deviceQuery == null &&
            categoryPanelState.value == null && inline?.rows == null && !playlistEdits.editing && !state.editing && sequence == null
        val activeDockTab = when {
            state.requests -> PhoneTab.Requests
            onMainSection -> swipeTabs.firstOrNull { it.route == (if (fromSearch) Destination.All else tab) }
            else -> null
        }
        BrowseGesture(
            account, state.source, state.requests, picks, if (downloadedHome) null else home,
            currentTab = activeDockTab, tabs = swipeTabs, offline = dockOffline,
            blocked = activeDockTab == null
        ) { nextTab ->
            when (nextTab) {
                PhoneTab.Requests -> state.requests = true
                PhoneTab.Settings -> state.settings = true
                else -> state.selectRoot(checkNotNull(nextTab.route))
            }
        }
    }
    val dockDestination = when {
        state.requests -> null
        fromSearch || state.fileSearch != null -> Destination.All
        else -> tab
    }

    AdaptiveLibraryShell(
        adaptive = adaptive,
        tab = dockDestination,
        offline = account.offlineOnly || state.savedHome == true,
        downloads = store != null,
        inSettings = state.settings,
        requests = { state.requests = true },
        settings = { state.settings = true },
        go = { state.selectRoot(it) }
    ) {
        // On larger layouts measure the shared header before deciding whether
        // there is enough height for the split player. A phone header pages with its section.
        val phoneHeader = !television && !adaptive.isTabletLayout
        if (!phoneHeader && !state.requests) LibraryBrowseHeader(frame)
        BoxWithConstraints(Modifier.weight(1f)) {
            val availableWidth = maxWidth
            val shelves = television && (onBoard || state.source.artistCollections || detail == null &&
                (state.source.isHome || tab == Destination.All || tab == Destination.Discover || tab == Destination.Artists ||
                    tab == Destination.Albums || tab == Destination.Added || tab == Destination.Playlists))
            // The outer constraints now include the phone tab bar. The split deck
            // sits above it and still needs 370 dp of its own for all actions.
            val canSplit = !shelves && !state.requests && current != null && !television
            val wideSplit = canSplit && adaptive.hasSplitPlayerPanel
            val compactTabletSplit = canSplit && !wideSplit &&
                adaptive.isTabletLayout && adaptive.isLandscape && maxHeight >= 450.dp
            val tvSplit = !shelves && current != null && television && maxWidth >= 760.dp && maxHeight >= 370.dp
            val split = wideSplit || compactTabletSplit || tvSplit
            val selecting = !state.requests && !categoryMode && inline?.rows != null
            Column(Modifier.fillMaxSize()) {
                PlayerReturnFocus(playerOriginState.value, split, current != null, headerFocus, consumed = { playerOriginState.value = null }) {
                    BrowseDock(floatingDock && !split && !selecting, controls = {
                        if (!split && current != null) MiniPlayer(
                            account, library, current, playing, foreground, touch = !television,
                            expand = { frame.openPlayerFrom(PlayerOrigin.Mini) },
                            queue = { state.restoreShortcut = television; state.quickQueue = true },
                            restoreShortcut = state.restoreShortcut, restored = { state.restoreShortcut = false }
                        )
                        if (selecting) {
                            val removal = if (document != null && !localOnly && inline.rows === inlineSongs)
                                remember(document, inlineSongs, playlistEdits) {
                                    document.visibleEntries(state.page.page?.playlistOrder, tracks, shownSongs)?.let { entries ->
                                        PlaylistRemoval(document.pin.title, entries) { ids ->
                                            playlistEdits.submit(document, PlaylistChange.RemoveRows(ids))
                                        }
                                    }
                                } else null
                            SelectionBar(
                                inline, account, layout, library, state.signOut, { state.tool = PlaylistTool.Add(it) }, removal,
                                manageDownloads = phoneOffline && inline.rows === inlineSongs, libraryChanged = state::libraryChanged,
                                filePlaylists = if (playlistBrowser && state.folders.available) ({ pins ->
                                    state.folders.sheet = FolderAction.File(pins)
                                }) else null
                            )
                        } else if (!television && !adaptive.isTabletLayout) PhoneNavigation(
                            dockDestination,
                            account.offlineOnly || state.savedHome == true,
                            requests = { state.requests = true }, settings = { state.settings = true }, downloads = store != null
                        ) { state.selectRoot(it) }
                    }, allowDockedOverlay = !split && !selecting) {
                        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                            Column(Modifier.weight(1.12f)) {
                                SectionSwipeHost(account, library) {
                                    if (state.requests) {
                                        RequestList(account, library, television, foreground, state.signOut, playlists) { state.requests = false }
                                    } else {
                                        if (phoneHeader) LibraryBrowseHeader(frame)
                                        LibraryBrowseControls(frame)
                                        SelectionViewport(inline) { LibraryBrowseBody(frame, shelves) }
                                    }
                                }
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
                                        quickQueue = state.quickQueue,
                                        onExpand = { frame.openPlayerFrom(PlayerOrigin.Expand) },
                                        onLyrics = { frame.openPlayerFrom(PlayerOrigin.Lyrics) },
                                        onActions = { shuffling = null; state.actions = it },
                                        onRate = { state.ratingTrack = it },
                                        onFollow = frame::follow,
                                        onFeedbackChanged = frame::feedbackChanged,
                                        onSavePlaylist = { state.tool = PlaylistTool.Add(it) },
                                        onSignOut = state.signOut,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            } else if (split) {
                                val panelModifier = if (compactTabletSplit && availableWidth < 740.dp) Modifier.width(356.dp)
                                else Modifier.weight(1f)
                                Column(panelModifier, horizontalAlignment = Alignment.CenterHorizontally) {
                                    current?.let { track ->
                                        Deck(
                                            account, library, track, home, false,
                                            { frame.openPlayerFrom(PlayerOrigin.Expand) },
                                            { frame.openPlayerFrom(PlayerOrigin.Lyrics) },
                                            { shuffling = null; state.actions = track },
                                            rate = { state.ratingTrack = track },
                                            follow = frame::follow,
                                            feedbackChanged = frame::feedbackChanged,
                                            touch = !television,
                                            visualActive = foreground && !state.quickQueue
                                        )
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
