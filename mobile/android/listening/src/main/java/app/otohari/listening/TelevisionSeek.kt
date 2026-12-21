package app.otohari.listening

import android.view.KeyEvent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import app.otohari.playback.LibraryPlayer
import app.otohari.core.PlayerTile
import app.otohari.core.SeekPreview
import app.otohari.core.SeekStyle

@Composable
internal fun RowScope.TelevisionSeek(library: LibraryPlayer, progress: Float, elapsed: String, style: SeekStyle,
                                     buffered: Float, peaks: PlaybackWaveform, animate: Boolean, tile: PlayerTile? = null) {
    val player = library.player
    val token by library.occurrence.collectAsState()
    var focused by remember { mutableStateOf(false) }
    var preview by remember(library, token) { mutableStateOf<SeekPreview?>(null) }
    Surface(onClick = {
        val length = library.duration
        if (library.seekable && length in 1..604800000L)
            preview = SeekPreview(player.currentPosition, length)
    }, shape = RoundedCornerShape(9.dp), color = if (focused) lime else panel,
        modifier = Modifier.weight(1f).heightIn(min = 40.dp).onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "Seek, " + elapsed.ifEmpty { clockText(player.currentPosition) } }) {
        if (tile?.rotary == true) DialFace(tile, progress, elapsed, Modifier.padding(4.dp))
        else Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Seek", color = if (focused) ink else lime)
            Rail(style, progress, buffered, peaks, animate && preview == null,
                Modifier.weight(1f).padding(start = 10.dp), if (focused) ink else lime, tile = tile)
        }
    }
    val state = preview ?: return
    val origin = token
    var target by remember(state) { mutableLongStateOf(state.initial) }
    val requester = remember { FocusRequester() }
    DisposableEffect(player, state) {
        val listener = object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) { preview = null }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) preview = null
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }

    Dialog(onDismissRequest = { preview = null }) {
        Surface(shape = RoundedCornerShape(20.dp), color = ink) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Choose a position", style = MaterialTheme.typography.titleLarge, color = lime)
                Text(clockText(target) + " / " + clockText(state.length))
                Rail(style, target.toFloat() / state.length, buffered, peaks, false, Modifier.fillMaxWidth(), tile = tile)
                Text("← / →  5 seconds     ↓ / ↑  30 seconds", color = muted)
                Button(onClick = {
                    if (preview === state && library.occurrence.value == origin)
                        state.commit(target, library.duration)?.let(library::seekPosition)
                    preview = null
                }, modifier = Modifier.focusRequester(requester).onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    val forward = when (key.keyCode) {
                        KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP -> true
                        KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN -> false
                        else -> return@onPreviewKeyEvent false
                    }
                    if (key.action == KeyEvent.ACTION_DOWN)
                        target = state.move(target, forward, key.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                            key.keyCode == KeyEvent.KEYCODE_DPAD_DOWN)
                    true
                }, colors = ButtonDefaults.buttonColors(lime, ink)) {
                    Text("Select to seek")
                }
                Text("Back to cancel", color = muted)
            }
        }
        LaunchedEffect(state) { requester.requestFocus() }
    }
}
