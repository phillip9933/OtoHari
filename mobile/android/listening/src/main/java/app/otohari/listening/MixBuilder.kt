package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.home.HomeModel
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.*
import java.util.UUID

internal enum class MixSource { Library, Downloads }

@Composable
internal fun ColumnScope.MixBuilder(account: DroppedNeedle.Session, library: LibraryPlayer, home: HomeModel,
                                    television: Boolean, expired: () -> Unit, open: (Pin) -> Unit,
                                    source: MixSource = MixSource.Library, close: () -> Unit) {
    val downloadedOnly = account.offlineOnly || source == MixSource.Downloads
    val language = LocalLanguage.current.active
    val offline = library.downloads?.status?.collectAsState()?.value?.songs
    val available = remember(offline) { DownloadedMixIndex(offline.orEmpty().associate { it.track.id to it.track }) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var id by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(MixMode.Artists) }
    var seeds by remember { mutableStateOf(emptyList<MixSeed>()) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<MixResults?>(null) }
    var remove by remember { mutableStateOf<LibraryMix?>(null) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }
    val busy = pending != null

    fun back() {
        pending?.cancel()
        pending = null
        message = ""
        if (id != null) id = null else close()
    }
    fun edit(mix: LibraryMix?) {
        id = mix?.id ?: if (television) UUID.randomUUID().toString() else null
        name = mix?.title.orEmpty()
        mode = mix?.mode ?: MixMode.Artists
        seeds = mix?.seeds.orEmpty()
        query = ""
        results = null
        message = ""
    }
    fun request(failure: String, action: suspend CoroutineScope.() -> Unit) {
        if (pending != null) return
        if (!television) focus.clearFocus()
        message = ""
        pending = scope.launch(start = CoroutineStart.LAZY) {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { ensureActive(); expired() }
            catch (_: Exception) { ensureActive(); message = failure }
            finally { if (pending == coroutineContext.job) pending = null }
        }
        pending?.start()
    }
    fun find(after: String? = null) {
        if (query.isBlank()) return
        request("Couldn’t search the library. Try again.") {
            val page = account.mixSeeds(mode, query, after)
            ensureActive()
            val prior = if (after == null) emptyList() else results?.seeds.orEmpty()
            results = MixResults((prior + page.seeds).distinctBy { it.id }, page.next)
        }
    }
    fun play(mix: LibraryMix) {
        if (pending != null) return
        val requestID = library.requestPlay()
        request("Couldn’t build this mix. Try again.") {
            val songs = account.buildMix(mix)
            ensureActive()
            if (!library.acceptPlay(requestID)) return@request
            if (songs.isEmpty()) { message = "No playable songs found."; return@request }
            if (mix in home.layout.mixes) home.rememberArt(emptyList(), mix.pin, songs)
            if (library.downloads != null) home.rememberMix(mix, songs)
            library.play(songs, 0)
            close()
        }
    }
    if (television) BackHandler(onBack = ::back)
    remove?.let { mix ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Remove " + mix.title + "?") },
            text = { Text("This removes the mix and its Home pin from this device.") },
            confirmButton = { Key("Remove") { home.removeMix(mix); remove = null } },
            dismissButton = { Key("Cancel") { remove = null } })
    }
    @Composable
    fun phone() {
        var selected by remember { mutableStateOf<String?>(null) }
        val detail = home.layout.mixes.firstOrNull { it.id == selected }
        fun leave() {
            when {
                id != null -> { selected = id; edit(null) }
                detail != null -> selected = null
                else -> { back(); return }
            }
            pending?.cancel()
            pending = null
            message = ""
        }
        BackHandler(onBack = ::leave)
        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp), verticalAlignment = Alignment.CenterVertically) {
            AlbumIcon("Back", R.drawable.oh_chevron_left, raised = false, click = ::leave)
            MixHeading(language[InterfaceLabel.SavedMixBuilder])
            if (busy) CircularProgressIndicator(Modifier.padding(start = 12.dp).size(20.dp))
        }
        if (message.isNotEmpty()) Text(message, color = warning)
        if (!home.canEdit) Text("Reconnect to your profile to save mixes.", color = muted)
        else if (!home.canSaveMixes) Text("Couldn’t read saved mixes. They’re still on this device.", color = muted)
        if (detail != null) {
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CollectionCover(account, home.gallery.art(detail.pin.key).parts, Modifier.size(56.dp),
                        cacheOnly = library.downloads.takeIf { downloadedOnly })
                    Column {
                        MixHeading(detail.title)
                        Text(detail.seeds.joinToString(" · ") { it.title }, color = muted)
                    }
                }
                val local = remember(available, detail) { available.songs(detail) }
                if (downloadedOnly && local.isEmpty()) Text(language[InterfaceLabel.SavedNoMatches], color = muted)
                if (!busy) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!downloadedOnly) MixAction("Play mix", R.drawable.oh_play, primary = true) { play(detail) }
                    if (local.isNotEmpty()) {
                        MixAction(language[InterfaceLabel.MixPlayDownloaded].replace("{n}", local.size.toString()),
                            if (downloadedOnly) R.drawable.oh_play else R.drawable.oh_download, primary = downloadedOnly) {
                            library.play(local, 0)
                            close()
                        }
                    }
                    PinButton(detail.pin, home) { label, click -> MixAction(label, R.drawable.oh_pin, click = click) }
                    if (!downloadedOnly) MixAction("View songs", R.drawable.oh_list_music) { open(detail.pin) }
                }
                if (!busy) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MixAction("Edit mix", R.drawable.oh_pencil) { edit(detail); selected = null }
                    MixAction("Delete mix", R.drawable.oh_x) { remove = detail }
                }
                TextButton(onClick = ::leave) { Text("Back to mixes") }
            }
            return
        }

        var after by remember(id, query, mode) { mutableStateOf<String?>(null) }
        var searching by remember { mutableStateOf(false) }
        var attempts by remember { mutableIntStateOf(0) }
        val canSearch = !downloadedOnly && seeds.size < 8
        LaunchedEffect(account, id, mode, query, after, attempts, canSearch) {
            searching = false
            if (!canSearch || query.isBlank()) return@LaunchedEffect
            val cursor = after
            if (cursor == null) delay(220)
            searching = true
            try {
                val page = account.mixSeeds(mode, query, cursor)
                ensureActive()
                val prior = if (cursor == null) emptyList() else results?.seeds.orEmpty()
                results = MixResults((prior + page.seeds).distinctBy { it.id }, page.next)
            } catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { ensureActive(); expired() }
            catch (_: Exception) { ensureActive(); message = "Couldn’t search the library. Try again." }
            finally { if (isActive) searching = false }
        }
        var naming by remember(id) { mutableStateOf(false) }
        fun draft(title: String = name.ifBlank { "My mix" }) =
            LibraryMix(title, mode, seeds, id ?: UUID.randomUUID().toString())
        if (naming) {
            var input by remember { mutableStateOf(name) }
            val title = input.trim()
            val valid = title.length in 1..120 && home.canSaveMixes && seeds.isNotEmpty() && !busy
            AlertDialog(onDismissRequest = { naming = false }, title = { Text("Save mix") },
                text = {
                    OutlinedTextField(input, { input = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        label = { Text("Mix name") }, isError = title.length > 120,
                        supportingText = { Text(if (title.length > 120) "Use up to 120 characters." else "Saved on this device.") })
                },
                confirmButton = {
                    PrimaryButton(enabled = valid, onClick = {
                        val mix = draft(title)
                        home.saveMix(mix)
                        naming = false
                        if (home.canSaveMixes && home.layout.mixes.any { it.id == mix.id && it.title == mix.title &&
                                it.mode == mix.mode && it.seeds == mix.seeds }) {
                            selected = mix.id
                            edit(null)
                        } else message = "Couldn’t save this mix."
                    }) { Text("Save") }
                },
                dismissButton = { TextButton(onClick = { naming = false }) { Text("Cancel") } })
        }
        key(id) {
            LazyColumn(Modifier.weight(1f).imePadding(), verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(vertical = 12.dp)) {
                if (id != null) item { MixHeading("Edit " + name) }
                if (seeds.isEmpty() && !downloadedOnly) {
                    item {
                        Text("Choose up to eight artists or albums from your library.", color = muted)
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                            MixMode.entries.forEachIndexed { index, choice ->
                                SegmentedButton(selected = mode == choice, enabled = !busy,
                                    shape = SegmentedButtonDefaults.itemShape(index, MixMode.entries.size),
                                    colors = phoneSegmentColors(), onClick = {
                                        if (mode != choice) { mode = choice; results = null; query = ""; message = "" }
                                    }) { Text(choice.name) }
                            }
                        }
                    }
                } else if (seeds.isNotEmpty()) item { Text(mode.name + " · " + seeds.size + "/8", color = muted) }
                items(seeds, key = { "selected-" + it.id }) { seed ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(seed.label(mode), Modifier.weight(1f))
                        if (!busy) AlbumIcon("Remove " + seed.title, R.drawable.oh_x, raised = false) { seeds = seeds - seed }
                    }
                }
                if (seeds.isNotEmpty()) item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!downloadedOnly) PrimaryButton(enabled = !busy, onClick = { play(draft()) }) {
                            Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Play mix")
                        }
                        if (home.canSaveMixes) {
                            val save = { focus.clearFocus(); naming = true }
                            if (downloadedOnly) PrimaryButton(enabled = !busy, onClick = save) { Text("Save mix") }
                            else SecondaryButton(enabled = !busy, onClick = save) { Text("Save mix") }
                        }
                    }
                }
                if (downloadedOnly) item { Text("Connect to DroppedNeedle to find more music.", color = muted) }
                else if (canSearch) {
                    item {
                        MixField("Find " + mode.name.lowercase(), query, !busy, { query = it; results = null; message = "" }) {
                            focus.clearFocus()
                            if (!searching && results == null) { message = ""; attempts++ }
                        }
                    }
                    results?.let { page ->
                        items(page.seeds, key = { "result-" + it.id }) { seed ->
                            val added = seeds.any { it.id == seed.id }
                            TextButton(enabled = !busy && !added, onClick = {
                                focus.clearFocus()
                                seeds = seeds + seed
                                query = ""
                                results = null
                            },
                                modifier = Modifier.fillMaxWidth().semantics { contentDescription = (if (added) "Added " else "Add ") + seed.label(mode) },
                                contentPadding = PaddingValues(horizontal = 2.dp)) {
                                Icon(painterResource(if (added) R.drawable.oh_check else R.drawable.oh_plus), null, Modifier.size(18.dp))
                                Text(seed.label(mode), Modifier.weight(1f).padding(start = 10.dp), color = if (added) muted else lettering)
                            }
                        }
                        if (page.seeds.isEmpty() && !searching) item { Text("No MusicBrainz-linked matches in your library.", color = muted) }
                        page.next?.let { next -> if (!searching) item {
                            TextButton(enabled = !busy, onClick = { message = ""; after = next; attempts++ }) { Text("More results") }
                        } }
                    }
                    if (searching) item { Text("Searching…", color = muted) }
                }
                if (id == null && query.isBlank() && home.layout.mixes.isNotEmpty()) {
                    item { MixHeading(language[InterfaceLabel.HomeMixes]) }
                    items(home.layout.mixes, key = { "saved-" + it.id }) { mix ->
                        TextButton(onClick = { message = ""; selected = mix.id }, enabled = !busy,
                            modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 2.dp)) {
                            Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(18.dp))
                            Text(mix.title, Modifier.weight(1f).padding(start = 10.dp), color = lettering)
                        }
                    }
                }
            }
        }
    }
    if (!television) return phone()
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key(if (id == null) "Back" else "Cancel", click = ::back)
        if (busy) CircularProgressIndicator(Modifier.size(32.dp))
        else if (id == null) Key("New mix") { edit(null) }
        else if (seeds.isNotEmpty()) {
            val mix = LibraryMix(name.trim().takeIf { it.length in 1..120 } ?: "My mix", mode, seeds, checkNotNull(id))
            Key("Play mix") { play(mix) }
            if (home.canSaveMixes && name.trim().length in 1..120) Key("Save") {
                home.saveMix(mix)
                back()
            }
        }
    }
    if (message.isNotEmpty()) Text(message)
    if (!home.canEdit) Text("Reconnect to your profile to save mixes.")
    else if (!home.canSaveMixes) Text("Couldn’t read saved mixes. They’re still on this device.")
    key(id) {
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item {
                Text("Mix Builder", color = lime, style = MaterialTheme.typography.titleLarge)
                Text("Pick up to eight artists or albums. DroppedNeedle builds a fresh mix from songs in your library.")
            }
            if (id == null) {
                item { Text("Saved on this device", color = lime) }
                if (home.layout.mixes.isEmpty()) item { Text("No saved mixes yet.") }
                items(home.layout.mixes, key = { it.id }) { mix ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CollectionCover(account, home.gallery.art(mix.pin.key).parts, Modifier.size(56.dp))
                        Column {
                            Text(mix.title, style = MaterialTheme.typography.titleMedium)
                            Text(mix.seeds.joinToString(" · ") { it.title }, maxLines = 2)
                        }
                    }
                    if (!busy) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Key("Play") { play(mix) }
                        Key("View songs") { open(mix.pin) }
                        val local = remember(available, mix) { available.songs(mix) }
                        if (local.isNotEmpty()) Key(LocalLanguage.current.active[InterfaceLabel.MixPlayDownloaded].replace("{n}", local.size.toString())) { library.play(local, 0); close() }
                        Key("Edit") { edit(mix) }
                        PinButton(mix.pin, home) { label, click -> Key(label, click = click) }
                        Key("Remove") { remove = mix }
                    }
                }
            } else {
                item {
                    OutlinedTextField(name, { name = it }, enabled = !busy, singleLine = true,
                        label = { Text("Name to save on this device") }, modifier = Modifier.fillMaxWidth(),
                        isError = name.trim().length > 120)
                    if (name.trim().length > 120) Text("Use up to 120 characters.")
                    if (seeds.isEmpty() && !busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MixMode.entries.forEach { choice ->
                            Key(choice.name, mode == choice) {
                                if (mode != choice) { mode = choice; results = null; query = ""; message = "" }
                            }
                        }
                    } else Text(mode.name + " · " + seeds.size + "/8", color = lime)
                }
                items(seeds, key = { "selected-" + it.id }) { seed ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(seed.label(mode), Modifier.weight(1f))
                        if (!busy) Key("Remove") { seeds = seeds - seed }
                    }
                }
                if (seeds.size < 8) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(query, { query = it; results = null; message = "" },
                                label = { Text("Search " + mode.name.lowercase()) }, singleLine = true,
                                modifier = Modifier.weight(1f), enabled = !busy,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { find() }))
                            if (query.isNotBlank() && !busy) Key("Search") { find() }
                        }
                    }
                    results?.let { page ->
                        if (page.seeds.isEmpty()) item { Text("No eligible matches on this page.") }
                        items(page.seeds, key = { it.id }) { seed ->
                            val added = seeds.any { it.id == seed.id }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(seed.label(mode), Modifier.weight(1f))
                                if (added) Text("Added", color = lime)
                                else if (!busy) Key("Add") { seeds = seeds + seed }
                            }
                        }
                        page.next?.let { next -> if (!busy) item { Key("Load more") { find(next) } } }
                    }
                }
            }
        }
    }
}

private fun MixSeed.label(mode: MixMode) = if (mode == MixMode.Albums && artist.isNotBlank()) "$title · $artist" else title

@Composable
private fun MixHeading(title: String) {
    Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, fontSize = 18.sp)
}

@Composable
private fun MixField(label: String, value: String, enabled: Boolean, change: (String) -> Unit, submit: (() -> Unit)? = null) {
    Text(label, Modifier.padding(bottom = 4.dp))
    val shape = RoundedCornerShape(12.dp)
    BasicTextField(value, change, enabled = enabled, singleLine = true,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = lettering), cursorBrush = SolidColor(lime),
        keyboardOptions = KeyboardOptions(imeAction = if (submit == null) ImeAction.Next else ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { submit?.invoke() })) { field ->
        Box(Modifier.fillMaxWidth().heightIn(min = 49.dp).phonePanel(panel, shape)
            .border(1.dp, muted.copy(alpha = .5f), shape).padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.CenterStart) { field() }
    }
}

@Composable
private fun MixAction(label: String, icon: Int? = null, primary: Boolean = false, enabled: Boolean = true, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val background = if (primary) actionFill else colors.surfaceContainerHigh
    val foreground = if (primary) actionInk else lettering
    Button(onClick = click, enabled = enabled, shape = RoundedCornerShape(12.dp), modifier = Modifier.heightIn(min = 46.dp),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        colors = ButtonDefaults.buttonColors(background, foreground, background.copy(alpha = .5f), foreground.copy(alpha = .5f))) {
        icon?.let {
            Icon(painterResource(it), null, Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(label, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
    }
}
