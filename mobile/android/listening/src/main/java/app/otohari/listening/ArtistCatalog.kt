package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.unit.sp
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
    val summaryText = profile?.summary.orEmpty().ifBlank { artist.detail }
    val bioText = profile?.biography.orEmpty()
    val tagsText = profile?.tags.orEmpty().take(5).joinToString(" · ")
    val fullInfo = remember(summaryText, bioText, tagsText) {
        listOf(summaryText, bioText, tagsText).filter { it.isNotBlank() }
    }
    if (!television && about && fullInfo.isNotEmpty()) {
        AlertDialog(onDismissRequest = { about = false }, title = { Text(artist.name) },
            text = { Text(fullInfo.joinToString("\n\n"), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { Key("Close") { about = false } })
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Key("Back", click = close)
            Text(artist.name, color = lime, style = MaterialTheme.typography.titleLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (!changing && !confirm) Key("Refresh") { revision++ }
        }
    } else {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = close)
            Text(artist.name, Modifier.weight(1f), color = lime, fontWeight = FontWeight.Bold, fontSize = 23.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!changing && !confirm) PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { revision++ }
        }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, contentPadding = PaddingValues(vertical = 12.dp),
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
                                Key(if (about) "Less" else "About") { about = !about }
                            }
                            if (info.tags.isNotEmpty()) Text(info.tags.take(5).joinToString(" · "), color = muted)
                        }
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    ArtistPicture(account, artist.name, 98.dp, false, profile?.portrait, tile = "artist:" + artist.id)
                    if (fullInfo.isNotEmpty()) {
                        Column(Modifier.weight(1f).clickable(onClickLabel = "About", role = Role.Button) { about = true }) {
                            if (summaryText.isNotEmpty()) Text(summaryText, color = muted,
                                maxLines = if (bioText.isBlank()) 2 else 1, style = MaterialTheme.typography.bodyMedium,
                                overflow = TextOverflow.Ellipsis)
                            if (bioText.isNotBlank() || tagsText.isNotBlank()) Text(bioText.ifBlank { tagsText },
                                color = muted, maxLines = 3, lineHeight = 22.sp, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        item {
            if (television) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showLibrary) artist.local?.let { pin -> Key("In library") { open(pin) } }
                    Key("Artist radio") { open(artist.radio) }
                    LovedArtistButton(account, artist, expired)
                    follow?.let { status ->
                        if (changing) Text("Saving…")
                        else Key(if (status.followed) "Unfollow on DN" else "Follow on DN") { confirm = true }
                    }
                }
            } else {
                val buttonPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                val localPin = if (showLibrary) artist.local else null
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically) {
                    if (localPin != null) {
                        PrimaryButton(onClick = { open(localPin) }, contentPadding = buttonPadding,
                            modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(painterResource(R.drawable.oh_library_big), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("In library", fontWeight = FontWeight.Bold)
                        }
                        SecondaryButton(onClick = { open(artist.radio) }, contentPadding = buttonPadding,
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(phoneRaised, lettering)) {
                            Icon(painterResource(R.drawable.oh_radio), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Artist radio")
                        }
                    } else {
                        PrimaryButton(onClick = { open(artist.radio) }, contentPadding = buttonPadding,
                            modifier = Modifier.heightIn(min = 48.dp)) {
                            Icon(painterResource(R.drawable.oh_radio), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Artist radio", fontWeight = FontWeight.Bold)
                        }
                    }
                    follow?.let { status ->
                        if (changing) Text("Saving…", color = muted)
                        else SecondaryButton(onClick = { confirm = true }, contentPadding = buttonPadding,
                            modifier = Modifier.heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(phoneRaised, lettering)) {
                            Text(if (status.followed) "Following on DN" else "Follow on DN")
                        }
                    }
                    LovedArtistButton(account, artist, expired, compact = true)
                }
                HorizontalDivider(Modifier.padding(top = 12.dp), color = muted.copy(alpha = .35f))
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
        if (songs.size > 1) item {
            if (television) Key("Play library songs (" + songs.size + ")") { play(songs, 0) }
            else SecondaryButton(onClick = { play(songs, 0) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Play library songs (" + songs.size + ")")
            }
        }
        itemsIndexed(entries) { index, entry ->
            val item = entry.sample
            val detail = listOf(item.artist.takeUnless { it == artist.name }.orEmpty(), item.context,
                if (entry.owned) "In library" else if (item.requested) "Requested" else "")
                .filter(String::isNotBlank).joinToString(" · ")
            if (television) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    entry.group?.let { Cover(account, "", Modifier.size(78.dp), tile = "group:$it") }
                    Column(Modifier.weight(1f)) {
                        Text(item.title, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (detail.isNotEmpty()) Text(detail, color = muted)
                    }
                    when {
                        entry.song != null -> Key("Play") { play(songs, entries.take(index).count { it.song != null }) }
                        pending == entry -> Text("Opening…")
                        entry.owned -> Key("Open") { pending = entry }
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
                        entry.song != null -> play(songs, entries.take(index).count { it.song != null })
                        entry.owned -> if (pending == null) pending = entry
                        item.kind == CatalogKind.Album && item.group != null -> details = item
                    }
                }
                Row(Modifier.fillMaxWidth().then(if (canOpen) Modifier.clip(RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = rowClick) else Modifier)
                    .padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    entry.group?.let { group ->
                        Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp))) {
                            Cover(account, entry.albumID.orEmpty(), Modifier.fillMaxSize(), tile = "group:$group")
                            if (entry.owned) Icon(painterResource(R.drawable.oh_library_big), "In library",
                                Modifier.align(Alignment.TopEnd).padding(3.dp).size(20.dp)
                                    .background(ink, CircleShape).padding(3.dp), tint = lime)
                        }
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(item.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = lettering,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (pending == entry) Text("Opening…", fontSize = 14.sp, color = lime)
                        else if (detail.isNotEmpty()) Text(detail, fontSize = 14.sp, color = muted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    when {
                        entry.song != null -> Icon(painterResource(R.drawable.oh_play), "Play " + item.title,
                            Modifier.size(18.dp), tint = lime)
                        entry.owned -> Icon(painterResource(R.drawable.oh_chevron_right), null,
                            Modifier.size(18.dp), tint = muted)
                        else -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.width(48.dp)) {
                                SampleButton(item, player, false, expired, headphones = true)
                            }
                            if (item.kind == CatalogKind.Album && item.group != null) {
                                Icon(painterResource(R.drawable.oh_chevron_right), null,
                                    Modifier.size(18.dp), tint = muted)
                            }
                        }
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
