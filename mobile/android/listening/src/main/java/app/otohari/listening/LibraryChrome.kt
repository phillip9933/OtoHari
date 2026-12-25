package app.otohari.listening

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ColumnScope.BrowseViewport(pull: Boolean, refreshing: Boolean, refresh: () -> Unit, content: @Composable () -> Unit) {
    if (pull) androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshing, onRefresh = refresh, modifier = Modifier.weight(1f)
    ) { content() }
    else Box(Modifier.weight(1f)) { content() }
}

@Composable
internal fun TelevisionNavigation(tab: Destination, homeFocus: FocusRequester, go: (Destination) -> Unit) {
    val language = LocalLanguage.current.active
    Box(Modifier.focusRequester(homeFocus)) {
        Key(language[InterfaceLabel.Home], tab == Destination.Home) { go(Destination.Home) }
    }
    Key(language[InterfaceLabel.Discover], tab == Destination.Discover) { go(Destination.Discover) }
    Key(language[InterfaceLabel.Search], tab == Destination.All) { go(Destination.All) }
    Key(
        language[InterfaceLabel.Library],
        (tab in Destination.library && tab != Destination.All) ||
            tab == Destination.Downloads || tab == Destination.Library || tab == Destination.Added
    ) { go(Destination.Library) }
    Key(language[InterfaceLabel.Queue], tab == Destination.Queue) { go(Destination.Queue) }
}

@Composable
internal fun ColumnScope.DiscoveryDock(frame: LibraryFrame, leave: () -> Unit) {
    val state = frame.state
    val current = frame.current
    if (current != null) MiniPlayer(
        state.account, state.library, current, frame.playing, frame.foreground, touch = true,
        expand = { state.expanded = true }, queue = { state.quickQueue = true }, restoreShortcut = false, restored = {}
    )
    if (!frame.adaptive.isTabletLayout) {
        PhoneNavigation(
            if (frame.fromSearch) Destination.All else frame.tab, state.account.offlineOnly,
            requests = { leave(); state.requests = true }, settings = { state.settings = true },
            downloads = state.store != null
        ) { leave(); state.selectRoot(it) }
    }
}

@Composable
internal fun ColumnScope.LibraryBrowseHeader(frame: LibraryFrame) {
    val state = frame.state
    val account = state.account
    val television = state.television
    val tab = frame.tab
    val detail = frame.detail
    if (frame.phoneAlbum) return
    val recent = state.source.historyShelf
    if (!television && recent != null && !state.requests && state.fileSearch == null) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AlbumIcon(frame.boardLanguage[InterfaceLabel.Back], R.drawable.oh_chevron_left, raised = false, click = state::leaveSection)
            Text(
                state.layout.title(recent, frame.boardLanguage), Modifier.weight(1f), color = lime, fontWeight = FontWeight.Bold,
                fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    } else if (frame.phoneArtist && detail != null) ArtistTitle(detail, state::backToList) { state.settings = true }
    else if (frame.categoryHeader) LibraryCategoryHeader(
        tab, state.store != null,
        back = { if (state.source.returnHome) state.leaveSection() else frame.go(Destination.Library) },
        choose = { frame.go(it) }, queue = { state.quickQueue = true }, settings = { state.settings = true },
        downloads = { state.openFiles(state.search) }, year = { state.recap = 0 }
    )
    else if (!television) {
        if (state.source.isHome && detail == null && !state.requests && state.fileSearch == null) {
            PhoneHeader(
                account.offlineOnly || state.savedHome == true,
                title = if (frame.downloadedHome) null else LocalLanguage.current.active[InterfaceLabel.Home],
                showBrand = !frame.adaptive.isTabletLayout,
                showSettings = !frame.adaptive.isTabletLayout,
                settings = { state.settings = true }
            )
        } else return
    } else Row(verticalAlignment = Alignment.CenterVertically) {
        if (frame.current != null) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(painterResource(R.drawable.oh_symbol), null, Modifier.size(30.dp, 19.dp), tint = lime.copy(alpha = 0.85f))
                Box(Modifier.focusRequester(frame.headerFocus)) {
                    Key(LocalLanguage.current.active[InterfaceLabel.NowPlaying]) { frame.openPlayerFrom(PlayerOrigin.Header) }
                }
            }
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(painterResource(R.drawable.oh_symbol), null, Modifier.size(32.dp, 20.dp), tint = lime)
            Text(
                if (account.offlineOnly) "OtoHari · Offline" else "OtoHari",
                color = lime, fontSize = 23.sp, fontWeight = FontWeight.Black
            )
        }
        Spacer(Modifier.weight(1f))
        val start = remember { FocusRequester() }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TelevisionNavigation(tab, start) { frame.go(it) }
        }
        val activeWindow = LocalWindowInfo.current.isWindowFocused
        val inputMode = LocalInputModeManager.current
        LaunchedEffect(account, activeWindow) {
            if (state.initialFocus && activeWindow) {
                // A TV can enter the library in touch mode after the sign-in keyboard.
                inputMode.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
                withFrameNanos { }
                state.initialFocus = false
                if (state.source.isHome) start.requestFocus()
            }
        }
        Spacer(Modifier.weight(1f))
        Key(LocalLanguage.current.active[InterfaceLabel.Settings]) { state.settings = true }
    }
    Spacer(Modifier.height(if (television) 8.dp else 4.dp))
}

@Composable
internal fun ColumnScope.LibraryRecapPage(frame: LibraryFrame, year: Int) {
    val state = frame.state
    PhoneEdgeBack(year)
    val body: @Composable ColumnScope.() -> Unit = {
        BrowseDock(frame.floatingDock, controls = {
            frame.current?.let { current ->
                MiniPlayer(
                    state.account, state.library, current, frame.playing, frame.foreground, touch = true,
                    expand = { state.expanded = true }, queue = { state.quickQueue = true }, restoreShortcut = false, restored = {}
                )
            }
            if (!frame.adaptive.isTabletLayout) {
                PhoneNavigation(
                    if (frame.fromSearch) Destination.All else frame.tab, state.account.offlineOnly,
                    requests = { state.recap = null; state.requests = true },
                    settings = { state.settings = true }, downloads = state.store != null
                ) { state.selectRoot(it) }
            }
        }) {
            YearReview(
                state.account, state.library, state.home, year, false, frame.foreground, state.signOut,
                open = { frame.go(frame.tab, it) }, close = { state.recap = null },
                phone = YearActions({ state.settings = true }, { state.recap = it })
            )
        }
    }
    if (frame.adaptive.isTabletLayout) {
        AdaptiveLibraryShell(
            frame.adaptive, if (frame.fromSearch) Destination.All else frame.tab, state.account.offlineOnly,
            state.store != null, inSettings = state.settings, requests = { state.recap = null; state.requests = true },
            settings = { state.settings = true }, go = { state.selectRoot(it) }
        ) { body() }
    } else body()
}

@Composable
internal fun ColumnScope.LibraryRequestsPage(frame: LibraryFrame) {
    val state = frame.state
    val body: @Composable ColumnScope.() -> Unit = {
        BrowseDock(frame.floatingDock, controls = {
            frame.current?.let { current ->
                MiniPlayer(
                    state.account, state.library, current, frame.playing, frame.foreground, touch = true,
                    expand = { state.expanded = true }, queue = { state.quickQueue = true }, restoreShortcut = false, restored = {}
                )
            }
            if (!frame.adaptive.isTabletLayout) {
                PhoneNavigation(null, false, requests = {}, settings = { state.settings = true }, downloads = state.store != null) {
                    state.selectRoot(it)
                }
            }
        }) {
            RequestList(state.account, state.library, state.television, frame.foreground, state.signOut) { state.requests = false }
        }
    }
    if (frame.adaptive.isTabletLayout) {
        AdaptiveLibraryShell(
            frame.adaptive, null, state.account.offlineOnly,
            state.store != null, inSettings = state.settings, requests = {},
            settings = { state.settings = true }, go = { state.selectRoot(it) }
        ) { body() }
    } else body()
}

@Composable
internal fun ColumnScope.LibraryBrowseControls(frame: LibraryFrame) {
    val state = frame.state
    val account = state.account
    val library = state.library
    val home = state.home
    val store = state.store
    val television = state.television
    val signOut = state.signOut
    val tab = frame.tab
    val picks = frame.picks
    val tracks = frame.tracks
    val source = state.source
    val boardLanguage = frame.boardLanguage

    if (frame.playlistBrowser) PhonePlaylistBar(
        frame.playlistSelection.size, frame.playlistGrid, state.descendingPlaylists, state.search, { state.search = it },
        shelves = picks.map { it.shelf }.distinct(), shelf = state.playlistFilter,
        chooseShelf = { state.playlistFilter = it; state.scroll = LazyListState() },
        submit = { frame.submitSearch(rememberTerm = true) },
        clear = { state.search = ""; if (source.query.isNotEmpty()) frame.submitSearch() },
        sort = { state.descendingPlaylists = !state.descendingPlaylists; state.scroll = LazyListState() },
        view = { state.pages.toggle(Destination.Playlists); state.scroll = LazyListState() },
        create = { state.newPlaylist = true }, mix = { state.builder = MixSource.Library },
        importFile = if (account.offlineOnly) null else ({ PlaylistImportButton(account, signOut, it) { state.playlistEdited(true) } }),
        columns = frame.categoryColumns, resize = frame::resizePage
    )
    if (!frame.phoneOffline && state.fileSearch == null && source.searchable && source.section == null) {
        if (frame.phoneSearch) {
            PhoneSearchHeader(
                state.search, { state.search = it }, state.libraryOnly, { state.libraryOnly = it },
                submit = { frame.submitSearch(rememberTerm = true) },
                clear = { state.search = ""; frame.submitSearch() },
                choose = { destination ->
                    if (destination == Destination.Downloads || destination == Destination.Favorites) {
                        frame.go(destination)
                    } else if (!SongLink.present(state.search)) {
                        frame.submitSearch(category = destination, rules = SmartRules(), rememberTerm = state.search.isNotBlank())
                    }
                },
                downloads = if (store == null) null else ({ state.openFiles(state.search) }),
                year = { state.recap = 0 }, mixes = { state.builder = MixSource.Library }, category = tab
            ) { dismiss ->
                frame.searchDisplay?.let {
                    fun toggle(panel: CategoryPanel) {
                        dismiss()
                        frame.searchSongActions = false
                        frame.categoryPanel = panel.takeUnless { it == frame.categoryPanel }
                        state.scroll = LazyListState()
                    }
                    DropdownMenuItem(text = { Text("Result display") }, leadingIcon = {
                        Icon(painterResource(R.drawable.oh_grid_2x2), null)
                    }, onClick = { toggle(CategoryPanel.Options) })
                    if (frame.searchPage) DropdownMenuItem(
                        text = { Text(boardLanguage[InterfaceLabel.SortMenu] + " · " + source.librarySort.title(boardLanguage)) },
                        leadingIcon = { Icon(painterResource(R.drawable.oh_arrow_down_up), null) },
                        onClick = { toggle(CategoryPanel.Sort) }
                    )
                    if (source.supportsAccountFilter) DropdownMenuItem(text = { Text("Filters") }, leadingIcon = {
                        Icon(painterResource(R.drawable.oh_filter), null)
                    }, onClick = { toggle(CategoryPanel.Filters) })
                    HorizontalDivider()
                }
                if (tab == Destination.Playlists) DropdownMenuItem(
                    text = { Text("New playlist") },
                    onClick = { dismiss(); state.newPlaylist = true }
                )
                if (tracks.isNotEmpty()) DropdownMenuItem(
                    text = { Text(if (frame.searchSongActions) "Hide song actions" else "Song actions") },
                    onClick = {
                        dismiss()
                        frame.categoryPanel = null
                        frame.searchSongActions = !frame.searchSongActions
                        state.scroll = LazyListState()
                    }
                )
            }
        } else if (!frame.categoryHeader) {
            val selectedTab = remember { BringIntoViewRequester() }
            Row(Modifier.ownHorizontalDrag().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val sections = if (store == null) emptyList() else listOf(Destination.Downloads)
                val online = if (account.offlineOnly) emptyList() else Destination.library
                for (section in sections + online) {
                    Box(if (section == tab) Modifier.bringIntoViewRequester(selectedTab) else Modifier) {
                        Key(section.name, section == tab) { frame.go(section) }
                    }
                }
                if (store != null) Key("Search downloads") { state.openFiles(state.search) }
                if (!account.offlineOnly) Key("Your Year") { state.recap = 0 }
            }
            LaunchedEffect(tab, store) {
                if (!television) selectedTab.bringIntoView()
            }
        }
        val eligible = source.supportsAccountFilter
        if (eligible && state.dnFilters == FilterSupport.Checking) LaunchedEffect(account) {
            try {
                val supported = account.supportsRuleGroups()
                ensureActive()
                state.dnFilters = if (supported) FilterSupport.Available else FilterSupport.Unsupported
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                signOut()
            } catch (_: Exception) {
                state.dnFilters = FilterSupport.Retry
            }
        }
        val totals = source.supportsServerOrder
        if (totals && state.serverPlaysAvailable == null) LaunchedEffect(account) {
            try {
                state.serverPlaysAvailable = account.supportsServerPlays()
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                signOut()
            } catch (_: Exception) {
                state.serverPlaysAvailable = false
            }
        }
        if (source.supportsCollection && !account.offlineOnly) {
            state.access?.let { viewer ->
                PhoneChoice("Collection", viewer.views(), source.albumView, { it.label }) { view ->
                    if (source.albumView != view) {
                        state.source = source.copy(albumView = view)
                        state.restored = null
                        state.page = BrowsePage()
                        state.ready = false
                        state.scroll = LazyListState()
                        state.retry++
                    }
                }
            }
        }
        val categorySort = (frame.categoryMode || frame.searchPage) && frame.categoryPanel == CategoryPanel.Sort
        val categoryFilters = (frame.categoryMode || frame.searchPage) && frame.categoryPanel == CategoryPanel.Filters
        if (frame.searchDisplay != null && frame.categoryPanel != null) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when (frame.categoryPanel) {
                        CategoryPanel.Sort -> "Sort by"
                        CategoryPanel.Filters -> "Filters"
                        else -> "Result display"
                    }, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium
                )
                AlbumIcon("Close options", R.drawable.oh_x, raised = false) { frame.categoryPanel = null }
            }
            if (frame.categoryOptions) app.otohari.home.LibraryDisplayFields(tab, frame.resultDisplay, LocalLanguage.current.active) {
                frame.searchDisplay.save(it)
                state.scroll = LazyListState()
            }
            if (categoryFilters && tab == Destination.Albums && state.dnFilters == FilterSupport.Unsupported)
                Text("This server doesn’t support smart album filters.", color = muted)
        }
        if (frame.categoryMode) {
            var batchAction by remember(source, frame.selectable) { mutableStateOf<CategoryAction?>(null) }
            CategoryActionsSlot(frame.inline?.rows != null, bar = {
                frame.inline?.let { inline ->
                    SelectionBar(inline, account, state.layout, library, signOut, { state.tool = PlaylistTool.Add(it) })
                }
            }) {
                CategoryToolbar(
                    source, picks.size + tracks.size, state.page.next != null, frame.shuffleControl(null),
                    frame.categoryGrid, frame.categoryColumns, frame::resizePage,
                    {
                        state.pages.toggle(tab)
                        if (frame.categoryPanel == CategoryPanel.Options) frame.categoryPanel = null
                        state.scroll = LazyListState()
                    },
                    { frame.sortCategory(source.librarySort.reversed) },
                    frame.categoryPanel,
                    { selected ->
                        if (frame.categoryPanel == CategoryPanel.Search && state.search.trim() != source.query) state.search = source.query
                        frame.categoryPanel = selected.takeUnless { it == frame.categoryPanel }
                        if (selected == CategoryPanel.Options || selected == CategoryPanel.Filters && source.filterable && frame.categoryPanel != null)
                            state.scroll = LazyListState()
                    },
                    frame.genreMinimum,
                    { minimum ->
                        frame.genreMinimum = minimum
                        frame.categoryPanel = null
                        state.scroll = LazyListState()
                    }
                ) { action ->
                    if (action != CategoryAction.Shuffle) frame.shuffling = null
                    if (tracks.isNotEmpty()) when (action) {
                        CategoryAction.Play, CategoryAction.ShuffleAlbums -> library.play(tracks, 0, frame.more)
                        CategoryAction.Shuffle -> frame.shuffle(tracks, source.takeIf { frame.more != null })
                        CategoryAction.Next -> library.enqueue(tracks, QueuePlacement.Next)
                        CategoryAction.End -> library.enqueue(tracks, QueuePlacement.End)
                    } else if (frame.selectable != null) batchAction = action
                }
            }
            if (categoryFilters && tab == Destination.Albums) {
                when (state.dnFilters) {
                    FilterSupport.Checking -> Text("Checking smart filter support…", color = muted)
                    FilterSupport.Unsupported -> Text(
                        "This server doesn’t support smart album filters.",
                        Modifier.padding(bottom = 12.dp), color = muted
                    )
                    FilterSupport.Retry -> Unit // Retry action below.
                    FilterSupport.Available -> LaunchedEffect(source) {
                        frame.categoryPanel = null
                        state.dnDraft = source.account ?: source.initialAccountRules
                    }
                }
            }
            batchAction?.let { action ->
                frame.selectable?.let { selectable ->
                    CategoryBatch(action, selectable, account, home.layout, library, signOut) { batchAction = null }
                }
            }
        }
        if (categorySort) CategorySortOptions(source, state.serverPlaysAvailable == true, frame::sortCategory)
        if (!frame.categoryMode && !frame.phoneSearch && totals && (state.serverPlaysAvailable == true || source.serverOrder != null)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("Server plays", source.serverOrder != null) {
                    frame.submitSearch(order = if (source.serverOrder == null) ServerOrder.Most else null)
                }
                source.serverOrder?.let { order ->
                    Key(order.title) { frame.submitSearch(order = if (order == ServerOrder.Most) ServerOrder.Least else ServerOrder.Most) }
                }
            }
        }
        if (!frame.quickFilters && (!frame.categoryMode && !frame.phoneSearch || categoryFilters) &&
            (source.filterable || eligible && (state.dnFilters == FilterSupport.Available || state.dnFilters == FilterSupport.Retry))
        ) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (source.filterable && source.account == null) Key(
                if (frame.categoryMode) "Track filters" else if (source.hasLibraryFilters) "Filtered · Edit" else "Filter and sort",
                source.hasLibraryFilters
            ) {
                state.filtering = true
            }
            if (eligible && state.dnFilters == FilterSupport.Retry) {
                Key("Retry DN filters") { state.dnFilters = FilterSupport.Checking }
            }
            if (eligible && state.dnFilters == FilterSupport.Available && !source.hasLibraryFilters) {
                Key(if (source.account == null) "DN smart filter" else "Edit DN filter", source.account != null) {
                    state.dnDraft = source.account ?: source.initialAccountRules
                }
                if (source.account != null) Key("Clear filter") { frame.submitSearch(group = null) }
            }
        }
        source.account?.let { active ->
            Row(
                Modifier.ownHorizontalDrag().horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(active.matchLabel, color = muted)
                active.groups.forEachIndexed { index, group ->
                    val label = group.label(state.filterArtists)
                    LabeledKey("$label  ×", "Remove $label") { frame.submitSearch(group = active.removingGroup(index)) }
                }
                active.rules.forEachIndexed { index, rule ->
                    val label = rule.label(state.filterArtists, albums = tab == Destination.Albums)
                    LabeledKey("$label  ×", "Remove $label") {
                        frame.submitSearch(group = active.removing(index))
                    }
                }
            }
        }
        if (tab == Destination.Artists && (!frame.categoryMode && !frame.phoneSearch || categoryFilters)) {
            ArtistScopeChoices(source.artistScope) { frame.submitSearch(it) }
        }
        if (!frame.phoneSearch && !frame.categoryHeader || frame.categoryMode && frame.categoryPanel == CategoryPanel.Search) Row(
            Modifier.padding(bottom = if (frame.categoryMode) 14.dp else 0.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                state.search, { state.search = it }, singleLine = true,
                modifier = Modifier.weight(1f).remoteSearchNavigation(television),
                placeholder = { Text(if (tab == Destination.All) "Search your library" else "Search " + tab.name.lowercase()) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { frame.submitSearch(rememberTerm = true) })
            )
            val submit = remember { FocusRequester() }
            Box(Modifier.focusRequester(submit)) {
                PageAction(television, LocalLanguage.current.active[InterfaceLabel.Search], R.drawable.oh_search) {
                    frame.submitSearch(rememberTerm = true)
                }
            }
            LaunchedEffect(state.restoreSearch) {
                if (state.restoreSearch) {
                    submit.requestFocus()
                    state.restoreSearch = false
                }
            }
            if (source.query.isNotEmpty()) Key("Clear") { state.search = ""; frame.submitSearch() }
        }
    }
}
