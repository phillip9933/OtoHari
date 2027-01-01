package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

private class HeldPrompt(val title: String, val effect: String, val names: List<String>,
                         val destructive: Boolean = false, val send: suspend () -> String)

@Composable
internal fun ColumnScope.HeldReviewScreen(account: DroppedNeedle.Session, player: LibraryPlayer, task: String?,
                                          television: Boolean, expired: () -> Unit, close: () -> Unit) {
    var review by remember { mutableStateOf<HeldReview?>(null) }
    var current by remember { mutableStateOf<HeldEntry?>(null) }
    var selected by remember { mutableStateOf(emptySet<Long>()) }
    var prompt by remember { mutableStateOf<HeldPrompt?>(null) }
    var actions by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var matching by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    var loadingMore by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var receipt by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val groups = rememberLazyListState()
    val files = key(current?.id) { rememberLazyListState() }
    fun open(entry: HeldEntry) {
        current = entry
        selected = entry.files.mapTo(hashSetOf()) { it.id }
    }
    fun back() {
        when {
            saving -> Unit
            prompt != null -> prompt = null
            checking -> checking = false
            matching -> matching = false
            actions -> actions = false
            current != null && (task == null || review?.entries?.size != 1 || review?.hasMore == true) -> current = null
            else -> close()
        }
    }
    BackHandler { back() }
    LaunchedEffect(revision) {
        failed = false
        val prior = review.takeIf { loadingMore }
        if (prior == null) {
            review = null
            actions = false
            current = null
        }
        try {
            val result = if (prior == null) account.heldReview(task) else account.moreHeld(prior)
            ensureActive()
            review = result
            if (prior == null && task != null && !result.hasMore) result.entries.singleOrNull()?.let(::open)
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { ensureActive(); failed = true }
        finally { ensureActive(); loadingMore = false }
    }

    if (saving) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Updating held files…")
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (television) 12.dp else 8.dp)) {
        if (prompt != null) {
            if (television) Key("Cancel", click = ::back)
            else AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false, click = ::back)
        } else if (television) Key("Back", click = ::back)
        else IconButton(onClick = ::back) { Icon(painterResource(R.drawable.oh_arrow_left), "Back", tint = lettering) }
        val title = prompt?.title ?: if (checking) "Check album edition" else if (matching) "Match to album" else "Held files"
        if (!television && prompt == null && !checking && !matching) Box(Modifier.weight(1f)) { PageTitle(false, title) }
        else if (!television) Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = lettering)
        else Text(title, Modifier.weight(1f), color = lime)
        if (prompt == null && !matching && !checking && !actions) {
            PageAction(television, "Refresh", R.drawable.oh_refresh_cw) { receipt = ""; loadingMore = false; revision++ }
        }
    }
    prompt?.let { pending ->
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
            contentPadding = PaddingValues(top = if (television) 0.dp else 4.dp, bottom = LocalDockInset.current)) {
            item {
                if (television) Text(pending.effect, Modifier.padding(vertical = 12.dp))
                else Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Text(pending.effect, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium, color = lettering)
                }
            }
            items(pending.names) { name ->
                if (television) RequestRow(television) { Text(name) }
                else Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Text(name, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = lettering)
                }
            }
            item {
                val submit: () -> Unit = {
                    if (!saving) {
                        saving = true
                        scope.launch {
                            try { receipt = pending.send() }
                            catch (e: CancellationException) { throw e }
                            catch (_: SessionExpired) { expired() }
                            catch (_: RequestChanged) { receipt = "Files or permissions changed. Check the latest list." }
                            catch (_: Exception) { receipt = "Couldn’t confirm the change. Check DN before trying again." }
                            finally {
                                prompt = null
                                matching = false
                                checking = false
                                saving = false
                                loadingMore = false
                                revision++
                            }
                        }
                    }
                }
                val label = "Confirm " + pending.title.lowercase()
                if (television) Key(label, click = submit)
                else if (pending.destructive) PrimaryButton(onClick = submit, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text(label) }
                else PrimaryButton(onClick = submit, modifier = Modifier.fillMaxWidth()) { Text(label) }
            }
        }
        return
    }
    if (receipt.isNotBlank()) {
        if (television) Text(receipt, color = lime)
        else Surface(Modifier.fillMaxWidth().padding(bottom = 8.dp), shape = RoundedCornerShape(12.dp), color = lime.copy(alpha = 0.14f)) {
            Text(receipt, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = lime, style = MaterialTheme.typography.bodyMedium)
        }
    }
    if (failed) Text("Couldn’t load held files. Check your connection and DN version.", color = muted)
    val page = review ?: run { if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val entry = current
    if (entry == null) {
        LazyColumn(Modifier.weight(1f), state = groups,
            verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
            contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(page.scope, style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (television) FontWeight.Normal else FontWeight.SemiBold, color = lime)
                    if (page.entries.isNotEmpty()) Text("DN paused these imports. Check why each file was held before choosing what to do.",
                        Modifier.padding(vertical = 4.dp), color = muted)
                }
            }
            if (page.entries.isEmpty() && !page.hasMore) item { Text("No held files to review.", color = muted) }
            if (page.rechecks.isNotEmpty()) item {
                val recheck = {
                    prompt = HeldPrompt("Recheck", "DN can import files it identifies in these entries.",
                        page.rechecks.map { it.title }) { account.recheckHeld(page) }
                }
                if (television) Key("Recheck fingerprints", click = recheck)
                else SecondaryButton(onClick = recheck, modifier = Modifier.fillMaxWidth()) { Text("Recheck fingerprints") }
            }
            items(page.entries, key = { it.id }) { row ->
                val count = if (row.files.size == 1) "1 file" else "${row.files.size} files"
                val meta = listOf(row.artist, row.source, row.ownerName, count).filter(String::isNotEmpty).joinToString(" · ")
                if (television) {
                    RequestRow(false) {
                        Text(row.title, style = MaterialTheme.typography.titleMedium)
                        Text(meta, color = muted)
                        row.files.firstOrNull { it.reason.isNotBlank() }?.let { Text(it.reason, style = MaterialTheme.typography.bodyMedium) }
                        row.expires?.let { Text("Expires " + DateFormat.getDateTimeInstance().format(Date(it)), color = muted) }
                        Key("Review") { open(row) }
                    }
                    HorizontalDivider()
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lettering)
                            Text(meta, style = MaterialTheme.typography.bodySmall, color = muted)
                            row.files.firstOrNull { it.reason.isNotBlank() }?.let {
                                Text(it.reason, style = MaterialTheme.typography.bodyMedium, color = lettering)
                            }
                            row.expires?.let {
                                Text("Expires " + DateFormat.getDateTimeInstance().format(Date(it)), style = MaterialTheme.typography.bodySmall, color = muted)
                            }
                            SecondaryButton(onClick = { open(row) }) { Text("Review files") }
                        }
                    }
                }
            }
            if (page.hasMore) item {
                if (loadingMore) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    val load = { loadingMore = true; revision += 1 }
                    val count = page.total?.takeIf { it > page.entries.size }?.let { " · " + page.entries.size + " / " + it }.orEmpty()
                    val label = LocalLanguage.current.active[InterfaceLabel.LoadMore] + count
                    if (television) Key(label, click = load)
                    else SecondaryButton(onClick = load, modifier = Modifier.fillMaxWidth()) { Text(label) }
                }
            }
        }
        return
    }

    fun choose(action: HeldAction, album: HeldAlbum? = null) {
        val targets = entry.eligible(selected, action)
        val names = targets.map { it.name }
        val effect = listOfNotNull(entry.title, album?.label, entry.effect(action)).joinToString("\n")
        prompt = HeldPrompt(action.label, effect, names, destructive = action == HeldAction.Discard) {
            account.applyHeld(page, entry, targets.mapTo(hashSetOf()) { it.id }, action, album)
        }
    }
    if (checking) {
        HeldEditionScreen(account, entry, television, expired) { plan, override ->
            val targets = entry.editionFiles(selected)
            val warning = if (override) " No library files match this edition." else ""
            prompt = HeldPrompt(plan.button, plan.label + "\n" + plan.summary + warning, targets.map { it.name }) {
                account.applyHeldPlan(page, plan, targets.mapTo(hashSetOf()) { it.id }, override)
            }
        }
        return
    }
    if (matching) {
        HeldMatch(account, entry, television, expired) { choose(HeldAction.Match, it) }
        return
    }
    val active = entry.state == "held"
    if (television && active && selected.isNotEmpty()) {
        Key(if (actions) "Review selection" else "Actions (" + selected.size + ")") { actions = !actions }
    }
    // The fixed file action or the list itself owns the dock inset, never both.
    val fileAction = !television && active && !actions
    if (!actions) LazyColumn(Modifier.weight(1f), state = files,
        verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
        contentPadding = PaddingValues(bottom = if (fileAction) 8.dp else LocalDockInset.current)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleLarge,
                    fontWeight = if (television) FontWeight.Normal else FontWeight.SemiBold, color = lettering)
                Text(listOf(entry.artist, entry.source, entry.ownerName, page.scope).filter(String::isNotEmpty).joinToString(" · "), color = muted)
                if (!active) Text("DN is already handling these files.", color = muted)
                else {
                    val toggleAll = { selected = if (selected.size == entry.files.size) emptySet() else entry.files.mapTo(hashSetOf()) { it.id } }
                    val label = if (selected.size == entry.files.size) "Deselect all" else "Select all"
                    if (television) Key(label, click = toggleAll)
                    else SecondaryButton(onClick = toggleAll) { Text(label) }
                }
            }
        }
        items(entry.files, key = { it.id }) { file ->
            if (television) {
                RequestRow(false) {
                    Text(file.title, style = MaterialTheme.typography.titleMedium)
                    if (file.name != file.title) Text(file.name, color = muted)
                    if (file.reason.isNotBlank()) Text(file.reason)
                    if (file.detail.isNotBlank()) Text(file.detail, color = muted)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (active) {
                            val checked = file.id in selected
                            val toggle = { selected = if (checked) selected - file.id else selected + file.id }
                            Key(if (checked) "✓ Selected" else "Select", checked, toggle)
                        }
                        SampleButton(file.sample(entry.artist), player, true, expired, headphones = false)
                    }
                }
                HorizontalDivider()
            } else {
                val checked = file.id in selected
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp),
                    color = if (active && checked) lime.copy(alpha = 0.08f) else panel,
                    border = BorderStroke(1.dp, if (active && checked) lime else MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(file.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lettering)
                        if (file.name != file.title) Text(file.name, style = MaterialTheme.typography.bodySmall, color = muted)
                        if (file.reason.isNotBlank()) Text(file.reason, style = MaterialTheme.typography.bodyMedium, color = lettering)
                        if (file.detail.isNotBlank()) Text(file.detail, style = MaterialTheme.typography.bodySmall, color = muted)
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            if (active) {
                                val toggle = { selected = if (checked) selected - file.id else selected + file.id }
                                Row(Modifier.weight(1f).semantics { contentDescription = file.title }
                                    .toggleable(checked, role = Role.Checkbox, onValueChange = { toggle() })
                                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    DraftCheck(checked, onCheckedChange = null)
                                    Text(if (checked) "Selected" else "Select", color = lettering)
                                }
                            }
                            SampleButton(file.sample(entry.artist), player, false, expired, headphones = true)
                        }
                    }
                }
            }
        }
        if (television && active && selected.isNotEmpty() && entry.files.size > 3) item {
            Key("Actions (" + selected.size + ")") { actions = true }
        }
    } else LazyColumn(Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
        contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.title, style = MaterialTheme.typography.titleLarge,
                    fontWeight = if (television) FontWeight.Normal else FontWeight.SemiBold, color = lettering)
                Text("Each action applies only to the eligible files in your selection.",
                    Modifier.padding(bottom = 4.dp), color = muted)
                val check = entry.editionFiles(selected)
                if (check.isNotEmpty()) {
                    val editionLabel = "Check album edition (${check.size})"
                    if (television) Key(editionLabel) { checking = true }
                    else SecondaryButton(onClick = { checking = true }, modifier = Modifier.fillMaxWidth()) { Text(editionLabel) }
                }
                HeldAction.entries.forEach { action ->
                    val count = entry.eligible(selected, action).size
                    if (count > 0) {
                        val label = action.label + " ($count)"
                        val pick = { if (action == HeldAction.Match) matching = true else choose(action) }
                        if (television) Key(label, click = pick)
                        else Surface(onClick = pick, modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp), color = panel,
                            border = BorderStroke(1.dp, if (action == HeldAction.Discard)
                                MaterialTheme.colorScheme.error.copy(alpha = 0.45f) else MaterialTheme.colorScheme.outlineVariant)) {
                            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(label, color = if (action == HeldAction.Discard) MaterialTheme.colorScheme.error else lime,
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                Text(entry.effect(action), color = muted, style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                }
            }
        }
    }
    if (fileAction) {
        PrimaryButton(onClick = { actions = true }, enabled = selected.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp + LocalDockInset.current).heightIn(min = 48.dp)) {
            Text(if (selected.isEmpty()) "Select files" else "Actions (" + selected.size + ")")
        }
    }
}

@Composable
private fun ColumnScope.HeldMatch(account: DroppedNeedle.Session, entry: HeldEntry, television: Boolean, expired: () -> Unit, pick: (HeldAlbum) -> Unit) {
    var term by remember { mutableStateOf(entry.title.take(256)) }
    var hits by remember { mutableStateOf(emptyList<HeldAlbum>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val runSearch = {
        if (!busy && term.isNotBlank()) {
            hits = emptyList()
            busy = true
            message = ""
            scope.launch {
                try {
                    hits = account.heldAlbums(term)
                    if (hits.isEmpty()) message = "No matching albums."
                } catch (e: CancellationException) { throw e }
                catch (_: SessionExpired) { ensureActive(); expired() }
                catch (_: Exception) { message = "Couldn’t search albums." }
                finally { busy = false }
            }
        }
    }
    if (television) {
        OutlinedTextField(term, { term = it.take(256); hits = emptyList(); message = "" }, label = { Text("Album or artist") },
            singleLine = true, enabled = !busy)
        Key("Search albums", click = runSearch)
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(term, { term = it.take(256); hits = emptyList(); message = "" },
                label = { Text("Album or artist") }, singleLine = true, enabled = !busy,
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth())
            PrimaryButton(onClick = runSearch, enabled = !busy && term.isNotBlank(), modifier = Modifier.fillMaxWidth()) {
                Text("Search albums")
            }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotBlank()) Text(message, Modifier.padding(top = 8.dp), color = muted)
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 0.dp else 10.dp),
        contentPadding = PaddingValues(top = if (television) 0.dp else 10.dp, bottom = LocalDockInset.current)) {
        items(hits, key = { it.id }) { album ->
            if (television) Key(album.label) { pick(album) }
            else Surface(onClick = { pick(album) }, modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp), color = panel,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(album.label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium, color = lettering)
                    Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                }
            }
        }
    }
}
