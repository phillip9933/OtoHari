package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun ColumnScope.PlaylistApprovals(
    account: DroppedNeedle.Session, expired: () -> Unit, notice: String, confirm: (Decision) -> Unit, close: () -> Unit
) {
    var refresh by remember { mutableIntStateOf(0) }
    var failed by remember(refresh) { mutableStateOf(false) }
    var cards by remember(refresh) { mutableStateOf<List<PlaylistApproval>?>(null) }
    var selected by remember { mutableStateOf<PlaylistApproval?>(null) }
    var excluded by remember(selected) { mutableStateOf(emptySet<String>()) }
    fun back() { if (selected != null) selected = null else close() }
    BackHandler { back() }
    LaunchedEffect(refresh) {
        try {
            val list = account.playlistApprovals()
            ensureActive()
            cards = list
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { ensureActive(); failed = true }
    }
    val card = selected
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Key("Back") { back() }
        Text(card?.title ?: "Playlist approvals", Modifier.weight(1f), color = lime, maxLines = 2)
        if (card == null) Key("Refresh") { refresh++ }
    }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (failed) Text("Couldn’t load playlist approvals. Check your account or server version.")
    else if (cards == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (card == null) {
        if (cards?.isEmpty() == true) Text("No playlists awaiting approval.")
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            items(cards.orEmpty(), key = { it.id }) { row ->
                RequestRow(false) {
                    Text(row.title, style = MaterialTheme.typography.titleMedium)
                    Text("Requested by " + row.requester + " · Albums " + row.albums.size, color = muted)
                    Key("Review albums") { selected = row }
                }
                HorizontalDivider()
            }
        }
    } else {
        val count = card.albums.size - excluded.size
        Text("Requested by " + card.requester + " · Unselected albums will be declined.", color = muted)
        LazyColumn(Modifier.weight(1f)) {
            items(card.albums, key = { it.id }) { album ->
                val include = album.id !in excluded
                RequestRow(false) {
                    Text(album.title, style = MaterialTheme.typography.titleMedium)
                    Text(album.artist + (album.songs?.let { " · Songs $it" } ?: ""), color = muted)
                    Key(if (include) "✓ Included" else "Excluded", include) {
                        excluded = if (include) excluded + album.id else excluded - album.id
                    }
                }
                HorizontalDivider()
            }
        }
        Row(Modifier.padding(bottom = LocalDockInset.current), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key(if (count == 0) "Select all" else "Select none") {
                excluded = if (count == 0) emptySet() else card.albums.map { it.id }.toSet()
            }
            val label = if (count == 0) "Decline all" else "Approve $count"
            Key(label, count > 0) {
                val approved = card.albums.map { it.id }.toSet() - excluded
                val summary = card.title + " · " + card.requester + "\n\nApprove $count and decline " + excluded.size + "?"
                confirm(Decision(label, summary) { account.decidePlaylist(card, approved) })
            }
        }
    }
}
