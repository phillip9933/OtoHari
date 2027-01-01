package app.otohari.listening

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.semantics
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus
import kotlinx.coroutines.delay

internal const val GRID_SAMPLE_MS = 300

private data class GridLayoutSignature(
    val grid: PlayerGrid,
    val orientation: Int
)

@Composable
private fun PlayerTileSurface(tile: PlayerTile, surface: Modifier, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(tile.contentPadding.dp).tileBoxStyle(tile).then(surface),
        contentAlignment = Alignment.Center) {
        // Narrow custom caps inside the control, keeping the full button accessible.
        if (tile.frameInsideKey && (LocalDeckKey.current != null || LocalPhoneGridButton.current != null)) content()
        else TileContent(tile, content)
    }
}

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
    val nextEnabled = television || canSkipForward(library)
    val player = library.player
    val reconnecting by library.reconnecting.collectAsState()
    val details = trackDetailsAction(account, library, track, television)
    val radio by library.radioStatus.collectAsState()
    val repeat = repeatMode(player)
    val jam by library.listeningAlong.collectAsState()
    val finding = radio == RadioStatus.Finding
    val mode by library.preferences.visualizer.collectAsState()
    val occurrence by library.occurrence.collectAsState()
    var position by remember(track, occurrence) { mutableLongStateOf(player.currentPosition) }
    var length by remember(track, occurrence) { mutableLongStateOf(library.duration) }
    var buffered by remember(track, occurrence) { mutableLongStateOf(library.availablePosition) }
    // Media3 state is not observable by Compose. Refresh even when the duration
    // and playWhenReady stay unchanged while a stream starts or recovers.
    var buffering by remember(player, track) { mutableStateOf(player.playbackState == androidx.media3.common.Player.STATE_BUFFERING) }
    var failed by remember(player, track) { mutableStateOf(library.playbackFailed) }
    var seekable by remember(track) { mutableStateOf(false) }
    if (active || waveformActive) LaunchedEffect(player, track, occurrence) {
        while (true) {
            buffering = player.playbackState == androidx.media3.common.Player.STATE_BUFFERING
            failed = library.playbackFailed
            buffered = library.availablePosition
            position = player.currentPosition
            length = library.duration
            seekable = library.seekable && length > 0
            delay(GRID_SAMPLE_MS.toLong())
        }
    }
    val peaks = waveformPeaks(library, track, length, waveformActive, requested = grid.usesWaveform)
    val toggleForGrid: @Composable (PlayerGrid, Int?) -> Unit = { activeGrid, glyph ->
        val (label, icon) = when {
            radio == RadioStatus.Finding -> language[InterfaceLabel.StopAutoplay] to Transport.Stop
            failed && !reconnecting -> language[InterfaceLabel.Retry] to Transport.Retry
            playing || reconnecting -> language[InterfaceLabel.Pause] to Transport.Pause
            else -> language[InterfaceLabel.Play] to Transport.Play
        }
        TransportKey(label, icon, Modifier.focusRequester(focus), primary = true, glyph = glyph,
            outline = activeGrid.displayTiles.firstOrNull { it.field == PlayerField.Toggle }?.playIcon == true, click = library::toggle)
    }
    val swipe = Modifier.fillMaxSize().playerSwipe(PlayerPane.Playing, !television) {
        if (it == PlayerPane.Mini) close() else showQueue()
    }
    val online = !account.offlineOnly

    @Composable
    fun renderGrid(activeGrid: PlayerGrid) {
        val target = remember(activeGrid) { DeckTarget(focus) }
        val immersive = activeGrid.immersive
        val headerMode = activeGrid.phoneHeader(windowTarget(television), lyricPanel.open)
        val fallback = activeGrid.needsToggle && !target.attached
        if (television && active && (!immersive || activeGrid.splitTransport || activeGrid.displayTiles.any { it.field == PlayerField.Toggle })) {
            LaunchedEffect(activeGrid, fallback) {
                withFrameNanos { }
                focus.requestFocus()
            }
        }
        val art = activeGrid.item(PlayerField.Artwork)?.artwork
        val hearth = activeGrid.item(PlayerField.Fireplace) != null
        val deck = art?.hasTransport == true
        val pauseFirst = remember(activeGrid) { playing || finding || reconnecting }
        val visibleTiles = remember(activeGrid, playing, lyricPanel.open, online) {
            activeGrid.displayTiles.filter { it.isVisible(playing, lyricPanel.open, online) }
        }
        val liveCover: @Composable (Modifier) -> Unit = { frame ->
            Cover(account, track, frame, library.downloads)
        }
        val canvas: @Composable ColumnScope.() -> Unit = {
            PlayerCanvas(activeGrid, Modifier.weight(1f).fillMaxWidth(), tiles = visibleTiles, protectCutout = immersive && !television) { tile ->
                val key = tile.skinDeckKey(art, activeGrid.skin)
                val phoneButton = tile.takeIf { !television && key == null && it.hasPhoneFace }
                CompositionLocalProvider(LocalDeckKey provides key, LocalPhoneGridButton provides phoneButton) {
                    val surface = if (tile.showsFader)
                        Modifier.background(Color(0xff1b2328).copy(alpha = (tile.appearance.faderOpacity ?: 100) / 100f), RoundedCornerShape(6.dp))
                    else Modifier
                    PlayerTileSurface(tile, surface) {
                        when (tile.field) {
                            PlayerField.Fireplace -> Fireplace(tile, active, if (active) fireplaceVolume(tile, library) else 0f, immersive = immersive)
                            PlayerField.Clock -> PlayerClock(tile, active)
                            PlayerField.Vu -> StereoVu(library, active)
                            PlayerField.Artwork -> CompositionLocalProvider(LocalDeckArtwork provides tile,
                                LocalDeckTarget provides target.takeIf { activeGrid.needsToggle && deck }) {
                                ArtworkOrLyrics(lyricPanel, Modifier.fillMaxSize(), account, library, track, lyrics) {
                                    val skin = activeGrid.skin
                                    if (skin != null && skin.media != "original" && !mode.audioReactive) {
                                        SkinArtwork(skin, tile, Modifier.fillMaxSize().trackSwipe(library, !television),
                                            library, active, if (length > 0) position.toDouble() / length else 0.0, occurrence)
                                    } else DeckPlacement {
                                        val cover = when {
                                            television || !tile.fadedCover -> Modifier.aspectRatio(1f)
                                            mode.audioReactive -> Modifier.fillMaxSize()
                                            else -> Modifier.fillMaxSize().phoneCoverFade()
                                        }
                                        PlayerVisual(account, library, track, mode,
                                            cover.trackSwipe(library, !television), active, artwork = tile)
                                    }
                                }
                            }
                            PlayerField.Toggle -> toggleForGrid(activeGrid, tile.iconSize)
                            PlayerField.Play, PlayerField.Pause -> {
                                val pause = tile.field == PlayerField.Pause
                                val available = pause == (playing || finding || reconnecting)
                                val attached = activeGrid.splitTransport && pauseFirst == pause
                                val icon = when {
                                    pause && finding -> Transport.Stop
                                    pause -> Transport.Pause
                                    failed && !reconnecting -> Transport.Retry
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
                                if (activeGrid.item(PlayerField.Artwork) == null) fullVisual(mode.signal(library.preferences.lastSignal))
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
                                    failed -> if (account.offlineOnly) "Can’t play this track offline" else "Can’t stream this track"
                                    playing && buffering -> language[InterfaceLabel.Buffering]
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
            if (!immersive && (fallback || activeGrid.item(PlayerField.More) == null)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (fallback) {
                        if (deck && activeGrid.item(PlayerField.Previous) == null)
                            TransportKey(language[InterfaceLabel.Previous], Transport.Previous) { library.previous() }
                        toggleForGrid(activeGrid, null)
                        if (deck && activeGrid.item(PlayerField.Next) == null)
                            TransportKey(language[InterfaceLabel.Next], Transport.Next, enabled = nextEnabled, click = library::next)
                    }
                    if (activeGrid.item(PlayerField.More) == null) TransportKey(language[InterfaceLabel.More], Transport.More, click = actions)
                }
            }
            if (!immersive) StationControls(library)
        }
        val body: @Composable ColumnScope.() -> Unit = {
            CompositionLocalProvider(LocalSkinCover provides liveCover, LocalSkinPlaying provides playing) { canvas() }
        }
        if (television || immersive) {
            val colModifier = if (immersive && !television) swipe.semantics {
                dismiss(language[InterfaceLabel.ClosePlayer]) { close(); true }
            } else swipe
            if (activeGrid.hasCustomBackground) Box(Modifier.fillMaxSize()) {
                GridBackgroundOverlay(activeGrid, library, track, Modifier.matchParentSize())
                Column(colModifier, content = body)
            } else {
                Column(colModifier, content = body)
            }
        } else Box(swipe) {
            if (activeGrid.hasCustomBackground && headerMode != PhoneHeaderMode.Corner) GridBackgroundOverlay(activeGrid, library, track, Modifier.matchParentSize())
            PhoneGridFrame(activeGrid, headerMode,
                openQueue = showQueue, header = { PhonePlaybackHeader(library, activeGrid, close, showQueue) }) {
                Column(Modifier.fillMaxSize(), content = body)
            }
        }
    }

    if (television) {
        renderGrid(grid)
    } else {
        val scope = rememberCoroutineScope()
        val reducedMotion = scope.coroutineContext[MotionDurationScale]?.scaleFactor == 0f ||
            LocalInterface.current.motion == ScreenMotion.Off
        val orientation = LocalConfiguration.current.orientation
        val layout = remember(grid, orientation) { GridLayoutSignature(grid, orientation) }
        AnimatedContent(
            targetState = layout,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                if (reducedMotion) {
                    EnterTransition.None togetherWith ExitTransition.None
                } else {
                    (fadeIn(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) +
                        scaleIn(
                            initialScale = 0.985f,
                            animationSpec = spring(stiffness = Spring.StiffnessMediumLow)
                        )) togetherWith fadeOut(animationSpec = tween(140))
                }
            },
            label = "grid-layout-rotation"
        ) { layoutState ->
            renderGrid(layoutState.grid)
        }
    }
}
