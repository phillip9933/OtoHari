package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.ArtistCatalog(account: DroppedNeedle.Session, artist: CatalogArtist, player: LibraryPlayer,
                                      television: Boolean, showLibrary: Boolean, expired: () -> Unit, open: (Pin) -> Unit,
                                      play: (List<Track>, Int) -> Unit, close: () -> Unit) {
    var release by remember { mutableStateOf(Discography.All) }
    var view by remember { mutableStateOf(ArtistView.Releases) }
    val section = view.chart ?: release
    val chartFocus = remember { FocusRequester() }
    var showAll by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var profile by remember { mutableStateOf<ArtistProfile?>(null) }
    var about by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf<FollowState?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var changing by remember { mutableStateOf(false) }
    var warning by remember { mutableStateOf("") }
    var entries by remember(section, revision) { mutableStateOf<List<ArtistEntry>>(emptyList()) }
    var notice by remember(section, revision) { mutableStateOf("") }
    var offset by remember(section, revision) { mutableIntStateOf(0) }
    var retry by remember(section, revision) { mutableIntStateOf(0) }
    var next by remember(section, revision) { mutableStateOf<Int?>(null) }
    var loading by remember(section, revision) { mutableStateOf(true) }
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
    val scroll = rememberLazyListState()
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
    LaunchedEffect(revision) {
        follow = null
        warning = ""
        try { follow = account.followStatus(artist) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { /* Older servers can still browse. */ }
    }
    LaunchedEffect(section, revision, offset, retry) {
        loading = true
        failed = false
        try {
            val page = account.artistPage(artist, section, offset)
            currentCoroutineContext().ensureActive()
            val seen = entries.mapNotNull { it.group }.toMutableSet()
            entries = entries + page.entries.filter { section == Discography.TopSongs || it.group?.let(seen::add) != false }
            next = page.next
            notice = page.notice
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
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Key("Back", click = close)
        Text(artist.name, color = lime, style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        if (!changing && !confirm) Key("Refresh") { revision++ }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (television) 16.dp else 10.dp)) {
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                ArtistPicture(account, artist.name, if (television) 112.dp else 82.dp, television, profile?.portrait, tile = "artist:" + artist.id)
                Column(Modifier.weight(1f)) {
                    val summary = profile?.summary.orEmpty().ifBlank { artist.detail }
                    if (summary.isNotEmpty()) Text(summary, color = lime)
                    profile?.let { info ->
                        if (info.biography.isNotEmpty()) {
                            Text(info.biography, maxLines = if (about) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                            Key(if (about) "Less" else "About") { about = !about }
                        }
                        if (info.tags.isNotEmpty()) Text(info.tags.take(5).joinToString(" · "), color = muted)
                    }
                }
            }
        }
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showLibrary) artist.local?.let { pin -> Key("In library") { open(pin) } }
                Key("Artist radio") { open(artist.radio) }
                LovedArtistButton(account, artist, expired)
                follow?.let { status ->
                    if (changing) Text("Saving…")
                    else Key(if (status.followed) "Unfollow on DN" else "Follow on DN") { confirm = true }
                }
            }
            if (warning.isNotEmpty()) Text(warning, color = muted)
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
                        Key(option.title, section == option) {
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
                        PhoneChoice("Artist view", ArtistView.entries, view, { it.title }) { view = it }
                    }
                    if (view == ArtistView.Releases) Box(field) {
                        PhoneChoice("Release type", releaseTypes, release, { it.title }) { release = it }
                    }
                }
            }
        }
        if (notice.isNotEmpty()) item { Text(notice, color = muted) }
        if (songs.size > 1) item { Key("Play library songs (" + songs.size + ")") { play(songs, 0) } }
        itemsIndexed(entries) { index, entry ->
            val item = entry.sample
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                entry.group?.let { Cover(account, "", Modifier.size(if (television) 78.dp else 52.dp), tile = "group:$it") }
                Column(Modifier.weight(1f)) {
                    Text(item.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val detail = listOf(item.artist.takeUnless { it == artist.name }.orEmpty(), item.context,
                        if (entry.owned) "In library" else if (item.requested) "Requested" else "")
                        .filter(String::isNotBlank).joinToString(" · ")
                    if (detail.isNotEmpty()) Text(detail, color = muted)
                }
                when {
                    entry.song != null -> Key("Play") { play(songs, entries.take(index).count { it.song != null }) }
                    pending == entry -> Text("Opening…")
                    entry.owned -> Key("Open") { pending = entry }
                    else -> Column {
                        SampleButton(item, player, television, expired)
                        CatalogDetails(account, player, item, television, expired)
                    }
                }
            }
            if (missing == entry) Text("Couldn’t open this copy. Refresh to check your library.", color = muted)
        }
        item {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed -> { Text("Couldn’t load this page."); Key("Try again") { retry++ } }
                next != null -> Key("Load more") { offset = next ?: return@Key }
                entries.isEmpty() && notice.isEmpty() -> Text("No results for this selection.", color = muted)
            }
        }
    }
    val previous = follow
    if (confirm && previous != null) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text((if (previous.followed) "Unfollow " else "Follow ") + artist.name + "?") },
        text = { Text("This changes your DN account." + if (previous.autoDownload) " Automatic downloads are enabled for this artist." else "") },
        dismissButton = { Key("Cancel") { confirm = false } },
        confirmButton = {
            Key(if (previous.followed) "Unfollow" else "Follow") {
                confirm = false
                changing = true
                scope.launch {
                    try { follow = account.toggleFollow(artist, previous) }
                    catch (e: CancellationException) { throw e }
                    catch (_: SessionExpired) { expired() }
                    catch (_: Exception) { follow = null; warning = "Couldn’t confirm the change. Refresh to check." }
                    finally { changing = false }
                }
            }
        })
}

private enum class ArtistView(val title: String, val chart: Discography? = null) {
    Releases("Releases"), Albums("Top albums", Discography.TopAlbums), Songs("Top songs", Discography.TopSongs)
}

private val releaseTypes = Discography.entries.filter { option -> ArtistView.entries.none { it.chart == option } }

@Composable
private fun ArtistHighlights(account: DroppedNeedle.Session, albums: List<ArtistEntry>, television: Boolean,
                             pending: ArtistEntry?, missing: ArtistEntry?, seeAll: () -> Unit, open: (ArtistEntry) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Top albums", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        if (television) Key("See all", click = seeAll)
        else TextButton(onClick = seeAll) { Text("See all", color = lime) }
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
                        if (entry.owned) Icon(painterResource(R.drawable.oh_library_big), "In library",
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(if (television) 28.dp else 22.dp)
                                .background(ink, CircleShape).padding(4.dp), tint = lime)
                    }
                }
                val labels: @Composable () -> Unit = {
                    Text(entry.sample.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = if (focused) lime else lettering, fontWeight = FontWeight.SemiBold)
                    if (pending == entry) Text("Opening…", color = muted)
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
    if (missing != null && missing in albums) Text("Couldn’t open this copy. Refresh to check your library.", color = muted)
}
