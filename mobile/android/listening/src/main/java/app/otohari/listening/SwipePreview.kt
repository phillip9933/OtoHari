package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer

internal fun Destination.previewTitle(requests: Boolean, language: AppLanguage): String {
    if (requests) return language[InterfaceLabel.Requests]
    val heading = PhoneTab.entries.firstOrNull { it.route == this }?.label
        ?: LibraryBlock.entries.firstOrNull { it.destination == this }?.heading ?: InterfaceLabel.Library
    return language[heading]
}

internal fun LibraryLayout.previewKeys(filters: List<FilteredSection>): List<String> {
    val keys = visible.map { it.key }
    return if (directory && filters.onBoard(false).isEmpty()) keys.take(toolsIndex)
        else filters.sectionKeys(keys, false).take(7)
}

@Composable
private fun LibraryDirectoryPreview(home: app.otohari.home.HomeModel?, language: AppLanguage) {
    val layout = home?.library ?: LibraryLayout().forPhone(null, false)
    val filters = home?.filters.orEmpty()
    for (key in layout.previewKeys(filters)) {
        val block = LibraryBlock.entries.find { it.key == key }
        if (block != null) {
            DirectoryLink(layout.label(block, language), block.icon, category = block.category) {}
        } else filters.find { it.key == key }?.let {
            DirectoryLink(it.name, R.drawable.oh_sliders_horizontal) {}
        }
    }
}

@Composable
private fun PreviewDock(tab: Destination?, offline: Boolean, account: DroppedNeedle.Session, player: LibraryPlayer?) {
    player?.current?.let { song ->
        MiniPlayer(account, player, song, player.player.playWhenReady, foreground = false, touch = true,
            expand = {}, queue = {}, restoreShortcut = false, restored = {})
    }
    PhoneNavigation(tab, offline, {}) {}
}

/** Keep a small description of the return destination, never a second live player or library. */
@Composable
internal fun BrowseGesture(
    account: DroppedNeedle.Session,
    source: BrowseSource,
    requests: Boolean,
    picks: List<Pick>,
    home: app.otohari.home.HomeModel?,
    currentTab: PhoneTab?,
    tabs: List<PhoneTab>,
    offline: Boolean,
    blocked: Boolean,
    navigateTab: (PhoneTab) -> Unit
) {
    val host = LocalPhoneMotion.current ?: return
    SectionGesture(currentTab, tabs, offline, home, !blocked, perform = navigateTab)
    val language = LocalLanguage.current.active
    val title = source.destination.previewTitle(requests, language)
    val showingHome = !requests && source.isHome
    val sample = remember(picks) { picks.take(6) }
    val pins = if (showingHome && home != null) home.layout.pins.take(6) else emptyList()
    val offer = home?.yearOffer?.takeIf { showingHome && it.year > home.dismissedYear }
    val section = sample.firstOrNull()?.shelf?.takeIf { it.isNotBlank() }?.let { title ->
        val shelf = if (showingHome) HomeShelf.entries.find { it.title == title } else null
        shelf?.let { home?.layout?.titles?.get(it) ?: it.label(language) } ?: title
    }
    SideEffect {
        host.browse = { player ->
            if (source.detail != null) DetailPreview(account, source.detail!!)
            else {
                if (showingHome) PhoneHeader(account.offlineOnly, title = title) {}
                Column(Modifier.weight(1f).fillMaxWidth()) {
                    if (offer != null) {
                        HomeTicket(offer.year, {}, {})
                    }
                    if (!showingHome) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            PageTitle(false, title)
                            Spacer(Modifier.weight(1f))
                            if (!requests && source.destination == Destination.Library)
                                PhoneIcon(language[InterfaceLabel.SavedEditLibrary], R.drawable.oh_pencil) {}
                        }
                    }
                    if (!requests && source.destination == Destination.Library) {
                        LibraryDirectoryPreview(home, language)
                    } else if (!requests) {
                        if (pins.isNotEmpty()) {
                            Heading(language[InterfaceLabel.HomePinned])
                            pins.forEach { PreviewLine(account, it) }
                        }
                        section?.let { PhoneSection(it) {} }
                        if (sample.isNotEmpty() && sample.first().pin.kind == Kind.Album) {
                            for (pair in sample.takeWhile { it.pin.kind == Kind.Album }.chunked(2)) {
                                Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    for ((pin) in pair) Column(Modifier.weight(1f)) {
                                        Cover(account, pin.id, Modifier.fillMaxWidth().aspectRatio(1f), cacheOnly = true, returnPreview = true)
                                        Text(pin.title, color = lettering, fontWeight = FontWeight.Bold,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(pin.detail, color = muted, fontSize = 13.sp, maxLines = 1)
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        } else for (pick in sample) PreviewLine(account, pick.pin)
                    }
                }
                PreviewDock(if (requests) null else source.destination, account.offlineOnly, account, player)
            }
        }
    }
}

@Composable
private fun PreviewHeading(title: String) {
    Text(title, Modifier.padding(vertical = 12.dp), fontSize = 26.sp, fontWeight = FontWeight.Bold,
        color = lime, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun PreviewLine(account: DroppedNeedle.Session, pin: Pin) {
    val artist = pin.takeIf { it.kind == Kind.Artist }
    val cover = if (pin.kind == Kind.Album) pin.id else pin.albumId
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (artist != null || cover.isNotBlank()) Cover(account, cover, Modifier.size(46.dp),
            artist = artist, cacheOnly = true, returnPreview = true)
        Column(Modifier.weight(1f)) {
            Text(pin.title, color = lettering, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (pin.detail.isNotBlank()) Text(pin.detail, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DetailPreview(account: DroppedNeedle.Session, pin: Pin, turn: AlbumTurn? = null, library: LibraryPlayer? = null) {
    if (pin.kind == Kind.Album) {
        val read = turn?.preview(pin)
        val page = read?.page?.page
        val tracks = page?.tracks.orEmpty()
        val album = remember(pin.key) { AlbumDetails() }
        val context = androidx.compose.ui.platform.LocalContext.current
        val stars = remember { mutableStateOf(context.getSharedPreferences("display", android.content.Context.MODE_PRIVATE)
            .getBoolean("albumStars", false)) }
        val offline = library?.downloads?.status?.collectAsState()?.value
        val rows = rememberPlaylistRows(tracks, offline, PlaylistAvailability.All)
        LazyColumn(Modifier.fillMaxSize(), userScrollEnabled = false) {
            item {
                PhoneAlbumHeader(account, pin, album, stars, tracks, tracks.size, page?.next != null,
                    false, {}, rows.savedCount, PlaylistAvailability.All, {}, ShuffleControl.Start, {}, {},
                    if (library?.downloads != null && tracks.isNotEmpty()) ({}) else null, {}, {}, {}, {}, {},
                    artwork = read?.artwork)
            }
            itemsIndexed(tracks) { index, track ->
                val info = album.trackInfo(track, pin, stars.value, page?.serverPlays?.get(track.id))
                PhoneAlbumTrack(track, index + 1, track.id == library?.current?.id, info, album, {}, {}, {})
            }
        }
    } else {
        ArtistTitle(pin, {}, {})
        Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Cover(account, "", Modifier.size(112.dp).clip(CircleShape), artist = pin)
            Text(pin.detail, color = muted, maxLines = 4, overflow = TextOverflow.Ellipsis)
        }
    }
}

// Both destinations use the same margins when moving away from the edge-to-edge player.
@Composable
private fun Modifier.returnInsets() = if (LocalImmersivePlayer.current) padding(horizontal = 16.dp, vertical = 8.dp) else this

@Composable
internal fun SwipePreview(target: SwipeTarget, account: DroppedNeedle.Session, library: LibraryPlayer,
                          browse: @Composable ColumnScope.(LibraryPlayer?) -> Unit) {
    val language = LocalLanguage.current.active
    Column(Modifier.fillMaxSize().background(ink)) {
        when (target) {
            SwipeTarget.Browse -> browse(null)
            is SwipeTarget.Section -> SectionPreview(target.tab, target.offline, target.home, account, library)
            is SwipeTarget.Settings -> {
                val offline = library.preferences.offlineOnly.collectAsState().value || account.offlineOnly
                val topics = SettingsTopic.matching(target.query, downloads = library.downloads != null,
                    online = !offline, cache = account.viewedMedia != null,
                    listener = library.preferences.hasListener, history = library.offlineHistory != null, speakerPicker = true)
                PhoneSettingsDirectory(account, library, rememberScrollState(target.scroll), offline, topics,
                    target.query, {}, {}, {}, {}, {}, {}, {}, {}, preview = true) {}
            }
            is SwipeTarget.Detail -> DetailPreview(account, target.pin, target.albumTurn, library)
            is SwipeTarget.Song -> BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                // A refill may finish while the listener is still dragging.
                val order by library.upcoming.collectAsState()
                val paged by library.hasMoreSongs.collectAsState()
                val song = remember(target.step, order, paged, repeatMode(library.player)) {
                    library.swipeNeighbor(target.step)
                }
                if (song == null) Text(language[InterfaceLabel.NextTrack], color = lime)
                else if (maxHeight >= maxWidth * .7f && song.track().artworkId.isNotBlank()) {
                    Cover(account, song.track(), Modifier.fillMaxSize(), library.downloads)
                } else PreviewLine(account, song)
            }
            is SwipeTarget.Player -> when (target.pane) {
                PlayerPane.Mini -> Column(Modifier.fillMaxSize().returnInsets()) { browse(library) }
                PlayerPane.Queue -> {
                    val occurrence by library.occurrence.collectAsState()
                    key(occurrence) {
                        Column(Modifier.fillMaxSize().returnInsets()) {
                            Queue(library, library.queue, library.player.currentMediaItemIndex, false, account,
                                expired = {}, savePlaylist = {}, back = {}, more = {})
                        }
                    }
                }
                PlayerPane.Playing -> library.current?.let { song ->
                    Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.padding(14.dp), tint = lettering)
                    Cover(account, song, Modifier.weight(1f, fill = false).aspectRatio(1f)
                        .align(Alignment.CenterHorizontally), library.downloads)
                    PreviewHeading(song.title)
                    Text(song.artist, color = lettering, fontSize = 17.sp, maxLines = 1)
                    LinearProgressIndicator(progress = { if (library.duration > 0) library.player.currentPosition.toFloat() / library.duration else 0f },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp), color = lime)
                    Row(Modifier.fillMaxWidth().padding(bottom = 32.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        for (image in listOf(R.drawable.oh_skip_back,
                            if (library.player.playWhenReady) R.drawable.oh_pause_filled else R.drawable.oh_play_filled,
                            R.drawable.oh_skip_forward)) Icon(painterResource(image), null, Modifier.size(32.dp), tint = lettering)
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.SectionPreview(
    tab: PhoneTab,
    offline: Boolean,
    home: app.otohari.home.HomeModel?,
    account: DroppedNeedle.Session,
    library: LibraryPlayer
) {
    val language = LocalLanguage.current.active
    val title = language[tab.label]
    if (tab == PhoneTab.Home) {
        PhoneHeader(offline, title = title) {}
    }
    Column(Modifier.weight(1f).fillMaxWidth()) {
        if (tab != PhoneTab.Home) {
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                PageTitle(false, title)
                Spacer(Modifier.weight(1f))
                if (tab == PhoneTab.Library)
                    PhoneIcon(language[InterfaceLabel.SavedEditLibrary], R.drawable.oh_pencil) {}
            }
        }
        when (tab) {
            PhoneTab.Home -> {
                val pins = home?.layout?.pins.orEmpty().take(6)
                if (pins.isNotEmpty()) {
                    Heading(language[InterfaceLabel.HomePinned])
                    pins.forEach { PreviewLine(account, it) }
                }
            }
            PhoneTab.Library -> LibraryDirectoryPreview(home, language)
            else -> Unit
        }
    }
    PreviewDock(if (tab == PhoneTab.Requests) null else tab.route, offline, account, library)
}
