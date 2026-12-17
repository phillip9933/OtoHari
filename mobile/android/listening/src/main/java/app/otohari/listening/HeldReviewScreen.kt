package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
            current != null && (task == null || review?.entries?.size != 1) -> current = null
            else -> close()
        }
    }
    BackHandler { back() }
    LaunchedEffect(revision) {
        failed = false
        review = null
        actions = false
        current = null
        try {
            val result = account.heldReview(task)
            ensureActive()
            review = result
            if (task != null) result.entries.singleOrNull()?.let(::open)
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { ensureActive(); failed = true }
    }

    if (saving) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text("Updating held files…")
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (television) 12.dp else 0.dp)) {
        if (prompt != null) Key("Cancel", click = ::back)
        else if (television) Key("Back", click = ::back)
        else IconButton(onClick = ::back) { Icon(painterResource(R.drawable.oh_arrow_left), "Back", tint = lettering) }
        val title = prompt?.title ?: if (checking) "Check album edition" else if (matching) "Match to album" else "Held files"
        if (!television && prompt == null && !checking && !matching) Box(Modifier.weight(1f)) { PageTitle(false, title) }
        else Text(title, Modifier.weight(1f), color = lime)
        if (prompt == null && !matching && !checking && !actions) {
            PageAction(television, "Refresh", R.drawable.oh_refresh_cw) { receipt = ""; revision++ }
        }
    }
    prompt?.let { pending ->
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            item { Text(pending.effect, Modifier.padding(vertical = 12.dp)) }
            items(pending.names) { name -> RequestRow(television) { Text(name) } }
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
                                revision++
                            }
                        }
                    }
                }
                val label = "Confirm " + pending.title.lowercase()
                if (pending.destructive && !television) PrimaryButton(onClick = submit,
                    colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError)) { Text(label) }
                else Key(label, click = submit)
            }
        }
        return
    }
    if (receipt.isNotBlank()) Text(receipt, color = lime)
    if (failed) Text("Couldn’t load held files. Check your connection and DN version.", color = muted)
    val page = review ?: run { if (!failed) LinearProgressIndicator(Modifier.fillMaxWidth()); return }
    val entry = current
    if (entry == null) {
        LazyColumn(Modifier.weight(1f), state = groups, contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
            item {
                Text(page.scope, style = MaterialTheme.typography.titleMedium, color = lime)
                if (page.entries.isNotEmpty()) Text("DN paused these imports. Check why each file was held before choosing what to do.",
                    Modifier.padding(vertical = 8.dp), color = muted)
            }
            if (page.entries.isEmpty()) item { Text("No held files to review.") }
            if (page.rechecks.isNotEmpty()) item {
                Key("Recheck fingerprints") {
                    prompt = HeldPrompt("Recheck", "DN can import files it identifies in these entries.",
                        page.rechecks.map { it.title }) { account.recheckHeld(page) }
                }
            }
            items(page.entries, key = { it.id }) { row ->
                RequestRow(false) {
                    Text(row.title, style = MaterialTheme.typography.titleMedium)
                    val count = if (row.files.size == 1) "1 file" else "${row.files.size} files"
                    Text(listOf(row.artist, row.source, count).filter(String::isNotEmpty).joinToString(" · "), color = muted)
                    row.files.firstOrNull { it.reason.isNotBlank() }?.let { Text(it.reason, style = MaterialTheme.typography.bodyMedium) }
                    row.expires?.let { Text("Expires " + DateFormat.getDateTimeInstance().format(Date(it)), color = muted) }
                    if (television) Key("Review") { open(row) }
                    else SecondaryButton(onClick = { open(row) }) { Text("Review files") }
                }
                HorizontalDivider()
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
        HeldMatch(account, entry, expired) { choose(HeldAction.Match, it) }
        return
    }
    val active = entry.state == "held"
    if (television && active && selected.isNotEmpty()) {
        Key(if (actions) "Review selection" else "Actions (" + selected.size + ")") { actions = !actions }
    }
    // The fixed file action or the list itself owns the dock inset, never both.
    val fileAction = !television && active && !actions
    if (!actions) LazyColumn(Modifier.weight(1f), state = files,
        contentPadding = PaddingValues(bottom = if (fileAction) 0.dp else LocalDockInset.current)) {
        item {
            Text(entry.title, style = MaterialTheme.typography.titleLarge)
            Text(listOf(entry.artist, entry.source, page.scope).filter(String::isNotEmpty).joinToString(" · "), color = muted)
            if (!active) Text("DN is already handling these files.")
            else Key(if (selected.size == entry.files.size) "Deselect all" else "Select all") {
                selected = if (selected.size == entry.files.size) emptySet() else entry.files.mapTo(hashSetOf()) { it.id }
            }
        }
        items(entry.files, key = { it.id }) { file ->
            RequestRow(false) {
                Text(file.title, style = MaterialTheme.typography.titleMedium)
                if (file.name != file.title) Text(file.name, color = muted)
                if (file.reason.isNotBlank()) Text(file.reason)
                if (file.detail.isNotBlank()) Text(file.detail, color = muted)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (active) {
                        val checked = file.id in selected
                        val toggle = { selected = if (checked) selected - file.id else selected + file.id }
                        if (television) Key(if (checked) "✓ Selected" else "Select", checked, toggle)
                        else Row(Modifier.weight(1f).semantics { contentDescription = file.title }.toggleable(checked, role = Role.Checkbox, onValueChange = { toggle() })
                            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            DraftCheck(checked, onCheckedChange = null)
                            Text(if (checked) "Selected" else "Select")
                        }
                    }
                    SampleButton(file.sample(entry.artist), player, television, expired, headphones = !television)
                }
            }
            HorizontalDivider()
        }
        if (television && active && selected.isNotEmpty() && entry.files.size > 3) item {
            Key("Actions (" + selected.size + ")") { actions = true }
        }
    } else LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
        item {
            Text(entry.title, style = MaterialTheme.typography.titleLarge)
            Text("Each action applies only to the eligible files in your selection.", Modifier.padding(vertical = 10.dp), color = muted)
            val check = entry.editionFiles(selected)
            if (check.isNotEmpty()) Key("Check album edition (${check.size})") { checking = true }
            HeldAction.entries.forEach { action ->
                val count = entry.eligible(selected, action).size
                if (count > 0) {
                    val label = action.label + " ($count)"
                    val pick = { if (action == HeldAction.Match) matching = true else choose(action) }
                    if (television) Key(label, click = pick)
                    else TextButton(onClick = pick, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(label, color = if (action == HeldAction.Discard) MaterialTheme.colorScheme.error else lime,
                                style = MaterialTheme.typography.titleMedium)
                            Text(entry.effect(action), color = muted, style = MaterialTheme.typography.bodyMedium)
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
private fun ColumnScope.HeldMatch(account: DroppedNeedle.Session, entry: HeldEntry, expired: () -> Unit, pick: (HeldAlbum) -> Unit) {
    var term by remember { mutableStateOf(entry.title.take(256)) }
    var hits by remember { mutableStateOf(emptyList<HeldAlbum>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    OutlinedTextField(term, { term = it.take(256); hits = emptyList(); message = "" }, label = { Text("Album or artist") },
        singleLine = true, enabled = !busy)
    Key("Search albums") {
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
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (message.isNotBlank()) Text(message)
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalDockInset.current)) {
        items(hits, key = { it.id }) { album -> Key(album.label) { pick(album) } }
    }
}
