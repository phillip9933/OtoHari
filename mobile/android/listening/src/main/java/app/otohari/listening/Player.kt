package app.otohari.listening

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.StationPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun Heading(text: String) {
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
    val previews = if (artist == null && tile == null && albumId.isNotBlank()) LocalPhoneMotion.current?.albumPreviews else null
    val store = LocalPortraits.current
    val key = remember(store, artist, tile) { app.otohari.core.ArtistPortrait.key(store?.owner, artist, tile) }
    val revision = store?.revision(key)
    // Read the UI snapshot here. currentArtwork rechecks Media3 on the player thread.
    val currentAlbum = LocalCoverAlbum.current
    val player = LocalCoverPlayer.current?.takeIf {
        !cacheOnly && artist == null && tile == null && albumId.isNotBlank() && currentAlbum == albumId
    }
    var art by (turn?.bitmap ?: remember(account, albumId, artist, tile, cacheOnly, player, key, revision, group, returnPreview) {
        mutableStateOf<Bitmap?>(if (returnPreview) previews?.get(albumId) else null)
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
            if (!cacheOnly && previews != null) art?.let { previews.put(albumId, it) }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Optional cover */ }
    }
    val sharedRevision = if (!cacheOnly && tile?.startsWith("playlist:") == true) store?.sharedCoverRevision else null
    LaunchedEffect(account, albumId, artist, tile, cacheOnly, player, key, revision, group, returnPreview, turn, sharedRevision) {
        if (turn == null) load() else turn.start { load() }
    }
    Box(modifier.clip(if (!portraitFull && (artist != null || tile?.startsWith("artist:") == true)) androidx.compose.foundation.shape.CircleShape else RoundedCornerShape(if (tile == null) 14.dp else 0.dp)).background(panel),
        contentAlignment = Alignment.Center) {
        art?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = if (portraitFull) ContentScale.Fit else ContentScale.Crop) }
            ?: Text("♫", fontSize = 22.sp, color = lime)
    }
}

@Composable
internal fun Modifier.trackLabel(field: PlayerField, song: Track, details: () -> Unit,
                                 follow: (Track, TrackLink) -> Unit): Modifier {
    val link = when (field) {
        PlayerField.Artist -> TrackLink.Artist
        PlayerField.Album -> TrackLink.Album
        PlayerField.Title -> null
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
    pane: (PlayerPane) -> Unit = {}, lyricPanel: LyricPanel? = null, phoneHeader: @Composable () -> Unit = {}) {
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
    if (expanded && touch && !separateCover) {
        val mode by library.preferences.visualizer.collectAsState()
        val details = trackDetailsAction(account, library, track, television = false)
        PhonePlaybackLayout(phoneHeader, overlay = lyricPanel?.open != true && mode == Visualizer.None, pane = pane, artwork = { modifier ->
            ArtworkOrLyrics(lyricPanel, modifier, account, library, track, lyrics) { area ->
                val background = ink
                val cover = if (mode != Visualizer.None) area else area.drawWithCache {
                    val fade = Brush.verticalGradient(listOf(Color.Transparent, background),
                        startY = size.height * .77f, endY = size.height)
                    onDrawWithContent {
                        drawContent()
                        drawRect(fade)
                    }
                }
                PlayerVisual(account, library, track, mode, cover.playerSwipe(PlayerPane.Playing, true, pane)
                    .trackSwipe(library, true), visualActive)
            }
        }) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).trackSwipe(library, true),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(track.title, Modifier.trackLabel(PlayerField.Title, track, details, follow).padding(vertical = 5.dp),
                        color = lime, fontSize = 20.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (reconnecting) Text("Reconnecting…", color = muted)
                    else if (buffering) Text(language[InterfaceLabel.Buffering], color = muted)
                    else if (failed) Text(if (account.offlineOnly) "Can’t play this track offline" else "Can’t stream this track", color = muted)
                    else if (track.artist.isNotBlank() || track.album.isNotBlank()) {
                        val field = if (track.artist.isNotBlank()) PlayerField.Artist else PlayerField.Album
                        Text(track.artist.ifBlank { track.album }, Modifier.trackLabel(field, track, details, follow).padding(vertical = 6.dp),
                            color = lettering, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Box(Modifier.size(48.dp)) {
                    PlayerFeedback(account, library, track, FeedbackField.Favorite, visualActive, rate, feedbackChanged, plain = true)
                }
                PlaybackIcon(language[InterfaceLabel.MorePick], R.drawable.oh_ellipsis_vertical, click = actions)
            }
            SeekRow(library, track, true, seekable, position, length, buffered, visualActive && !buffering, timeline,
                waveformPeaks(library, track, length, visualActive, requested = timeline.style == SeekStyle.Waveform), timesBelow = true)
            Box(Modifier.padding(bottom = 12.dp).size(240.dp, 48.dp)) {
                PlayerFeedback(account, library, track, FeedbackField.Rating, visualActive, rate, feedbackChanged, plain = true)
            }
            PhoneTransport(library, playing, reconnecting, failed, radio == app.otohari.playback.RadioStatus.Finding)
            Row(Modifier.fillMaxWidth().padding(top = 32.dp, bottom = 20.dp), horizontalArrangement = Arrangement.SpaceAround,
                verticalAlignment = Alignment.CenterVertically) {
                val showing = lyricPanel?.open == true
                PlaybackIcon(language[if (showing) InterfaceLabel.HideLyrics else InterfaceLabel.Lyrics],
                    R.drawable.oh_mic_vocal, active = showing) {
                    if (lyricPanel == null) lyrics() else lyricPanel.toggle(lyrics)
                }
                PlaybackIcon(language[InterfaceLabel.Queue], R.drawable.oh_list_music) { pane(PlayerPane.Queue) }
            }
            StationControls(library)
        }
        return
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
        Text(track.title, Modifier.trackLabel(PlayerField.Title, track, details, follow).padding(vertical = 4.dp),
            color = lime, fontSize = if (separateCover) 30.sp else 21.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (reconnecting) Text("Reconnecting…", color = muted)
        else if (buffering) Text(language[InterfaceLabel.Buffering], color = muted)
        else if (failed) Text(if (account.offlineOnly) "Can’t play this track offline" else "Can’t stream this track", color = muted)
        else Row(verticalAlignment = Alignment.CenterVertically) {
            if (track.artist.isNotBlank()) Text(track.artist, Modifier.weight(1f, fill = false)
                .trackLabel(PlayerField.Artist, track, details, follow).padding(vertical = 6.dp),
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (track.artist.isNotBlank() && track.album.isNotBlank()) Text("  ·  ", color = muted)
            if (track.album.isNotBlank()) Text(track.album, Modifier.weight(1f, fill = false)
                .trackLabel(PlayerField.Album, track, details, follow).padding(vertical = 6.dp),
                color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    SeekRow(library, track, touch, seekable, position, length, buffered, visualActive && !buffering, timeline,
        waveformPeaks(library, track, length, visualActive, requested = timeline.style == SeekStyle.Waveform))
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
internal fun TelevisionPlayer(account: DroppedNeedle.Session, library: LibraryPlayer, home: app.otohari.home.HomeModel,
    queue: List<Track>, index: Int, visualActive: Boolean, lyricPanel: LyricPanel, lyrics: () -> Unit, actions: () -> Unit, showQueue: () -> Unit, rate: () -> Unit,
    follow: (Track, TrackLink) -> Unit, feedbackChanged: () -> Unit) {
    val track = queue.getOrNull(index) ?: return
    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(.9f), contentAlignment = Alignment.Center) {
            val mode by library.preferences.visualizer.collectAsState()
            ArtworkOrLyrics(lyricPanel, Modifier.fillMaxSize(), account, library, track, lyrics) {
                PlayerVisual(account, library, track, mode, Modifier.aspectRatio(1f, matchHeightConstraintsFirst = true), visualActive)
            }
        }
        Column(Modifier.weight(1.2f).fillMaxHeight().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val start by library.windowStart.collectAsState()
            val count = library.queueCount(start, queue.size)
            val name by library.queueName.collectAsState()
            Text((name?.name ?: "NOW PLAYING") + "   ·   ${start + index + 1} / ${count.label}",
                color = muted, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Deck(account, library, track, home, true, {}, lyrics, actions, rate, follow, feedbackChanged, separateCover = true, visualActive = visualActive, lyricPanel = lyricPanel)
            NextPanel(library, queue, index, showQueue)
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
