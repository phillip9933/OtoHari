package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.*

@Composable
internal fun ColumnScope.PlaylistDiscovery(account: DroppedNeedle.Session, television: Boolean, last: String?,
                                           choices: List<PlaylistSeed>?, loaded: (List<PlaylistSeed>) -> Unit,
                                           expired: () -> Unit, select: (String, DiscoverGuide) -> Unit, close: () -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    var refreshing by remember(retry) { mutableStateOf(choices == null || retry > 0) }
    var pending by remember { mutableStateOf<PlaylistSeed?>(null) }
    var error by remember(retry) { mutableStateOf("") }
    BackHandler(onBack = close)
    LaunchedEffect(retry) {
        if (!refreshing) return@LaunchedEffect
        try {
            val result = account.playlistSeeds()
            ensureActive()
            loaded(result)
        }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { error = "Couldn’t load playlists." }
        finally { if (isActive) refreshing = false }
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
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Back", click = close)
            Text("For a playlist", Modifier.weight(1f), color = lime)
            if (pending == null && !refreshing) Key("Refresh") { retry++ }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = close)
            Text("For a playlist", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (pending == null && !refreshing) PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { retry++ }
        }
    }
    Text("Choose a playlist you own. Suggestions won’t change it.", color = muted, style = MaterialTheme.typography.bodyMedium)
    if (error.isNotEmpty()) Text(error, color = muted)
    if (pending != null || refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
    val rows = choices ?: return
    if (rows.isEmpty()) { Text("No playlists of your own yet.", color = muted); return }
    val target = rows.indexOfFirst { it.id == last }.coerceAtLeast(0)
    val scroll = rememberLazyListState(target)
    var restore by remember(rows) { mutableStateOf(television) }
    LazyColumn(Modifier.weight(1f), state = scroll,
        verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 10.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
        itemsIndexed(rows, key = { _, seed -> seed.id }) { index, seed ->
            val focus = remember { FocusRequester() }
            if (restore && index == target) LaunchedEffect(rows) {
                withFrameNanos { }
                focus.requestFocus()
                restore = false
            }
            if (television) {
                Row {
                    MusicRow(seed.title, if (seed == pending) "Finding suggestions…" else seed.category, seed == pending,
                        Modifier.focusRequester(focus)) {
                        if (!refreshing && pending == null) { error = ""; pending = seed }
                    }
                }
            } else {
                val active = seed == pending
                Surface(onClick = { if (!refreshing && pending == null) { error = ""; pending = seed } },
                    modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, if (active) lime.copy(alpha = .55f) else MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(20.dp), tint = lime)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(seed.title, color = if (active) lime else lettering, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val sub = if (active) "Finding suggestions…" else seed.category
                            if (sub.isNotBlank()) Text(sub, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                    }
                }
            }
        }
    }
}
