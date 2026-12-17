package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.*

@Composable
internal fun ColumnScope.PlaylistDiscovery(account: DroppedNeedle.Session, television: Boolean, last: String?,
                                           expired: () -> Unit, select: (String, DiscoverGuide) -> Unit, close: () -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    var choices by remember(retry) { mutableStateOf<List<PlaylistSeed>?>(null) }
    var pending by remember { mutableStateOf<PlaylistSeed?>(null) }
    var error by remember(retry) { mutableStateOf("") }
    BackHandler(onBack = close)
    LaunchedEffect(retry) {
        try { choices = account.playlistSeeds() }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { error = "Couldn’t load playlists." }
    }
    LaunchedEffect(pending) {
        val seed = pending ?: return@LaunchedEffect
        try {
            val guide = account.suggestionsFor(seed)
            ensureActive()
            select(seed.id, guide)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { error = "Suggestions unavailable for this playlist. Try again or choose another." }
        finally { if (isActive) pending = null }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key("Back", click = close)
        Text("For a playlist", Modifier.weight(1f), color = lime)
        if (pending == null && (choices != null || error.isNotEmpty())) Key("Refresh") { retry++ }
    }
    Text("Choose a playlist you own. Suggestions won’t change it.", color = muted)
    if (error.isNotEmpty()) Text(error, color = muted)
    if (pending != null || choices == null && error.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
    val rows = choices ?: return
    if (rows.isEmpty()) { Text("No playlists of your own yet."); return }
    val target = rows.indexOfFirst { it.id == last }.coerceAtLeast(0)
    val scroll = rememberLazyListState(target)
    var restore by remember(rows) { mutableStateOf(television) }
    LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(vertical = 12.dp)) {
        itemsIndexed(rows, key = { _, seed -> seed.id }) { index, seed ->
            val focus = remember { FocusRequester() }
            if (restore && index == target) LaunchedEffect(rows) {
                withFrameNanos { }
                focus.requestFocus()
                restore = false
            }
            Row {
                MusicRow(seed.title, if (seed == pending) "Finding suggestions…" else seed.category, seed == pending,
                    Modifier.focusRequester(focus)) {
                    if (pending == null) { error = ""; pending = seed }
                }
            }
        }
    }
}
