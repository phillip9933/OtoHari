package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.OutlinedTextField
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.ui.res.painterResource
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
    var savedArtists by mutableStateOf(ArtistScope.Albums)
        private set
    fun showArtists(scope: ArtistScope) {
        if (savedArtists == scope) return
        focus = null
        listScroll = LazyListState()
        savedArtists = scope
    }
    var returnToQueues = false
    val online = mutableStateMapOf<LibraryBlock, LibraryContents>()
    var block by mutableStateOf<LibraryBlock?>(null)
    var selected by mutableStateOf<String?>(null)
    var from by mutableStateOf<LibraryBlock?>(null)
    var focus by mutableStateOf<String?>(null)
    var revision by mutableIntStateOf(0)
        private set
    fun invalidate(block: LibraryBlock) { online.remove(block); revision++ }
    fun reset() { savedArtists = ArtistScope.Albums; filtered = null; block = null; selected = null; from = null; focus = null }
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
        if (selected == null || deviceQuery != null) {
            savedArtists = ArtistScope.Albums
            block = null
        }
        selected = null
    }
}

@Composable
internal fun ArtistScopeChoices(scope: ArtistScope, choose: (ArtistScope) -> Unit) {
    val language = LocalLanguage.current.active
    LazyRow(Modifier.ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(ArtistScope.entries) { _, option ->
            Key(option.label(language), scope == option) { choose(option) }
        }
    }
}

@Composable
internal fun ColumnScope.LibraryBoard(
    account: DroppedNeedle.Session, model: HomeModel, player: LibraryPlayer, television: Boolean, state: BoardState,
    queue: List<Track>, now: Int,
    showAllHome: (() -> Unit)?, searchDownloads: () -> Unit, closeSearch: () -> Unit,
    edit: () -> Unit, manage: () -> Unit, filtered: (FilteredSection) -> Unit, browse: (Destination) -> Unit, open: (Pin, List<Pin>) -> Unit, more: (Track) -> Unit,
    chooseTracks: (TrackSelection) -> Unit, year: () -> Unit, mixes: (MixSource) -> Unit,
    queues: ((Boolean) -> Unit)?, listen: ListenSelection, expired: () -> Unit
) {
    val language = LocalLanguage.current.active
    val store = player.downloads
    val offline = store?.status?.collectAsState()?.value
    val marks = store?.feedback?.collectAsState()?.value
    val showBadges by rememberShowCodecBadges()
    val layout = model.library
    val home = showAllHome != null
    val saved = home || store != null && (account.offlineOnly || (state.saved ?: !store.online))
    var homeRows by remember(state) { mutableStateOf<List<DownloadedHomeRow>?>(null) }
    val expanded = state.block
    val pages = state.online
    // Only the visible online board may fall back to its own prior previews.
    val previous = remember(account, state, state.revision, saved) { mutableStateMapOf<LibraryBlock, LibraryContents>() }
    val deviceLists = model.layout.smart
    var local by remember(store, offline?.songs, offline?.index, deviceLists, marks) {
        mutableStateOf(emptyMap<LibraryBlock, LibraryContents>())
    }
    var filteredFiles by remember(store) { mutableStateOf(emptyMap<String, FilteredDownloads>()) }
    val failed = remember(account, state, state.revision) { mutableStateListOf<LibraryBlock>() }
    var refresh by remember { mutableIntStateOf(0) }
    val directory = !television && layout.directory && model.filters.onBoard(false).isEmpty()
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
    val needsPlaylists = query != null || LibraryBlock.Playlists in wanted
    var index by remember(store, offline?.ready, offline?.songs, offline?.index, deviceLists, marks) { mutableStateOf<DownloadSearch?>(null) }
    var hits by remember(index, query, scope) { mutableStateOf<Map<LibraryBlock, LibraryContents>?>(null) }
    LaunchedEffect(index, query, scope) {
        val ready = index ?: return@LaunchedEffect
        if (query != null) {
            delay(100)
            hits = withContext(Dispatchers.Default) { ready.results(query, scope) }
        }
    }
    LaunchedEffect(saved, store, offline?.ready, offline?.songs, offline?.index, offline?.played, marks, sections,
        homeLayout, displays, language, television, query != null, needsPlaylists, deviceLists) {
        if (!saved || offline?.ready != true || query != null && index != null) return@LaunchedEffect
        val library = withContext(Dispatchers.Default) {
            DownloadedLibrary(offline.songs.map { it.track }, offline.index, marks ?: FeedbackLedger(), offline.played.orEmpty())
        }
        val playlists = if (needsPlaylists && (homeLayout == null || query != null)) {
            val matches = deviceLists.associate { list ->
                ensureActive()
                list.id to store.matches(list)
            }
            withContext(Dispatchers.Default) { library.playlistPage(deviceLists, matches) }
        } else null
        if (query != null) {
            index = withContext(Dispatchers.Default) { DownloadSearch.build(library, playlists) }
            return@LaunchedEffect
        }
        if (homeLayout != null) {
            val matches = homeLayout.smart.filter { list ->
                HomeShelf.Smart in homeLayout.shelves || list.pin in homeLayout
            }.associate { it.id to store.matches(it) }
            homeRows = withContext(Dispatchers.Default) {
                library.home(homeLayout, displays, sections, matches, state.shuffleSeed, language, tv = television)
            }
            return@LaunchedEffect
        }
        local = withContext(Dispatchers.Default) {
            LibraryBlock.entries.filter { it != LibraryBlock.Playlists || playlists != null }.associateWith { block ->
                ensureActive()
                if (block == LibraryBlock.Playlists) requireNotNull(playlists) else library.contents(block)
            }
        }
        filteredFiles = withContext(Dispatchers.Default) {
            sections.mapNotNull { section ->
                ensureActive()
                library.filtered(section)?.let { section.key to it }
            }.toMap()
        }
    }
    LaunchedEffect(account, state, wanted, saved, refresh, state.revision) {
        if (saved) return@LaunchedEffect
        val limit = Semaphore(3)
        for (block in wanted) if (block !in pages && block !in failed) launch {
            limit.withPermit {
                try {
                    val result = account.librarySection(block, model.layout)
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
        val scopeArtists = saved && expanded == LibraryBlock.Artists && !home && query == null
        val artistScope = if (scopeArtists) state.savedArtists else ArtistScope.Albums
        // Rebuild only this page. Search, Home and saved filter sections own their own scope.
        val data = when {
            home -> row?.page
            filterKey != null -> shelf?.grouped
            artistScope == ArtistScope.Albums -> contents[expanded]
            else -> {
                val files = offline?.songs
                var rows by remember(files, artistScope) { mutableStateOf<LibraryContents?>(null) }
                LaunchedEffect(files, artistScope, offline?.ready) {
                    if (files != null && offline?.ready == true) rows = withContext(Dispatchers.Default) {
                        DownloadedLibrary(files.map { it.track }, null, FeedbackLedger()).artistPage(artistScope)
                    }
                }
                rows
            }
        }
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
            if (television) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key(language[InterfaceLabel.Play]) { playRows(batch) }
                Key(language[InterfaceLabel.Shuffle]) { playRows(batch, shuffle = true) }
                Key(language[InterfaceLabel.SavedSelect]) { chooseTracks(TrackSelection(batch)) }
            } else Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(onClick = { playRows(batch) }, modifier = Modifier.weight(1f)) {
                    Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(language[InterfaceLabel.Play])
                }
                SecondaryButton(onClick = { playRows(batch, shuffle = true) }) {
                    Icon(painterResource(R.drawable.oh_shuffle), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(language[InterfaceLabel.Shuffle])
                }
            }
        }
        val titleText = selected?.pin?.title ?: row?.title ?: shelf?.name ?: layout.label(expanded, language)
        if (television) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key(language[InterfaceLabel.Back]) { state.back() }
                Text(titleText, Modifier.weight(1f), color = lime, maxLines = 2, style = MaterialTheme.typography.titleLarge)
            }
        } else {
            val eyebrow = when {
                selected != null -> when {
                    expanded == LibraryBlock.Genres || selected.pin.kind == Kind.Genre -> "Genre"
                    selected.pin.kind == Kind.Album -> "Album"
                    selected.pin.kind == Kind.Artist -> "Artist"
                    selected.pin.kind in listOf(Kind.Playlist, Kind.Smart, Kind.LocalSmart) -> "Playlist"
                    selected.pin.kind == Kind.Radio -> "Radio"
                    selected.pin.kind == Kind.Mix -> "Mix"
                    else -> layout.label(expanded, language)
                }
                saved -> language[InterfaceLabel.Downloads]
                else -> language[InterfaceLabel.Library]
            }
            SubpageHeader(
                title = titleText,
                backLabel = language[InterfaceLabel.Back],
                back = state::back,
                eyebrow = eyebrow,
                subtitle = if (selected != null && songs.isNotEmpty()) language.trackCount(songs.size) else null
            )
        }
        if (canFilterOffline && saved) OfflineLibraryNotice { showOffline(false) }
        shelf?.note?.let { Text(language[it], color = muted) }
        if (scopeArtists && state.selected == null) {
            Spacer(Modifier.height(8.dp))
            ArtistScopeChoices(artistScope, state::showArtists)
            Spacer(Modifier.height(8.dp))
        }
        val scroll = state.listPosition(expanded, state.selected ?: filterKey)
        LaunchedEffect(expanded, data, state.selected) {
            if (state.selected == null && data != null && state.focus != null) {
                val index = data.picks.indexOfFirst { it.pin.key == state.focus }
                if (index >= 0) scroll.scrollToItem(index + if (shelf == null) 0 else 1)
            }
        }
        LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            if (shelf != null && data != null && state.selected == null) item { actions(all) }
            when {
                !saved && expanded in failed -> item { Key(language[InterfaceLabel.Retry]) { failed.remove(expanded); refresh++ } }
                home && homeRows != null && row == null -> item { Text(language[InterfaceLabel.SavedEmpty]) }
                filterKey != null && shelf == null && data == null -> item { Text(language[InterfaceLabel.SavedChecking]) }
                shelf != null && shelf.count == 0 -> Unit
                query != null && hits != null && data == null -> item { Text("This download is no longer available.") }
                data == null && shelf == null -> item { Text(language[InterfaceLabel.SavedLoading]) }
                data?.count == 0 -> item { Text(language[data.note ?: InterfaceLabel.SavedNoMusic], color = muted) }
                songs.isNotEmpty() -> {
                    if (home && selected?.pin?.kind == Kind.Radio) item {
                        Text(language[InterfaceLabel.SavedRadioInfo], color = muted)
                    }
                    if (home && selected?.pin?.kind == Kind.Mix) item {
                        Text(language[InterfaceLabel.SavedMixInfo], color = muted)
                    }
                    val portrait = selected?.savedArtist
                    if (saved && store != null && portrait != null) item {
                        val artistRing = artistDownloadRingState(offline, portrait.id, portrait.title, songs)
                        Box(Modifier.wrapContentSize()) {
                            ArtistPicture(account, portrait.title, 88.dp, television, null, artist = portrait,
                                saved = store, cachedAlbum = songs.first().albumId)
                            if (artistRing != null) DownloadProgressRing(artistRing, Modifier.align(Alignment.BottomEnd), size = 22.dp)
                        }
                    }
                    if (selected?.pin?.kind == Kind.Album) {
                        val ring = if (store != null) albumDownloadRingState(offline, selected.pin.id.removePrefix("id:"), songs) else null
                        val badge = formatCodecBadge(songs, compact = false)
                        if (ring != null || badge != null) item {
                            Row(
                                modifier = Modifier.padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                if (ring != null) DownloadProgressRing(ring, size = 22.dp)
                                if (badge != null) CodecBadgePill(badge)
                            }
                        }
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
                                    leading = if (television || !saved) null else ({ QueueCover(player, track, 44, cacheOnly = true) }),
                                    hold = if (television) ({ chooseTracks(TrackSelection(songs, i)) }) else hold) { playRows(songs, i) }
                                if (television) Key(language[InterfaceLabel.MorePick]) { more(track) }
                                else AlbumIcon(language[InterfaceLabel.QueueMoreFor].replace("{song}", track.title),
                                    R.drawable.oh_ellipsis_vertical, raised = false) { more(track) }
                            }
                        }
                    }
                }
                state.selected != null -> item { Text("This download is no longer available.") }
                data != null -> items(data.count) { i ->
                    val event = data.listens.getOrNull(i)
                    val pick = data.picks.getOrNull(i)
                    val ring = if (store != null && pick != null) {
                        val id = pick.pin.id.removePrefix("id:")
                        when (pick.pin.kind) {
                            Kind.Album -> albumDownloadRingState(offline, id, pick.tracks)
                            Kind.Artist -> artistDownloadRingState(offline, id, pick.pin.title, pick.tracks)
                            else -> null
                        }
                    } else null
                    val badge = if (showBadges && pick != null && pick.pin.kind == Kind.Album) {
                        codecBadgeForPick(pick, offline, compact = true)
                    } else null
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val album = event?.albumID ?: pick?.tracks?.firstOrNull()?.albumId
                        if (saved && store != null && pick != null && pick.pin.isCollection && (pick.art.parts.isNotEmpty() || pick.pin.hasCoverEditor))
                            CollectionCover(account, pick.art.parts, Modifier.size(44.dp), cacheOnly = store, pin = pick.pin)
                        else if (!album.isNullOrBlank() || (saved && pick?.pin?.kind == Kind.Artist))
                            Box(Modifier.size(44.dp)) {
                                Cover(account, album.orEmpty(), Modifier.fillMaxSize(), store,
                                    artist = if (saved) pick?.savedArtist else null, cacheOnly = saved)
                                if (ring != null) DownloadProgressRing(ring, Modifier.align(Alignment.BottomEnd), size = 16.dp)
                            }
                        else if (!saved && event?.tile != null) Cover(account, "", Modifier.size(44.dp), tile = event.tile)
                        val subtitle = if (pick?.pin?.kind == Kind.Track) pick.pin.detail else language.trackCount(pick?.tracks?.size ?: 0)
                        MusicRow(event?.title ?: pick?.pin?.title.orEmpty(), event?.detail ?: subtitle, false, playedAtMs = event?.playedAtMs) {
                            activate(expanded, data, i, filterKey)
                        }
                        if (badge != null) CodecBadgePill(badge, Modifier.padding(horizontal = 4.dp), subtle = true)
                        if (event != null) ListenOptions(event, television, listen)
                    }
                }
            }
        }
        return
    }
    if (query != null) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (television) Key(language[InterfaceLabel.Back], click = closeSearch)
            else SubpageBackButton(language[InterfaceLabel.Back], closeSearch)
            OutlinedTextField(query, { state.search(it, scope) }, singleLine = true,
                modifier = Modifier.weight(1f).remoteSearchNavigation(television),
                label = { Text(language[InterfaceLabel.SearchDownloads]) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { model.rememberSearch(query, scope?.destination ?: Destination.All) }))
            if (query.isNotEmpty()) {
                if (television) Key(language[InterfaceLabel.Clear]) { state.search("", scope) }
                else SubpagePillButton(language[InterfaceLabel.Clear], { state.search("", scope) }, icon = R.drawable.oh_x)
            }
        }
        Spacer(Modifier.height(6.dp))
        LazyRow(Modifier.ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                if (television) Key(language[InterfaceLabel.SavedAll], scope == null) { state.search(query, null) }
                else SubpagePillButton(language[InterfaceLabel.SavedAll], { state.search(query, null) }, active = scope == null)
            }
            for (category in DownloadSearch.categories) item {
                if (television) Key(language[category.heading], scope == category) { state.search(query, category) }
                else SubpagePillButton(language[category.heading], { state.search(query, category) }, active = scope == category)
            }
        }
        val recent = model.searches.rows.filter { it.destination == Destination.All || it.downloadCategory != null }
        if (query.isBlank() && recent.isNotEmpty()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Heading(language[InterfaceLabel.SavedRecentSearches])
                Spacer(Modifier.weight(1f))
                Key(language[InterfaceLabel.SavedClearHistory]) { model.clearSearches() }
            }
            LazyRow(Modifier.ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(recent) { _, hint ->
                    Box(Modifier.widthIn(max = 240.dp)) {
                        Row {
                            MusicRow(hint.term, hint.downloadCategory?.let { language[it.heading] } ?: language[InterfaceLabel.SavedAll], false) {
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
        if (results == null) Text(language[InterfaceLabel.SavedChecking], color = muted)
        else if (results.isEmpty()) Text(language[InterfaceLabel.SavedNoResults], color = muted)
        else LazyColumn(Modifier.weight(1f), state = state.scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            for (category in DownloadSearch.categories) {
                val page = results[category] ?: continue
                val count = if (scope == null) minOf(page.count, 4) else page.count
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Heading(language[category.heading] + " · " + page.count)
                        Spacer(Modifier.weight(1f))
                        if (count < page.count) Key(language[InterfaceLabel.SavedSeeAll]) { state.search(query, category) }
                    }
                }
                items(count, key = { page.picks[it].pin.key }) { i ->
                    val pick = page.picks[i]
                    val song = page.songs.getOrNull(i)
                    val ring = if (store != null) {
                        val id = pick.pin.id.removePrefix("id:")
                        when (pick.pin.kind) {
                            Kind.Album -> albumDownloadRingState(offline, id, pick.tracks)
                            Kind.Artist -> artistDownloadRingState(offline, id, pick.pin.title, pick.tracks)
                            else -> null
                        }
                    } else null
                    SelectionCell(matches[category], i) { hold ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (store != null && pick.pin.isCollection)
                                CollectionCover(account, pick.art.parts, Modifier.size(44.dp), store, pick.pin)
                            else Box(Modifier.size(44.dp)) {
                                Cover(account, song?.albumId ?: pick.tracks.firstOrNull()?.albumId.orEmpty(),
                                    Modifier.fillMaxSize(), store, artist = pick.savedArtist, cacheOnly = true)
                                if (ring != null) DownloadProgressRing(ring, Modifier.align(Alignment.BottomEnd), size = 16.dp)
                            }
                            val subtitle = DownloadSearch.subtitle(pick)
                            MusicRow(pick.pin.title, subtitle, song != null && player.current?.id == song.id,
                                hold = if (song == null) null else if (television) ({ chooseTracks(TrackSelection(page.songs, i)) }) else hold) {
                                model.rememberSearch(query, scope?.destination ?: Destination.All)
                                activate(category, page, i)
                            }
                            if (song != null) {
                                if (television) Key(language[InterfaceLabel.MorePick]) { more(song) }
                                else AlbumIcon(language[InterfaceLabel.QueueMoreFor].replace("{song}", song.title),
                                    R.drawable.oh_ellipsis_vertical, raised = false) { more(song) }
                            }
                        }
                    }
                }
            }
        }
        return
    }
    if (showAllHome != null) {
        var playedPin by remember(state, store) { mutableStateOf<String?>(null) }
        val forcedOffline by player.preferences.offlineOnly.collectAsState()
        val offlineSongs = offline?.songs.orEmpty()
        val downloadedCount = remember(offlineSongs) { offlineSongs.count { !it.cached } }
        val cachedCount = remember(offlineSongs) { offlineSongs.count { it.cached } }
        val playableOfflineTracks = remember(offlineSongs) { offlineSongs.map { it.track }.distinctBy { it.id } }
        val guestDj by player.guestDJ.collectAsState()
        LazyColumn(Modifier.weight(1f), state = state.scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item {
                if (television) {
                    Heading(language[InterfaceLabel.SavedHome])
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (!account.offlineOnly) Key(language[InterfaceLabel.SavedShowAll], click = showAllHome)
                        Key(language[InterfaceLabel.Downloads]) { browse(Destination.Downloads) }
                        Key(language[InterfaceLabel.SearchDownloads], click = searchDownloads)
                        if (model.canEdit) Key(language[InterfaceLabel.SavedEditHome], click = edit)
                    }
                } else {
                    PageTitle(false, language[InterfaceLabel.Home])
                    if (!account.offlineOnly) OfflineLibraryNotice(showAllHome)
                    OfflineHomeSummaryCard(
                        downloadedCount = downloadedCount,
                        cachedCount = cachedCount,
                        ready = offline?.ready == true,
                        forcedOffline = forcedOffline,
                        offlineDjActive = guestDj == GuestDJMode.OfflineLocal,
                        hasPlayableTracks = playableOfflineTracks.isNotEmpty(),
                        onShuffleOffline = {
                            val batch = store?.selection(playableOfflineTracks, null)?.tracks ?: playableOfflineTracks
                            if (batch.isNotEmpty()) player.playShuffled(batch)
                        },
                        onStartOfflineDj = {
                            player.setGuestDJ(GuestDJMode.OfflineLocal)
                            val current = player.current
                            val currentOfflineReady = current != null && playableOfflineTracks.any { it.id == current.id }
                            if (current == null || !currentOfflineReady) {
                                val batch = store?.selection(playableOfflineTracks, null)?.tracks ?: playableOfflineTracks
                                if (batch.isNotEmpty()) player.playShuffled(batch)
                            } else if (!player.player.isPlaying && !player.player.playWhenReady) {
                                player.resume()
                            }
                        },
                        onGoOnline = {
                            player.setOfflineOnly(false)
                            showAllHome()
                        }
                    )
                }
                if (homeRows == null) Text(language[InterfaceLabel.SavedChecking], color = muted)
                else if (homeRows.isNullOrEmpty()) {
                    if (television) Text(language[InterfaceLabel.SavedEmptyTV], color = muted)
                    else {
                        Text(language[InterfaceLabel.SavedEmptyHome], color = muted)
                        DirectoryLink(language[InterfaceLabel.SavedOffline], R.drawable.oh_download) { browse(Destination.Downloads) }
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
                    Box(Modifier.weight(1f)) { PageTitle(false, language[InterfaceLabel.Library]) }
                    if (canFilterOffline) LibraryOfflineFilter(saved, ::showOffline)
                    if (saved) PhoneIcon(language[InterfaceLabel.SearchDownloads], R.drawable.oh_search, searchDownloads)
                    if (model.canEdit) PhoneIcon(language[InterfaceLabel.SavedEditLibrary], R.drawable.oh_pencil, edit)
                }
                if (canFilterOffline && saved) OfflineLibraryNotice { showOffline(false) }
                Spacer(Modifier.height(8.dp))
            }
            for (block in layout.visible.take(layout.toolsIndex)) item(key = block.key) {
                DirectoryLink(layout.label(block, language), block.icon, category = block.category) { enter(block) }
            }
            item {
                Spacer(Modifier.height(20.dp))
                DirectoryLink(language[InterfaceLabel.SavedMixBuilder], R.drawable.oh_audio_lines) {
                    mixes(if (saved) MixSource.Downloads else MixSource.Library)
                }
                DirectoryLink(language[InterfaceLabel.PlayQueue], R.drawable.oh_list_music,
                    subtitle = if (saved) null else language[InterfaceLabel.QueueServices]) { browse(Destination.Queue) }
                if (!saved && !account.offlineOnly) DirectoryLink(language[InterfaceLabel.SavedJams], R.drawable.oh_users_round) { showJam = true }
                if (queues != null) DirectoryLink(language[InterfaceLabel.SavedQueues],
                    R.drawable.oh_list_video) { queues(saved) }
                if (store != null) {
                    DirectoryLink(language[InterfaceLabel.SavedOffline], R.drawable.oh_download) { browse(Destination.Downloads) }
                }
                if (!saved) DirectoryLink(language[InterfaceLabel.DiscoverYear], R.drawable.oh_calendar_days, click = year)
                for (block in layout.visible.drop(layout.toolsIndex)) {
                    DirectoryLink(layout.label(block, language), block.icon) { enter(block) }
                }
                if (!saved && model.canEdit && model.filters.isNotEmpty()) DirectoryLink(language[InterfaceLabel.SavedFilters], R.drawable.oh_sliders_horizontal, click = manage)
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
                Box(Modifier.weight(1f)) { PageTitle(television, language[InterfaceLabel.Library]) }
                if (canFilterOffline) LibraryOfflineFilter(saved, ::showOffline)
                if (!saved) PageAction(television, language[InterfaceLabel.Refresh], R.drawable.oh_refresh_cw) {
                    previous.putAll(pages)
                    pages.clear()
                    failed.clear()
                    refresh++
                }
                if (model.canEdit) PageAction(television, if (television) language[InterfaceLabel.EditCommand] else language[InterfaceLabel.SavedEditLibrary], R.drawable.oh_pencil, edit)
            }
            if (canFilterOffline && saved) OfflineLibraryNotice { showOffline(false) }
            ShortcutGrid(television) {
                if (store != null) {
                    if (television && !account.offlineOnly) LibraryShortcut(television, if (saved) language[InterfaceLabel.SavedShowAll] else language[InterfaceLabel.SavedOnly],
                        if (saved) R.drawable.oh_library_big else R.drawable.oh_download) { state.reset(); state.saved = !saved }
                    LibraryShortcut(television, if (television) language[InterfaceLabel.Downloads] else language[InterfaceLabel.SavedOffline], R.drawable.oh_download) { browse(Destination.Downloads) }
                    if (saved) LibraryShortcut(television, language[InterfaceLabel.SearchDownloads], R.drawable.oh_search, click = searchDownloads)
                }
                if (!saved) {
                    if (television) Key(language[InterfaceLabel.Search]) { browse(Destination.All) }
                    if (!layout.linksByDefault) {
                        LibraryShortcut(television, language[InterfaceLabel.SavedFavorites], R.drawable.oh_heart) { browse(Destination.Favorites) }
                        LibraryShortcut(television, language[InterfaceLabel.NavPlaylists], R.drawable.oh_list_music) { browse(Destination.Playlists) }
                    }
                    if (model.canEdit && (television || model.filters.isNotEmpty())) LibraryShortcut(television, language[InterfaceLabel.SavedFilters], R.drawable.oh_sliders_horizontal, click = manage)
                    LibraryShortcut(television, language[InterfaceLabel.SavedMixBuilder], R.drawable.oh_audio_lines) { mixes(MixSource.Library) }
                    if (!television && !account.offlineOnly) LibraryShortcut(false, language[InterfaceLabel.SavedJams], R.drawable.oh_users_round) { showJam = true }
                    LibraryShortcut(television, language[InterfaceLabel.DiscoverYear], R.drawable.oh_calendar_days, click = year)
                }
                if (!television && saved) LibraryShortcut(false, language[InterfaceLabel.SavedMixBuilder], R.drawable.oh_audio_lines) {
                    mixes(MixSource.Downloads)
                }
                if (!television) LibraryShortcut(false, language[InterfaceLabel.PlayQueue], R.drawable.oh_list_music) { browse(Destination.Queue) }
                if (queues != null) {
                    val focus = remember { FocusRequester() }
                    Box(Modifier.focusRequester(focus)) {
                        LibraryShortcut(television, language[InterfaceLabel.SavedQueues], R.drawable.oh_list_end) {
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
            if (saved && !canFilterOffline) Text(language[InterfaceLabel.SavedMusicTitle], color = lime)
        }
        for (position in 0..layout.visible.size) {
            if (saved) for (section in positions[position].orEmpty()) {
                val display = checkNotNull(section.library).style(section.kind, television)
                val files = filteredFiles[section.key]
                item(key = section.key) {
                    FilteredSectionHeading(section, television) {
                        state.reset()
                        state.saved = true
                        state.filtered = section.key
                        state.block = LibraryBlock.Tracks
                    }
                    if (display.preview) {
                        if (files == null) Text(language[InterfaceLabel.SavedChecking], color = muted)
                        else files.note?.let { Text(language[it], color = muted) }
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
                LibrarySection(television, block, layout.label(block, language)) {
                    val destination = block.destination
                    state.filtered = null
                    state.from = block
                    if (saved || destination == null) {
                        state.saved = saved
                        state.block = block
                    } else browse(destination)
                }
                if (display.preview) {
                    if (!saved && (block in failed || pages[block]?.playlistsIncomplete == true)) {
                        Key(language[InterfaceLabel.Retry] + " " + layout.label(block, language)) {
                            pages.remove(block)?.let { previous[block] = it }
                            failed.remove(block)
                            refresh++
                        }
                    } else if (!saved && block in previous) Text(language[InterfaceLabel.DiscoverRefresh], color = muted)
                    else if (data == null) Text(language[InterfaceLabel.SavedLoading], color = muted)
                    else if (data.count == 0) Text(language[data.note ?: InterfaceLabel.SavedNoMusic], color = muted)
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

@Composable
private fun OfflineHomeSummaryCard(
    downloadedCount: Int,
    cachedCount: Int,
    ready: Boolean,
    forcedOffline: Boolean,
    offlineDjActive: Boolean,
    hasPlayableTracks: Boolean,
    onShuffleOffline: () -> Unit,
    onStartOfflineDj: () -> Unit,
    onGoOnline: () -> Unit
) {
    val cardShape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .phonePanel(panel, cardShape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, cardShape)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                painterResource(R.drawable.oh_download),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = lime
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Ready offline",
                    color = lettering,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    "$downloadedCount downloaded · $cachedCount cached",
                    color = muted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (forcedOffline) {
                TextButton(onClick = onGoOnline) {
                    Text("Go online", color = lime, fontWeight = FontWeight.SemiBold)
                }
            }
        }
        when {
            hasPlayableTracks -> {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PrimaryButton(onClick = onShuffleOffline) {
                        Icon(painterResource(R.drawable.oh_shuffle), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Shuffle offline", fontWeight = FontWeight.SemiBold)
                    }
                    SecondaryButton(onClick = onStartOfflineDj) {
                        Icon(painterResource(R.drawable.oh_headphones), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Start Offline Picks",
                            color = if (offlineDjActive) lime else lettering,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            ready -> {
                Text(
                    "Download albums or playlists from your library, or enable Playback cache in Settings to stream and keep songs ready offline.",
                    color = muted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}
