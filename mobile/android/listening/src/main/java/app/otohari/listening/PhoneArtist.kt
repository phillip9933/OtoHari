package app.otohari.listening

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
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
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.SavedMusic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.WeakHashMap
import kotlin.random.Random

private const val ARTIST_PREFS = ArtistPageLayout.PREFS_NAME
private const val ARTIST_LIBRARY_ONLY_KEY = "interface.artist.library_only"

private class ArtistTitleCallbacks(val back: () -> Unit, val settings: () -> Unit)

private val artistTitleCallbacks = mutableStateMapOf<String, ArtistTitleCallbacks>()
private val mountedArtistHeaders = mutableStateMapOf<String, Int>()

internal class PhoneArtistPageState(
    initialLibraryOnly: Boolean,
    initialLayout: ArtistPageLayout
) {
    var discographyGroup by mutableStateOf(DiscographyGroup.Albums)
    var libraryOnly by mutableStateOf(initialLibraryOnly)
    var layout by mutableStateOf(initialLayout)
    var customizingLayout by mutableStateOf(false)
    var profile by mutableStateOf<ArtistProfile?>(null)
    var profileLoaded by mutableStateOf(false)
    var profileFailed by mutableStateOf(false)
    var hasHeader by mutableStateOf(false)
    // The return animation only needs these values, never the track list or live callbacks.
    var returnCount = 0
    var returnShuffle = ShuffleControl.Start
    val returnLove = mutableStateOf<ArtistLovePreview?>(null)
    var scrollToTopToken by mutableIntStateOf(0)
    var accountKey by mutableStateOf<String?>(null)
}

private val artistPageStates = WeakHashMap<DroppedNeedle.Session, MutableMap<String, PhoneArtistPageState>>()

@Composable
private fun rememberArtistPageState(account: DroppedNeedle.Session, artistId: String): PhoneArtistPageState {
    val context = LocalContext.current
    return remember(account, artistId) {
        val prefs = context.getSharedPreferences(ARTIST_PREFS, Context.MODE_PRIVATE)
        val libraryOnly = prefs.getBoolean(ARTIST_LIBRARY_ONLY_KEY, false)
        val layout = ArtistPageLayout.decode(prefs.getString(ArtistPageLayout.PREFS_KEY, null))
        synchronized(artistPageStates) {
            val map = artistPageStates.getOrPut(account) { mutableMapOf() }
            map.getOrPut(artistId) { PhoneArtistPageState(libraryOnly, layout) }
        }
    }
}

@Composable
internal fun ArtistTitle(artist: Pin, back: () -> Unit, settings: () -> Unit) {
    val language = LocalLanguage.current.active
    DisposableEffect(artist.id, back, settings) {
        artistTitleCallbacks[artist.id] = ArtistTitleCallbacks(back, settings)
        onDispose { artistTitleCallbacks.remove(artist.id) }
    }
    if ((mountedArtistHeaders[artist.id] ?: 0) > 0) return
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = true, click = back)
        Text(
            artist.title,
            Modifier.weight(1f).padding(horizontal = 8.dp),
            color = lettering,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        PhoneIcon(language[InterfaceLabel.Settings], R.drawable.oh_menu, settings)
    }
}

@Composable
internal fun HeroFloatingButton(
    label: String,
    iconRes: Int,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(48.dp)
            .semantics {
                contentDescription = label
                text = AnnotatedString(label)
            }
    ) {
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
    returnPreview: Boolean = false,
    bottomContent: @Composable ColumnScope.() -> Unit
) {
    val store = LocalPortraits.current
    val tile = mbid?.let { "artist:$it" }
    val key = remember(store, artistPin, tile) { ArtistPortrait.key(store?.owner, artistPin, tile) }
    val revision = store?.revision(key)
    // Both the swipe and the remounted page start with the same session-scoped artwork.
    // Keep artist IDs separate from album IDs and invalidate any changed portrait override.
    val previews = LocalPhoneMotion.current?.albumPreviews
    val previewKey = artistPin?.let { "\u0000artist:$key:$revision:${it.id}" }
    var bitmap by remember(account, artistPin, mbid, key, revision, previews) {
        mutableStateOf(previewKey?.let { previews?.get(it) })
    }

    LaunchedEffect(account, artistPin, mbid, key, revision, previews, returnPreview) {
        if (returnPreview) return@LaunchedEffect
        val decoded = try {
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
        if (decoded != null) {
            bitmap = decoded
            if (previewKey != null) previews?.put(previewKey, decoded)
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
                        .36f to Color.Transparent,
                        .82f to ink.copy(alpha = .92f),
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

private enum class ArtistActions(val title: String, val icon: Int) {
    Music("Browse music", R.drawable.oh_disc_3),
    Playback("Playback & downloads", R.drawable.oh_headphones),
    Details("Artist info & tools", R.drawable.oh_info)
}

private fun ArtistSection.menuIcon() = when (this) {
    ArtistSection.Songs -> R.drawable.oh_user_round
    ArtistSection.Popularity -> R.drawable.oh_audio_lines
    ArtistSection.Albums -> R.drawable.oh_disc_3
    ArtistSection.Appearances -> R.drawable.oh_list_music
    ArtistSection.Favorites -> R.drawable.oh_heart
    ArtistSection.Rated -> R.drawable.oh_star
    ArtistSection.Related -> R.drawable.oh_users_round
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistActionsSheet(title: String, group: ArtistActions?, back: () -> Unit,
                               close: () -> Unit, rows: @Composable ColumnScope.() -> Unit) {
    val language = LocalLanguage.current.active
    ModalBottomSheet(onDismissRequest = close, containerColor = panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (group != null) AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = back)
            Text(group?.title ?: title, Modifier.weight(1f).padding(horizontal = 8.dp),
                color = lettering, style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            AlbumIcon(language[InterfaceLabel.Close], R.drawable.oh_x, raised = false, click = close)
        }
        key(group) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
                content = rows)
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
    change: (ArtistSection, LibraryRelease) -> Unit,
    back: (() -> Unit)? = null
) {
    val section = source.artistSection
    val language = LocalLanguage.current.active
    val context = LocalContext.current
    val store = LocalCoverPlayer.current?.downloads
    val state = rememberArtistPageState(account, artist.id)
    var options by remember(artist.id, section) { mutableStateOf(false) }
    var downloadOptionsOpen by remember(artist.id) { mutableStateOf(false) }
    var reading by remember(artist.id) { mutableStateOf(false) }
    val topBringIntoView = remember { BringIntoViewRequester() }

    DisposableEffect(artist.id) {
        mountedArtistHeaders[artist.id] = (mountedArtistHeaders[artist.id] ?: 0) + 1
        onDispose {
            val next = (mountedArtistHeaders[artist.id] ?: 1) - 1
            if (next <= 0) mountedArtistHeaders.remove(artist.id) else mountedArtistHeaders[artist.id] = next
        }
    }

    LaunchedEffect(account, artist.id, home.storageKey) {
        state.hasHeader = true
        state.accountKey = home.storageKey
        val prefs = context.getSharedPreferences(ARTIST_PREFS, Context.MODE_PRIVATE)
        state.libraryOnly = prefs.getBoolean(ARTIST_LIBRARY_ONLY_KEY, false)
        state.layout = ArtistPageLayout.decode(prefs.getString(ArtistPageLayout.PREFS_KEY, null))
    }

    LaunchedEffect(state.scrollToTopToken) {
        if (state.scrollToTopToken > 0) {
            topBringIntoView.bringIntoView()
        }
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

    val titleCallbacks = artistTitleCallbacks[artist.id]
    val effectiveBack = back ?: titleCallbacks?.back
    val effectiveSettings = titleCallbacks?.settings

    val profile = state.profile
    val bio = profile?.biography.orEmpty()
    val tags = profile?.tags.orEmpty().joinToString(" · ")
    val info = listOf(profile?.summary.orEmpty().ifBlank { artist.detail }, bio, tags).filter { it.isNotBlank() }

    if (options) {
        var group by remember { mutableStateOf<ArtistActions?>(null) }
        fun finish(action: () -> Unit) {
            options = false
            action()
        }
        ArtistActionsSheet(artist.title, group, back = { group = null }, close = { options = false }) {
            when (group) {
                null -> {
                    PinButton(artist, home) { label, click ->
                        MenuAction(false, R.drawable.oh_pin, label) { finish(click) }
                    }
                    if (section == ArtistSection.Songs) {
                        MenuAction(false, R.drawable.oh_sliders_horizontal, "Customize artist page") {
                            finish { state.customizingLayout = true }
                        }
                    }
                    HorizontalDivider(color = muted.copy(alpha = .25f))
                    ArtistActions.entries.forEach { item ->
                        TextButton(onClick = { group = item }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
                            Icon(painterResource(item.icon), null, Modifier.size(19.dp), tint = lettering)
                            Text(item.title, Modifier.weight(1f).padding(start = 12.dp), color = lettering,
                                style = MaterialTheme.typography.bodyLarge)
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                }
                ArtistActions.Music -> ArtistSection.entries.filter { it != section }.forEach { next ->
                    val title = when (next) {
                        ArtistSection.Songs -> "Artist overview"
                        ArtistSection.Popularity -> "Top Songs"
                        else -> next.label
                    }
                    MenuAction(false, next.menuIcon(), title) { finish { change(next, LibraryRelease.All) } }
                }
                ArtistActions.Playback -> {
                    if (count > 0) MenuAction(false, R.drawable.oh_list_checks, "Track actions") { finish(more) }
                    MenuAction(false, R.drawable.oh_list_music, "Play queue") { finish(queue) }
                    if (store != null && count > 0) {
                        HorizontalDivider(color = muted.copy(alpha = .25f))
                        downloads { options = false }
                        MenuAction(false, R.drawable.oh_download, "Download options") {
                            finish { downloadOptionsOpen = true }
                        }
                    }
                }
                ArtistActions.Details -> {
                    if (info.isNotEmpty()) MenuAction(false, R.drawable.oh_info, language[InterfaceLabel.AppAbout]) {
                        finish { reading = true }
                    }
                    profile?.catalog?.let { catalog ->
                        MenuAction(false, R.drawable.oh_disc_3, "Top charts & follow") { finish { browse(catalog) } }
                    }
                    WebDetail(account.webPage(artist), "Open artist in web app") { options = false }
                    effectiveSettings?.let { openSettings ->
                        MenuAction(false, R.drawable.oh_menu, language[InterfaceLabel.Settings]) { finish(openSettings) }
                    }
                }
            }
        }
    }

    if (reading && info.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = { reading = false },
            title = { Text(artist.title) },
            text = { Text(info.joinToString("\n\n"), Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { Key(language[InterfaceLabel.Close]) { reading = false } }
        )
    }

    if (downloadOptionsOpen && store != null) {
        ArtistDownloadOptionsSheet(
            account = account,
            artist = artist,
            store = store,
            expired = expired,
            onDismiss = { downloadOptionsOpen = false }
        )
    }

    SideEffect {
        state.returnCount = count
        state.returnShuffle = shuffleControl
    }
    LibraryArtistHero(
        account, artist, state, count, shuffleControl, effectiveBack, { options = true },
        shuffle, play, radio, expired, modifier = Modifier.bringIntoViewRequester(topBringIntoView)
    )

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

// Reuse the visible header without registering title callbacks, fetching the artist or querying favorites.
@Composable
internal fun ArtistReturnPreview(account: DroppedNeedle.Session, artist: Pin) {
    val state = rememberArtistPageState(account, artist.id)
    LibraryArtistHero(
        account, artist, state, state.returnCount, state.returnShuffle,
        back = {}, options = {}, shuffle = {}, play = {}, radio = {}, expired = {}, returnPreview = true
    )
}

@Composable
private fun LibraryArtistHero(
    account: DroppedNeedle.Session, artist: Pin, state: PhoneArtistPageState, count: Int, shuffleControl: ShuffleControl,
    back: (() -> Unit)?, options: () -> Unit, shuffle: () -> Unit, play: () -> Unit,
    radio: (Pin) -> Unit, expired: () -> Unit, modifier: Modifier = Modifier, returnPreview: Boolean = false
) {
    val language = LocalLanguage.current.active
    val profile = state.profile
    val stats = remember(profile, count, artist.detail) {
        artistLibraryStats(profile?.albumCount, profile?.trackCount, count.takeIf { it > 0 })
            .ifBlank { profile?.summary.orEmpty().ifBlank { artist.detail } }
    }
    Column(
        modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        ArtistHeroBackdrop(
            account = account,
            name = artist.title,
            artistPin = artist,
            mbid = artist.seed?.artist ?: profile?.catalog?.id,
            returnPreview = returnPreview,
            topLeft = back?.let { onBack ->
                {
                    HeroFloatingButton(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, onBack)
                }
            },
            topRight = {
                HeroFloatingButton("More artist options", R.drawable.oh_ellipsis_vertical, options)
            }
        ) {
            Text(
                artist.title,
                modifier = Modifier.semantics { heading() },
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

        val station = profile?.radio ?: artist.libraryRadio
        val catalog = profile?.catalog
        if (count > 0 || station != null || catalog != null) {
            FlowRow(
                Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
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
                    LovedArtistButton(account, it, expired, compact = true,
                        lastLove = state.returnLove, returnPreview = returnPreview)
                }
            }
        }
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

private class ArtistSectionResult(
    val page: BrowsePage? = null,
    val loading: Boolean = false,
    val failed: Boolean = false
)

@Composable
private fun rememberArtistSection(
    account: DroppedNeedle.Session,
    source: BrowseSource,
    layout: HomeLayout,
    revision: Int,
    expired: () -> Unit,
    silentFailure: Boolean = false
): Pair<ArtistSectionResult, () -> Unit> {
    var page by remember(account, source) { mutableStateOf<BrowsePage?>(null) }
    var failed by remember(account, source) { mutableStateOf(false) }
    var loading by remember(account, source) { mutableStateOf(true) }
    var retry by remember(account, source) { mutableIntStateOf(0) }
    LaunchedEffect(account, source, revision, retry) {
        loading = true
        failed = false
        try {
            page = source.load(account, layout)
        } catch (e: CancellationException) {
            throw e
        } catch (_: SessionExpired) {
            expired()
        } catch (_: Exception) {
            if (!silentFailure) failed = true
        } finally {
            loading = false
        }
    }
    return ArtistSectionResult(page, loading, failed) to { retry++ }
}

@Composable
private fun ArtistPreviewPage(
    account: DroppedNeedle.Session,
    source: BrowseSource,
    layout: HomeLayout,
    revision: Int,
    expired: () -> Unit,
    rows: @Composable (BrowsePage) -> Unit
) {
    val (result, retry) = rememberArtistSection(account, source, layout, revision, expired)
    when {
        result.failed -> TextButton(onClick = retry) { Text("Retry " + source.artistSection.label) }
        result.page != null -> rows(result.page)
        else -> Text("Loading…", color = muted)
    }
}

@Composable
private fun ArtistSectionHeading(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null
) {
    Row(
        modifier.fillMaxWidth().padding(top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            title,
            color = lettering,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() }
        )
        trailing?.invoke()
    }
}

private fun Pin.albumYearLabel(): String {
    year?.let { return it.toString() }
    val tail = detail.substringAfterLast(" · ").trim()
    if (tail.length == 4 && tail.all(Char::isDigit)) return tail
    return detail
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

    fun saveLayout(next: ArtistPageLayout) {
        state.layout = next
        prefs.edit().putString(ArtistPageLayout.PREFS_KEY, next.encode()).apply()
    }

    // If mounted standalone in tests without PhoneArtistHeader, load profile & prefs so MBID and layout resolve.
    LaunchedEffect(account, artist.id, state.hasHeader) {
        if (!state.hasHeader) {
            state.libraryOnly = prefs.getBoolean(ARTIST_LIBRARY_ONLY_KEY, false)
            state.layout = ArtistPageLayout.decode(prefs.getString(ArtistPageLayout.PREFS_KEY, null))
            if (!state.profileLoaded) {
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
    }

    val discographyVisible = !state.libraryOnly && state.layout.isVisible(ArtistWidget.FullDiscography)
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
    var readingBio by remember(artist.id) { mutableStateOf(false) }

    discographyDetails?.let { item ->
        if (player != null) {
            CatalogAlbumDialog(account, player, item, false, expired) { discographyDetails = null }
        }
    }

    if (readingBio) {
        val profile = state.profile
        val info = listOf(
            profile?.summary.orEmpty().ifBlank { artist.detail },
            profile?.biography.orEmpty(),
            profile?.tags.orEmpty().joinToString(" · ")
        ).filter { it.isNotBlank() }
        if (info.isNotEmpty()) {
            AlertDialog(
                onDismissRequest = { readingBio = false },
                title = { Text(artist.title) },
                text = { Text(info.joinToString("\n\n"), Modifier.verticalScroll(rememberScrollState())) },
                confirmButton = { Key(language[InterfaceLabel.Close]) { readingBio = false } }
            )
        }
    }

    if (state.customizingLayout) {
        ArtistLayoutEditorSheet(
            layout = state.layout,
            onChange = ::saveLayout,
            onReset = { saveLayout(ArtistPageLayout.default()) },
            onDismiss = { state.customizingLayout = false }
        )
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
    LaunchedEffect(account, artist.id, artistMbid, discographyVisible, revision, discographyRetry) {
        if (!discographyVisible || artistMbid == null) {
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

    val visibleWidgets = state.layout.visibleWidgets
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        visibleWidgets.forEachIndexed { widgetIndex, widget ->
            val showDivider = widgetIndex > 0 && !(widget == ArtistWidget.FullDiscography && !discographyVisible)
            when (widget) {
                ArtistWidget.InLibrary -> {
                    if (showDivider) HorizontalDivider(color = line)
                    InLibraryWidget(
                        account = account,
                        source = source,
                        layout = layout,
                        revision = revision,
                        libraryOnly = state.libraryOnly,
                        onToggleLibraryOnly = { next ->
                            state.libraryOnly = next
                            prefs.edit().putBoolean(ARTIST_LIBRARY_ONLY_KEY, next).apply()
                        },
                        expired = expired,
                        open = open,
                        change = change
                    )
                }

                ArtistWidget.TrackSpotlight -> {
                    if (showDivider) HorizontalDivider(color = line)
                    TrackSpotlightWidget(
                        account = account,
                        source = source,
                        layout = layout,
                        personal = personal,
                        revision = revision,
                        current = current,
                        expired = expired,
                        play = play,
                        more = more,
                        change = change
                    )
                }

                ArtistWidget.FullDiscography -> if (discographyVisible) {
                    if (showDivider) HorizontalDivider(color = line)
                    FullDiscographyWidget(
                        account = account,
                        artist = artist,
                        artistMbid = artistMbid,
                        profileLoaded = state.profileLoaded,
                        profileFailed = state.profileFailed,
                        discography = discography,
                        discographyLoading = discographyLoading,
                        discographyError = discographyError,
                        discographyMoreLoading = discographyMoreLoading,
                        discographyGroup = state.discographyGroup,
                        openingRelease = openingRelease,
                        requestNotice = requestNotice,
                        player = player,
                        expired = expired,
                        onBackToTop = { state.scrollToTopToken++ },
                        onSelectGroup = { state.discographyGroup = it },
                        onRetry = { discographyRetry++ },
                        onOpenCatalog = { item -> discographyDetails = item },
                        onRequest = { rel -> confirmingRequest = rel },
                        onOpenOwned = { release ->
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
                        onPlayOwned = { release ->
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
                        onLoadMore = { nextOffset ->
                            val currentData = discography ?: return@FullDiscographyWidget
                            if (!discographyMoreLoading && artistMbid != null) {
                                discographyMoreLoading = true
                                scope.launch {
                                    try {
                                        val morePage = account.artistDiscography(artistMbid, artist.title, offset = nextOffset)
                                        val merged = currentData.append(morePage)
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
                        }
                    )
                }

                ArtistWidget.Bio -> {
                    val bio = state.profile?.biography.orEmpty()
                    val tags = state.profile?.tags.orEmpty()
                    val summary = state.profile?.summary.orEmpty()
                    if (bio.isNotBlank() || tags.isNotEmpty()) {
                        if (showDivider) HorizontalDivider(color = line)
                        ArtistBioWidget(
                            summary = summary,
                            bio = bio,
                            tags = tags,
                            onReadMore = { readingBio = true }
                        )
                    }
                }

                ArtistWidget.TopSongs, ArtistWidget.Favorites, ArtistWidget.Rated -> {
                    if (showDivider) HorizontalDivider(color = line)
                    val tab = when (widget) {
                        ArtistWidget.TopSongs -> SpotlightTab.TopSongs
                        ArtistWidget.Favorites -> SpotlightTab.Favorites
                        else -> SpotlightTab.Rated
                    }
                    StandaloneTrackSectionWidget(
                        title = widget.title,
                        emptyMessage = tab.emptyText,
                        seeAllLabel = tab.seeAllText,
                        section = tab.section,
                        account = account,
                        source = source,
                        layout = layout,
                        revision = revision,
                        current = current,
                        expired = expired,
                        play = play,
                        more = more,
                        change = change
                    )
                }

                ArtistWidget.SimilarArtists -> {
                    SimilarArtistsWidget(
                        account = account,
                        source = source,
                        layout = layout,
                        revision = revision,
                        showDivider = showDivider,
                        dividerColor = line,
                        expired = expired,
                        open = open
                    )
                }
            }
        }

        // Subtle customization trigger at the bottom of the stacked page as well as in the ⋮ menu.
        Row(
            Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.Center
        ) {
            TextButton(onClick = { state.customizingLayout = true }) {
                Icon(painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(16.dp), tint = muted)
                Spacer(Modifier.width(6.dp))
                Text("Edit layout", color = muted, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

@Composable
private fun InLibraryWidget(
    account: DroppedNeedle.Session,
    source: BrowseSource,
    layout: HomeLayout,
    revision: Int,
    libraryOnly: Boolean,
    onToggleLibraryOnly: (Boolean) -> Unit,
    expired: () -> Unit,
    open: (Pin, List<Pin>) -> Unit,
    change: (ArtistSection, LibraryRelease) -> Unit
) {
    val language = LocalLanguage.current.active
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ArtistSectionHeading(
            title = "In your library",
            trailing = {
                Row(
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .toggleable(libraryOnly, role = Role.Checkbox, onValueChange = onToggleLibraryOnly)
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    DraftCheck(libraryOnly, onCheckedChange = null)
                    Text(
                        language[InterfaceLabel.LibraryOnly],
                        color = muted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        )

        ArtistPreviewPage(account, source.copy(artistSection = ArtistSection.Albums, release = LibraryRelease.All), layout, revision, expired) { page ->
            val albums = page.picks.map { it.pin }
            if (albums.isEmpty()) {
                Text("No library albums.", color = muted, style = MaterialTheme.typography.bodyMedium)
            } else {
                LazyRow(
                    Modifier.fillMaxWidth().ownHorizontalDrag(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(albums, key = { it.key }) { album ->
                        Column(
                            Modifier
                                .width(124.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { open(album, albums) }
                        ) {
                            Box(Modifier.size(124.dp).clip(RoundedCornerShape(12.dp)).background(phoneRaised)) {
                                Cover(account, album.id, Modifier.fillMaxSize())
                            }
                            Text(
                                album.title,
                                Modifier.padding(top = 6.dp),
                                color = lettering,
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val yearLabel = album.albumYearLabel()
                            if (yearLabel.isNotBlank()) {
                                Text(
                                    yearLabel,
                                    color = muted,
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
                if (page.owned?.partial == true) {
                    Text("Some release types are missing. Look under Unknown.", color = muted, style = MaterialTheme.typography.bodySmall)
                }
                if (albums.size > 6 || page.next != null) {
                    TextButton(
                        onClick = { change(ArtistSection.Albums, LibraryRelease.All) },
                        contentPadding = PaddingValues(horizontal = 0.dp)
                    ) {
                        Text("View all albums", color = lime)
                    }
                }
            }
        }
    }
}

private enum class SpotlightTab(val title: String, val section: ArtistSection, val emptyText: String, val seeAllText: String) {
    TopSongs("Top Songs", ArtistSection.Popularity, "No top songs found.", "View all top songs"),
    Favorites("My Favorites", ArtistSection.Favorites, "No favorite tracks.", "View all favorites"),
    Rated("My Rated", ArtistSection.Rated, "No rated tracks.", "View all rated tracks")
}

@Composable
private fun TrackSpotlightWidget(
    account: DroppedNeedle.Session,
    source: BrowseSource,
    layout: HomeLayout,
    personal: MutableState<ArtistSection>,
    revision: Int,
    current: String?,
    expired: () -> Unit,
    play: (List<Track>, Int, Continuation?) -> Unit,
    more: (Track) -> Unit,
    change: (ArtistSection, LibraryRelease) -> Unit
) {
    val tabs = SpotlightTab.entries
    val initialPage = remember(source.detail?.id) {
        if (personal.value == ArtistSection.Rated) 2 else 0
    }
    val pagerState = rememberPagerState(initialPage = initialPage) { tabs.size }
    val scope = rememberCoroutineScope()

    val topSongsQuery = remember(source) { source.copy(artistSection = ArtistSection.Popularity) }
    val favoritesQuery = remember(source) { source.copy(artistSection = ArtistSection.Favorites) }
    val ratedQuery = remember(source) { source.copy(artistSection = ArtistSection.Rated) }

    val (topResult, retryTop) = rememberArtistSection(account, topSongsQuery, layout, revision, expired)
    val (favResult, retryFav) = rememberArtistSection(account, favoritesQuery, layout, revision, expired)
    val (ratedResult, retryRated) = rememberArtistSection(account, ratedQuery, layout, revision, expired)

    LaunchedEffect(pagerState.currentPage) {
        when (tabs[pagerState.currentPage]) {
            SpotlightTab.Favorites -> personal.value = ArtistSection.Favorites
            SpotlightTab.Rated -> personal.value = ArtistSection.Rated
            SpotlightTab.TopSongs -> Unit
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .selectableGroup()
                    .phonePanel(panel, RoundedCornerShape(12.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                tabs.forEachIndexed { index, tab ->
                    val selected = pagerState.currentPage == index
                    val textColor = if (selected) actionInk else lettering
                    Box(
                        Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(10.dp))
                            .background(if (selected) actionFill else Color.Transparent)
                            .selectable(selected = selected, role = Role.Tab) {
                                scope.launch { pagerState.animateScrollToPage(index) }
                            }
                            .heightIn(min = 42.dp)
                            .padding(horizontal = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            tab.title,
                            color = textColor,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Row(
                Modifier.padding(start = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                repeat(tabs.size) { index ->
                    val active = pagerState.currentPage == index
                    Box(
                        Modifier
                            .size(if (active) 8.dp else 6.dp)
                            .clip(CircleShape)
                            .background(if (active) lime else muted.copy(alpha = .38f))
                    )
                }
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxWidth().ownHorizontalDrag(),
            verticalAlignment = Alignment.Top
        ) { pageIndex ->
            val tab = tabs[pageIndex]
            val (query, result, retry) = when (tab) {
                SpotlightTab.TopSongs -> Triple(topSongsQuery, topResult, retryTop)
                SpotlightTab.Favorites -> Triple(favoritesQuery, favResult, retryFav)
                SpotlightTab.Rated -> Triple(ratedQuery, ratedResult, retryRated)
            }
            Column(Modifier.fillMaxWidth()) {
                when {
                    result.failed -> TextButton(onClick = retry) { Text("Retry " + tab.title) }
                    result.page == null -> Text("Loading…", color = muted)
                    else -> ArtistTrackRows(
                        account = account,
                        query = query,
                        page = result.page,
                        revision = revision,
                        current = current,
                        emptyMessage = tab.emptyText,
                        seeAllLabel = tab.seeAllText,
                        fetchRatings = tab == SpotlightTab.Rated,
                        expired = expired,
                        play = play,
                        more = more,
                        seeAll = { change(tab.section, LibraryRelease.All) }
                    )
                }
            }
        }
    }
}

@Composable
private fun StandaloneTrackSectionWidget(
    title: String,
    emptyMessage: String,
    seeAllLabel: String,
    section: ArtistSection,
    account: DroppedNeedle.Session,
    source: BrowseSource,
    layout: HomeLayout,
    revision: Int,
    current: String?,
    expired: () -> Unit,
    play: (List<Track>, Int, Continuation?) -> Unit,
    more: (Track) -> Unit,
    change: (ArtistSection, LibraryRelease) -> Unit
) {
    val query = remember(source, section) { source.copy(artistSection = section) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        ArtistSectionHeading(title)
        ArtistPreviewPage(account, query, layout, revision, expired) { page ->
            ArtistTrackRows(
                account = account,
                query = query,
                page = page,
                revision = revision,
                current = current,
                emptyMessage = emptyMessage,
                seeAllLabel = seeAllLabel,
                fetchRatings = section == ArtistSection.Rated,
                expired = expired,
                play = play,
                more = more,
                seeAll = { change(section, LibraryRelease.All) }
            )
        }
    }
}

@Composable
private fun ArtistTrackRows(
    account: DroppedNeedle.Session,
    query: BrowseSource,
    page: BrowsePage,
    revision: Int,
    current: String?,
    emptyMessage: String,
    seeAllLabel: String,
    fetchRatings: Boolean,
    expired: () -> Unit,
    play: (List<Track>, Int, Continuation?) -> Unit,
    more: (Track) -> Unit,
    seeAll: () -> Unit
) {
    val tracks = page.page?.tracks.orEmpty()
    val preview = tracks.take(5)
    var ratings by remember(query, preview, revision) { mutableStateOf(emptyMap<String, Int>()) }
    LaunchedEffect(query, preview, revision, fetchRatings) {
        if (fetchRatings && preview.isNotEmpty()) {
            ratings = optional(expired) { account.ratings(preview) }.orEmpty()
        }
    }
    if (tracks.isEmpty()) {
        Text(emptyMessage, color = muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 6.dp))
    } else {
        val choices = remember(preview) { InlineRows(preview) }
        preview.forEachIndexed { index, track ->
            SelectionCell(choices, index) { hold ->
                ArtistSongRow(
                    account, track, index, track.id == current, page.page?.listenBrainzCounts?.get(track.id),
                    rating = ratings[track.id],
                    play = { play(tracks, index, query.continuation(page.next, page.page?.extent)) },
                    select = hold,
                    more = { more(track) }
                )
            }
        }
        if (tracks.size > 5 || page.next != null) {
            TextButton(onClick = seeAll, contentPadding = PaddingValues(horizontal = 0.dp)) {
                Text(seeAllLabel, color = lime)
            }
        }
    }
}

internal fun artistListensLabel(listens: Long): String {
    val count = java.text.NumberFormat.getIntegerInstance().format(listens)
    return "$count ListenBrainz " + if (listens == 1L) "listen" else "listens"
}

@Composable
internal fun ArtistSongRow(
    account: DroppedNeedle.Session,
    track: Track,
    index: Int,
    current: Boolean,
    listens: Long?,
    rating: Int? = null,
    play: () -> Unit,
    select: () -> Unit,
    more: () -> Unit
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).semantics { selected = current }.combinedClickable(role = Role.Button, onClick = play,
            onLongClickLabel = "Select tracks", onLongClick = select).padding(vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text((index + 1).toString(), Modifier.widthIn(min = 20.dp), color = muted,
                style = MaterialTheme.typography.bodySmall)
            Cover(account, track, Modifier.size(44.dp).clip(RoundedCornerShape(7.dp)), LocalCoverPlayer.current?.downloads)
            Column(Modifier.weight(1f)) {
                Text(track.title, color = if (current) lime else lettering, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.album.ifBlank { track.artist }, color = muted, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (listens != null) {
                    Text(artistListensLabel(listens),
                        color = muted, style = MaterialTheme.typography.bodySmall)
                }
                if (rating != null && rating in 1..5) Text("★".repeat(rating), color = lime, style = MaterialTheme.typography.bodySmall)
            }
            Icon(painterResource(R.drawable.oh_library_big), "In your library", Modifier.size(16.dp), tint = lime)
        }
        AlbumIcon("More for " + track.title, R.drawable.oh_ellipsis_vertical, raised = false, click = more)
    }
}

@Composable
private fun FullDiscographyWidget(
    account: DroppedNeedle.Session,
    artist: Pin,
    artistMbid: String?,
    profileLoaded: Boolean,
    profileFailed: Boolean,
    discography: ArtistDiscography?,
    discographyLoading: Boolean,
    discographyError: Boolean,
    discographyMoreLoading: Boolean,
    discographyGroup: DiscographyGroup,
    openingRelease: String?,
    requestNotice: String?,
    player: LibraryPlayer?,
    expired: () -> Unit,
    onBackToTop: () -> Unit,
    onSelectGroup: (DiscographyGroup) -> Unit,
    onRetry: () -> Unit,
    onOpenCatalog: (CatalogItem) -> Unit,
    onRequest: (DiscographyRelease) -> Unit,
    onOpenOwned: (DiscographyRelease) -> Unit,
    onPlayOwned: (DiscographyRelease) -> Unit,
    onLoadMore: (Int) -> Unit
) {
    val language = LocalLanguage.current.active
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ArtistSectionHeading(
            title = "Full discography",
            trailing = {
                IconButton(onClick = onBackToTop, modifier = Modifier.size(48.dp)) {
                    Box(
                        Modifier.size(36.dp).background(phoneRaised, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            painterResource(R.drawable.oh_arrow_left),
                            contentDescription = "Back to top",
                            modifier = Modifier.size(16.dp).rotate(90f),
                            tint = lettering
                        )
                    }
                }
            }
        )

        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            DiscographyGroup.entries.forEachIndexed { index, group ->
                SegmentedButton(
                    selected = discographyGroup == group,
                    onClick = { onSelectGroup(group) },
                    shape = SegmentedButtonDefaults.itemShape(index, DiscographyGroup.entries.size),
                    colors = phoneSegmentColors(),
                    icon = {}
                ) {
                    Text(language[group.label], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        requestNotice?.let { note ->
            Text(note, color = lime, style = MaterialTheme.typography.bodySmall)
        }

        when {
            discographyLoading && discography == null -> {
                DiscographyLoadingPlaceholders()
            }
            artistMbid == null && !profileLoaded -> {
                DiscographyLoadingPlaceholders()
            }
            artistMbid == null -> {
                Text(
                    if (profileFailed) "External discography is unavailable right now. Your library remains ready."
                    else "No MusicBrainz discography match found for this artist.",
                    color = muted,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }
            discography == null && (discographyError || account.offlineOnly) -> {
                Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (account.offlineOnly) "Full discography is unavailable offline. Your library remains ready."
                        else "Full discography couldn’t be loaded right now. Your library remains ready.",
                        color = muted,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (!account.offlineOnly) {
                        SecondaryButton(onClick = onRetry, shape = RoundedCornerShape(12.dp)) {
                            Text(language[InterfaceLabel.TryAgain])
                        }
                    }
                }
            }
            else -> {
                if (discographyError) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "Couldn’t refresh discography. Showing saved copy.",
                            color = muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRetry) { Text(language[InterfaceLabel.Retry]) }
                    }
                } else if (account.offlineOnly) {
                    Text(
                        "Offline · showing saved discography.",
                        color = muted,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (discography?.warming == true) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            language[InterfaceLabel.ArtistWarming],
                            color = muted,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = onRetry) { Text(language[InterfaceLabel.Refresh]) }
                    }
                }

                val rows = discography?.entriesFor(discographyGroup).orEmpty()
                if (rows.isEmpty()) {
                    Text(
                        "No ${language[discographyGroup.label].lowercase()} found.",
                        color = muted,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 8.dp)
                    )
                } else {
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (release in rows) {
                            DiscographyReleaseRow(
                                account = account,
                                release = release,
                                player = player,
                                opening = openingRelease == (release.id ?: release.localAlbumId ?: release.title),
                                expired = expired,
                                onOpenOwned = { onOpenOwned(release) },
                                onPlayOwned = { onPlayOwned(release) },
                                onOpenCatalog = {
                                    if (release.id != null && player != null) {
                                        onOpenCatalog(release.catalogItem)
                                    }
                                },
                                onRequest = { onRequest(release) }
                            )
                        }
                    }
                }

                val nextOffset = discography?.nextOffset
                if (discography?.hasMore == true && nextOffset != null && !account.offlineOnly) {
                    if (discographyMoreLoading) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp), color = lime)
                    } else {
                        TextButton(onClick = { onLoadMore(nextOffset) }) {
                            Text(language[InterfaceLabel.LoadMore])
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistBioWidget(
    summary: String,
    bio: String,
    tags: List<String>,
    onReadMore: () -> Unit
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ArtistSectionHeading("Artist bio")
        Column(
            Modifier
                .fillMaxWidth()
                .phonePanel(panel, RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClick = onReadMore)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (summary.isNotBlank()) {
                Text(summary, color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (bio.isNotBlank()) {
                Text(
                    bio,
                    color = lettering,
                    style = MaterialTheme.typography.bodyMedium,
                    lineHeight = 20.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    tags.take(6).forEach { tag ->
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(phoneRaised)
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(tag, color = muted, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SimilarArtistsWidget(
    account: DroppedNeedle.Session,
    source: BrowseSource,
    layout: HomeLayout,
    revision: Int,
    showDivider: Boolean,
    dividerColor: Color,
    expired: () -> Unit,
    open: (Pin, List<Pin>) -> Unit
) {
    val similarQuery = remember(source) { source.copy(artistSection = ArtistSection.Related) }
    val (result, _) = rememberArtistSection(account, similarQuery, layout, revision, expired, silentFailure = true)
    val similar = result.page?.picks?.map { it.pin }.orEmpty()
    if (similar.isEmpty()) return

    if (showDivider) HorizontalDivider(color = dividerColor)
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ArtistSectionHeading("Similar artists")
        LazyRow(
            Modifier.fillMaxWidth().ownHorizontalDrag(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            items(similar, key = { it.key }) { item ->
                Column(
                    Modifier
                        .width(96.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { open(item, similar) },
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Cover(account, "", Modifier.size(84.dp).clip(CircleShape), artist = item)
                    Text(
                        item.title,
                        Modifier.padding(top = 6.dp),
                        color = lettering,
                        fontWeight = FontWeight.Medium,
                        style = MaterialTheme.typography.bodySmall,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistLayoutEditorSheet(
    layout: ArtistPageLayout,
    onChange: (ArtistPageLayout) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val language = LocalLanguage.current.active
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val card = RoundedCornerShape(12.dp)
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .46f)
    val ordered = layout.allOrderedWidgets

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = panel,
        contentColor = lettering
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Customize artist page",
                color = lettering,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Show, hide, or reorder sections on artist pages.",
                color = muted,
                style = MaterialTheme.typography.bodyMedium
            )
            Column(Modifier.fillMaxWidth().phonePanel(ink, card)) {
                ordered.forEachIndexed { index, widget ->
                    key(widget.key) {
                        if (index > 0) HorizontalDivider(color = dividerColor)
                        val visible = layout.isVisible(widget)
                        val inOrderIndex = layout.widgets.indexOf(widget)
                        Row(
                            Modifier.fillMaxWidth().padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = 56.dp)
                                    .toggleable(visible, role = Role.Switch) {
                                        onChange(layout.toggle(widget))
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(widget.title, color = lettering, fontWeight = FontWeight.SemiBold)
                                    Text(
                                        widget.subtitle,
                                        color = muted,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                ListeningSwitch(visible, onCheckedChange = null)
                            }
                            if (inOrderIndex >= 0) {
                                for (step in listOf(-1, 1)) {
                                    val action = language[if (step < 0) InterfaceLabel.MoveUp else InterfaceLabel.MoveDown]
                                    val canMove = inOrderIndex + step in layout.widgets.indices
                                    IconButton(
                                        enabled = canMove,
                                        onClick = { onChange(layout.move(widget, step)) }
                                    ) {
                                        Icon(
                                            painterResource(R.drawable.oh_arrow_left),
                                            contentDescription = "$action · ${widget.title}",
                                            modifier = Modifier.size(18.dp).rotate(if (step < 0) 90f else -90f),
                                            tint = if (canMove) lettering else muted.copy(alpha = .35f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onReset) {
                    Text("Reset to defaults", color = lime)
                }
                PrimaryButton(onClick = onDismiss) {
                    Text("Done", fontWeight = FontWeight.Bold)
                }
            }
        }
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

private enum class ArtistDownloadChoice(
    val mode: ArtistDownloadMode,
    val title: String,
    val subtitle: String
) {
    Full(
        ArtistDownloadMode.FullDiscography,
        "Full discography",
        "Download all available artist tracks"
    ),
    Top20(
        ArtistDownloadMode.TopTracks(ArtistDownloadPlan.DEFAULT_TOP_TRACKS_LIMIT),
        "Top 20 tracks",
        "Prioritize favorites, highest-rated, and most-played"
    ),
    Shuffled25(
        ArtistDownloadMode.ShuffledMix(ArtistDownloadPlan.DEFAULT_SHUFFLED_MIX_LIMIT),
        "Shuffled 25-track mix",
        "A fresh randomized mix of up to 25 tracks"
    )
}

private suspend fun loadArtistDownloadSelection(
    account: DroppedNeedle.Session,
    artist: Pin,
    store: SavedMusic,
    mode: ArtistDownloadMode
): List<Track> {
    val allTracks = mutableListOf<Track>()
    val playCounts = mutableMapOf<String, Long>()
    val seenCursors = mutableSetOf<String>()
    var cursor: String? = null
    for (pageIndex in 0 until 20) {
        currentCoroutineContext().ensureActive()
        val page = account.tracks(false, cursor = cursor, source = artist, limit = 100)
        allTracks.addAll(page.tracks)
        playCounts.putAll(page.serverPlays)
        val next = page.next ?: break
        if (!seenCursors.add(next)) break
        cursor = next
    }
    val uniqueTracks = allTracks.distinctBy { it.id }
    val signals = if (mode is ArtistDownloadMode.TopTracks && uniqueTracks.isNotEmpty()) {
        val ledger = store.feedback.value
        val serverFavorites = runCatching { account.favoriteIDs() }.getOrElse { e ->
            if (e is CancellationException || e is SessionExpired) throw e
            emptySet()
        }
        val favorites = buildSet {
            addAll(serverFavorites)
            for (track in uniqueTracks) {
                val edit = ledger[track.id, FeedbackField.Favorite]
                if (edit?.value == 1) add(track.id) else if (edit?.value == 0) remove(track.id)
            }
        }
        val serverRatings = runCatching { account.ratings(uniqueTracks) }.getOrElse { e ->
            if (e is CancellationException || e is SessionExpired) throw e
            emptyMap()
        }
        val ratings = buildMap {
            putAll(serverRatings)
            for (track in uniqueTracks) {
                ledger[track.id, FeedbackField.Rating]?.value?.let { put(track.id, it) }
            }
        }
        val popularityPage = runCatching {
            BrowseSource(Destination.Artists, artist, artistSection = ArtistSection.Popularity)
                .load(account, HomeLayout.restore())
                .page
        }.getOrElse { e ->
            if (e is CancellationException || e is SessionExpired) throw e
            null
        }
        popularityPage?.serverPlays?.forEach { (id, count) ->
            playCounts[id] = maxOf(playCounts[id] ?: 0L, count)
        }
        ArtistTrackSignals(
            favoritedIds = favorites,
            ratings = ratings,
            playCounts = playCounts,
            popularityOrder = popularityPage?.tracks.orEmpty().map { it.id }
        )
    } else {
        ArtistTrackSignals()
    }
    return ArtistDownloadPlan.select(
        tracks = uniqueTracks,
        mode = mode,
        seed = Random.nextLong(),
        signals = signals
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ArtistDownloadOptionsSheet(
    account: DroppedNeedle.Session,
    artist: Pin,
    store: SavedMusic,
    expired: () -> Unit,
    onDismiss: () -> Unit
) {
    val language = LocalLanguage.current.active
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val downloadState by store.status.collectAsState()
    val offline = account.offlineOnly || store.offlineOnly
    var selected by remember(artist.id) { mutableStateOf(ArtistDownloadChoice.Full) }
    var preparing by remember(artist.id) { mutableStateOf(false) }
    var errorMessage by remember(artist.id) { mutableStateOf<String?>(null) }
    val card = RoundedCornerShape(12.dp)
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .46f)

    ModalBottomSheet(
        onDismissRequest = { if (!preparing) onDismiss() },
        sheetState = sheetState,
        containerColor = panel,
        contentColor = lettering
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Download options",
                color = lettering,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                artist.title,
                color = muted,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (offline) {
                Text(
                    "Turn off offline mode to download.",
                    color = muted,
                    style = MaterialTheme.typography.bodyMedium
                )
            }

            Column(Modifier.fillMaxWidth().phonePanel(ink, card).selectableGroup()) {
                ArtistDownloadChoice.entries.forEachIndexed { index, choice ->
                    if (index > 0) HorizontalDivider(color = dividerColor)
                    val active = selected == choice
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(
                                selected = active,
                                enabled = !preparing,
                                role = Role.RadioButton
                            ) {
                                selected = choice
                                errorMessage = null
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RadioButton(
                            selected = active,
                            onClick = null,
                            enabled = !preparing,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = lime,
                                unselectedColor = muted
                            )
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(choice.title, color = lettering, fontWeight = FontWeight.SemiBold)
                            Text(
                                choice.subtitle,
                                color = muted,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            if (preparing) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LinearProgressIndicator(Modifier.weight(1f), color = lime)
                    Text("Preparing…", color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }

            errorMessage?.let { message ->
                Text(message, color = warning, style = MaterialTheme.typography.bodySmall)
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SecondaryButton(
                    onClick = onDismiss,
                    enabled = !preparing
                ) {
                    Text(language[InterfaceLabel.Cancel])
                }
                PrimaryButton(
                    onClick = {
                        if (preparing || offline || downloadState.busy) return@PrimaryButton
                        preparing = true
                        errorMessage = null
                        scope.launch {
                            try {
                                val tracks = loadArtistDownloadSelection(account, artist, store, selected.mode)
                                if (tracks.isEmpty()) {
                                    errorMessage = "No tracks available to download."
                                } else {
                                    store.save(tracks)
                                    onDismiss()
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: SessionExpired) {
                                onDismiss()
                                expired()
                            } catch (_: Exception) {
                                errorMessage = "Couldn’t load artist tracks right now."
                            } finally {
                                preparing = false
                            }
                        }
                    },
                    enabled = !preparing && !offline && !downloadState.busy
                ) {
                    Icon(painterResource(R.drawable.oh_download), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (downloadState.busy) "Busy…" else "Download",
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
