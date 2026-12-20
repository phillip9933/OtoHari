package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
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
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key("Back", click = close)
            Text("Wanted", Modifier.weight(1f), color = lime)
            Key("Refresh") { refresh++ }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = close)
            Text("Wanted", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = lettering)
            PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { refresh++ }
        }
    }
    if (notice.isNotEmpty()) {
        if (television) Text(notice, color = muted)
        else Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(12.dp), color = lime.copy(alpha = 0.14f)) {
            Text(notice, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = lime, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (failed) Text("Couldn’t refresh watches. Check your connection or server version.", color = muted)
    val list = result
    if (list == null) {
        if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    LazyColumn(Modifier.weight(1f), state = scroll,
        verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
        contentPadding = PaddingValues(top = if (television) 0.dp else 6.dp, bottom = LocalDockInset.current)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(if (list.admin) "All listeners’ watches" else "Watches",
                    style = if (television) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                    fontWeight = if (television) FontWeight.Normal else FontWeight.SemiBold, color = lime)
                if (list.watches.isEmpty()) Text("No watches yet.", color = muted)
            }
        }
        items(list.watches, key = { "watch:" + it.id }) { WantedItem(it, account, player, television, expired, confirm) }
        if (list.canClear) item {
            val clear = {
                val scope = if (list.admin) "for everyone on this server" else "for your account"
                confirm(Decision("Clear finished watches", "Remove stopped and found watches $scope? Active checks will continue.") {
                    account.clearFinishedWatches(list)
                })
            }
            if (television) Key("Clear finished watches", click = clear)
            else SecondaryButton(onClick = clear, modifier = Modifier.fillMaxWidth()) { Text("Clear finished watches") }
        }
        if (list.retries.isNotEmpty()) {
            item {
                Text("Scheduled retries", Modifier.padding(top = if (television) 10.dp else 8.dp, bottom = if (television) 10.dp else 0.dp),
                    style = if (television) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                    fontWeight = if (television) FontWeight.Normal else FontWeight.SemiBold, color = lime)
            }
            items(list.retries, key = { "retry:" + it.id }) { WantedItem(it, account, player, television, expired, confirm) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WantedItem(row: WantedRow, account: DroppedNeedle.Session, player: LibraryPlayer, television: Boolean,
                       expired: () -> Unit, confirm: (Decision) -> Unit) {
    val actions = row.actions
    val album = remember(row) { row.album }
    if (television) {
        RequestRow(false) {
            Text(row.title, style = MaterialTheme.typography.titleMedium)
            Text(row.detail, color = muted)
            Text(row.status, color = lime)
            row.due?.let { Text("Next " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(Date(it * 1000)), color = muted) }
            LazyRow(Modifier.ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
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
    } else {
        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lettering)
                if (row.detail.isNotEmpty()) Text(row.detail, style = MaterialTheme.typography.bodyMedium, color = muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(row.status, Modifier.background(lime.copy(alpha = 0.14f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                        style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium, color = lime)
                    row.due?.let {
                        Text("Next " + DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                            .format(Date(it * 1000)), style = MaterialTheme.typography.bodySmall, color = muted)
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    CatalogDetails(account, player, album, false, expired)
                    if (album.artist.isNotBlank()) SampleButton(album, player, false, expired)
                    for (action in actions) {
                        SecondaryButton(onClick = {
                            confirm(Decision(action.label, row.title + "\n" + row.detail + "\n\n" + action.effect) {
                                account.changeWatch(row, action)
                            })
                        }) { Text(action.label) }
                    }
                }
            }
        }
    }
}
