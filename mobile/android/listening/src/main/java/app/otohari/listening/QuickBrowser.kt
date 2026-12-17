package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.home.PinButton
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private class QuickShuffleRequest(val play: LibraryPlayer.PlayRequest, val start: QuickSelection)
private class QueuePick(val origin: Long, val title: String, val tracks: List<Track>, val mix: Boolean = false)

@Composable
internal fun QuickBrowser(account: DroppedNeedle.Session, library: LibraryPlayer, song: Track, home: HomeModel,
                          state: MutableState<QuickHistory>, expired: () -> Unit, foreground: Boolean = true,
                          savePlaylist: ((List<Track>) -> Unit)? = null, close: (Boolean) -> Unit) {
    val language = LocalLanguage.current.active
    var history by state
    var loading by remember(account) { mutableStateOf<QuickMusic?>(null) }
    var screen by remember(account) { mutableStateOf<QuickMusic.Screen?>(null) }
    screen?.let { current ->
        fun dismiss() { screen = null }
        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (current) {
                QuickMusic.Screen.Choices -> DiscoverChoicesScreen(account, "", true, expired, close = ::dismiss)
                QuickMusic.Screen.Requests -> RequestList(account, library, true, foreground, expired, ::dismiss)
                QuickMusic.Screen.WeeklySettings -> WeeklySettings(account, true, expired, ::dismiss)
                QuickMusic.Screen.WeeklyPicks -> WeeklyPicks(account, library, true, foreground,
                    WeeklyTab.Week, null, expired, open = { pin -> loading = QuickMusic.fromPin(pin) },
                    played = { close(true) }, close = ::dismiss)
                QuickMusic.Screen.Year -> YearReview(account, library, home, 0, true, foreground, expired, { pin ->
                    dismiss()
                    loading = QuickMusic.fromPin(pin)
                }, ::dismiss)
            }
        }
        return
    }
    var shuffle by remember { mutableStateOf<QuickShuffleRequest?>(null) }
    var retry by remember { mutableStateOf<QuickMusic?>(null) }
    var adding by remember { mutableStateOf<QueuePick?>(null) }
    var notice by remember { mutableStateOf("") }
    var activeSample by remember { mutableStateOf<CatalogItem?>(null) }
    activeSample?.let { SampleDialog(it, library, true, expired) { activeSample = null } }
    val station by library.stationStatus.collectAsState()
    val page = history.current
    val query = page.query.orEmpty()
    val searching = page.query != null && loading == null && retry == null
    val rows = if (history.atRoot) remember(song, home.layout, home.filters, home.displays) {
        listOf(QuickMusic.fromSong(song)) + QuickMusic.shortcuts(home.layout, home.filters, home.displays)
    } else remember(page.id, home.layout.pins) { page.visibleRows(home.layout.pins) }
    val recent = if (searching) remember(query, home.searches) { page.recent(home.searches) } else emptyList()
    val playlist = savePlaylist.takeUnless { account.offlineOnly }
    val canAdd = station == null || playlist != null
    val destination = page.destination(rows, !canAdd, recent)
    fun back() {
        notice = ""
        when {
            shuffle != null -> shuffle = null
            adding != null -> adding = null
            loading != null -> loading = null
            retry != null -> retry = null
            else -> history.back()?.let { history = it } ?: close(false)
        }
    }
    BackHandler { back() }
    LaunchedEffect(shuffle) {
        val request = shuffle ?: return@LaunchedEffect
        try {
            val chosen = request.start.shuffledStart(account)
            ensureActive()
            if (shuffle !== request) return@LaunchedEffect
            if (library.acceptPlay(request.play)) {
                library.playShuffled(chosen.tracks, chosen.next, server = true)
                close(true)
            } else notice = "Shuffle canceled. Try again."
        } catch (cancel: CancellationException) { throw cancel }
          catch (_: SessionExpired) { ensureActive(); if (shuffle === request) expired() }
          catch (_: Exception) { ensureActive(); if (shuffle === request) notice = "Couldn’t shuffle. Try again." }
        if (shuffle === request) shuffle = null
    }
    LaunchedEffect(loading) {
        val folder = loading ?: return@LaunchedEffect
        try {
            val result = folder.read(account, home.layout, discover = home.discover, filters = home.filters, displays = home.displays,
                playing = song, libraryLayout = home.library, includeSamples = true)
            ensureActive()
            if (loading !== folder) return@LaunchedEffect
            if (page.query != null) folder.searchHint?.let { home.rememberSearch(it.term, it.destination, it.scope) }
            if (result.opened != null || result.picks.isNotEmpty()) {
                home.refreshDailyMixes(result.picks, result.opened)
                home.rememberArt(result.picks, result.opened, result.mix?.tracks.orEmpty(), result.mix)
            }
            history = history.open(folder, result.rows, opened = result.opened)
        } catch (cancel: CancellationException) { throw cancel }
          catch (_: SessionExpired) { ensureActive(); if (loading === folder) expired() }
          catch (e: QuickMenuNotice) {
              ensureActive()
              if (loading !== folder) return@LaunchedEffect
              history = history.open(folder, emptyList(), e.text)
          }
          catch (e: SoundUnavailable) {
              ensureActive()
              if (loading !== folder) return@LaunchedEffect
              history = history.open(folder, emptyList(), e.message ?: folder.emptyMessage)
          }
          catch (_: Exception) { ensureActive(); if (loading === folder) retry = folder }
        ensureActive()
        if (loading === folder) loading = null
    }
    Row(Modifier.fillMaxSize().padding(28.dp), horizontalArrangement = Arrangement.spacedBy(40.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(0.85f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("NOW PLAYING", color = lime, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Box(Modifier.weight(1f, fill = false)) { Cover(account, song, Modifier.aspectRatio(1f)) }
            Text(song.title, fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artist, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Key("Back to controls") { close(false) }
            if (!history.atRoot && loading == null && shuffle == null && adding == null) {
                Key("Start over") { history = QuickHistory(); notice = ""; retry = null }
            }
        }
        key(page.id, loading, retry, searching, adding, shuffle, if (page.followsPins) home.layout.pins else null) {
            val target = remember { FocusRequester() }
            Column(Modifier.weight(1.2f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((loading ?: retry)?.title ?: page.title, Modifier.weight(1f), fontSize = 24.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (loading == null && shuffle == null && retry == null && !searching && adding == null) {
                        Box(if (destination == QuickTarget.Search) Modifier.focusRequester(target) else Modifier) {
                            Key("Search") { notice = ""; history = history.beginSearch() }
                        }
                        Spacer(Modifier.width(10.dp))
                    }
                    val busy = loading != null || shuffle != null
                    Box(if (busy) Modifier.focusRequester(target) else Modifier) {
                        Key(if (busy || adding != null || searching) "Cancel" else "Back", click = ::back)
                    }
                }
                if (notice.isNotEmpty()) Text(notice, color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val pick = adding
                when {
                    searching -> QuickSearch(query, recent, destination, target, !account.offlineOnly,
                        edit = { history = history.editQuery(it) }, clear = home::clearSearches) { focus, folder ->
                        history = history.remember(focus)
                        loading = folder
                    }
                    pick != null -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(pick.title, color = lime, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(pick.tracks.singleOrNull()?.artist ?: (pick.tracks.size.toString() + " tracks"), color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (pick.mix) Text(if (playlist == null) "Skip songs already in the queue."
                            else "Queue skips songs already queued. Playlists get the whole mix.", color = muted)
                        fun add(placement: QueuePlacement) {
                            if (adding == null) return
                            val tracks = if (pick.mix) unqueuedMixTracks(pick.tracks, library.queue) else pick.tracks
                            notice = when {
                                pick.origin != library.queueID || station != null -> "Queue changed or unavailable. Try again."
                                tracks.isEmpty() -> "These songs are already in the queue."
                                library.enqueueQuick(pick.origin, tracks, placement) -> "Queued · " + pick.title
                                else -> "Queue changed or unavailable. Try again."
                            }
                            adding = null
                        }
                        Box(Modifier.focusRequester(target)) { Key("Play next") { add(QueuePlacement.Next) } }
                        Key("Add to Up Next") { add(QueuePlacement.UpNext) }
                        Key("Add to queue") { add(QueuePlacement.End) }
                        if (playlist != null) Key("Add to playlist") { playlist(pick.tracks) }
                    }
                    shuffle != null -> Text("Shuffling…", color = muted)
                    loading != null -> Text("Loading…", color = muted)
                    retry != null -> {
                        Text("Couldn’t load music.", color = muted)
                        Box(Modifier.focusRequester(target)) { Key("Retry") { loading = retry; retry = null } }
                    }
                    rows.isEmpty() -> {
                        Text(page.empty, color = muted)
                        Box(if (destination == QuickTarget.Back) Modifier.focusRequester(target) else Modifier) {
                            Key("Go back", click = ::back)
                        }
                    }
                    else -> Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (page.start != null || page.tracks.isNotEmpty()) {
                            val start = page.start
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(if (destination == QuickTarget.Play) Modifier.focusRequester(target) else Modifier) {
                                    Key(if (page.rows.any { it.sample != null }) "Play " + page.tracks.size else "Play all") {
                                        history = history.remember(QuickTarget.Play)
                                        library.play(start?.tracks ?: page.tracks, 0, start?.next)
                                        close(true)
                                    }
                                }
                                Box(if (destination == QuickTarget.Shuffle) Modifier.focusRequester(target) else Modifier) {
                                    Key("Shuffle") {
                                        history = history.remember(QuickTarget.Shuffle)
                                        if (start == null) {
                                            library.playShuffled(page.tracks)
                                            close(true)
                                        } else {
                                            notice = ""
                                            shuffle = QuickShuffleRequest(library.requestPlay(), start)
                                        }
                                    }
                                }
                                if (start == null && canAdd) {
                                    Box(if (destination == QuickTarget.QueueAll) Modifier.focusRequester(target) else Modifier) {
                                        Key((if (playlist == null) "+ Queue " else "Add ") + page.tracks.size) {
                                            notice = ""
                                            history = history.remember(QuickTarget.QueueAll)
                                            if (station != null) playlist?.invoke(page.tracks)
                                            else adding = QueuePick(library.queueID, page.title, page.tracks)
                                        }
                                    }
                                }
                            }
                        }
                        rows.forEachIndexed { index, row ->
                            val sample = row.sample
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                var focused by remember { mutableStateOf(false) }
                                Button(onClick = {
                                    notice = ""
                                    history = history.rememberRow(index, rows)
                                    val choice = row.selection
                                    if (sample != null) {
                                        if (library.preview.open(sample, row.weekly)) activeSample = sample
                                        else notice = if (library.listeningAlong.value != null) language[InterfaceLabel.SampleJam]
                                            else language[InterfaceLabel.SampleUnavailable]
                                    } else if (row.folder?.screen != null) screen = row.folder?.screen
                                    else if (choice == null) loading = row.folder
                                    else {
                                        val radio = choice.station
                                        if (radio == null) library.play(choice.tracks, choice.index, choice.next)
                                        else library.startStation(radio, choice.tracks, choice.index)
                                        close(true)
                                    }
                                }, modifier = Modifier.weight(1f)
                                    .then(if (destination == QuickTarget.Row(index)) Modifier.focusRequester(target) else Modifier)
                                    .onFocusChanged { focused = it.isFocused },
                                    colors = ButtonDefaults.buttonColors(if (focused) lime else panel, if (focused) ink else lettering)) {
                                    Column(Modifier.weight(1f)) {
                                        Text(row.title, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        if (row.detail.isNotBlank()) Text(row.detail, color = if (focused) ink else muted,
                                            fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    if (sample != null) Text(language[InterfaceLabel.PreviewMusic], fontSize = 15.sp)
                                    else Text(if (row.folder != null) "›" else "▶", fontSize = 18.sp)
                                }
                                val explore = row.explore
                                if (explore != null) {
                                    Box(if (destination == QuickTarget.Explore(index)) Modifier.focusRequester(target) else Modifier) {
                                        LabeledKey(row.exploreLabel, row.exploreLabel + " " + row.title + " · " + row.detail) {
                                            history = history.remember(QuickTarget.Explore(index))
                                            notice = ""
                                            loading = explore
                                        }
                                    }
                                } else row.homePin?.let { pin ->
                                    PinButton(pin, home, if (pin.kind == Kind.Track) " song" else "") { title, click ->
                                        LabeledKey(title, title + " · " + pin.title) {
                                            if (page.followsPins) history = history.remember(QuickTarget.Row(index))
                                            click()
                                        }
                                    }
                                }
                                if (canAdd) row.selection?.let { choice ->
                                    Box(if (destination == QuickTarget.Row(index, true)) Modifier.focusRequester(target) else Modifier) {
                                        val label = when {
                                            playlist == null -> if (choice.startsMix) "+ Mix" else "+ Queue"
                                            station != null -> "Playlist"
                                            choice.startsMix -> "Add mix"
                                            else -> "Add"
                                        }
                                        LabeledKey(label, label + " · " + row.title) {
                                            history = history.remember(QuickTarget.Row(index, true))
                                            notice = ""
                                            val songs = if (choice.startsMix) choice.tracks else listOf(choice.song)
                                            if (station != null) playlist?.invoke(songs)
                                            else adding = QueuePick(library.queueID,
                                                if (choice.startsMix) page.title else choice.song.title, songs, choice.startsMix)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // Wait for the list to lay out. A fast response can retire Cancel in the same frame.
            val pending = loading
            LaunchedEffect(Unit) {
                withFrameNanos { }
                ensureActive()
                if (history.current.id == page.id && loading === pending) target.requestFocus()
            }
        }
    }
}

@Composable
private fun QuickSearch(query: String, recent: List<SearchHint>, destination: QuickTarget, target: FocusRequester, online: Boolean,
                        edit: (String) -> Unit, clear: () -> Unit, open: (QuickTarget, QuickMusic) -> Unit) {
    val input = remember { FocusRequester() }
    val first = remember { FocusRequester() }
    val all = remember(query) { QuickMusic.searchAll(query) }
    val catalog = remember(query, online) { if (online) QuickMusic.catalog(query) else null }
    val link = SongLink.present(query)
    val top = when {
        all != null -> QuickTarget.All
        catalog != null -> QuickTarget.Catalog
        else -> recent.firstOrNull()?.let { QuickTarget.Recent(it.key) }
    }
    fun focus(place: QuickTarget): Modifier {
        val row = if (place == top) Modifier.focusRequester(first).focusProperties { up = input } else Modifier
        return if (place == destination) row.focusRequester(target) else row
    }
    OutlinedTextField(query, edit, singleLine = true, label = { Text("Search your library") },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { if (all != null) open(QuickTarget.All, all) }),
        modifier = Modifier.fillMaxWidth().focusRequester(input).then(focus(QuickTarget.Query))
            .focusProperties { if (top != null) down = first }.remoteSearchNavigation(true))
    if (link && catalog == null) Text(if (online) "Unsupported song link. Search by title and artist instead."
        else "Go online to look up song links.")
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (all != null) {
            Box(focus(QuickTarget.All)) {
                Key("Artists, albums and tracks") { open(QuickTarget.All, all) }
            }
            QuickMusic.searchBlocks.chunked(2).forEach { pair ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    pair.forEach { block ->
                        val place = QuickTarget.Category(block)
                        Box(Modifier.weight(1f).then(focus(place))) {
                            Key(block.title) { open(place, QuickMusic.Search(query, block)) }
                        }
                    }
                }
            }
        }
        if (catalog != null) {
            Text(if (link) "DN may contact the music provider to identify this song."
                else "DN may send this search to MusicBrainz.", color = muted)
            Box(focus(QuickTarget.Catalog)) {
                Key(if (link) "Look up song" else "Search beyond library") { open(QuickTarget.Catalog, catalog) }
            }
        }
        if (recent.isNotEmpty()) {
            Text("Recent searches", color = lime, fontWeight = FontWeight.Bold)
            recent.forEach { hint ->
                val place = QuickTarget.Recent(hint.key)
                Box(focus(place)) {
                    Key(hint.label + " · " + hint.term) {
                        QuickMusic.repeatSearch(hint)?.let { open(place, it) }
                    }
                }
            }
            if (query.isBlank()) Key("Clear history") {
                input.requestFocus()
                clear()
            }
        }
    }
}
