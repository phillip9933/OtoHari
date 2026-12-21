package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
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
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key("Back") { if (!writing) close() }
            Text("Your taste", color = lime, modifier = Modifier.weight(1f).padding(horizontal = 14.dp), fontWeight = FontWeight.Bold)
            Key("Refresh") { refresh() }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false) { if (!writing) close() }
            Text("Your taste", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            PhoneIcon("Refresh", R.drawable.oh_refresh_cw) { refresh() }
        }
    }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (notice.isNotEmpty()) Text(notice, color = lime)
    val byArtist = remember(rows) { rows.orEmpty().associateBy { it.target } }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 12.dp else 10.dp),
        contentPadding = PaddingValues(top = 12.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
        item {
            Text("Choose which artists influence future Discover picks on your DroppedNeedle account.", color = muted,
                style = MaterialTheme.typography.bodyMedium)
        }
        if (television) {
            item { Key(LocalLanguage.current.active[InterfaceLabel.AddDiscoverArtist]) { if (!busy) choices = true } }
            item { Key(HomeShelf.Told.title) { if (!busy) choices = false } }
        } else {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(onClick = { if (!busy) choices = true },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(painterResource(R.drawable.oh_heart), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(LocalLanguage.current.active[InterfaceLabel.AddDiscoverArtist], fontWeight = FontWeight.Bold)
                    }
                    Surface(onClick = { if (!busy) choices = false }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 54.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Icon(painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(20.dp), tint = lime)
                            Text(HomeShelf.Told.title, Modifier.weight(1f), color = lettering, fontWeight = FontWeight.SemiBold)
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                }
            }
        }
        item {
            if (!busy && rows == null) Text("Artist controls unavailable. Check your connection or server version.", color = muted)
            if (taste?.updating == true) Text("DroppedNeedle is updating your taste.", color = lime)
        }
        fun androidx.compose.foundation.lazy.LazyListScope.artists(list: List<TasteArtist>) {
            itemsIndexed(list) { _, artist ->
                val tuning = byArtist[artist.id]
                if (television) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f).focusable(tuning != null || rows == null)) {
                            Text(artist.name, fontWeight = FontWeight.Bold)
                            val counts = artist.listeningSummary
                            if (counts.isNotEmpty()) Text(counts, color = muted)
                            if (tuning != null) Text(tuning.influence?.label ?: "Managed in DroppedNeedle", color = lime)
                        }
                        if (rows != null && tuning == null) Key("Tune") { if (!busy) selected = artist }
                    }
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(artist.name, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val counts = artist.listeningSummary
                                if (counts.isNotEmpty()) Text(counts, color = muted, style = MaterialTheme.typography.bodySmall)
                                if (tuning != null) Text(tuning.influence?.label ?: "Managed in DroppedNeedle",
                                    color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                            }
                            if (rows != null && tuning == null) SecondaryButton(onClick = { if (!busy) selected = artist },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Tune") }
                        }
                    }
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
                if (television) Key("Exclude ListenBrainz from Discover") { if (!busy) exclude = true }
                else SecondaryButton(onClick = { if (!busy) exclude = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text("Exclude ListenBrainz from Discover") }
            }
            itemsIndexed(rows.orEmpty().statements()) { _, statement ->
                val row = statement.first()
                val titleText = if (row.grouped) row.groupLabel ?: row.name else row.name
                val subtitleText = when {
                    row.source -> "Excluded from Discover"
                    row.grouped -> row.influence?.label + " · Group of " + statement.size
                    else -> row.influence?.label ?: "Managed in DroppedNeedle"
                }
                if (television) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Column(Modifier.weight(1f).focusable(!row.individual && !row.grouped && !row.source)) {
                            Text(titleText, fontWeight = FontWeight.Bold)
                            Text(subtitleText, color = muted)
                        }
                        if (row.individual || row.grouped || row.source) Key("Undo") { if (!busy) undo = statement }
                    }
                } else {
                    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(titleText, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(subtitleText, color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                            if (row.individual || row.grouped || row.source) SecondaryButton(onClick = { if (!busy) undo = statement },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Undo") }
                        }
                    }
                }
            }
        }
        if (first == null) changes()
        if (!busy && taste == null) item { Text("Taste groups unavailable. Check your connection or server version.", color = muted) }
        if (taste?.groups?.isEmpty() == true) item { Text("No listening groups yet.", color = muted) }
        taste?.ordered(first)?.forEach { group ->
            item {
                if (television) {
                    Heading(group.name + " · " + group.shareLabel)
                } else {
                    Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(group.name + " · " + group.shareLabel, Modifier.weight(1f).semantics { heading() },
                            color = lime, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        if (rows != null && taste?.updating == false && group.eligible(rows.orEmpty()).isNotEmpty()) {
                            SecondaryButton(onClick = { if (!busy) groupChoice = group },
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Tune group") }
                        }
                    }
                }
            }
            if (television && rows != null && taste?.updating == false && group.eligible(rows.orEmpty()).isNotEmpty()) item {
                Key("Tune group") { if (!busy) groupChoice = group }
            }
            artists(group.artists)
        }
        if (first != null) changes()
    }
    selected?.let { artist ->
        TuneInfluence(television, artist.name, cancel = { selected = null }) { choice ->
            selected = null
            refresh { account.tune(artist, choice) }
        }
    }
    if (exclude) AlertDialog(onDismissRequest = { exclude = false }, title = { Text("Exclude ListenBrainz?") },
        text = { Text("Future DN recommendations will ignore this source. Your listening history stays intact.") },
        confirmButton = {
            if (television) Key("Exclude") { exclude = false; refresh { account.excludeListenBrainz() } }
            else PrimaryButton(onClick = { exclude = false; refresh { account.excludeListenBrainz() } }) { Text("Exclude") }
        },
        dismissButton = {
            if (television) Key("Cancel") { exclude = false }
            else TextButton(onClick = { exclude = false }) { Text("Cancel") }
        })
    groupChoice?.let { group ->
        val snapshot = rows.orEmpty()
        val eligible = group.eligible(snapshot)
        val members = group.artists.filter { it.id in eligible }.map { it.name }
        TuneInfluence(television, group.name, members, cancel = { groupChoice = null }) { choice ->
            groupChoice = null
            refresh { account.tune(group, choice, snapshot) }
        }
    }
    undo?.let { statement ->
        val row = statement.first()
        AlertDialog(onDismissRequest = { undo = null }, title = { Text("Undo this preference?") },
            text = { Text(when {
                row.grouped -> "Undo the group preference for " + statement.size + " artists?"
                row.source -> "Allow ListenBrainz to influence Discover again?"
                else -> row.name + " · " + row.influence?.label
            }) },
            confirmButton = {
                if (television) Key("Undo") { undo = null; refresh { account.undoStatement(statement) } }
                else PrimaryButton(onClick = { undo = null; refresh { account.undoStatement(statement) } }) { Text("Undo") }
            },
            dismissButton = {
                if (television) Key("Cancel") { undo = null }
                else TextButton(onClick = { undo = null }) { Text("Cancel") }
            })
    }
}

@Composable
private fun TuneInfluence(television: Boolean, name: String, members: List<String>? = null,
                          cancel: () -> Unit, save: (Influence) -> Unit) {
    if (television) {
        AlertDialog(onDismissRequest = cancel, title = { Text(if (members == null) name else "Tune $name group") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (members == null) "Change this artist’s influence on your DroppedNeedle recommendations."
                        else "Applies to ${members.size} artists on your DN account. Individual choices stay in place.")
                    Influence.entries.forEach { choice -> Key(choice.label) { save(choice) } }
                }
            }, confirmButton = { Key("Cancel", click = cancel) })
        return
    }

    val language = LocalLanguage.current.active
    var draft by remember(name, members) { mutableStateOf<Influence?>(null) }
    AlertDialog(onDismissRequest = cancel, containerColor = panel,
        title = { Text(if (members == null) "Tune artist" else "Tune group", color = lettering) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()).selectableGroup()) {
                Text(name, color = lettering, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                if (members != null) {
                    Text(if (members.size == 1) "1 artist" else "${members.size} artists", color = lime)
                    Text(members.joinToString(", "), color = lettering)
                    Text("Individual choices stay in place.", color = muted)
                }
                Text("This affects future Discover picks on your DroppedNeedle account.",
                    Modifier.padding(top = 8.dp, bottom = 12.dp), color = muted)
                HorizontalDivider()
                Influence.entries.forEach { choice ->
                    val active = choice == draft
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .selectable(active, role = Role.RadioButton) { draft = choice }
                        .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        RadioButton(active, onClick = null)
                        Column(Modifier.weight(1f)) {
                            Text(choice.label, color = if (active) lime else lettering, fontWeight = FontWeight.SemiBold)
                            Text(when (choice) {
                                Influence.More -> "Use this music more often to find picks."
                                Influence.Less -> "Use this music less often to find picks."
                                Influence.Phase -> "Ignore plays and imported listens for picks. Your history stays intact."
                            }, color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            PrimaryButton(onClick = { draft?.let(save) }, enabled = draft != null && members?.isEmpty() != true) {
                Text(language[InterfaceLabel.PinSave])
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(language[InterfaceLabel.Cancel]) } })
}
