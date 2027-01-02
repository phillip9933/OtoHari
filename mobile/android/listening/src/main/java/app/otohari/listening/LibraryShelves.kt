package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*

// Opening an album creates a new BrowseSource. The previous page retains the
// listener's explicit collection selection, including when paging between albums.
private val LibraryFrame.serverAlbum: Boolean
    get() = state.history.lastOrNull()?.source?.albumView == AlbumView.Server &&
        state.account.libraryAccess?.restricted == false

@Composable
internal fun ColumnScope.LibraryBrowseBody(frame: LibraryFrame, shelves: Boolean) {
    val state = frame.state
    val account = state.account
    val home = state.home
    val library = state.library
    val television = state.television
    val signOut = state.signOut
    val store = state.store
    val source = state.source
    val tab = frame.tab
    val detail = frame.detail
    val searchingFiles = state.fileSearch
    if (frame.phoneOffline && frame.downloadTools) PhoneDownloadTools(frame)

    if (searchingFiles != null || frame.onBoard || frame.downloadedHome) key(searchingFiles, frame.downloadedHome) {
        LibraryBoard(
            account, home, library, television, searchingFiles ?: if (frame.downloadedHome) state.downloadedBoard else state.board,
            queue = frame.queue, now = frame.now,
            showAllHome = if (searchingFiles != null || !frame.downloadedHome) null else ({ state.savedHome = false; state.retry++ }),
            searchDownloads = { state.openFiles() }, closeSearch = { state.fileSearch = null },
            edit = { state.editing = true }, manage = { state.managingSections = true }, filtered = state::browseSection,
            browse = { if (!television && it == Destination.Queue) state.quickQueue = true else frame.go(it) },
            open = { pin, pins -> frame.go(tab, pin, neighbors = pins) },
            more = { state.actions = it }, chooseTracks = { state.selection = it }, year = { state.recap = 0 },
            mixes = { state.builder = it },
            queues = if (frame.queueStore != null) ({ state.libraryQueueFilter = it }) else null,
            listen = frame::lookupListen, expired = signOut
        )
    } else if (!frame.phoneOffline && (!frame.categoryMode || frame.categoryPanel == CategoryPanel.Search) &&
        home.searches.showHints(source, state.search)
    ) {
        SearchHints(account, home, source, state.search, frame.foreground && store?.online != false, clear = {
            home.clearSearches()
            state.restoreSearch = television
            if (state.search.isBlank() && source.query.isNotEmpty()) frame.submitSearch()
        }) { hint ->
            state.search = hint.term
            state.restoreSearch = television
            val scope = if (hint.destination == Destination.Artists) hint.scope else source.artistScope
            frame.submitSearch(
                scope, if (hint.destination == tab) source.rules else SmartRules(),
                hint.destination, rememberTerm = true
            )
        }
    } else if (source.isQueue) {
        Queue(
            library, frame.queue, frame.now, television, account, signOut, { state.tool = PlaylistTool.Add(it) },
            back = null, jamLayout = home.layout
        ) { frame.shuffling = null; state.actions = it }
    } else key(state.retry) {
        val custom = rememberFilteredRows(account, home, library, true, television, source.isHome, state.board.revision + frame.boardRefresh, signOut)
        val positions = if (source.isHome) home.filters.onBoard(true).groupBy { row ->
            frame.requested.take(row.home!!.after).count { it in frame.visible }
        } else emptyMap()
        val editingList = frame.document?.takeIf { frame.playlistEdits.editing && it.canEdit }
        val moves = if (editingList != null && editingList.entries.size > 1) remember(state.scroll, editingList) {
            // Only the playlist title precedes the rows in edit mode.
            RowMoves(state.scroll, 1, editingList.entries.indices) { from, to ->
                frame.playlistEdits.submit(editingList, PlaylistChange.Move(editingList.entries[from].id, to))
            }
        } else null
        if (editingList != null) {
            BackHandler { frame.playlistEdits.editing = false }
            PlaylistEditBar(moves != null) { frame.playlistEdits.editing = false }
        }
        val alphabet = frame.categoryMode && source.section == null && source.destination != Destination.Added &&
            !frame.refreshing && state.ready &&
            AlphabetJump.enabled(source.librarySort, frame.picks.size + frame.tracks.size)
        val browseLanguage = LocalLanguage.current.active
        val recentDisplay = if (source.isHome && state.layout.recent) {
            home.displays[ShelfDisplay.RECENT]?.let { frame.adaptive.adaptShelfDisplay(it) }
        } else null
        val previewRecent = recentDisplay != null && ShelfDisplay.RECENT !in state.opened

        BrowseViewport(!television && (source.isHome || frame.discover), frame.refreshing || frame.loadingShelves, frame::refreshBoard) {
            LazyColumn(
                Modifier.fillMaxSize().padding(end = if (alphabet) 32.dp else 0.dp)
                    .then(moves?.surface() ?: Modifier),
                state = state.scroll,
                contentPadding = PaddingValues(bottom = LocalDockInset.current)
            ) {
                if (editingList != null) {
                    item { PhonePlaylistTitle(account, home, editingList.pin) }
                    itemsIndexed(editingList.entries, key = { _, row -> row.id }) { index, row ->
                        PlaylistEditRow(row, index, frame.playlistEdits, moves, state.page.page?.playlistOrder?.getOrNull(index) is PlaylistSlot.Missing)
                    }
                } else {
                    libraryBrowsePrefixItems(frame) { DiscoverLinksSection(frame) }
                    if (detail != null) {
                        libraryDetailHeaderItem(frame, detail)
                    }
                    if (source.isHome) {
                        libraryPinnedHomeSection(frame, shelves)
                    }
                    if (television && frame.selectable != null) item {
                        Key("Select music") { frame.shuffling = null; state.collections = frame.selectable }
                    }
                    val discoverEmptyFromShelves = libraryShelvesSection(frame, shelves, custom, positions, browseLanguage)
                    libraryStatusSection(frame, previewRecent, recentDisplay, discoverEmptyFromShelves)
                    if (previewRecent && frame.tracks.isNotEmpty()) {
                        shelfPreview(
                            account, home, recentDisplay, television,
                            frame.tracks.take(recentDisplay.capacity).map { Pick(it.pin(), "Recently added") },
                            songMenu = frame.shelfSongMenu
                        ) { index ->
                            frame.shuffling = null
                            library.play(frame.tracks, index, frame.more)
                        }
                    } else {
                        if (frame.phonePlaylist && frame.savedBatch.isEmpty()) item {
                            PhonePlaylistActions(
                                frame.tracks.size, frame.playlistRows.isNotEmpty(), state.page.next != null,
                                frame.playlist?.savedCount, frame.availability,
                                filter = { frame.availability = it; frame.shuffling = null; frame.shuffleError = null },
                                shuffleControl = frame.shuffleControl(null),
                                play = { frame.shuffling = null; library.play(frame.playlistRows, 0, frame.playlistNext) },
                                shuffle = { frame.shuffle(frame.playlistRows, source.takeIf { frame.playlistNext != null }) },
                                refresh = if (source.isSmartPlaylist && state.ready && !state.failed && !account.offlineOnly) frame::refreshBoard else null,
                                refreshing = frame.refreshing,
                                more = { frame.shuffling = null; state.batch = frame.playlistRows }
                            )
                        } else if (frame.categoryMode && frame.categoryOptions && frame.tracks.isNotEmpty()) item {
                            MenuAction(false, R.drawable.oh_ellipsis_vertical, "More") { frame.shuffling = null; state.batch = frame.tracks }
                        }
                        if (!(frame.artistOverview && !frame.showingSongs)) {
                            libraryTracksSection(frame, shelves)
                        }
                    }
                }
            }
            if (alphabet && frame.inline?.rows == null) key(source, state.retry) {
                AlphabetRail(
                    source.librarySort, frame.picks, frame.tracks, frame.categoryColumns,
                    state.scroll, state.page.next, frame.loadingMore, state.failed
                ) {
                    frame.loadingMore = true
                }
            }
        }
    }
}

@Composable
private fun DiscoverLinksSection(frame: LibraryFrame) {
    val state = frame.state
    val home = state.home
    val television = state.television
    val language = LocalLanguage.current.active
    val findGenre = state.ready && DiscoverBlock.Genres in home.discover.sections && frame.picks.none { it.pin.kind == Kind.Genre }
    val links = home.discover.shortcuts.filter { frame.showRequests || it != DiscoverBlock.Requests }
    val limit = if (findGenre) 3 else 4
    if (!television && links.size > limit) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                language[InterfaceLabel.BoardShortcuts], Modifier.weight(1f), color = lime,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold
            )
            TextButton({ state.allDiscoverLinks = !state.allDiscoverLinks }) {
                Text(language[if (state.allDiscoverLinks) InterfaceLabel.HomeShowLess else InterfaceLabel.HomeShowAll])
            }
        }
    }
    ShortcutGrid(television) {
        if (findGenre) {
            LibraryShortcut(television, language[InterfaceLabel.DiscoverFindGenre], R.drawable.oh_tags) { state.genreSearch = true }
        }
        val requestsAllowed = serverRequestsAllowed
        val visibleLinks = if (television || state.allDiscoverLinks) links else links.take(limit)
        for (action in visibleLinks) LibraryShortcut(television, home.discover.label(action, language), action.glyph) {
            state.openShortcut(action, requestsAllowed)
        }
    }
}

@Composable
private fun PhoneArtistContent(frame: LibraryFrame, pin: Pin) {
    val state = frame.state
    val account = state.account
    val home = state.home
    val library = state.library
    val store = state.store
    val tracks = frame.tracks
    val source = state.source

    PhoneArtistHeader(
        account, pin, home, source, state.page.owned?.partial == true, tracks.size, frame.shuffleControl(null),
        state.signOut, { frame.go(frame.tab, it) }, { artist -> state.initialArtist = artist; state.catalog = true },
        play = { frame.shuffling = null; library.play(tracks, 0, frame.more) },
        shuffle = { frame.shuffle(tracks, source.takeIf { frame.more != null }) },
        more = { frame.shuffling = null; state.batch = tracks },
        queue = { state.quickQueue = true },
        downloads = { dismiss ->
            if (store != null && tracks.isNotEmpty()) {
                DownloadControl(store, tracks, menu = true)
                val collection = DownloadCollection.from(pin)
                val policy = frame.offline?.index?.policy
                if (policy != null && collection != null && frame.offline?.busy != true) {
                    CollectionAction(policy, collection, menu = true) { dismiss(); state.downloadDraft = it }
                }
            }
        },
        change = frame::changeArtist
    )
    if (frame.artistOverview) {
        PhoneArtistOverview(
            account, source, state.layout, state.artistPersonal, state.artistRevision, frame.current?.id, state.signOut,
            open = { albumPin, neighbors -> frame.go(frame.tab, albumPin, neighbors = neighbors) },
            change = frame::changeArtist,
            play = { songs, index, next -> frame.shuffling = null; library.play(songs, index, next) },
            more = { frame.shuffling = null; state.actions = it }
        )
        if (tracks.isNotEmpty()) TextButton(onClick = { frame.showingSongs = !frame.showingSongs }) {
            Text(if (frame.showingSongs) "Hide all songs" else "All songs")
        }
    }
}

private fun LazyListScope.libraryBrowsePrefixItems(frame: LibraryFrame, discoverLinks: @Composable () -> Unit) {
    val state = frame.state
    val home = state.home
    val store = state.store
    val television = state.television
    val source = state.source
    val tab = frame.tab
    val detail = frame.detail
    val tracks = frame.tracks
    val boardLanguage = frame.boardLanguage

    if (frame.quickFilters) item(key = "track-filters") {
        PhoneTrackFilters(
            source.rules, favoritesPage = tab == Destination.Favorites,
            apply = { frame.submitSearch(rules = it, order = null) },
            edit = { state.filtering = true },
            saveSmart = source.devicePlaylist?.takeIf { source.hasLibraryFilters || source.query.isNotBlank() }?.let { draft ->
                { state.smartInitial = draft; state.smart = true }
            },
            addTracks = if (state.ready && !state.failed && !state.account.offlineOnly && state.page.next == null &&
                state.page.picks.isEmpty() && tracks.isNotEmpty() &&
                (source.hasLibraryFilters || source.query.isNotBlank())
            ) ({ state.tool = PlaylistTool.Add(tracks) }) else null
        ) {
            if (source.supportsAccountFilter && !source.hasLibraryFilters) {
                if (state.dnFilters == FilterSupport.Available) Key("DN smart filter") {
                    state.dnDraft = source.initialAccountRules
                }
                if (state.dnFilters == FilterSupport.Retry) Key("Retry DN filters") { state.dnFilters = FilterSupport.Checking }
            }
        }
    }
    if (!frame.categoryHeader && detail == null && source.returnHome && source.section == null &&
        (television || source.historyShelf == null)
    ) item {
        Key(boardLanguage[InterfaceLabel.PinBackHome], click = state::leaveSection)
        source.historyShelf?.let { Heading(state.layout.title(it, boardLanguage)) }
    }
    state.page.recentPlays?.let { data ->
        val anchor = "rows:" + (source.historyShelf ?: HomeShelf.Played).title
        listenRows(
            state.account, home, data, television, preview = null, anchor = anchor,
            restoreKey = state.restored?.takeIf { it.shelf == anchor }?.key,
            restored = { state.restored = null }, listen = frame::lookupListen
        )
    }
    if (!frame.categoryHeader && tab == Destination.Added && detail == null) item {
        if (!source.returnHome) Key(LocalLanguage.current.active[InterfaceLabel.PinBackLibrary]) { frame.go(Destination.Library) }
        Heading(LocalLanguage.current.active[InterfaceLabel.SavedAdded])
    }
    if (source.isHome) {
        val offer = home.yearOffer
        if (offer != null && offer.year > home.dismissedYear) item(key = "year") {
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MusicRow("Your Year " + offer.year, "${offer.plays} plays · ${offer.label}", true) { state.recap = offer.year }
                    Key("Dismiss") { home.dismissYear(offer.year) }
                }
            } else HomeTicket(offer.year, { state.recap = offer.year }, { home.dismissYear(offer.year) })
        }
    }
    frame.genreSuggestion?.let { suggestion ->
        item(key = "browse-genre") {
            val label = boardLanguage[InterfaceLabel.GenreSearchAction].replace("{term}", suggestion.title)
            LibraryShortcut(television, label, R.drawable.oh_tags) {
                frame.focus.clearFocus()
                state.guide = suggestion
            }
        }
    }
    if (!frame.phoneSearch && tab == Destination.All && detail == null && source.query.isNotBlank()) item {
        Key("Search beyond library") { state.catalog = true }
    }
    if (frame.discover) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(top = if (television) 0.dp else 2.dp, bottom = if (television) 0.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val language = LocalLanguage.current.active
                PageTitle(television, language[InterfaceLabel.Discover])
                Spacer(Modifier.weight(1f))
                if (television && state.ready) PageAction(
                    television,
                    language[if (frame.refreshing || frame.loadingShelves) InterfaceLabel.DiscoverRefresh else InterfaceLabel.Refresh],
                    R.drawable.oh_refresh_cw, frame::refreshBoard
                )
                if (television && home.canEdit) PageAction(true, language[InterfaceLabel.EditCommand], R.drawable.oh_pencil) { state.editing = true }
            }
            frame.discoverNotice?.let { Text(it, color = muted) }
            if (frame.mayOffer) frame.importStage?.let { stage ->
                HistoryBanner(stage, television, { state.historyOpen = true }, home::dismissImport)
            }
            if (television) discoverLinks()
        }
    }
    if (!frame.categoryHeader) source.section?.let { section ->
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Key(
                    if (source.returnHome) LocalLanguage.current.active[InterfaceLabel.PinBackHome]
                    else LocalLanguage.current.active[InterfaceLabel.PinBackLibrary],
                    click = state::leaveSection
                )
                Text(section.name, Modifier.weight(1f).padding(start = 8.dp), color = lime)
            }
            val policy = frame.offline?.index?.policy
            if (store != null && policy != null && frame.offline?.busy != true) {
                CollectionAction(policy, DownloadCollection.from(section)) { state.downloadDraft = it }
            }
        }
    }
    if (frame.canSaveFilter && (television || !source.filterable) && !frame.quickFilters &&
        (!frame.categoryMode && !frame.phoneSearch || frame.categoryPanel == CategoryPanel.Filters || frame.categoryPanel == CategoryPanel.Search)
    ) item {
        Key("Save filters as section") { state.sectionDraft = FilteredSection.from(source) }
    }
    if ((frame.savePlaylistOptions || frame.categoryPanel == CategoryPanel.Sort) && source.serverOrder != null) item {
        Text("Saved filters and playlists keep their own sort order.", style = MaterialTheme.typography.bodySmall)
    }
    if (frame.savePlaylistOptions && frame.saveAccountPlaylist != null) item {
        Key("Save as smart playlist") { state.smart = true }
    } else if (frame.savePlaylistOptions && source.filterable && source.account != null) item {
        Text(
            if (source.query.isNotEmpty()) "Clear the search to save these rules as a playlist."
            else if (source.albumView != AlbumView.Mine) "Switch to My library to save a smart playlist."
            else if (state.access != null) "Saving Favorites requires space for a Favorite rule and at most one level of groups."
            else "To save Favorites as a playlist, use Match all with up to 7 rules.",
            color = muted
        )
    }
    if (frame.savePlaylistOptions) source.devicePlaylist?.let { draft ->
        item { Key("Save as smart playlist") { state.smartInitial = draft; state.smart = true } }
    }
    if (frame.playlistBrowser) {
        val browser = state.folders
        browser.notice?.let { note ->
            item { Row(verticalAlignment = Alignment.CenterVertically) {
                Text(note, Modifier.weight(1f), color = muted)
                TextButton({ browser.notice = null }) { Text("Close") }
            } }
        }
        if (browser.loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (browser.scoped && !browser.loading && state.playlistFilter == null && state.source.query.isEmpty()) {
            itemsIndexed(browser.children, key = { _, folder -> "playlist-folder:" + folder.id }) { _, folder ->
                PlaylistFolderRow(folder.name, { browser.select(folder.id) },
                    { browser.sheet = FolderAction.Manage(folder) })
            }
        }
    }
    if ((tab == Destination.Playlists || tab == Destination.All) && detail == null) item {
        if (!frame.playlistBrowser && !frame.phoneSearch) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (tab == Destination.Playlists) Key("New playlist") {
                if (television) state.tool = PlaylistTool.Create else state.newPlaylist = true
            }
            if (television) Key("Smart playlists") { state.smart = true }
            Key("Mix Builder") { state.builder = MixSource.Library }
        }
        if (frame.playlistBrowser && !state.folders.loading && frame.playlistSelection.isEmpty()) {
            if (state.folders.scoped && source.query.isEmpty() && state.playlistFilter == null) {
                if (state.folders.children.isEmpty()) Text("This folder is empty. Select playlists and choose Move to folder.", color = muted)
            } else if (frame.picks.isNotEmpty()) Text("No playlists match this filter.", color = muted)
        }
        if (state.page.playlistsIncomplete) {
            Text("Some playlists couldn’t load.", color = muted)
            Key("Retry playlists") { state.retry++ }
        }
    }
}

private val LibraryFrame.phoneTrackCollection: Boolean
    get() = !state.television && when (detail?.kind) {
        Kind.Genre, Kind.Similar, Kind.CustomMix -> true
        else -> false
    }

@Composable
private fun TrackCollectionHeader(frame: LibraryFrame, pin: Pin) {
    val language = LocalLanguage.current.active
    val state = frame.state
    SubpageHeader(
        title = pin.title, eyebrow = pin.label(language),
        subtitle = if (pin.detail.isBlank()) null else pin.caption(language),
        backLabel = language[InterfaceLabel.Back], back = state::backToList
    ) {
        PinButton(pin, state.home) { label, click ->
            AlbumIcon(label, R.drawable.oh_pin, active = pin in state.home.layout, click = click)
        }
        if (pin.kind == Kind.Genre && (frame.tracks.isNotEmpty() || pin.libraryRadio != null || genreGuide(pin.id) != null)) {
            AlbumIcon(language[InterfaceLabel.More], R.drawable.oh_ellipsis_vertical, raised = false) {
                frame.shuffling = null
                state.batch = frame.tracks
            }
        }
    }
}

private fun LazyListScope.libraryDetailHeaderItem(frame: LibraryFrame, pin: Pin) {
    val state = frame.state
    val account = state.account
    val home = state.home
    val library = state.library
    val store = state.store
    val television = state.television
    val source = state.source
    val tab = frame.tab
    val tracks = frame.tracks
    val boardLanguage = frame.boardLanguage

    item {
        if (frame.phonePlaylist || frame.phoneDaily || frame.phoneRadio) {
            PhonePlaylistTitle(
                account, home,
                frame.document?.pin ?: if ((frame.phoneDaily || frame.phoneRadio) && store != null && state.ready && !state.failed)
                    pin.remembering(tracks) else pin,
                when {
                    state.history.lastOrNull()?.fromSmart == true -> LocalLanguage.current.active[InterfaceLabel.PinBackSmart]
                    frame.fromSearch -> LocalLanguage.current.active[InterfaceLabel.PinBackSearch]
                    tab == Destination.Home -> LocalLanguage.current.active[InterfaceLabel.PinBackHome]
                    tab == Destination.Playlists -> LocalLanguage.current.active[InterfaceLabel.PinBackPlaylists]
                    frame.phoneDaily && tab == Destination.Discover -> LocalLanguage.current.active[InterfaceLabel.PinBackDiscover]
                    else -> LocalLanguage.current.active[InterfaceLabel.Back]
                },
                state::backToList, frame.daily,
                rename = if (frame.document?.canRename == true) ({ frame.playlistEdits.rename = true }) else null,
                artwork = if (frame.phonePlaylist && frame.savedBatch.isEmpty()) ({ LibraryCoverAction(frame, pin, pencil = true) }) else null
            )
        } else if (frame.phoneTrackCollection) {
            TrackCollectionHeader(frame, pin)
        } else if (!frame.phoneAlbum && !frame.phoneArtist) Row(verticalAlignment = Alignment.CenterVertically) {
            Key("Back", click = state::backToList)
            Text(pin.title, Modifier.weight(1f).padding(start = 10.dp), color = lime, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val candidate = if (store != null && state.ready && !state.failed) pin.remembering(tracks) else pin
            PinButton(candidate, home) { label, click -> Key(label, click = click) }
        }
        if (!frame.phonePlaylist && !frame.phoneTrackCollection) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (pin.hasCoverEditor) {
                CollectionCover(account, home.gallery.art(pin.key).parts, Modifier.size(48.dp), pin = pin)
                LibraryCoverAction(frame, pin)
            }
            if (pin.kind != Kind.Artist && pin.kind != Kind.Album) pin.libraryRadio?.let { station ->
                Key(if (pin.kind == Kind.Genre) boardLanguage[InterfaceLabel.ExploreGenreRadio] else "${pin.kind.name} radio") {
                    frame.go(tab, station)
                }
            }
            if (pin.kind == Kind.Genre) genreGuide(pin.id)?.let { target ->
                Key(boardLanguage[InterfaceLabel.ExploreGenre]) { state.guide = target }
            }
            if (pin.hasCoverEditor) Key("Manage playlist") { state.managePlaylist(pin) }
            if (television) WebDetail(account.webPage(pin), "Open in web app", television = true)
            if (source.isSmartPlaylist && state.ready && !state.failed && !account.offlineOnly) {
                val refreshLabel = boardLanguage[if (frame.refreshing) InterfaceLabel.DiscoverRefresh else InterfaceLabel.HomeRefreshMatches]
                Key(refreshLabel, click = frame::refreshBoard)
            }
        }
        // A full list can take many pages. Don't replace the rows under the remote on every play.
        if (source.isSmartPlaylist && state.ready && !state.failed && !frame.refreshing && !account.offlineOnly) {
            val depends = pin.kind == Kind.Smart ||
                state.layout.smart.firstOrNull { it.pin.key == pin.key }?.rules?.usesPlayHistory == true
            val notice = frame.refreshNotice ?: InterfaceLabel.HomeHistoryChange.takeIf { depends && frame.smartRead != frame.recorded }
            if (notice != null) Text(boardLanguage[notice], color = muted)
        }
        if (!television && !frame.phonePlaylist && store != null && pin.kind in listOf(Kind.Playlist, Kind.Smart, Kind.LocalSmart)) {
            home.storageKey?.let { PlaylistShortcutButton(it, pin) }
        }
        frame.sequence?.let { sequence ->
            val moreLabel = if (frame.pageFailed) "Retry loading more" else "Load more"
            val loadNext = { frame.pageFailed = false; frame.pageRetry = true }
            if (television && (sequence.size > 1 || frame.continuation != null)) {
                DetailControls(sequence, state.refocus, { step -> state.advance(step) }, frame.pending != null, moreLabel, loadNext) {
                    state.refocus = 0
                }
            } else if (frame.continuation != null && sequence.next == null) {
                if (frame.pending != null) Text("Loading more…", color = muted)
                else Key(moreLabel, click = loadNext)
            }
        }
        @Composable fun inlineMembership() {
            if (!frame.album.profileLoaded || account.offlineOnly) return
            val access = state.access ?: return
            val place = frame.album.profile?.place
            if (!frame.phoneAlbum || place != AlbumPlace.Yours) {
                AlbumMembership(account, access, pin, place, state.signOut, state::libraryChanged)
            }
        }
        if (frame.phoneAlbum) {
            val partial = !frame.serverAlbum && frame.album.profile?.mineTrackCount != null
            val songs = frame.displayedAlbum.albumPlayback(partial, frame.serverAlbum)
            val next = frame.albumNext?.forAlbum(partial || songs.size != frame.displayedAlbum.size)
            PhoneAlbumHeader(
                account, pin, frame.album, tracks, songs.size, state.page.next != null,
                sort = { frame.album.order = it; frame.shuffling = null; frame.shuffleError = null },
                savedCount = frame.albumRows?.savedCount, availability = frame.availability,
                filter = { frame.availability = it; frame.shuffling = null; frame.shuffleError = null },
                shuffleControl = frame.shuffleControl(null), back = state::backToList,
                download = if (store == null || tracks.isEmpty()) null else ({
                    if (frame.offline?.ready == true && !frame.offline.busy && !store.offlineOnly && state.page.next != null)
                        store.savePagedAlbum(pin, tracks)
                    else if (frame.offline?.ready == true && !frame.offline.busy && !store.offlineOnly && frame.albumRows?.savedCount != tracks.size)
                        store.save(tracks)
                    else state.batch = songs
                }),
                versions = { state.editions = true }, open = { frame.go(tab, it) },
                play = { frame.shuffling = null; library.play(songs, 0, next) },
                shuffle = { frame.shuffle(songs, source.takeIf { next?.ownedAlbumOnly == false && !it.isHome }) },
                more = { frame.shuffling = null; state.batch = songs },
                artwork = state.albumTurn.artwork(pin, state.retry),
                membership = { inlineMembership() }
            )
        } else if (pin.kind == Kind.Album) {
            inlineMembership()
            AlbumHeader(
                account, pin, frame.album, frame.showRatings, tracks, state.page.next != null, television,
                { state.editions = true }, { state.albumTransfers = it }
            ) { frame.go(tab, it) }
        }
        if (pin.kind == Kind.Album) {
            val ring = if (store != null) albumDownloadRingState(frame.offline, pin.id, tracks) else null
            val badge = formatCodecBadge(tracks, compact = false)
            if (ring != null || badge != null) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    horizontalArrangement = if (frame.phoneAlbum) Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally) else Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (ring != null) DownloadProgressRing(ring, size = 22.dp)
                    if (badge != null) CodecBadgePill(badge)
                }
            }
        }
        if (frame.phoneArtist) PhoneArtistContent(frame, pin)
        else if (pin.kind == Kind.Artist) {
            ArtistHeader(
                account, pin, source.artistSection, source.release, state.page.owned?.partial == true,
                television, state.signOut, { frame.go(tab, it) },
                { artist -> state.initialArtist = artist; state.catalog = true }, frame::changeArtist
            )
        }
        if (pin.kind == Kind.Artist && store != null) {
            val artistRing = artistDownloadRingState(frame.offline, pin.id, pin.title, tracks)
            if (artistRing != null) {
                Row(
                    modifier = Modifier.padding(bottom = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    DownloadProgressRing(artistRing, size = 20.dp)
                    Text(
                        when {
                            artistRing.complete -> "Saved offline"
                            artistRing.active -> "Downloading ${(artistRing.fraction * 100).toInt()}%"
                            else -> "Partially downloaded"
                        },
                        color = muted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
        if (pin.kind == Kind.Radio && state.ready && !state.failed) {
            val startStation: () -> Unit = {
                frame.shuffling = null
                library.startStation(Station(pin), tracks)
                state.expanded = true
            }
            val newMix: () -> Unit = {
                if (!frame.refreshing) {
                    if (tracks.isNotEmpty()) home.rememberBatch(pin, tracks)
                    frame.refreshBoard()
                }
            }
            if (!frame.phoneRadio) Text(pin.caption(boardLanguage), color = muted)
            if (frame.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            frame.refreshNotice?.let { Text(boardLanguage[it], color = muted) }
            if (frame.phoneRadio) PhoneRadioControls(
                tracks.size, frame.shuffleControl(null), startStation, newMix,
                play = { frame.shuffling = null; library.play(tracks, 0, frame.more) },
                shuffle = { frame.shuffle(tracks, source.takeIf { frame.more != null }) },
                more = { frame.shuffling = null; state.batch = tracks }
            ) else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (tracks.isNotEmpty()) Key(boardLanguage[InterfaceLabel.ExploreStationStart], click = startStation)
                    Key(boardLanguage[InterfaceLabel.MixRadioNew], click = newMix)
                }
                Text(boardLanguage[if (tracks.isEmpty()) InterfaceLabel.ExploreStationEmpty else InterfaceLabel.RadioInfo], color = muted)
            }
        }
    }
}

private fun LazyListScope.libraryPinnedHomeSection(frame: LibraryFrame, shelves: Boolean) {
    val state = frame.state
    val account = state.account
    val home = state.home
    val library = state.library
    val store = state.store
    val television = state.television
    val layout = state.layout
    val boardLanguage = frame.boardLanguage

    val id = ShelfDisplay.PINS
    val display = home.displays[id]?.let { frame.adaptive.adaptShelfDisplay(it) }
    val pins = layout.pins.map { Pick(it, "Pinned") }
    val folderPins = if (!television && state.folders.available && state.savedHome != true) home.folderPins else emptyMap()
    val restorePin = state.restored?.takeIf { it.shelf == "pins" }?.key
    fun browsePin(pin: Pin, batch: List<Track>? = null) {
        val preview = display?.takeIf { id !in state.opened }
        val shown = if (preview == null) layout.pins else layout.pins.take(preview.capacity)
        frame.go(frame.tab, pin, "pins", neighbors = shown, columns = preview?.width ?: if (television) 0 else 1)
        // The station may give a different result on the next request.
        if (batch != null && state.source.detail == pin) {
            state.page = BrowsePage(TrackPage(batch, null))
            state.ready = true
            state.restoredRevision = state.retry
        }
    }
    fun activate(pin: Pin) {
        frame.pinPlayback = null
        frame.shuffling = null
        // A release group or artist MBID belongs to Discover, never a library detail request.
        if (pin.catalogOnly) {
            pin.catalogAlbum?.let { state.inlineCatalogAlbum = it }
            pin.catalogArtist?.let { state.initialArtist = it; state.catalog = true }
            return
        }
        val plan = layout.playbackPlan(pin)
        if (state.pinsVisible(frame.foreground) && plan != null && store?.online != false && library.listeningAlong.value == null) {
            frame.pinPlayback = PinPlayback(plan, library.requestPlay())
        } else pin.directTrack?.let { library.play(listOf(it), 0) } ?: browsePin(pin)
    }
    item(key = "home-editor") {
        if (television || (!home.canEdit && state.ready)) FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (television) {
                if (display != null && pins.isNotEmpty()) {
                    SectionKey(LocalLanguage.current.active[InterfaceLabel.HomePinned], id in state.opened) { state.toggleSection(id) }
                } else Heading(LocalLanguage.current.active[InterfaceLabel.HomePinned])
            }
            if (television && state.ready && home.canEdit &&
                (frame.requested.isNotEmpty() || layout.recent || home.filters.onBoard(true).isNotEmpty() || frame.pinCovers != null)
            ) {
                PageAction(
                    television,
                    LocalLanguage.current.active[if (frame.refreshing || frame.loadingShelves || frame.loadingMore) InterfaceLabel.DiscoverRefresh else InterfaceLabel.Refresh],
                    R.drawable.oh_refresh_cw, frame::refreshBoard
                )
            }
            if (television && store != null) PageAction(television, "Downloaded only", R.drawable.oh_download) {
                state.downloadedBoard.reset()
                state.savedHome = true
                state.retry++
            }
            if (television && home.canEdit) {
                val focus = remember { FocusRequester() }
                val canArrange = television && home.canPin && pins.isNotEmpty()
                Box(if (!canArrange) Modifier.focusRequester(focus) else Modifier) {
                    PageAction(television, LocalLanguage.current.active[InterfaceLabel.SavedEditHome], R.drawable.oh_pencil) {
                        state.editing = true
                    }
                }
                if (canArrange) Box(Modifier.focusRequester(focus)) {
                    Key(LocalLanguage.current.active[InterfaceLabel.PinArrange]) { state.arrangingPins = true; state.editing = true }
                }
                if (state.returnToPins) LaunchedEffect(canArrange) {
                    withFrameNanos { }
                    focus.requestFocus()
                    state.returnToPins = false
                }
            } else if (!home.canEdit && state.ready) Key(LocalLanguage.current.active[InterfaceLabel.PinRetry]) { state.retry++ }
        }
        frame.refreshNotice?.let { Text(boardLanguage[it], color = muted) }
        if (frame.shelfUpdates && (state.extras.homeBuild != null || state.extras.discoverBuild != null)) {
            Text(LocalLanguage.current.active[InterfaceLabel.PinUpdating], color = muted)
        }
        if (home.canEdit && !home.canPin) Text(LocalLanguage.current.active[InterfaceLabel.PinUnavailable], color = muted)
        else if (pins.isEmpty() && folderPins.isEmpty() && (television || frame.requested.isEmpty() && !layout.recent && home.filters.onBoard(true).isEmpty())) {
            Text(LocalLanguage.current.active[InterfaceLabel.PinHint], color = muted)
        }
        if (!television && (pins.isNotEmpty() || folderPins.isNotEmpty())) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    if (display != null) PhoneSection(LocalLanguage.current.active[InterfaceLabel.HomePinned], id in state.opened) {
                        state.toggleSection(id)
                    } else Heading(LocalLanguage.current.active[InterfaceLabel.HomePinned])
                }
                if (home.canPin && pins.isNotEmpty()) TextButton({ state.arrangingPins = true; state.editing = true }) {
                    Icon(painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(LocalLanguage.current.active[InterfaceLabel.PinArrange])
                }
            }
        }
        frame.pinPlayback?.let { result ->
            val language = LocalLanguage.current.active
            val pin = result.plan.pin
            val pending = result.message == InterfaceLabel.PinPreparing
            val songs = result.songs
            if (songs != null) {
                PinBatchActions(pin.title, television, { browsePin(pin, songs) }, { frame.pinPlayback = null })
            } else {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    result.message?.let {
                        Text(language[it].replace("{title}", pin.title), Modifier.align(Alignment.CenterVertically))
                    }
                    Key(language[if (pending) InterfaceLabel.Cancel else InterfaceLabel.Close]) { frame.pinPlayback = null }
                }
            }
        }
    }
    itemsIndexed(folderPins.entries.toList(), key = { _, pin -> "home-folder:" + pin.key }) { _, pin ->
        PlaylistFolderRow(pin.value, {
            frame.go(Destination.Playlists)
            state.folders.openPin(pin.key)
        }, { home.pinFolder(pin.key, null) }, pinned = true)
    }
    if (display != null && id !in state.opened) {
        shelfPreview(
            account, home, display, television, pins, shelf = "pins", restoreKey = restorePin,
            songMenu = frame.shelfSongMenu, restored = { state.restored = null }
        ) { activate(pins[it].pin) }
    } else if (shelves && pins.isNotEmpty()) item {
        TelevisionShelf(
            account, pins, home, showPin = false, restoreKey = restorePin, songMenu = frame.shelfSongMenu,
            onRestored = { state.restored = null }
        ) { _, pin -> activate(pin) }
    } else itemsIndexed(layout.pins, key = { i, _ -> lineKey("pins", i) }) { _, pin ->
        val ring = if (store != null) collectionDownloadRingState(frame.offline, pin) else null
        Row(verticalAlignment = Alignment.CenterVertically) {
            when (pin.kind) {
                Kind.CatalogAlbum, Kind.CatalogArtist -> Cover(account, "", Modifier.size(48.dp), tile = pin.catalogTile)
                Kind.Artist -> Box(Modifier.size(48.dp)) {
                    Cover(account, pin.id, Modifier.fillMaxSize(), artist = pin)
                    if (ring != null) DownloadProgressRing(ring, Modifier.align(Alignment.BottomEnd), size = 18.dp)
                }
                Kind.Album -> Box(Modifier.size(48.dp)) {
                    Cover(account, pin.id, Modifier.fillMaxSize())
                    if (ring != null) DownloadProgressRing(ring, Modifier.align(Alignment.BottomEnd), size = 18.dp)
                }
                Kind.Track -> Cover(account, pin.track(), Modifier.size(48.dp))
                else -> CollectionCover(account, home.gallery.art(pin.key).parts, Modifier.size(48.dp), pin = pin)
            }
            MusicRow(pin.title, pin.caption(LocalLanguage.current.active, includeKind = true), false) {
                activate(pin)
            }
        }
    }
}

private fun LazyListScope.libraryShelvesSection(
    frame: LibraryFrame,
    shelves: Boolean,
    custom: FilteredRows,
    positions: Map<Int, List<FilteredSection>>,
    browseLanguage: AppLanguage,
): Boolean {
    val state = frame.state
    val account = state.account
    val home = state.home
    val library = state.library
    val store = state.store
    val television = state.television
    val source = state.source
    val tab = frame.tab
    val picks = frame.picks
    val requested = frame.requested
    val loadedShelves = state.loadedShelves
    val extras = state.extras
    val visible = frame.visible
    val playlistShelves = frame.playlistShelves

    val groups = if (frame.discover) emptyMap() else if (playlistShelves != null) playlistShelves.groups else picks.groupBy { it.shelf }
    val discoverRows = if (frame.discover) home.discover.rows(
        picks, state.page.guides, if (requested == loadedShelves) extras else HomePicks(), phone = !television
    ).associateBy { it.id } else emptyMap()
    val names = when {
        frame.discover -> discoverRows.keys
        source.isHome -> visible.map { it.title }
        else -> groups.keys
    }
    fun filteredAt(position: Int) {
        custom.show(this, positions[position], state.restored?.shelf, state.restored?.key, { state.restored = null }, state::browseSection, frame.shelfSongMenu) { key, pin, neighbors, width ->
            frame.go(tab, pin, key, neighbors = neighbors, columns = width)
        }
    }
    for ((position, rowID) in names.withIndex()) {
        if (source.isHome) filteredAt(position)
        val row = discoverRows[rowID]
        // Use the original group for data and focus. Headings can be renamed or duplicated.
        val all = row?.rows ?: groups[rowID].orEmpty()
        val shelf = visible.firstOrNull { it.title == rowID }
        val customName = shelf?.let { state.layout.titles[it] }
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
            discoveryDisplay(television) else null)?.let { frame.adaptive.adaptShelfDisplay(it) }
        if (row?.block == DiscoverBlock.Genres) {
            if (television) item {
                Key(LocalLanguage.current.active[InterfaceLabel.DiscoverFindGenre]) { state.genreSearch = true }
            } else {
                item(key = "heading:rows:$rowID") {
                    GenreSection(name, all, showShortcuts = display == null, find = { state.genreSearch = true }) {
                        state.guide = it
                    }
                }
                // A custom preview still uses the listener's grid, list or heading-only setting.
                if (display != null && display.preview) {
                    shelfPreview(account, home, display, false, all, shelf = "rows:$rowID") {
                        frame.choose(it, "rows:$rowID", all.take(display.capacity), display.width)
                    }
                }
                continue
            }
        }
        val shortcut = shelf?.shortcut
        if (shortcut != null) {
            item(key = "shortcut:" + shortcut.key) {
                val requestsAllowed = serverRequestsAllowed
                if (television) Key("$name  ›") { state.openShortcut(shortcut, requestsAllowed) }
                else PhoneSection(name) { state.openShortcut(shortcut, requestsAllowed) }
            }
            continue
        }
        val historyPage = shelf?.let(extras::historyFor)
        if (requested == loadedShelves && display?.preview != false && shelf != null &&
            historyPage != null && historyPage.listens.isNotEmpty()
        ) {
            listenShelf(
                account, home, historyPage, television, display, shelf.key in state.opened, shelf,
                restoreKey = state.restored?.takeIf { it.shelf == "rows:$rowID" }?.key,
                restored = { state.restored = null },
                toggle = { state.toggleSection(shelf.key) }, listen = frame::lookupListen
            )
            continue
        }
        val feature = row?.block?.preview ?: shelf?.takeIf { it.discovery }
        if (feature != null || single != null) {
            val styleForCards = frame.adaptive.adaptShelfDisplay(display ?: discoveryDisplay(television))
            val heading = customName ?: feature?.titleFor(styleForCards.period, browseLanguage) ?: name
            val data = single?.preview(styleForCards.capacity)
                ?: if (requested == loadedShelves && frame.periods[feature] == state.loadedPeriods[feature]) extras.previews[feature] else null
            val anchor = "rows:$rowID"
            val headingID = "heading:$anchor"
            item(key = headingID) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val show = {
                        if (television) state.restored = ReturnPage(source, state.page, state.scroll, headingID, "", null)
                        if (single != null) state.guide = single
                        if (feature == HomeShelf.Told) state.choices = ""
                        if (feature == HomeShelf.Groups) state.taste = true
                        feature?.weekly?.let { state.weekly = it }
                        feature?.explore?.let { state.chartStart = it; state.chartPeriod = styleForCards.period; state.exploring = true }
                        Unit
                    }
                    if (television) {
                        DiscoveryHeading(heading, state.restored?.shelf == headingID, { state.restored = null }, show)
                    } else PhoneSection(heading, click = show)
                }
                if (display?.preview != false && data != null) {
                    val build = data.weeklyRefresh
                    val notice = if (build != null) frame.weeklyNotice else null
                    if (notice == InterfaceLabel.ShowNewPicks) {
                        val update = { frame.reloadShelves(listOf(HomeShelf.Week)) }
                        if (television) Key(browseLanguage[notice], click = update)
                        else TextButton(onClick = update) { Text(browseLanguage[notice], color = lime) }
                    } else {
                        val summary = notice?.let { browseLanguage[it] } ?: data.summary(LocalLanguage.current.active)
                        if (summary.isNotBlank()) Text(summary, color = muted)
                        else if (data.cards.isEmpty()) Text(browseLanguage[InterfaceLabel.EmptyGuide], color = muted)
                    }
                    if (build != null && notice == null) WatchWeeklySet(
                        account, build,
                        state.boardVisible() && !frame.loadingShelves && !frame.refreshing && store?.online != false, state.signOut
                    ) { fresh ->
                        if (state.extras.previews[HomeShelf.Week]?.weeklyRefresh === build && !frame.loadingShelves) {
                            when {
                                fresh == null -> frame.weeklyNotice = InterfaceLabel.DiscoverStillUpdating
                                data.cards.isNotEmpty() -> frame.weeklyNotice = InterfaceLabel.ShowNewPicks
                                else -> state.extras = state.extras.replacingWeek(build, fresh)
                            }
                        }
                    }
                }
            }
            if (data != null && styleForCards.preview) {
                shelfPreview(
                    account, home, styleForCards, television, emptyList(),
                    restoreKey = state.restored?.takeIf { it.shelf == anchor }?.key, restored = { state.restored = null },
                    cards = data.cards, foreground = frame.foreground, shelf = anchor,
                    refreshingCards = frame.loadingShelves,
                    preview = if (account.offlineOnly || store?.online == false) null else { item, album ->
                        SampleButton(item, library, television, state.signOut, headphones = true, weekly = album)
                    }
                ) { index ->
                    val card = data.cards[index]
                    if (television) state.restored = ReturnPage(source, state.page, state.scroll, anchor, card.returnKey(index), null)
                    if (feature == HomeShelf.Told) state.choices = card.preference.orEmpty()
                    if (feature == HomeShelf.Groups) { state.groupFirst = card.preference; state.taste = true }
                    state.selectedPick = card.weekly
                    state.weekly = feature?.weekly
                    val entry = card.guide?.items?.singleOrNull()
                    val direct = entry?.local
                    if (!television && direct != null && !entry.canPlay && entry.recommendation == null)
                        frame.go(tab, direct, shelf = anchor)
                    else state.guide = card.guide
                }
            }
            continue
        }
        val hasMore = shelf != null && extras.continuation(shelf) != null
        val songSection = shelf != null && all.firstOrNull()?.pin?.kind == Kind.Track
        val linked = shelf?.headingSource(source.artistScope, preview = display?.preview != false && all.isNotEmpty())
        val controls = id != null && (linked != null || display != null || hasMore || songSection || shelf != null && all.size > ShelfDisplay.STANDARD)
        val rows = if (shelf != null && controls && id !in state.opened && display == null) shelf.standardPreview(all) else all
        if (controls) {
            if (linked != null) {
                item(key = shelf.anchor) {
                    val requester = remember { FocusRequester() }
                    Box(Modifier.focusRequester(requester)) {
                        if (television) Key("$name  ›") { state.browseList(linked, shelf.anchor) }
                        else PhoneSection(if (shelf == HomeShelf.Added && customName == null) LocalLanguage.current.active[InterfaceLabel.SavedAdded] else name) {
                            state.browseList(linked, shelf.anchor)
                        }
                    }
                    if (state.restored?.shelf == shelf.anchor) LaunchedEffect(state.restored) {
                        if (television) {
                            withFrameNanos { }
                            requester.requestFocus()
                        }
                        state.restored = null
                    }
                }
                if (display?.preview == false) continue
                if (all.isEmpty() && cards.isEmpty()) {
                    if (!frame.loadingShelves && requested == loadedShelves && frame.headings == state.loadedHeadings && extras.emptyPreview(shelf)) {
                        item { Text(browseLanguage[historyPage?.note ?: InterfaceLabel.EmptyGuide], color = muted) }
                    }
                    continue
                }
            } else item {
                if (television) SectionKey(name, id in state.opened) { state.toggleSection(id) }
                else PhoneSection(name, id in state.opened) { state.toggleSection(id) }
            }
            if (songSection && id in state.opened) item {
                val songs = remember(extras, shelf) { extras.songs(shelf) }
                if (songs.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key(browseLanguage[InterfaceLabel.Play]) { frame.shuffling = null; library.play(songs, 0, extras.continuation(shelf)) }
                    if (songs.size > 1 || hasMore) Key(browseLanguage[frame.shuffleControl(shelf).label]) {
                        frame.shuffle(songs, extras.shuffleSource(shelf), shelf)
                    }
                    Key(browseLanguage[InterfaceLabel.MorePick]) { frame.shuffling = null; state.batch = songs }
                }
            }
            if (id !in state.opened && display != null) {
                shelfPreview(
                    account, home, display, television, rows,
                    cards, state.restored?.takeIf { it.shelf == "rows:$rowID" }?.key, { state.restored = null },
                    shelf = "rows:$rowID", songMenu = frame.shelfSongMenu
                ) { i ->
                    if (cards.isNotEmpty()) state.guide = cards[i]
                    else frame.choose(i, "rows:$rowID", rows.take(display.capacity), display.width)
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
                    MusicRow(one.hint, "Browse", false) { state.guide = one }
                }
            } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (group in cards) Key(group.title) { state.guide = group }
            }
        } else if (frame.playlistBrowser || frame.phoneSearch && tab == Destination.Playlists) {
            val width = if (frame.categoryGrid) frame.adaptive.effectiveGridColumns(frame.resultDisplay.width) else frame.resultDisplay.width
            if (name != "Playlists") item { Heading(name) }
            items((rows.size + width - 1) / width, key = { lineKey("rows:$rowID", it) }) { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    repeat(width) { column ->
                        val pick = rows.getOrNull(line * width + column)
                        Box(Modifier.weight(1f)) {
                            SelectionCell(frame.collectionRows, pick?.pin?.let { frame.collectionRows?.index(it) }) { hold ->
                                if (pick != null) PhonePlaylistCard(
                                    account, home, pick, frame.categoryGrid, compact = frame.resultDisplay.compact, play = frame.playPlaylist,
                                    select = if (frame.selectable != null && pick.pin.selectableCollection) hold else null,
                                    manage = { state.managePlaylist(pick.pin) },
                                    file = if (frame.playlistBrowser && state.folders.available && pick.pin.kind == Kind.Playlist)
                                        ({ state.folders.sheet = FolderAction.File(pick.pin) }) else null,
                                    open = { frame.choose(line * width + column, "rows:$rowID", rows, width) }
                                )
                            }
                        }
                    }
                }
            }
        } else if (shelves) item {
            if (!controls) Heading(name.ifBlank { tab.name })
            TelevisionShelf(
                account, rows, home, songMenu = frame.shelfSongMenu, playMix = { library.play(it, 0) },
                restoreKey = state.restored?.takeIf { it.shelf == "rows:$rowID" }?.key,
                onRestored = { state.restored = null }, manage = if (tab == Destination.Playlists) state::managePlaylist else null
            ) { index, _ -> frame.choose(index, "rows:$rowID", rows) }
        } else if (frame.categoryMode || frame.phoneSearch || frame.phoneArtist && source.artistCollections) {
            val top = frame.phoneSearch && tab == Destination.All
            val isGrid = if (top) frame.resultDisplay.grid else frame.categoryGrid
            if (top) item { Heading(name) }
            items((rows.size + frame.categoryColumns - 1) / frame.categoryColumns, key = { lineKey("rows:$rowID", it) }) { line ->
                val showBadges by rememberShowCodecBadges()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    repeat(frame.categoryColumns) { cell ->
                        Box(Modifier.weight(1f)) {
                            val pick = rows.getOrNull(line * frame.categoryColumns + cell)
                            if (pick != null) {
                                val ring = if (store != null) collectionDownloadRingState(frame.offline, pick.pin, pick.tracks) else null
                                val badge = if (showBadges && (pick.pin.kind == Kind.Album || isGrid && pick.pin.kind == Kind.Track))
                                    codecBadgeForPick(pick, frame.offline, compact = true) else null
                                Box(Modifier.fillMaxWidth()) {
                                    SelectionCell(
                                        frame.collectionRows, frame.collectionRows?.index(pick.pin),
                                        grid = isGrid
                                    ) { hold ->
                                        val open = { frame.choose(line * frame.categoryColumns + cell, "rows:$rowID", rows, frame.categoryColumns) }
                                        if (top) PhoneLibraryHit(
                                            account, home, pick.pin, frame.resultDisplay,
                                            hold.takeIf { frame.selectable != null && pick.pin.selectableCollection }, open
                                        ) else CategoryCollection(
                                            account, pick, frame.categoryGrid, home, frame.resultDisplay.compact,
                                            ring, badge, hold, open
                                        )
                                    }
                                    if (isGrid) ArtDownloadAndCodecBadges(ring, badge)
                                }
                            }
                        }
                    }
                }
            }
        } else itemsIndexed(rows, key = { i, _ -> lineKey("rows:$rowID", i) }) { index, pick ->
            if (index == 0 && !controls) Heading(name)
            val showBadges by rememberShowCodecBadges()
            val ring = if (store != null) collectionDownloadRingState(frame.offline, pick.pin, pick.tracks) else null
            val badge = if (showBadges && pick.pin.kind == Kind.Album) codecBadgeForPick(pick, frame.offline, compact = true) else null
            SelectionCell(frame.collectionRows, frame.collectionRows?.index(pick.pin)) { hold ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (pick.pin.isCollection) CollectionCover(
                        account, pick.art.parts.ifEmpty { home.gallery.art(pick.pin.key).parts }, Modifier.size(48.dp), pin = pick.pin
                    )
                    if (pick.pin.kind == Kind.Artist) Box(Modifier.size(48.dp)) {
                        Cover(account, pick.pin.id, Modifier.fillMaxSize(), artist = pick.pin)
                        if (ring != null) DownloadProgressRing(ring, Modifier.align(Alignment.BottomEnd), size = 18.dp)
                    }
                    if (pick.pin.kind == Kind.Album) Box(Modifier.size(48.dp)) {
                        Cover(account, pick.pin.id, Modifier.fillMaxSize())
                        if (ring != null) DownloadProgressRing(ring, Modifier.align(Alignment.BottomEnd), size = 18.dp)
                    }
                    pick.pin.directTrack?.let { Cover(account, it, Modifier.size(48.dp)) }
                    MusicRow(
                        pick.pin.title,
                        pick.mix?.summary(LocalLanguage.current.active) ?: if (pick.tracks.isEmpty()) pick.subtitle
                        else "${pick.tracks.size} in your library",
                        false,
                        hold = if (frame.selectable == null || !pick.pin.selectableCollection) null else if (!television) hold else ({
                            frame.shuffling = null
                            state.collections = CollectionSelection.from(picks, pick.pin)
                        }),
                        holdLabel = "Select music"
                    ) { frame.choose(index, "rows:$rowID", rows, 1) }
                    if (badge != null) {
                        CodecBadgePill(badge, Modifier.padding(horizontal = 4.dp), subtle = true)
                    }
                    if (tab == Destination.Playlists && pick.pin.hasCoverEditor)
                        LabeledKey("⋯", "Manage " + pick.pin.title) { state.managePlaylist(pick.pin) }
                    val candidate = if (store != null) pick.pin.remembering(pick.tracks) else pick.pin
                    PinButton(candidate, home) { label, click ->
                        if (television) Key(label, click = click)
                        else {
                            val pinned = candidate in home.layout
                            val action = if (pinned) InterfaceLabel.UnpinNamed else InterfaceLabel.PinNamed
                            AlbumIcon(browseLanguage[action].replace("{title}", candidate.title),
                                R.drawable.oh_pin, raised = false, active = pinned, click = click)
                        }
                    }
                }
            }
        }
        if (hasMore && id in state.opened) item(key = "more:" + shelf.key) {
            val busy = frame.paging == shelf || frame.loadingShelves
            if (busy && !television) Text(LocalLanguage.current.active[InterfaceLabel.SavedLoading], color = muted)
            else Box(Modifier.onFocusChanged {
                if (it.hasFocus) frame.focusedPager = shelf
                else if (frame.focusedPager == shelf) frame.focusedPager = null
            }) {
                val label = when {
                    busy -> LocalLanguage.current.active[InterfaceLabel.SavedLoading]
                    frame.pageError == shelf -> browseLanguage[InterfaceLabel.HomeRetryShelf].replace("{title}", name)
                    else -> browseLanguage[InterfaceLabel.HomeLoadShelf].replace("{title}", name)
                }
                Key(label) {
                    if (!busy && frame.paging == null) { frame.pageError = null; frame.paging = shelf }
                }
            }
        }
    }
    if (source.isHome) filteredAt(names.size)
    return discoverRows.isEmpty()
}

private fun LazyListScope.libraryStatusSection(
    frame: LibraryFrame,
    previewRecent: Boolean,
    recentDisplay: ShelfDisplay?,
    discoverRowsEmpty: Boolean,
) {
    val state = frame.state
    val home = state.home
    val library = state.library
    val store = state.store
    val television = state.television
    val source = state.source
    val tab = frame.tab
    val detail = frame.detail
    val tracks = frame.tracks
    val offline = frame.offline
    val boardLanguage = frame.boardLanguage
    val requested = frame.requested

    if (frame.discover && !television) item(key = "discover-links") { DiscoverLinksSection(frame) }
    if (source.isHome || frame.discover && requested.isNotEmpty()) {
        if (frame.loadingShelves) item { Text(boardLanguage[InterfaceLabel.HomeLoadingSections], color = muted) }
        if (!frame.loadingShelves && requested == state.loadedShelves && state.extras.unavailable.isNotEmpty()) item {
            val names = state.extras.unavailable.joinToString { if (source.isHome) state.layout.title(it, boardLanguage) else it.label(boardLanguage) }
            Text(boardLanguage[InterfaceLabel.HomeSectionFailure].replace("{title}", names), color = muted)
            Key(boardLanguage[InterfaceLabel.HomeRetrySections]) { frame.reloadShelves(state.extras.unavailable) }
        }
        if (source.isHome && state.layout.recent) item {
            if (recentDisplay == null) Heading(LocalLanguage.current.active[InterfaceLabel.SavedAdded])
            else SectionKey(LocalLanguage.current.active[InterfaceLabel.SavedAdded], !previewRecent) {
                state.toggleSection(ShelfDisplay.RECENT)
            }
        }
    }
    if (frame.localOnly && offline != null && store != null) item {
        Column(
            Modifier.fillMaxWidth().padding(bottom = if (frame.phoneOffline) 12.dp else 0.dp),
            verticalArrangement = Arrangement.spacedBy(if (frame.phoneOffline) 12.dp else 0.dp)
        ) {
            if (frame.phoneOffline) PhoneOfflineHeader(
                frame.shelf, frame.localSongs.size, { frame.shelf = it }, frame.offlineFilter, { frame.offlineFilter = it }
            ) {
                frame.downloadTools = true
            }
            TransferStatus(store, offline)
            UnfinishedDownloads(store, offline)
            EditStatus(store)
            offline.message?.let { Text(it, color = muted) }
            if (television) {
                Text("${offline.songs.size} saved · ${storageSize(offline.songs.sumOf { it.bytes })}", color = muted)
                DownloadCollections(store, state.layout.smart, home.filters, true, { state.downloadDraft = it }) { library.play(it, 0) }
                DownloadMaintenance(store, offline, true)
            }
            if (offline.songs.isNotEmpty()) {
                if (frame.phoneOffline) OfflineSongFilter(frame.localFilter) { frame.localFilter = it }
                else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Key("All", frame.localFilter == null) { frame.localFilter = null }
                    Key("Favorites", frame.localFilter == FeedbackField.Favorite) { frame.localFilter = FeedbackField.Favorite }
                    Key("Rated", frame.localFilter == FeedbackField.Rating) { frame.localFilter = FeedbackField.Rating }
                }
            }
        }
    }
    if (store != null && detail != null && frame.savedBatch.isNotEmpty()) item {
        if (frame.phonePlaylist) Text(
            "Only downloaded tracks from the last sync will play.",
            Modifier.padding(bottom = 8.dp), color = muted, style = MaterialTheme.typography.bodyMedium
        )
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton(onClick = {
                val available = store.downloaded(home.layout.savedBatch(detail, store.status.value.index))
                if (available.isNotEmpty()) library.play(available, 0)
            }, modifier = Modifier.weight(1f, fill = false)) {
                Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                Text(LocalLanguage.current.active[InterfaceLabel.MixPlayDownloaded].replace("{n}", frame.savedBatch.size.toString()), Modifier.padding(start = 6.dp))
            }
        }
    }
    if (state.failed && frame.phonePlaylist && store != null && frame.savedBatch.isNotEmpty()) {
        // A partial download has no DN entry positions or edit permissions. Keep it
        // separate from the live playlist and address repeated songs by occurrence.
        item {
            if (frame.smartLimit) Text("More than 10,000 matches. Narrow the rules to continue.")
            FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PhoneRetryButton(LocalLanguage.current.active[InterfaceLabel.PinLoadRetry]) { state.retry++ }
                TextButton(onClick = { frame.go(Destination.Downloads) }) { Text("Open downloads", color = lime) }
            }
        }
        itemsIndexed(frame.savedBatch, key = { index, _ -> "saved-playlist:$index" }) { index, song ->
            PhonePlaylistTrack(song, index, index == frame.playingRow, downloaded = true, player = library, cacheOnly = true,
                play = {
                    store.selection(frame.savedBatch, index)?.let { choice ->
                        frame.shuffling = null
                        library.play(choice.tracks, choice.index)
                    }
                })
        }
    } else if (state.failed && state.page.next == null) item {
        if (frame.smartLimit) Text("More than 10,000 matches. Narrow the rules to continue.")
        if (frame.phoneSearch) PhoneLoadFailure(LocalLanguage.current.active[InterfaceLabel.SearchFailed],
            downloads = if (store == null) null else ({ state.openFiles(source.query) })) { state.retry++ }
        else Key(LocalLanguage.current.active[InterfaceLabel.PinLoadRetry]) { state.retry++ }
        if (store != null && !frame.smartLimit) state.layout.smart.firstOrNull { it.pin.key == detail?.key }?.let { list ->
            OfflineSmartButton(store, list) { library.play(it, 0) }
        }
        state.layout.mixes.firstOrNull { it.pin.key == detail?.key }?.let { mix ->
            val local = remember(offline?.songs, mix) {
                DownloadedMixIndex(offline?.songs.orEmpty().associate { it.track.id to it.track }).songs(mix)
            }
            if (local.isNotEmpty()) Key(LocalLanguage.current.active[InterfaceLabel.MixPlayDownloaded].replace("{n}", local.size.toString())) {
                library.play(local, 0)
            }
        }
        if (store != null && !frame.phoneSearch) {
            if (source.searchable) Key("Search downloads") { state.openFiles(source.query) }
            else Key("Open downloads") { frame.go(Destination.Downloads) }
        }
    } else if (!state.ready && frame.phonePlaylist && source.isSmartPlaylist) {
        item {
            Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    if (frame.smartPreview.first == 0) LocalLanguage.current.active[InterfaceLabel.SavedLoading]
                    else LocalLanguage.current.active[InterfaceLabel.SavedLoading] + " · " + frame.smartPreview.first,
                    color = muted, style = MaterialTheme.typography.bodyMedium
                )
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = lime)
            }
        }
        itemsIndexed(frame.smartPreview.second) { index, track ->
            Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text((index + 1).toString(), Modifier.widthIn(min = 38.dp).padding(horizontal = 6.dp), color = muted)
                Column {
                    Text(track.title, color = lettering, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(track.artist, color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    } else if (!state.ready) item { Text(LocalLanguage.current.active[InterfaceLabel.SavedLoading], color = muted) }
    else if (frame.discover && frame.discoverNotice == null && discoverRowsEmpty &&
        (requested.isEmpty() || !frame.loadingShelves && requested == state.loadedShelves && state.extras.unavailable.isEmpty())
    ) item {
        val language = LocalLanguage.current.active
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(language[InterfaceLabel.DiscoverEmpty], color = muted)
            if (!television && home.canEdit) SecondaryButton(onClick = { state.editing = true }) {
                Icon(painterResource(R.drawable.oh_pencil), null, Modifier.size(18.dp))
                Text(language[InterfaceLabel.DiscoverEdit], Modifier.padding(start = 6.dp))
            }
        }
    } else if (detail?.kind == Kind.Mix && tracks.isEmpty()) item {
        Text(LocalLanguage.current.active[InterfaceLabel.MixDailyEmpty], color = muted)
        Key(LocalLanguage.current.active[InterfaceLabel.MixRefresh]) { state.retry++ }
    } else if (frame.categoryMode && source.section != null && frame.picks.isEmpty() &&
        tracks.isEmpty() && state.page.next == null
    ) item {
        Text(boardLanguage[InterfaceLabel.SearchNoMatch], color = muted)
    } else if (frame.categoryMode && tab == Destination.Favorites && tracks.isEmpty() && state.page.next == null) item {
        EmptyFavorites(source.query.isNotEmpty() || source.hasLibraryFilters || source.account != null) {
            state.search = ""
            frame.categoryPanel = null
            frame.submitSearch(rules = SmartRules(), group = null, order = null)
        }
    } else if (frame.genreSuggestion == null && !frame.discover && detail?.kind != Kind.Radio &&
        !(frame.phoneSearch && tab == Destination.All && source.query.isBlank()) &&
        !(frame.inlineCatalogEnabled && (frame.inlineCatalog.loading || frame.inlineCatalog.hasResults)) &&
        state.page.recentPlays == null && tracks.isEmpty() && frame.playlistOrder == null && frame.picks.isEmpty() &&
        state.page.guides.isEmpty() && frame.visible.isEmpty() && (!source.isHome || state.layout.recent)
    ) item {
        Text(
            when {
                state.page.owned != null && state.page.next != null -> "Load more to check the remaining releases."
                state.page.owned != null -> "No library releases of this type."
                detail?.kind == Kind.Artist -> "No matches in your library for " + source.artistSection.label + "."
                tab == Destination.All && detail == null && source.query.isBlank() -> "Search artists, albums and tracks together."
                frame.localOnly && (offline?.ready != true || frame.matches == null) -> boardLanguage[InterfaceLabel.SavedChecking]
                frame.phoneOffline -> boardLanguage[if (frame.localQuery.isEmpty() && frame.localFilter == null) frame.shelf.empty else InterfaceLabel.OfflineNoMatch]
                frame.localOnly && frame.localFilter != null -> "No matches in saved ratings and favorites."
                frame.localOnly && source.query.isEmpty() -> "Use More on a song to save it here."
                source.query.isNotEmpty() -> LocalLanguage.current.active[InterfaceLabel.SearchNoMatch]
                else -> LocalLanguage.current.active[InterfaceLabel.HomeNoMusic]
            },
            color = muted
        )
    }
}

private fun LazyListScope.libraryTracksSection(frame: LibraryFrame, shelves: Boolean) {
    val state = frame.state
    val account = state.account
    val home = state.home
    val library = state.library
    val store = state.store
    val television = state.television
    val signOut = state.signOut
    val source = state.source
    val tab = frame.tab
    val detail = frame.detail
    val tracks = frame.tracks
    val boardLanguage = frame.boardLanguage
    val daily = frame.daily
    val album = frame.album

    if (detail?.kind == Kind.Artist && source.artistSection == ArtistSection.Popularity && tracks.isNotEmpty()) item {
        val ranked = state.page.page?.listenBrainzCounts?.isNotEmpty() == true
        Text(if (ranked) "In your library · ListenBrainz top 50 first" else "In your library · ListenBrainz chart unavailable",
            color = muted)
    }
    if (frame.phoneSearch && tab == Destination.All && tracks.isNotEmpty()) {
        item { Heading(if (state.access == null) "Songs in your library" else "Songs on the server") }
    }
    if (!frame.categoryMode && (!frame.phoneSearch || frame.searchSongActions) &&
        !frame.phonePlaylist && !frame.phoneRadio && !frame.phoneAlbum && !frame.phoneArtist && tracks.isNotEmpty()
    ) item {
        if (source.artistSection == ArtistSection.Appearances) Heading("Guest tracks")
        if (!frame.phoneSearch && tab == Destination.All && detail == null) Heading("Tracks")
        if (frame.phoneSearch || frame.phoneOffline || frame.phoneTrackCollection || (frame.phoneDaily && daily != null)) {
            PlaylistTransport(
                tracks.size, true, frame.shuffleControl(null),
                play = { frame.shuffling = null; library.play(tracks, 0, frame.more) },
                shuffle = { frame.shuffle(tracks, source.takeIf { frame.more != null }) },
                refresh = null, refreshing = false,
                more = if (detail?.kind == Kind.Genre) null else ({ frame.shuffling = null; state.batch = tracks })
            )
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            val partial = detail?.kind == Kind.Album && !frame.serverAlbum && album.profile?.mineTrackCount != null
            val songs = if (detail?.kind == Kind.Album) tracks.albumPlayback(partial, frame.serverAlbum) else tracks
            val next = frame.more?.forAlbum(partial || songs.size != tracks.size)
            if (songs.isNotEmpty()) {
                Key(boardLanguage[InterfaceLabel.Play]) { frame.shuffling = null; library.play(songs, 0, next) }
                Key(boardLanguage[frame.shuffleControl(null).label]) {
                    frame.shuffle(songs, source.takeIf { next?.ownedAlbumOnly == false && !it.isHome })
                }
            }
            if (daily == null) {
                Text(if (tracks.size == 1) "1 track" else "${tracks.size} tracks", Modifier.weight(1f), color = muted, fontSize = 13.sp)
            } else Spacer(Modifier.weight(1f))
            Key(boardLanguage[InterfaceLabel.MorePick]) { frame.shuffling = null; state.batch = songs }
        }
    }
    if (!frame.phonePlaylist && !frame.phoneAlbum && !frame.phoneArtist &&
        (if (frame.phoneSearch) frame.searchSongActions else frame.categoryOptions) &&
        store != null && !frame.localOnly && tracks.isNotEmpty()
    ) item {
        DownloadControl(store, tracks)
        val collection = detail?.let { DownloadCollection.from(it) }
        val policy = frame.offline?.index?.policy
        if (policy != null && collection != null && frame.offline?.busy != true) {
            CollectionAction(policy, collection) { state.downloadDraft = it }
        }
    }
    if (frame.reviewMissing && detail != null && !account.offlineOnly && store?.online != false) item {
        if (frame.showRequests) {
            MenuAction(television, R.drawable.oh_list_music, "Review missing songs") { state.tool = PlaylistTool.Missing(detail) }
        }
    }
    if (daily != null) {
        mixRows(
            daily, account, library, television, frame.playingRow, signOut, frame.songRequests,
            state.restored?.shelf, { state.restored = null }, { pin, anchor -> frame.go(tab, pin, anchor) },
            { frame.shuffling = null; library.play(daily.tracks, it) },
            frame.inlineSongs, { frame.shuffling = null; state.selection = TrackSelection(daily.tracks, it) },
            { frame.shuffling = null; state.actions = it }
        )
    } else if (shelves && tracks.isNotEmpty()) item {
        TelevisionShelf(
            account, tracks.map { Pick(it.pin(), if (source.isHome) "Recently added" else "Tracks") }, home,
            showPin = false, songMenu = frame.shelfSongMenu
        ) { index, _ -> library.play(tracks, index, frame.more) }
    } else if (frame.phoneAlbum && detail != null) itemsIndexed(frame.displayedAlbum) { index, track ->
        val info = album.trackInfo(track, detail, state.page.page?.serverPlays?.get(track.id), LocalLanguage.current.active)
        val position = track.trackNumber ?: (tracks.indexOf(track) + 1)
        SelectionCell(frame.inlineSongs, index) { hold ->
            PaperRow(index == 0, index == frame.displayedAlbum.lastIndex) {
                PhoneAlbumTrack(
                    track, position, index == frame.playingRow, info, album,
                    play = {
                        frame.shuffling = null
                        val partial = !frame.serverAlbum && album.profile?.mineTrackCount != null
                        val songs = frame.displayedAlbum.albumPlayback(partial, frame.serverAlbum)
                        val target = songs.indexOfFirst { it.id == track.id }
                        if (target < 0) library.play(listOf(track), 0)
                        else library.play(songs, target, frame.albumNext?.forAlbum(partial || songs.size != frame.displayedAlbum.size))
                    },
                    select = hold,
                    more = { frame.shuffling = null; state.actions = track }
                )
            }
        }
    } else if (frame.playlistOrder != null) items(frame.playlistOrder.size) { position ->
        when (val slot = frame.playlistOrder[position]) {
            is PlaylistSlot.Missing -> UnavailablePlaylistRow(
                slot, position, library,
                !account.offlineOnly && store?.online != false, television, signOut
            )
            is PlaylistSlot.Playable -> {
                val index = slot.queueIndex
                val track = tracks[index]
                val play = { frame.shuffling = null; library.play(tracks, index, frame.more); Unit }
                val select = { frame.shuffling = null; state.selection = TrackSelection(tracks, index) }
                val menu = { frame.shuffling = null; state.actions = track }
                SelectionCell(frame.inlineSongs, index) { hold ->
                    if (frame.phonePlaylist) PhonePlaylistTrack(
                        track, position, index == frame.playingRow,
                        frame.playlist?.downloadedIds?.contains(track.id), player = library, play = play, select = hold, more = menu
                    ) else Row(verticalAlignment = Alignment.CenterVertically) {
                        MusicRow("${position + 1}  " + track.title, track.artist, index == frame.playingRow, hold = select, click = play)
                        Key("More", click = menu)
                    }
                }
            }
        }
    } else if (frame.phonePlaylist) itemsIndexed(frame.playlistRows) { index, track ->
        SelectionCell(frame.inlineSongs, index) { hold ->
            PhonePlaylistTrack(
                track, index, index == frame.playingRow, frame.playlist?.downloadedIds?.contains(track.id), player = library,
                play = { frame.shuffling = null; library.play(frame.playlistRows, index, frame.playlistNext) },
                select = hold,
                more = { frame.shuffling = null; state.actions = track }
            )
        }
    } else if (frame.phoneArtist && source.artistSection == ArtistSection.Popularity) itemsIndexed(tracks) { index, song ->
        SelectionCell(frame.inlineSongs, index) { hold ->
            ArtistSongRow(account, song, index, index == frame.playingRow, state.page.page?.listenBrainzCounts?.get(song.id),
                play = { frame.shuffling = null; library.play(tracks, index, frame.more) },
                select = hold, more = { frame.shuffling = null; state.actions = song })
        }
    } else if (frame.phoneRadio || frame.phoneTrackCollection) itemsIndexed(tracks) { index, song ->
        SelectionCell(frame.inlineSongs, index) { hold ->
            CategoryTrack(
                account, song, song.artist, index == frame.playingRow, grid = false,
                open = { frame.shuffling = null; library.play(tracks, index, frame.more) },
                hold = hold, more = { frame.shuffling = null; state.actions = song }
            )
        }
    } else if (frame.categoryMode || frame.phoneSearch) {
        items((tracks.size + frame.categoryColumns - 1) / frame.categoryColumns) { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                repeat(frame.categoryColumns) { cell ->
                    Box(Modifier.weight(1f)) {
                        val index = line * frame.categoryColumns + cell
                        val song = tracks.getOrNull(index)
                        if (song != null) {
                            val plays = state.page.page?.serverPlays?.get(song.id)
                            val label = when (plays) {
                                null -> song.artist
                                1L -> "1 server play · " + song.artist
                                else -> "$plays server plays · " + song.artist
                            }
                            SelectionCell(frame.inlineSongs, index, grid = frame.categoryGrid) { hold ->
                                CategoryTrack(
                                    account, song, label, index == frame.playingRow, frame.categoryGrid,
                                    compact = frame.resultDisplay.compact,
                                    open = { frame.shuffling = null; library.play(tracks, index, frame.more) },
                                    hold = hold,
                                    more = { frame.shuffling = null; state.actions = song }
                                )
                            }
                        }
                    }
                }
            }
        }
    } else itemsIndexed(tracks) { index, track ->
        SelectionCell(frame.inlineSongs, index) { hold ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val active = index == frame.playingRow
                val isAlbum = detail?.kind == Kind.Album
                if (isAlbum && album.flames.isNotEmpty()) FlameIcon(album.flames[track.id])
                val number = track.trackNumber ?: index + 1
                val disc = track.discNumber?.takeIf { it > 1 }?.let { "$it." }.orEmpty()
                val title = if (isAlbum) "$disc$number  " + track.title else track.title
                val subtitle = buildList {
                    state.page.page?.serverPlays?.get(track.id)?.let { add(if (it == 1L) "1 server play" else "$it server plays") }
                    if (source.artistSection == ArtistSection.Appearances) add(track.album)
                    if (isAlbum) track.durationSeconds?.let { add(clockText((it * 1000).toLong())) }
                    if (isAlbum && frame.showRatings.value || source.artistSection == ArtistSection.Rated) {
                        album.ratings[track.id]?.takeIf { it > 0 }?.let { add("★".repeat(it)) }
                    }
                    if (frame.localOnly) frame.ledger?.summary(track.id)?.takeIf { it.isNotEmpty() }?.let { add(it) }
                    if (frame.localOnly) add(DownloadSearch.songDetail(track))
                    else if (!isAlbum || track.artist != detail?.detail) add(track.artist)
                }.joinToString("  ·  ")
                MusicRow(
                    title, subtitle, active,
                    leading = if (frame.phoneOffline) ({ QueueCover(library, track, 44, cacheOnly = true) }) else null,
                    hold = if (!television) hold else ({
                        frame.shuffling = null
                        state.selection = TrackSelection(tracks, index)
                    })
                ) {
                    frame.shuffling = null
                    library.play(tracks, index, frame.more)
                }
                if (frame.phoneArtist || frame.phoneOffline) AlbumIcon(
                    if (frame.phoneOffline) boardLanguage[InterfaceLabel.QueueMoreFor].replace("{song}", track.title) else "More",
                    R.drawable.oh_ellipsis_vertical, raised = false
                ) {
                    frame.shuffling = null
                    state.actions = track
                } else Key(boardLanguage[InterfaceLabel.MorePick]) { frame.shuffling = null; state.actions = track }
            }
        }
    }
    if (state.page.next != null && !frame.refreshing) item {
        Key(if (frame.loadingMore) LocalLanguage.current.active[InterfaceLabel.SavedLoading] else if (state.failed) "Retry page" else "Load more") {
            frame.refreshNotice = null
            frame.loadingMore = true
        }
        // DN expires the history filter clock after 24 hours. Let the listener
        // replace the results instead of silently appending a different snapshot.
        if (state.failed && !frame.loadingMore && source.account?.usesClock == true) {
            Text(boardLanguage[frame.refreshNotice ?: InterfaceLabel.HomeExpiredPage], color = muted)
            Key(boardLanguage[InterfaceLabel.HomeFirstPage], click = frame::refreshBoard)
        }
    } else if (detail?.kind == Kind.Album && state.ready && !state.failed) {
        if (frame.compareAlbum && frame.missingAlbum.isNotEmpty() && (!frame.phoneAlbum || frame.availability == PlaylistAvailability.All)) {
            item { Heading("Missing tracks") }
            val rows = if (frame.phoneAlbum && frame.album.order == AlbumTrackOrder.Reverse) frame.missingAlbum.asReversed() else frame.missingAlbum
            itemsIndexed(rows) { _, song ->
                MissingSongRow(song, library, frame.songRequests, television, signOut)
            }
        }
        item { AlbumFooter(album.notes, tracks, frame.phoneAlbum) }
        if (!account.offlineOnly && library.downloads?.online != false) item {
            SimilarAlbumsByEar(account, detail.id, album.profile?.place, signOut) { frame.go(tab, it) }
        }
    }
    if (frame.inlineCatalogEnabled) {
        val libraryArtistIds = frame.picks.mapNotNullTo(mutableSetOf()) { pick ->
            if (pick.pin.kind == Kind.Artist) pick.pin.id else null
        }
        inlineCatalogSections(
            account = account,
            player = library,
            state = frame.inlineCatalog,
            tab = tab,
            display = if (frame.categoryGrid && frame.adaptive.isTabletLayout) frame.resultDisplay.copy(columns = frame.categoryColumns) else frame.resultDisplay,
            libraryArtistIds = libraryArtistIds,
            expired = signOut,
            openArtist = { artist -> state.initialArtist = artist; state.catalog = true },
            openAlbum = { albumItem -> state.inlineCatalogAlbum = albumItem },
            requestSong = { song -> state.inlineCatalogSongRequest = song },
            addRecording = { song -> state.tool = PlaylistTool.Recording(song) }
        )
    }
}
