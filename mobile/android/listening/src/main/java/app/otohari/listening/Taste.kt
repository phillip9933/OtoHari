package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.Taste(account: DroppedNeedle.Session, seeds: List<TasteArtist>, television: Boolean,
                               expired: () -> Unit, first: String? = null, close: () -> Unit) {
    var choices by remember { mutableStateOf<Boolean?>(null) }
    choices?.let { artistsOnly ->
        DiscoverChoicesScreen(account, "", television, expired, artistsOnly) { choices = null }
        return
    }
    var taste by remember { mutableStateOf<DiscoverTaste?>(null) }
    var rows by remember { mutableStateOf<List<Tuning>?>(null) }
    var selected by remember { mutableStateOf<TasteArtist?>(null) }
    var undo by remember { mutableStateOf<List<Tuning>?>(null) }
    var groupChoice by remember { mutableStateOf<TasteGroup?>(null) }
    var exclude by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var writing by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun refresh(change: (suspend () -> Unit)? = null) {
        if (busy) return
        busy = true
        writing = change != null
        notice = ""
        scope.launch {
            try {
                if (change != null) {
                    rows = null
                    change()
                    notice = "Saved. Future recommendations will reflect this change."
                }
                rows = try { account.tunings() }
                    catch (e: CancellationException) { throw e }
                    catch (e: SessionExpired) { throw e }
                    catch (_: Exception) { null }
                taste = try { account.discoverTaste() }
                    catch (e: CancellationException) { throw e }
                    catch (e: SessionExpired) { throw e }
                    catch (_: Exception) { null }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: AnswerChanged) { notice = "These preferences changed elsewhere. Refresh before editing." }
              catch (_: Exception) { notice = "Couldn’t confirm this change. Refresh to check." }
              finally { busy = false; writing = false }
        }
    }
    LaunchedEffect(account) { refresh() }
    BackHandler { if (!writing) close() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Key("Back") { if (!writing) close() }
        Text("Your taste", color = lime, modifier = Modifier.weight(1f).padding(horizontal = 14.dp), fontWeight = FontWeight.Bold)
        Key("Refresh") { refresh() }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (notice.isNotEmpty()) Text(notice, color = lime)
    val byArtist = remember(rows) { rows.orEmpty().associateBy { it.target } }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 16.dp)) {
        item {
            Text("Choose which artists influence future Discover picks on your DroppedNeedle account.", color = muted)
        }
        item { Key(LocalLanguage.current.active[InterfaceLabel.AddDiscoverArtist]) { if (!busy) choices = true } }
        item { Key(HomeShelf.Told.title) { if (!busy) choices = false } }
        item {
            if (!busy && rows == null) Text("Artist controls unavailable. Check your connection or server version.")
            if (taste?.updating == true) Text("DroppedNeedle is updating your taste.", color = lime)
        }
        fun androidx.compose.foundation.lazy.LazyListScope.artists(list: List<TasteArtist>) {
            itemsIndexed(list) { _, artist ->
                val tuning = byArtist[artist.id]
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f).focusable(television && (tuning != null || rows == null))) {
                        Text(artist.name, fontWeight = FontWeight.Bold)
                        val counts = artist.listeningSummary
                        if (counts.isNotEmpty()) Text(counts, color = muted)
                        if (tuning != null) Text(tuning.influence?.label ?: "Managed in DroppedNeedle", color = lime)
                    }
                    if (rows != null && tuning == null) Key("Tune") { if (!busy) selected = artist }
                }
            }
        }
        if (seeds.isNotEmpty()) {
            item { Heading("Behind this pick") }
            artists(seeds)
        }
        fun androidx.compose.foundation.lazy.LazyListScope.changes() {
            if (!rows.isNullOrEmpty()) item { Heading("Your changes") }
            if (rows != null && "listenbrainz" !in byArtist) item {
                Key("Exclude ListenBrainz from Discover") { if (!busy) exclude = true }
            }
            itemsIndexed(rows.orEmpty().statements()) { _, statement ->
                val row = statement.first()
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Column(Modifier.weight(1f).focusable(television && !row.individual && !row.grouped && !row.source)) {
                        Text(if (row.grouped) row.groupLabel ?: row.name else row.name, fontWeight = FontWeight.Bold)
                        Text(when {
                            row.source -> "Excluded from Discover"
                            row.grouped -> row.influence?.label + " · Group of " + statement.size
                            else -> row.influence?.label ?: "Managed in DroppedNeedle"
                        }, color = muted)
                    }
                    if (row.individual || row.grouped || row.source) Key("Undo") { if (!busy) undo = statement }
                }
            }
        }
        if (first == null) changes()
        if (!busy && taste == null) item { Text("Taste groups unavailable. Check your connection or server version.", color = muted) }
        if (taste?.groups?.isEmpty() == true) item { Text("No listening groups yet.", color = muted) }
        taste?.ordered(first)?.forEach { group ->
            item { Heading(group.name + " · " + group.shareLabel) }
            if (rows != null && taste?.updating == false && group.eligible(rows.orEmpty()).isNotEmpty()) item {
                Key("Tune group") { if (!busy) groupChoice = group }
            }
            artists(group.artists)
        }
        if (first != null) changes()
    }
    selected?.let { artist ->
        AlertDialog(onDismissRequest = { selected = null }, title = { Text(artist.name) }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Change this artist’s influence on your DroppedNeedle recommendations.")
                Influence.entries.forEach { choice ->
                    Key(choice.label) { selected = null; refresh { account.tune(artist, choice) } }
                }
            }
        }, confirmButton = { Key("Cancel") { selected = null } })
    }
    if (exclude) AlertDialog(onDismissRequest = { exclude = false }, title = { Text("Exclude ListenBrainz?") },
        text = { Text("Future DN recommendations will ignore this source. Your listening history stays intact.") },
        confirmButton = { Key("Exclude") { exclude = false; refresh { account.excludeListenBrainz() } } },
        dismissButton = { Key("Cancel") { exclude = false } })
    groupChoice?.let { group ->
        val snapshot = rows.orEmpty()
        AlertDialog(onDismissRequest = { groupChoice = null }, title = { Text("Tune " + group.name + " group") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Applies to " + group.eligible(snapshot).size + " artists on your DN account. Individual choices stay in place.")
                Influence.entries.forEach { choice ->
                    Key(choice.label) { groupChoice = null; refresh { account.tune(group, choice, snapshot) } }
                }
            }
        }, confirmButton = { Key("Cancel") { groupChoice = null } })
    }
    undo?.let { statement ->
        val row = statement.first()
        AlertDialog(onDismissRequest = { undo = null }, title = { Text("Undo this preference?") },
            text = { Text(when {
                row.grouped -> "Undo the group preference for " + statement.size + " artists?"
                row.source -> "Allow ListenBrainz to influence Discover again?"
                else -> row.name + " · " + row.influence?.label
            }) },
            confirmButton = { Key("Undo") { undo = null; refresh { account.undoStatement(statement) } } },
            dismissButton = { Key("Cancel") { undo = null } })
    }
}
