package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import app.otohari.core.FeedbackField
import app.otohari.core.InterfaceLabel
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import app.otohari.core.SavedTrack

@Composable
internal fun LibraryOfflineFilter(saved: Boolean, change: (Boolean) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        AlbumIcon(LocalLanguage.current.active[InterfaceLabel.SavedLibraryFilters], R.drawable.oh_filter, raised = false, active = saved) { open = true }
        ListeningMenu(open, { open = false }) {
            DropdownMenuItem(text = { Text(LocalLanguage.current.active[InterfaceLabel.SavedShowOffline]) },
                trailingIcon = { ListeningSwitch(checked = saved, onCheckedChange = null) },
                onClick = { open = false; change(!saved) })
        }
    }
}

@Composable
internal fun OfflineLibraryNotice(clear: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(LocalLanguage.current.active[InterfaceLabel.SavedOfflineOnly], Modifier.weight(1f), color = muted)
        TextButton(onClick = clear) {
            Icon(painterResource(R.drawable.oh_x), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(LocalLanguage.current.active[InterfaceLabel.SavedShowAll])
        }
    }
}

internal enum class OfflineShelf(val label: String, val empty: String) {
    Saved("Saved downloads", "Choose Save offline on a library song or selection to keep it here."),
    Automatic("Automatic downloads", "Choose a collection in Download tools to keep songs here automatically."),
    Cache("Playback cache", "Enable playback caching to keep completed streams here.");

    fun summary(count: Int): String {
        val songs = if (count == 1) "1 song" else "$count songs"
        return when (this) {
            Saved -> "$songs saved by you"
            Automatic -> "$songs saved from your collections"
            Cache -> "$songs kept temporarily after playback"
        }
    }

    fun includes(song: SavedTrack): Boolean = when {
        song.automatic -> this == Automatic
        song.cached -> this == Cache
        else -> this == Saved
    }
}

@Composable
internal fun OfflineSongFilter(value: FeedbackField?, select: (FeedbackField?) -> Unit) {
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        val choices = listOf(null to "All", FeedbackField.Favorite to "Favorites", FeedbackField.Rating to "Rated")
        choices.forEachIndexed { index, (field, label) ->
            SegmentedButton(selected = field == value, onClick = { select(field) },
                shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                colors = phoneSegmentColors(),
                icon = {}) { Text(label) }
        }
    }
}

@Composable
private fun OfflineShelfChoice(item: OfflineShelf, selected: Boolean, modifier: Modifier, choose: (OfflineShelf) -> Unit) {
    Surface(modifier, shape = RoundedCornerShape(12.dp), color = if (selected) actionFill else panel,
        contentColor = if (selected) actionInk else lettering) {
        Box(Modifier.selectable(selected, role = Role.Tab) { choose(item) }
            .heightIn(min = 48.dp).padding(horizontal = 6.dp, vertical = 9.dp), contentAlignment = Alignment.Center) {
            Text(item.label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun PhoneOfflineHeader(shelf: OfflineShelf, count: Int, choose: (OfflineShelf) -> Unit,
                                query: String, filter: (String) -> Unit, tools: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PageTitle(false, "Offline music") }
            PhoneIcon("Download tools", R.drawable.oh_sliders_horizontal, tools)
        }
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            if (maxWidth.value / androidx.compose.ui.platform.LocalDensity.current.fontScale < 276) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (item in OfflineShelf.entries) OfflineShelfChoice(item, item == shelf, Modifier.fillMaxWidth(), choose)
                }
            } else {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (item in OfflineShelf.entries) OfflineShelfChoice(item, item == shelf,
                        Modifier.weight(1f).fillMaxHeight(), choose)
                }
            }
        }
        Text(shelf.summary(count), style = MaterialTheme.typography.bodyMedium, color = muted)
        OutlinedTextField(query, filter, Modifier.fillMaxWidth(), singleLine = true,
            leadingIcon = { Icon(painterResource(R.drawable.oh_search), null, Modifier.size(20.dp)) },
            label = { Text("Filter offline songs") }, shape = RoundedCornerShape(12.dp),
            trailingIcon = if (query.isEmpty()) null else ({ PhoneIcon("Clear filter", R.drawable.oh_x) { filter("") } }))
    }
}
