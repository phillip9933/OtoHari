package app.otohari.listening

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun ColumnScope.HeldEditionScreen(account: DroppedNeedle.Session, entry: HeldEntry, television: Boolean,
                                            expired: () -> Unit, confirm: (HeldPlan, Boolean) -> Unit) {
    var reload by remember { mutableIntStateOf(0) }
    var options by remember(reload) { mutableStateOf<HeldEditions?>(null) }
    var release by remember(reload) { mutableStateOf<HeldRelease?>(null) }
    var plan by remember(release) { mutableStateOf<HeldPlan?>(null) }
    var failed by remember(release, reload) { mutableStateOf(false) }
    var useAnyway by remember(release) { mutableStateOf(false) }
    var songs by remember(release) { mutableStateOf(false) }
    LaunchedEffect(reload, release) {
        try {
            val selected = release
            if (selected == null && options == null) options = account.heldEditions(entry)
            else if (selected != null) plan = account.heldPlan(requireNotNull(options), selected)
        } catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { ensureActive(); expired() }
        catch (_: Exception) { ensureActive(); failed = true }
    }
    if (failed) {
        if (television) {
            Text("Couldn’t verify this edition. The album may have changed.")
            Key("Reload editions") { reload++ }
        } else {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Couldn’t verify this edition. The album may have changed.", color = lettering)
                    SecondaryButton(onClick = { reload++ }) { Text("Reload editions") }
                }
            }
        }
        return
    }
    val editions = options
    val match = plan
    if (editions == null || release != null && match == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    key(release) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = if (television) 0.dp else 4.dp, bottom = LocalDockInset.current),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (match == null) {
                if (editions.note.isNotBlank()) item { Text(editions.note, color = muted) }
                if (editions.partial) item { Text("Some editions couldn’t be loaded.", color = muted) }
                if (editions.choices.isEmpty()) item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("No editions available yet.", color = muted)
                        if (television) Key("Reload editions") { reload++ }
                        else SecondaryButton(onClick = { reload++ }) { Text("Reload editions") }
                    }
                }
                items(editions.choices, key = { it.id }) { choice ->
                    val label = choice.label.ifBlank { choice.id }
                    if (television) Key(label) { release = choice }
                    else Surface(onClick = { release = choice }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Medium, color = lettering)
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                }
            } else {
                item {
                    if (television) {
                        Key("Other editions") { release = null }
                        Text(match.label, color = lime)
                        Text(release?.label.orEmpty(), color = muted)
                        Text(match.summary)
                        if (match.automatic) Text("DN will also apply the library folder’s automatic file settings.")
                        if (match.tracks.isNotEmpty()) Key(if (songs) "Hide tracks" else "Show edition tracks") { songs = !songs }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            SecondaryButton(onClick = { release = null }) { Text("Other editions") }
                            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(match.label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = lime)
                                    val selectedLabel = release?.label.orEmpty()
                                    if (selectedLabel.isNotBlank()) Text(selectedLabel, style = MaterialTheme.typography.bodyMedium, color = muted)
                                    Text(match.summary, style = MaterialTheme.typography.bodyMedium, color = lettering)
                                    if (match.automatic) Text("DN will also apply the library folder’s automatic file settings.",
                                        style = MaterialTheme.typography.bodySmall, color = muted)
                                    if (match.tracks.isNotEmpty()) {
                                        SecondaryButton(onClick = { songs = !songs }) {
                                            Text(if (songs) "Hide tracks" else "Show edition tracks")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (songs) items(match.tracks) { track ->
                    if (television) RequestRow(television) { Text(track) }
                    else Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Text(track, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium, color = lettering)
                    }
                }
                item {
                    if (television) {
                        if (match.overrideNeeded) {
                            Text("None of the library files match this edition.")
                            Key(if (useAnyway) "✓ Use anyway" else "Use anyway", useAnyway) { useAnyway = !useAnyway }
                        }
                        if (!match.overrideNeeded || useAnyway) Key(match.button) { confirm(match, useAnyway) }
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (match.overrideNeeded) {
                                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                                    border = BorderStroke(1.dp, if (useAnyway) lime else MaterialTheme.colorScheme.outlineVariant)) {
                                    Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("None of the library files match this edition.", style = MaterialTheme.typography.bodyMedium, color = muted)
                                        Row(Modifier.fillMaxWidth().toggleable(useAnyway, role = Role.Checkbox, onValueChange = { useAnyway = it })
                                            .heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            DraftCheck(useAnyway, onCheckedChange = null)
                                            Text(if (useAnyway) "✓ Use anyway" else "Use anyway", color = lettering)
                                        }
                                    }
                                }
                            }
                            if (!match.overrideNeeded || useAnyway) {
                                PrimaryButton(onClick = { confirm(match, useAnyway) }, modifier = Modifier.fillMaxWidth()) {
                                    Text(match.button)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
