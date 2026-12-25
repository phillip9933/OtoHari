package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.PreviewState
import androidx.media3.common.Player
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged

@Composable
internal fun SongCancelKey(television: Boolean, label: String, cancel: () -> Unit) {
    val focus = remember { FocusRequester() }
    Box(Modifier.focusRequester(focus)) { Key(label, click = cancel) }
    if (television) FocusRemoteAction(focus)
}

// A new dialog can start in touch mode even when a remote opened it.
@Composable
internal fun FocusRemoteAction(focus: FocusRequester) {
    val view = androidx.compose.ui.platform.LocalView.current
    LaunchedEffect(view, focus) {
        withFrameNanos { }
        if (view.isInTouchMode) view.requestFocusFromTouch()
        focus.requestFocus()
    }
}

// A lookup is scoped to one approved visit. Leaving it discards even the shared link.
internal class CatalogVisit(initial: CatalogArtist?, val scope: kotlinx.coroutines.CoroutineScope) {
    val receipts = mutableStateMapOf<String, String>()
    var selected by mutableStateOf(initial)
    var artistVisit: ArtistCatalogVisit? = null
    var result by mutableStateOf<CatalogMatches?>(null)
    var onlineResult: Boolean? = null
    val scroll = LazyListState()
    val categories = androidx.compose.foundation.ScrollState(0)
    var returnSong: Int? = null
    var returnArtist: String? = null
}

@Composable
private fun CatalogKey(title: String, restore: Boolean, restored: () -> Unit, click: () -> Unit) {
    val target = remember { FocusRequester() }
    Box(Modifier.focusRequester(target)) { Key(title, click = click) }
    if (restore) LaunchedEffect(target) {
        withFrameNanos { }
        target.requestFocus()
        restored()
    }
}

@Composable
internal fun ColumnScope.CatalogSearch(account: DroppedNeedle.Session, player: LibraryPlayer, query: String,
                                       initial: CatalogArtist?, television: Boolean, expired: () -> Unit,
                                       open: (Pin) -> Unit, play: (List<Track>, Int) -> Unit,
                                       addRecording: (CatalogRecording) -> Unit, actions: ArtistSelectionActions,
                                       visit: CatalogVisit, dock: (@Composable ColumnScope.() -> Unit)? = null,
                                       close: () -> Unit) {
    val scope = visit.scope
    val forcedOffline by player.preferences.offlineOnly.collectAsState()
    val route = rememberConnection()
    val online = !account.offlineOnly && !forcedOffline && player.downloads?.online != false &&
        route != DeviceReport.Connection.Offline
    val store = player.downloads
    val downloadsState = store?.status?.collectAsState()?.value
    val feedbackState = store?.feedback?.collectAsState()?.value
    val showRequests = serverRequestsAllowed && online
    val receipts = visit.receipts
    var confirm by remember(query) { mutableStateOf<CatalogRecording?>(null) }
    if (!online && confirm != null) confirm = null
    var selected by visit::selected
    var result by visit::result
    val scroll = visit.scroll
    var restoreFocus by remember(account, query) { mutableStateOf<FocusRequester?>(null) }
    val previousFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }
    var onPrevious by remember { mutableStateOf(false) }
    var onNext by remember { mutableStateOf(false) }
    var requested by remember(account, query) { mutableStateOf(result?.page) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(result == null) }
    var failed by remember { mutableStateOf(false) }
    fun go(page: CatalogPage?) {
        requested = page
        retry++
    }
    BackHandler(onBack = close)
    LaunchedEffect(account, query, retry, online, downloadsState?.ready, downloadsState?.songs, downloadsState?.index, feedbackState) {
        val modeChanged = visit.onlineResult != null && visit.onlineResult != online
        val localChanged = !online && visit.onlineResult == false
        if (initial != null || (!modeChanged && !localChanged && retry == 0 && result != null)) return@LaunchedEffect
        loading = true
        failed = false
        try {
            val page = if (modeChanged) requested?.copy(offset = 0)?.also { requested = it } else requested
            val matches = if (online) {
                account.catalogSearch(query, page)
            } else {
                val ready = if (store != null) {
                    if (store.status.value.ready) store.status.value else store.status.first { it.ready }
                } else null
                val localLibrary = if (store != null && ready != null) {
                    DownloadedLibrary(ready.songs.map { it.track }, ready.index,
                        store.feedback.value, ready.played.orEmpty())
                } else null
                val smartMatches = if (store != null) {
                    actions.layout.smart.associate { it.id to store.matches(it) }
                } else emptyMap()
                withContext(Dispatchers.Default) {
                    QuickMusic.offlineCatalogSearch(query, localLibrary, page, actions.layout.smart, smartMatches)
                }
            }
            ensureActive()
            if (matches.page != result?.page) scroll.requestScrollToItem(0)
            restoreFocus = when {
                onNext && matches.next == null && matches.page?.previous != null -> previousFocus
                onPrevious && matches.page?.previous == null && matches.next != null -> nextFocus
                else -> null
            }
            visit.onlineResult = online
            result = matches
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); if (online) expired() else failed = true }
        catch (_: Exception) { ensureActive(); failed = true }
        finally { if (isActive) loading = false }
    }
    // Publish the list and finish loading together. Only move focus once the
    // replacement paging button is attached, outside the network error path.
    LaunchedEffect(restoreFocus) {
        if (television && selected == null) restoreFocus?.requestFocus()
        restoreFocus = null
    }
    selected?.let { artist ->
        if (!online) {
            if (initial == null) {
                LaunchedEffect(artist) { selected = null }
                return
            }
            Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Key("Back") { close() }
                Text(artist.name, fontWeight = FontWeight.Bold, color = lettering)
                Text("Go online to view artist catalog releases.", color = muted)
                artist.local?.let { localPin ->
                    Key("Open in library") { open(localPin) }
                }
            }
            return
        }
        val chart = visit.artistVisit ?: ArtistCatalogVisit().also { visit.artistVisit = it }
        ArtistCatalog(account, artist, player, television, initial == null, expired, open, play, actions, chart, dock) {
            visit.artistVisit = null
            if (initial == null) selected = null else close()
        }
        return
    }
    if (!television) PhoneEdgeBack(visit)
    val titleText = if (SongLink.present(query)) "Song matches" else if (!online) "Downloaded matches" else "Beyond your library"
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val back = remember { FocusRequester() }
            Box(Modifier.focusRequester(back)) { Key("Back", click = close) }
            LaunchedEffect(Unit) {
                if (visit.returnSong == null && visit.returnArtist == null) back.requestFocus()
            }
            Text(titleText, fontWeight = FontWeight.Bold, color = lime, modifier = Modifier.weight(1f))
            if (!loading) Key(if (failed) "Retry" else "Refresh") { retry++ }
        }
        Text(query, maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = close)
            Column(Modifier.weight(1f)) {
                Text(titleText, Modifier.semantics { heading() }, color = lettering,
                    style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(query, color = muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (!loading) PhoneIcon(if (failed) "Retry" else "Refresh", R.drawable.oh_refresh_cw) { retry++ }
        }
    }
    if (!SongLink.present(query)) {
        val current = result?.page
        Row(Modifier.ownHorizontalDrag().horizontalScroll(visit.categories).padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (television) {
                Key("Top", current == null) { go(null) }
                CatalogBucket.entries.forEach { bucket ->
                    Key(bucket.name, current?.bucket == bucket) { go(CatalogPage(bucket)) }
                }
            } else {
                FilterChip(current == null, onClick = { go(null) }, label = { Text("Top") }, border = null, colors = phoneChipColors())
                CatalogBucket.entries.forEach { bucket ->
                    FilterChip(current?.bucket == bucket, onClick = { go(CatalogPage(bucket)) },
                        label = { Text(bucket.name) }, border = null, colors = phoneChipColors())
                }
            }
        }
        current?.let { page ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                page.previous?.let { previous ->
                    Box(Modifier.focusRequester(previousFocus).onFocusChanged { onPrevious = it.isFocused }) {
                        if (television) Key("Previous") { go(previous) }
                        else SecondaryButton(onClick = { go(previous) }, shape = RoundedCornerShape(10.dp)) { Text("Previous") }
                    }
                }
                Text("Page " + page.number, color = muted)
                result?.next?.let { next ->
                    Box(Modifier.focusRequester(nextFocus).onFocusChanged { onNext = it.isFocused }) {
                        if (television) Key("Next") { go(next) }
                        else SecondaryButton(onClick = { go(next) }, shape = RoundedCornerShape(10.dp)) { Text("Next") }
                    }
                }
            }
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failed) Text(if (result == null) "Couldn’t search the catalog. Check your connection or server version."
        else "Couldn’t load the results. Showing the previous list.", color = muted)
    val matches = result ?: return
    if (matches.incomplete) Text("Some results are unavailable or still loading. Refresh to check again.", color = muted)
    matches.notice?.let { Text(it, color = muted) }
    if (matches.notice == null && matches.local.isEmpty() && matches.collections.isEmpty() && matches.artists.isEmpty() && matches.items.isEmpty() && !loading)
        Text(if (!online) "No downloaded results." else "No catalog results.", color = muted)
    if (online) confirm?.let { song ->
        val sendRequest: () -> Unit = {
            confirm = null
            if (receipts[song.id] == null) {
                receipts[song.id] = "Requesting…"
                scope.launch {
                    receipts[song.id] = try { account.requestRecording(song) }
                    catch (e: CancellationException) { throw e }
                    catch (_: SessionExpired) { expired(); return@launch }
                    catch (_: Exception) { "Couldn’t confirm. Check Requests before trying again." }
                }
            }
        }
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Request song?") },
            text = { Text("Request “${song.title}” by ${song.artist} on your DN server?") },
            dismissButton = {
                if (television) SongCancelKey(true, "Cancel") { confirm = null }
                else TextButton(onClick = { confirm = null }) { Text("Cancel") }
            },
            confirmButton = {
                if (television) Key("Request", click = sendRequest)
                else PrimaryButton(onClick = sendRequest) { Text("Request", fontWeight = FontWeight.Bold) }
            })
    }
    GuideList(scroll, dock, gap = 10.dp, bottom = 20.dp) {
        if (matches.local.isNotEmpty() || matches.collections.isNotEmpty()) item { Heading("In your library") }
        itemsIndexed(matches.collections) { _, pin ->
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(pin.title, fontWeight = FontWeight.Bold)
                        if (pin.detail.isNotBlank()) Text(pin.detail, color = muted)
                    }
                    Key("Open") { open(pin) }
                }
            } else {
                Surface(onClick = { open(pin) }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(painterResource(if (pin.kind == Kind.Artist) R.drawable.oh_user_round else R.drawable.oh_disc_3),
                            null, Modifier.size(22.dp), tint = lime)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(pin.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (pin.detail.isNotBlank()) Text(pin.detail, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        SecondaryButton(onClick = { open(pin) }, shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Open") }
                    }
                }
            }
        }
        itemsIndexed(matches.local) { index, song ->
            val playTrack: () -> Unit = { if (matches.page == null) play(listOf(song), 0) else play(matches.local, index) }
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(song.title, fontWeight = FontWeight.Bold)
                        Text(listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "), color = muted)
                    }
                    CatalogKey("Play", visit.returnSong == index, { visit.returnSong = null }) {
                        visit.returnSong = index
                        playTrack()
                    }
                }
            } else {
                Surface(onClick = playTrack, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(account, song.albumId, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)),
                            downloads = store, cacheOnly = !online, song = song)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(song.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "),
                                color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        PrimaryButton(onClick = playTrack, modifier = Modifier.heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                            Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Play", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
        if (matches.artists.isNotEmpty()) item { Heading("Artists") }
        itemsIndexed(matches.artists, key = { _, artist -> artist.id }) { _, artist ->
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Cover(account, "", Modifier.size(76.dp), tile = "artist:" + artist.id, cacheOnly = !online)
                    Column(Modifier.weight(1f)) {
                        Text(artist.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (artist.detail.isNotBlank()) Text(artist.detail, color = muted)
                        if (artist.local != null) Text("In library", color = lime)
                    }
                    CatalogKey("View", visit.returnArtist == artist.id, { visit.returnArtist = null }) {
                        visit.returnArtist = artist.id
                        selected = artist
                    }
                }
            } else {
                Surface(onClick = { selected = artist }, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Cover(account, "", Modifier.size(52.dp).clip(RoundedCornerShape(26.dp)), tile = "artist:" + artist.id, cacheOnly = !online)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(artist.name, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (artist.detail.isNotBlank()) Text(artist.detail, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (artist.local != null) Text("In library", color = lime, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                        }
                        SecondaryButton(onClick = { selected = artist }, shape = RoundedCornerShape(10.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("View") }
                    }
                }
            }
        }
        itemsIndexed(matches.items) { index, item ->
            if (matches.items.getOrNull(index - 1)?.kind != item.kind)
                Heading(if (item.kind == CatalogKind.Album) "Albums" else "Tracks")
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(item.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(item.artist, item.context, if (showRequests && item.requested) "Requested" else "")
                            .filter { it.isNotBlank() }.joinToString(" · "), color = muted)
                    }
                    if (online) Column {
                        if (!loading) SampleButton(item, player, true, expired)
                        CatalogDetails(account, player, item, true, expired)
                    }
                }
                if (online) item.recording?.let { song ->
                    if (showRequests && song.canRequest && receipts[song.id] == null) Key("Request song") { confirm = song }
                    else if (!item.requested) receipts[song.id]?.let { Text(it, color = lime) }
                    Key("Add to playlist") { addRecording(song) }
                }
            } else {
                var showingDetails by remember(item) { mutableStateOf(false) }
                if (online && showingDetails && item.kind == CatalogKind.Album && item.group != null) {
                    CatalogAlbumDialog(account, player, item, false, expired) { showingDetails = false }
                }
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth().then(
                            if (online && item.kind == CatalogKind.Album && item.group != null) Modifier.clickable { showingDetails = true } else Modifier
                        ), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val tile = item.group?.let { "group:$it" }
                            if (tile != null) Cover(account, "", Modifier.size(54.dp).clip(RoundedCornerShape(8.dp)), tile = tile, cacheOnly = !online)
                            else Icon(painterResource(if (item.kind == CatalogKind.Album) R.drawable.oh_disc_3 else R.drawable.oh_eighth_note),
                                null, Modifier.size(28.dp), tint = lime)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(item.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOf(item.artist, item.context, if (showRequests && item.requested) "Requested" else "")
                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                    color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (!loading && online) SampleButton(item, player, false, expired, headphones = true)
                        }
                        if (online) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (item.kind == CatalogKind.Album && item.group != null) {
                                SecondaryButton(onClick = { showingDetails = true }, shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Details") }
                            }
                            item.recording?.let { song ->
                                if (showRequests && song.canRequest && receipts[song.id] == null) {
                                    PrimaryButton(onClick = { confirm = song }, modifier = Modifier.heightIn(min = 40.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                                        Text("Request song", fontWeight = FontWeight.Bold)
                                    }
                                } else if (!item.requested) receipts[song.id]?.let {
                                    Text(it, color = lime, style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.align(Alignment.CenterVertically))
                                }
                                SecondaryButton(onClick = { addRecording(song) }, shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                                    Icon(painterResource(R.drawable.oh_list_plus), null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Add to playlist")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.SampleTransport(player: LibraryPlayer, state: PreviewState, television: Boolean, expired: () -> Unit) {
    val preview = player.preview
    BackHandler { preview.close() }
    LaunchedEffect(state.expired) { if (state.expired) { preview.close(); expired() } }
    val item = state.item
    val language = LocalLanguage.current.active
    // A media key can pause the original song while a failed or empty preview stays open.
    // In that case the sample itself emits no new state.
    val queue = player.player
    fun canResume() = player.current != null && !queue.playWhenReady
    val resumeQueue by produceState(canResume(), queue) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { value = canResume() }
        }
        queue.addListener(listener)
        value = canResume()
        awaitDispose { queue.removeListener(listener) }
    }
    val list = rememberLazyListState()
    val scroll = rememberCoroutineScope()
    LaunchedEffect(state.item, state.index) {
        if (!television) list.scrollToItem(0)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (television) SongCancelKey(true, language[InterfaceLabel.Close]) { preview.close() }
        Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_headphones), null, Modifier.size(20.dp), tint = lime)
        Text(language[item.previewLabel], Modifier.weight(1f), color = lime,
            style = MaterialTheme.typography.labelLarge)
        if (television && resumeQueue) {
            Key(language[InterfaceLabel.ResumeQueue]) { preview.close(); player.resume() }
        }
        if (!television) AlbumIcon(language[InterfaceLabel.Close], R.drawable.oh_x, raised = false) { preview.close() }
    }
    // Keep TV playback visible without scrolling the focused sample out of view.
    if (television) SampleNowPlaying(player, state, true)
    LazyColumn(Modifier.weight(1f, fill = false).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(8.dp),
        contentPadding = PaddingValues(vertical = 6.dp)) {
        if (!television) item { SampleNowPlaying(player, state, false) }
        if (state.clips.size > 1) {
            item {
                HorizontalDivider(color = muted.copy(alpha = .28f))
                Text(language[InterfaceLabel.AvailablePreviews], Modifier.padding(top = 8.dp), color = muted, style = MaterialTheme.typography.labelLarge)
            }
            itemsIndexed(state.clips) { index, sample ->
                val selected = index == state.index
                val label = sample.rowTitle(index)
                val detail = listOfNotNull(sample.role?.let { language[it] },
                    sample.artist.takeIf { it.isNotBlank() && !it.equals(item.artist, ignoreCase = true) }
                ).joinToString(" · ").ifBlank { null }
                var focused by remember { mutableStateOf(false) }
                val text = if (focused) MaterialTheme.colorScheme.onPrimary else if (selected) lime else lettering
                Surface(onClick = {
                    preview.select(index)
                    // Replaying the selected row doesn't change the index or rerun the effect.
                    if (selected && !television) scroll.launch { list.scrollToItem(0) }
                }, modifier = Modifier.fillMaxWidth()
                    .onFocusChanged { focused = it.isFocused }.semantics { this.selected = selected },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                    color = when {
                        focused -> lime
                        selected -> lime.copy(alpha = .12f)
                        else -> androidx.compose.ui.graphics.Color.Transparent
                    }) {
                    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(androidx.compose.ui.res.painterResource(if (selected) R.drawable.oh_audio_lines else R.drawable.oh_play),
                            null, Modifier.size(17.dp), tint = if (focused || selected) text else muted)
                        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                            Text(if (television) listOfNotNull(label, detail).joinToString(" · ") else label,
                                color = text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (!television && detail != null) Text(detail, color = if (focused) text else muted, style = MaterialTheme.typography.bodySmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
    if (!television && resumeQueue) {
        TextButton(onClick = { preview.close(); player.resume() }) {
            Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_list_music), null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(language[InterfaceLabel.ResumeQueue])
        }
    }
}

@Composable
private fun SampleNowPlaying(player: LibraryPlayer, state: PreviewState, television: Boolean) {
    val preview = player.preview
    val item = state.item
    val language = LocalLanguage.current.active
    val clip = state.clips.getOrNull(state.index)
    val title = clip?.title?.ifBlank { null } ?: item.title
    val artist = clip?.artist?.ifBlank { null } ?: item.artist
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                maxLines = if (television) 1 else 2, overflow = TextOverflow.Ellipsis)
            val album = item.title.takeIf { item.kind == CatalogKind.Album && it != title }
            Text(listOfNotNull(artist.takeIf { it.isNotBlank() }, album).joinToString(" · "),
                color = muted, maxLines = if (television) 1 else 2, overflow = TextOverflow.Ellipsis)
        }
        when {
            state.loading -> {
                LinearProgressIndicator(Modifier.fillMaxWidth(), trackColor = muted.copy(alpha = .28f))
                Text(language[InterfaceLabel.FindingSample], color = muted)
            }
            state.failed -> {
                Text(language[InterfaceLabel.SampleFailed])
                Key(language[InterfaceLabel.TryAgain]) { preview.select(state.index) }
            }
            state.clips.isEmpty() -> Text(language[InterfaceLabel.SampleMissing])
            else -> {
                val fraction = if (state.length > 0) state.position.toFloat() / state.length else 0f
                val action = language[if (state.playing) InterfaceLabel.Pause else InterfaceLabel.Play]
                if (television) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth(),
                        trackColor = muted.copy(alpha = .28f))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Key(language[InterfaceLabel.SampleBackward]) { preview.skipSeconds(-5) }
                        Key(action) { preview.toggle() }
                        Key(language[InterfaceLabel.SampleForward]) { preview.skipSeconds(5) }
                        Spacer(Modifier.weight(1f))
                        Text(clockText(state.position) + " / " + clockText(state.length), color = muted)
                    }
                } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledIconButton(onClick = preview::toggle, modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(containerColor = actionFill, contentColor = actionInk)) {
                        Icon(androidx.compose.ui.res.painterResource(if (state.playing) R.drawable.oh_pause_filled
                            else R.drawable.oh_play_filled), action)
                    }
                    Column(Modifier.weight(1f)) {
                        Slider(fraction, preview::seek, modifier = Modifier.fillMaxWidth()
                            .semantics { contentDescription = language[InterfaceLabel.SamplePosition] },
                            colors = SliderDefaults.colors(inactiveTrackColor = muted.copy(alpha = .28f)))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(clockText(state.position), color = muted, style = MaterialTheme.typography.labelMedium)
                            Text(clockText(state.length), color = muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}
