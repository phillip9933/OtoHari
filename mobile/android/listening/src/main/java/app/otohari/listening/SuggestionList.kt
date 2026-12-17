package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

// A guest cannot modify the host's queue or audition clips over a Jam.
@Composable
internal fun LibraryPlayer.allowsSuggestions(): Boolean {
    val station by stationStatus.collectAsState()
    val guest by listeningAlong.collectAsState()
    return station == null && guest == null
}

@Composable
internal fun ColumnScope.SuggestionList(account: DroppedNeedle.Session, library: LibraryPlayer, queue: List<Track>,
                                        television: Boolean, expired: () -> Unit, close: () -> Unit) {
    val language = LocalLanguage.current.active
    val origin = library.queueID
    val forcedOffline by library.preferences.offlineOnly.collectAsState()
    val online = !account.offlineOnly && !forcedOffline && library.downloads?.online != false
    val status by library.radioStatus.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    var suggestions by remember(account, origin, revision, online) { mutableStateOf<QueueSuggestions?>(null) }
    var error by remember(account, origin, revision, online) { mutableStateOf(false) }
    var receipt by remember(account, origin, revision, online) { mutableStateOf("") }
    val scroll = remember(account, origin, revision, online) { LazyListState() }
    var selected by remember(account, origin, revision, online) { mutableStateOf<Pair<String, Int>?>(null) }
    val active = library.allowsSuggestions() && queue.isNotEmpty() && library.current != null
    BackHandler(onBack = close)
    LaunchedEffect(account, origin, revision, active, online) {
        if (!active) { close(); return@LaunchedEffect }
        if (!online) return@LaunchedEffect
        try {
            val songs = account.autoplay(library.queue)
            ensureActive()
            if (origin == library.queueID) suggestions = QueueSuggestions(songs)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { ensureActive(); error = true }
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (television) Key(language[InterfaceLabel.Back], click = close)
        else PhoneIcon(language[InterfaceLabel.Back], R.drawable.oh_chevron_left, close)
        Text(if (television) language[InterfaceLabel.QueueSuggestions] else language[InterfaceLabel.SimilarTracks], color = lime, modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        when {
            !online || error -> Key(language[InterfaceLabel.Retry]) { revision++ }
            suggestions != null && television -> Key(language[InterfaceLabel.Refresh]) { revision++ }
            suggestions != null -> PhoneIcon(language[InterfaceLabel.RefreshSuggestions], R.drawable.oh_refresh_cw) { revision++ }
        }
    }
    if (online && !error && !suggestions?.tracks.isNullOrEmpty()) {
        Text(language[InterfaceLabel.SuggestionHint], modifier = Modifier.padding(vertical = 12.dp), color = muted)
    }
    if (receipt.isNotEmpty()) Text(receipt, color = lime, maxLines = 2, overflow = TextOverflow.Ellipsis)
    val available = remember(queue, suggestions) { suggestions?.available(queue) }
    // Removing the selected row must leave the remote on a reachable action.
    val returnIndex = selected?.takeUnless { (id, _) -> available?.any { it.id == id } == true }?.second ?: -1
    LaunchedEffect(available, returnIndex) {
        if (returnIndex >= 0 && !available.isNullOrEmpty()) {
            val target = minOf(returnIndex, available.lastIndex)
            if (scroll.layoutInfo.visibleItemsInfo.none { it.index == target }) scroll.scrollToItem(target)
        }
    }
    when {
        !online -> Text(language[InterfaceLabel.SuggestionsOffline], color = muted)
        error -> Text(language[InterfaceLabel.AutoplayFailed])
        available == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        status == RadioStatus.Finding -> Text(language[InterfaceLabel.AddingSuggestions])
        available.isEmpty() -> {
            Text(language[InterfaceLabel.SuggestionsEmpty], color = muted)
            if (television && returnIndex >= 0) {
                val back = remember { FocusRequester() }
                Button(onClick = close, modifier = Modifier.focusRequester(back)) { Text(language[InterfaceLabel.Close]) }
                LaunchedEffect(Unit) { withFrameNanos { }; back.requestFocus() }
            }
        }
        else -> LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            itemsIndexed(available, key = { _, song -> song.id }) { index, song ->
                val requester = remember { FocusRequester() }
                if (index == minOf(returnIndex, available.lastIndex)) LaunchedEffect(song.id) {
                    withFrameNanos { }
                    requester.requestFocus()
                    selected = null
                }
                var focused by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(if (television) 16.dp else 6.dp)) {
                    Surface(onClick = {
                        receipt = if (library.enqueueSuggestion(origin, song)) {
                            if (television) selected = song.id to index
                            language[InterfaceLabel.AddedToUpNext] + " · " + song.title
                        } else language[InterfaceLabel.RefreshChangedQueue]
                    }, modifier = Modifier.weight(1f).focusRequester(requester).onFocusChanged { focused = it.isFocused }
                        .semantics { contentDescription = language[InterfaceLabel.AddToUpNext] + " · " + song.title + " · " + song.artist },
                        color = if (focused) lime else panel, contentColor = if (focused) ink else lettering,
                        shape = MaterialTheme.shapes.medium) {
                        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Cover(account, song, Modifier.size(if (television) 60.dp else 48.dp), library.downloads)
                            Column(Modifier.weight(1f)) {
                                Text(song.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(song.artist, song.album).filter { it.isNotBlank() }.joinToString(" · "),
                                    color = if (focused) ink else muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_list_plus), contentDescription = null)
                        }
                    }
                    Box(Modifier.width(if (television) 154.dp else 48.dp)) {
                        SampleButton(account.suggestionPreview(song), library, television, expired, headphones = true)
                    }
                }
            }
        }
    }
}
