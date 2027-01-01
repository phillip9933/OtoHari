package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.DiscoverEditor
import app.otohari.home.FilterCreator
import app.otohari.home.HomeEditor
import app.otohari.home.LibraryEditor
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun ColumnScope.LibraryEditorsOverlay(frame: LibraryFrame): Boolean {
    val state = frame.state
    val home = state.home
    val television = state.television
    val creator: FilterCreator? = if (television) null else { rows, onHome, update ->
        NewLayoutFilter(home, rows, onHome, update)
    }
    if (state.managingSections || state.sectionDraft != null) {
        FilterManager(home, state.sectionDraft) { state.managingSections = false; state.sectionDraft = null }
        return true
    }
    if (state.editing && frame.onBoard) {
        BackHandler { state.editing = false }
        LibraryEditor(
            home, { title, click -> Key(title, click = click) }, phone = !television,
            language = LocalLanguage.current.active,
            filterCreator = creator, pages = state.pages.takeUnless { television }
        ) { state.editing = false }
        return true
    }
    if (state.editing && frame.discover) {
        BackHandler { state.editing = false }
        DiscoverEditor(
            home, { title, click -> Key(title, click = click) },
            language = LocalLanguage.current.active, showRequests = frame.showRequests, phone = !television
        ) { saved ->
            state.editing = false
            if (saved) {
                if (DiscoverBlock.Deck in home.discover.sections && state.page.guides.none { it.block == DiscoverBlock.Deck }) state.retry++
                state.opened = state.opened.filterNot { it.startsWith("discover.") }.toSet()
                state.scroll = LazyListState()
                state.restored = null
            }
        }
        return true
    }
    if (state.editing) {
        BackHandler { state.closePins() }
        HomeEditor(
            home, { title, click -> Key(title, click = click) }, { code, review ->
                HomeLayoutTransfer(code, television, review)
            },
            phone = !television, filterCreator = creator,
            pinsOnly = state.arrangingPins, showRequests = frame.showRequests, language = LocalLanguage.current.active
        ) { saved ->
            val onlyPins = state.arrangingPins
            state.closePins()
            if (saved && !onlyPins) {
                state.opened = emptySet()
                state.scroll = LazyListState()
                if (state.layout.recent != home.layout.recent) state.retry++
            }
        }
        return true
    }
    val draft = state.downloadDraft
    val store = state.store
    if (draft != null && store != null) {
        DownloadOptions(store, draft, state.layout.smart, home.filters, television, state.account) { state.downloadDraft = null }
        return true
    }
    state.dnDraft?.let { dnRules ->
        AccountEditor(
            state.account, dnRules, "", state.filterArtists.toMap(), "", state.signOut, { state.dnDraft = null },
            { next, _ -> state.dnDraft = next }, {
                state.dnDraft = null
                frame.submitSearch(group = dnRules, rules = SmartRules())
            }, frame.tab, phoneFilter = !television
        ) { artist -> state.filterArtists[artist.id] = artist.title }
        return true
    }
    if (state.filtering) {
        TrackFilters(state.source.rules, frame.tab == Destination.Favorites, { state.filtering = false }, advanced = true) {
            state.filtering = false
            frame.submitSearch(rules = it, order = null)
        }
        return true
    }
    return false
}

@Composable
internal fun ColumnScope.LibraryCategoryDetailsOverlay(frame: LibraryFrame): Boolean {
    val state = frame.state
    val account = state.account
    val library = state.library
    val television = state.television
    val signOut = state.signOut
    val tab = frame.tab
    val detail = frame.detail

    state.albumTransfers?.let { group ->
        ServerDownloadList(account, library, television, frame.foreground, signOut, group) { state.albumTransfers = null }
        return true
    }
    if (state.editions && detail?.kind == Kind.Album) {
        AlbumVersions(account, library, frame.tracks, detail, frame.album.profile, television, signOut, {
            state.editions = false
            frame.go(tab, it, replaceCopy = true)
        }) { state.editions = false }
        return true
    }
    if (state.genreSearch) {
        FindGenre(frame.picks.filter { it.pin.kind == Kind.Genre }, television, {
            state.genreSearch = false
            state.guide = it
        }) { state.genreSearch = false }
        return true
    }
    if (state.playlistDiscovery && frame.showDiscoveryPage && !state.expanded) {
        fun leave() { state.playlistDiscovery = false; state.playlistChoices = null }
        @Composable
        fun ColumnScope.selector() {
            PlaylistDiscovery(account, television, state.lastSeed, state.playlistChoices, { state.playlistChoices = it }, signOut, { id, result ->
                state.lastSeed = id
                state.playlistDiscovery = false
                state.guide = result
            }, ::leave)
        }
        if (television) selector()
        else AdaptiveLibraryShell(
            frame.adaptive, if (frame.fromSearch) Destination.All else tab, account.offlineOnly,
            state.store != null, inSettings = state.settings, requests = { leave(); state.requests = true },
            settings = { state.settings = true }, go = { leave(); state.selectRoot(it) }
        ) {
            BrowseDock(LocalInterface.current.floating, controls = { DiscoveryDock(frame, ::leave) }) { selector() }
        }
        return true
    }
    val guideVisit = frame.guideVisit
    if (guideVisit != null && frame.showDiscoveryPage && !state.expanded) {
        fun leave() {
            if (television && detail == null) state.guide?.genre?.let { genre ->
                val shelf = if (frame.discover) DiscoverBlock.Genres.displayKey else HomeShelf.Genres.title
                if (frame.picks.any { it.pin.key == genre.key }) {
                    state.restored = ReturnPage(state.source, state.page, state.scroll, "rows:$shelf", genre.key, null)
                }
            }
            if (television) state.guide?.station?.let { station ->
                val shelf = if (frame.discover) DiscoverBlock.Stations.displayKey else frame.picks.firstOrNull { it.pin.key == station.key }?.shelf
                if (shelf != null) {
                    state.restored = ReturnPage(state.source, state.page, state.scroll, "rows:$shelf", station.key, null)
                }
            }
            val affected = frame.requested.filter { it.explore != null }
            if (affected.isNotEmpty() && (state.exploring || state.guide?.items?.any { it.artist != null } == true)) {
                frame.reloadShelves(affected)
            }
            state.exploring = false
            state.guide = null
            state.releasePages = emptyList()
        }
        val openExplore: @Composable ColumnScope.() -> Unit = {
            Explore(
                account, library, television, state.guide, state.chartStart, state.chartPeriod,
                state.releasePages, { state.releasePages = it }, state.home, { state.expanded = true }, signOut,
                { pin ->
                    if (state.guide?.genre != null && pin.key == detail?.key) leave()
                    else { state.exploring = false; frame.go(tab, pin) }
                },
                { songs, index -> library.play(songs, index); state.expanded = true },
                { songs -> leave(); state.tool = PlaylistTool.Add(songs) },
                trackActions = { leave(); frame.shuffling = null; state.actions = it },
                recommendationsChanged = { leave(); state.restored = null; state.retry++ },
                close = {
                    state.playlistDiscovery = state.guide?.block == DiscoverBlock.Playlist
                    leave()
                }, visit = guideVisit, dock = if (television) null else ({ DiscoveryDock(frame, ::leave) })
            )
        }
        if (frame.adaptive.isTabletLayout) {
            AdaptiveLibraryShell(
                frame.adaptive, if (frame.fromSearch) Destination.All else tab, account.offlineOnly,
                state.store != null, inSettings = state.settings, requests = { leave(); state.requests = true },
                settings = { state.settings = true }, go = { leave(); state.selectRoot(it) }
            ) { openExplore() }
        } else openExplore()
        return true
    }
    return false
}

@Composable
internal fun ColumnScope.LibraryCatalogOverlay(frame: LibraryFrame): Boolean {
    val state = frame.state
    val account = state.account
    val library = state.library
    val television = state.television
    val signOut = state.signOut
    val tab = frame.tab

    state.pendingSong?.let { link ->
        val readyToLookUp = link.isNotEmpty() && !account.offlineOnly
        AlertDialog(
            onDismissRequest = { state.pendingSong = null },
            title = { Text(if (readyToLookUp) "Look up song?" else "Song link") },
            text = {
                Text(
                    when {
                        link.isEmpty() -> "Unsupported song link. Search by title and artist instead."
                        account.offlineOnly -> "Go online to look up song links."
                        else -> "DN may contact the music provider to identify this song.\n\n$link"
                    }
                )
            },
            dismissButton = { SongCancelKey(television, if (readyToLookUp) "Cancel" else "Close") { state.pendingSong = null } },
            confirmButton = {
                if (readyToLookUp) Key("Look up") {
                    state.pendingSong = null
                    state.lookup = link
                    state.catalog = true
                }
            }
        )
    }
    state.inlineCatalogAlbum?.let { item ->
        CatalogAlbumDialog(account, library, item, television, signOut) { state.inlineCatalogAlbum = null }
    }
    state.inlineCatalogSongRequest?.let { song ->
        InlineCatalogSongRequestDialog(account, frame.inlineCatalog, song, signOut) { state.inlineCatalogSongRequest = null }
    }
    if (state.catalog) {
        fun leave() {
            state.restoreSearch = television && state.lookup != null
            if (television && state.source.isHome) state.initialArtist?.homePin?.takeIf { it in state.layout }?.let {
                state.restored = ReturnPage(state.source, state.page, state.scroll, "pins", it.key, null)
            }
            state.initialArtist = null
            state.catalog = false
            state.lookup = null
        }
        val query = state.lookup ?: state.source.query
        val scope = rememberCoroutineScope()
        val visit = remember(account, query, state.initialArtist) { CatalogVisit(state.initialArtist, scope) }
        if (frame.showDiscoveryPage && !state.expanded) {
            val openCatalog: @Composable ColumnScope.() -> Unit = {
                CatalogSearch(
                    account, library, query, state.initialArtist, television, signOut,
                    { leave(); frame.go(tab, it) }, { songs, index -> library.play(songs, index); state.expanded = true },
                    { leave(); state.tool = PlaylistTool.Recording(it) },
                    ArtistSelectionActions(state.layout) { leave(); state.tool = PlaylistTool.Add(it) }, visit,
                    dock = if (television) null else ({ DiscoveryDock(frame, ::leave) }), close = ::leave
                )
            }
            if (frame.adaptive.isTabletLayout) {
                AdaptiveLibraryShell(
                    frame.adaptive, if (frame.fromSearch) Destination.All else tab, account.offlineOnly,
                    state.store != null, inSettings = state.settings, requests = { leave(); state.requests = true },
                    settings = { state.settings = true }, go = { leave(); state.selectRoot(it) }
                ) { openCatalog() }
            } else openCatalog()
            return true
        }
    }
    return false
}

@Composable
internal fun ColumnScope.LibraryPlaylistManagerOverlay(frame: LibraryFrame): Boolean {
    val state = frame.state
    val account = state.account
    val home = state.home
    val library = state.library
    val television = state.television
    val signOut = state.signOut
    val tab = frame.tab
    val detail = frame.detail

    if (frame.playlistBrowser) PlaylistFolderHost(state, frame.foreground)
    if (state.smart || state.newPlaylist) {
        fun closeSmart() {
            state.newPlaylist = false
            state.smart = false
            state.smartInitial = null
            state.smartTarget = null
        }
        @Composable
        fun ColumnScope.content(creation: PlaylistCreation?) {
            SmartPlaylists(
                account, home, library, state.smartInitial, signOut, { frame.shuffling = null; state.collections = it },
                { pin ->
                    val fromManager = state.smartTarget == null
                    closeSmart()
                    if (detail?.key != pin.key) frame.go(tab, pin, fromSmart = fromManager)
                },
                state.smartTarget,
                { pin, deleted ->
                    state.visits.values.removeAll { it.source.destination == Destination.Playlists }
                    for (i in state.history.indices) {
                        val parent = state.history[i]
                        if (parent.source.destination == Destination.Playlists || parent.source.isHome)
                            state.history[i] = parent.copy(reload = true)
                    }
                    if (creation != null) {
                        state.board.invalidate(LibraryBlock.Playlists)
                        if (state.newPlaylist && !frame.phoneSearch) {
                            state.folders.all()
                            state.playlistFilter = null
                            state.search = ""
                            state.source = state.source.copy(query = "")
                        }
                        closeSmart()
                    }
                    if (state.smartTarget?.key == pin.key && deleted) closeSmart()
                    if (detail?.key == pin.key) {
                        if (deleted) state.backToList()
                        else { state.source = state.source.copy(detail = pin); state.retry++ }
                    } else if (detail == null && (tab == Destination.Playlists || state.source.isHome)) state.retry++
                },
                ::closeSmart,
                initialDN = state.source.accountPlaylist.takeIf { creation == null },
                initialNames = state.filterArtists.toMap(),
                television = television,
                creation = creation,
                add = {
                    closeSmart()
                    state.tool = PlaylistTool.Add(it)
                }
            )
        }
        if (state.newPlaylist || !television && state.smartTarget != null) {
            PlaylistEditorSheet(state.smartTarget, ::closeSmart) { content(it) }
            return false
        }
        content(null)
        return true
    }
    val mixSource = state.builder
    if (mixSource != null) {
        MixBuilder(account, library, home, television, signOut, { state.builder = null; frame.go(tab, it) }, mixSource) {
            state.builder = null
        }
        return true
    }
    val visit = state.byEar
    if (visit != null && frame.showDiscoveryPage && !state.expanded) {
        val openByEar: @Composable ColumnScope.() -> Unit = {
            ByEar(
                account, library, frame.current, visit, television, signOut,
                { songs, index ->
                    library.play(songs, index)
                    if (television) visit.restoreFocus = ByEarVisit.Control.Play
                    state.expanded = true
                },
                { pin -> frame.go(tab, pin) },
                { state.byEar = null },
                dock = if (television) null else ({ DiscoveryDock(frame) { state.byEar = null } })
            )
        }
        if (frame.adaptive.isTabletLayout) {
            AdaptiveLibraryShell(
                frame.adaptive, if (frame.fromSearch) Destination.All else tab, account.offlineOnly,
                state.store != null, inSettings = state.settings, requests = { state.byEar = null; state.requests = true },
                settings = { state.settings = true }, go = { state.byEar = null; state.selectRoot(it) }
            ) { openByEar() }
        } else openByEar()
        return true
    }
    return false
}

@Composable
internal fun ColumnScope.LibraryDiscoveryPagesOverlay(frame: LibraryFrame): Boolean {
    val state = frame.state
    val account = state.account
    val television = state.television
    val signOut = state.signOut

    state.choices?.let { first ->
        DiscoverChoicesScreen(account, first, television, signOut) {
            state.choices = null
            frame.refreshPreferences()
        }
        return true
    }
    if (state.taste) {
        Taste(account, emptyList(), television, signOut, state.groupFirst) {
            state.taste = false
            state.groupFirst = null
            frame.refreshPreferences()
        }
        return true
    }
    if (television) state.recap?.let { year ->
        YearReview(account, state.library, state.home, year, true, frame.foreground, signOut, { frame.go(frame.tab, it) }, { state.recap = null })
        frame.current?.let { current ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(current.title, Modifier.weight(1f), color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Key(if (frame.playing) "Pause" else "Play", click = state.library::toggle)
                Key("Skip") { state.library.next() }
            }
        }
        return true
    }
    if (state.weeklySettings) {
        WeeklySettings(account, television, signOut) { state.weeklySettings = false }
        return true
    }
    state.weekly?.let { initial ->
        val origin = state.restored?.takeIf { state.selectedPick != null }
        fun leaveWeekly() {
            state.weekly = null
            state.selectedPick = null
            frame.refreshPreferences()
        }
        WeeklyPicks(
            account, state.library, television, frame.foreground, initial, state.selectedPick, signOut,
            { frame.go(frame.tab, it, shelf = origin?.shelf, returnKey = origin?.key) },
            actions = ArtistSelectionActions(state.layout) { leaveWeekly(); state.tool = PlaylistTool.Add(it) },
            close = ::leaveWeekly
        )
        return true
    }
    return false
}

@Composable
internal fun LibraryPlaylistDialogs(frame: LibraryFrame) {
    val state = frame.state
    val home = state.home
    val store = state.store
    frame.smartDeletion?.let { item ->
        SmartDeleteDialog(item, state.account, home, state.library, state.signOut, { frame.smartDeletion = null }) { pin ->
            frame.smartDeletion = null
            home.storageKey?.let { PlaylistLaunch.reconcile(state.context, it, pin, true) }
            state.board.invalidate(LibraryBlock.Playlists)
            state.visits.values.removeAll {
                it.source.destination in listOf(Destination.Playlists, Destination.All) || it.source.detail?.key == pin.key
            }
            for (index in state.history.indices) {
                val parent = state.history[index]
                if (parent.source.destination in listOf(Destination.Playlists, Destination.All) || parent.source.isHome ||
                    parent.page.picks.any { it.pin.key == pin.key }
                ) state.history[index] = parent.copy(reload = true)
            }
            state.backToList()
        }
    }
    val document = frame.document
    if (document != null) {
        frame.playlistEdits.Dialogs(state.account, document, state.scroll, state.signOut, { state.retry++ }) { updated ->
            val pin = updated?.playlistDocument?.pin ?: document.pin
            val deleted = updated == null
            home.storageKey?.let { owner ->
                PlaylistLaunch.reconcile(state.context, owner, pin, deleted)
                if (deleted) {
                    val prefs = state.context.getSharedPreferences("playlist-destinations", 0)
                    if (prefs.getString(owner, null) == pin.id) prefs.edit().remove(owner).apply()
                }
            }
            home.reconcilePlaylist(pin, deleted)
            state.visits.values.removeAll {
                it.source.destination in listOf(Destination.Playlists, Destination.All) || it.source.detail?.key == pin.key
            }
            state.board.invalidate(LibraryBlock.Playlists)
            for (i in state.history.indices) {
                val parent = state.history[i]
                if (parent.source.destination == Destination.Playlists || parent.source.isHome ||
                    parent.page.picks.any { it.pin.key == pin.key }
                ) state.history[i] = parent.copy(reload = true)
            }
            if (updated == null) state.backToList()
            else {
                state.source = state.source.copy(detail = pin)
                state.page = state.page.copy(page = updated)
                home.rememberArt(emptyList(), pin, updated.tracks)
                if (store != null) home.rememberBatch(pin, updated.tracks)
            }
        }
    }
}

@Composable
internal fun LibraryPendingDialogs(frame: LibraryFrame) {
    val state = frame.state
    state.pendingLink?.let { request ->
        val (song, link) = request
        var failedLookup by remember(request) { mutableStateOf(false) }
        LaunchedEffect(request) {
            try {
                val pin = state.account.resolveLink(song, link)
                ensureActive()
                if (state.pendingLink == request) {
                    if (pin == null) failedLookup = true
                    else { state.pendingLink = null; frame.go(frame.tab, pin) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                ensureActive()
                if (state.pendingLink == request) state.signOut()
            } catch (_: Exception) {
                failedLookup = true
            }
        }
        AlertDialog(
            onDismissRequest = { state.pendingLink = null },
            title = { Text(link.label) },
            text = { Text(if (failedLookup) "Couldn’t find this credit in your library." else "Finding this track in your library…") },
            confirmButton = { Key(if (failedLookup) "Close" else "Cancel") { state.pendingLink = null } }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryRatingAndListenDialogs(frame: LibraryFrame) {
    val state = frame.state
    state.ratingTrack?.let { track ->
        if (!state.television) {
            ModalBottomSheet(
                onDismissRequest = { state.ratingTrack = null },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = panel,
                contentColor = lettering,
                dragHandle = {
                    BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = muted)
                }
            ) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                        .padding(horizontal = 18.dp).padding(bottom = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (track.artist.isNotBlank()) {
                                Text(track.artist, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        AlbumIcon(LocalLanguage.current.active[InterfaceLabel.Close], R.drawable.oh_x, raised = false) {
                            state.ratingTrack = null
                        }
                    }
                    Feedback(state.account, track, state.store, frame::feedbackChanged)
                }
            }
        } else {
            AlertDialog(
                onDismissRequest = { state.ratingTrack = null },
                title = { Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(track.artist, color = muted, maxLines = 1)
                        Feedback(state.account, track, state.store, frame::feedbackChanged)
                    }
                },
                confirmButton = { Key("Close") { state.ratingTrack = null } }
            )
        }
    }
}

@Composable
internal fun ColumnScope.LibraryRadioTrackScreen(frame: LibraryFrame, track: Track) {
    val state = frame.state
    BackHandler { state.radioTrack = null }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.television) Key("Back") { state.radioTrack = null }
        else PhoneIcon("Back", R.drawable.oh_chevron_left) { state.radioTrack = null }
        Text("Track radio", color = lime, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
    }
    Column(
        Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        SoundMixPicker(state.account, state.library, track, state.signOut, standalone = true, phoneMenu = !state.television) { started ->
            state.radioTrack = null
            if (started) frame.playerPane(PlayerPane.Playing)
        }
    }
}

@Composable
internal fun ColumnScope.LibraryExpandedPlayerOverlay(frame: LibraryFrame, current: Track, preview: Boolean = false) {
    val state = frame.state
    val account = state.account
    val library = state.library
    val television = state.television
    val custom = frame.custom

    if (television && frame.timerOpen) {
        SleepPanel(library, true) { frame.timerOpen = false }
        return
    }
    if (television && frame.artwork) {
        BackHandler { frame.artwork = false }
        ArtworkDisplay(
            account, library, frame.queue, frame.now, frame.playing, frame.foreground, state.signOut,
            state.home, frame.musicHistory, fullQueue = { frame.playerQueue = true }, playlistEdited = state::playlistEdited
        ) { state.ratingTrack = it }
        return
    }
    val visualActive = !preview && frame.foreground && state.actions == null && state.ratingTrack == null
    val sleep by library.sleep.label.collectAsState()
    val showSuggestions = frame.allowSuggestions && !account.offlineOnly
    val topBarUpFocus = remember(showSuggestions) { FocusRequester() }
    if (television && custom?.immersive != true) Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Key("Back to music") { state.expanded = false }
        Spacer(Modifier.weight(1f))
        if (custom != null && custom.item(PlayerField.Queue) == null &&
            custom.item(PlayerField.QueuePanel) == null && custom.item(PlayerField.UpNext) == null
        ) {
            TransportKey(LocalLanguage.current.active[InterfaceLabel.Queue], Transport.Queue) { frame.playerQueue = true }
        }
        if (showSuggestions) {
            Box(Modifier.focusRequester(topBarUpFocus)) {
                Key(LocalLanguage.current.active[InterfaceLabel.Suggestions]) { state.suggestions = true }
            }
        }
        Box(if (!showSuggestions) Modifier.focusRequester(topBarUpFocus) else Modifier) {
            Key("Artwork") { frame.artwork = true }
        }
        Key(sleep?.let { "Sleep · $it" } ?: "Sleep timer", sleep != null) { frame.timerOpen = true }
        if (custom?.item(PlayerField.Output) == null) SpeakerButton(library, compact = true)
    }
    if (custom != null) {
        GridPlayer(
            custom, account, library, current, frame.queue, frame.now, frame.playing, television, visualActive, frame.lyricPanel,
            lyrics = { state.words = true }, actions = { state.actions = current }, showQueue = { frame.playerQueue = true },
            rate = { state.ratingTrack = current }, feedbackChanged = frame::feedbackChanged,
            settings = { state.settings = true }, timer = { frame.timerOpen = true },
            close = frame.collapsePlayer, playlist = { state.tool = PlaylistTool.Add(listOf(current)) },
            soundMix = { state.radioTrack = current }, follow = frame::follow,
            fullVisual = { frame.fullVisual = it }, waveformActive = !preview && frame.foreground
        )
    } else {
        var jamOpen by remember(account) { mutableStateOf(false) }
        if (jamOpen) {
            JamPanel(account, library, state.signOut, current, state.home.layout) { jamOpen = false }
        }
        TelevisionPlayer(
            account = account,
            library = library,
            home = state.home,
            queue = frame.queue,
            index = frame.now,
            visualActive = visualActive && !jamOpen,
            lyricPanel = frame.lyricPanel,
            lyrics = { state.words = true },
            actions = { frame.shuffling = null; state.actions = current },
            showQueue = { frame.playerQueue = true },
            rate = { state.ratingTrack = current },
            follow = frame::follow,
            feedbackChanged = frame::feedbackChanged,
            waveformActive = frame.foreground && !jamOpen,
            trackRadio = { state.radioTrack = current },
            expired = state.signOut,
            listenTogether = if (!account.offlineOnly) ({ jamOpen = true }) else null,
            upFocus = topBarUpFocus
        )
    }
}

@Composable
internal fun LibraryCoverAction(frame: LibraryFrame, pin: Pin, pencil: Boolean = false) {
    val state = frame.state
    PlaylistCoverButton(state.account, pin, frame.tracks, state.television, state.signOut, menu = !state.television, pencil = pencil) { result ->
        state.home.rememberArt(listOf(result))
        state.visits.values.removeAll { it.source.destination == Destination.Playlists }
        state.board.invalidate(LibraryBlock.Playlists)
        for (i in state.history.indices) {
            val parent = state.history[i]
            if (parent.page.picks.none { it.pin.key == pin.key }) continue
            val updated = parent.page.picks.map { if (it.pin.key == pin.key) it.copy(art = result.art) else it }
            state.history[i] = parent.copy(page = parent.page.copy(picks = updated))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PhoneCollectionSheet(title: String, close: () -> Unit, rows: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = close, containerColor = panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(horizontal = 14.dp)) {
            Text(title, Modifier.padding(vertical = 12.dp), color = lettering,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            rows()
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.End) {
            Key(LocalLanguage.current.active[InterfaceLabel.Close], click = close)
        }
    }
}

@Composable
internal fun ColumnScope.LibraryPlaylistTools(frame: LibraryFrame): Boolean {
    val state = frame.state
    val account = state.account
    val library = state.library
    val home = state.home
    val store = state.store
    val television = state.television
    val signOut = state.signOut
    val detail = frame.detail
    val tab = frame.tab
    val tracks = frame.tracks
    val offline = frame.offline
    val document = frame.document
    val album = frame.album

    state.tool?.let { task ->
        PlaylistTools(account, task, home.storageKey, television, signOut, { pin, deleted ->
            if (!television) home.storageKey?.let { PlaylistLaunch.reconcile(state.context, it, pin, deleted) }
            home.reconcilePlaylist(pin, deleted)
            if (detail?.key == pin.key) state.source = state.source.copy(detail = pin.takeUnless { deleted })
        }) { dirty ->
            state.tool = null
            state.playlistEdited(dirty)
        }
        return true
    }
    state.selection?.let { draft ->
        TrackPicker(draft, library, television, { chosen -> state.selection = null; state.tool = PlaylistTool.Add(chosen) }) {
            state.selection = null
        }
        return true
    }
    state.batch?.let { songs ->
        val remoteQueue = if (television) remember(library) { RemoteQueueTarget(library) } else null
        @Composable fun queueActions() {
            if (songs.isEmpty()) return
            if (remoteQueue != null) {
                RemoteDialogAction("Select tracks", initial = true) { state.selection = TrackSelection(songs); state.batch = null }
                remoteQueue.Choices(songs) { state.batch = null }
                RemoteDialogAction("Add to playlist") { state.tool = PlaylistTool.Add(songs); state.batch = null }
                return
            }
            val language = LocalLanguage.current.active
            if (detail != null || songs == tracks) MenuAction(false, R.drawable.oh_list_checks, language[InterfaceLabel.QueueSelectTracks]) {
                frame.startSelecting = true
                state.batch = null
            }
            MenuAction(television, R.drawable.oh_skip_forward, language[InterfaceLabel.AlbumNext]) { library.enqueue(songs, QueuePlacement.Next); state.batch = null }
            MenuAction(television, R.drawable.oh_list_video, language[InterfaceLabel.AddToUpNext]) { library.enqueue(songs, QueuePlacement.UpNext); state.batch = null }
            MenuAction(television, R.drawable.oh_list_end, language[InterfaceLabel.AlbumQueueEnd]) { library.enqueue(songs, QueuePlacement.End); state.batch = null }
            MenuAction(television, R.drawable.oh_list_music, language[InterfaceLabel.QueueToPlaylist]) { state.tool = PlaylistTool.Add(songs); state.batch = null }
        }
        if (!television && detail?.hasCoverEditor == true) {
            PhoneCollectionSheet("Playlist actions", { state.batch = null }) {
                CollectionActionHeading(InterfaceLabel.SignalLibraryActions)
                PinButton(detail, home) { _, click ->
                    MenuAction(
                        false,
                        R.drawable.oh_pin,
                        LocalLanguage.current.active[if (detail in home.layout) InterfaceLabel.UnpinHome else InterfaceLabel.PinHome],
                        click = click
                    )
                }
                if (state.source.isSmartPlaylist) MenuAction(false, R.drawable.oh_pencil, "Edit smart playlist") {
                    state.batch = null
                    state.managePlaylist(detail)
                }
                if (document != null && document.canEdit && document.entries.isNotEmpty()) {
                    MenuAction(false, R.drawable.oh_grip_vertical, "Edit tracks") {
                        state.batch = null
                        frame.playlistEdits.editing = true
                    }
                }
                if (songs.isNotEmpty() || detail.libraryRadio != null) {
                    HorizontalDivider()
                    CollectionActionHeading(InterfaceLabel.SignalPlayback)
                    detail.libraryRadio?.let { station ->
                        MenuAction(false, R.drawable.oh_radio, "Playlist radio") { state.batch = null; frame.go(tab, station) }
                    }
                    queueActions()
                    HorizontalDivider()
                }
                LibraryCoverAction(frame, detail)
                if (document?.canShare == true) MenuAction(false, R.drawable.oh_users_round, LocalLanguage.current.active[InterfaceLabel.SharePlaylist]) {
                    state.batch = null; state.tool = PlaylistTool.Sharing(detail, leave = false)
                }
                if (detail.kind == Kind.Playlist && !account.offlineOnly && store?.online != false) {
                    MenuAction(false, R.drawable.oh_download, LocalLanguage.current.active[InterfaceLabel.ExportPlaylist]) {
                        state.batch = null; state.tool = PlaylistTool.Export(detail)
                    }
                }
                WebDetail(account.webPage(detail), "Open playlist in web app") { state.batch = null }
                if (store != null) {
                    home.storageKey?.let { PlaylistShortcutButton(it, detail, menu = true) }
                    if (tracks.isNotEmpty()) {
                        if (songs.isNotEmpty()) DownloadControl(store, songs, menu = true)
                        val policy = offline?.index?.policy
                        val collection = DownloadCollection.from(detail)
                        if (policy != null && collection != null && !offline.busy) {
                            CollectionAction(policy, collection, menu = true) { state.batch = null; state.downloadDraft = it }
                        }
                    }
                }
                if (state.source.isSmartPlaylist) SmartDeleteAction(detail, account, home, library, signOut) {
                    state.batch = null
                    frame.smartDeletion = it
                }
                if (document?.canLeave == true) {
                    HorizontalDivider()
                    MenuAction(false, R.drawable.oh_log_out, LocalLanguage.current.active[InterfaceLabel.LeavePlaylist]) {
                        state.batch = null; state.tool = PlaylistTool.Sharing(detail, leave = true)
                    }
                }
                if (document?.canDelete == true) {
                    HorizontalDivider()
                    MenuAction(false, R.drawable.oh_trash, "Delete playlist") {
                        state.batch = null
                        frame.playlistEdits.delete = true
                    }
                }
            }
        } else if (!television && detail?.kind == Kind.Genre) {
            val station = detail.libraryRadio
            val guide = genreGuide(detail.id)
            val language = LocalLanguage.current.active
            PhoneCollectionSheet(detail.title, { state.batch = null }) {
                if (station != null) MenuAction(false, R.drawable.oh_radio, language[InterfaceLabel.ExploreGenreRadio]) {
                    state.batch = null
                    frame.go(tab, station)
                }
                if (guide != null) MenuAction(false, R.drawable.oh_tags, language[InterfaceLabel.ExploreGenre]) {
                    state.batch = null
                    state.guide = guide
                }
                if (songs.isNotEmpty()) {
                    if (station != null || guide != null) HorizontalDivider()
                    val count = if (songs.size == 1) InterfaceLabel.SortLoadedTrack else InterfaceLabel.SortLoadedTracks
                    CollectionActionHeading(language[count].replace("{n}", songs.size.toString()))
                    queueActions()
                }
            }
        } else if (!television && detail?.kind == Kind.Album) {
            PhoneCollectionSheet("Album actions", { state.batch = null }) {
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
                CollectionActionHeading(InterfaceLabel.SignalPlayback)
                queueActions()
                (album.profile?.radio ?: detail.libraryRadio)?.let { radio ->
                    MenuAction(false, R.drawable.oh_radio, "Play album radio") { state.batch = null; frame.go(tab, radio) }
                }
                MenuAction(false, R.drawable.oh_list_music, "Play queue") { state.batch = null; state.quickQueue = true }
                HorizontalDivider()
                CollectionActionHeading(InterfaceLabel.SignalLibraryActions)
                pinRow(if (store != null && state.ready && !state.failed) detail.remembering(tracks) else detail)
                (album.profile?.radio ?: detail.libraryRadio)?.let { radio ->
                    pinRow(radio)
                }
                MenuAction(false, R.drawable.oh_disc_3, "Copies & editions") { state.batch = null; state.editions = true }
                WebDetail(account.webPage(detail), "Open album in web app") { state.batch = null }
                if (frame.showRequests && !account.offlineOnly) album.profile?.group?.let { group ->
                    MenuAction(false, R.drawable.oh_download, "DN downloads") { state.batch = null; state.albumTransfers = group }
                }
                if (store != null && tracks.isNotEmpty()) {
                    DownloadControl(store, tracks, menu = true)
                    val policy = offline?.index?.policy
                    val collection = DownloadCollection.from(detail)
                    if (policy != null && collection != null && !offline.busy) {
                        CollectionAction(policy, collection, menu = true) { state.batch = null; state.downloadDraft = it }
                    }
                }
                if (!account.offlineOnly && album.profile?.place == AlbumPlace.Yours) state.access?.let { access ->
                    AlbumMembership(account, access, detail, AlbumPlace.Yours, signOut, {
                        state.batch = null
                        state.libraryChanged()
                    }, inMenu = true, mine = album.profile?.mineTrackCount)
                }
            }
        } else AlertDialog(
            onDismissRequest = { state.batch = null },
            title = { Text(if (songs.size == 1) "1 loaded track" else "${songs.size} loaded tracks") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { queueActions() } },
            confirmButton = {
                if (remoteQueue != null) RemoteDialogAction(
                    LocalLanguage.current.active[InterfaceLabel.Close],
                    remoteQueue.changed || songs.isEmpty()
                ) { state.batch = null }
                else Key("Close") { state.batch = null }
            }
        )
    }
    return false
}

@Composable
private fun CollectionActionHeading(label: InterfaceLabel) = CollectionActionHeading(LocalLanguage.current.active[label])

@Composable
private fun CollectionActionHeading(label: String) {
    Text(label, Modifier.semantics { heading() }.padding(horizontal = 10.dp, vertical = 8.dp),
        color = lime, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
}

@Composable
internal fun LibraryTrackActionsMenu(frame: LibraryFrame, track: Track) {
    val state = frame.state
    val account = state.account
    val library = state.library
    val home = state.home
    val store = state.store
    val television = state.television
    val signOut = state.signOut
    val tab = frame.tab
    val custom = frame.custom
    val fromPlayer = state.expanded && !frame.playerQueue
    val phonePlayer = !television && fromPlayer
    val active = frame.current?.id == track.id
    val close = { state.actions = null }
    val remoteQueue = if (television) remember(library, track.id) { RemoteQueueTarget(library) } else null
    val details: @Composable () -> Unit = {
        val show = trackDetailsAction(account, library, track, television)
        if (television) RemoteDialogAction(LocalLanguage.current.active[InterfaceLabel.SignalTrackDetails], initial = true, click = show)
        else MenuAction(false, R.drawable.oh_info, LocalLanguage.current.active[InterfaceLabel.SignalTrackDetails], click = show)
    }
    val layoutAction: @Composable () -> Unit = {
        if (active && library.preferences.hasListener)
            MenuAction(television, R.drawable.oh_pencil, LocalLanguage.current.active[InterfaceLabel.SignalEditPlayer]) {
                state.actions = null; state.gridTarget = frame.activeLayout
            }
    }
    val queueActions: @Composable () -> Unit = {
        MenuAction(television, R.drawable.oh_skip_forward, "Play next") { library.enqueue(listOf(track), QueuePlacement.Next); state.actions = null }
        MenuAction(television, R.drawable.oh_list_video, "Add to Up Next") { library.enqueue(listOf(track), QueuePlacement.UpNext); state.actions = null }
        MenuAction(television, R.drawable.oh_list_end, "Add to queue") { library.enqueue(listOf(track), QueuePlacement.End); state.actions = null }
    }
    val playerDiscovery: @Composable () -> Unit = {
        if (fromPlayer && !account.offlineOnly) {
            MenuAction(television, R.drawable.oh_radio, "Track radio") { state.actions = null; state.radioTrack = track }
            if (active && frame.allowSuggestions) MenuAction(television, R.drawable.oh_list_plus, LocalLanguage.current.active[InterfaceLabel.FindSimilarTracks]) {
                state.actions = null
                state.suggestions = true
            }
        }
    }
    val soundActions: @Composable () -> Unit = {
        if (fromPlayer && !account.offlineOnly) {
            track.pin().libraryRadio?.let { station ->
                MenuAction(television, R.drawable.oh_radio, "Library radio") { frame.go(tab, station); state.actions = null }
            }
            MenuAction(television, R.drawable.oh_audio_lines, "Songs like this one") { frame.go(tab, track.similarPin); state.actions = null }
        }
        if (!account.offlineOnly) track.soundRadio?.let { station ->
            MenuAction(television, R.drawable.oh_audio_lines, "Radio by sound") { frame.go(tab, station); state.actions = null }
        }
        if (!fromPlayer && !account.offlineOnly) SoundMixPicker(account, library, track, signOut, phoneMenu = !television) { started ->
            state.actions = null
            if (started) state.expanded = true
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
            if (state.expanded && custom?.immersive == true) {
                MenuAction(television, R.drawable.oh_list_music, "Play queue") { state.actions = null; frame.playerPane(PlayerPane.Queue) }
                MenuAction(television, R.drawable.oh_timer, "Sleep timer") { state.actions = null; frame.timerOpen = true }
                if (television) Key("Artwork") { state.actions = null; frame.artwork = true }
            }
            if (!fromPlayer && frame.allowSuggestions && !account.offlineOnly) {
                MenuAction(television, R.drawable.oh_list_music, LocalLanguage.current.active[InterfaceLabel.QueueSuggestions]) {
                    state.actions = null; state.suggestions = true
                }
            }
            PlaybackSpeed(library, phoneMenu = !television)
            if (!television && state.expanded && custom?.immersive != true) PhonePlaybackExtras(library, track) { state.actions = null }
            VisualChoices(
                library, phoneMenu = !television,
                fullVisual = if (custom != null && custom.item(PlayerField.Artwork) == null)
                    { style -> frame.fullVisual = style } else null
            ) { state.actions = null; state.expanded = true; frame.playerQueue = false }
            ScreenSetting(library.preferences, television)
            if (!phonePlayer) layoutAction()
        }
        if (!phonePlayer || !active) SignalPath(account, library, track, active, phoneMenu = !television)
        if (phonePlayer) SongFadeControls(library, track.id, television)
    }
    val radio: @Composable () -> Unit = {
        if (!account.offlineOnly) track.pin().libraryRadio?.let { station ->
            MenuAction(television, R.drawable.oh_radio, "Track radio") { frame.go(tab, station); state.actions = null }
        }
    }
    val similar: @Composable () -> Unit = {
        if (!account.offlineOnly) MenuAction(television, R.drawable.oh_list_plus, "Find similar tracks") {
            frame.go(tab, track.similarPin); state.actions = null
        }
    }
    val addToPlaylist: @Composable () -> Unit = {
        MenuAction(television, R.drawable.oh_list_music, "Add to playlist") { state.actions = null; state.tool = PlaylistTool.Add(listOf(track)) }
    }
    val links: @Composable () -> Unit = {
        MenuAction(television, R.drawable.oh_user_round, TrackLink.Artist.label) { frame.follow(track, TrackLink.Artist) }
        MenuAction(television, R.drawable.oh_disc_3, TrackLink.Album.label) { frame.follow(track, TrackLink.Album) }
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
        if (phonePlayer) track.albumPin?.let { albumPin ->
            PinButton(albumPin, home, specifyKind = true) { label, click -> MenuAction(false, R.drawable.oh_pin, label, click = click) }
        } else SongFadeControls(library, track.id, television)
        Feedback(account, track, store, frame::feedbackChanged)
    }
    if (!television) {
        PhonePlayerMenu(
            track = track,
            dismiss = close,
            artwork = { Cover(account, track, Modifier.fillMaxSize(), store) },
            feedback = { Feedback(account, track, store, frame::feedbackChanged, compact = true) },
            queueBar = {
                QueuePillButton("Play next", R.drawable.oh_skip_forward) {
                    library.enqueue(listOf(track), QueuePlacement.Next); state.actions = null
                }
                QueuePillButton("Up Next", R.drawable.oh_list_video) {
                    library.enqueue(listOf(track), QueuePlacement.UpNext); state.actions = null
                }
                QueuePillButton("Add to queue", R.drawable.oh_list_end) {
                    library.enqueue(listOf(track), QueuePlacement.End); state.actions = null
                }
            },
            songActions = {
                if (!account.offlineOnly) addToPlaylist()
                SongMembership(account, track, signOut) { state.actions = null; state.libraryChanged() }
                if (store != null) DownloadControl(store, listOf(track), single = true, menu = true)
                links()
                PinButton(track.pin(), home, specifyKind = true) { label, click ->
                    MenuAction(false, R.drawable.oh_pin, label, click = click)
                }
                track.albumPin?.let { albumPin ->
                    PinButton(albumPin, home, specifyKind = true) { label, click ->
                        MenuAction(false, R.drawable.oh_pin, label, click = click)
                    }
                }
                if (!account.offlineOnly) JamButton(account, library, signOut, song = track, phoneMenu = true)
                details()
                if (!phonePlayer) CopyActions(account, track, signOut, frame::feedbackChanged)
            },
            mixActions = {
                if (phonePlayer) GuestDJCard(library, account.offlineOnly)
                if (account.offlineOnly) {
                    MenuSectionCard {
                        Text(
                            LocalLanguage.current.active[InterfaceLabel.QueueMixRadio],
                            Modifier.padding(14.dp),
                            color = muted,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                } else {
                    MenuSectionCard {
                        if (phonePlayer) playerDiscovery() else {
                            radio()
                            similar()
                            if (active && frame.allowSuggestions) {
                                MenuAction(false, R.drawable.oh_list_plus, LocalLanguage.current.active[InterfaceLabel.QueueSuggestions]) {
                                    state.actions = null
                                    state.suggestions = true
                                }
                            }
                        }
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
                    val hasImmersiveControls = state.expanded && custom?.immersive == true
                    val hasSpeed = library.speakers?.state?.collectAsState()?.value?.destination == null
                    val hasSeekExtras = state.expanded && custom?.immersive != true && library.seekable && library.duration > 0
                    MenuSectionCard {
                        if (hasImmersiveControls) {
                            MenuAction(false, R.drawable.oh_list_music, "Play queue") { state.actions = null; frame.playerPane(PlayerPane.Queue) }
                            MenuRowDivider()
                        }
                        MenuAction(false, R.drawable.oh_timer, "Sleep timer") { state.actions = null; frame.timerOpen = true }
                        if (hasSpeed || hasSeekExtras) MenuRowDivider()
                        if (hasSpeed) {
                            PlaybackSpeed(library, phoneMenu = true)
                            if (hasSeekExtras) MenuRowDivider()
                        }
                        if (hasSeekExtras) {
                            PhonePlaybackExtras(library, track, divider = true) { state.actions = null }
                        }
                        if (!phonePlayer) layoutAction()
                    }
                    VisualChoices(
                        library, phoneMenu = true,
                        fullVisual = if (custom != null && custom.item(PlayerField.Artwork) == null)
                            { style -> frame.fullVisual = style } else null
                    ) { state.actions = null; state.expanded = true; frame.playerQueue = false }
                    MenuSectionCard {
                        Box(Modifier.padding(horizontal = 10.dp, vertical = 2.dp)) {
                            ScreenSetting(library.preferences, false)
                        }
                    }
                }
                // Transitions / Song fades
                if (library.preferences.hasListener && track.id.isNotBlank() && track.id.length <= 256) {
                    MenuSectionCard {
                        Box(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                            SongFadeControls(library, track.id, false)
                        }
                    }
                }
            },
            edit = layoutAction,
            collapse = if (phonePlayer) ({ state.actions = null; frame.collapsePlayer() }) else null
        )
    } else AlertDialog(
        onDismissRequest = close,
        title = { Text(track.title, maxLines = 2) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                details()
                playerDiscovery()
                if (store != null) DownloadControl(store, listOf(track), single = true)
                playbackActions()
                libraryActions()
            }
        },
        confirmButton = {
            if (remoteQueue != null) RemoteDialogAction(LocalLanguage.current.active[InterfaceLabel.Close], remoteQueue.changed, close)
            else Key("Close", click = close)
        }
    )
}

@Composable
internal fun availableMixModes(library: LibraryPlayer, offlineOnly: Boolean): List<GuestDJMode> {
    val sound by library.soundMixesAvailable.collectAsState()
    LaunchedEffect(library, offlineOnly) { if (!offlineOnly) library.checkSoundMixes() }
    return GuestDJMode.entries.filter { mode ->
        !mode.serverOnly || (!offlineOnly && sound == true && (mode != GuestDJMode.Scout || library.scoutAvailable))
    }
}

@Composable
internal fun GuestDJCard(library: LibraryPlayer, offlineOnly: Boolean) {
    val activeMode by library.guestDJ.collectAsState()
    val language = LocalLanguage.current.active
    val jam by library.listeningAlong.collectAsState()
    val downloads = library.downloads?.status?.collectAsState()?.value
    val empty = downloads?.ready == true && downloads.songs.isEmpty()
    val status = language[if (jam != null) InterfaceLabel.QueueMixJam else InterfaceLabel.QueueMixHint]
    MenuSectionCard {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(20.dp), tint = lime)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    language[InterfaceLabel.QueueMixTitle],
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = lettering
                )
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    color = muted
                )
            }
        }
        MenuRowDivider()
        val modes = availableMixModes(library, offlineOnly)
        modes.forEachIndexed { index, mode ->
            val available = !offlineOnly || !mode.requiresNetwork
            val selected = mode == activeMode
            val subtitle = when {
                selected && !available -> language[InterfaceLabel.QueueMixLocal]
                !available -> language[InterfaceLabel.QueueMixConnected]
                mode == GuestDJMode.OfflineLocal && empty -> language[InterfaceLabel.QueueMixEmpty]
                else -> mode.description(language)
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
                    painterResource(mode.queueIcon()),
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
                        mode.label(language),
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = when {
                            selected -> lime
                            available -> lettering
                            else -> muted
                        }
                    )
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = muted
                    )
                }
                if (selected) {
                    Icon(
                        painterResource(R.drawable.oh_check),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = lime
                    )
                }
            }
            if (index < modes.lastIndex) MenuRowDivider()
        }
    }
}
