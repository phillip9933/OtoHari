package app.otohari.listening

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.WeakHashMap

private const val ARTIST_PREFS = "install"
private const val ARTIST_LIBRARY_ONLY_KEY = "interface.artist.library_only"

internal enum class ArtistPageTab { InLibrary, FullDiscography }

internal class PhoneArtistPageState(initialLibraryOnly: Boolean) {
    var activeTab by mutableStateOf(ArtistPageTab.InLibrary)
    var discographyGroup by mutableStateOf(DiscographyGroup.Albums)
    var libraryOnly by mutableStateOf(initialLibraryOnly)
    var profile by mutableStateOf<ArtistProfile?>(null)
    var profileLoaded by mutableStateOf(false)
    var profileFailed by mutableStateOf(false)
    var hasHeader by mutableStateOf(false)
    var scrollToDiscographyToken by mutableIntStateOf(0)
    var accountKey by mutableStateOf<String?>(null)
}

private val artistPageStates = WeakHashMap<DroppedNeedle.Session, MutableMap<String, PhoneArtistPageState>>()

@Composable
private fun rememberArtistPageState(account: DroppedNeedle.Session, artistId: String): PhoneArtistPageState {
    val context = LocalContext.current
    return remember(account, artistId) {
        val prefs = context.getSharedPreferences(ARTIST_PREFS, Context.MODE_PRIVATE)
        val libraryOnly = prefs.getBoolean(ARTIST_LIBRARY_ONLY_KEY, false)
        synchronized(artistPageStates) {
            val map = artistPageStates.getOrPut(account) { mutableMapOf() }
            map.getOrPut(artistId) { PhoneArtistPageState(libraryOnly) }
        }
    }
}

@Composable
internal fun ArtistTitle(artist: Pin, back: () -> Unit, settings: () -> Unit) {
    val language = LocalLanguage.current.active
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = true, click = back)
        Text(artist.title, Modifier.weight(1f).padding(horizontal = 8.dp), color = lettering,
            fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        PhoneIcon(language[InterfaceLabel.Settings], R.drawable.oh_menu, settings)
    }
}

@Composable
internal fun HeroFloatingButton(
    label: String,
    iconRes: Int,
    onClick: () -> Unit
) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Box(
            Modifier.size(42.dp)
                .background(ink.copy(alpha = .66f), CircleShape)
                .border(1.dp, lettering.copy(alpha = .16f), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(painterResource(iconRes), label, Modifier.size(20.dp), tint = lettering)
        }
    }
}

@Composable
internal fun ArtistHeroBackdrop(
    account: DroppedNeedle.Session,
    name: String,
    artistPin: Pin?,
    mbid: String?,
    topLeft: (@Composable BoxScope.() -> Unit)? = null,
    topRight: (@Composable BoxScope.() -> Unit)? = null,
    bottomContent: @Composable ColumnScope.() -> Unit
) {
    val store = LocalPortraits.current
    val tile = mbid?.let { "artist:$it" }
    val key = remember(store, artistPin, tile) { ArtistPortrait.key(store?.owner, artistPin, tile) }
    val revision = store?.revision(key)
    var bitmap by remember(account, artistPin, mbid, key, revision) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(account, artistPin, mbid, key, revision) {
        bitmap = try {
            val bytes = (if (key != null) store?.read(key) else null) ?: when {
                account.offlineOnly -> account.cachedArtwork("", artistPin, tile)
                artistPin != null -> account.artistImage(artistPin)
                tile != null -> account.artwork(tile)
                else -> null
            }
            bytes?.let { data ->
                withContext(Dispatchers.Default) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                    if (bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048) return@withContext null
                    bounds.inJustDecodeBounds = false
                    bounds.inSampleSize = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) > 1024 * bounds.inSampleSize) bounds.inSampleSize *= 2
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val heroWidth = minOf(maxWidth + 32.dp, 520.dp)
        Box(Modifier.requiredWidth(heroWidth).aspectRatio(1.25f).background(panel)) {
            val loaded = bitmap
            if (loaded != null) {
                Image(
                    loaded.asImageBitmap(),
                    contentDescription = "Photo of $name",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(R.drawable.oh_user_round),
                        contentDescription = null,
                        modifier = Modifier.size(64.dp),
                        tint = muted.copy(alpha = .35f)
                    )
                }
            }
            Box(
                Modifier.matchParentSize().background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        .38f to Color.Transparent,
                        .84f to ink.copy(alpha = .92f),
                        1f to ink
                    )
                )
            )
            if (topLeft != null) Box(Modifier.align(Alignment.TopStart).padding(horizontal = 14.dp, vertical = 8.dp)) {
                topLeft()
            }
            if (topRight != null) Box(Modifier.align(Alignment.TopEnd).padding(horizontal = 14.dp, vertical = 8.dp)) {
                topRight()
            }
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 18.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                content = bottomContent
            )
        }
    }
}

@Composable
internal fun PhoneArtistHeader(
    account: DroppedNeedle.Session, artist: Pin, home: HomeModel,
    source: BrowseSource, partial: Boolean, count: Int, shuffleControl: ShuffleControl,
    expired: () -> Unit, radio: (Pin) -> Unit, browse: (CatalogArtist) -> Unit,
    play: () -> Unit, shuffle: () -> Unit, more: () -> Unit, queue: () -> Unit,
    downloads: @Composable (() -> Unit) -> Unit,
    change: (ArtistSection, LibraryRelease) -> Unit
) {
    val section = source.artistSection
    val language = LocalLanguage.current.active
    val state = rememberArtistPageState(account, artist.id)
    var options by remember(artist.id, section) { mutableStateOf(false) }
    var reading by remember(artist.id) { mutableStateOf(false) }

    LaunchedEffect(account, artist.id, home.storageKey) {
        state.hasHeader = true
        state.accountKey = home.storageKey
    }

    LaunchedEffect(account, artist.id) {
        state.profileFailed = false
        try {
            state.profile = account.artistProfile(artist)
            state.profileLoaded = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            expired()
        } catch (_: Exception) {
            state.profileFailed = true
            state.profileLoaded = true
        }
    }

    val profile = state.profile
    val stats = remember(profile, count, artist.detail) {
        artistLibraryStats(profile?.albumCount, profile?.trackCount, count.takeIf { it > 0 })
            .ifBlank { profile?.summary.orEmpty().ifBlank { artist.detail } }
    }
    val bio = profile?.biography.orEmpty()
    val tags = profile?.tags.orEmpty().joinToString(" · ")
    val info = listOf(profile?.summary.orEmpty().ifBlank { artist.detail }, bio, tags).filter { it.isNotBlank() }

    if (reading && info.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { reading = false },
            title = { Text(artist.title) },
            text = { Text(info.joinToString("\n\n"), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { Key(language[InterfaceLabel.Close]) { reading = false } }
        )
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        ArtistHeroBackdrop(
            account = account,
            name = artist.title,
            artistPin = artist,
            mbid = artist.seed?.artist ?: profile?.catalog?.id,
            topRight = {
                Box {
                    HeroFloatingButton("More artist options", R.drawable.oh_ellipsis_vertical) { options = true }
                    ListeningMenu(options, { options = false }) {
                        PinButton(artist, home) { label, click ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { options = false; click() })
                        }
                        if (info.isNotEmpty()) {
                            DropdownMenuItem(text = { Text(language[InterfaceLabel.AppAbout]) }, onClick = { options = false; reading = true })
                        }
                        profile?.catalog?.let { catalog ->
                            DropdownMenuItem(text = { Text("Top charts & follow") }, onClick = { options = false; browse(catalog) })
                        }
                        (profile?.radio ?: artist.libraryRadio)?.let { station ->
                            DropdownMenuItem(text = { Text(language[InterfaceLabel.ArtistRadio]) }, onClick = { options = false; radio(station) })
                        }
                        if (count > 0) DropdownMenuItem(text = { Text("Track actions") }, onClick = { options = false; more() })
                        WebDetail(account.webPage(artist), "Open artist in web app", dropdown = true) { options = false }
                        for (next in ArtistSection.entries) if (next != section) {
                            DropdownMenuItem(
                                text = { Text(if (next == ArtistSection.Songs) "Artist overview" else next.label) },
                                onClick = { options = false; change(next, LibraryRelease.All) }
                            )
                        }
                        DropdownMenuItem(text = { Text("Play queue") }, onClick = { options = false; queue() })
                        downloads { options = false }
                    }
                }
            }
        ) {
            Text(
                artist.title,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = lettering,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.headlineMedium
            )
        }

        if (stats.isNotEmpty()) {
            Text(
                stats,
                color = muted,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (bio.isNotBlank() || tags.isNotBlank()) {
            Text(
                bio.ifBlank { tags },
                color = muted,
                textAlign = TextAlign.Center,
                maxLines = 2,
                lineHeight = 20.sp,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClickLabel = language[InterfaceLabel.AppAbout], role = Role.Button) { reading = true }
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }

        if (!state.libraryOnly && !account.offlineOnly) {
            Surface(
                onClick = {
                    state.activeTab = ArtistPageTab.FullDiscography
                    if (section != ArtistSection.Songs) change(ArtistSection.Songs, LibraryRelease.All)
                    state.scrollToDiscographyToken++
                },
                shape = RoundedCornerShape(20.dp),
                color = phoneRaised,
                contentColor = lettering,
                modifier = Modifier.padding(top = 6.dp).heightIn(min = 40.dp)
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(painterResource(R.drawable.oh_disc_3), null, Modifier.size(16.dp), tint = lime)
                    Text("Full discography", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(14.dp), tint = muted)
                }
            }
        }

        val station = profile?.radio ?: artist.libraryRadio
        val catalog = profile?.catalog
        if (count > 0 || station != null || catalog != null) {
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                if (count > 0) {
                    AlbumIcon(language[shuffleControl.label], shuffleControl.icon, click = shuffle)
                    PrimaryButton(
                        onClick = play,
                        modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 128.dp),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp)
                    ) {
                        Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(language[InterfaceLabel.Play], fontWeight = FontWeight.Bold)
                    }
                }
                station?.let {
                    AlbumIcon(language[InterfaceLabel.ArtistRadio], R.drawable.oh_radio) { radio(it) }
                }
                catalog?.let {
                    LovedArtistButton(account, it, expired, compact = true)
                }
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
        Text("Your albums", Modifier.weight(1f), fontSize = 18.sp, fontWeight = FontWeight.Bold)
        Box {
            SecondaryButton(onClick = { open = true }, shape = RoundedCornerShape(12.dp)) {
                Text(release.label, color = lettering)
                Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.padding(start = 8.dp).size(16.dp))
            }
            ListeningMenu(open, { open = false }) {
                for (type in LibraryRelease.entries) DropdownMenuItem(
                    text = { Text(type.label) },
                    onClick = { open = false; if (type != release) select(type) }
                )
            }
        }
    }
}

// These bounded previews never replace the artist-wide song cursor used for playback.
@Composable
private fun ArtistPreviewPage(
    account: DroppedNeedle.Session, source: BrowseSource, layout: HomeLayout,
    revision: Int, expired: () -> Unit, rows: @Composable (BrowsePage) -> Unit
) {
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
internal fun PhoneArtistOverview(
    account: DroppedNeedle.Session, source: BrowseSource, layout: HomeLayout,
    personal: MutableState<ArtistSection>, revision: Int, current: String?, expired: () -> Unit,
    open: (Pin, List<Pin>) -> Unit, change: (ArtistSection, LibraryRelease) -> Unit,
    play: (List<Track>, Int, Continuation?) -> Unit, more: (Track) -> Unit,
    player: LibraryPlayer? = LocalCoverPlayer.current
) {
    val artist = source.detail ?: return
    val language = LocalLanguage.current.active
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences(ARTIST_PREFS, Context.MODE_PRIVATE) }
    val state = rememberArtistPageState(account, artist.id)
    val scope = rememberCoroutineScope()
    val line = muted.copy(alpha = .35f)
    val tabBarBringIntoView = remember { BringIntoViewRequester() }

    // If mounted standalone in tests without PhoneArtistHeader, load profile so MBID resolves.
    LaunchedEffect(account, artist.id, state.hasHeader) {
        if (!state.hasHeader && !state.profileLoaded) {
            try {
                state.profile = account.artistProfile(artist)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SessionExpired) {
                expired()
            } catch (_: Exception) {
                state.profileFailed = true
            } finally {
                state.profileLoaded = true
            }
        }
    }

    LaunchedEffect(state.scrollToDiscographyToken) {
        if (state.scrollToDiscographyToken > 0) {
            tabBarBringIntoView.bringIntoView()
        }
    }

    val cache = remember(context) { ArtistDiscographyCache(File(context.cacheDir, "artist-discography")) }
    val accountKey = state.accountKey ?: account.connectedAddress
    val artistMbid = artist.seed?.artist?.takeIf { it.length == 36 } ?: state.profile?.catalog?.id

    var discography by remember(account, artist.id) { mutableStateOf<ArtistDiscography?>(null) }
    var discographyLoading by remember(account, artist.id) { mutableStateOf(false) }
    var discographyError by remember(account, artist.id) { mutableStateOf(false) }
    var discographyRetry by remember(account, artist.id) { mutableIntStateOf(0) }
    var discographyMoreLoading by remember(account, artist.id) { mutableStateOf(false) }
    var discographyDetails by remember(account, artist.id) { mutableStateOf<CatalogItem?>(null) }
    var confirmingRequest by remember(account, artist.id) { mutableStateOf<DiscographyRelease?>(null) }
    var requestBusy by remember(account, artist.id) { mutableStateOf(false) }
    var requestNotice by remember(account, artist.id) { mutableStateOf<String?>(null) }
    var openingRelease by remember(account, artist.id) { mutableStateOf<String?>(null) }

    discographyDetails?.let { item ->
        if (player != null) {
            CatalogAlbumDialog(account, player, item, false, expired) { discographyDetails = null }
        }
    }

    confirmingRequest?.let { release ->
        AlertDialog(
            onDismissRequest = { if (!requestBusy) confirmingRequest = null },
            title = { Text("Request ${release.title} on DN?") },
            text = { Text(listOfNotNull(release.artistName, release.year?.toString()).joinToString(" · ")) },
            dismissButton = { Key(language[InterfaceLabel.Cancel]) { if (!requestBusy) confirmingRequest = null } },
            confirmButton = {
                Key(language[InterfaceLabel.Requests]) {
                    if (!requestBusy) {
                        val target = release
                        confirmingRequest = null
                        requestBusy = true
                        requestNotice = null
                        scope.launch {
                            try {
                                val receipt = account.requestAlbum(target.catalogItem, null)
                                target.id?.let { rid ->
                                    discography = discography?.markRequested(rid)
                                    if (artistMbid != null) withContext(Dispatchers.IO) {
                                        cache.markRequested(accountKey, artistMbid, artist.title, rid)
                                    }
                                }
                                requestNotice = receipt
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: SessionExpired) {
                                expired()
                            } catch (_: Exception) {
                                requestNotice = language[InterfaceLabel.PickFailed]
                            } finally {
                                requestBusy = false
                            }
                        }
                    }
                }
            }
        )
    }

    // Independent parallel fetch + disk cache so library view & playback never block.
    LaunchedEffect(account, artist.id, artistMbid, state.libraryOnly, revision, discographyRetry) {
        if (state.libraryOnly || artistMbid == null) {
            discographyLoading = false
            return@LaunchedEffect
        }
        discographyError = false
        val cached = withContext(Dispatchers.IO) { cache.read(accountKey, artistMbid, artist.title) }
        if (cached != null && discography == null) {
            discography = cached.discography
        }
        if (account.offlineOnly) {
            discographyLoading = false
            return@LaunchedEffect
        }
        discographyLoading = true
        try {
            val fresh = account.artistDiscography(artistMbid, artist.title)
            currentCoroutineContext().ensureActive()
            discography = fresh
            if (!fresh.warming || !fresh.isEmpty) {
                withContext(Dispatchers.IO) { cache.write(accountKey, artistMbid, fresh) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            expired()
        } catch (_: Exception) {
            discographyError = true
        } finally {
            discographyLoading = false
        }
    }

    HorizontalDivider(Modifier.padding(top = 8.dp), color = line)

    // Underlined 2-tab switch (In your library | Full discography)
    val effectiveTab = if (state.libraryOnly) ArtistPageTab.InLibrary else state.activeTab
    Row(
        Modifier.fillMaxWidth().bringIntoViewRequester(tabBarBringIntoView).selectableGroup()
    ) {
        ArtistTabItem(
            label = "In your library",
            selected = effectiveTab == ArtistPageTab.InLibrary,
            enabled = true,
            modifier = Modifier.weight(1f)
        ) {
            state.activeTab = ArtistPageTab.InLibrary
        }
        ArtistTabItem(
            label = "Full discography",
            selected = effectiveTab == ArtistPageTab.FullDiscography,
            enabled = !state.libraryOnly,
            modifier = Modifier.weight(1f)
        ) {
            state.activeTab = ArtistPageTab.FullDiscography
        }
    }
    HorizontalDivider(color = line)

    // Visible Library only toggle persisted in SharedPreferences.
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(state.libraryOnly, role = Role.Switch) { next ->
                state.libraryOnly = next
                prefs.edit().putBoolean(ARTIST_LIBRARY_ONLY_KEY, next).apply()
                if (next) state.activeTab = ArtistPageTab.InLibrary
            }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(language[InterfaceLabel.LibraryOnly], color = lettering, style = MaterialTheme.typography.bodyMedium)
        ListeningSwitch(state.libraryOnly, null)
    }

    if (effectiveTab == ArtistPageTab.InLibrary) {
        var release by remember(source.detail?.id) { mutableStateOf(LibraryRelease.All) }
        ArtistReleasePicker(release) { release = it }
        ArtistPreviewPage(account, source.copy(artistSection = ArtistSection.Albums, release = release), layout, 0, expired) { page ->
            val albums = page.picks.map { it.pin }
            if (albums.isEmpty()) Text(
                if (page.next != null) "Check more releases for matches." else "No library releases of this type.",
                color = muted
            )
            for (row in albums.take(6).chunked(3)) Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                repeat(3) { index ->
                    val album = row.getOrNull(index)
                    if (album == null) Spacer(Modifier.weight(1f))
                    else Column(Modifier.weight(1f).clickable(role = Role.Button) { open(album, albums) }) {
                        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp))) {
                            Cover(account, album.id, Modifier.fillMaxSize())
                            Icon(
                                painterResource(R.drawable.oh_library_big), "In library",
                                Modifier.align(Alignment.TopEnd).padding(4.dp).size(22.dp)
                                    .background(ink, CircleShape).padding(4.dp),
                                tint = lime
                            )
                        }
                        Text(album.title, Modifier.padding(top = 4.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(album.detail, color = muted, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (page.owned?.partial == true) Text("Some release types are missing. Look under Unknown.", color = muted)
            if (albums.size > 6 || page.next != null) TextButton(onClick = { change(ArtistSection.Albums, release) }) {
                Text("View all albums")
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 10.dp), color = line)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("Your tracks", Modifier.padding(vertical = 12.dp), fontSize = 18.sp, fontWeight = FontWeight.Bold)
            Row(Modifier.selectableGroup().phonePanel(panel, RoundedCornerShape(12.dp)).padding(3.dp)) {
                for (choice in listOf(ArtistSection.Favorites, ArtistSection.Rated)) {
                    val selected = personal.value == choice
                    val color = if (selected) actionInk else lettering
                    Row(
                        Modifier.clip(RoundedCornerShape(10.dp)).background(if (selected) actionFill else panel)
                            .selectable(selected, role = Role.Tab) {
                                personal.value = choice
                                prefs.edit().putBoolean("interface.artist.rated", choice == ArtistSection.Rated).apply()
                            }
                            .heightIn(min = 44.dp).padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            painterResource(if (choice == ArtistSection.Rated) R.drawable.oh_star else R.drawable.oh_heart),
                            null, Modifier.size(16.dp), tint = color
                        )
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
            if (tracks.isEmpty()) Text(
                if (personal.value == ArtistSection.Rated) "No rated tracks." else "No favorite tracks.",
                color = muted
            )
            val choices = remember(preview) { InlineRows(preview) }
            preview.forEachIndexed { index, track ->
                SelectionCell(choices, index) { hold ->
                    PhonePlaylistTrack(
                        track, index, track.id == current, null, rating = ratings[track.id],
                        play = { play(tracks, index, query.continuation(page.next, page.page?.extent)) },
                        select = hold, more = { more(track) }
                    )
                }
            }
            if (tracks.size > 4 || page.next != null) TextButton(onClick = { change(personal.value, LibraryRelease.All) }) {
                Text(if (personal.value == ArtistSection.Rated) "View all rated tracks" else "View all favorites")
            }
        }
    } else {
        // Full discography section
        Spacer(Modifier.height(6.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            DiscographyGroup.entries.forEachIndexed { index, group ->
                SegmentedButton(
                    selected = state.discographyGroup == group,
                    onClick = { state.discographyGroup = group },
                    shape = SegmentedButtonDefaults.itemShape(index, DiscographyGroup.entries.size),
                    colors = phoneSegmentColors(),
                    icon = {}
                ) {
                    Text(language[group.label], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        requestNotice?.let { note ->
            Text(note, color = lime, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
        }

        val currentData = discography
        when {
            discographyLoading && currentData == null -> {
                DiscographyLoadingPlaceholders()
            }
            artistMbid == null && !state.profileLoaded -> {
                DiscographyLoadingPlaceholders()
            }
            artistMbid == null -> {
                Text(
                    if (state.profileFailed) "External discography is unavailable right now. Your library remains ready."
                    else "No MusicBrainz discography match found for this artist.",
                    color = muted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
            currentData == null && (discographyError || account.offlineOnly) -> {
                Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (account.offlineOnly) "Full discography is unavailable offline. Your library remains ready."
                        else "Full discography couldn’t be loaded right now. Your library remains ready.",
                        color = muted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (!account.offlineOnly) {
                        SecondaryButton(onClick = { discographyRetry++ }, shape = RoundedCornerShape(12.dp)) {
                            Text(language[InterfaceLabel.TryAgain])
                        }
                    }
                }
            }
            else -> {
                if (discographyError) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Couldn’t refresh discography. Showing saved copy.",
                            color = muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { discographyRetry++ }) { Text(language[InterfaceLabel.Retry]) }
                    }
                } else if (account.offlineOnly) {
                    Text(
                        "Offline · showing saved discography.",
                        color = muted,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                if (currentData?.warming == true) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            language[InterfaceLabel.ArtistWarming],
                            color = muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { discographyRetry++ }) { Text(language[InterfaceLabel.Refresh]) }
                    }
                }

                val rows = currentData?.entriesFor(state.discographyGroup).orEmpty()
                if (rows.isEmpty()) {
                    Text(
                        "No ${language[state.discographyGroup.label].lowercase()} found.",
                        color = muted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                } else {
                    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (release in rows) {
                            DiscographyReleaseRow(
                                account = account,
                                release = release,
                                player = player,
                                opening = openingRelease == (release.id ?: release.localAlbumId ?: release.title),
                                expired = expired,
                                onOpenOwned = {
                                    val key = release.id ?: release.localAlbumId ?: release.title
                                    if (openingRelease == null) {
                                        openingRelease = key
                                        scope.launch {
                                            try {
                                                val pin = account.resolveDiscographyAlbum(release)
                                                open(pin, listOf(pin))
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: SessionExpired) {
                                                expired()
                                            } catch (_: Exception) {
                                                requestNotice = language[InterfaceLabel.ArtistOpenFailed]
                                            } finally {
                                                openingRelease = null
                                            }
                                        }
                                    }
                                },
                                onPlayOwned = {
                                    val key = release.id ?: release.localAlbumId ?: release.title
                                    if (openingRelease == null) {
                                        openingRelease = key
                                        scope.launch {
                                            try {
                                                val pin = account.resolveDiscographyAlbum(release)
                                                val albumPage = account.tracks(false, source = pin)
                                                if (albumPage.tracks.isNotEmpty()) {
                                                    val next = BrowseSource(Destination.Albums, pin).continuation(albumPage.next, albumPage.extent)
                                                    play(albumPage.tracks, 0, next)
                                                } else {
                                                    open(pin, listOf(pin))
                                                }
                                            } catch (e: CancellationException) {
                                                throw e
                                            } catch (_: SessionExpired) {
                                                expired()
                                            } catch (_: Exception) {
                                                requestNotice = language[InterfaceLabel.ArtistOpenFailed]
                                            } finally {
                                                openingRelease = null
                                            }
                                        }
                                    }
                                },
                                onOpenCatalog = {
                                    if (release.id != null && player != null) {
                                        discographyDetails = release.catalogItem
                                    }
                                },
                                onRequest = {
                                    confirmingRequest = release
                                }
                            )
                        }
                    }
                }

                val nextOffset = currentData?.nextOffset
                if (currentData?.hasMore == true && nextOffset != null && !account.offlineOnly) {
                    if (discographyMoreLoading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = lime)
                    } else {
                        TextButton(
                            onClick = {
                                if (!discographyMoreLoading) {
                                    discographyMoreLoading = true
                                    scope.launch {
                                        try {
                                            val morePage = account.artistDiscography(artistMbid, artist.title, offset = nextOffset)
                                            val merged = (discography ?: currentData).append(morePage)
                                            discography = merged
                                            withContext(Dispatchers.IO) { cache.write(accountKey, artistMbid, merged) }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: SessionExpired) {
                                            expired()
                                        } catch (_: Exception) {
                                            discographyError = true
                                        } finally {
                                            discographyMoreLoading = false
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.padding(top = 4.dp)
                        ) {
                            Text(language[InterfaceLabel.LoadMore])
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistTabItem(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier
            .heightIn(min = 48.dp)
            .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = onClick)
            .alpha(if (enabled) 1f else .45f),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                color = if (selected) lime else muted,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            Modifier.fillMaxWidth().height(2.5.dp)
                .background(if (selected) lime else Color.Transparent)
        )
    }
}

@Composable
private fun DiscographyLoadingPlaceholders() {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(3) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(phoneRaised))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth(.65f).height(14.dp).clip(RoundedCornerShape(6.dp)).background(phoneRaised))
                    Box(Modifier.fillMaxWidth(.38f).height(11.dp).clip(RoundedCornerShape(6.dp)).background(phoneRaised.copy(alpha = .7f)))
                }
                Box(Modifier.size(36.dp).clip(CircleShape).background(phoneRaised))
            }
        }
    }
}

@Composable
internal fun DiscographyReleaseRow(
    account: DroppedNeedle.Session,
    release: DiscographyRelease,
    player: LibraryPlayer?,
    opening: Boolean,
    expired: () -> Unit,
    onOpenOwned: () -> Unit,
    onPlayOwned: () -> Unit,
    onOpenCatalog: () -> Unit,
    onRequest: () -> Unit
) {
    val language = LocalLanguage.current.active
    val showRequests = serverRequestsAllowed
    val canTapRow = release.inLibrary || release.id != null
    val rowClick = {
        if (release.inLibrary) onOpenOwned() else onOpenCatalog()
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .then(if (canTapRow) Modifier.clickable(role = Role.Button, onClick = rowClick) else Modifier)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(phoneRaised), contentAlignment = Alignment.Center) {
            when {
                release.inLibrary -> Cover(account, release.localAlbumId.orEmpty(), Modifier.fillMaxSize(), tile = release.id?.let { "group:$it" }, group = release.id)
                release.id != null -> Cover(account, "", Modifier.fillMaxSize(), tile = "group:${release.id}")
                else -> Icon(painterResource(R.drawable.oh_disc_3), null, Modifier.size(24.dp), tint = muted)
            }
        }

        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                release.title,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = lettering,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            when {
                opening -> {
                    Text(language[InterfaceLabel.ArtistOpening], fontSize = 13.sp, color = lime)
                }
                release.inLibrary -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        release.year?.let {
                            Text("$it · ", fontSize = 13.sp, color = muted)
                        }
                        Icon(painterResource(R.drawable.oh_check), null, Modifier.size(14.dp), tint = lime)
                        Text(language[InterfaceLabel.ExploreOwnedBadge], fontSize = 13.sp, color = lime, fontWeight = FontWeight.Medium)
                    }
                }
                release.requested -> {
                    val status = listOfNotNull(release.year?.toString(), language[InterfaceLabel.PickRequested]).joinToString(" · ")
                    Text(status, fontSize = 13.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                else -> {
                    val sub = release.year?.toString() ?: release.type
                    if (sub.isNotBlank()) {
                        Text(sub, fontSize = 13.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        when {
            release.inLibrary -> {
                IconButton(onClick = onPlayOwned, modifier = Modifier.size(48.dp)) {
                    Box(Modifier.size(40.dp).background(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.oh_play_filled),
                            contentDescription = "${language[InterfaceLabel.Play]} ${release.title}",
                            modifier = Modifier.size(17.dp),
                            tint = lettering
                        )
                    }
                }
            }
            else -> {
                if (player != null) {
                    SampleButton(release.catalogItem, player, false, expired, headphones = true)
                }
                if (release.requested) {
                    Box(
                        Modifier.size(44.dp)
                            .semantics { contentDescription = "${release.title} ${language[InterfaceLabel.PickRequested]}" },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(Modifier.size(40.dp).background(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.oh_timer), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                } else if (showRequests && release.requestable) {
                    IconButton(onClick = onRequest, modifier = Modifier.size(48.dp)) {
                        Box(Modifier.size(40.dp).background(phoneRaised, CircleShape), contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(R.drawable.oh_plus),
                                contentDescription = "${language[InterfaceLabel.PickRequest]} ${release.title}",
                                modifier = Modifier.size(18.dp),
                                tint = lettering
                            )
                        }
                    }
                }
            }
        }
    }
}
