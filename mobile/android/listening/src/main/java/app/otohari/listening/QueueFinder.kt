package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.InterfaceLabel
import app.otohari.playback.LibraryPlayer
import app.otohari.core.QueueHit
import app.otohari.core.Track
import app.otohari.core.searchQueue
import kotlinx.coroutines.delay

@Composable
internal fun QueueFinder(tracks: List<Track>, index: Int, saved: Boolean = false, windowStart: Int = 0,
                         television: Boolean = false, hasMore: Boolean = false, refill: LibraryPlayer.Refill? = null, loadMore: (() -> Unit)? = null,
                         close: () -> Unit, select: (QueueHit) -> Unit) {
    val language = LocalLanguage.current.active
    val partial = hasMore || windowStart > 0
    val input = remember { FocusRequester() }
    var pageRequested by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var hits by remember(tracks, query, windowStart) { mutableStateOf<List<QueueHit>?>(null) }
    LaunchedEffect(tracks, query, windowStart) {
        if (query.isNotBlank()) {
            delay(150)
            hits = searchQueue(tracks, query, windowStart)
        }
    }
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.safeDrawingPadding().imePadding().padding(12.dp)
            .widthIn(max = 600.dp).heightIn(max = 720.dp).fillMaxSize(),
            shape = MaterialTheme.shapes.extraLarge, color = ink) {
            // Keep the remote on an actionable control when the last page removes its button.
            if (television) {
                LaunchedEffect(Unit) {
                    withFrameNanos { }
                    input.requestFocus()
                }
                LaunchedEffect(hasMore) {
                    if (hasMore || !pageRequested) return@LaunchedEffect
                    withFrameNanos { }
                    input.requestFocus()
                    pageRequested = false
                }
            }
            val keyboard = LocalSoftwareKeyboardController.current
            val paged = partial && tracks.isNotEmpty()
            val pageControls: @Composable () -> Unit = {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(language[InterfaceLabel.QueueLoaded] + " · #" + (windowStart + 1) + "–" + (windowStart + tracks.size),
                        Modifier.align(Alignment.CenterVertically), color = muted)
                    if (hasMore && loadMore != null) {
                        val label = when (refill) {
                            LibraryPlayer.Refill.Loading -> InterfaceLabel.LoadingSongs
                            LibraryPlayer.Refill.Retry -> InterfaceLabel.RetryLoadingSongs
                            null -> InterfaceLabel.LoadMoreSongs
                        }
                        Key(language[label]) {
                            if (refill != LibraryPlayer.Refill.Loading) {
                                pageRequested = true
                                loadMore()
                            }
                        }
                    }
                }
            }
            val title = language[InterfaceLabel.FindInQueue]
            BoxWithConstraints(Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { paneTitle = title }) {
                // The keyboard can shrink a landscape dialog to just a few lines.
                // Keep the same field and focus while the close button moves beside it.
                val compact = !television && maxHeight < 360.dp
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!compact) Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, color = lime, modifier = Modifier.weight(1f),
                            style = if (this@BoxWithConstraints.maxWidth < 300.dp) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge)
                        if (television) Key(language[InterfaceLabel.Close], click = close)
                        else SubpageCircleButton(language[InterfaceLabel.Close], R.drawable.oh_x, raised = false, click = close)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(query, { if (it.length <= 160) query = it }, singleLine = true,
                            label = { Text(language[InterfaceLabel.QueuePrompt], maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            keyboardOptions = if (television) KeyboardOptions.Default else KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                            trailingIcon = if (query.isEmpty()) null else ({
                                TextButton(onClick = { query = "" }) { Text(language[InterfaceLabel.Clear]) }
                            }), modifier = Modifier.weight(1f).focusRequester(input)
                                .onFocusChanged { if (it.isFocused) pageRequested = false }
                                .remoteSearchNavigation(television))
                        if (compact) SubpageCircleButton(language[InterfaceLabel.Close], R.drawable.oh_x, raised = false, click = close)
                    }
                    if (television && paged) pageControls()
                    val results = hits
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!television && paged) item { pageControls() }
                        when {
                            query.isBlank() -> {
                                item { Text(language[if (saved) InterfaceLabel.QueueStartHint else InterfaceLabel.QueueJumpHint], color = muted) }
                                item {
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        tracks.firstOrNull()?.let { first ->
                                            Key(language[InterfaceLabel.QueueFirst]) { select(QueueHit(0, first.id, windowStart)) }
                                        }
                                        tracks.getOrNull(index)?.let { current ->
                                            Key(language[if (saved) InterfaceLabel.QueueResume else InterfaceLabel.QueuePlaying]) {
                                                select(QueueHit(index, current.id, windowStart))
                                            }
                                        }
                                        tracks.lastOrNull()?.let { last ->
                                            Key(language[InterfaceLabel.QueueLast]) { select(QueueHit(tracks.lastIndex, last.id, windowStart)) }
                                        }
                                    }
                                }
                            }
                            results == null -> item { Text(language[InterfaceLabel.QueueSearching], color = muted) }
                            results.isEmpty() -> item {
                                Text(language[if (partial) InterfaceLabel.QueueNoLoadedMatch else InterfaceLabel.QueueNoMatch], color = muted)
                            }
                            else -> items(results, key = { it.position }) { hit ->
                                val song = tracks[hit.position]
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text((windowStart + hit.position + 1).toString(), Modifier.widthIn(min = 22.dp), color = muted)
                                    MusicRow(song.title, song.artist, hit.position == index) { select(hit) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
