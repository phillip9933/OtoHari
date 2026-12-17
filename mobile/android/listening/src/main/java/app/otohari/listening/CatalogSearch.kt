package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.semantics.contentDescription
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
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

@Composable
internal fun ColumnScope.CatalogSearch(account: DroppedNeedle.Session, player: LibraryPlayer, query: String,
                                       initial: CatalogArtist?, television: Boolean, expired: () -> Unit,
                                       open: (Pin) -> Unit, play: (List<Track>, Int) -> Unit,
                                       addRecording: (CatalogRecording) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val showRequests = serverRequestsAllowed
    val receipts = remember(query) { mutableStateMapOf<String, String>() }
    var confirm by remember(query) { mutableStateOf<CatalogRecording?>(null) }
    var selected by remember { mutableStateOf(initial) }
    var result by remember(account, query) { mutableStateOf<CatalogMatches?>(null) }
    val scroll = rememberLazyListState()
    var restoreFocus by remember(account, query) { mutableStateOf<FocusRequester?>(null) }
    val previousFocus = remember { FocusRequester() }
    val nextFocus = remember { FocusRequester() }
    var onPrevious by remember { mutableStateOf(false) }
    var onNext by remember { mutableStateOf(false) }
    var requested by remember(account, query) { mutableStateOf<CatalogPage?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    fun go(page: CatalogPage?) {
        requested = page
        retry++
    }
    BackHandler(onBack = close)
    LaunchedEffect(account, query, retry) {
        if (initial != null) return@LaunchedEffect
        loading = true
        failed = false
        try {
            val matches = account.catalogSearch(query, requested)
            ensureActive()
            if (matches.page != result?.page) scroll.requestScrollToItem(0)
            restoreFocus = when {
                onNext && matches.next == null && matches.page?.previous != null -> previousFocus
                onPrevious && matches.page?.previous == null && matches.next != null -> nextFocus
                else -> null
            }
            result = matches
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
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
        ArtistCatalog(account, artist, player, television, initial == null, expired, open, play) {
            if (initial == null) selected = null else close()
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        val back = remember { FocusRequester() }
        Box(Modifier.focusRequester(back)) { Key("Back", click = close) }
        LaunchedEffect(Unit) { if (television) back.requestFocus() }
        Text(if (SongLink.present(query)) "Song matches" else "Beyond your library", fontWeight = FontWeight.Bold, color = lime, modifier = Modifier.weight(1f))
        if (!loading) Key(if (failed) "Retry" else "Refresh") { retry++ }
    }
    Text(query, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (!SongLink.present(query)) {
        val current = result?.page
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Top", current == null) { go(null) }
            CatalogBucket.entries.forEach { bucket ->
                Key(bucket.name, current?.bucket == bucket) { go(CatalogPage(bucket)) }
            }
        }
        current?.let { page ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                page.previous?.let { previous ->
                    Box(Modifier.focusRequester(previousFocus).onFocusChanged { onPrevious = it.isFocused }) {
                        Key("Previous") { go(previous) }
                    }
                }
                Text("Page " + page.number, color = muted)
                result?.next?.let { next ->
                    Box(Modifier.focusRequester(nextFocus).onFocusChanged { onNext = it.isFocused }) {
                        Key("Next") { go(next) }
                    }
                }
            }
        }
    }
    if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (failed) Text(if (result == null) "Couldn’t search the catalog. Check your connection or server version."
        else "Couldn’t load the results. Showing the previous list.")
    val matches = result ?: return
    if (matches.incomplete) Text("Some results are unavailable or still loading. Refresh to check again.", color = muted)
    matches.notice?.let { Text(it, color = muted) }
    if (matches.notice == null && matches.local.isEmpty() && matches.collections.isEmpty() && matches.artists.isEmpty() && matches.items.isEmpty() && !loading)
        Text("No catalog results.", color = muted)
    confirm?.let { song ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Request song?") },
            text = { Text("Request “${song.title}” by ${song.artist} on your DN server?") },
            dismissButton = { SongCancelKey(television, "Cancel") { confirm = null } },
            confirmButton = {
                Key("Request") {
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
            })
    }
    LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(vertical = 16.dp)) {
        if (matches.local.isNotEmpty() || matches.collections.isNotEmpty()) item { Heading("In your library") }
        itemsIndexed(matches.collections) { _, pin ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(pin.title, fontWeight = FontWeight.Bold)
                    if (pin.detail.isNotBlank()) Text(pin.detail, color = muted)
                }
                Key("Open") { open(pin) }
            }
        }
        itemsIndexed(matches.local) { index, song ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(song.title, fontWeight = FontWeight.Bold)
                    Text(listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "), color = muted)
                }
                Key("Play") { if (matches.page == null) play(listOf(song), 0) else play(matches.local, index) }
            }
        }
        if (matches.artists.isNotEmpty()) item { Heading("Artists") }
        itemsIndexed(matches.artists, key = { _, artist -> artist.id }) { _, artist ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(account, "", Modifier.size(if (television) 76.dp else 52.dp), tile = "artist:" + artist.id)
                Column(Modifier.weight(1f)) {
                    Text(artist.name, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (artist.detail.isNotBlank()) Text(artist.detail, color = muted)
                    if (artist.local != null) Text("In library", color = lime)
                }
                Key("View") { selected = artist }
            }
        }
        itemsIndexed(matches.items) { index, item ->
            if (matches.items.getOrNull(index - 1)?.kind != item.kind)
                Heading(if (item.kind == CatalogKind.Album) "Albums" else "Tracks")
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(item.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOf(item.artist, item.context, if (showRequests && item.requested) "Requested" else "")
                        .filter { it.isNotBlank() }.joinToString(" · "), color = muted)
                }
                Column {
                    if (!loading) SampleButton(item, player, television, expired)
                    CatalogDetails(account, player, item, television, expired)
                }
            }
            item.recording?.let { song ->
                if (showRequests && song.canRequest && receipts[song.id] == null) Key("Request song") { confirm = song }
                else if (!item.requested) receipts[song.id]?.let { Text(it, color = lime) }
                Key("Add to playlist") { addRecording(song) }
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
