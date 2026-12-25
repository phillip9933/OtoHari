package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus
import kotlinx.coroutines.delay

@Composable
private fun UpNextKey(tile: PlayerTile, fallback: String, open: () -> Unit) {
    val title = tile.customTitle ?: fallback
    if (tile.buttonLabel == null && (tile.customTitle != null || tile.preview && LocalDeckKey.current != null))
        DeckAction(title, open)
    else TransportKey(title, Transport.Queue, glyph = tile.iconSize, click = open)
}

@Composable
internal fun GridPlayer(grid: PlayerGrid, account: DroppedNeedle.Session, library: LibraryPlayer,
                        track: Track, queue: List<Track>, index: Int, playing: Boolean, television: Boolean,
                        active: Boolean, lyricPanel: LyricPanel, lyrics: () -> Unit, actions: () -> Unit, showQueue: () -> Unit,
                        rate: () -> Unit, feedbackChanged: () -> Unit, settings: () -> Unit, timer: () -> Unit, close: () -> Unit, playlist: () -> Unit, soundMix: () -> Unit,
                        follow: (Track, TrackLink) -> Unit, fullVisual: (Visualizer) -> Unit = {},
                        waveformActive: Boolean = active) {
    val language = LocalLanguage.current.active
    val focus = remember { FocusRequester() }
    val target = remember(grid) { DeckTarget(focus) }
    val nextEnabled = television || canSkipForward(library)
    val immersive = grid.immersive
    val fallback = grid.needsToggle && !target.attached
    val art = grid.item(PlayerField.Artwork)?.artwork
    val hearth = grid.item(PlayerField.Fireplace) != null
    val deck = art?.hasTransport == true
    val player = library.player
    val reconnecting by library.reconnecting.collectAsState()
    val details = trackDetailsAction(account, library, track, television)
    val radio by library.radioStatus.collectAsState()
    val repeat = repeatMode(player)
    val jam by library.listeningAlong.collectAsState()
    val finding = radio == RadioStatus.Finding
    val pauseFirst = remember(grid) { playing || finding || reconnecting }
    val mode by library.preferences.visualizer.collectAsState()
    var position by remember(track) { mutableLongStateOf(player.currentPosition) }
    var length by remember(track) { mutableLongStateOf(library.duration) }
    var buffered by remember(track) { mutableLongStateOf(library.availablePosition) }
    var seekable by remember(track) { mutableStateOf(false) }
    if (active || waveformActive) LaunchedEffect(player, track) {
        while (true) {
            buffered = library.availablePosition
            position = player.currentPosition
            length = library.duration
            seekable = library.seekable && length > 0
            delay(300)
        }
    }
    val peaks = waveformPeaks(library, track, length, waveformActive, requested = grid.usesWaveform)
    val toggle: @Composable (Int?) -> Unit = { glyph ->
        val (label, icon) = when {
            radio == RadioStatus.Finding -> language[InterfaceLabel.StopAutoplay] to Transport.Stop
            library.playbackFailed && !reconnecting -> language[InterfaceLabel.Retry] to Transport.Retry
            playing || reconnecting -> language[InterfaceLabel.Pause] to Transport.Pause
            else -> language[InterfaceLabel.Play] to Transport.Play
        }
        TransportKey(label, icon, Modifier.focusRequester(focus), primary = true, glyph = glyph,
            outline = grid.displayTiles.firstOrNull { it.field == PlayerField.Toggle }?.playIcon == true, click = library::toggle)
    }
    if (television && active && (!immersive || grid.splitTransport || grid.displayTiles.any { it.field == PlayerField.Toggle })) LaunchedEffect(grid, fallback) {
        withFrameNanos { }
        focus.requestFocus()
    }
    val swipe = Modifier.fillMaxSize().playerSwipe(PlayerPane.Playing, !television) {
        if (it == PlayerPane.Mini) close() else showQueue()
    }
    val online = !account.offlineOnly
    val visibleTiles = remember(grid, playing, lyricPanel.open, online) {
        grid.displayTiles.filter { it.isVisible(playing, lyricPanel.open, online) }
    }
    val body: @Composable ColumnScope.() -> Unit = {
        PlayerCanvas(grid, Modifier.weight(1f).fillMaxWidth(), tiles = visibleTiles, protectCutout = immersive && !television) { tile ->
            val key = tile.keyStyle(art)?.let { DeckKey(it, tile.buttonFinish, tile) }
            val phoneButton = tile.takeIf { !television && key == null && it.hasPhoneFace }
            CompositionLocalProvider(LocalDeckKey provides key, LocalPhoneGridButton provides phoneButton) {
                val surface = if (tile.showsFader)
                    Modifier.background(Color(0xff1b2328).copy(alpha = (tile.appearance.faderOpacity ?: 100) / 100f), RoundedCornerShape(6.dp))
                else Modifier
                Box(Modifier.fillMaxSize().padding(tile.padding.dp).tileBoxStyle(tile).then(surface), contentAlignment = Alignment.Center) {
                    when (tile.field) {
                        PlayerField.Fireplace -> Fireplace(tile, active, if (active) fireplaceVolume(tile, library) else 0f, immersive = immersive)
                        PlayerField.Clock -> PlayerClock(tile, active)
                        PlayerField.Artwork -> CompositionLocalProvider(LocalDeckArtwork provides tile,
                            LocalDeckTarget provides target.takeIf { grid.needsToggle && deck }) {
                            ArtworkOrLyrics(lyricPanel, Modifier.fillMaxSize(), account, library, track, lyrics) {
                                DeckPlacement {
                                    val cover = if (!television && tile.fadedCover && mode == Visualizer.None)
                                        Modifier.fillMaxSize().phoneCoverFade() else Modifier.aspectRatio(1f)
                                    PlayerVisual(account, library, track, mode,
                                        cover.trackSwipe(library, !television), active, artwork = tile)
                                }
                            }
                        }
                        PlayerField.Toggle -> toggle(tile.iconSize)
                        PlayerField.Play, PlayerField.Pause -> {
                            val pause = tile.field == PlayerField.Pause
                            val available = pause == (playing || finding || reconnecting)
                            val attached = grid.splitTransport && pauseFirst == pause
                            val icon = when {
                                pause && finding -> Transport.Stop
                                pause -> Transport.Pause
                                library.playbackFailed && !reconnecting -> Transport.Retry
                                else -> Transport.Play
                            }
                            val label = when (icon) {
                                Transport.Stop -> language[InterfaceLabel.StopAutoplay]
                                Transport.Retry -> language[InterfaceLabel.Retry]
                                else -> language[if (pause) InterfaceLabel.Pause else InterfaceLabel.Play]
                            }
                            // Keep remote focus in place when playback changes under a dedicated key.
                            TransportKey(label, icon, if (attached) Modifier.focusRequester(focus) else Modifier,
                                active = available, enabled = television || available, glyph = tile.iconSize ?: 28, outline = tile.playIcon) {
                                if (available) { if (pause) player.pause() else library.resume() }
                            }
                        }
                        PlayerField.TrackRadio -> TransportKey("Track radio", Transport.Radio,
                            glyph = tile.iconSize, click = soundMix)
                        PlayerField.Next -> TransportKey(language[InterfaceLabel.Next], Transport.Next,
                            enabled = nextEnabled, glyph = tile.iconSize, click = library::next)
                        PlayerField.Previous -> TransportKey(language[InterfaceLabel.Previous], Transport.Previous, glyph = tile.iconSize) { library.previous() }
                        PlayerField.Repeat -> TransportKey(listOf(language[InterfaceLabel.RepeatOff], language[InterfaceLabel.RepeatOne], language[InterfaceLabel.RepeatAll])[repeat],
                            if (repeat == 1) Transport.RepeatOne else Transport.Repeat, active = repeat != 0, enabled = jam == null,
                            glyph = tile.iconSize) { player.repeatMode = (repeat + 1) % 3 }
                        PlayerField.Shuffle -> ShuffleButton(library, index, tile.iconSize)
                        PlayerField.Close -> TransportKey(language[InterfaceLabel.ClosePlayer], Transport.Close, glyph = tile.iconSize, click = close)
                        PlayerField.Favorite, PlayerField.Rating -> PlayerFeedback(account, library, track,
                            if (tile.field == PlayerField.Favorite) FeedbackField.Favorite else FeedbackField.Rating,
                            active, rate, feedbackChanged, tile.iconSize)
                        PlayerField.Playlist -> DeckAction("Playlist", playlist)
                        PlayerField.Sleep -> DeckAction("Sleep", timer)
                        PlayerField.Quality -> QualityBadge(account, library, track, active, television)
                        PlayerField.Output -> SpeakerButton(library, compact = !television || hearth || key != null)
                        PlayerField.More -> TransportKey(language[InterfaceLabel.More], Transport.More, glyph = tile.iconSize, click = actions)
                        PlayerField.Download -> GridDownload(library.downloads, track, tile)
                        PlayerField.UpNext -> if (!tile.preview) {
                            UpNextKey(tile, language[InterfaceLabel.UpNext], showQueue)
                        } else {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                Box(Modifier.fillMaxWidth().height(if (television) 72.dp else 48.dp), contentAlignment = Alignment.Center) {
                                    UpNextKey(tile, language[InterfaceLabel.UpNext], showQueue)
                                }
                                CompositionLocalProvider(LocalDeckKey provides null) {
                                    NextPanel(library, queue, index, showQueue, compact = true)
                                }
                            }
                        }
                        PlayerField.Queue -> TransportKey(language[InterfaceLabel.Queue], Transport.Queue, glyph = tile.iconSize, click = showQueue)
                        PlayerField.Lyrics -> TransportKey(if (lyricPanel.open) language[InterfaceLabel.HideLyrics] else language[InterfaceLabel.Lyrics],
                            Transport.Lyrics, active = lyricPanel.open, glyph = tile.iconSize) { lyricPanel.toggle(lyrics) }
                        PlayerField.Settings -> DeckAction("Settings", settings)
                        PlayerField.Levels -> TransportKey(language[InterfaceLabel.PlaybackVisual], Transport.Visuals,
                            active = art != null && mode.audioReactive, glyph = tile.iconSize) {
                            if (grid.item(PlayerField.Artwork) == null) fullVisual(mode.signal(library.preferences.lastSignal))
                            else library.preferences.toggleSignal()
                        }
                        PlayerField.QueuePanel -> EmbeddedQueue(library, queue, index, television, showQueue)
                        PlayerField.Volume -> PlayerVolume(library, television, tile)
                        PlayerField.Timeline, PlayerField.Seek -> if (tile.rotary == true)
                            SeekDial(tile, library, television, seekable && !finding, position, length)
                        else SeekRow(library, track, !television, seekable, position, length, buffered, active, tile.timeline, peaks, tile = tile)
                        else -> {
                            val start by library.windowStart.collectAsState()
                            val count = library.queueCount(start, queue.size)
                            val status = if (!television && tile.field == PlayerField.Artist) when {
                                reconnecting -> "Reconnecting…"
                                library.playbackFailed -> if (account.offlineOnly) "Can’t play this track offline" else "Can’t stream this track"
                                playing && player.playbackState == androidx.media3.common.Player.STATE_BUFFERING -> language[InterfaceLabel.Buffering]
                                track.artist.isBlank() -> track.album
                                else -> null
                            } else null
                            val label = status ?: when (tile.field) {
                                PlayerField.Elapsed -> clockText(position)
                                PlayerField.Duration -> clockText(length)
                                PlayerField.Remaining -> if (length > 0) "−" + clockText((length - position).coerceAtLeast(0)) else "–:––"
                                else -> tile.caption(track.title, track.artist, track.album, start + index,
                                    count.total, position, length, moreUnknown = count.unknown)
                            }
                            val swipeLabel = Modifier.trackSwipe(library,
                                !television && (tile.field == PlayerField.Title || tile.field == PlayerField.Artist))
                            StyledPlayerCaption(tile, label, television, if (label.isBlank() || status != null) swipeLabel else
                                swipeLabel.trackLabel(tile.field, track, details, television = television, follow = follow), hearth, animateMarquee = active)
                        }
                    }
                }
            }
        }
        if (!immersive && (fallback || grid.item(PlayerField.More) == null)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically) {
                if (fallback) {
                    if (deck && grid.item(PlayerField.Previous) == null)
                        TransportKey(language[InterfaceLabel.Previous], Transport.Previous) { library.previous() }
                    toggle(null)
                    if (deck && grid.item(PlayerField.Next) == null)
                        TransportKey(language[InterfaceLabel.Next], Transport.Next, enabled = nextEnabled, click = library::next)
                }
                if (grid.item(PlayerField.More) == null) TransportKey(language[InterfaceLabel.More], Transport.More, click = actions)
            }
        }
        if (!immersive) StationControls(library)
    }
    if (television || immersive) {
        val colModifier = if (immersive && !television) swipe.semantics {
            dismiss(language[InterfaceLabel.ClosePlayer]) { close(); true }
        } else swipe
        if (grid.hasCustomBackground) Box(Modifier.fillMaxSize()) {
            GridBackgroundOverlay(grid, library, track, Modifier.matchParentSize())
            Column(colModifier, content = body)
        } else {
            Column(colModifier, content = body)
        }
    } else Box(swipe) {
        if (grid.hasCustomBackground) GridBackgroundOverlay(grid, library, track, Modifier.matchParentSize())
        PhoneGridFrame(grid, grid.overlayHeader && mode == Visualizer.None && !lyricPanel.open,
            header = { PhonePlaybackHeader(library, grid, close, timer, showQueue) }) {
            Column(Modifier.fillMaxSize(), content = body)
        }
    }
}
