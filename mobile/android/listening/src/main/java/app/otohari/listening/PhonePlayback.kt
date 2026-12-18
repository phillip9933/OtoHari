package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer

@Composable
internal fun PhonePlaybackHeader(library: LibraryPlayer, sleep: String?, collapse: () -> Unit,
                                 timer: () -> Unit, pane: (PlayerPane) -> Unit, grid: PlayerGrid? = null) {
    Row(Modifier.fillMaxWidth().playerSwipe(PlayerPane.Playing, true, pane),
        verticalAlignment = Alignment.CenterVertically) {
        PlaybackIcon("Back to music", R.drawable.oh_chevron_down, click = collapse)
        Spacer(Modifier.weight(1f))
        if (grid?.item(PlayerField.Output) == null) SpeakerButton(library, compact = true)
        if (grid != null && grid.item(PlayerField.Queue) == null && grid.item(PlayerField.QueuePanel) == null &&
            grid.item(PlayerField.UpNext) == null) {
            PlaybackIcon(LocalLanguage.current.active[InterfaceLabel.Queue], R.drawable.oh_list_music) { pane(PlayerPane.Queue) }
        }
        if (grid?.item(PlayerField.Sleep) != null) return@Row
        if (sleep == null) PlaybackIcon("Sleep timer", R.drawable.oh_timer, click = timer)
        else TextButton(onClick = timer) {
            Icon(painterResource(R.drawable.oh_timer), "Sleep timer")
            Spacer(Modifier.width(4.dp))
            Text(sleep)
        }
    }
}

/** Additional commands for the current track's More menu. */
@Composable
internal fun PhonePlaybackExtras(library: LibraryPlayer, track: Track, close: () -> Unit) {
    if (library.seekable && library.duration > 0) {
        fun seek(delta: Long) {
            if (library.current == track && library.seekable) library.seekPosition(library.player.currentPosition + delta)
            close()
        }
        MenuAction(false, R.drawable.oh_skip_back, "Back ten seconds") { seek(-10000L) }
        MenuAction(false, R.drawable.oh_skip_forward, "Forward ten seconds") { seek(10000L) }
    }
}

@Composable
internal fun PlaybackIcon(label: String, @DrawableRes resource: Int, size: Int = 22,
                          active: Boolean? = null, enabled: Boolean = true, click: () -> Unit) {
    val lead = size > 32
    val fill = if (lead) actionFill else if (active == true) phoneRaised else androidx.compose.ui.graphics.Color.Transparent
    IconButton(onClick = click, enabled = enabled, modifier = Modifier.size(if (lead) 60.dp else 48.dp)
        .background(fill, androidx.compose.foundation.shape.CircleShape)
        .semantics { if (active != null) selected = active }) {
        Icon(painterResource(resource), label, Modifier.size(if (lead) 32.dp else size.dp),
            tint = when { !enabled -> muted.copy(alpha = .4f); lead -> actionInk; active == true -> lime; else -> lettering })
    }
}

@Composable
internal fun PhonePlaybackLayout(header: @Composable () -> Unit, overlay: Boolean, pane: (PlayerPane) -> Unit,
                                 artwork: @Composable (Modifier) -> Unit, controls: @Composable ColumnScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val scroll = rememberScrollState()
        // Let the first drag scroll oversized controls. Once at the end, the next
        // upward drag must reach the queue before verticalScroll consumes it.
        val overflow = scroll.maxValue > 0
        val controlsScroll = Modifier.verticalScroll(scroll, enabled = overflow).then(
            if (overflow) Modifier.dragPage(PlayerPane.Playing, vertical = true,
                target = { SwipeTarget.Player(PlayerPane.Queue) },
                accepts = { it == 1 && !scroll.canScrollForward && !scroll.isScrollInProgress },
                move = { pane(PlayerPane.Queue) })
            else Modifier
        )
        val controlsHeight = maxHeight * .74f
        val wide = maxWidth > maxHeight && maxWidth >= 540.dp
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            // Lyrics and the interactive decks need an unobstructed top edge.
            if (wide || !overlay) Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) { header() }
            if (wide) {
                Row(Modifier.fillMaxSize().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        artwork(Modifier.aspectRatio(1f, matchHeightConstraintsFirst = true))
                    }
                    Column(Modifier.weight(1.1f).then(controlsScroll), horizontalAlignment = Alignment.CenterHorizontally,
                        content = controls)
                }
            } else {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    artwork(Modifier.aspectRatio(1f))
                    if (overlay) Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(
                        listOf(ink.copy(alpha = .85f), Color.Transparent))).padding(12.dp, 6.dp, 12.dp, 22.dp)) {
                        header()
                    }
                }
                // The transport still scrolls with large text and short windows.
                Column(Modifier.heightIn(max = controlsHeight).padding(horizontal = 18.dp).then(controlsScroll),
                    horizontalAlignment = Alignment.CenterHorizontally, content = controls)
            }
        }
    }
}

@Composable
internal fun PhoneTransport(library: LibraryPlayer, playing: Boolean, reconnecting: Boolean, failed: Boolean, finding: Boolean) {
    val language = LocalLanguage.current.active
    val player = library.player
    val repeat = repeatMode(player)
    val order by library.upcoming.collectAsState()
    val following by library.listeningAlong.collectAsState()
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically) {
        if (following != null) Spacer(Modifier.size(48.dp)) else {
            val label = when (repeat) {
                Player.REPEAT_MODE_ONE -> InterfaceLabel.RepeatOne
                Player.REPEAT_MODE_ALL -> InterfaceLabel.RepeatAll
                else -> InterfaceLabel.RepeatOff
            }
            PlaybackIcon(language[label], if (repeat == Player.REPEAT_MODE_ONE) R.drawable.oh_repeat_1 else R.drawable.oh_repeat,
                size = 18, active = repeat != Player.REPEAT_MODE_OFF) { player.repeatMode = (repeat + 1) % 3 }
        }
        PlaybackIcon(language[InterfaceLabel.Previous], R.drawable.oh_skip_back, 28) { library.previous() }
        when {
            !reconnecting && failed -> PlaybackIcon(language[InterfaceLabel.Retry], R.drawable.oh_refresh_cw, 38, click = library::toggle)
            !reconnecting && finding -> TransportKey(language[InterfaceLabel.StopAutoplay], Transport.Stop, primary = true, click = library::toggle)
            reconnecting || playing -> PlaybackIcon(language[InterfaceLabel.Pause], R.drawable.oh_pause_filled, 40, click = library::toggle)
            else -> PlaybackIcon(language[InterfaceLabel.Play], R.drawable.oh_play_filled, 40, click = library::toggle)
        }
        PlaybackIcon(language[InterfaceLabel.Next], R.drawable.oh_skip_forward, 28,
            enabled = canSkipForward(library), click = library::next)
        PlaybackIcon(language[if (order.shuffled) InterfaceLabel.RestoreOrder else InterfaceLabel.ShuffleUpcoming],
            R.drawable.oh_shuffle, size = 18, active = order.shuffled,
            enabled = order.canToggle(player.currentMediaItemIndex), click = library::toggleShuffle)
    }
}
