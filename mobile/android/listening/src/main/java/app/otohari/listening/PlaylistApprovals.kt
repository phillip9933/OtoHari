package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

private val PlaylistApproval.kindLabel get() = when {
    tracks -> "Songs"
    items.any { it.partialAdd } -> "Additions"
    else -> "Albums"
}
private val PlaylistApproval.reviewLabel get() = "Review " + kindLabel.lowercase()
private val ApprovalItem.credit get() = listOfNotNull(artist, albumTitle, songs?.let {
    when {
        !partialAdd -> "Songs $it"
        it == 1 -> "1 song only"
        else -> "$it songs only"
    }
}).joinToString(" · ")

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
    val television = LocalTelevision.current
    val card = selected
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key("Back") { back() }
            Text(card?.title ?: "Playlist and library approvals", Modifier.weight(1f), color = lime, maxLines = 2)
            if (card == null) Key("Refresh") { refresh++ }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text(card?.title ?: "Playlist and library approvals", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold, color = lettering, maxLines = 2)
            if (card == null) PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { refresh++ }
        }
    }
    if (notice.isNotEmpty()) {
        if (television) Text(notice, color = muted)
        else Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(12.dp), color = lime.copy(alpha = 0.14f)) {
            Text(notice, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = lime, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (failed) Text("Couldn’t load approvals. Check your account or server version.", color = muted)
    else if (cards == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (card == null) {
        if (cards?.isEmpty() == true) Text("No playlists or library additions awaiting approval.", color = muted)
        LazyColumn(Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
            contentPadding = PaddingValues(top = if (television) 0.dp else 6.dp, bottom = LocalDockInset.current)) {
            items(cards.orEmpty(), key = { it.id }) { row ->
                if (television) {
                    RequestRow(false) {
                        Text(row.title, style = MaterialTheme.typography.titleMedium)
                        Text("Requested by " + row.requester + " · ${row.kindLabel} " + row.items.size, color = muted)
                        Key(row.reviewLabel) { selected = row }
                    }
                    HorizontalDivider()
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lettering)
                            Text("Requested by " + row.requester + " · ${row.kindLabel} " + row.items.size, style = MaterialTheme.typography.bodyMedium, color = muted)
                            SecondaryButton(onClick = { selected = row }) { Text(row.reviewLabel) }
                        }
                    }
                }
            }
        }
    } else {
        val count = card.items.size - excluded.size
        Text("Requested by " + card.requester + " · Unselected ${card.kindLabel.lowercase()} will be declined.",
            Modifier.padding(bottom = if (television) 0.dp else 8.dp), color = muted)
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp)) {
            items(card.items, key = { it.id }) { item ->
                val include = item.id !in excluded
                val toggle = { excluded = if (include) excluded + item.id else excluded - item.id }
                if (television) {
                    RequestRow(false) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        Text(item.credit, color = muted)
                        Key(if (include) "✓ Included" else "Excluded", include, toggle)
                    }
                    HorizontalDivider()
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                        color = if (include) lime.copy(alpha = 0.12f) else panel,
                        border = BorderStroke(1.dp, if (include) lime else MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().toggleable(include, role = Role.Checkbox, onValueChange = { toggle() })
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            DraftCheck(include, onCheckedChange = null)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(item.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lettering)
                                Text(item.credit, style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                            Text(if (include) "✓ Included" else "Excluded", style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium, color = if (include) lime else muted)
                        }
                    }
                }
            }
        }
        val toggleAll = { excluded = if (count == 0) emptySet() else card.items.map { it.id }.toSet() }
        val label = if (count == 0) "Decline all" else "Approve $count"
        val decide = {
            val approved = card.items.map { it.id }.toSet() - excluded
            val summary = card.title + " · " + card.requester + " · ${card.kindLabel}\n\nApprove $count and decline " + excluded.size + "?"
            confirm(Decision(label, summary) { account.decidePlaylist(card, approved) })
        }
        if (television) {
            Row(Modifier.padding(bottom = LocalDockInset.current), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Key(if (count == 0) "Select all" else "Select none", click = toggleAll)
                Key(label, count > 0, click = decide)
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 8.dp + LocalDockInset.current),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton(onClick = toggleAll, modifier = Modifier.weight(1f)) {
                    Text(if (count == 0) "Select all" else "Select none")
                }
                PrimaryButton(onClick = decide, modifier = Modifier.weight(1f)) { Text(label) }
            }
        }
    }
}
