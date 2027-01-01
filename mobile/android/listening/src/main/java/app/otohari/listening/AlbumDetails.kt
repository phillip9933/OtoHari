package app.otohari.listening

import android.content.Context
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.sp
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.edit
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class AlbumDetails {
    var profile by mutableStateOf<AlbumProfile?>(null)
    var profileLoaded by mutableStateOf(false)
    var notes by mutableStateOf<AlbumNotes?>(null)
    var loadingListens by mutableStateOf(false)
    var popularity by mutableStateOf(AlbumPopularity())
    val flames get() = popularity.flames
    val listens get() = popularity.listens
    var order by mutableStateOf(AlbumTrackOrder.Number)
    var ratings by mutableStateOf(emptyMap<String, Int>())
    var ratingRevision by mutableIntStateOf(0)
    var ratingError by mutableStateOf(false)
}

internal suspend fun <T> optional(expired: () -> Unit, fetch: suspend () -> T): T? {
    return try {
        val result = fetch()
        currentCoroutineContext().ensureActive()
        result
    } catch (e: CancellationException) { throw e }
      catch (_: SessionExpired) { currentCoroutineContext().ensureActive(); expired(); null }
      catch (_: Exception) { currentCoroutineContext().ensureActive(); null }
}

@Composable
internal fun rememberAlbumDetails(session: DroppedNeedle.Session, source: BrowseSource, tracks: List<Track>,
                                  complete: Boolean, television: Boolean, membershipRevision: Int,
                                  expired: () -> Unit): Pair<AlbumDetails, MutableState<Boolean>> {
    val prefs = LocalContext.current.getSharedPreferences("display", Context.MODE_PRIVATE)
    val stars = remember(television) { mutableStateOf(!television || prefs.getBoolean("albumStars", false)) }
    if (television) LaunchedEffect(stars.value) { prefs.edit { putBoolean("albumStars", stars.value) } }
    val pin = source.detail
    val state = remember(session, pin?.key) { AlbumDetails() }
    val album = pin?.kind == Kind.Album
    if (album) {
        LaunchedEffect(state, membershipRevision) {
            state.profile = optional(expired) { session.albumProfile(pin) }
            state.profileLoaded = true
        }
        val group = state.profile?.group ?: pin.seed?.album
        LaunchedEffect(state, group) {
            state.notes = group?.let { optional(expired) { session.albumNotes(it) } }
        }
        LaunchedEffect(state, tracks, complete, session.offlineOnly, television) {
            val fetch = complete && !session.offlineOnly && tracks.isNotEmpty()
            state.loadingListens = fetch && !television
            state.popularity = AlbumPopularity()
            if (fetch) {
                state.popularity = optional(expired) {
                    session.albumPopularity(tracks, includeListens = !television)
                } ?: AlbumPopularity()
            }
            state.loadingListens = false
            if (state.order.byListens && state.listens.isEmpty()) state.order = AlbumTrackOrder.Number
        }
    }
    if (album || source.artistSection == ArtistSection.Rated) {
        LaunchedEffect(state, tracks, stars.value, source.artistSection, state.ratingRevision) {
            state.ratingError = false
            state.ratings = emptyMap()
            if (!session.offlineOnly && (stars.value || !album) && tracks.isNotEmpty()) {
                val ratings = optional(expired) { session.ratings(tracks) }
                state.ratingError = ratings == null
                state.ratings = ratings.orEmpty()
            }
        }
    }
    return state to stars
}

@Composable
internal fun PhoneAlbumHeader(session: DroppedNeedle.Session, pin: Pin, state: AlbumDetails,
                             tracks: List<Track>, count: Int, loadedOnly: Boolean, sort: (AlbumTrackOrder) -> Unit,
                             savedCount: Int?, availability: PlaylistAvailability, filter: (PlaylistAvailability) -> Unit,
                             shuffleControl: ShuffleControl, back: () -> Unit,
                             download: (() -> Unit)?, versions: () -> Unit, open: (Pin) -> Unit,
                             play: () -> Unit, shuffle: () -> Unit, more: () -> Unit,
                             artwork: AlbumTurn.Artwork? = null, membership: @Composable () -> Unit = {}) {
    val profile = state.profile
    val name = profile?.artist?.title ?: pin.detail.ifBlank { tracks.firstNotNullOfOrNull { it.albumArtistName }.orEmpty() }
    val artist = profile?.artist ?: tracks.firstNotNullOfOrNull { if (it.artist == name) TrackLink.Artist.target(it) else null }
    val language = LocalLanguage.current.active
    val stats = remember(profile, pin.year, tracks, language, loadedOnly) {
        val year = profile?.stats?.substringBefore(" · ")?.toIntOrNull() ?: pin.year ?: tracks.firstNotNullOfOrNull { it.year }
        val quality = albumQuality(tracks, language, loadedOnly, profile?.trackCount)
        listOfNotNull(year?.toString(), quality?.takeIf { it.isNotBlank() }, profile?.ownershipLabel).joinToString(" · ")
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (LocalNeedleStyle.current) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                VinylSleeve(Modifier.padding(horizontal = 46.dp, vertical = 12.dp).widthIn(max = 352.dp).fillMaxWidth()) {
                    Cover(session, pin.id, Modifier.fillMaxSize(), turn = artwork, group = pin.seed?.album)
                }
                Box(Modifier.align(Alignment.TopStart)) {
                    SubpageBackButton(language[InterfaceLabel.Back], back)
                }
            }
            MonoLabel("Album")
            DisplayTitle(pin.title, 28.sp, color = lettering, maxLines = 3)
        } else BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.requiredWidth(minOf(maxWidth + 32.dp, 520.dp)).aspectRatio(1.22f)) {
                Cover(session, pin.id, Modifier.fillMaxSize(), turn = artwork, group = pin.seed?.album)
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Color.Transparent, .52f to Color.Transparent, .92f to ink.copy(alpha = .95f), 1f to ink)))
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 4.dp)) {
                    SubpageBackButton(language[InterfaceLabel.Back], back, overMedia = true)
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("ALBUM", color = muted, fontSize = 11.sp, lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold, letterSpacing = 0.8.sp)
                    Text(pin.title, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = lettering, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.headlineSmall)
                }
            }
        }
        if (artist != null) TextButton(onClick = { open(artist) }) {
            Text(name, color = lime, fontSize = 17.sp, textAlign = TextAlign.Center)
        } else if (name.isNotBlank()) Text(name, Modifier.padding(vertical = 10.dp), fontSize = 17.sp, color = lime)
        if (stats.isNotBlank()) Text(stats, color = muted, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        FlowRow(Modifier.fillMaxWidth().padding(vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (count > 0) {
                AlbumIcon(LocalLanguage.current.active[shuffleControl.label], shuffleControl.icon, click = shuffle)
                PrimaryButton(onClick = play, modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 128.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)) {
                    Icon(painterResource(R.drawable.oh_play), null, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(LocalLanguage.current.active[InterfaceLabel.Play], fontWeight = FontWeight.Bold)
                }
            }
            if (download != null) AlbumIcon("Save album offline", R.drawable.oh_download, click = download)
            else AlbumIcon("Browse editions", R.drawable.oh_disc_3, click = versions)
            AlbumIcon(LocalLanguage.current.active[InterfaceLabel.MorePick], R.drawable.oh_ellipsis_vertical, click = more)
        }
        membership()
        if (tracks.isNotEmpty()) {
            HorizontalDivider(color = muted.copy(alpha = .18f))
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                Box {
                    var expanded by remember(pin.key) { mutableStateOf(false) }
                    TextButton(onClick = { expanded = true }, contentPadding = PaddingValues(horizontal = 4.dp),
                        modifier = Modifier.semantics {
                            contentDescription = language[InterfaceLabel.AlbumSort]
                            stateDescription = language[state.order.title]
                        }) {
                        Text(language[state.order.title], Modifier.weight(1f, fill = false), color = lettering)
                        Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.padding(start = 6.dp).size(16.dp), tint = muted)
                    }
                    ListeningMenu(expanded, { expanded = false }) {
                        val status = AlbumListenStatus.resolve(
                            session.offlineOnly, loadedOnly, state.loadingListens, tracks, state.listens
                        )
                        for (option in AlbumTrackOrder.entries) {
                            val enabled = !option.byListens || status.canSort
                            DropdownMenuItem(
                                text = { Text(language[option.title]) },
                                trailingIcon = {
                                    if (state.order == option) Icon(painterResource(R.drawable.oh_check), "Selected", tint = lime)
                                },
                                enabled = enabled, onClick = { expanded = false; sort(option) }
                            )
                        }
                        Text(language[status.label],
                            Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (savedCount != null) {
                    val savedOnly = availability == PlaylistAvailability.Saved
                    TextButton(
                        onClick = { filter(if (savedOnly) PlaylistAvailability.All else PlaylistAvailability.Saved) },
                        modifier = Modifier.semantics { selected = savedOnly },
                        contentPadding = PaddingValues(horizontal = 4.dp)
                    ) {
                        val color = if (savedOnly) lime else muted
                        Icon(painterResource(if (savedOnly) R.drawable.oh_check else R.drawable.oh_download),
                            null, Modifier.size(18.dp), tint = color)
                        Text(language[InterfaceLabel.AlbumSavedOnly], Modifier.padding(start = 6.dp), color = color)
                    }
                }
            }
            if (count == 0) Text(language[InterfaceLabel.AlbumNoMatches], color = muted)
        }
    }
    AlbumLegend(state)
}

internal fun AlbumDetails.trackInfo(track: Track, pin: Pin, plays: Long?, language: AppLanguage) = buildList {
    track.membership?.takeUnless { it == AlbumPlace.Yours }?.let { add(it.label) }
    track.durationSeconds?.let { add(clockText((it * 1000).toLong())) }
    ratings[track.id]?.takeIf { it in 1..5 }?.let { add("★".repeat(it)) }
    if (order.byListens) listens[track.id]?.let {
        add(if (it == 1L) language[InterfaceLabel.AlbumOneListen]
        else language[InterfaceLabel.AlbumListens].replace("{count}", "%,d".format(it)))
    }
    if (track.artist != (profile?.artist?.title ?: pin.detail)) add(track.artist)
    plays?.let {
        add(if (it == 1L) language[InterfaceLabel.AlbumServerPlay]
        else language[InterfaceLabel.AlbumServerPlays].replace("{count}", "%,d".format(it)))
    }
}.joinToString("  ")

@Composable
internal fun PhoneAlbumTrack(song: Track, position: Int, active: Boolean, info: String, state: AlbumDetails,
                             play: () -> Unit, select: () -> Unit, more: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).combinedClickable(role = Role.Button, onClick = play, onLongClick = select,
            onLongClickLabel = "Select tracks").padding(vertical = 8.dp)) {
            if (state.flames.isNotEmpty()) FlameIcon(state.flames[song.id])
            val disc = song.discNumber?.takeIf { it > 1 }?.let { "$it." }.orEmpty()
            Text(disc + (song.trackNumber ?: position), Modifier.widthIn(min = 27.dp).padding(end = 8.dp),
                textAlign = TextAlign.Center, color = muted, style = MaterialTheme.typography.bodyMedium,
                fontFamily = if (LocalNeedleStyle.current) plexMono else MaterialTheme.typography.bodyMedium.fontFamily)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(song.title, fontSize = 16.sp, lineHeight = 23.sp, fontWeight = FontWeight.Medium,
                    color = if (active) lime else lettering, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(info, fontSize = 14.sp, lineHeight = 20.sp, color = muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        AlbumIcon("More for " + song.title, R.drawable.oh_ellipsis_vertical, raised = false, click = more)
    }
}

@Composable
internal fun AlbumIcon(label: String, @DrawableRes image: Int, raised: Boolean = true, active: Boolean? = null, click: () -> Unit) {
    val choosing = LocalSelectingCell.current
    SubpageCircleButton(
        label = label,
        icon = image,
        raised = raised,
        active = active,
        enabled = !choosing,
        modifier = Modifier.alpha(if (choosing) 0f else 1f),
        click = click
    )
}

@Composable
internal fun AlbumHeader(session: DroppedNeedle.Session, pin: Pin, state: AlbumDetails, stars: MutableState<Boolean>,
                         tracks: List<Track>, paged: Boolean, television: Boolean, versions: () -> Unit, transfers: (String) -> Unit, open: (Pin) -> Unit) {
    Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Cover(session, pin.id, Modifier.size(if (television) 124.dp else 104.dp), group = pin.seed?.album)
        Column(Modifier.weight(1f)) {
            val artist = state.profile?.artist
            if (artist != null) Key(artist.title) { open(artist) }
            else if (pin.detail.isNotEmpty()) Text(pin.detail)
            state.profile?.stats?.takeIf { it.isNotBlank() }?.let { Text(it, color = muted) }
            val language = LocalLanguage.current.active
            remember(tracks, paged, language, state.profile?.trackCount) {
                albumQuality(tracks, language, paged, state.profile?.trackCount)
            }?.let { Text(it, color = muted) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                (state.profile?.radio ?: pin.libraryRadio)?.let { radio -> Key("Album radio") { open(radio) } }
                Key("Copies & editions", click = versions)
                if (serverRequestsAllowed && !session.offlineOnly) state.profile?.group?.let { group ->
                    Key("DN downloads") { transfers(group) }
                }
                Key(if (stars.value) "Hide ratings" else "Show ratings", stars.value) { stars.value = !stars.value }
            }
        }
    }
    AlbumLegend(state)
}

@Composable
private fun AlbumLegend(state: AlbumDetails) {
    if (state.ratingError) Text("Ratings unavailable", color = muted)
    if (state.flames.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        for (tier in Flame.entries) if (tier in state.flames.values) {
            Row(verticalAlignment = Alignment.CenterVertically) { FlameIcon(tier); Text(tier.label, color = muted) }
        }
    }
}

private val Flame.label get() = if (this == Flame.Standout) "Album standout" else "Widely played"

@Composable
internal fun FlameIcon(tier: Flame?) {
    val accent = lime
    Canvas(Modifier.size(22.dp).semantics { if (tier != null) contentDescription = tier.label }) {
        if (tier == null) return@Canvas
        val u = size.width / 24f
        val flame = Path().apply {
            moveTo(12*u, 2*u)
            cubicTo(13*u, 8*u, 4*u, 9*u, 5*u, 15*u)
            cubicTo(6*u, 24*u, 19*u, 24*u, 19*u, 14*u)
            quadraticTo(19*u, 10*u, 16*u, 8*u)
            quadraticTo(16*u, 11*u, 14*u, 12*u)
            quadraticTo(16*u, 6*u, 12*u, 2*u)
            close()
        }
        drawPath(flame, accent, style = if (tier == Flame.WidelyPlayed) Fill else Stroke(1.8f*u))
    }
}

@Composable
internal fun AlbumFooter(notes: AlbumNotes?, tracks: List<Track>, phone: Boolean) {
    var reading by remember { mutableStateOf(false) }
    val summary = notes?.summary.orEmpty()
    val tags = remember(tracks, notes) {
        (tracks.mapNotNull { it.seed?.genre } + notes?.tags.orEmpty()).distinctBy { it.lowercase() }
    }
    if (summary.isNotEmpty()) {
        if (phone) {
            HorizontalDivider(Modifier.padding(vertical = 14.dp))
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { reading = true }) {
                Text("About this album", fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text(summary, Modifier.padding(vertical = 10.dp), color = muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        } else {
            Key("About this album") { reading = true }
            Text(summary, color = muted, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (reading) AlertDialog(onDismissRequest = { reading = false }, title = { Text("About this album") },
            text = { Text(summary, Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { Key("Close") { reading = false } })
    }
    if (tags.isNotEmpty()) {
        Heading("Genres")
        Text(tags.joinToString(" · "), color = muted)
    }
}
