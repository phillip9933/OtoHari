package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalFocusManager
import app.otohari.core.AppLanguage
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
            LibraryMenuToggle(InterfaceLabel.SavedShowOffline, saved) {
                open = false
                change(it)
            }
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

internal enum class OfflineShelf(
    val label: InterfaceLabel, val field: InterfaceLabel, val summary: InterfaceLabel, val empty: InterfaceLabel
) {
    Saved(InterfaceLabel.OfflineManual, InterfaceLabel.OfflineFilterManual, InterfaceLabel.OfflineManualCount, InterfaceLabel.OfflineManualHint),
    Automatic(InterfaceLabel.OfflineAuto, InterfaceLabel.OfflineFilterAuto, InterfaceLabel.OfflineAutoCount, InterfaceLabel.OfflineAutoHint),
    Cache(InterfaceLabel.SignalCache, InterfaceLabel.OfflineFilterCache, InterfaceLabel.OfflineCacheCount, InterfaceLabel.OfflineCacheHint);

    fun summary(language: AppLanguage, count: Int): String {
        val songs = language[if (count == 1) InterfaceLabel.OfflineOne else InterfaceLabel.OfflineMany]
            .replace("{n}", count.toString())
        return language[summary].replace("{songs}", songs)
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
        val language = LocalLanguage.current.active
        val choices = listOf(null to language[InterfaceLabel.SavedAll], FeedbackField.Favorite to language[InterfaceLabel.SavedFavorites],
            FeedbackField.Rating to language[InterfaceLabel.OfflineRated])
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
            Text(LocalLanguage.current.active[item.label], style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun PhoneOfflineHeader(shelf: OfflineShelf, count: Int, choose: (OfflineShelf) -> Unit,
                                query: String, filter: (String) -> Unit, tools: () -> Unit) {
    val language = LocalLanguage.current.active
    val focus = LocalFocusManager.current
    Column(verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(top = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PageTitle(false, language[InterfaceLabel.SavedOffline]) }
            PhoneIcon(language[InterfaceLabel.OfflineTools], R.drawable.oh_sliders_horizontal) {
                focus.clearFocus()
                tools()
            }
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
        Text(shelf.summary(language, count), style = MaterialTheme.typography.bodyMedium, color = muted)
        OutlinedTextField(query, filter, Modifier.fillMaxWidth(), singleLine = true,
            leadingIcon = { Icon(painterResource(R.drawable.oh_search), null, Modifier.size(20.dp)) },
            label = { Text(language[shelf.field]) }, shape = RoundedCornerShape(12.dp),
            trailingIcon = if (query.isEmpty()) null else ({ AlbumIcon(language[InterfaceLabel.OfflineFilterClear], R.drawable.oh_x, raised = false) { filter("") } }))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneDownloadTools(frame: LibraryFrame) {
    val state = frame.state
    val store = state.store ?: return
    val offline = frame.offline ?: return
    val language = LocalLanguage.current.active
    val size = remember(offline.songs) { storageSize(offline.songs.sumOf { it.bytes }) }
    fun close() { frame.downloadTools = false }
    ModalBottomSheet(onDismissRequest = ::close, containerColor = panel, contentColor = lettering,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(language[InterfaceLabel.OfflineTools], Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
            AlbumIcon(language[InterfaceLabel.Close], R.drawable.oh_x, raised = false, click = ::close)
        }
        Column(Modifier.weight(1f, fill = false).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(language[InterfaceLabel.OfflineSpace].replace("{size}", size), color = muted,
                style = MaterialTheme.typography.bodyMedium)
            MenuAction(false, R.drawable.oh_search, language[InterfaceLabel.OfflineSearchAll]) {
                close()
                state.openFiles(frame.localQuery)
            }
            if (offline.busy) TransferStatus(store, offline)
            offline.message?.let { Text(it, color = muted) }
            DownloadCollections(store, state.layout.smart, state.home.filters, false,
                edit = { close(); state.downloadDraft = it },
                play = { close(); state.library.play(it, 0) })
            DownloadMaintenance(store, offline, false)
        }
    }
}
