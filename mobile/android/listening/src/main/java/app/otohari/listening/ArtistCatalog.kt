package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class ArtistSelectionActions(val layout: HomeLayout, val playlist: (List<Track>) -> Unit)

// Keep one chart for the lifetime of this artist visit. Requests and dialogs stay in composition.
internal class ArtistCatalogVisit {
    var release by mutableStateOf(Discography.All)
    var view by mutableStateOf(ArtistView.Releases)
    var revision by mutableIntStateOf(0)
    var profile by mutableStateOf<ArtistProfile?>(null)
    val scroll = LazyListState()
    private var chart: Chart? = null

    fun chartFor(section: Discography): Chart =
        chart?.takeIf { it.section == section && it.revision == revision }
            ?: Chart(section, revision).also { chart = it }

    class Chart(val section: Discography, val revision: Int) {
        var entries by mutableStateOf<List<ArtistEntry>>(emptyList())
        var notice by mutableStateOf<InterfaceLabel?>(null)
        var offset by mutableIntStateOf(0)
        var next by mutableStateOf<Int?>(null)
        var loadedOffset: Int? = null
        var returnPlay: Int? = null
    }
}

@Composable
private fun ChartPlay(chart: ArtistCatalogVisit.Chart, index: Int, title: String, play: () -> Unit) {
    val target = remember { FocusRequester() }
    Box(Modifier.focusRequester(target)) { Key(title) { chart.returnPlay = index; play() } }
    if (chart.returnPlay == index) LaunchedEffect(index) {
        withFrameNanos { }
        target.requestFocus()
        chart.returnPlay = null
    }
}

@Composable
private fun ColumnScope.ArtistViewport(selection: InlineSelection?, dock: (@Composable ColumnScope.() -> Unit)?,
                                       content: @Composable ColumnScope.() -> Unit) {
    if (dock == null) SelectionViewport(selection, content)
    else BrowseDock(LocalInterface.current.floating, { if (selection?.rows == null) dock() }) {
        SelectionViewport(selection, content)
    }
}

@Composable
internal fun ColumnScope.ArtistCatalog(account: DroppedNeedle.Session, artist: CatalogArtist, player: LibraryPlayer,
                                      television: Boolean, showLibrary: Boolean, expired: () -> Unit, open: (Pin) -> Unit,
                                      play: (List<Track>, Int) -> Unit, actions: ArtistSelectionActions?,
                                      visit: ArtistCatalogVisit = remember(artist) { ArtistCatalogVisit() },
                                      dock: (@Composable ColumnScope.() -> Unit)? = null, close: () -> Unit) {
    val language = LocalLanguage.current.active
    var release by visit::release
    var view by visit::view
    val section = view.chart ?: release
    val chartFocus = remember { FocusRequester() }
    var showAll by remember { mutableStateOf(false) }
    var revision by visit::revision
    var profile by visit::profile
    var about by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf<FollowState?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf<InterfaceLabel?>(null) }
    var followRetry by remember { mutableIntStateOf(0) }
    var checkingFollow by remember { mutableStateOf(false) }
    val followLabel = when {
        warning == null && follow == null -> null
        checkingFollow -> InterfaceLabel.AppChecking
        changing -> InterfaceLabel.ArtistSaving
        warning != null -> InterfaceLabel.ArtistRecheck
        follow?.followed != true -> InterfaceLabel.ArtistFollowOn
        television -> InterfaceLabel.ArtistUnfollowOn
        else -> InterfaceLabel.ArtistFollowing
    }
    val followAction: () -> Unit = {
        if (!checkingFollow && !changing) {
            if (warning != null) followRetry++ else if (follow != null) confirm = true
        }
    }
    val chart = visit.chartFor(section)
    var entries by chart::entries
    var notice by chart::notice
    var offset by chart::offset
    var retry by remember(section, revision) { mutableIntStateOf(0) }
    var next by chart::next
    var loading by remember(section, revision) { mutableStateOf(chart.loadedOffset != offset) }
    var failed by remember(section, revision) { mutableStateOf(false) }
    var pending by remember(section, revision) { mutableStateOf<ArtistEntry?>(null) }
    var missing by remember(section, revision) { mutableStateOf<ArtistEntry?>(null) }
    var highlights by remember(artist, revision) { mutableStateOf(emptyList<ArtistEntry>()) }
    var details by remember(artist, revision) { mutableStateOf<CatalogItem?>(null) }
    LaunchedEffect(artist, revision) {
        val result = optional(expired) { account.artistHighlights(artist) }
        currentCoroutineContext().ensureActive()
        highlights = result.orEmpty()
    }
    details?.let { CatalogAlbumDialog(account, player, it, television, expired) { details = null } }
    val scroll = visit.scroll
    LaunchedEffect(showAll, view) {
        if (!showAll) return@LaunchedEffect
        if (view == ArtistView.Albums) {
            // With the preview gone, filters follow the profile and actions.
            scroll.scrollToItem(2)
            if (television) chartFocus.requestFocus()
        }
        showAll = false
    }
    val scope = rememberCoroutineScope()
    BackHandler(onBack = close)
    LaunchedEffect(revision) {
        try { profile = account.catalogProfile(artist) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
    }
    LaunchedEffect(artist, revision, followRetry) {
        // Keep one button mounted while rechecking, so the remote keeps its focus.
        checkingFollow = true
        try {
            val status = account.availableFollowStatus(artist)
            currentCoroutineContext().ensureActive()
            follow = status
            warning = null
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { follow = null; warning = InterfaceLabel.ArtistCheckFailed }
        finally { checkingFollow = false }
    }
    val context = LocalContext.current
    val discographyCache = remember(context) { ArtistDiscographyCache(File(context.cacheDir, "artist-discography")) }
    var requestedIds by remember(artist, revision) { mutableStateOf(emptySet<String>()) }
    var confirmingRequest by remember(section, revision) { mutableStateOf<CatalogItem?>(null) }
    var requestBusy by remember(section, revision) { mutableStateOf(false) }
    var requestNotice by remember(section, revision) { mutableStateOf<String?>(null) }
    var playingAlbum by remember(section, revision) { mutableStateOf<ArtistEntry?>(null) }
    var heroOptions by remember(artist, revision) { mutableStateOf(false) }
    LaunchedEffect(section, revision, offset, retry) {
        if (chart.loadedOffset == offset) return@LaunchedEffect
        val releaseSection = section in listOf(Discography.All, Discography.Albums, Discography.EPs, Discography.Singles)
        var usedCache = false
        if (!television && releaseSection && offset == 0 && entries.isEmpty()) {
            val cached = withContext(Dispatchers.IO) {
                discographyCache.read(account.connectedAddress, artist.id, artist.name)
            }
            if (cached != null) {
                val cachedEntries = when (section) {
                    Discography.Albums -> cached.discography.albums
                    Discography.EPs -> cached.discography.eps
                    Discography.Singles -> cached.discography.singles
                    else -> cached.discography.albums + cached.discography.eps + cached.discography.singles
                }.map { it.toArtistEntry() }
                if (cachedEntries.isNotEmpty()) {
                    entries = cachedEntries
                    usedCache = true
                }
            }
        }
        loading = true
        failed = false
        try {
            val page = account.artistPage(artist, section, offset)
            currentCoroutineContext().ensureActive()
            if (offset == 0 && usedCache) {
                val seen = mutableSetOf<String>()
                entries = page.entries.filter { section == Discography.TopSongs || it.group?.let(seen::add) != false }
            } else {
                val seen = entries.mapNotNull { it.group }.toMutableSet()
                entries = entries + page.entries.filter { section == Discography.TopSongs || it.group?.let(seen::add) != false }
            }
            next = page.next
            notice = page.message
            chart.loadedOffset = offset
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { failed = true }
        finally { loading = false }
    }
    LaunchedEffect(pending) {
        val entry = pending ?: return@LaunchedEffect
        missing = null
        try {
            val album = account.libraryAlbum(entry)
            currentCoroutineContext().ensureActive()
            open(album)
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { missing = entry }
        finally { pending = null }
    }
    val songs = remember(entries) { entries.mapNotNull { it.song } }
    // The visible chart includes previews. Only resolved songs have queue positions.
    val rows = remember(songs) { InlineRows(songs) }
    val selection = if (!television && actions != null && songs.isNotEmpty())
        remember(section, revision, rows) { InlineSelection(scroll) } else null
    val choosing = selection?.rows != null
    if (!television) PhoneEdgeBack(visit, enabled = { !choosing && !about && !confirm && details == null && confirmingRequest == null })
    val summaryText = profile?.summary.orEmpty().ifBlank { artist.detail }
    val bioText = profile?.biography.orEmpty()
    val tagsText = profile?.tags.orEmpty().take(5).joinToString(" · ")
    val fullInfo = remember(summaryText, bioText, tagsText) {
        listOf(summaryText, bioText, tagsText).filter { it.isNotBlank() }
    }
    if (!television && about && fullInfo.isNotEmpty()) {
        AlertDialog(onDismissRequest = { about = false }, title = { Text(artist.name) },
            text = { Text(fullInfo.joinToString("\n\n"), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { Key(language[InterfaceLabel.Close]) { about = false } })
    }
    if (!television) confirmingRequest?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!requestBusy) confirmingRequest = null },
            title = { Text("Request ${item.title} on DN?") },
            text = { Text(listOf(item.artist, item.context).filter(String::isNotBlank).joinToString("\n")) },
            dismissButton = { Key(language[InterfaceLabel.Cancel]) { if (!requestBusy) confirmingRequest = null } },
            confirmButton = {
                Key(language[InterfaceLabel.Requests]) {
                    if (!requestBusy) {
                        val target = item
                        confirmingRequest = null
                        requestBusy = true
                        requestNotice = null
                        scope.launch {
                            try {
                                val receipt = account.requestAlbum(target, null)
                                target.group?.let { groupId ->
                                    requestedIds = requestedIds + groupId
                                    withContext(Dispatchers.IO) {
                                        discographyCache.markRequested(account.connectedAddress, artist.id, artist.name, groupId)
                                    }
                                }
                                requestNotice = receipt
                            } catch (e: CancellationException) { throw e }
                            catch (_: SessionExpired) { expired() }
                            catch (_: Exception) { requestNotice = language[InterfaceLabel.PickFailed] }
                            finally { requestBusy = false }
                        }
                    }
                }
            }
        )
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Key(language[InterfaceLabel.Back], click = close)
            Text(artist.name, color = lime, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (!changing && !confirm) Key(language[InterfaceLabel.Refresh]) { revision++ }
            CatalogPinAction(artist.homePin, true)
        }
    }
    ArtistViewport(selection, dock) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(top = if (television) 12.dp else 0.dp, bottom = 12.dp + LocalDockInset.current),
            verticalArrangement = Arrangement.spacedBy(if (television) 16.dp else 10.dp)) {
            item {
                if (television) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        ArtistPicture(account, artist.name, 112.dp, true, profile?.portrait, tile = "artist:" + artist.id)
                        Column(Modifier.weight(1f)) {
                            if (summaryText.isNotEmpty()) Text(summaryText, color = lime)
                            profile?.let { info ->
                                if (info.biography.isNotEmpty()) {
                                    Text(info.biography, maxLines = if (about) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                                    Key(if (about) language[InterfaceLabel.LessPick] else language[InterfaceLabel.AppAbout]) { about = !about }
                                }
                                if (info.tags.isNotEmpty()) Text(info.tags.take(5).joinToString(" · "), color = muted)
                            }
                        }
                    }
                } else {
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                        ArtistHeroBackdrop(
                            account = account,
                            name = artist.name,
                            artistPin = artist.local,
                            mbid = artist.id,
                            topLeft = {
                                HeroFloatingButton(language[InterfaceLabel.Back], R.drawable.oh_arrow_left) {
                                    if (choosing) selection?.close() else close()
                                }
                            },
                            topRight = {
                                if (!choosing) Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    CatalogPinAction(artist.homePin, false)
                                    Box {
                                        HeroFloatingButton("More artist options", R.drawable.oh_ellipsis_vertical) { heroOptions = true }
                                        ListeningMenu(heroOptions, { heroOptions = false }) {
                                            if (fullInfo.isNotEmpty()) {
                                                DropdownMenuItem(text = { Text(language[InterfaceLabel.AppAbout]) },
                                                    leadingIcon = { Icon(painterResource(R.drawable.oh_info), null, Modifier.size(18.dp)) },
                                                    onClick = { heroOptions = false; about = true })
                                            }
                                            if (showLibrary) artist.local?.let { pin ->
                                                DropdownMenuItem(text = { Text(language[InterfaceLabel.ExploreOwnedBadge]) },
                                                    leadingIcon = { Icon(painterResource(R.drawable.oh_library_big), null, Modifier.size(18.dp)) },
                                                    onClick = { heroOptions = false; open(pin) })
                                            }
                                            DropdownMenuItem(text = { Text(language[InterfaceLabel.ArtistRadio]) },
                                                    leadingIcon = { Icon(painterResource(R.drawable.oh_radio), null, Modifier.size(18.dp)) },
                                                    onClick = { heroOptions = false; open(artist.radio) })
                                            if (!changing && !confirm) {
                                                DropdownMenuItem(text = { Text(language[InterfaceLabel.Refresh]) },
                                                    leadingIcon = { Icon(painterResource(R.drawable.oh_refresh_cw), null, Modifier.size(18.dp)) },
                                                    onClick = { heroOptions = false; revision++ })
                                            }
                                        }
                                    }
                                }
                            }
                        ) {
                            Text(
                                artist.name,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                color = lettering,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.headlineMedium
                            )
                        }
                        if (summaryText.isNotEmpty()) {
                            Text(
                                summaryText,
                                color = muted,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }
                        if (bioText.isNotBlank() || tagsText.isNotBlank()) {
                            Text(
                                bioText.ifBlank { tagsText },
                                color = muted,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                lineHeight = 20.sp,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(onClickLabel = language[InterfaceLabel.AppAbout], role = Role.Button) { about = true }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
            item {
                if (television) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (showLibrary) artist.local?.let { pin -> Key(language[InterfaceLabel.ExploreOwnedBadge]) { open(pin) } }
                        Key(language[InterfaceLabel.ArtistRadio]) { open(artist.radio) }
                        LovedArtistButton(account, artist, expired)
                        followLabel?.let { Key(language[it], click = followAction) }
                    }
                } else {
                    val buttonPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                    val localPin = if (showLibrary) artist.local else null
                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically) {
                        if (localPin != null) {
                            PrimaryButton(onClick = { open(localPin) }, contentPadding = buttonPadding,
                                modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(painterResource(R.drawable.oh_library_big), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(language[InterfaceLabel.ExploreOwnedBadge], fontWeight = FontWeight.Bold)
                            }
                            AlbumIcon(language[InterfaceLabel.ArtistRadio], R.drawable.oh_radio) { open(artist.radio) }
                        } else {
                            PrimaryButton(onClick = { open(artist.radio) }, contentPadding = buttonPadding,
                                modifier = Modifier.heightIn(min = 48.dp)) {
                                Icon(painterResource(R.drawable.oh_radio), null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(language[InterfaceLabel.ArtistRadio], fontWeight = FontWeight.Bold)
                            }
                        }
                        LovedArtistButton(account, artist, expired, compact = true)
                        followLabel?.let { label ->
                            SecondaryButton(onClick = followAction, contentPadding = buttonPadding,
                                modifier = Modifier.heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(phoneRaised, lettering)) {
                                Text(language[label])
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(top = 12.dp), color = muted.copy(alpha = .35f))
                }
                warning?.let { Text(language[it], color = muted) }
                requestNotice?.let { Text(it, color = lime, style = MaterialTheme.typography.bodySmall) }
            }
            if (view == ArtistView.Releases && highlights.isNotEmpty()) item("highlights") {
                ArtistHighlights(account, highlights, television, pending, missing, seeAll = {
                    view = ArtistView.Albums
                    showAll = true
                }) { entry ->
                    if (entry.owned) pending = entry else details = entry.sample
                }
            }
            item("artist-filters") {
                if (television) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Discography.entries.forEach { option ->
                        Box(if (option == Discography.TopAlbums) Modifier.focusRequester(chartFocus) else Modifier) {
                            Key(language[option.label], section == option) {
                                view = ArtistView.entries.find { it.chart == option } ?: ArtistView.Releases
                                if (view == ArtistView.Releases) release = option
                            }
                        }
                    }
                } else {
                    val large = LocalDensity.current.fontScale > 1.3f
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val field = if (large) Modifier.fillMaxWidth() else Modifier.weight(1f)
                        Box(field) {
                            PhoneChoice(language[InterfaceLabel.ArtistView], ArtistView.entries, view, { language[it.chart?.label ?: InterfaceLabel.ArtistReleases] }) { view = it }
                        }
                        if (view == ArtistView.Releases) Box(field) {
                            PhoneChoice(language[InterfaceLabel.ArtistReleaseType], releaseTypes, release, { language[it.label] }) { release = it }
                        }
                    }
                }
            }
            notice?.let { message -> item { Text(language[message], color = muted) } }
            if (songs.size > 1) item {
                if (television) ChartPlay(chart, -1, language[InterfaceLabel.ArtistPlayLocal].replace("{n}", songs.size.toString())) { play(songs, 0) }
                else SecondaryButton(onClick = { play(songs, 0) }, enabled = !choosing, modifier = Modifier.heightIn(min = 48.dp)) {
                    Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(language[InterfaceLabel.ArtistPlayLocal].replace("{n}", songs.size.toString()))
                }
            }
            itemsIndexed(entries) { index, entry ->
                val indexInQueue = if (entry.song != null) entries.take(index).count { it.song != null } else null
                val item = entry.sample
                val isRequested = item.requested || (item.group != null && item.group in requestedIds)
                val detail = listOf(item.artist.takeUnless { it == artist.name }.orEmpty(), item.context,
                    if (entry.owned) (entry.place?.label ?: language[InterfaceLabel.ExploreOwnedBadge]) else if (isRequested) language[InterfaceLabel.PickRequested] else "")
                    .filter(String::isNotBlank).joinToString(" · ")
                if (television) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (section == Discography.TopSongs) Text((index + 1).toString(), color = muted)
                        entry.group?.let { Cover(account, "", Modifier.size(78.dp), tile = "group:$it") }
                        Column(Modifier.weight(1f)) {
                            Text(item.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (detail.isNotEmpty()) Text(detail, color = muted)
                        }
                        when {
                            indexInQueue != null -> ChartPlay(chart, index, language[InterfaceLabel.Play]) { play(songs, indexInQueue) }
                            pending == entry -> Text(language[InterfaceLabel.ArtistOpening])
                            entry.owned -> Key(language[InterfaceLabel.ArtistOpen]) { pending = entry }
                            else -> Column {
                                SampleButton(item, player, true, expired)
                                CatalogDetails(account, player, item, true, expired)
                            }
                        }
                    }
                } else {
                    val canOpen = entry.song != null || entry.owned || (item.kind == CatalogKind.Album && item.group != null)
                    val rowClick: () -> Unit = {
                        when {
                            indexInQueue != null -> play(songs, indexInQueue)
                            entry.owned -> if (pending == null) pending = entry
                            item.kind == CatalogKind.Album && item.group != null -> details = item
                        }
                    }
                    SelectionCell(rows, indexInQueue) { hold ->
                        val interactive = when {
                            indexInQueue != null && selection != null -> Modifier.combinedClickable(
                                role = Role.Button, onClick = rowClick, onLongClickLabel = language[InterfaceLabel.ArtistSelect], onLongClick = hold)
                            canOpen -> Modifier.clickable(role = Role.Button, onClick = rowClick)
                            else -> Modifier
                        }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).then(interactive)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (section == Discography.TopSongs) Text((index + 1).toString(), color = muted,
                                modifier = Modifier.widthIn(min = 20.dp))
                            entry.group?.let { group ->
                                Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp))) {
                                    Cover(account, entry.albumID.orEmpty(), Modifier.fillMaxSize(), tile = "group:$group")
                                    if (entry.owned && section == Discography.TopSongs) {
                                        Icon(painterResource(R.drawable.oh_library_big), language[InterfaceLabel.ExploreOwnedBadge],
                                            Modifier.align(Alignment.TopEnd).padding(3.dp).background(panel, CircleShape)
                                                .padding(4.dp).size(12.dp), tint = lime)
                                    }
                                }
                            }
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(item.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = lettering,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                when {
                                    pending == entry || playingAlbum == entry -> Text(language[InterfaceLabel.ArtistOpening], fontSize = 14.sp, color = lime)
                                    entry.owned && item.kind == CatalogKind.Album -> {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            val meta = listOf(item.artist.takeUnless { it == artist.name }.orEmpty(), item.context)
                                                .filter(String::isNotBlank).joinToString(" · ")
                                            if (meta.isNotEmpty()) Text("$meta · ", fontSize = 13.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Icon(painterResource(R.drawable.oh_check), null, Modifier.size(14.dp), tint = lime)
                                            Text(entry.place?.label ?: language[InterfaceLabel.ExploreOwnedBadge], fontSize = 13.sp, color = lime, fontWeight = FontWeight.Medium)
                                        }
                                    }
                                    detail.isNotEmpty() -> Text(detail, fontSize = 14.sp, color = muted,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                entry.listenBrainzCount?.let {
                                    Text(artistListensLabel(it), fontSize = 13.sp, color = muted)
                                }
                            }
                            when {
                                choosing -> Spacer(Modifier.size(if (entry.song != null) 32.dp else 48.dp))
                                entry.song != null -> Icon(painterResource(R.drawable.oh_play), language[InterfaceLabel.Play] + " " + item.title,
                                    Modifier.width(32.dp).height(18.dp), tint = lime)
                                entry.owned -> IconButton(
                                    onClick = {
                                        if (playingAlbum == null && pending == null) {
                                            playingAlbum = entry
                                            scope.launch {
                                                try {
                                                    val album = account.libraryAlbum(entry)
                                                    val albumTracks = account.tracks(false, source = album).tracks
                                                    if (albumTracks.isNotEmpty()) play(albumTracks, 0) else open(album)
                                                } catch (e: CancellationException) { throw e }
                                                catch (_: SessionExpired) { expired() }
                                                catch (_: Exception) { missing = entry }
                                                finally { playingAlbum = null }
                                            }
                                        }
                                    },
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Box(Modifier.size(40.dp).background(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
                                        Icon(painterResource(R.drawable.oh_play_filled), language[InterfaceLabel.Play] + " " + item.title,
                                            Modifier.size(17.dp), tint = lettering)
                                    }
                                }
                                else -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    SampleButton(item, player, false, expired, headphones = true)
                                    if (item.kind == CatalogKind.Album && isRequested) {
                                        Box(
                                            Modifier.size(44.dp).semantics { contentDescription = "${item.title} ${language[InterfaceLabel.PickRequested]}" },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Box(Modifier.size(40.dp).background(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
                                                Icon(painterResource(R.drawable.oh_timer), null, Modifier.size(18.dp), tint = muted)
                                            }
                                        }
                                    } else if (item.kind == CatalogKind.Album && serverRequestsAllowed && item.requestable && !isRequested) {
                                        IconButton(onClick = { confirmingRequest = item }, modifier = Modifier.size(48.dp)) {
                                            Box(Modifier.size(40.dp).background(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
                                                Icon(painterResource(R.drawable.oh_plus), "${language[InterfaceLabel.PickRequest]} ${item.title}",
                                                    Modifier.size(18.dp), tint = lettering)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (missing == entry) Text(language[InterfaceLabel.ArtistOpenFailed], color = muted)
            }
            item {
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    failed -> { Text(language[InterfaceLabel.ArtistPageFailed]); Key(language[InterfaceLabel.TryAgain]) { retry++ } }
                    next != null -> Key(language[InterfaceLabel.LoadMore]) { offset = next ?: return@Key }
                    entries.isEmpty() && notice == null -> Text(language[InterfaceLabel.ArtistNoResults], color = muted)
                }
            }
        }
    }
    if (selection != null && actions != null && choosing) {
        SelectionBar(selection, account, actions.layout, player, expired, actions.playlist)
    }
    val previous = follow
    if (confirm && previous != null) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(language[if (previous.followed) InterfaceLabel.ArtistUnfollowAsk else InterfaceLabel.ArtistFollowAsk]
            .replace("{artist}", artist.name)) },
        text = {
            Text(language[when {
                previous.followed && previous.pendingDownload -> InterfaceLabel.ArtistDropRequest
                previous.followed && previous.autoDownload -> InterfaceLabel.ArtistDropDownloads
                else -> InterfaceLabel.ArtistAccount
            }])
        },
        dismissButton = { Key(language[InterfaceLabel.Cancel]) { confirm = false } },
        confirmButton = {
            Key(if (previous.followed) language[InterfaceLabel.ArtistUnfollow] else language[InterfaceLabel.ArtistFollow]) {
                confirm = false
                changing = true
                scope.launch {
                    try { follow = account.toggleFollow(artist, previous) }
                    catch (e: CancellationException) { throw e }
                    catch (_: SessionExpired) { expired() }
                    catch (_: Exception) { follow = null; warning = InterfaceLabel.ArtistSaveFailed }
                    finally { changing = false }
                }
            }
        })
}

internal enum class ArtistView(val chart: Discography? = null) {
    Releases, Albums(Discography.TopAlbums), Songs(Discography.TopSongs)
}

private val releaseTypes = Discography.entries.filter { option -> ArtistView.entries.none { it.chart == option } }

@Composable
private fun ArtistHighlights(account: DroppedNeedle.Session, albums: List<ArtistEntry>, television: Boolean,
                             pending: ArtistEntry?, missing: ArtistEntry?, seeAll: () -> Unit, open: (ArtistEntry) -> Unit) {
    val language = LocalLanguage.current.active
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(language[InterfaceLabel.ArtistTopAlbums], Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (television) Key(language[InterfaceLabel.SavedSeeAll], click = seeAll)
        else TextButton(onClick = seeAll) { Text(language[InterfaceLabel.SavedSeeAll], color = lime) }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (television) 16.dp else 8.dp)) {
        repeat(3) { index ->
            val entry = albums.getOrNull(index)
            if (entry == null) Spacer(Modifier.weight(1f))
            else {
                var focused by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(10.dp)
                val tile = Modifier.weight(1f).onFocusChanged { focused = it.isFocused }
                    .then(if (television) Modifier.background(panel, shape) else Modifier)
                    .then(if (focused) Modifier.border(3.dp, lime, shape) else Modifier)
                    .clip(shape).clickable(role = Role.Button) { open(entry) }
                val cover: @Composable (Modifier) -> Unit = { area ->
                    Box(area.clip(shape)) {
                        Cover(account, entry.albumID.orEmpty(), Modifier.fillMaxSize(), tile = entry.group?.let { "group:$it" })
                        if (entry.owned) Icon(painterResource(R.drawable.oh_library_big), entry.place?.label ?: language[InterfaceLabel.ExploreOwnedBadge],
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(if (television) 28.dp else 22.dp)
                                .background(ink, CircleShape).padding(4.dp), tint = lime)
                    }
                }
                val labels: @Composable () -> Unit = {
                    Text(entry.sample.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (focused) lime else lettering, fontWeight = FontWeight.SemiBold)
                    if (pending == entry) Text(language[InterfaceLabel.ArtistOpening], color = muted)
                    else if (television && entry.sample.context.isNotBlank())
                        Text(entry.sample.context, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (television) Row(tile.padding(8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    cover(Modifier.fillMaxWidth(.39f).aspectRatio(1f))
                    Column { labels() }
                } else Column(tile, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    cover(Modifier.fillMaxWidth().aspectRatio(1f))
                    labels()
                }
            }
        }
    }
    if (missing != null && missing in albums) Text(language[InterfaceLabel.ArtistOpenFailed], color = muted)
}
