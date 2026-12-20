package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.home.PinButton
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.Explore(account: DroppedNeedle.Session, player: LibraryPlayer, television: Boolean,
                                 guide: DiscoverGuide?, initial: ExploreSection, initialPeriod: ChartPeriod,
                                 cursors: List<String>, changePage: (List<String>) -> Unit,
                                 model: HomeModel, started: () -> Unit,
                                 expired: () -> Unit, open: (Pin) -> Unit, play: (List<Track>, Int) -> Unit,
                                 add: (List<Track>) -> Unit, trackActions: (Track) -> Unit, recommendationsChanged: () -> Unit, close: () -> Unit) {
    var history by remember(guide) { mutableStateOf(false) }
    var feedback by remember(guide) { mutableStateOf<Recommendation?>(null) }
    var batch by remember(guide) { mutableStateOf<GuideBatch?>(null) }
    var section by remember { mutableStateOf(initial) }
    var editingCities by remember { mutableStateOf(false) }
    var seenAttempt by remember { mutableIntStateOf(0) }
    var seenFailed by remember { mutableStateOf(false) }
    var period by remember { mutableStateOf(initialPeriod) }
    var nextCursor by remember { mutableStateOf<String?>(null) }
    var offsets by remember(section, period) { mutableStateOf(listOf(0)) }
    var revision by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<CatalogArtist?>(null) }
    var result by remember(section, period, offsets, cursors) { mutableStateOf<ExplorePage?>(null) }
    var loading by remember(section, period, offsets, cursors) { mutableStateOf(true) }
    var pending by remember(section, period, offsets, revision) { mutableStateOf<ExploreItem?>(null) }
    var missing by remember(section, period, offsets, revision) { mutableStateOf<ExploreItem?>(null) }
    var stationRequest by remember { mutableStateOf<LibraryPlayer.PlayRequest?>(null) }
    val starting = stationRequest != null
    var songRequest by remember { mutableStateOf<LibraryPlayer.PlayRequest?>(null) }
    var notice by remember { mutableStateOf("") }
    val genre = guide?.genre
    val genreFocus = remember { FocusRequester() }
    var focusGenre by remember(cursors) { mutableStateOf(television && genre != null) }
    val numbered = guide == null && section.chart
    fun turn(next: List<String>) { changePage(next); revision++ }
    fun back() { if (cursors.isNotEmpty()) turn(cursors.dropLast(1)) else close() }
    val scroll = key(section, period, offsets, cursors) { rememberLazyListState() }
    BackHandler { back() }
    LaunchedEffect(section, period, offsets, revision, cursors) {
        loading = true
        try {
            nextCursor = null
            val data = when {
                genre != null -> account.genrePage(genre, cursors.lastOrNull()?.toInt() ?: 0)
                guide == null -> account.explore(section, period, offsets.last())
                cursors.isEmpty() -> account.guidePage(guide)
                else -> {
                    val releases = account.artistReleases(cursors.last().ifEmpty { null })
                    currentCoroutineContext().ensureActive()
                    require(releases.cursor !in cursors)
                    nextCursor = releases.cursor
                    ExplorePage(releases.items, null, "New from your artists · " + releases.total + " releases")
                }
            }
            currentCoroutineContext().ensureActive()
            result = data
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { currentCoroutineContext().ensureActive(); result = null }
        finally { if (isActive) loading = false }
    }
    LaunchedEffect(result, guide, seenAttempt) {
        seenFailed = false
        if (guide != null) return@LaunchedEffect
        val fullList = result?.seenSection ?: return@LaunchedEffect
        try { account.markFollowingSeen(fullList) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { ensureActive(); seenFailed = true }
    }
    LaunchedEffect(pending, revision) {
        val entry = pending ?: return@LaunchedEffect
        missing = null
        try {
            if (entry.canPlay || entry.canLookUp) {
                val request = songRequest ?: return@LaunchedEffect
                val track = account.guideTrack(entry)
                ensureActive()
                if (pending !== entry || !player.acceptPlay(request)) return@LaunchedEffect
                if (track == null) missing = entry else play(listOf(track), 0)
            } else {
                val pin = account.libraryAlbum(requireNotNull(entry.album))
                ensureActive()
                open(pin)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { ensureActive(); missing = entry }
        finally { if (isActive && pending === entry) pending = null }
    }
    LaunchedEffect(stationRequest) {
        val station = guide?.station ?: return@LaunchedEffect
        val request = stationRequest ?: return@LaunchedEffect
        notice = ""
        try {
            val tracks = account.open(station).tracks
            ensureActive()
            if (stationRequest !== request || !player.acceptPlay(request)) return@LaunchedEffect
            if (tracks.isEmpty()) notice = "No playable library tracks for this station."
            else {
                model.rememberArt(emptyList(), station, tracks)
                player.startStation(Station(station), tracks)
                started()
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { ensureActive(); notice = "Couldn’t start this station. Try again." }
        finally { if (isActive && stationRequest === request) stationRequest = null }
    }
    if (history) {
        DiscoverChoicesScreen(account, "", television, expired) {
            history = false
            revision++
        }
        return
    }
    feedback?.let { pick ->
        RecommendationFeedback(account, pick, television, expired) { changed ->
            feedback = null
            if (changed) recommendationsChanged()
        }
        return
    }
    batch?.let {
        ReviewGuide(it, account, player, television, expired, add) { batch = null }
        return
    }
    if (editingCities) {
        ConcertCities(account, television, expired) { saved ->
            editingCities = false
            if (saved) { result = null; revision++ }
        }
        return
    }
    selected?.let { artist ->
        ArtistCatalog(account, artist, player, television, true, expired, open, play) {
            selected = null
            if (section == ExploreSection.Following) revision++
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (television) Key("Back") { back() }
        else IconButton(onClick = ::back) {
            Icon(painterResource(R.drawable.oh_arrow_left), LocalLanguage.current.active[InterfaceLabel.Back], tint = lettering)
        }
        Text(guide?.title ?: "Charts & following", color = lime, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (genre != null || guide == null || cursors.isNotEmpty()) {
            if (television) Key("Refresh") { revision++ }
            else IconButton({ revision++ }) { Icon(painterResource(R.drawable.oh_refresh_cw), "Refresh", tint = lettering) }
        }
    }
    if (guide != null && (guide.block == DiscoverBlock.TopPicks || guide.canRefreshDeck)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("My answers") { history = true }
            if (guide.canRefreshDeck) RefreshDeck(account, guide, expired, recommendationsChanged)
        }
    }
    val batches = remember(result) { GuideBatch.choices(result?.items.orEmpty()) }
    LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        if (guide != null) item {
            if (genre != null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.focusRequester(genreFocus)) {
                        Key("Library tracks") { open(genre) }
                    }
                    if (focusGenre) LaunchedEffect(cursors) {
                        withFrameNanos { }
                        genreFocus.requestFocus()
                        focusGenre = false
                    }
                    genre.libraryRadio?.let { radio -> Key("Genre radio") { open(radio) } }
                    PinButton(genre, model) { label, click -> Key(label, click = click) }
                }
                if (cursors.isNotEmpty()) Key("Previous page") { back() }
            }
            guide.station?.let { station ->
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (pending == null) Key(if (starting) "Cancel" else "Start station", !starting) {
                        stationRequest = if (starting) null else player.requestPlay()
                    }
                    if (!starting) Key("View station queue") { open(station) }
                    PinButton(station, model) { title, click -> Key(title, click = click) }
                }
                Text("Station playback uses songs from your library.", color = muted)
                if (notice.isNotEmpty()) Text(notice, color = muted)
            }
            if (guide.releases) {
                if (cursors.isEmpty()) Key("All new releases") { turn(listOf("")) }
                else Key(if (cursors.size > 1) "Previous page" else "Back to highlights") { back() }
            }
        } else if (!television) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    PhoneChoice("Section", ExploreSection.entries, section, { it.title }) { section = it }
                }
                if (section.chart) Box(Modifier.weight(1f)) {
                    PhoneChoice("Period", ChartPeriod.entries, period, { it.title }) { period = it }
                }
            }
        } else item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in ExploreSection.entries) Key(option.title, section == option) { section = option }
            }
            if (section.chart) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in ChartPeriod.entries) Key(option.title, period == option) { period = option }
            }
        }
        if (guide == null && section == ExploreSection.Concerts) item {
            Key("Concert cities") { editingCities = true }
        }
        if (seenFailed && result?.seenSection == section) item {
            Text("Couldn’t mark this list as seen.", color = muted)
            Key("Retry") { seenAttempt++ }
        }
        if (offsets.size > 1) item { Key("Previous page") { offsets = offsets.dropLast(1) } }
        val page = result
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (page == null) {
            if (!loading) item { Text("Couldn’t load this section. Check your connection or server version.") }
            return@LazyColumn
        }
        if (page.notice.isNotBlank()) item { Text(page.notice, color = muted) }
        if (page.items.isEmpty() && (section != ExploreSection.Concerts || page.notice.isBlank())) item {
            Text("Nothing here yet.", color = muted)
        }
        if (!loading && pending == null && !starting) itemsIndexed(batches) { _, choice ->
            MenuAction(television, R.drawable.oh_list_checks, choice.title) { batch = choice }
        }
        itemsIndexed(page.items) { index, row ->
            page.heading(index)?.let { Heading(it) }
            if (!television) {
                val single = guide != null && page.items.size == 1 && genre == null && guide.station == null
                PhoneGuideEntry(account, player, row, single,
                    if (numbered) offsets.last().toLong() + index + 1 else null,
                    pending === row, starting || pending != null && pending !== row, expired, open,
                    artist = { selected = it }, feedback = { feedback = it }, more = trackActions,
                    playSong = { play(listOf(it), 0) }) {
                    if (pending === row) pending = null
                    else {
                        if (row.canPlay || row.canLookUp) songRequest = player.requestPlay()
                        pending = row
                    }
                }
                if (missing === row) Text(if (row.canPlay || row.canLookUp)
                    "Couldn’t verify a single library copy. Try Search." else "Couldn’t open this album. Try again.", color = muted)
                return@itemsIndexed
            }
            val album = row.album
            val artist = row.artist
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (numbered) Text((offsets.last().toLong() + index + 1).toString(), color = muted)
                row.tile?.let { Cover(account, "", Modifier.size(if (television) 76.dp else 52.dp), tile = it) }
                Column(Modifier.weight(1f)) {
                    Text(row.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (row.subtitle.isNotEmpty()) Text(row.subtitle, color = muted)
                    if (row.note.isNotEmpty()) Text(row.note, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                when {
                    starting -> Unit
                    pending === row -> Key("Cancel") { pending = null }
                    pending != null -> Unit
                    row.canLookUp -> Column {
                        Key("Play if owned") { songRequest = player.requestPlay(); pending = row }
                        row.trackPreview?.let { sample -> SampleButton(sample, player, television, expired) }
                    }
                    row.canPlay -> Column {
                        Key("Play") { songRequest = player.requestPlay(); pending = row }
                        Key("Album") { open(requireNotNull(row.local)) }
                    }
                    artist != null -> Key("Artist") { selected = artist }
                    row.local != null -> Key("Open") { open(requireNotNull(row.local)) }
                    row.trackPreview != null -> SampleButton(requireNotNull(row.trackPreview), player, television, expired)
                    album == null -> Unit
                    album.owned -> Column {
                        Key("Open") { pending = row }
                        row.libraryPreview?.let { SampleButton(it, player, television, expired) }
                    }
                    else -> Column {
                        if (album.sample.artist.isNotEmpty()) SampleButton(album.sample, player, television, expired)
                        CatalogDetails(account, player, album.sample, television, expired)
                    }
                }
            }
            row.recommendation?.let { pick ->
                if (pending == null && !starting) Key("Feedback") { feedback = pick }
            }
            if (missing === row) Text(if (row.canLookUp) "Couldn’t verify a single library copy. Try Search."
                else if (row.canPlay) "Couldn’t match that recording. Open the album to choose a track."
                else "Couldn’t open this copy. Refresh to check your library.", color = muted)
        }
        if (page.hasJamBase) item {
            val browser = LocalUriHandler.current
            var plainCredit by remember { mutableStateOf(false) }
            if (television || plainCredit) Text("Concert data by JamBase · jambase.com", color = muted)
            else Key("Concert data by JamBase ↗") {
                try { browser.openUri("https://www.jambase.com/") }
                catch (_: IllegalArgumentException) { plainCredit = true }
                catch (_: SecurityException) { plainCredit = true }
            }
        }
        nextCursor?.let { next -> item { Key("Next page") { turn(cursors + next) } } }
        page.next?.let { next -> item {
            Key("Next page") {
                if (genre != null) turn(cursors + next.toString()) else offsets = offsets + next
            }
        } }
    }
}

// Only resolve a single opened recording. Scrolling a chart must not fan out into song searches.
@Composable
private fun PhoneGuideEntry(account: DroppedNeedle.Session, player: LibraryPlayer, item: ExploreItem,
                            single: Boolean, rank: Long?, pending: Boolean, disabled: Boolean,
                            expired: () -> Unit, open: (Pin) -> Unit, artist: (CatalogArtist) -> Unit,
                            feedback: (Recommendation) -> Unit, more: (Track) -> Unit,
                            playSong: (Track) -> Unit, resolve: () -> Unit) {
    val song = item.canLookUp || item.canPlay
    val album = item.album
    val sample = item.trackPreview ?: item.libraryPreview ?: album?.takeIf { !it.owned }?.sample
    var details by remember(item) { mutableStateOf(false) }
    var match by remember(item) { mutableStateOf<Track?>(null) }
    var attempt by remember(item) { mutableIntStateOf(0) }
    var checking by remember(item, single, attempt) { mutableStateOf(single && song) }
    if (single && song) LaunchedEffect(account, item, attempt) {
        try { match = account.guideTrack(item) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { /* Leave manual retry and preview available. */ }
        finally { checking = false }
    }
    val track = match
    val local = item.local
    val action: (() -> Unit)? = when {
        disabled || checking -> null
        pending -> resolve
        track != null -> ({ playSong(track) })
        single && song -> ({ attempt++ })
        song -> resolve
        local != null -> ({ open(local) })
        item.artist != null -> ({ artist(requireNotNull(item.artist)) })
        album?.owned == true -> resolve
        album?.group != null -> ({ details = true })
        else -> null
    }
    val label = when {
        pending -> "Cancel"
        song -> if (single && track == null) "Check library" else "Play"
        item.artist != null -> "View artist"
        album != null -> "View album"
        else -> "Open"
    }
    @Composable fun artwork(modifier: Modifier) {
        if (track != null) Cover(account, track, modifier)
        else if (item.tile != null) Cover(account, "", modifier, tile = item.tile)
        else Box(modifier, contentAlignment = Alignment.Center) {
            Icon(painterResource(if (item.artist != null) R.drawable.oh_user_round else R.drawable.oh_disc_3),
                null, Modifier.fillMaxSize(.68f), tint = muted)
        }
    }
    if (single) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            artwork(Modifier.widthIn(max = 260.dp).fillMaxWidth(.75f).aspectRatio(1f))
            Text(item.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (item.subtitle.isNotBlank()) Text(item.subtitle, color = muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (item.note.isNotBlank()) Text(item.note, style = MaterialTheme.typography.bodyMedium, color = muted)
            if (checking) LinearProgressIndicator()
            else if (song && track == null && !pending) Text("Couldn’t verify a single library copy. Try Search.", color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (action != null) PrimaryButton(action) {
                    if (!pending && track != null) Icon(painterResource(R.drawable.oh_play_filled), null,
                        Modifier.padding(end = 6.dp).size(18.dp))
                    Text(label)
                }
                if (sample != null && !pending) SampleButton(sample, player, false, expired, headphones = true)
                if (track != null) PhoneIcon("Track actions", R.drawable.oh_ellipsis_vertical) { more(track) }
            }
            if (song) (track?.albumPin ?: local)?.let { pin ->
                MenuAction(false, R.drawable.oh_disc_3, "View album") { open(pin) }
            }
            item.recommendation?.let { pick -> MenuAction(false, R.drawable.oh_list_checks, "Feedback") { feedback(pick) } }
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).then(if (action == null) Modifier else
                Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = action)).padding(vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                if (rank != null) Text(rank.toString(), color = muted, style = MaterialTheme.typography.labelMedium)
                artwork(Modifier.size(52.dp))
                Column(Modifier.weight(1f)) {
                    Text(item.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (item.subtitle.isNotEmpty()) Text(item.subtitle, color = muted, style = MaterialTheme.typography.bodyMedium)
                    if (item.note.isNotEmpty()) Text(item.note, color = muted, style = MaterialTheme.typography.bodySmall)
                }
                if (pending) Icon(painterResource(R.drawable.oh_x), "Cancel", tint = lime)
                else if (action != null) Icon(painterResource(if (song) R.drawable.oh_play else R.drawable.oh_chevron_right),
                    null, Modifier.size(18.dp), tint = muted)
            }
            if (!pending && !disabled) {
                if (sample != null) Box(Modifier.width(48.dp)) { SampleButton(sample, player, false, expired, headphones = true) }
                item.recommendation?.let { pick ->
                    IconButton({ feedback(pick) }) { Icon(painterResource(R.drawable.oh_list_checks), "Feedback", tint = lettering) }
                }
                if (song && local != null) IconButton({ open(local) }) {
                    Icon(painterResource(R.drawable.oh_disc_3), "View album", tint = lettering)
                }
            }
        }
    }
    if (details && album != null) CatalogAlbumDialog(account, player, album.sample, false, expired) { details = false }
}

@Composable
private fun ColumnScope.ReviewGuide(batch: GuideBatch, account: DroppedNeedle.Session,
                                    player: LibraryPlayer, television: Boolean, expired: () -> Unit,
                                    add: (List<Track>) -> Unit, close: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var draft by remember { mutableStateOf<TrackSelection?>(null) }
    var failed by remember(attempt) { mutableStateOf(false) }
    BackHandler(onBack = close)
    LaunchedEffect(attempt) {
        try {
            val matches = batch.resolve(account)
            ensureActive()
            draft = TrackSelection(matches).all()
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { ensureActive(); failed = true }
    }
    val selection = draft
    if (selection != null && selection.count > 0) {
        Text("Library matches · " + selection.count + " of " + batch.count, color = lime)
        TrackPicker(selection, player, television, add, cancel = close, close = close)
    } else {
        if (television) Key("Back", click = close)
        else Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = close)
            Text("Library matches", Modifier.weight(1f), color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        when {
            failed -> {
                Text("Couldn’t check your library.", color = muted)
                if (television) Key("Retry") { attempt++ }
                else SecondaryButton(onClick = { attempt++ }, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text("Retry") }
            }
            selection == null -> {
                Text("Checking your library…", color = muted)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            else -> Text("No unique library matches. Try Search.", color = muted)
        }
    }
}

@Composable
private fun RefreshDeck(account: DroppedNeedle.Session, guide: DiscoverGuide, expired: () -> Unit, reload: () -> Unit) {
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DeckRefresh?>(null) }
    var failed by remember { mutableStateOf(false) }
    when {
        running -> Text("Updating picks…", color = muted)
        result == DeckRefresh.Ready -> Key(DeckRefresh.Ready.label, click = reload)
        failed -> Text("Couldn’t confirm the refresh. Reopen Discover to check.", color = muted)
        result != null -> Text(result!!.label, color = muted)
        else -> Key("Refresh queue") { confirm = true }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Refresh Discover queue?") },
        text = { Text("Replace the recommendations on your DroppedNeedle account. Your play queue stays the same.") },
        confirmButton = {
            Key("Refresh") {
                confirm = false
                if (!running) {
                    running = true
                    scope.launch {
                        try { result = account.refreshDeck(guide) }
                        catch (e: CancellationException) { throw e }
                        catch (_: SessionExpired) { expired() }
                        catch (_: Exception) { failed = true }
                        finally { running = false }
                    }
                }
            }
        },
        dismissButton = { Key("Cancel") { confirm = false } }
    )
}
