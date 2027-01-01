package app.otohari.listening

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus
import app.otohari.playback.StationPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.max

@Composable
internal fun Heading(text: String) {
    if (LocalNeedleStyle.current) {
        DisplayTitle(text, 20.sp, Modifier.padding(top = 14.dp, bottom = 6.dp))
        return
    }
    Text(text, Modifier.semantics { heading() }.padding(top = 14.dp, bottom = 6.dp), color = headingInk, fontWeight = FontWeight.Bold, fontSize = 18.sp)
}

@Composable
internal fun RowScope.MusicRow(title: String, subtitle: String, active: Boolean, modifier: Modifier = Modifier,
                              hold: (() -> Unit)? = null, holdLabel: String = "Select tracks",
                              playedAtMs: Long? = null, compact: Boolean = false, queueRow: Boolean = false,
                              maxLines: Int = 1, leading: (@Composable () -> Unit)? = null, click: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val style = LocalDeviceStyle.current
    val shape = RoundedCornerShape((style?.corners ?: 10).dp)
    Surface(modifier = modifier.weight(1f).semantics { selected = active }.clip(shape).onFocusChanged { focused = it.isFocused }
        .combinedClickable(role = androidx.compose.ui.semantics.Role.Button, onClick = click,
            onLongClick = hold, onLongClickLabel = if (hold != null) holdLabel else null),
        color = if (focused) lime else Color.Transparent, shape = shape) {
        val spacing = style?.spacing ?: if (compact) 10 else 12
        val vertical = (style?.spacing ?: when { compact -> 8; queueRow -> 12; else -> 18 }) / 2
        Row(Modifier.heightIn(min = if (compact) 48.dp else 0.dp)
            .padding(horizontal = (if (leading != null) 6 else spacing).dp, vertical = vertical.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (leading != null) {
                leading()
                Spacer(Modifier.width(10.dp))
            }
            Column {
                Text(title, color = if (focused) ink else if (active) lime else lettering,
                    fontWeight = if (compact && !active) FontWeight.Normal else FontWeight.Bold,
                    maxLines = maxLines, overflow = TextOverflow.Ellipsis)
                Text(subtitle, color = if (focused) ink else muted, maxLines = maxLines, fontSize = if (compact) 14.sp else 13.sp,
                    lineHeight = if (compact) 20.sp else androidx.compose.ui.unit.TextUnit.Unspecified, overflow = TextOverflow.Ellipsis)
                if (playedAtMs != null) ListenTime(playedAtMs, focused)
            }
        }
    }
}

@Composable
internal fun Cover(account: DroppedNeedle.Session, track: Track, modifier: Modifier,
                   downloads: app.otohari.playback.SavedMusic? = null) =
    Cover(account, track.artworkId, modifier, downloads, song = track)

@Composable
internal fun Cover(account: DroppedNeedle.Session, albumId: String, modifier: Modifier,
                   downloads: app.otohari.playback.SavedMusic? = null, artist: app.otohari.core.Pin? = null, tile: String? = null,
                   cacheOnly: Boolean = false, portraitFull: Boolean = false, returnPreview: Boolean = false,
                   turn: AlbumTurn.Artwork? = null, song: Track? = null, group: String? = null) {
    val isAlbum = artist == null && tile == null && albumId.isNotBlank()
    val version = when {
        isAlbum -> account.coverVersion(albumId)
        tile?.startsWith("album:") == true -> account.coverVersion(tile.removePrefix("album:"))
        else -> null
    }
    val previewKey = if (version == null) albumId else "\u0000album:$version:$albumId"
    val previews = if (isAlbum) LocalPhoneMotion.current?.albumPreviews else null
    val store = LocalPortraits.current
    val key = remember(store, artist, tile) { app.otohari.core.ArtistPortrait.key(store?.owner, artist, tile) }
    val revision = store?.revision(key)
    // Read the UI snapshot here. currentArtwork rechecks Media3 on the player thread.
    val currentAlbum = LocalCoverAlbum.current
    val player = LocalCoverPlayer.current?.takeIf {
        !cacheOnly && isAlbum && (version == null || account.offlineOnly) && currentAlbum == albumId
    }
    var art by (turn?.bitmap ?: remember(account, albumId, version, artist, tile, cacheOnly, player, key, revision, group, returnPreview) {
        mutableStateOf<Bitmap?>(if (returnPreview) previews?.get(previewKey) else null)
    })
    suspend fun load() {
        if (returnPreview && art != null) return
        try {
            if (player != null) {
                art = player.currentArtwork(albumId)
                if (art != null || turn == null) return
            }
            val bytes = (if (key != null) store?.read(key) else null) ?: when {
                cacheOnly -> downloads?.cover(albumId) ?: account.cachedArtwork(albumId, artist, tile)
                artist != null -> account.artistImage(artist)
                tile != null -> account.artwork(tile)
                version != null && !account.offlineOnly -> {
                    val fresh = try { account.cover(albumId, cache = true, group = group ?: song?.seed?.album) }
                        catch (e: CancellationException) { throw e }
                        catch (_: java.io.IOException) { null }
                    fresh ?: downloads?.cover(albumId)
                }
                song != null -> downloads?.cover(song) ?: account.cover(song)
                else -> downloads?.cover(albumId) ?: account.cover(albumId, cache = true, group = group)
            }
            bytes?.let { data ->
                art = withContext(Dispatchers.Default) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                    val valid = if (tile?.startsWith("playlist:") == true)
                        app.otohari.core.ArtistPortrait.valid(bounds.outWidth, bounds.outHeight)
                    else bounds.outWidth in 1..2048 && bounds.outHeight in 1..2048
                    if (!valid) return@withContext null
                    bounds.inJustDecodeBounds = false
                    bounds.inSampleSize = 1
                    val max = when {
                        portraitFull -> 1024
                        song != null || cacheOnly -> 256
                        tile != null || artist != null -> 512
                        else -> 1024
                    }
                    while (maxOf(bounds.outWidth, bounds.outHeight) > max * bounds.inSampleSize) bounds.inSampleSize *= 2
                    BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
                }
            }
            if (!cacheOnly && previews != null) art?.let { previews.put(previewKey, it) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Optional cover */ }
    }
    val sharedRevision = if (!cacheOnly && tile?.startsWith("playlist:") == true) store?.sharedCoverRevision else null
    LaunchedEffect(account, albumId, version, artist, tile, cacheOnly, player, key, revision, group, returnPreview, turn, sharedRevision) {
        if (turn == null) load() else turn.start { load() }
    }
    Box(modifier.clip(if (!portraitFull && (artist != null || tile?.startsWith("artist:") == true)) androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(if (tile == null && !LocalSleeveArt.current) 14.dp else 0.dp)).background(panel),
        contentAlignment = Alignment.Center) {
        art?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = if (portraitFull) ContentScale.Fit else ContentScale.Crop) }
            ?: Text("♫", fontSize = 22.sp, color = lime)
    }
}

@Composable
internal fun Modifier.trackLabel(field: PlayerField, song: Track, details: () -> Unit,
                                 television: Boolean = (details as? TrackDetailsAction)?.television ?: LocalTelevision.current,
                                 follow: (Track, TrackLink) -> Unit): Modifier {
    val link = when (field) {
        PlayerField.Artist -> TrackLink.Artist
        PlayerField.Album -> TrackLink.Album
        PlayerField.Title -> if (!television && (TrackLink.Album.target(song) != null || song.album.isNotBlank())) TrackLink.Album else null
        else -> return this
    }
    var focused by remember { mutableStateOf(false) }
    return onFocusChanged { focused = it.isFocused }
        .then(if (focused) Modifier.border(2.dp, lime, RoundedCornerShape(6.dp)) else Modifier)
        .background(if (focused) panel else Color.Transparent, RoundedCornerShape(6.dp))
        .clickable(onClickLabel = link?.label ?: "Track details") {
            if (link != null) follow(song, link) else details()
        }
}

@Composable
internal fun ColumnScope.Deck(account: DroppedNeedle.Session, library: LibraryPlayer, track: Track,
    home: app.otohari.home.HomeModel, expanded: Boolean, expand: () -> Unit, lyrics: () -> Unit, actions: () -> Unit,
    rate: () -> Unit, follow: (Track, TrackLink) -> Unit, feedbackChanged: () -> Unit, separateCover: Boolean = false, touch: Boolean = false, visualActive: Boolean = false,
    pane: (PlayerPane) -> Unit = {}, lyricPanel: LyricPanel? = null, waveformActive: Boolean = visualActive) {
    val language = LocalLanguage.current.active
    val player = library.player
    val reconnecting by library.reconnecting.collectAsState()
    val radio by library.radioStatus.collectAsState()
    var playing by remember { mutableStateOf(false) }
    var buffering by remember(track) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var position by remember(track) { mutableLongStateOf(0L) }
    var length by remember(track) { mutableLongStateOf(0L) }
    var buffered by remember(track) { mutableLongStateOf(0L) }
    val timeline by library.preferences.timeline.collectAsState()
    var seekable by remember(track) { mutableStateOf(false) }
    LaunchedEffect(player, track) {
        while (true) {
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            failed = library.playbackFailed
            buffering = playing && !failed && player.playbackState == Player.STATE_BUFFERING
            seekable = library.seekable && library.duration > 0
            buffered = library.availablePosition
            position = player.currentPosition
            length = library.duration
            delay(300)
        }
    }
    if (!separateCover) {
        val mode by library.preferences.visualizer.collectAsState()
        ArtworkOrLyrics(lyricPanel, Modifier.weight(1f, fill = false).aspectRatio(1f), account, library, track, lyrics) { area ->
            PlayerVisual(account, library, track, mode, area.playerSwipe(PlayerPane.Playing, touch && expanded, pane)
                .trackSwipe(library, touch), expanded && visualActive)
        }
        Spacer(Modifier.height(12.dp))
    }
    val details = trackDetailsAction(account, library, track, television = !touch)
    Column(Modifier.fillMaxWidth().trackSwipe(library, touch)) {
        Text(track.title, Modifier.trackLabel(PlayerField.Title, track, details, television = !touch, follow = follow).padding(vertical = 4.dp),
            color = lime, fontSize = if (separateCover) 30.sp else 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (reconnecting) Text("Reconnecting…", color = muted)
        else if (buffering) Text(language[InterfaceLabel.Buffering], color = muted)
        else if (failed) Text(if (account.offlineOnly) "Can’t play this track offline" else "Can’t stream this track", color = muted)
        else Row(verticalAlignment = Alignment.CenterVertically) {
            if (track.artist.isNotBlank()) Text(track.artist, Modifier.weight(1f, fill = false)
                .trackLabel(PlayerField.Artist, track, details, television = !touch, follow = follow).padding(vertical = 6.dp),
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (track.artist.isNotBlank() && track.album.isNotBlank()) Text("  ·  ", color = muted)
            if (track.album.isNotBlank()) Text(track.album, Modifier.weight(1f, fill = false)
                .trackLabel(PlayerField.Album, track, details, television = !touch, follow = follow).padding(vertical = 6.dp),
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    SeekRow(library, track, touch, seekable, position, length, buffered, visualActive && !buffering, timeline,
        waveformPeaks(library, track, length, waveformActive, requested = timeline.style == SeekStyle.Waveform))
    val transportFocus = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        TransportKey(language[InterfaceLabel.Previous], Transport.Previous) { library.previous() }
        TransportKey("Back ten seconds", Transport.Rewind, enabled = seekable) {
            library.seekPosition(player.currentPosition - 10000)
        }
        val finding = radio == app.otohari.playback.RadioStatus.Finding
        TransportKey(when { reconnecting -> language[InterfaceLabel.Pause]; failed -> language[InterfaceLabel.Retry]; finding -> language[InterfaceLabel.StopAutoplay]; playing -> language[InterfaceLabel.Pause]; else -> language[InterfaceLabel.Play] },
            when { reconnecting -> Transport.Pause; failed -> Transport.Retry; finding -> Transport.Stop; playing -> Transport.Pause; else -> Transport.Play },
            modifier = Modifier.focusRequester(transportFocus), primary = true, click = library::toggle)
        TransportKey("Forward ten seconds", Transport.Forward, enabled = seekable) {
            library.seekPosition(player.currentPosition + 10000)
        }
        TransportKey(language[InterfaceLabel.Next], Transport.Next) { library.next() }
    }
    if (separateCover) LaunchedEffect(library) {
        withFrameNanos { }
        transportFocus.requestFocus()
    }
    if (expanded) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
        Box(Modifier.size(48.dp)) {
            PlayerFeedback(account, library, track, FeedbackField.Favorite, visualActive, rate, feedbackChanged)
        }
        Box(Modifier.size(220.dp, 48.dp)) {
            PlayerFeedback(account, library, track, FeedbackField.Rating, visualActive, rate, feedbackChanged)
        }
    }
    if (!expanded) {
        SplitPlayerActions(library, home, track, !touch, expand, lyrics, rate, actions)
    } else LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            val showing = lyricPanel?.open == true
            Key(if (showing) language[InterfaceLabel.HideLyrics] else language[InterfaceLabel.Lyrics], showing) {
                if (lyricPanel == null) lyrics() else lyricPanel.toggle(lyrics)
            }
        }
        item { VisualChoices(library) }
        item { Key(language[InterfaceLabel.MorePick], click = actions) }
        item { ShuffleButton(library, player.currentMediaItemIndex) }
        item { if (library.listeningAlong.collectAsState().value == null) RepeatButton(player) }
        track.albumPin?.let { album ->
            item { PinButton(album, home, specifyKind = true) { label, click -> Key(label, click = click) } }
        }
    }
    StationControls(library)
}

@Composable
internal fun RepeatButton(player: Player) {
    val language = LocalLanguage.current.active
    val repeat = repeatMode(player)
    Key(listOf(language[InterfaceLabel.RepeatOff], language[InterfaceLabel.RepeatOne], language[InterfaceLabel.RepeatAll])[repeat], repeat != 0) {
        player.repeatMode = (repeat + 1) % 3
    }
}

@Composable
internal fun repeatMode(player: Player): Int {
    var repeat by remember(player) { mutableIntStateOf(player.repeatMode) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRepeatModeChanged(mode: Int) { repeat = mode }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    return repeat
}

@Composable
internal fun TelevisionPlayer(
    account: DroppedNeedle.Session,
    library: LibraryPlayer,
    home: app.otohari.home.HomeModel,
    queue: List<Track>,
    index: Int,
    visualActive: Boolean,
    lyricPanel: LyricPanel,
    lyrics: () -> Unit,
    actions: () -> Unit,
    showQueue: () -> Unit,
    rate: () -> Unit,
    follow: (Track, TrackLink) -> Unit,
    feedbackChanged: () -> Unit,
    waveformActive: Boolean = visualActive,
    trackRadio: () -> Unit = actions,
    expired: () -> Unit,
    listenTogether: (() -> Unit)? = null,
    upFocus: FocusRequester? = null
) {
    val track = queue.getOrNull(index) ?: return
    val language = LocalLanguage.current.active
    val player = library.player
    val mode by library.preferences.visualizer.collectAsState()
    val timeline by library.preferences.timeline.collectAsState()
    val reconnecting by library.reconnecting.collectAsState()
    val radio by library.radioStatus.collectAsState()
    val jam by library.listeningAlong.collectAsState()
    val start by library.windowStart.collectAsState()
    val count = library.queueCount(start, queue.size)
    val name by library.queueName.collectAsState()
    val occurrence by library.occurrence.collectAsState()
    val speakerGen = library.speakers?.state?.collectAsState()?.value?.generation

    var playing by remember { mutableStateOf(false) }
    var buffering by remember(track) { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var position by remember(track) { mutableLongStateOf(0L) }
    var length by remember(track) { mutableLongStateOf(0L) }
    var buffered by remember(track) { mutableLongStateOf(0L) }
    var seekable by remember(track) { mutableStateOf(false) }
    var streamFormat by remember(library, track.id, occurrence, speakerGen) {
        mutableStateOf(library.streamInfo?.takeIf { library.current?.id == track.id }?.format)
    }

    LaunchedEffect(player, track, visualActive) {
        while (true) {
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            failed = library.playbackFailed
            buffering = playing && !failed && player.playbackState == Player.STATE_BUFFERING
            seekable = library.seekable && library.duration > 0
            buffered = library.availablePosition
            position = player.currentPosition
            length = library.duration
            val liveFormat = library.streamInfo?.takeIf { library.current?.id == track.id }?.format
            if (liveFormat != null) streamFormat = liveFormat
            delay(300)
        }
    }

    val transportFocus = remember { FocusRequester() }
    val upNextFocus = remember { FocusRequester() }
    LaunchedEffect(library) {
        withFrameNanos { }
        transportFocus.requestFocus()
    }

    val stageShape = RoundedCornerShape(22.dp)
    Box(
        Modifier
            .fillMaxSize()
            .clip(stageShape)
            .background(ink)
    ) {
        // Full-bleed ambient backdrop: subtle artwork radial glow or live audio-reactive visualizer stage.
        if (mode.audioReactive && visualActive) {
            PlayerVisual(
                account = account,
                player = library,
                track = track,
                selected = mode,
                modifier = Modifier.fillMaxSize().alpha(0.38f),
                active = true, interactive = false
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(ink.copy(alpha = 0.45f), ink.copy(alpha = 0.9f))
                    )
                )
            )
        } else {
            Cover(
                account = account,
                track = track,
                modifier = Modifier.fillMaxSize().blur(44.dp).alpha(0.28f),
                downloads = library.downloads
            )
            Box(
                Modifier.fillMaxSize().background(
                    Brush.radialGradient(
                        listOf(
                            lime.copy(alpha = 0.08f),
                            ink.copy(alpha = 0.80f),
                            ink
                        )
                    )
                )
            )
        }

        Column(
            Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Top quiet stage bar: subtle symbol mark + queue counter without trapping D-pad Up to the overlay bar.
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    painter = painterResource(R.drawable.oh_symbol),
                    contentDescription = null,
                    modifier = Modifier.size(30.dp, 19.dp),
                    tint = lime.copy(alpha = 0.88f)
                )
                Text(
                    text = (name?.name ?: "NOW PLAYING") + "  ·  ${start + index + 1} / ${count.label}",
                    modifier = Modifier.weight(1f),
                    color = muted,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 10-foot living-room stage: Left (~42% Art + VU), Center (~42-44% Metadata + Transport + 5 Actions), Far right (~16-18% Up Next peek).
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val wideStage = maxWidth >= 780.dp
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    Row(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(26.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Left (~42%): Museum-grade square artwork (or mechanical/cover PlayerVisual) + slim stereo L/R VU level bar.
                        Column(
                            modifier = Modifier.weight(0.42f).fillMaxHeight(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .aspectRatio(1f, matchHeightConstraintsFirst = true)
                                    .background(
                                        Brush.radialGradient(
                                            listOf(lime.copy(alpha = 0.14f), Color.Transparent)
                                        ),
                                        RoundedCornerShape(22.dp)
                                    )
                                    .padding(2.dp)
                                    .clip(RoundedCornerShape(20.dp))
                                    .then(
                                        if (lyricPanel.open) Modifier.background(panel.copy(alpha = 0.85f))
                                        else Modifier
                                    )
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(20.dp)),
                                contentAlignment = Alignment.Center
                            ) {
                                ArtworkOrLyrics(lyricPanel, Modifier.fillMaxSize(), account, library, track, lyrics) { area ->
                                    if (mode.audioReactive && visualActive) {
                                        Cover(account, track, area, library.downloads)
                                    } else {
                                        PlayerVisual(account, library, track, mode, area, visualActive)
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            CalderaStereoVuBar(
                                library = library,
                                track = track,
                                mode = mode,
                                playing = playing,
                                active = visualActive,
                                modifier = Modifier.fillMaxWidth(0.92f)
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val badgeText = streamFormat?.takeIf { it.isNotBlank() }
                                    ?: codecBadgeForTrack(track, compact = false)
                                    ?: language[InterfaceLabel.SignalQuality]
                                SignalShortcut(account, library, track, television = true) { _, show ->
                                    CalderaStagePill(
                                        label = badgeText,
                                        icon = R.drawable.oh_audio_lines,
                                        active = false,
                                        description = language[InterfaceLabel.SignalPath],
                                        onClick = show
                                    )
                                }
                                if (listenTogether != null) {
                                    CalderaStagePill(
                                        label = if (jam != null) "Listening Together" else "Listen Together",
                                        icon = R.drawable.oh_users_round,
                                        active = jam != null,
                                        description = "Listen Together",
                                        onClick = listenTogether
                                    )
                                    if (library.downloads?.online != false) TVJamGuestShortcut(account, jam, expired, stage = true)
                                }
                            }
                        }

                        // Center (~42-44%): 10-foot typography, waveform/seek bar, single-row D-pad transport, feedback, 5-action row.
                        val details = trackDetailsAction(account, library, track, television = true)
                        val finding = radio == RadioStatus.Finding
                        Column(
                            modifier = Modifier
                                .weight(if (wideStage) 0.41f else 0.58f)
                                .fillMaxHeight()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
                        ) {
                            Text(
                                text = track.title,
                                modifier = Modifier
                                    .then(if (upFocus != null) Modifier.focusProperties { up = upFocus } else Modifier)
                                    .trackLabel(PlayerField.Title, track, details, television = true, follow = follow)
                                    .padding(vertical = 2.dp),
                                color = lettering,
                                fontSize = 28.sp,
                                lineHeight = 33.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (reconnecting) {
                                Text("Reconnecting…", color = muted, fontSize = 15.sp)
                            } else if (buffering) {
                                Text(language[InterfaceLabel.Buffering], color = muted, fontSize = 15.sp)
                            } else if (failed) {
                                Text(
                                    if (account.offlineOnly) "Can’t play this track offline" else "Can’t stream this track",
                                    color = muted,
                                    fontSize = 15.sp
                                )
                            } else {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (track.artist.isNotBlank()) {
                                        Text(
                                            text = track.artist,
                                            modifier = Modifier.weight(1f, fill = false)
                                                .trackLabel(PlayerField.Artist, track, details, television = true, follow = follow)
                                                .padding(vertical = 4.dp),
                                            color = muted,
                                            fontSize = 16.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (track.artist.isNotBlank() && track.album.isNotBlank()) {
                                        Text("  ·  ", color = muted, fontSize = 16.sp)
                                    }
                                    if (track.album.isNotBlank()) {
                                        Text(
                                            text = track.album,
                                            modifier = Modifier.weight(1f, fill = false)
                                                .trackLabel(PlayerField.Album, track, details, television = true, follow = follow)
                                                .padding(vertical = 4.dp),
                                            color = muted,
                                            fontSize = 16.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    track.year?.let { year ->
                                        Text("  ·  $year", color = muted.copy(alpha = 0.78f), fontSize = 15.sp)
                                    }
                                }
                            }

                            SeekRow(
                                library = library,
                                track = track,
                                touch = false,
                                seekable = seekable,
                                position = position,
                                length = length,
                                bufferedPosition = buffered,
                                active = visualActive && !buffering,
                                options = timeline,
                                peaks = waveformPeaks(
                                    library = library,
                                    track = track,
                                    length = length,
                                    active = waveformActive,
                                    requested = timeline.style == SeekStyle.Waveform
                                )
                            )

                            // Single-row D-pad focus-ordered transport: Prev · Play/Pause · Next with lime focus highlight.
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CalderaTransportButton(
                                    label = language[InterfaceLabel.Previous],
                                    icon = Transport.Previous,
                                    primary = false,
                                    click = library::previous
                                )
                                val toggleLabel = when {
                                    reconnecting -> language[InterfaceLabel.Pause]
                                    failed -> language[InterfaceLabel.Retry]
                                    finding -> language[InterfaceLabel.StopAutoplay]
                                    playing -> language[InterfaceLabel.Pause]
                                    else -> language[InterfaceLabel.Play]
                                }
                                val toggleIcon = when {
                                    reconnecting -> Transport.Pause
                                    failed -> Transport.Retry
                                    finding -> Transport.Stop
                                    playing -> Transport.Pause
                                    else -> Transport.Play
                                }
                                CalderaTransportButton(
                                    label = toggleLabel,
                                    icon = toggleIcon,
                                    modifier = Modifier.focusRequester(transportFocus),
                                    primary = true,
                                    click = library::toggle
                                )
                                CalderaTransportButton(
                                    label = language[InterfaceLabel.Next],
                                    icon = Transport.Next,
                                    primary = false,
                                    click = library::next
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(Modifier.size(44.dp)) {
                                    PlayerFeedback(account, library, track, FeedbackField.Favorite, visualActive, rate, feedbackChanged)
                                }
                                Box(Modifier.size(210.dp, 44.dp)) {
                                    PlayerFeedback(account, library, track, FeedbackField.Rating, visualActive, rate, feedbackChanged)
                                }
                            }

                            // Compact 5-action stage row: Lyrics, Visuals, More, Queue, Radio.
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .focusProperties { down = upNextFocus },
                                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val showingLyrics = lyricPanel.open
                                Key(if (showingLyrics) language[InterfaceLabel.HideLyrics] else language[InterfaceLabel.Lyrics], showingLyrics) {
                                    lyricPanel.toggle(lyrics)
                                }
                                VisualChoices(library)
                                Key(language[InterfaceLabel.MorePick], click = actions)
                                Key(language[InterfaceLabel.Queue], click = showQueue)
                                Key("Radio", click = trackRadio)
                            }
                            StationControls(library)
                        }

                        // Far right edge (~17% when wide): Translucent glass Up Next peek panel showing next 3 tracks.
                        if (wideStage) {
                            CalderaUpNextPeekPanel(
                                library = library,
                                queue = queue,
                                index = index,
                                compact = false,
                                queueFocus = upNextFocus,
                                showQueue = showQueue,
                                modifier = Modifier.weight(0.17f).fillMaxHeight()
                            )
                        }
                    }

                    if (!wideStage) {
                        CalderaUpNextPeekPanel(
                            library = library,
                            queue = queue,
                            index = index,
                            compact = true,
                            queueFocus = upNextFocus,
                            showQueue = showQueue,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CalderaStagePill(
    label: String,
    icon: Int,
    active: Boolean,
    description: String,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val fill = when {
        focused -> actionFill
        active -> lime.copy(alpha = 0.22f)
        else -> panel.copy(alpha = 0.78f)
    }
    val content = if (focused) actionInk else if (active) lime else lettering
    val borderColor = when {
        focused -> actionFill
        active -> lime.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(999.dp),
        color = fill,
        border = BorderStroke(1.dp, borderColor),
        modifier = Modifier
            .onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = description }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(painterResource(icon), null, Modifier.size(14.dp), tint = if (focused) actionInk else lime)
            Text(
                text = label,
                color = content,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = FontFamily.Monospace,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CalderaTransportButton(
    label: String,
    icon: Transport,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    click: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val fill = when {
        focused -> actionFill
        primary -> phoneRaised
        else -> panel.copy(alpha = 0.8f)
    }
    val tint = when {
        focused -> actionInk
        primary -> lime
        else -> lettering
    }
    val border = when {
        focused -> BorderStroke(2.dp, lettering.copy(alpha = 0.85f))
        primary -> BorderStroke(1.5.dp, lime.copy(alpha = 0.7f))
        else -> BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
    }
    Surface(
        onClick = click,
        shape = CircleShape,
        color = fill,
        border = border,
        modifier = modifier
            .size(if (primary) 62.dp else 48.dp)
            .onFocusChanged { focused = it.isFocused }
            .semantics {
                role = Role.Button
                contentDescription = label
            }
    ) {
        Box(contentAlignment = Alignment.Center) {
            TransportGlyph(icon, tint, Modifier.size(if (primary) 28.dp else 22.dp), primary)
        }
    }
}

@Composable
private fun CalderaStereoVuBar(
    library: LibraryPlayer,
    track: Track,
    mode: Visualizer,
    playing: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier
) {
    var leftLevel by remember(track.id) { mutableFloatStateOf(0f) }
    var rightLevel by remember(track.id) { mutableFloatStateOf(0f) }
    var leftPeak by remember(track.id) { mutableFloatStateOf(0f) }
    var rightPeak by remember(track.id) { mutableFloatStateOf(0f) }

    LaunchedEffect(library, track.id, mode, playing, active) {
        try {
            while (true) {
                if (!active || !playing) {
                    leftLevel *= 0.6f
                    rightLevel *= 0.6f
                    leftPeak = maxOf(leftLevel, leftPeak * 0.92f)
                    rightPeak = maxOf(rightLevel, rightPeak * 0.92f)
                    if (leftLevel < 0.01f) leftLevel = 0f
                    if (rightLevel < 0.01f) rightLevel = 0f
                    delay(120)
                    continue
                }
                val sample = library.visualSample(if (mode.audioReactive) mode.bands else false)
                val (rawL, rawR) = when {
                    sample == null -> 0f to 0f
                    sample.size == 2 -> {
                        val l = (1.0 + log10(max(0.001, sample[0])) / 3.0).coerceIn(0.0, 1.0).toFloat()
                        val r = (1.0 + log10(max(0.001, sample[1])) / 3.0).coerceIn(0.0, 1.0).toFloat()
                        l to r
                    }
                    sample.size >= 8 -> {
                        val l = ((sample[0] + sample[1] + sample[2] + sample[3]) / 4.0).coerceIn(0.0, 1.0).toFloat()
                        val r = ((sample[4] + sample[5] + sample[6] + sample[7]) / 4.0).coerceIn(0.0, 1.0).toFloat()
                        l to r
                    }
                    else -> 0f to 0f
                }
                leftLevel = if (rawL > leftLevel) leftLevel + (rawL - leftLevel) * 0.58f else leftLevel * 0.82f
                rightLevel = if (rawR > rightLevel) rightLevel + (rawR - rightLevel) * 0.58f else rightLevel * 0.82f
                leftPeak = if (leftLevel >= leftPeak) leftLevel else (leftPeak - 0.018f).coerceAtLeast(leftLevel)
                rightPeak = if (rightLevel >= rightPeak) rightLevel else (rightPeak - 0.018f).coerceAtLeast(rightLevel)
                delay(33)
            }
        } finally {
            if (!mode.audioReactive) library.stopVisuals()
        }
    }

    val trackColor = phoneRaised
    val peakColor = lettering.copy(alpha = 0.85f)
    val accentColor = lime
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(panel.copy(alpha = 0.65f))
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), RoundedCornerShape(10.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("L", color = muted.copy(alpha = 0.75f), fontSize = 9.sp, lineHeight = 10.sp, fontFamily = FontFamily.Monospace)
            Text("R", color = muted.copy(alpha = 0.75f), fontSize = 9.sp, lineHeight = 10.sp, fontFamily = FontFamily.Monospace)
        }
        Canvas(Modifier.weight(1f).height(18.dp)) {
            val barH = 5.dp.toPx().coerceAtMost(size.height * 0.36f)
            val gap = (size.height - barH * 2f).coerceAtLeast(2.dp.toPx())
            val radius = CornerRadius(barH / 2f, barH / 2f)
            val meterBrush = Brush.horizontalGradient(
                listOf(accentColor, Color(0xff68ffd5), Color(0xfff0b44c))
            )
            fun drawChannel(y: Float, level: Float, peak: Float) {
                drawRoundRect(trackColor, Offset(0f, y), Size(size.width, barH), radius)
                val fillW = (size.width * level.coerceIn(0f, 1f))
                if (fillW > 1f) {
                    drawRoundRect(meterBrush, Offset(0f, y), Size(fillW, barH), radius)
                }
                if (peak > 0.03f) {
                    val px = (size.width * peak.coerceIn(0f, 1f) - 2f).coerceIn(0f, (size.width - 2f).coerceAtLeast(0f))
                    drawRect(peakColor, Offset(px, y), Size(2.dp.toPx(), barH))
                }
            }
            drawChannel(0f, leftLevel, leftPeak)
            drawChannel(barH + gap, rightLevel, rightPeak)
        }
    }
}

@Composable
private fun CalderaUpNextPeekPanel(
    library: LibraryPlayer,
    queue: List<Track>,
    index: Int,
    compact: Boolean,
    queueFocus: FocusRequester,
    showQueue: () -> Unit,
    modifier: Modifier = Modifier
) {
    val language = LocalLanguage.current.active
    val station by library.stationStatus.collectAsState()
    val remaining by library.sleep.remainingTracks.collectAsState()
    val order by library.upcoming.collectAsState()
    val upcoming = upcomingPositions(index, queue.size, repeatMode(library.player), remaining)
    val refill by library.queueRefill.collectAsState()
    val paged by library.hasMoreSongs.collectAsState()
    val peek = upcoming.take(3)
    var headerFocused by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = panel.copy(alpha = 0.72f),
        border = BorderStroke(
            width = if (headerFocused) 1.5.dp else 1.dp,
            color = if (headerFocused) lime else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
        )
    ) {
        Column(
            modifier = Modifier
                .padding(12.dp)
                .then(if (compact) Modifier else Modifier.fillMaxHeight().verticalScroll(rememberScrollState())),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (compact) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = language[InterfaceLabel.UpNext].uppercase(),
                        modifier = Modifier.weight(1f),
                        color = lime,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.9.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Box(
                        Modifier
                            .focusRequester(queueFocus)
                            .onFocusChanged { headerFocused = it.isFocused }
                    ) {
                        Key(language[InterfaceLabel.FullQueue], click = showQueue)
                    }
                }
            } else {
                Text(
                    text = if (upcoming.isNotEmpty()) "${language[InterfaceLabel.UpNext].uppercase()} · ${upcoming.size}"
                    else language[InterfaceLabel.UpNext].uppercase(),
                    color = lime,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .focusRequester(queueFocus)
                        .onFocusChanged { headerFocused = it.isFocused }
                ) {
                    Key(language[InterfaceLabel.FullQueue], click = showQueue)
                }
            }

            if (remaining == 1) {
                Text(language[InterfaceLabel.SleepAfterSong], color = muted, fontSize = 12.sp)
            } else if (refill != null) {
                QueueRefill(library, requireNotNull(refill)) { queueFocus.requestFocus() }
            } else if (peek.isEmpty() && paged) {
                val generation = library.queueID
                if (library.canPageForward) {
                    Key(language[InterfaceLabel.LoadMoreSongs]) {
                        queueFocus.requestFocus()
                        library.loadMoreSongs(generation)
                    }
                } else {
                    Text(language[InterfaceLabel.QueueOffline], color = muted, fontSize = 12.sp)
                }
            } else if (peek.isEmpty() && station == null) {
                val auto by library.preferences.autoplay.collectAsState()
                val status by library.radioStatus.collectAsState()
                val offline by library.preferences.offlineOnly.collectAsState()
                val message = when {
                    !auto -> InterfaceLabel.QueueEnd
                    offline -> InterfaceLabel.AutoplayOffline
                    else -> status?.message ?: InterfaceLabel.SimilarQueue
                }
                Text(language[message], color = muted, fontSize = 12.sp)
            } else if (peek.isEmpty()) {
                when (station?.phase) {
                    StationPhase.Loading -> Text(language[InterfaceLabel.LoadingSongs], color = muted, fontSize = 12.sp)
                    StationPhase.Failed, StationPhase.Exhausted -> {
                        val failed = station?.phase == StationPhase.Failed
                        Text(
                            if (failed) language[InterfaceLabel.LoadSongsFailed] else language[InterfaceLabel.NoMoreMatches],
                            color = muted,
                            fontSize = 12.sp
                        )
                    }
                    else -> Unit
                }
            } else if (compact) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    for (next in peek) {
                        val song = queue[next]
                        CalderaPeekTrackRow(
                            library = library,
                            song = song,
                            prefix = when {
                                index == next -> "Repeat · "
                                order.picked(next) -> "Pick · "
                                else -> ""
                            },
                            modifier = Modifier.widthIn(min = 180.dp, max = 230.dp),
                            onClick = showQueue
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (next in peek) {
                        val song = queue[next]
                        CalderaPeekTrackRow(
                            library = library,
                            song = song,
                            prefix = when {
                                index == next -> "Repeat · "
                                order.picked(next) -> "Pick · "
                                else -> ""
                            },
                            modifier = Modifier.fillMaxWidth(),
                            onClick = showQueue
                        )
                    }
                }
            }

        }
    }
}

@Composable
private fun CalderaPeekTrackRow(
    library: LibraryPlayer,
    song: Track,
    prefix: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (focused) actionFill else phoneRaised.copy(alpha = 0.45f),
        modifier = modifier.onFocusChanged { focused = it.isFocused }
    ) {
        Row(
            modifier = Modifier.padding(6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QueueCover(library, song, 34)
            Column(Modifier.weight(1f)) {
                Text(
                    text = song.title,
                    color = if (focused) actionInk else lettering,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = prefix + song.artist,
                    color = if (focused) actionInk.copy(alpha = 0.8f) else muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun NextPanel(library: LibraryPlayer, queue: List<Track>,
                       index: Int, showQueue: () -> Unit, artworkBack: Modifier? = null, compact: Boolean = false) {
    val language = LocalLanguage.current.active
    val token by library.occurrence.collectAsState()
    val origin = token
    var editing by remember { mutableStateOf<UpcomingEdit?>(null) }
    editing?.let { QueueEditDialog(library, it, close = { editing = null }) }
    fun stillCurrent(position: Int) = library.occurrence.value == origin &&
        library.player.currentMediaItemIndex == index && library.queue.getOrNull(position) == queue[position]
    val backFocus = if (!compact) remember { FocusRequester() } else null
    if (!compact) HorizontalDivider(color = panel)
    if (backFocus != null) Row(verticalAlignment = Alignment.CenterVertically) {
        Text(language[InterfaceLabel.UpNext], Modifier.weight(1f), color = lime, fontSize = 19.sp, fontWeight = FontWeight.Bold)
        if (artworkBack != null) {
            TextButton(onClick = showQueue, modifier = artworkBack.focusRequester(backFocus)) { Text(language[InterfaceLabel.BackToArtwork]) }
        } else Box(Modifier.focusRequester(backFocus)) {
            Key(language[InterfaceLabel.FullQueue], click = showQueue)
        }
    }
    val station by library.stationStatus.collectAsState()
    val remaining by library.sleep.remainingTracks.collectAsState()
    val order by library.upcoming.collectAsState()
    val upcoming = upcomingPositions(index, queue.size, repeatMode(library.player), remaining)
    val refill by library.queueRefill.collectAsState()
    val paged by library.hasMoreSongs.collectAsState()
    if (remaining == 1) Text(language[InterfaceLabel.SleepAfterSong], color = muted)
    else if (refill != null) QueueRefill(library, requireNotNull(refill)) { backFocus?.requestFocus() }
    else if (upcoming.isEmpty() && paged) {
        // A restored queue can be paused on the last loaded song, before automatic refill.
        val generation = library.queueID
        if (library.canPageForward) Key(language[InterfaceLabel.LoadMoreSongs]) {
            backFocus?.requestFocus()
            library.loadMoreSongs(generation)
        } else Text(language[InterfaceLabel.QueueOffline], color = muted)
    } else if (upcoming.isEmpty() && station == null) {
        val auto by library.preferences.autoplay.collectAsState()
        val status by library.radioStatus.collectAsState()
        val offline by library.preferences.offlineOnly.collectAsState()
        val message = when {
            !auto -> InterfaceLabel.QueueEnd
            offline -> InterfaceLabel.AutoplayOffline
            else -> status?.message ?: InterfaceLabel.SimilarQueue
        }
        Text(language[message], color = muted)
    }
    if (upcoming.isEmpty() && remaining != 1 && refill == null) {
        when (station?.phase) {
            StationPhase.Loading -> Text(language[InterfaceLabel.LoadingSongs], color = muted)
            StationPhase.Failed, StationPhase.Exhausted -> {
                val failed = station?.phase == StationPhase.Failed
                if (artworkBack != null) {
                    Key(if (failed) language[InterfaceLabel.RetryLoadingSongs] else language[InterfaceLabel.CheckMoreSongs]) {
                        // The retry button disappears as soon as loading starts.
                        backFocus?.requestFocus()
                        library.steer()
                    }
                } else Text(if (failed) language[InterfaceLabel.LoadSongsFailed] else language[InterfaceLabel.NoMoreMatches], color = muted)
            }
            else -> Unit
        }
    }
    for (next in upcoming) {
        val song = queue[next]
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!compact) QueueCover(library, song, 42)
            val prefix = when {
                index == next -> "Repeating · "
                order.picked(next) -> "Your pick · "
                else -> ""
            }
            MusicRow(song.title, prefix + song.artist, false) {
                if (stillCurrent(next)) {
                    library.jump(next)
                    if (artworkBack != null) showQueue()
                }
            }
            if (!compact && station == null && next > index) Key("Edit") {
                if (stillCurrent(next)) editing = UpcomingEdit.open(next, index, origin, queue, order)
            }
            if (!compact && station == null && next > index + 1) {
                Key("Play next") {
                    if (stillCurrent(next) && library.stationStatus.value == null) {
                        library.moveUpcoming(next, index + 1, prioritize = true)
                        if (artworkBack != null) showQueue()
                    }
                }
            }
        }
    }
}

internal fun clockText(ms: Long): String {
    if (ms < 0) return "–:––"
    return "${ms / 60000}:" + (ms / 1000 % 60).toString().padStart(2, '0')
}
