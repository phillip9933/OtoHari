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
import app.otohari.playback.LibraryPlayer
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

@Composable
internal fun ColumnScope.WantedScreen(
    account: DroppedNeedle.Session, player: LibraryPlayer, television: Boolean, active: Boolean, expired: () -> Unit,
    notice: String, confirm: (Decision) -> Unit, close: () -> Unit
) {
    var result by remember { mutableStateOf<WantedList?>(null) }
    var failed by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scroll = rememberLazyListState()
    val preview = player.preview.status.collectAsState()
    val sampling by remember(player) { derivedStateOf { preview.value != null } }
    BackHandler(onBack = close)
    LaunchedEffect(active, refresh, sampling) {
        if (!active || sampling) return@LaunchedEffect
        failed = false
        try {
            while (true) {
                val response = account.wanted()
                ensureActive()
                result = response
                delay(30_000)
            }
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { ensureActive(); failed = true }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Key("Back", click = close)
        Text("Wanted", Modifier.weight(1f), color = lime)
        Key("Refresh") { refresh++ }
    }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (failed) Text("Couldn’t refresh watches. Check your connection or server version.", color = muted)
    val list = result
    if (list == null) {
        if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
        item {
            Text(if (list.admin) "All listeners’ watches" else "Watches", color = lime)
            if (list.watches.isEmpty()) Text("No watches yet.")
        }
        items(list.watches, key = { "watch:" + it.id }) { WantedItem(it, account, player, television, expired, confirm) }
        if (list.canClear) item {
            Key("Clear finished watches") {
                val scope = if (list.admin) "for everyone on this server" else "for your account"
                confirm(Decision("Clear finished watches", "Remove stopped and found watches $scope? Active checks will continue.") {
                    account.clearFinishedWatches(list)
                })
            }
        }
        if (list.retries.isNotEmpty()) {
            item { Text("Scheduled retries", Modifier.padding(vertical = 10.dp), color = lime) }
            items(list.retries, key = { "retry:" + it.id }) { WantedItem(it, account, player, television, expired, confirm) }
        }
    }
}

@Composable
private fun WantedItem(row: WantedRow, account: DroppedNeedle.Session, player: LibraryPlayer, television: Boolean,
                       expired: () -> Unit, confirm: (Decision) -> Unit) {
    val actions = row.actions
    val album = remember(row) { row.album }
    RequestRow(false) {
        Text(row.title, style = MaterialTheme.typography.titleMedium)
        Text(row.detail, color = muted)
        Text(row.status, color = lime)
        row.due?.let { Text("Next " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            .format(Date(it * 1000)), color = muted) }
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            item { CatalogDetails(account, player, album, television, expired) }
            if (album.artist.isNotBlank()) item { SampleButton(album, player, television, expired) }
            items(actions) { action ->
                Key(action.label) {
                    confirm(Decision(action.label, row.title + "\n" + row.detail + "\n\n" + action.effect) {
                        account.changeWatch(row, action)
                    })
                }
            }
        }
    }
    HorizontalDivider()
}
