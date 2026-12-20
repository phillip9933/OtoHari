package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Retain previews and the remote landing position when a collection opens. */
internal class BoardState {
    val shuffleSeed = kotlin.random.Random.nextInt()
    var scroll = LazyListState()
        private set
    private var anchor: ShelfPosition? = null
    fun capture(block: LibraryBlock, width: Int, index: Int) {
        anchor = ShelfPosition.capture(scroll, block.key, width, index)
    }
    fun returning(run: DetailSequence) {
        focus = run.current.key
        anchor?.let { scroll = it.returning(scroll, run.sourceIndex) }
    }
    private var listKey: Pair<LibraryBlock, String?>? = null
    private var listScroll = LazyListState()
    fun listPosition(block: LibraryBlock, selected: String?): LazyListState {
        val key = block to selected
        if (key != listKey) {
            listKey = key
            listScroll = LazyListState()
        }
        return listScroll
    }
    var filtered: String? = null
    fun captureFilter(key: String, width: Int, index: Int) {
        from = null
        filtered = key
        anchor = ShelfPosition.capture(scroll, key, width, index)
    }
    var saved by mutableStateOf<Boolean?>(null)
    var returnToQueues = false
    val online = mutableStateMapOf<LibraryBlock, LibraryContents>()
    var block by mutableStateOf<LibraryBlock?>(null)
    var selected by mutableStateOf<String?>(null)
    var from by mutableStateOf<LibraryBlock?>(null)
    var focus by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
        private set
    fun invalidate(block: LibraryBlock) { online.remove(block); revision++ }
    fun reset() { filtered = null; block = null; selected = null; from = null; focus = null }
    var deviceQuery by mutableStateOf<String?>(null)
        private set
    var category by mutableStateOf<LibraryBlock?>(null)
        private set
    fun search(term: String, scope: LibraryBlock?) {
        val text = term.take(256)
        if (deviceQuery == text && category == scope) return
        reset()
        deviceQuery = text
        category = scope
        scroll = LazyListState()
    }
    fun back() {
        if (selected == null || deviceQuery != null) block = null
        selected = null
    }
}

@Composable
internal fun ColumnScope.LibraryBoard(
    account: DroppedNeedle.Session, model: HomeModel, player: LibraryPlayer, television: Boolean, state: BoardState,
    queue: List<Track>, now: Int,
    showAllHome: (() -> Unit)?, searchDownloads: () -> Unit, closeSearch: () -> Unit,
    edit: () -> Unit, manage: () -> Unit, filtered: (FilteredSection) -> Unit, browse: (Destination) -> Unit, open: (Pin, List<Pin>) -> Unit, more: (Track) -> Unit,
    chooseTracks: (TrackSelection) -> Unit, year: () -> Unit, mixes: () -> Unit,
    queues: ((Boolean) -> Unit)?, listen: ListenSelection, expired: () -> Unit
) {
    val store = player.downloads
    val offline = store?.status?.collectAsState()?.value
    val marks = store?.feedback?.collectAsState()?.value
    val layout = model.library
    val home = showAllHome != null
    val saved = home || store != null && (account.offlineOnly || (state.saved ?: !store.online))
    var homeRows by remember(state) { mutableStateOf<List<DownloadedHomeRow>?>(null) }
    val expanded = state.block
    val pages = state.online
    // Only the visible online board may fall back to its own prior previews.
    val previous = remember(account, state, state.revision, saved) { mutableStateMapOf<LibraryBlock, LibraryContents>() }
    var local by remember(store) { mutableStateOf(emptyMap<LibraryBlock, LibraryContents>()) }
    var filteredFiles by remember(store) { mutableStateOf(emptyMap<String, FilteredDownloads>()) }
    val failed = remember { mutableStateListOf<LibraryBlock>() }
    var refresh by remember { mutableIntStateOf(0) }
    val directory = !television && layout.usesDefaultLayout && model.filters.onBoard(false).isEmpty()
    val wanted = when {
        expanded != null -> listOf(expanded)
        directory -> emptyList()
        else -> layout.visible.filter { layout.display(it, television).preview }
    }
    // Don't sort downloaded music for heading-only sections until opened.
    val sections = if (home) model.filters.filter { it.home != null } else model.filters.filter { section ->
        section.library != null && (section.library?.display?.preview != false ||
            expanded == LibraryBlock.Tracks && state.filtered == section.key)
    }
    val homeLayout = model.layout.takeIf { home }
    val displays = model.displays.takeIf { home }.orEmpty()
    val query = state.deviceQuery
    val scope = state.category
    var index by remember(store, offline?.ready, offline?.songs, offline?.index) { mutableStateOf<DownloadSearch?>(null) }
    var hits by remember(index, query, scope) { mutableStateOf<Map<LibraryBlock, LibraryContents>?>(null) }
    LaunchedEffect(index, query, scope) {
        val ready = index ?: return@LaunchedEffect
        if (query != null) {
            delay(100)
            hits = withContext(Dispatchers.Default) { ready.results(query, scope) }
        }
    }
    LaunchedEffect(saved, offline?.ready, offline?.songs, offline?.index, offline?.played, marks, sections, homeLayout, displays) {
        if (!saved || offline?.ready != true || query != null && index != null) return@LaunchedEffect
        val library = withContext(Dispatchers.Default) {
            DownloadedLibrary(offline.songs.map { it.track }, offline.index, marks ?: FeedbackLedger(), offline.played.orEmpty())
        }
        if (query != null) {
            index = withContext(Dispatchers.Default) { DownloadSearch.build(library) }
            return@LaunchedEffect
        }
        if (homeLayout != null) {
            val matches = homeLayout.smart.filter { list ->
                HomeShelf.Smart in homeLayout.shelves || list.pin in homeLayout
            }.associate { it.id to store.matches(it) }
            homeRows = withContext(Dispatchers.Default) {
                library.home(homeLayout, displays, sections, matches, state.shuffleSeed)
            }
            return@LaunchedEffect
        }
        local = withContext(Dispatchers.Default) {
            LibraryBlock.entries.associateWith { ensureActive(); library.contents(it) }
        }
        filteredFiles = withContext(Dispatchers.Default) {
            sections.mapNotNull { section ->
                ensureActive()
                library.filtered(section)?.let { section.key to it }
            }.toMap()
        }
    }
    LaunchedEffect(wanted, saved, refresh, state.revision) {
        if (saved) return@LaunchedEffect
        val limit = Semaphore(3)
        for (block in wanted) if (block !in pages && block !in failed) launch {
            limit.withPermit {
                try {
                    val result = account.librarySection(block)
                    ensureActive()
                    pages[block] = result
                    previous.remove(block)
                    model.rememberArt(result.picks)
                } catch (e: CancellationException) { throw e }
                  catch (_: SessionExpired) { expired() }
                  catch (_: Exception) { ensureActive(); failed.add(block) }
            }
        }
    }
    val canFilterOffline = !television && !home && query == null && store != null && !account.offlineOnly
    fun showOffline(onlySaved: Boolean) {
        state.reset()
        state.saved = onlySaved
    }
    BackHandler(canFilterOffline && expanded == null && state.saved == true) { showOffline(false) }
    BackHandler(expanded != null || query != null) { if (expanded == null) closeSearch() else state.back() }
    fun playRows(rows: List<Track>, at: Int? = null, next: Continuation? = null, shuffle: Boolean = false) {
        if (saved || query != null) {
            val choice = store?.selection(rows, at) ?: return
            if (shuffle) player.playShuffled(choice.tracks) else player.play(choice.tracks, choice.index)
        } else if (shuffle) player.playShuffled(rows) else player.play(rows, at ?: 0, next)
    }
    fun activate(block: LibraryBlock, content: LibraryContents, index: Int, filter: String? = null) {
        if (content.listens.isNotEmpty()) { listen(content.listens[index], ListenAction.Open); return }
        if (content.songs.isNotEmpty()) { playRows(content.songs, index, content.next); return }
        val pick = content.picks[index]
        if (saved && pick.pin.kind == Kind.Track) { playRows(pick.tracks, 0); return }
        state.filtered = filter
        state.from = block.takeIf { filter == null }
        state.focus = pick.pin.key
        if (saved) { state.saved = true; state.block = block; state.selected = pick.pin.key }
        else {
            val display = layout.display(block, television)
            state.capture(block, display.width, index)
            open(pick.pin, content.picks.take(display.capacity).map { it.pin })
        }
    }

    val contents = if (query != null) hits.orEmpty() else if (saved) local else pages
    if (expanded != null) {
        val filterKey = state.filtered.takeIf { saved && expanded == LibraryBlock.Tracks }
        val row = homeRows?.find { it.key == filterKey }
        val shelf = if (home) row?.files else filteredFiles[filterKey]
        val data = if (home) row?.page else if (filterKey == null) contents[expanded] else shelf?.grouped
        val selected = data?.picks?.find { it.pin.key == state.selected }
        val all = remember(shelf) { shelf?.songs().orEmpty() }
        val songs = when {
            state.selected != null -> selected?.tracks.orEmpty()
            shelf != null && data == null -> all
            else -> data?.songs.orEmpty()
        }
        val choices = remember(songs) { InlineRows(songs, offline = saved) }
        val activeRow = remember(songs, queue, now) { songs.playingRow(queue, now) }
        @Composable fun actions(batch: List<Track>) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("Play") { playRows(batch) }
                Key("Shuffle") { playRows(batch, shuffle = true) }
                if (television) Key("Select") { chooseTracks(TrackSelection(batch)) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Back") { state.back() }
            Text(selected?.pin?.title ?: row?.title ?: shelf?.name ?: expanded.title, Modifier.weight(1f), color = lime, maxLines = 2)
        }
        if (canFilterOffline && saved) OfflineLibraryNotice { showOffline(false) }
        if (!shelf?.note.isNullOrEmpty()) Text(shelf.note, color = muted)
        val scroll = state.listPosition(expanded, state.selected ?: filterKey)
        LaunchedEffect(expanded, data, state.selected) {
            if (state.selected == null && data != null && state.focus != null) {
                val index = data.picks.indexOfFirst { it.pin.key == state.focus }
                if (index >= 0) scroll.scrollToItem(index + if (shelf == null) 0 else 1)
            }
        }
        val run = remember(data, selected) {
            if (selected == null) null else DetailSequence.start(selected.pin, data.picks.map { it.pin })
        }
        val swipe = Modifier.detailSwipe(if (television) null else run) { step ->
            run?.moved(step)?.let { state.selected = it.current.key; state.focus = state.selected }
        }
        LazyColumn(Modifier.weight(1f).then(swipe), state = scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            if (shelf != null && data != null && state.selected == null) item { actions(all) }
            when {
                !saved && expanded in failed -> item { Key("Retry") { failed.remove(expanded); refresh++ } }
                home && homeRows != null && row == null -> item { Text("No downloaded music in this section.") }
                filterKey != null && shelf == null && data == null -> item { Text("Checking downloads…") }
                shelf != null && shelf.count == 0 -> Unit
                query != null && hits != null && data == null -> item { Text("This download is no longer available.") }
                data == null && shelf == null -> item { Text("Loading…") }
                data?.count == 0 -> item { Text(data.note.ifEmpty { "No music here yet." }, color = muted) }
                songs.isNotEmpty() -> {
                    if (home && selected?.pin?.kind == Kind.Radio) item {
                        Text("Downloaded songs only. Reopen the station online for live radio.", color = muted)
                    }
                    if (home && selected?.pin?.kind == Kind.Mix) item {
                        Text("Downloaded songs from the last mix opened on this device.", color = muted)
                    }
                    val portrait = selected?.savedArtist
                    if (saved && store != null && portrait != null) item {
                        ArtistPicture(account, portrait.title, 88.dp, television, null, artist = portrait,
                            saved = store, cachedAlbum = songs.first().albumId)
                    }
                    if (saved && store != null && selected?.pin?.hasCoverEditor == true) item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CollectionCover(account, selected.art.parts, Modifier.size(52.dp), store, selected.pin)
                            PlaylistCoverButton(account, selected.pin, songs, television, {}, saved = store)
                        }
                    }
                    item { actions(songs) }
                    itemsIndexed(songs) { i, track ->
                        SelectionCell(choices, i) { hold ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MusicRow(track.title, track.artist, activeRow == i,
                                    hold = if (television) ({ chooseTracks(TrackSelection(songs, i)) }) else hold) { playRows(songs, i) }
                                Key("More") { more(track) }
                            }
                        }
                    }
                }
                state.selected != null -> item { Text("This download is no longer available.") }
                data != null -> items(data.count) { i ->
                    val event = data.listens.getOrNull(i)
                    val pick = data.picks.getOrNull(i)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val album = event?.albumID ?: pick?.tracks?.firstOrNull()?.albumId
                        if (saved && store != null && pick != null && pick.pin.isCollection && (pick.art.parts.isNotEmpty() || pick.pin.hasCoverEditor))
                            CollectionCover(account, pick.art.parts, Modifier.size(44.dp), cacheOnly = store, pin = pick.pin)
                        else if (!album.isNullOrBlank() || (saved && pick?.pin?.kind == Kind.Artist))
                            Cover(account, album.orEmpty(), Modifier.size(44.dp), store,
                                artist = if (saved) pick?.savedArtist else null, cacheOnly = saved)
                        else if (!saved && event?.tile != null) Cover(account, "", Modifier.size(44.dp), tile = event.tile)
                        val subtitle = if (pick?.pin?.kind == Kind.Track) pick.pin.detail else "${pick?.tracks?.size} saved"
                        MusicRow(event?.title ?: pick?.pin?.title.orEmpty(), event?.detail ?: subtitle, false, playedAtMs = event?.playedAtMs) {
                            activate(expanded, data, i, filterKey)
                        }
                        if (event != null) ListenOptions(event, television, listen)
                    }
                }
            }
        }
        return
    }
    if (query != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Key("Back", click = closeSearch)
            OutlinedTextField(query, { state.search(it, scope) }, singleLine = true,
                modifier = Modifier.weight(1f).remoteSearchNavigation(television),
                label = { Text("Search downloads") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { model.rememberSearch(query, scope?.destination ?: Destination.All) }))
            if (query.isNotEmpty()) Key("Clear") { state.search("", scope) }
        }
        LazyRow(Modifier.ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Key("All", scope == null) { state.search(query, null) } }
            for (category in DownloadSearch.categories) item {
                Key(category.title, scope == category) { state.search(query, category) }
            }
        }
        val recent = model.searches.rows.filter { it.destination == Destination.All || it.downloadCategory != null }
        if (query.isBlank() && recent.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Heading("Recent searches")
                Spacer(Modifier.weight(1f))
                Key("Clear history") { model.clearSearches() }
            }
            LazyRow(Modifier.ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(recent) { _, hint ->
                    Box(Modifier.widthIn(max = 240.dp)) {
                        Row {
                            MusicRow(hint.term, hint.downloadCategory?.title ?: "All", false) {
                                state.search(hint.term, hint.downloadCategory)
                            }
                        }
                    }
                }
            }
        }
        val results = hits
        val matches = remember(results, scope) {
            results.orEmpty().mapValues { (_, page) -> InlineRows(if (scope == null) page.songs.take(4) else page.songs, offline = true) }
        }
        if (results == null) Text("Checking downloads…", color = muted)
        else if (results.isEmpty()) Text("No matches in downloaded music.", color = muted)
        else LazyColumn(Modifier.weight(1f), state = state.scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            for (category in DownloadSearch.categories) {
                val page = results[category] ?: continue
                val count = if (scope == null) minOf(page.count, 4) else page.count
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Heading(category.title + " · " + page.count)
                        Spacer(Modifier.weight(1f))
                        if (count < page.count) Key("See all") { state.search(query, category) }
                    }
                }
                items(count, key = { page.picks[it].pin.key }) { i ->
                    val pick = page.picks[i]
                    val song = page.songs.getOrNull(i)
                    SelectionCell(matches[category], i) { hold ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (store != null && pick.pin.isCollection)
                                CollectionCover(account, pick.art.parts, Modifier.size(44.dp), store, pick.pin)
                            else Cover(account, song?.albumId ?: pick.tracks.firstOrNull()?.albumId.orEmpty(),
                                Modifier.size(44.dp), store, artist = pick.savedArtist, cacheOnly = true)
                            val subtitle = DownloadSearch.subtitle(pick)
                            MusicRow(pick.pin.title, subtitle, song != null && player.current?.id == song.id,
                                hold = if (song == null) null else if (television) ({ chooseTracks(TrackSelection(page.songs, i)) }) else hold) {
                                model.rememberSearch(query, scope?.destination ?: Destination.All)
                                activate(category, page, i)
                            }
                            if (song != null) Key("More") { more(song) }
                        }
                    }
                }
            }
        }
        return
    }
    if (showAllHome != null) {
        var playedPin by remember(state, store) { mutableStateOf<String?>(null) }
        LazyColumn(Modifier.weight(1f), state = state.scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                if (television) {
                    Heading("Home · Downloaded only")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!account.offlineOnly) Key("Show all music", click = showAllHome)
                        Key("Downloads") { browse(Destination.Downloads) }
                        Key("Search downloads", click = searchDownloads)
                        if (model.canEdit) Key("Edit Home", click = edit)
                    }
                } else {
                    PageTitle(false, LocalLanguage.current.active[InterfaceLabel.Home])
                    if (!account.offlineOnly) OfflineLibraryNotice(showAllHome)
                }
                if (homeRows == null) Text("Checking downloads…", color = muted)
                else if (homeRows.isNullOrEmpty()) {
                    if (television) Text("No downloaded music in these sections. Open Downloads to see all saved songs.", color = muted)
                    else {
                        Text("No offline music in these sections.", color = muted)
                        DirectoryLink("Offline music", R.drawable.oh_download) { browse(Destination.Downloads) }
                    }
                }
            }
            for (row in homeRows.orEmpty()) {
                item(key = row.key) {
                    val openRow = {
                        state.reset()
                        state.filtered = row.key
                        state.block = LibraryBlock.Tracks
                    }
                    if (television) Key(row.title + "  ›", click = openRow)
                    else PhoneSection(row.title, click = openRow)
                    if (row.key == ShelfDisplay.PINS && playedPin != null) {
                        row.page?.let { page ->
                            val index = page.picks.indexOfFirst { it.pin.key == playedPin }
                            if (index >= 0) PinBatchActions(page.picks[index].pin.title, television,
                                browse = { activate(LibraryBlock.Tracks, page, index, row.key) },
                                close = { playedPin = null })
                        }
                    }
                }
                if (row.display.preview) shelfPreview(account, model, row.display, television, row.preview(),
                    local = store, shelf = row.key, restoreKey = state.focus.takeIf { state.filtered == row.key },
                    restored = { state.focus = null }) { i ->
                    playedPin = null
                    val data = row.page
                    val pick = row.playbackPin(i)
                    if (pick != null && store != null && player.listeningAlong.value == null) {
                        store.selection(pick.tracks, null)?.let { batch ->
                            playedPin = pick.pin.key
                            player.play(batch.tracks, batch.index)
                        }
                    } else if (data != null) activate(LibraryBlock.Tracks, data, i, row.key)
                    else row.files?.let { playRows(it.songs(), i) }
                }
            }
        }
        return
    }
    var showJam by remember(account, saved) { mutableStateOf(false) }
    if (showJam) JamPanel(account, player, expired, null, model.layout) { showJam = false }
    if (directory) {
        // The 1.8 index opens a category on demand, without loading every shelf first.
        fun enter(block: LibraryBlock) {
            state.reset()
            state.from = block
            val destination = block.destination
            if (saved || destination == null) {
                state.saved = saved
                state.block = block
            } else browse(destination)
        }
        LazyColumn(Modifier.weight(1f), state = state.scroll, contentPadding = PaddingValues(bottom = 16.dp + LocalDockInset.current)) {
            item {
                Row(Modifier.padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { PageTitle(false, "Library") }
                    if (canFilterOffline) LibraryOfflineFilter(saved, ::showOffline)
                    if (saved) PhoneIcon("Search downloads", R.drawable.oh_search, searchDownloads)
                    if (model.canEdit) PhoneIcon("Edit Library", R.drawable.oh_pencil, edit)
                }
                if (canFilterOffline && saved) OfflineLibraryNotice { showOffline(false) }
                Spacer(Modifier.height(8.dp))
            }
            for (category in phoneLibraryCategories) item(key = category.key) {
                DirectoryLink(category.title, category.icon, category = true) { enter(category) }
            }
            item {
                Spacer(Modifier.height(20.dp))
                if (!saved) DirectoryLink("Mix Builder", R.drawable.oh_audio_lines, click = mixes)
                DirectoryLink(LocalLanguage.current.active[InterfaceLabel.PlayQueue], R.drawable.oh_list_music,
                    subtitle = if (saved) null else LocalLanguage.current.active[InterfaceLabel.QueueServices]) { browse(Destination.Queue) }
                if (!saved && !account.offlineOnly) DirectoryLink("Jams", R.drawable.oh_users_round) { showJam = true }
                if (queues != null) DirectoryLink(LocalLanguage.current.active[InterfaceLabel.SavedQueues],
                    R.drawable.oh_list_video) { queues(saved) }
                if (store != null) {
                    DirectoryLink("Offline music", R.drawable.oh_download) { browse(Destination.Downloads) }
                }
                if (!saved) DirectoryLink("Your Year", R.drawable.oh_calendar_days, click = year)
                for (block in listOf(LibraryBlock.Added, LibraryBlock.Played, LibraryBlock.Favorites)) {
                    DirectoryLink(block.title, block.icon) { enter(block) }
                }
                if (!saved && model.canEdit && model.filters.isNotEmpty()) DirectoryLink("Saved filters", R.drawable.oh_sliders_horizontal, click = manage)
            }
        }
        return
    }
    val shelfSongMenu: @Composable (Track) -> Unit = { song -> ShelfSongMenu(player, song, options = more) }
    val custom = rememberFilteredRows(account, model, player, false, television, !saved, refresh + state.revision, expired)
    val positions = model.filters.onBoard(false).groupBy { minOf(it.library!!.after, layout.visible.size) }
    LazyColumn(Modifier.weight(1f), state = state.scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { PageTitle(television, "Library") }
                if (canFilterOffline) LibraryOfflineFilter(saved, ::showOffline)
                if (!saved) PageAction(television, "Refresh", R.drawable.oh_refresh_cw) {
                    previous.putAll(pages)
                    pages.clear()
                    failed.clear()
                    refresh++
                }
                if (model.canEdit) PageAction(television, if (television) "Edit" else "Edit Library", R.drawable.oh_pencil, edit)
            }
            if (canFilterOffline && saved) OfflineLibraryNotice { showOffline(false) }
            ShortcutGrid(television) {
                if (store != null) {
                    if (television && !account.offlineOnly) LibraryShortcut(television, if (saved) "Show all music" else "Downloaded only",
                        if (saved) R.drawable.oh_library_big else R.drawable.oh_download) { state.reset(); state.saved = !saved }
                    LibraryShortcut(television, if (television) "Downloads" else "Offline music", R.drawable.oh_download) { browse(Destination.Downloads) }
                    if (saved) LibraryShortcut(television, "Search downloads", R.drawable.oh_search, click = searchDownloads)
                }
                if (!saved) {
                    if (television) Key("Search") { browse(Destination.All) }
                    LibraryShortcut(television, "Favorites", R.drawable.oh_heart) { browse(Destination.Favorites) }
                    LibraryShortcut(television, "Playlists", R.drawable.oh_list_music) { browse(Destination.Playlists) }
                    if (model.canEdit && (television || model.filters.isNotEmpty())) LibraryShortcut(television, "Saved filters", R.drawable.oh_sliders_horizontal, click = manage)
                    LibraryShortcut(television, "Mix Builder", R.drawable.oh_audio_lines, click = mixes)
                    if (!television && !account.offlineOnly) LibraryShortcut(false, "Jams", R.drawable.oh_users_round) { showJam = true }
                    LibraryShortcut(television, "Your Year", R.drawable.oh_calendar_days, click = year)
                }
                if (!television) LibraryShortcut(false, LocalLanguage.current.active[InterfaceLabel.PlayQueue], R.drawable.oh_list_music) { browse(Destination.Queue) }
                if (queues != null) {
                    val focus = remember { FocusRequester() }
                    Box(Modifier.focusRequester(focus)) {
                        LibraryShortcut(television, LocalLanguage.current.active[InterfaceLabel.SavedQueues], R.drawable.oh_list_end) {
                            state.returnToQueues = television
                            queues(saved)
                        }
                    }
                    LaunchedEffect(state) {
                        if (state.returnToQueues) {
                            withFrameNanos { }
                            focus.requestFocus()
                            state.returnToQueues = false
                        }
                    }
                }
            }
            if (saved && !canFilterOffline) Text("Downloaded music", color = lime)
        }
        for (position in 0..layout.visible.size) {
            if (saved) for (section in positions[position].orEmpty()) {
                val display = checkNotNull(section.library).style(section.kind, television)
                val files = filteredFiles[section.key]
                item(key = section.key) {
                    Key(section.name + "  ›") {
                        state.reset()
                        state.saved = true
                        state.filtered = section.key
                        state.block = LibraryBlock.Tracks
                    }
                    if (display.preview) {
                        if (files == null) Text("Checking downloads…", color = muted)
                        else if (files.note.isNotEmpty()) Text(files.note, color = muted)
                    }
                }
                if (display.preview && files != null && files.count > 0) {
                    shelfPreview(account, model, display, television, files.preview(display.capacity), shelf = section.key,
                        local = store, restoreKey = state.focus.takeIf { state.filtered == section.key },
                        restored = { state.focus = null }) { i ->
                        val page = files.grouped
                        if (page == null) playRows(files.songs(), i)
                        else activate(LibraryBlock.Tracks, page, i, section.key)
                    }
                }
            } else custom.show(this, positions[position], state.filtered, state.focus, { state.focus = null }, filtered, shelfSongMenu) { key, pin, neighbors, width ->
                state.captureFilter(key, width, neighbors.indexOf(pin))
                state.focus = pin.key
                open(pin, neighbors)
            }
            val block = layout.visible.getOrNull(position) ?: break
            val display = layout.display(block, television)
            val data = contents[block] ?: previous[block].takeUnless { saved }
            item(key = block.key) {
                LibrarySection(television, block) {
                    val destination = block.destination
                    state.filtered = null
                    state.from = block
                    if (saved || destination == null) {
                        state.saved = saved
                        state.block = block
                    } else browse(destination)
                }
                if (display.preview) {
                    if (!saved && block in failed) Key("Retry " + block.title) { failed.remove(block); refresh++ }
                    else if (!saved && block in previous) Text("Refreshing…", color = muted)
                    else if (data == null) Text("Loading…", color = muted)
                    else if (data.count == 0) Text(data.note.ifEmpty { "No music here yet." }, color = muted)
                }
            }
            if (display.preview && data != null) {
                shelfPreview(account, model, display, television, data.picks, listens = data.listens, listenMenu = listen, shelf = block.key,
                    local = if (saved) store else null, songMenu = shelfSongMenu, restoreKey = state.focus.takeIf { state.from == block },
                    restored = { state.focus = null }) { activate(block, data, it) }
            }
        }
    }
}

internal val phoneLibraryCategories = listOf(LibraryBlock.Playlists, LibraryBlock.Artists, LibraryBlock.Albums,
    LibraryBlock.Tracks, LibraryBlock.Genres)
