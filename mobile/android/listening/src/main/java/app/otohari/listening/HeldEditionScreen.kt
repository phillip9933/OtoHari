package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
        Text("Couldn’t verify this edition. The album may have changed.")
        Key("Reload editions") { reload++ }
        return
    }
    val editions = options
    val match = plan
    if (editions == null || release != null && match == null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    key(release) {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalDockInset.current),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (match == null) {
                if (editions.note.isNotBlank()) item { Text(editions.note, color = muted) }
                if (editions.partial) item { Text("Some editions couldn’t be loaded.") }
                if (editions.choices.isEmpty()) item {
                    Text("No editions available yet.")
                    Key("Reload editions") { reload++ }
                }
                items(editions.choices, key = { it.id }) { choice ->
                    Key(choice.label.ifBlank { choice.id }) { release = choice }
                }
            } else {
                item {
                    Key("Other editions") { release = null }
                    Text(match.label, color = lime)
                    Text(release?.label.orEmpty(), color = muted)
                    Text(match.summary)
                    if (match.automatic) Text("DN will also apply the library folder’s automatic file settings.")
                    if (match.tracks.isNotEmpty()) Key(if (songs) "Hide tracks" else "Show edition tracks") { songs = !songs }
                }
                if (songs) items(match.tracks) { track -> RequestRow(television) { Text(track) } }
                item {
                    if (match.overrideNeeded) {
                        Text("None of the library files match this edition.")
                        Key(if (useAnyway) "✓ Use anyway" else "Use anyway", useAnyway) { useAnyway = !useAnyway }
                    }
                    if (!match.overrideNeeded || useAnyway) Key(match.button) { confirm(match, useAnyway) }
                }
            }
        }
    }
}
