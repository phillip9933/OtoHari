package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// Keep the last committed page while the phone shows the player or queue.
// Pending playback and network requests still belong to the visible screen.
internal class ExploreVisit(initial: ExploreSection, initialPeriod: ChartPeriod) {
    var section by mutableStateOf(initial)
    var period by mutableStateOf(initialPeriod)
    var upcoming by mutableStateOf(false)
    var page = Page()

    class Page {
        var offsets by mutableStateOf(listOf(0))
        var result by mutableStateOf<ExplorePage?>(null)
        var nextCursor by mutableStateOf<GuideCursor?>(null)
        var scroll = LazyListState()
        var seen = false
        var selected by mutableStateOf<CatalogArtist?>(null)
        var artistVisit: ArtistCatalogVisit? = null
        var returnRow: ExploreItem? = null
        var returnToStation = false
    }
}

@Composable
internal fun ColumnScope.Explore(account: DroppedNeedle.Session, player: LibraryPlayer, television: Boolean,
                                 guide: DiscoverGuide?, initial: ExploreSection, initialPeriod: ChartPeriod,
                                 cursors: List<GuideCursor>, changePage: (List<GuideCursor>) -> Unit,
                                 model: HomeModel, started: () -> Unit,
                                 expired: () -> Unit, open: (Pin) -> Unit, play: (List<Track>, Int) -> Unit,
                                 add: (List<Track>) -> Unit, trackActions: (Track) -> Unit, recommendationsChanged: () -> Unit, close: () -> Unit,
                                 visit: ExploreVisit = remember(guide) { ExploreVisit(initial, initialPeriod) },
                                 dock: (@Composable ColumnScope.() -> Unit)? = null) {
    var history by remember(guide) { mutableStateOf(false) }
    var feedback by remember(guide) { mutableStateOf<Recommendation?>(null) }
    var batch by remember(guide) { mutableStateOf<GuideBatch?>(null) }
    val section = visit.section
    var editingCities by remember { mutableStateOf(false) }
    var seenAttempt by remember { mutableIntStateOf(0) }
    var seenFailed by remember { mutableStateOf(false) }
    val period = visit.period
    val upcoming = visit.upcoming
    var hasUpcoming by remember(account, section) { mutableStateOf(false) }
    LaunchedEffect(account, section) {
        if (guide == null && section == ExploreSection.Releases) {
            try { hasUpcoming = account.supportsDN36() } catch (_: SessionExpired) { expired() }
        }
    }
    fun select(next: ExploreSection = section, range: ChartPeriod = period, future: Boolean = false) {
        if (next == section && range == period && upcoming == future) return
        visit.upcoming = future
        visit.page = ExploreVisit.Page()
        visit.section = next
        visit.period = range
    }
    val saved = visit.page
    val language = LocalLanguage.current.active
    var nextCursor by saved::nextCursor
    var advancing by remember(section, period, upcoming) { mutableStateOf(false) }
    var pageFailed by remember(section, period, upcoming) { mutableStateOf(false) }
    var offsets by saved::offsets
    var revision by remember { mutableIntStateOf(0) }
    var selected by saved::selected
    var result by saved::result
    var loading by remember(saved) { mutableStateOf(result == null) }
    var pending by remember(section, period, upcoming, offsets, revision) { mutableStateOf<ExploreItem?>(null) }
    var missing by remember(section, period, upcoming, offsets, revision) { mutableStateOf<ExploreItem?>(null) }
    var stationRequest by remember(guide) { mutableStateOf<LibraryPlayer.PlayRequest?>(null) }
    val starting = stationRequest != null
    var songRequest by remember { mutableStateOf<LibraryPlayer.PlayRequest?>(null) }
    var notice by remember(guide) { mutableStateOf("") }
    val genre = guide?.genre
    val guideFocus = remember { FocusRequester() }
    var focusGuide by remember(guide, cursors) { mutableStateOf(television && saved.returnRow == null && (genre != null || guide?.station != null)) }
    val numbered = guide == null && section.chart
    fun turn(next: List<GuideCursor>) {
        advancing = false
        result = null
        loading = true
        saved.scroll = LazyListState()
        changePage(next)
        revision++
    }
    fun previousChartPage() {
        advancing = false
        result = null
        loading = true
        saved.scroll = LazyListState()
        offsets = offsets.dropLast(1)
        revision++
    }
    fun back() {
        when {
            cursors.isNotEmpty() -> turn(cursors.dropLast(1))
            offsets.size > 1 -> previousChartPage()
            else -> close()
        }
    }
    val scroll = saved.scroll
    BackHandler { back() }
    // Commit either kind of page only after a successful read. Committing
    // the offset resets the scroll position without triggering another read.
    LaunchedEffect(section, period, upcoming, revision) {
        if (revision == 0 && result != null) return@LaunchedEffect
        loading = true
        pageFailed = false
        val advance = nextCursor?.takeIf { advancing }
        val nextOffset = result?.next?.takeIf { advancing }
        try {
            if (advance == null) nextCursor = null
            val data = when {
                genre != null -> account.genrePage(genre, nextOffset ?: cursors.lastOrNull()?.value?.toInt() ?: 0)
                guide == null -> account.explore(section, period, nextOffset ?: offsets.last(), upcoming)
                cursors.isEmpty() -> account.guidePage(guide)
                else -> {
                    val pages = if (advance == null) cursors else cursors + advance
                    val releases = account.artistReleases(pages)
                    currentCoroutineContext().ensureActive()
                    if (advance != null) {
                        saved.scroll = LazyListState()
                        changePage(pages)
                    }
                    nextCursor = releases.nextPage
                    ExplorePage(releases.items, null, language[InterfaceLabel.NewFromArtists] + " · " + releases.total)
                }
            }
            currentCoroutineContext().ensureActive()
            if (nextOffset != null) {
                saved.scroll = LazyListState()
                if (genre != null) changePage(cursors + GuideCursor(nextOffset.toString()))
                else offsets = offsets + nextOffset
            }
            saved.seen = false
            saved.returnRow = null
            result = data
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            if (advance != null || nextOffset != null) pageFailed = true else result = null
        } finally {
            if (isActive) {
                advancing = false
                loading = false
            }
        }
    }
    LaunchedEffect(result, guide, seenAttempt) {
        seenFailed = false
        if (guide != null || saved.seen) return@LaunchedEffect
        val fullList = result?.seenSection ?: return@LaunchedEffect
        try { account.markFollowingSeen(fullList); saved.seen = true }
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
                if (track == null) missing = entry else {
                    if (television) saved.returnRow = entry
                    play(listOf(track), 0)
                }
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
        val station = guide?.playbackStation ?: return@LaunchedEffect
        val request = stationRequest ?: return@LaunchedEffect
        notice = ""
        try {
            val tracks = account.open(station).tracks
            ensureActive()
            if (stationRequest !== request || !player.acceptPlay(request)) return@LaunchedEffect
            if (tracks.isEmpty()) notice = language[InterfaceLabel.ExploreStationEmpty]
            else {
                if (player.downloads != null) model.rememberBatch(station, tracks)
                model.rememberArt(emptyList(), station, tracks)
                player.startStation(Station(station), tracks)
                saved.returnToStation = television
                started()
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { ensureActive(); notice = language[InterfaceLabel.ExploreStationError] }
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
        val catalog = saved.artistVisit ?: ArtistCatalogVisit().also { saved.artistVisit = it }
        ArtistCatalog(account, artist, player, television, true, expired, open, play, ArtistSelectionActions(model.layout, add), catalog, dock) {
            saved.artistVisit = null
            selected = null
            if (section == ExploreSection.Following) revision++
        }
        return
    }
    if (dock != null) PhoneEdgeBack(Triple(guide?.title, section, offsets.size + cursors.size))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (television) Key(language[InterfaceLabel.Back]) { back() }
        else IconButton(onClick = ::back) {
            Icon(painterResource(R.drawable.oh_arrow_left), LocalLanguage.current.active[InterfaceLabel.Back], tint = lettering)
        }
        if (genre != null) {
            val covers = result?.genreCovers.orEmpty()
            if (covers.isNotEmpty()) CollectionCover(account, covers, Modifier.size(if (television) 60.dp else 44.dp))
        }
        Text(guide?.title ?: language[InterfaceLabel.DiscoverCharts], color = lime, fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (genre != null || guide == null || cursors.isNotEmpty()) {
            if (television) Key(language[InterfaceLabel.Refresh]) { advancing = false; revision++ }
            else IconButton({ advancing = false; revision++ }) { Icon(painterResource(R.drawable.oh_refresh_cw), language[InterfaceLabel.Refresh], tint = lettering) }
        }
    }
    if (guide != null && (guide.block == DiscoverBlock.TopPicks || guide.canRefreshDeck)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key(language[InterfaceLabel.Answers]) { history = true }
            if (guide.canRefreshDeck) RefreshDeck(account, guide, expired, recommendationsChanged)
        }
    }
    val batches = remember(result) { GuideBatch.choices(result?.items.orEmpty()) }
    GuideList(scroll, dock) {
        if (guide != null) item {
            if (genre != null) {
                GenreCommands(genre, model, television, guideFocus, saved.returnToStation, starting, pending != null, open) {
                    stationRequest = if (starting) null else player.requestPlay()
                }
                if (notice.isNotEmpty()) Text(notice, color = muted)
                if (cursors.isNotEmpty()) Key(language[InterfaceLabel.PagePrevious]) { back() }
            }
            guide.station?.let { station ->
                StationCommands(station, model, television, guideFocus, starting, pending != null, open) {
                    stationRequest = if (starting) null else player.requestPlay()
                }
                Text(language[InterfaceLabel.ExploreStationInfo], Modifier.padding(top = 8.dp),
                    color = muted, style = MaterialTheme.typography.bodyMedium)
                if (notice.isNotEmpty()) Text(notice, color = muted)
            }
            if (focusGuide) LaunchedEffect(guide, cursors) {
                withFrameNanos { }
                guideFocus.requestFocus()
                saved.returnToStation = false
                focusGuide = false
            }
            if (guide.releases) {
                if (cursors.isEmpty()) Key(language[InterfaceLabel.AllNewReleases]) { turn(listOf(GuideCursor(""))) }
                else Key(if (cursors.size > 1) language[InterfaceLabel.PagePrevious] else language[InterfaceLabel.ToHighlights]) { back() }
            }
        } else if (!television) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) {
                    PhoneChoice(language[InterfaceLabel.ExploreSection], ExploreSection.entries, section, { it.label(language) }) { select(it) }
                }
                if (section.chart) Box(Modifier.weight(1f)) {
                    PhoneChoice(language[InterfaceLabel.ExplorePeriod], ChartPeriod.entries, period, { it.label(language) }) { select(range = it) }
                } else if (section == ExploreSection.Releases && (hasUpcoming || upcoming)) Box(Modifier.weight(1f)) {
                    PhoneChoice(language[InterfaceLabel.ExplorePeriod], listOf(false, true), upcoming,
                        { language[if (it) InterfaceLabel.ExploreUpcoming else InterfaceLabel.ExploreRecent] }) { select(future = it) }
                }
            }
        } else item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in ExploreSection.entries) Key(option.label(language), section == option) { select(option) }
            }
            if (section.chart) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (option in ChartPeriod.entries) Key(option.label(language), period == option) { select(range = option) }
            } else if (section == ExploreSection.Releases && (hasUpcoming || upcoming)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key(language[InterfaceLabel.ExploreRecent], !upcoming) { select(future = false) }
                    Key(language[InterfaceLabel.ExploreUpcoming], upcoming) { select(future = true) }
                }
            }
        }
        if (guide == null && section == ExploreSection.Concerts) item {
            Key(language[InterfaceLabel.ExploreConcertCities]) { editingCities = true }
        }
        if (seenFailed && result?.seenSection == section) item {
            Text(language[InterfaceLabel.ExploreSeenError], color = muted)
            Key(language[InterfaceLabel.Retry]) { seenAttempt++ }
        }
        if (offsets.size > 1) item { Key(language[InterfaceLabel.PagePrevious]) { previousChartPage() } }
        val page = result
        if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (page == null) {
            if (!loading) item {
                val error = language[InterfaceLabel.ExploreLoadError]
                // Some guides have no refresh action in the header. Retry the current
                // section in place, without advancing the chart or losing its filters.
                if (television) Text(error)
                else PhoneLoadFailure(error) { advancing = false; revision++ }
            }
            return@GuideList
        }
        if (page.notice.isNotBlank()) item { Text(page.notice, color = muted) }
        if (page.items.isEmpty() && (section != ExploreSection.Concerts || page.notice.isBlank())) item {
            Text(language[if (guide?.releases == true && cursors.size > 1)
                InterfaceLabel.NoMoreHere else InterfaceLabel.EmptyGuide], color = muted)
        }
        if (!loading && pending == null && !starting) itemsIndexed(batches) { _, choice ->
            MenuAction(television, R.drawable.oh_list_checks, choice.label(language)) { batch = choice }
        }
        itemsIndexed(page.items) { index, row ->
            page.heading(index, language)?.let { Heading(it) }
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
                    language[InterfaceLabel.GuideVerifyFailed] else language[InterfaceLabel.GuideAlbumFailed], color = muted)
                return@itemsIndexed
            }
            val album = row.album
            val artist = row.artist
            val target = remember(row) { FocusRequester() }
            if (saved.returnRow === row) LaunchedEffect(row) {
                withFrameNanos { }
                target.requestFocus()
                saved.returnRow = null
            }
            Row(Modifier.focusRequester(target), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (numbered) Text((offsets.last().toLong() + index + 1).toString(), color = muted)
                row.tile?.let { Cover(account, "", Modifier.size(if (television) 76.dp else 52.dp), tile = it) }
                Column(Modifier.weight(1f)) {
                    Text(row.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val caption = row.caption(language)
                    if (caption.isNotEmpty()) Text(caption, color = muted)
                    if (row.note.isNotEmpty()) Text(row.note, style = MaterialTheme.typography.bodySmall, color = muted)
                }
                when {
                    starting -> Unit
                    pending === row -> Key(language[InterfaceLabel.Cancel]) { pending = null }
                    pending != null -> Unit
                    row.canLookUp -> Column {
                        Key(language[InterfaceLabel.ExploreOwned]) { songRequest = player.requestPlay(); pending = row }
                        row.trackPreview?.let { sample -> SampleButton(sample, player, television, expired) }
                    }
                    row.canPlay -> Column {
                        Key(language[InterfaceLabel.Play]) { songRequest = player.requestPlay(); pending = row }
                        Key(language[InterfaceLabel.MiniAlbum]) { open(requireNotNull(row.local)) }
                    }
                    artist != null -> Key(language[InterfaceLabel.MiniArtist]) { saved.returnRow = row; selected = artist }
                    row.local != null -> Key(language[InterfaceLabel.ArtistOpen]) { open(requireNotNull(row.local)) }
                    row.trackPreview != null -> SampleButton(requireNotNull(row.trackPreview), player, television, expired)
                    album == null -> Unit
                    album.owned -> Column {
                        Key(language[InterfaceLabel.ArtistOpen]) { pending = row }
                        row.libraryPreview?.let { SampleButton(it, player, television, expired) }
                    }
                    else -> Column {
                        if (album.sample.artist.isNotEmpty()) SampleButton(album.sample, player, television, expired)
                        CatalogDetails(account, player, album.sample, television, expired)
                    }
                }
            }
            row.recommendation?.let { pick ->
                if (pending == null && !starting) Key(language[InterfaceLabel.Feedback]) { feedback = pick }
            }
            if (missing === row) Text(if (row.canLookUp) language[InterfaceLabel.GuideVerifyFailed]
                else if (row.canPlay) language[InterfaceLabel.GuideRecordingFailed]
                else language[InterfaceLabel.ArtistOpenFailed], color = muted)
        }
        if (page.hasJamBase) item {
            val browser = LocalUriHandler.current
            var plainCredit by remember { mutableStateOf(false) }
            if (television || plainCredit) Text(language[InterfaceLabel.GuideConcertCredit] + " · jambase.com", color = muted)
            else Key(language[InterfaceLabel.GuideConcertCredit] + " ↗") {
                try { browser.openUri("https://www.jambase.com/") }
                catch (_: IllegalArgumentException) { plainCredit = true }
                catch (_: SecurityException) { plainCredit = true }
            }
        }
        if (nextCursor != null || page.next != null) item {
            if (pageFailed && !television && !loading && !advancing) {
                PhoneLoadFailure(language[InterfaceLabel.ReleaseLoadFailed]) { advancing = true; revision++ }
                return@item
            }
            if (pageFailed && television) Text(language[InterfaceLabel.ReleaseLoadFailed], color = muted)
            if (loading || advancing) LinearProgressIndicator(Modifier.fillMaxWidth())
            else {
                val pager = remember { FocusRequester() }
                Box(Modifier.focusRequester(pager)) {
                    Key(language[if (pageFailed) InterfaceLabel.Retry else InterfaceLabel.PageNext]) {
                        advancing = true
                        revision++
                    }
                }
                if (television && pageFailed) LaunchedEffect(Unit) {
                    withFrameNanos { }
                    pager.requestFocus()
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.GuideList(scroll: LazyListState, dock: (@Composable ColumnScope.() -> Unit)?,
                                   gap: Dp = 12.dp, bottom: Dp = 12.dp, rows: LazyListScope.() -> Unit) {
    @Composable fun ColumnScope.list() {
        LazyColumn(Modifier.fillMaxWidth().weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(gap),
            contentPadding = PaddingValues(top = 12.dp, bottom = bottom + LocalDockInset.current), content = rows)
    }
    if (dock == null) list()
    else BrowseDock(LocalInterface.current.floating, dock) { list() }
}

// Only resolve a single opened recording. Scrolling a chart must not fan out into song searches.
@Composable
private fun PhoneGuideEntry(account: DroppedNeedle.Session, player: LibraryPlayer, item: ExploreItem,
                            single: Boolean, rank: Long?, pending: Boolean, disabled: Boolean,
                            expired: () -> Unit, open: (Pin) -> Unit, artist: (CatalogArtist) -> Unit,
                            feedback: (Recommendation) -> Unit, more: (Track) -> Unit,
                            playSong: (Track) -> Unit, resolve: () -> Unit) {
    val language = LocalLanguage.current.active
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
        pending -> language[InterfaceLabel.Cancel]
        song -> if (single && track == null) language[InterfaceLabel.ExploreCheck] else language[InterfaceLabel.Play]
        item.artist != null -> language[InterfaceLabel.ExploreArtist]
        album != null -> language[InterfaceLabel.ViewAlbum]
        else -> language[InterfaceLabel.ArtistOpen]
    }
    @Composable fun artwork(modifier: Modifier) {
        if (track != null) Cover(account, track, modifier)
        else if (item.tile != null) Cover(account, "", modifier, tile = item.tile)
        else Box(modifier, contentAlignment = Alignment.Center) {
            val glyph = when {
                item.local?.kind == Kind.Genre -> R.drawable.oh_tags
                item.artist != null || item.local?.kind == Kind.Artist -> R.drawable.oh_user_round
                song || item.trackPreview != null -> R.drawable.oh_audio_lines
                else -> R.drawable.oh_disc_3
            }
            Icon(painterResource(glyph), null, Modifier.fillMaxSize(.56f), tint = muted)
        }
    }
    if (single) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            artwork(Modifier.widthIn(max = 260.dp).fillMaxWidth(.75f).aspectRatio(1f))
            Text(item.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            val caption = item.caption(language)
            if (caption.isNotBlank()) Text(caption, color = muted, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (item.note.isNotBlank()) Text(item.note, style = MaterialTheme.typography.bodyMedium, color = muted)
            if (checking) LinearProgressIndicator()
            else if (song && track == null && !pending) Text(language[InterfaceLabel.GuideVerifyFailed], color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (action != null) PrimaryButton(action) {
                    if (!pending && track != null) Icon(painterResource(R.drawable.oh_play_filled), null,
                        Modifier.padding(end = 6.dp).size(18.dp))
                    Text(label)
                }
                if (sample != null && !pending) SampleButton(sample, player, false, expired, headphones = true)
                if (track != null) PhoneIcon(language[InterfaceLabel.GuideTrackActions], R.drawable.oh_ellipsis_vertical) { more(track) }
            }
            if (song) (track?.albumPin ?: local)?.let { pin ->
                MenuAction(false, R.drawable.oh_disc_3, language[InterfaceLabel.ViewAlbum]) { open(pin) }
            }
            item.recommendation?.let { pick -> MenuAction(false, R.drawable.oh_list_checks, language[InterfaceLabel.Feedback]) { feedback(pick) } }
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
                    val caption = item.caption(language)
                    if (caption.isNotEmpty()) Text(caption, color = muted, style = MaterialTheme.typography.bodyMedium)
                    if (item.note.isNotEmpty()) Text(item.note, color = muted, style = MaterialTheme.typography.bodySmall)
                }
                if (pending) Icon(painterResource(R.drawable.oh_x), language[InterfaceLabel.Cancel], tint = lime)
                else if (action != null) Icon(painterResource(if (song) R.drawable.oh_play else R.drawable.oh_chevron_right),
                    null, Modifier.size(18.dp), tint = muted)
            }
            if (!pending && !disabled) {
                if (sample != null) Box(Modifier.width(48.dp)) { SampleButton(sample, player, false, expired, headphones = true) }
                item.recommendation?.let { pick ->
                    IconButton({ feedback(pick) }) { Icon(painterResource(R.drawable.oh_list_checks), language[InterfaceLabel.Feedback], tint = lettering) }
                }
                if (song && local != null) IconButton({ open(local) }) {
                    Icon(painterResource(R.drawable.oh_disc_3), language[InterfaceLabel.ViewAlbum], tint = lettering)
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
    val language = LocalLanguage.current.active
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
        Text(language[InterfaceLabel.GuideMatches] + " · " + language[InterfaceLabel.QueuePosition]
            .replace("{n}", selection.count.toString()).replace("{total}", batch.count.toString()), color = lime)
        TrackPicker(selection, player, television, add, cancel = close, close = close)
    } else {
        if (television) Key(language[InterfaceLabel.Back], click = close)
        else Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = close)
            Text(language[InterfaceLabel.GuideMatches], Modifier.weight(1f), color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
        when {
            failed -> {
                Text(language[InterfaceLabel.GuideCheckFailed], color = muted)
                if (television) Key(language[InterfaceLabel.Retry]) { attempt++ }
                else SecondaryButton(onClick = { attempt++ }, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)) { Text(language[InterfaceLabel.Retry]) }
            }
            selection == null -> {
                Text(language[InterfaceLabel.GuideChecking], color = muted)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            else -> Text(language[InterfaceLabel.GuideNoMatches], color = muted)
        }
    }
}

@Composable
private fun RefreshDeck(account: DroppedNeedle.Session, guide: DiscoverGuide, expired: () -> Unit, reload: () -> Unit) {
    val scope = rememberCoroutineScope()
    val language = LocalLanguage.current.active
    var confirm by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<DeckRefresh?>(null) }
    var failed by remember { mutableStateOf(false) }
    when {
        running -> Text(language[InterfaceLabel.DeckUpdating], color = muted)
        result == DeckRefresh.Ready -> Key(DeckRefresh.Ready.label(language), click = reload)
        failed -> Text(language[InterfaceLabel.DeckUnknown], color = muted)
        result != null -> Text(result!!.label(language), color = muted)
        else -> Key(language[InterfaceLabel.DeckRefreshAction]) { confirm = true }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(language[InterfaceLabel.DeckConfirm]) },
        text = { Text(language[InterfaceLabel.DeckExplain]) },
        confirmButton = {
            Key(language[InterfaceLabel.Refresh]) {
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
        dismissButton = { Key(language[InterfaceLabel.Cancel]) { confirm = false } }
    )
}

@Composable
private fun StationCommands(station: Pin, model: HomeModel, television: Boolean, focus: FocusRequester,
                            starting: Boolean, pending: Boolean, open: (Pin) -> Unit, start: () -> Unit) {
    val language = LocalLanguage.current.active
    val play = language[if (starting) InterfaceLabel.Cancel else InterfaceLabel.ExploreStationStart]
    val queue = language[InterfaceLabel.ExploreStationQueue]
    val pinned = station in model.layout
    val pin = language[if (pinned) InterfaceLabel.UnpinStation else InterfaceLabel.PinStation]
    if (television) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!pending) Box(Modifier.focusRequester(focus)) { Key(play, !starting, click = start) }
            if (!starting) Key(queue) { open(station) }
            if (model.canPin) Key(pin) { model.toggle(station) }
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        PrimaryButton(start, Modifier.weight(1f).heightIn(min = 48.dp), enabled = !pending,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
            Icon(painterResource(if (starting) R.drawable.oh_x else R.drawable.oh_radio), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(play)
        }
        if (!starting) AlbumIcon(queue, R.drawable.oh_list_music) { open(station) }
        if (model.canPin) AlbumIcon(pin, R.drawable.oh_pin, active = pinned) { model.toggle(station) }
    }
}

@Composable
private fun GenreCommands(genre: Pin, model: HomeModel, television: Boolean, focus: FocusRequester, restoreStation: Boolean,
                          starting: Boolean, pending: Boolean, open: (Pin) -> Unit, start: () -> Unit) {
    val language = LocalLanguage.current.active
    val station = genre.libraryRadio
    var menu by remember(genre) { mutableStateOf(false) }
    val tracks = language[InterfaceLabel.ExploreGenreTracks]
    val play = language[if (starting) InterfaceLabel.Cancel else InterfaceLabel.ExploreStationStart]
    val more = language[InterfaceLabel.More]
    val queue = language[InterfaceLabel.ExploreStationQueue]
    val pinGenre = language[if (genre in model.layout) InterfaceLabel.UnpinGenreHome else InterfaceLabel.PinGenreHome]
    val pinStation = language[if (station != null && station in model.layout) InterfaceLabel.UnpinStation else InterfaceLabel.PinStation]
    fun showQueue() { menu = false; station?.let(open) }
    fun toggle(pin: Pin) { menu = false; model.toggle(pin) }

    if (television) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(if (restoreStation) Modifier else Modifier.focusRequester(focus)) { Key(tracks) { open(genre) } }
            if (station != null && !pending) Box(if (restoreStation) Modifier.focusRequester(focus) else Modifier) {
                Key(play, !starting, click = start)
            }
            if (!starting && (model.canPin || station != null)) Key(more) { menu = true }
        }
        if (menu) AlertDialog(onDismissRequest = { menu = false },
            title = { Text(genre.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (station != null) RemoteDialogAction(queue, initial = true, click = ::showQueue)
                    if (model.canPin) {
                        if (station != null) RemoteDialogAction(pinStation) { toggle(station) }
                        RemoteDialogAction(pinGenre, initial = station == null) { toggle(genre) }
                    }
                }
            },
            confirmButton = { RemoteDialogAction(language[InterfaceLabel.Close]) { menu = false } })
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        val padding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
        SecondaryButton({ open(genre) }, Modifier.weight(1f).heightIn(min = 48.dp),
            enabled = !starting, contentPadding = padding) { Text(tracks) }
        if (station != null) PrimaryButton(start, Modifier.weight(1f).heightIn(min = 48.dp),
            enabled = !pending, contentPadding = padding) {
            Icon(painterResource(if (starting) R.drawable.oh_x else R.drawable.oh_radio), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(play)
        }
        if (station != null || model.canPin) Box {
            AlbumIcon(more, R.drawable.oh_ellipsis_vertical) { menu = true }
            ListeningMenu(menu, { menu = false }) {
                if (station != null) DropdownMenuItem(text = { Text(queue) }, onClick = ::showQueue,
                    enabled = !starting, leadingIcon = { Icon(painterResource(R.drawable.oh_list_music), null) })
                if (model.canPin) {
                    if (station != null) DropdownMenuItem(text = { Text(pinStation) }, onClick = { toggle(station) },
                        leadingIcon = { Icon(painterResource(R.drawable.oh_radio), null) })
                    DropdownMenuItem(text = { Text(pinGenre) }, onClick = { toggle(genre) },
                        leadingIcon = { Icon(painterResource(R.drawable.oh_tags), null) })
                }
            }
        }
    }
}
