package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.LibraryPageDisplay
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal fun Destination.catalogBucket(): CatalogBucket? = when (this) {
    Destination.Artists -> CatalogBucket.Artists
    Destination.Albums -> CatalogBucket.Albums
    Destination.Tracks -> CatalogBucket.Tracks
    else -> null
}

internal fun Destination.supportsInlineCatalog(): Boolean =
    this == Destination.All || catalogBucket() != null

@Stable
internal class InlineCatalogState {
    var artists by mutableStateOf<List<CatalogArtist>>(emptyList())
    var albums by mutableStateOf<List<CatalogItem>>(emptyList())
    var tracks by mutableStateOf<List<CatalogItem>>(emptyList())
    var next by mutableStateOf<CatalogPage?>(null)
    var incomplete by mutableStateOf(false)
    var notice by mutableStateOf<String?>(null)
    var loading by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var failed by mutableStateOf(false)
    var retry by mutableIntStateOf(0)
    var nextPage by mutableStateOf<CatalogPage?>(null)
    val receipts = mutableStateMapOf<String, String>()

    val hasResults: Boolean
        get() = artists.isNotEmpty() || albums.isNotEmpty() || tracks.isNotEmpty()

    fun clear() {
        artists = emptyList()
        albums = emptyList()
        tracks = emptyList()
        next = null
        incomplete = false
        notice = null
        loading = false
        loadingMore = false
        failed = false
        nextPage = null
        receipts.clear()
    }
}

@Composable
internal fun rememberInlineCatalog(
    account: DroppedNeedle.Session,
    enabled: Boolean,
    query: String,
    tab: Destination,
    expired: () -> Unit,
): InlineCatalogState {
    val state = remember(account) { InlineCatalogState() }
    val trimmed = query.trim()
    val active = enabled && trimmed.isNotEmpty() && !SongLink.present(trimmed) && tab.supportsInlineCatalog()
    val bucket = tab.catalogBucket()

    LaunchedEffect(account, active, trimmed, bucket, state.retry) {
        if (!active) {
            state.clear()
            return@LaunchedEffect
        }
        state.artists = emptyList()
        state.albums = emptyList()
        state.tracks = emptyList()
        state.next = null
        state.nextPage = null
        state.incomplete = false
        state.notice = null
        state.receipts.clear()
        state.loading = true
        state.loadingMore = false
        state.failed = false
        try {
            val page = bucket?.let { CatalogPage(it) }
            val result = account.catalogSearch(trimmed, page)
            ensureActive()
            state.artists = result.artists
            state.albums = result.items.filter { it.kind == CatalogKind.Album }
            state.tracks = result.items.filter { it.kind == CatalogKind.Track }
            state.next = result.next
            state.incomplete = result.incomplete
            state.notice = result.notice
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            ensureActive()
            expired()
        } catch (_: Exception) {
            ensureActive()
            state.failed = true
        } finally {
            state.loading = false
        }
    }

    LaunchedEffect(account, active, trimmed, bucket, state.nextPage) {
        val page = state.nextPage ?: return@LaunchedEffect
        if (!active) {
            state.nextPage = null
            return@LaunchedEffect
        }
        state.loadingMore = true
        state.failed = false
        try {
            val result = account.catalogSearch(trimmed, page)
            ensureActive()
            val seenArtists = state.artists.mapTo(mutableSetOf()) { it.id }
            state.artists = state.artists + result.artists.filter { seenArtists.add(it.id) }
            val seenGroups = state.albums.mapNotNullTo(mutableSetOf()) { it.group }
            state.albums = state.albums + result.items.filter {
                it.kind == CatalogKind.Album && (it.group == null || seenGroups.add(it.group!!))
            }
            state.tracks = state.tracks + result.items.filter { it.kind == CatalogKind.Track }
            state.next = result.next
            state.incomplete = state.incomplete || result.incomplete
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            ensureActive()
            expired()
        } catch (_: Exception) {
            ensureActive()
            state.failed = true
        } finally {
            state.loadingMore = false
            state.nextPage = null
        }
    }

    return state
}

internal fun LazyListScope.inlineCatalogSections(
    account: DroppedNeedle.Session,
    player: LibraryPlayer,
    state: InlineCatalogState,
    tab: Destination,
    display: LibraryPageDisplay,
    libraryArtistIds: Set<String>,
    expired: () -> Unit,
    openArtist: (CatalogArtist) -> Unit,
    openAlbum: (CatalogItem) -> Unit,
    requestSong: (CatalogRecording) -> Unit,
    addRecording: (CatalogRecording) -> Unit,
) {
    val visibleArtists = state.artists.filter { artist ->
        artist.local?.id?.let { it !in libraryArtistIds } ?: true
    }
    val showArtists = (tab == Destination.All || tab == Destination.Artists) && visibleArtists.isNotEmpty()
    val showAlbums = (tab == Destination.All || tab == Destination.Albums) && state.albums.isNotEmpty()
    val showTracks = (tab == Destination.All || tab == Destination.Tracks) && state.tracks.isNotEmpty()
    val anyVisible = showArtists || showAlbums || showTracks

    if (state.loading || state.failed || anyVisible || state.notice != null) {
        item("catalog-divider") {
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = muted.copy(alpha = .35f))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Heading(when (tab) {
                    Destination.Artists -> "Artists beyond your library"
                    Destination.Albums -> "Albums beyond your library"
                    Destination.Tracks -> "Songs beyond your library"
                    else -> "Beyond your library"
                })
                if (state.failed && !state.loading) {
                    TextButton(onClick = { state.retry++ }) { Text("Retry") }
                }
            }
        }
    }
    if (state.loading) {
        item("catalog-loading") {
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Searching beyond your library…", color = muted, style = MaterialTheme.typography.bodyMedium)
                LinearProgressIndicator(Modifier.fillMaxWidth(), color = lime)
            }
        }
        return
    }
    if (state.failed && !anyVisible) {
        item("catalog-failed") {
            Text("Couldn’t load results beyond your library.", color = muted)
        }
        return
    }
    if (state.incomplete && anyVisible) {
        item("catalog-incomplete") {
            Text("Some catalog results are still loading.", color = muted, style = MaterialTheme.typography.bodySmall)
        }
    }
    state.notice?.let { note ->
        item("catalog-notice") { Text(note, color = muted) }
    }

    val columns = if (display.grid) display.columns.coerceAtLeast(2) else 1

    if (showArtists) {
        if (tab == Destination.All) item("catalog-artists-heading") {
            Text("Artists", Modifier.padding(top = 4.dp), fontWeight = FontWeight.SemiBold, color = muted)
        }
        if (display.grid) {
            items((visibleArtists.size + columns - 1) / columns, key = { "catalog-artist-row:$it" }) { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(columns) { cell ->
                        Box(Modifier.weight(1f)) {
                            val artist = visibleArtists.getOrNull(line * columns + cell)
                            if (artist != null) {
                                InlineCatalogArtistTile(account, artist, display.compact) { openArtist(artist) }
                            }
                        }
                    }
                }
            }
        } else {
            itemsIndexed(visibleArtists, key = { _, artist -> "catalog-artist:" + artist.id }) { _, artist ->
                InlineCatalogArtistRow(account, artist, display.compact) { openArtist(artist) }
            }
        }
    }

    if (showAlbums) {
        if (tab == Destination.All) item("catalog-albums-heading") {
            Text("Albums", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold, color = muted)
        }
        if (display.grid) {
            items((state.albums.size + columns - 1) / columns, key = { "catalog-album-row:$it" }) { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(columns) { cell ->
                        Box(Modifier.weight(1f)) {
                            val album = state.albums.getOrNull(line * columns + cell)
                            if (album != null) {
                                InlineCatalogAlbumTile(account, album, display.compact) { openAlbum(album) }
                            }
                        }
                    }
                }
            }
        } else {
            itemsIndexed(state.albums, key = { index, album -> "catalog-album:${album.group ?: index}:$index" }) { _, album ->
                InlineCatalogAlbumRow(account, player, album, display.compact, expired) { openAlbum(album) }
            }
        }
    }

    if (showTracks) {
        if (tab == Destination.All) item("catalog-tracks-heading") {
            Text("Songs", Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold, color = muted)
        }
        itemsIndexed(state.tracks, key = { index, track -> "catalog-track:${track.recording?.id ?: index}:$index" }) { _, track ->
            InlineCatalogTrackRow(player, track, state.receipts[track.recording?.id], display.compact, expired,
                requestSong, addRecording)
        }
    }

    state.next?.let { nextPage ->
        item("catalog-load-more") {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center) {
                SecondaryButton(onClick = { if (!state.loadingMore) state.nextPage = nextPage },
                    enabled = !state.loadingMore) {
                    Text(if (state.loadingMore) "Loading…" else "Load more catalog results")
                }
            }
        }
    }
}

@Composable
private fun InlineCatalogArtistTile(account: DroppedNeedle.Session, artist: CatalogArtist, compact: Boolean, click: () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = click)
        .padding(bottom = if (compact) 4.dp else 10.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(CircleShape)) {
            Cover(account, "", Modifier.fillMaxSize(), tile = "artist:" + artist.id)
        }
        Text(artist.name, Modifier.padding(top = if (compact) 2.dp else 6.dp), fontWeight = FontWeight.Medium,
            color = lettering, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = artist.detail.ifBlank { if (artist.local != null) "In library" else "Catalog" }
        Text(sub, fontSize = 13.sp, color = if (artist.local != null) lime else muted,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InlineCatalogArtistRow(account: DroppedNeedle.Session, artist: CatalogArtist, compact: Boolean, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = click)
        .padding(vertical = if (compact) 4.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(if (compact) 40.dp else 48.dp).clip(CircleShape)) {
            Cover(account, "", Modifier.fillMaxSize(), tile = "artist:" + artist.id)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(artist.name, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = lettering,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            val detail = listOf(artist.detail, if (artist.local != null) "In library" else "Catalog")
                .filter(String::isNotBlank).joinToString(" · ")
            Text(detail, fontSize = 14.sp, color = if (artist.local != null) lime else muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
    }
}

@Composable
private fun InlineCatalogAlbumTile(account: DroppedNeedle.Session, album: CatalogItem, compact: Boolean, click: () -> Unit) {
    val showRequests = serverRequestsAllowed
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = click)
        .padding(bottom = if (compact) 4.dp else 10.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp))) {
            Cover(account, "", Modifier.fillMaxSize(), tile = album.group?.let { "group:$it" })
        }
        Text(album.title, Modifier.padding(top = if (compact) 2.dp else 5.dp), fontWeight = FontWeight.Medium,
            color = lettering, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val sub = listOf(album.artist, album.context, if (showRequests && album.requested) "Requested" else "")
            .filter(String::isNotBlank).joinToString(" · ")
        if (sub.isNotBlank()) Text(sub, fontSize = 13.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun InlineCatalogAlbumRow(
    account: DroppedNeedle.Session,
    player: LibraryPlayer,
    album: CatalogItem,
    compact: Boolean,
    expired: () -> Unit,
    click: () -> Unit,
) {
    val showRequests = serverRequestsAllowed
    val canOpen = album.group != null
    Row(Modifier.fillMaxWidth().then(if (canOpen) Modifier.clip(RoundedCornerShape(10.dp))
        .clickable(role = Role.Button, onClick = click) else Modifier)
        .padding(vertical = if (compact) 4.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.size(if (compact) 42.dp else 52.dp).clip(RoundedCornerShape(10.dp))) {
            Cover(account, "", Modifier.fillMaxSize(), tile = album.group?.let { "group:$it" })
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(album.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = lettering,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            val sub = listOf(album.artist, album.context, if (showRequests && album.requested) "Requested" else "")
                .filter(String::isNotBlank).joinToString(" · ")
            if (sub.isNotBlank()) Text(sub, fontSize = 14.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(48.dp)) {
            SampleButton(album, player, false, expired, headphones = true)
        }
        if (canOpen) Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
    }
}

@Composable
private fun InlineCatalogTrackRow(
    player: LibraryPlayer,
    track: CatalogItem,
    receipt: String?,
    compact: Boolean,
    expired: () -> Unit,
    requestSong: (CatalogRecording) -> Unit,
    addRecording: (CatalogRecording) -> Unit,
) {
    val showRequests = serverRequestsAllowed
    var menu by remember { mutableStateOf(false) }
    val recording = track.recording
    Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 3.dp else 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(track.title, fontSize = 16.sp, fontWeight = FontWeight.Medium, color = lettering,
                maxLines = if (compact) 1 else 2, overflow = TextOverflow.Ellipsis)
            val sub = listOf(track.artist, track.context,
                if (showRequests && track.requested) "Requested" else receipt.orEmpty())
                .filter(String::isNotBlank).joinToString(" · ")
            if (sub.isNotBlank()) Text(sub, fontSize = 14.sp,
                color = if (!receipt.isNullOrBlank()) lime else muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(48.dp)) {
            SampleButton(track, player, false, expired, headphones = true)
        }
        if (recording != null) {
            Box {
                AlbumIcon("More for " + track.title, R.drawable.oh_ellipsis_vertical, raised = false) { menu = true }
                ListeningMenu(menu, { menu = false }) {
                    if (showRequests && recording.canRequest && receipt == null && !track.requested) {
                        DropdownMenuItem(text = { Text("Request song") },
                            leadingIcon = { Icon(painterResource(R.drawable.oh_download), null, Modifier.size(18.dp)) },
                            onClick = { menu = false; requestSong(recording) })
                    }
                    DropdownMenuItem(text = { Text("Add to playlist") },
                        leadingIcon = { Icon(painterResource(R.drawable.oh_list_plus), null, Modifier.size(18.dp)) },
                        onClick = { menu = false; addRecording(recording) })
                }
            }
        }
    }
}

@Composable
internal fun InlineCatalogSongRequestDialog(
    account: DroppedNeedle.Session,
    state: InlineCatalogState,
    song: CatalogRecording,
    expired: () -> Unit,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Request song?") },
        text = { Text("Request “${song.title}” by ${song.artist} on your DN server?") },
        dismissButton = { Key("Cancel", click = dismiss) },
        confirmButton = {
            Key("Request") {
                dismiss()
                if (state.receipts[song.id] == null) {
                    state.receipts[song.id] = "Requesting…"
                    scope.launch {
                        state.receipts[song.id] = try {
                            account.requestRecording(song)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: SessionExpired) {
                            expired()
                            return@launch
                        } catch (_: Exception) {
                            "Couldn’t confirm. Check Requests before trying again."
                        }
                    }
                }
            }
        }
    )
}
