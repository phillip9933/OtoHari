package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus
import app.otohari.playback.StationPhase
import kotlinx.coroutines.delay

@Composable
internal fun MiniPlayer(account: DroppedNeedle.Session, library: LibraryPlayer, track: Track, playing: Boolean,
                        foreground: Boolean, touch: Boolean, expand: () -> Unit, queue: () -> Unit,
                        restoreShortcut: Boolean, restored: () -> Unit) {
    val language = LocalLanguage.current.active
    val layout by library.preferences.mini.collectAsState()
    val radio by library.radioStatus.collectAsState()
    val player = library.player
    val reconnecting by library.reconnecting.collectAsState()
    val focus = remember { FocusRequester() }
    if (restoreShortcut) LaunchedEffect(layout) {
        if (layout.before == MiniButton.Queue || layout.after == MiniButton.Queue) {
            withFrameNanos { }
            focus.requestFocus()
        }
        restored()
    }
    val station by library.stationStatus.collectAsState()
    val subtitle = when {
        reconnecting -> "Reconnecting…"
        station?.phase == StationPhase.Loading && library.canRequestStationNext -> language[InterfaceLabel.LoadingSongs]
        else -> layout.secondary.display(track.artist, track.album)
    }
    var focused by remember { mutableStateOf(false) }
    val style = LocalInterface.current
    val docked = touch && !style.floating
    val radius = if (touch) (LocalDeviceStyle.current?.corners ?: 12).dp else 16.dp
    val shape = if (docked) RectangleShape else RoundedCornerShape(radius)
    val surfaceModifier = when {
        !touch -> Modifier
        docked -> Modifier.ownHorizontalDrag().dockedBarPanel(MaterialTheme.colorScheme.surfaceContainerHigh, style)
        else -> Modifier.ownHorizontalDrag().phonePanel(MaterialTheme.colorScheme.surfaceContainerHigh, shape)
    }
    Surface(modifier = surfaceModifier,
        color = if (touch) Color.Transparent else panel,
        shape = shape) {
        Box {
            Column {
                Row(Modifier.padding(when {
                    docked -> PaddingValues(start = 8.dp, top = 2.dp, end = 4.dp, bottom = 2.dp)
                    touch -> PaddingValues(start = 10.dp, top = 7.dp, end = 5.dp, bottom = 7.dp)
                    else -> PaddingValues(4.dp)
                })
                    .playerSwipe(PlayerPane.Mini, touch) { expand() }.trackSwipe(library, touch),
                    verticalAlignment = Alignment.CenterVertically) {
                    Surface(onClick = expand, color = if (focused) lime else Color.Transparent,
                        shape = if (docked) RectangleShape else RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)
                            .playerReturnFocus(PlayerOrigin.Mini)
                            .onFocusChanged { focused = it.isFocused }
                            .semantics { onClick(label = language[InterfaceLabel.ExpandPlayer], action = null) }) {
                        Row(Modifier.heightIn(min = if (docked) 44.dp else 48.dp).padding(start = if (touch) 0.dp else 6.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            if (layout.artwork) {
                                Cover(account, track, Modifier.size(if (docked) 40.dp else if (touch) 46.dp else 42.dp), library.downloads)
                                Spacer(Modifier.width(if (docked) 10.dp else if (touch) 12.dp else 8.dp))
                            }
                            Column(Modifier.weight(1f)) {
                                Text(track.title, color = if (focused) ink else lettering, fontWeight = FontWeight.Bold,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (subtitle.isNotBlank()) Text(subtitle, color = if (focused) ink else if (touch) lettering else muted,
                                    maxLines = 1, fontSize = 13.sp, lineHeight = if (docked) 16.sp else if (touch) 20.sp else 24.sp, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    Shortcut(layout.before, library, queue, focus, touch)
                    val (label, icon) = when {
                        radio == RadioStatus.Finding -> language[InterfaceLabel.StopAutoplay] to Transport.Stop
                        library.playbackFailed && !reconnecting -> language[InterfaceLabel.Retry] to Transport.Retry
                        playing || reconnecting -> language[InterfaceLabel.Pause] to Transport.Pause
                        else -> language[InterfaceLabel.Play] to Transport.Play
                    }
                    MiniKey(label, icon, touch, click = library::toggle)
                    Shortcut(layout.after, library, queue, focus, touch)
                }
                if (!touch && layout.progress && foreground) MiniProgress(library, track, playing, touch, docked)
            }
            if (touch && layout.progress && foreground) {
                Box(Modifier.align(Alignment.BottomCenter)) {
                    MiniProgress(library, track, playing, touch, docked)
                }
            }
        }
    }
}

@Composable
private fun MiniProgress(library: LibraryPlayer, track: Track, playing: Boolean, touch: Boolean, docked: Boolean) {
    val player = library.player
    var fraction by remember(track) { mutableFloatStateOf(0f) }
    var elapsed by remember(track) { mutableStateOf("") }
    LaunchedEffect(player, track, playing) {
        val timeline = TimelineOptions()
        while (true) {
            val length = library.duration
            val position = player.currentPosition.coerceAtLeast(0L)
            fraction = if (length > 0) (position.toFloat() / length).coerceIn(0f, 1f) else 0f
            elapsed = if (length > 0) timeline.stamp(position, length) else ""
            delay(if (playing) 400 else 1000)
        }
    }
    if (!touch) {
        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().height(3.dp),
            color = lime, trackColor = muted.copy(alpha = 0.2f))
    } else if (elapsed.isNotEmpty()) {
        val barShape = if (docked) RectangleShape else RoundedCornerShape(1.dp)
        Box(Modifier.then(if (docked) Modifier else Modifier.padding(horizontal = 9.dp)).fillMaxWidth().height(2.dp)
            .background(MaterialTheme.colorScheme.outlineVariant, barShape)
            .progressSemantics(fraction).semantics {
                contentDescription = "Track progress"
                stateDescription = elapsed
            }) {
            Box(Modifier.fillMaxHeight().fillMaxWidth(fraction).background(lime, barShape))
        }
    }
}

@Composable
private fun Shortcut(button: MiniButton, library: LibraryPlayer, queue: () -> Unit, focus: FocusRequester, touch: Boolean) {
    val language = LocalLanguage.current.active
    when (button) {
        MiniButton.None -> Unit
        MiniButton.Queue -> MiniKey(language[InterfaceLabel.Queue], Transport.Queue, touch, Modifier.focusRequester(focus), click = queue)
        MiniButton.Next -> MiniKey(language[InterfaceLabel.NextTrack], Transport.Next, touch,
            enabled = !touch || canSkipForward(library), click = library::next)
        MiniButton.Previous -> MiniKey(language[InterfaceLabel.PreviousTrack], Transport.Previous, touch, click = library::previous)
    }
}

@Composable
internal fun canSkipForward(library: LibraryPlayer): Boolean {
    if (library.preview.status.collectAsState().value != null ||
        library.listeningAlong.collectAsState().value != null) return true
    val station by library.stationStatus.collectAsState()
    val count = library.upcoming.collectAsState().value.count
    val repeat = repeatMode(library.player)
    val paging = library.hasMoreSongs.collectAsState().value && library.canPageForward
    val autoplay by library.preferences.autoplay.collectAsState()
    val occurrence by library.occurrence.collectAsState()
    val index = remember(occurrence, count) { library.player.currentMediaItemIndex }
    return index < count - 1 || paging || repeat == androidx.media3.common.Player.REPEAT_MODE_ALL ||
        (autoplay && library.canAutoplayNext) || (station != null && library.canRequestStationNext)
}

@Composable
private fun MiniKey(label: String, icon: Transport, touch: Boolean, modifier: Modifier = Modifier,
                    enabled: Boolean = true, click: () -> Unit) {
    if (!touch) {
        TransportKey(label, icon, modifier, click = click)
        return
    }
    val asset = when (icon) {
        Transport.Play -> R.drawable.oh_play
        Transport.Pause -> R.drawable.oh_pause
        Transport.Next -> R.drawable.oh_skip_forward
        Transport.Previous -> R.drawable.oh_skip_back
        Transport.Queue -> R.drawable.oh_list_music
        Transport.Retry -> R.drawable.oh_refresh_cw
        else -> null
    }
    IconButton(onClick = click, enabled = enabled,
        modifier = modifier.size(48.dp).semantics { contentDescription = label }) {
        val tint = if (enabled) lettering else lettering.copy(alpha = .55f)
        if (asset != null) Icon(painterResource(asset), null, Modifier.size(24.dp), tint = tint)
        else TransportGlyph(icon, tint, Modifier.size(24.dp), primary = false)
    }
}
