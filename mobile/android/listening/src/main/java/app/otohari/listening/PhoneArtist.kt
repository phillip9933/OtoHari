package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.home.PinButton
import kotlinx.coroutines.CancellationException

@Composable
internal fun ArtistTitle(artist: Pin, back: () -> Unit, settings: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = back)
        Text(artist.title, Modifier.weight(1f), color = lime, fontWeight = FontWeight.Bold, fontSize = 23.sp,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        PhoneIcon(LocalLanguage.current.active[InterfaceLabel.Settings], R.drawable.oh_menu, settings)
    }
}

@Composable
internal fun PhoneArtistHeader(account: DroppedNeedle.Session, artist: Pin, home: HomeModel,
                               source: BrowseSource, partial: Boolean, count: Int, shuffleLabel: String,
                               expired: () -> Unit, radio: (Pin) -> Unit, browse: (CatalogArtist) -> Unit,
                               play: () -> Unit, shuffle: () -> Unit, more: () -> Unit, queue: () -> Unit, downloads: @Composable (() -> Unit) -> Unit,
                               change: (ArtistSection, LibraryRelease) -> Unit) {
    val section = source.artistSection
    val language = LocalLanguage.current.active
    var profile by remember(account, artist.id) { mutableStateOf<ArtistProfile?>(null) }
    var options by remember(artist.id, section) { mutableStateOf(false) }
    var reading by remember(artist.id) { mutableStateOf(false) }
    LaunchedEffect(account, artist.id) {
        try { profile = account.artistProfile(artist) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { /* Local tracks remain playable without a profile. */ }
    }
    val summary = profile?.summary.orEmpty().ifBlank { artist.detail }
    val bio = profile?.biography.orEmpty()
    val tags = profile?.tags.orEmpty().joinToString(" · ")
    val info = listOf(summary, bio, tags).filter { it.isNotBlank() }
    Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        ArtistPicture(account, artist.title, 98.dp, false, profile?.portrait, artist = artist)
        if (info.isNotEmpty()) Column(Modifier.weight(1f).clickable(onClickLabel = "About", role = Role.Button) { reading = true }) {
            if (summary.isNotEmpty()) Text(summary, color = muted, maxLines = if (bio.isBlank()) 2 else 1,
                style = MaterialTheme.typography.bodyMedium, overflow = TextOverflow.Ellipsis)
            if (bio.isNotBlank() || tags.isNotBlank()) Text(bio.ifBlank { tags }, color = muted, maxLines = 3, lineHeight = 22.sp, overflow = TextOverflow.Ellipsis)
        }
    }
    if (reading) AlertDialog(onDismissRequest = { reading = false }, title = { Text(artist.title) },
        text = { Text(info.joinToString("\n\n"), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { Key("Close") { reading = false } })
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val padding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        if (count > 0) {
            PrimaryButton(onClick = play, contentPadding = padding, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                Text(language[InterfaceLabel.PlayAll], Modifier.padding(start = 4.dp), fontWeight = FontWeight.Bold)
            }
            SecondaryButton(onClick = shuffle, contentPadding = padding, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(phoneRaised, lettering)) {
                Icon(painterResource(when (shuffleLabel) {
                    "Cancel shuffle" -> R.drawable.oh_x
                    "Retry shuffle" -> R.drawable.oh_refresh_cw
                    else -> R.drawable.oh_shuffle
                }), null, Modifier.size(18.dp))
                Text(if (shuffleLabel == "Shuffle") language[InterfaceLabel.ShuffleAll] else shuffleLabel, Modifier.padding(start = 4.dp))
            }
        }
        profile?.catalog?.let { LovedArtistButton(account, it, expired, compact = true) }
        Box {
            AlbumIcon("More artist options", R.drawable.oh_ellipsis_vertical) { options = true }
            ListeningMenu(options, { options = false }) {
                PinButton(artist, home) { label, click ->
                    DropdownMenuItem(text = { Text(label) }, onClick = { options = false; click() })
                }
                profile?.catalog?.let { catalog ->
                    DropdownMenuItem(text = { Text("All releases") }, onClick = { options = false; browse(catalog) })
                }
                (profile?.radio ?: artist.libraryRadio)?.let { station ->
                    DropdownMenuItem(text = { Text("Artist radio") }, onClick = { options = false; radio(station) })
                }
                if (count > 0) DropdownMenuItem(text = { Text("Track actions") }, onClick = { options = false; more() })
                WebDetail(account.webPage(artist), "Open artist in web app", dropdown = true) { options = false }
                for (next in ArtistSection.entries) if (next != section)
                    DropdownMenuItem(text = { Text(if (next == ArtistSection.Songs) "Artist overview" else next.label) },
                        onClick = { options = false; change(next, LibraryRelease.All) })
                DropdownMenuItem(text = { Text("Play queue") }, onClick = { options = false; queue() })
                downloads { options = false }
            }
        }
    }
    if (section != ArtistSection.Songs) {
        TextButton(onClick = { change(ArtistSection.Songs, LibraryRelease.All) }) { Text("Artist overview") }
        if (section == ArtistSection.Albums) {
            ArtistReleasePicker(source.release) { change(section, it) }
            if (partial) {
                Text("Some release types are missing. Look under Unknown.", color = muted)
                Key("Refresh types") { change(section, source.release) }
            }
        } else Heading(section.label)
    }
}

@Composable
private fun ArtistReleasePicker(release: LibraryRelease, select: (LibraryRelease) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Library", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Box {
            SecondaryButton(onClick = { open = true }, shape = RoundedCornerShape(12.dp)) {
                Text(release.label, color = lettering)
                Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.padding(start = 8.dp).size(16.dp))
            }
            ListeningMenu(open, { open = false }) {
                for (type in LibraryRelease.entries) DropdownMenuItem(text = { Text(type.label) },
                    onClick = { open = false; if (type != release) select(type) })
            }
        }
    }
}

// These bounded previews never replace the artist-wide song cursor used for playback.
@Composable
private fun ArtistPreviewPage(account: DroppedNeedle.Session, source: BrowseSource, layout: HomeLayout,
                              revision: Int, expired: () -> Unit, rows: @Composable (BrowsePage) -> Unit) {
    var page by remember(account, source) { mutableStateOf<BrowsePage?>(null) }
    var failed by remember(account, source) { mutableStateOf(false) }
    var retry by remember(account, source) { mutableIntStateOf(0) }
    LaunchedEffect(account, source, revision, retry) {
        failed = false
        try { page = source.load(account, layout) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { failed = true }
    }
    if (failed) TextButton(onClick = { retry++ }) { Text("Retry " + source.artistSection.label) }
    else page?.let { rows(it) } ?: Text("Loading…", color = muted)
}

@Composable
internal fun PhoneArtistOverview(account: DroppedNeedle.Session, source: BrowseSource, layout: HomeLayout,
                                 personal: MutableState<ArtistSection>, revision: Int, current: String?, expired: () -> Unit,
                                 open: (Pin, List<Pin>) -> Unit, change: (ArtistSection, LibraryRelease) -> Unit,
                                 play: (List<Track>, Int, Continuation?) -> Unit, more: (Track) -> Unit) {
    var release by remember(source.detail?.id) { mutableStateOf(LibraryRelease.All) }
    val prefs = LocalContext.current.getSharedPreferences("install", android.content.Context.MODE_PRIVATE)
    val line = muted.copy(alpha = .35f)
    HorizontalDivider(Modifier.padding(top = 12.dp), color = line)
    ArtistReleasePicker(release) { release = it }
    ArtistPreviewPage(account, source.copy(artistSection = ArtistSection.Albums, release = release), layout, 0, expired) { page ->
        val albums = page.picks.map { it.pin }
        if (albums.isEmpty()) Text(if (page.next != null) "Check more releases for matches." else "No library releases of this type.", color = muted)
        for (row in albums.take(6).chunked(3)) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            repeat(3) { index ->
                val album = row.getOrNull(index)
                if (album == null) Spacer(Modifier.weight(1f))
                else Column(Modifier.weight(1f).clickable(role = Role.Button) { open(album, albums) }) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp))) {
                        Cover(account, album.id, Modifier.fillMaxSize())
                        Icon(painterResource(R.drawable.oh_library_big), "In library",
                            Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp).background(ink, CircleShape).padding(4.dp), tint = lime)
                    }
                    Text(album.title, Modifier.padding(top = 4.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(album.detail, color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (page.owned?.partial == true) Text("Some release types are missing. Look under Unknown.", color = muted)
        if (albums.size > 6 || page.next != null) TextButton(onClick = { change(ArtistSection.Albums, release) }) { Text("View all albums") }
    }
    HorizontalDivider(Modifier.padding(vertical = 10.dp), color = line)
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text("Your tracks", Modifier.padding(vertical = 12.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.selectableGroup().phonePanel(panel, RoundedCornerShape(12.dp)).padding(3.dp)) {
            for (choice in listOf(ArtistSection.Favorites, ArtistSection.Rated)) {
                val selected = personal.value == choice
                val color = if (selected) actionInk else lettering
                Row(Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) actionFill else panel)
                    .selectable(selected, role = Role.Tab) {
                        personal.value = choice
                        prefs.edit().putBoolean("interface.artist.rated", choice == ArtistSection.Rated).apply()
                    }
                    .heightIn(min = 44.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(if (choice == ArtistSection.Rated) R.drawable.oh_star else R.drawable.oh_heart),
                        null, Modifier.size(16.dp), tint = color)
                    Text(choice.label, Modifier.padding(start = 4.dp), color = color, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    val query = source.copy(artistSection = personal.value)
    ArtistPreviewPage(account, query, layout, revision, expired) { page ->
        val tracks = page.page?.tracks.orEmpty()
        val preview = tracks.take(4)
        var ratings by remember(query, preview, revision) { mutableStateOf(emptyMap<String, Int>()) }
        LaunchedEffect(query, preview, revision) {
            if (query.artistSection == ArtistSection.Rated && preview.isNotEmpty())
                ratings = optional(expired) { account.ratings(preview) }.orEmpty()
        }
        if (tracks.isEmpty()) Text(if (personal.value == ArtistSection.Rated) "No rated tracks." else "No favorite tracks.", color = muted)
        val choices = remember(preview) { InlineRows(preview) }
        preview.forEachIndexed { index, track ->
            SelectionCell(choices, index) { hold ->
                PhonePlaylistTrack(track, index, track.id == current, null, rating = ratings[track.id],
                    play = { play(tracks, index, query.continuation(page.next)) }, select = hold, more = { more(track) })
            }
        }
        if (tracks.size > 4 || page.next != null) TextButton(onClick = { change(personal.value, LibraryRelease.All) }) {
            Text(if (personal.value == ArtistSection.Rated) "View all rated tracks" else "View all favorites")
        }
    }
}
