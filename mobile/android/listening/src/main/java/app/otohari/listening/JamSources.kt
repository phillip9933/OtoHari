package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*

internal enum class JamSource(val title: String, val icon: Int) {
    Playlist("Playlist", R.drawable.oh_list_music),
    Saved("Saved queue", R.drawable.oh_list_video)
}

private fun songCount(count: Int) = if (count == 1) "1 song" else "$count songs"

private fun startReview(name: String, queue: QueueSnapshot, playlist: JamPlaylist? = null): JamReview {
    val count = queue.tracks.size - queue.index
    val summary = buildString {
        append(name).append(" · ").append(songCount(count))
        if (queue.offsetMs > 0) {
            val seconds = queue.offsetMs / 1000
            append(" · Starts at ").append(seconds / 60).append(":").append((seconds % 60).toString().padStart(2, '0'))
        }
        if (playlist != null && playlist.unavailable > 0)
            append("\nSkipping ").append(playlist.unavailable).append(if (playlist.unavailable == 1) " unavailable song." else " unavailable songs.")
        if (playlist?.limited == true) append("\nOnly the first 500 playable songs fit in a Jam.")
        append("\n\nThe Jam starts paused. Your queue stays separate.")
    }
    return JamReview("Start a Jam?", summary, JamAction.Start(queue))
}

@Composable
internal fun JamSources(library: LibraryPlayer, open: (JamSource) -> Unit, choose: (JamReview) -> Unit) {
    val occurrence by library.occurrence.collectAsState()
    val order by library.upcoming.collectAsState()
    var changed by remember(occurrence, order) { mutableStateOf(false) }
    val queue = library.accountSnapshot()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Choose what to share. Your personal queue stays separate.",
            Modifier.padding(bottom = 12.dp), style = MaterialTheme.typography.bodyMedium, color = muted)
        if (queue != null) {
            DirectoryLink("Now Playing queue", R.drawable.oh_audio_lines, category = true,
                subtitle = queue.tracks[queue.index].title + " · " + songCount(queue.tracks.size - queue.index)) {
                val current = library.accountSnapshot()
                if (current != null) choose(startReview(library.queueName.value?.name ?: "Now Playing queue", current)
                    .copy(queueID = library.queueID)) else changed = true
            }
        }
        for (option in JamSource.entries) DirectoryLink(option.title, option.icon, category = true, subtitle = when (option) {
            JamSource.Playlist -> "From the first playable song"
            JamSource.Saved -> "From the saved song and position"
        }) { open(option) }
        if (queue == null || changed) Text(LocalLanguage.current.active[library.unavailableJamQueueHint()],
            Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = muted)
    }
}

private data class JamChoice(val name: String, val detail: String, val read: suspend () -> JamReview?)

@Composable
internal fun JamSourcePicker(source: JamSource, session: DroppedNeedle.Session, library: LibraryPlayer,
                             layout: HomeLayout, query: String, filter: (String) -> Unit,
                             expired: () -> Unit, back: () -> Unit, choose: (JamReview) -> Unit) {
    val store by library.savedQueues.collectAsState()
    var retry by remember { mutableIntStateOf(0) }
    var notice by remember(retry) { mutableStateOf("") }
    var reading by remember(retry) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun select(entry: JamChoice) {
        if (reading) return
        reading = true
        notice = ""
        scope.launch {
            try {
                val review = entry.read()
                ensureActive()
                if (review != null) choose(review)
                else notice = if (source == JamSource.Playlist) "This playlist has no playable library songs."
                    else "Choose a complete saved queue of 1–500 library songs."
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { notice = "Couldn’t open this selection. Try again." }
            finally { reading = false }
        }
    }
    JamSheet(if (source == JamSource.Playlist) "Choose a playlist" else "Choose a saved queue",
        "Back", back, busy = reading, refresh = if (notice.isNotEmpty()) ({ retry++ }) else null) {
        var choices by remember(source, store, retry) { mutableStateOf<List<JamChoice>?>(null) }
        LaunchedEffect(source, store, retry) {
            notice = ""
            try {
                choices = when (source) {
                    JamSource.Playlist -> {
                        val page = BrowseSource(Destination.Playlists).load(session, layout, includeSmartPlaylists = true)
                        if (page.playlistsIncomplete) notice = "Some playlists couldn’t be loaded."
                        page.picks.map { pick ->
                            val name = pick.pin.title
                            JamChoice(name, pick.shelf) {
                                val result = session.jamPlaylist(pick.pin, layout)
                                result.queue?.let { startReview(name, it, result) }
                            }
                        }
                    }
                    JamSource.Saved -> {
                        val saved = checkNotNull(store)
                        withContext(Dispatchers.IO) { saved.list() }.map { row ->
                            JamChoice(row.name, songCount(row.count)) {
                                withContext(Dispatchers.IO) {
                                    check(saved.info(row.id) == row)
                                    saved.load(row.id).takeIf { it.canShareOnDN }?.let { startReview(row.name, it) }
                                }
                            }
                        }
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { notice = "Couldn’t load this list. Try again." }
        }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val rows = choices
            if (rows == null && notice.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (notice.isNotEmpty()) Text(notice, color = muted)
            if (rows != null) {
                if (rows.size > 6 || query.isNotEmpty()) OutlinedTextField(query, filter, Modifier.fillMaxWidth(),
                    singleLine = true, shape = RoundedCornerShape(12.dp),
                    label = { Text(if (source == JamSource.Playlist) "Search playlists" else "Search saved queues") },
                    leadingIcon = { Icon(painterResource(R.drawable.oh_search), null, Modifier.size(20.dp)) },
                    trailingIcon = if (query.isEmpty()) null else ({ PhoneIcon("Clear search", R.drawable.oh_x) { filter("") } }))
                val shown = remember(rows, query) { rows.filter { it.name.contains(query.trim(), true) } }
                if (rows.isEmpty() && notice.isEmpty()) Text(if (source == JamSource.Playlist) "No playlists yet." else "No saved queues on this device.")
                else if (shown.isEmpty() && query.isNotEmpty()) Text("No matches.")
                LazyColumn {
                    items(shown) { row -> DirectoryLink(row.name, source.icon, category = true, subtitle = row.detail) { select(row) } }
                }
            }
        }
    }
}
