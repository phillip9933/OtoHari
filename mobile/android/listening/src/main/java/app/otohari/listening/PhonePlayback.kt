package app.otohari.listening

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer

internal val PlayerTile.fadedCover: Boolean get() =
    field == PlayerField.Artwork && y == 0 && w == 30 && !backdrop && artwork.mode(playerFinish) == Visualizer.None

internal val PlayerGrid.overlayHeader: Boolean get() =
    item(PlayerField.Artwork)?.let { it.fadedCover && it.h >= 8 } == true

/** Preview and playback reserve the same space for shortcuts outside the editable grid. */
@Composable
internal fun PhoneGridFrame(grid: PlayerGrid, overlay: Boolean, openQueue: (() -> Unit)? = null,
                            header: @Composable () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            if (!overlay) header()
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                // Keep standard-sized buttons reachable in short windows.
                val minimum = when {
                    grid.item(PlayerField.Toggle)?.h != 5 -> 0.dp
                    grid.overlayHeader -> 480.dp
                    grid.item(PlayerField.QueuePanel) != null -> 320.dp
                    else -> 0.dp
                }
                if (maxHeight < minimum) {
                    val scroll = rememberScrollState()
                    // Let scrolling win until the bottom, then let a new upward drag
                    // reach Queue before the scroll container consumes it as overscroll.
                    val atEnd = remember(scroll) { derivedStateOf { !scroll.canScrollForward && !scroll.isScrollInProgress } }
                    val queueDrag = if (openQueue != null && atEnd.value) Modifier.dragPage(
                        PlayerPane.Playing, vertical = true, target = { SwipeTarget.Player(PlayerPane.Queue) },
                        accepts = { it == 1 }, move = { openQueue() }
                    ) else Modifier
                    Box(Modifier.verticalScroll(scroll).then(queueDrag)) {
                        Box(Modifier.fillMaxWidth().height(minimum)) { content() }
                    }
                } else content()
            }
        }
        if (overlay) Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(
            listOf(ink.copy(alpha = .85f), Color.Transparent))).padding(12.dp, 6.dp, 12.dp, 22.dp)) {
            header()
        }
    }
}

@Composable
internal fun PhoneGridHeader(grid: PlayerGrid, back: @Composable () -> Unit, output: @Composable () -> Unit,
                             queue: @Composable () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        back()
        Spacer(Modifier.weight(1f))
        if (!grid.immersive) {
            if (grid.item(PlayerField.Output) == null) output()
            if (grid.item(PlayerField.Queue) == null && grid.item(PlayerField.QueuePanel) == null &&
                grid.item(PlayerField.UpNext) == null) queue()
        }
    }
}

@Composable
internal fun PhonePlaybackHeader(library: LibraryPlayer, grid: PlayerGrid, collapse: () -> Unit,
                                showQueue: () -> Unit) {
    PhoneGridHeader(grid,
        back = { PlaybackIcon("Back to music", R.drawable.oh_chevron_down, click = collapse) },
        output = { SpeakerButton(library, compact = true) },
        queue = { PlaybackIcon(LocalLanguage.current.active[InterfaceLabel.Queue], R.drawable.oh_list_music, click = showQueue) })
}

/** Additional commands for the current track's More menu. */
@Composable
internal fun PhonePlaybackExtras(library: LibraryPlayer, track: Track, divider: Boolean = false, close: () -> Unit) {
    if (library.seekable && library.duration > 0) {
        fun seek(delta: Long) {
            if (library.current == track && library.seekable) library.seekPosition(library.player.currentPosition + delta)
            close()
        }
        MenuAction(false, R.drawable.oh_skip_back, "Back ten seconds") { seek(-10000L) }
        if (divider) MenuRowDivider()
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
