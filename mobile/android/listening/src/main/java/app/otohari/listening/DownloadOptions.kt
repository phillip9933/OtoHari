package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.SavedMusic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class SourceMode(val title: String) {
    Off("Off"), Recent("Recently added songs"), Favorites("Favorite songs"),
    Playlist("DN playlist"), Multiple("Multiple collections")
}

private val DownloadPolicy.mode get() = when (sources.singleOrNull()?.kind) {
    CollectionKind.Recent -> SourceMode.Recent
    CollectionKind.Favorites -> SourceMode.Favorites
    CollectionKind.Playlist, CollectionKind.Smart -> SourceMode.Playlist
    else -> if (sources.isEmpty()) SourceMode.Off else SourceMode.Multiple
}

private val StreamQuality.label get() = if (codec == Codec.Original) "Original" else codec.name + " · " + kbps + " kbps"

@Composable
internal fun ColumnScope.DownloadOptions(store: SavedMusic, initial: DownloadPolicy, lists: List<DeviceList>, filters: List<FilteredSection>, television: Boolean, session: DroppedNeedle.Session, close: () -> Unit) {
    val status by store.status.collectAsState()
    var draft by remember { mutableStateOf(initial) }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var checking by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<EarlierDownloadRules?>(null) }
    var imported by remember { mutableStateOf<EarlierDownloadRules?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    val selected = draft.sources.associateBy { it.key }
    fun toggle(source: DownloadCollection) {
        if (selected.containsKey(source.key)) draft = draft.copy(sources = draft.sources.filterNot { it.key == source.key })
        else if (draft.sources.size < 32) draft = draft.copy(sources = draft.sources + source)
    }
    fun save() { store.update(lists, filters, draft, imported); close() }
    var mode by remember { mutableStateOf(initial.mode) }
    var choosing by remember { mutableStateOf(false) }
    val multiple = television || mode == SourceMode.Multiple
    val waiting = !television && mode == SourceMode.Playlist && draft.mode != SourceMode.Playlist
    BackHandler { close() }
    @Composable fun actions() = Row(verticalAlignment = Alignment.CenterVertically) {
        if (television) Key("Cancel", click = close)
        else TextButton(onClick = close) { Text("Cancel") }
        if (television) Text("Download settings", Modifier.weight(1f).padding(horizontal = 8.dp), color = lime)
        else Spacer(Modifier.weight(1f))
        val enabled = !status.busy && !checking && !waiting && status.index != null
        fun commit() {
            val old = status.index?.policy ?: return
            if (old.sources.any { it.key !in selected } || old.limitMiB > draft.limitMiB || old.cacheMiB > draft.cacheMiB) confirm = true
            else save()
        }
        if (!television) PrimaryButton(onClick = ::commit, enabled = enabled) { Text("Save") }
        else if (enabled) Key("Save", true, ::commit)
    }
    if (television) actions()
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = if (television) 16.dp else 0.dp)) {
        if (!television) item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsHeader(LocalLanguage.current.active[InterfaceLabel.Settings], close)
                PhoneSettingTitle(LocalLanguage.current.active.settingsLabels().downloads)
                Text("Automatic downloads", color = lime, style = MaterialTheme.typography.titleMedium)
                StoragePanel {
                    Text("Download source", color = lettering)
                    PhoneChoice("Download source", SourceMode.entries, mode, { it.title }) { next ->
                        mode = next
                        choosing = false
                        draft = when (next) {
                            SourceMode.Off -> draft.copy(sources = emptyList())
                            SourceMode.Recent -> draft.copy(sources = listOf(DownloadCollection(CollectionKind.Recent)))
                            SourceMode.Favorites -> draft.copy(sources = listOf(DownloadCollection(CollectionKind.Favorites)))
                            else -> draft
                        }
                    }
                    if (multiple) Key(if (choosing) "Hide playlists" else "Add DN playlist") { choosing = !choosing }
                    if (mode == SourceMode.Playlist || choosing) {
                        val single = draft.sources.singleOrNull()?.takeIf { draft.mode == SourceMode.Playlist }
                        if (multiple || single == null || choosing) {
                            PlaylistSource(session, store, selected.keys, multiple) { source ->
                                if (multiple) toggle(source)
                                else {
                                    draft = draft.copy(sources = listOf(source))
                                    choosing = false
                                }
                            }
                        } else Key(single.name) { choosing = true }
                    }
                    if (mode == SourceMode.Recent || mode == SourceMode.Favorites)
                        Text("Latest 25 songs", color = muted)
                }
            }
        }
        if (multiple) {
            collectionChoices(draft, filters, selected, ::toggle)
        }
        if (store.hasEarlierSettings) item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val rules = review
                when {
                    imported != null -> Text("Earlier settings in draft. Save to apply or cancel to discard.", color = lime)
                    checking -> Text("Checking earlier settings…")
                    rules != null -> {
                        val merged = rules.merged(draft)
                        Heading("Earlier downloads")
                        Text("Collections: " + rules.sources.size + " · Skipped: " + rules.skipped +
                            " · Removed songs to keep excluded: " + rules.removalCount)
                        if (merged != null) {
                            Text("After merge: " + merged.sources.size + " collections · " + merged.limitMiB +
                                " MiB · " + (if (merged.unmetered) "Unmetered only" else "Any network") +
                                (if (!merged.completeDownloads) " · Audio only"
                                 else if (merged.waveforms) " · Artwork, lyrics and waveforms" else " · Artwork and lyrics"))
                            Text("New downloads · " + merged.quality.label + ". Background refresh stays as set.", color = muted)
                            Key("Apply to draft", true) { imported = rules; draft = merged; mode = merged.mode; review = null }
                        } else Text("Remove collections below to fit the 32 collection limit.")
                        Key("Dismiss") { review = null }
                    }
                    else -> {
                        Key("Review earlier settings") {
                            checking = true
                            notice = null
                            scope.launch {
                                try {
                                    review = store.earlierRules(filters)
                                    if (review == null) notice = "No earlier settings for this listener."
                                } catch (e: CancellationException) { throw e }
                                catch (_: Exception) { notice = "Couldn’t verify settings. Check your connection and download access." }
                                finally { checking = false }
                            }
                        }
                        notice?.let { Text(it, color = muted) }
                    }
                }
            }
        }
        item { DownloadGroup("Quality and extras", television) {
            QualityProfile("Download quality", draft.quality, television) { draft = draft.copy(quality = it) }
            Text("Applies to new manual and automatic downloads. Existing files stay as saved. If DN can’t convert a track, the original may use more space.", color = muted)
            Heading("Included with downloads")
            DraftOption("Save artwork and lyrics", draft.completeDownloads) { draft = draft.copy(completeDownloads = it) }
            if (draft.completeDownloads) {
                DraftOption("Prepare waveforms", draft.waveforms) { draft = draft.copy(waveforms = it) }
                Text("Preparing waveforms uses extra battery and makes them faster to display offline.", color = muted)
            }
        } }
        item { DownloadGroup("Playback cache", television) {
            if (television) Heading("Playback cache")
            DraftOption("Keep completed streams", draft.cachePlayback) { draft = draft.copy(cachePlayback = it) }
            Text("If your account allows downloads, save songs at streaming quality. Older cached songs make room for new ones. Turning this off keeps existing copies.", color = muted)
            Heading("Playback cache limit")
            AudioBudget(draft.cacheMiB) { draft = draft.copy(cacheMiB = it) }
        } }
        item { DownloadGroup("Upcoming songs", television) {
            if (television) Heading("Upcoming songs")
            Text("Save the next songs in your queue at streaming quality to play through connection drops. They share the playback cache limit. Wi-Fi includes Ethernet.", color = muted)
            AheadOptions("Wi-Fi", draft.aheadWifi) { draft = draft.copy(aheadWifi = it) }
            AheadOptions("Cellular", draft.aheadCellular) { draft = draft.copy(aheadCellular = it) }
        } }
        item { DownloadGroup("Network and automatic downloads", television) {
            if (television) Heading("Automatic downloads")
            DraftOption("Unmetered networks only", draft.unmetered) { draft = draft.copy(unmetered = it) }
            Text("Applies to completed streams and automatic downloads.", color = muted)
            Text("Checks about every six hours while open. Manual downloads stay separate.", color = muted)
            DraftOption("Refresh in background", draft.background) { draft = draft.copy(background = it) }
            Text("Android chooses when to refresh selected collections. Offline mode pauses updates.", color = muted)
            Heading("Automatic audio limit")
            AudioBudget(draft.limitMiB) { draft = draft.copy(limitMiB = it) }
        } }
        if (!television) item { StoragePanel { DownloadNotificationSettings() } }
    }
    if (!television) actions()
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Update downloads?") },
        text = { Text("Changing collections or reducing a limit can remove automatic or cached copies. Manual downloads stay on this phone.") },
        confirmButton = { Key("Save") { confirm = false; save() } },
        dismissButton = { Key("Cancel") { confirm = false } })
}

@Composable
private fun DownloadGroup(title: String, television: Boolean, content: @Composable () -> Unit) {
    if (television) {
        content()
        return
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    StoragePanel {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
            .clickable(role = Role.Button) { expanded = !expanded },
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Icon(painterResource(R.drawable.oh_chevron_down), null,
                Modifier.size(18.dp).rotate(if (expanded) 180f else 0f), tint = muted)
        }
        if (expanded) {
            HorizontalDivider()
            content()
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.collectionChoices(
    draft: DownloadPolicy, filters: List<FilteredSection>, selected: Map<String, DownloadCollection>,
    toggle: (DownloadCollection) -> Unit
) {
    item { Heading("Library") }
    items(listOf(DownloadCollection(CollectionKind.Recent), DownloadCollection(CollectionKind.Favorites))) { item ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(item.name); Text("Latest 25 songs", color = muted) }
            DraftCheck(checked = item.key in selected, enabled = item.key in selected || selected.size < 32,
                onCheckedChange = { toggle(item) })
        }
    }
    if (filters.isNotEmpty()) item {
        Heading("Filtered sections")
        Text("Downloads follow your saved filters. Narrow album or artist filters to 100 matches or fewer.", color = muted)
    }
    items(filters.filter { selected[DownloadCollection.from(it).key]?.importedFilter == null }, key = { it.key }) { section ->
        val source = DownloadCollection.from(section)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(section.name); Text(section.kind.name, color = muted) }
            DraftCheck(checked = source.key in selected, enabled = source.key in selected || selected.size < 32,
                onCheckedChange = { toggle(source) })
        }
    }
    item {
        Heading("Collections")
        Text("Open an album, artist or playlist and choose Keep offline to add it here.", color = muted)
        if (selected.size == 32) Text("32 collections selected. Remove one to add another.", color = lime)
    }
    items(draft.sources.filterNot { source -> source.top || source.kind == CollectionKind.Filter && source.importedFilter == null && filters.any { it.id == source.id } }, key = { it.key }) { source ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(source.name)
                Text(when {
                    source.importedFilter != null -> "Imported filter · fixed rules"
                    source.kind == CollectionKind.Filter -> "Section unavailable · saved files kept"
                    else -> source.kind.label
                }, color = muted)
            }
            Key("Remove") { toggle(source) }
        }
    }
}

@Composable
private fun PlaylistSource(session: DroppedNeedle.Session, store: SavedMusic, selected: Set<String>,
                           multiple: Boolean, choose: (DownloadCollection) -> Unit) {
    var retry by remember { mutableIntStateOf(0) }
    var rows by remember(session, retry) { mutableStateOf<List<DownloadCollection>?>(null) }
    var failed by remember(session, retry) { mutableStateOf(false) }
    LaunchedEffect(session, retry) {
        if (session.offlineOnly || !store.online) failed = true
        else try {
            rows = session.playlists().mapNotNull { DownloadCollection.from(it) }
                .distinctBy { it.key }.sortedBy { it.name.lowercase() }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
    }
    val available = rows
    when {
        failed -> {
            Text("Couldn’t load playlists. Check your connection.", color = muted)
            Key("Retry") { retry++ }
        }
        available == null -> Text("Loading playlists…", color = muted)
        available.isEmpty() -> Text("No playlists available.", color = muted)
        else -> {
            var open by remember { mutableStateOf(false) }
            Box {
                Key("Choose playlist") { open = true }
                ListeningMenu(open, { open = false }) {
                    for (source in available) DropdownMenuItem(
                        text = { Text(source.name) },
                        enabled = !multiple || selected.size < 32 && source.key !in selected,
                        onClick = { open = false; choose(source) })
                }
            }
        }
    }
}

@Composable
internal fun AheadOptions(name: String, value: ReadAhead, change: (ReadAhead) -> Unit) {
    @Composable fun choice(label: String, selected: Int, values: List<Int>, text: (Int) -> String, set: (Int) -> Unit) {
        var expanded by remember { mutableStateOf(false) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$name $label", Modifier.weight(1f))
            Box {
                Key(text(selected)) { expanded = true }
                ListeningMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    values.forEach { number ->
                        DropdownMenuItem(text = { Text(text(number)) }, onClick = { expanded = false; set(number) })
                    }
                }
            }
        }
    }
    choice("tracks ahead", value.count, ReadAhead.counts, { if (it == 0) "Off" else it.toString() }) {
        change(value.copy(count = it))
    }
    if (value.count > 0) {
        choice("speed limit", value.rateKiBps, ReadAhead.rates, { if (it == 0) "Unlimited" else "$it KiB/s" }) {
            change(value.copy(rateKiBps = it))
        }
        if (name == "Cellular") Text("Uses mobile data even when Unmetered networks only is on.", color = muted)
    }
}

@Composable
private fun DraftOption(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    if (LocalTelevision.current) return DownloadToggle(label, checked, change = change)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        DraftCheck(checked, null)
    }
}

@Composable
internal fun DownloadToggle(label: String, value: Boolean, enabled: Boolean = true, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(value, enabled = enabled, role = Role.Switch, onValueChange = change).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        ListeningSwitch(checked = value, enabled = enabled, onCheckedChange = null)
    }
}

@Composable
private fun AudioBudget(selected: Int, change: (Int) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DownloadPolicy.limits.forEach { value ->
            Key(if (value < 1024) "$value MiB" else (value / 1024).toString() + " GiB", selected == value) {
                change(value)
            }
        }
    }
}

@Composable
internal fun CollectionAction(policy: DownloadPolicy, collection: DownloadCollection, menu: Boolean = false,
                              dropdown: (() -> Unit)? = null,
                              edit: (DownloadPolicy) -> Unit) {
    val added = policy.sources.any { it.key == collection.key }
    val manage = added || policy.sources.size >= 32
    val label = if (manage) "Manage automatic downloads" else "Keep offline"
    val open = { edit(if (manage) policy else policy.copy(sources = policy.sources + collection)) }
    if (dropdown != null) DropdownMenuItem(text = { Text(label) }, onClick = { dropdown(); open() })
    else if (menu) MenuAction(false, if (manage) R.drawable.oh_sliders_horizontal else R.drawable.oh_refresh_cw,
        label, active = added, click = open)
    else Key(label, added, open)
}

@Composable
internal fun DownloadCollections(store: SavedMusic, lists: List<DeviceList>, filters: List<FilteredSection>, television: Boolean, edit: (DownloadPolicy) -> Unit, play: (List<Track>) -> Unit) {
    val status by store.status.collectAsState()
    val index = status.index ?: return
    val unavailable by store.scheduleUnavailable.collectAsState()
    if (unavailable) Text("Background refresh unavailable. Collections still update while open.", color = muted)
    val local = remember(status.songs) { status.songs.associate { it.track.id to it.track } }
    if (!status.busy) {
        val canUpdate = index.policy.sources.isNotEmpty() || status.songs.any { it.automatic }
        if (television) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Key("Download settings") { edit(index.policy) }
            if (canUpdate) Key("Update now") { store.update(lists, filters) }
        } else {
            MenuAction(false, R.drawable.oh_sliders_horizontal, "Download settings") { edit(index.policy) }
            if (canUpdate && !store.offlineOnly) MenuAction(false, R.drawable.oh_refresh_cw, "Update now") { store.update(lists, filters) }
        }
    }
    val cached = remember(status.songs) { status.songs.filter { it.cached } }
    if (cached.isNotEmpty()) {
        var clear by remember { mutableStateOf(false) }
        val size = android.text.format.Formatter.formatFileSize(androidx.compose.ui.platform.LocalContext.current, cached.sumOf { it.bytes })
        Text("Playback cache · ${cached.size} songs · $size", color = muted)
        if (!status.busy) MenuAction(television, R.drawable.oh_trash, "Clear playback cache") { clear = true }
        if (clear) AlertDialog(onDismissRequest = { clear = false },
            title = { Text("Clear cached songs?") },
            text = { Text("Manual and automatic downloads will stay on this phone, along with songs in use or waiting to sync edits.") },
            confirmButton = { Key("Clear") { clear = false; store.clearPlaybackCache() } },
            dismissButton = { Key("Cancel") { clear = false } })
    }
    if (index.policy.sources.isNotEmpty()) {
        val size = status.songs.sumOf { if (it.automatic) it.bytes else 0L } / 1048576
        Text("Automatic · $size of " + index.policy.limitMiB + " MiB", color = muted)
        for (source in index.policy.sources) {
            val ids = index.members[source.key].orEmpty()
            val songs = remember(local, ids) { ids.mapNotNull(local::get) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(source.name)
                    Text("${songs.size} of ${ids.size} available", color = muted)
                }
                if (songs.isNotEmpty()) Key("Play") { play(songs) }
            }
        }
        if (television) Heading("All downloads")
    }
}
