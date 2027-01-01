package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.HeadphoneEQ
import app.otohari.core.HeadphoneModel
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HeadphoneControls(output: String, saved: HeadphoneEQ?, offline: Boolean, apply: (HeadphoneEQ?) -> Boolean) {
    var open by remember(offline) { mutableStateOf(false) }
    var removing by remember(saved) { mutableStateOf(false) }
    Heading("Headphone correction")
    if (saved != null) {
        Text(saved.model + " · AutoEq", color = lime)
        TextButton({ removing = true }) { Text("Remove correction") }
        if (removing) AlertDialog(
            onDismissRequest = { removing = false },
            title = { Text("Remove headphone correction?") },
            text = { Text("Your previous parametric settings will be restored on " + output + ".") },
            confirmButton = { TextButton({ removing = false; apply(null) }) { Text("Remove") } },
            dismissButton = { TextButton({ removing = false }) { Text("Cancel") } }
        )
    }
    Text(if (offline) "Go online to browse AutoEq profiles."
        else "Browse the AutoEq catalog on GitHub. Matching stays on this phone. Selecting a model downloads its filters.",
        color = muted, style = MaterialTheme.typography.bodySmall)
    if (!offline) SecondaryButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
        Text(if (saved == null) "Find headphones" else "Change headphones")
    }
    if (open) ModalBottomSheet(onDismissRequest = { open = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = panel, contentColor = lettering) {
        HeadphonePicker(output, close = { open = false }) { if (apply(it)) open = false }
    }
}

@Composable
private fun HeadphonePicker(device: String, close: () -> Unit, use: (HeadphoneEQ) -> Unit) {
    var catalog by remember { mutableStateOf<List<HeadphoneModel>>(emptyList()) }
    var query by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf<HeadphoneModel?>(null) }
    var result by remember { mutableStateOf<HeadphoneEQ?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(selected, retry) {
        failed = false
        result = null
        try {
            if (catalog.isEmpty()) {
                catalog = HeadphoneModel.catalog()
                if (HeadphoneModel.search(catalog, device).isNotEmpty()) query = device
            }
            selected?.let { result = it.download() }
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) { failed = true }
    }
    val matches = remember(query, catalog) { HeadphoneModel.search(catalog, query) }
    Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Find headphones", Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            TextButton({ if (selected != null) selected = null else close() }) { Text(if (selected == null) "Cancel" else "Back") }
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), contentPadding = PaddingValues(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val picked = selected
            val correction = result
            item { Text("For " + device, color = muted) }
            when {
                failed -> item {
                    Text(if (picked == null) "Couldn’t load the catalog." else "Couldn’t load a compatible profile for " + picked.name + ".")
                    TextButton({ retry++ }) { Text("Try again") }
                }
                catalog.isEmpty() || (picked != null && correction == null) -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                picked != null && correction != null -> item {
                    Text(picked.name, style = MaterialTheme.typography.titleMedium)
                    Text("AutoEq · " + picked.source + " · Preamp " + correction.profile.preampDB + " dB", color = muted)
                    FilterCurve(correction.profile)
                    Text("This replaces parametric EQ on this output only. Your music preset and 10-band EQ still apply. If you change headphones on a wired adapter, check the model again.",
                        color = muted, style = MaterialTheme.typography.bodyMedium)
                    PrimaryButton(onClick = { use(correction) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Use in profile")
                    }
                }
                else -> {
                    item {
                        OutlinedTextField(query, { query = it.take(128) }, label = { Text("Brand or model") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (matches.isEmpty()) Text(if (query.length < 2) "Type at least two letters or numbers."
                            else "No match. Try the model number on your headphones.", color = muted)
                        else if (matches.size == 30) Text("Showing 30 matches. Type more to narrow the list.", color = muted)
                    }
                    items(matches, key = { it.name }) { item ->
                        MenuAction(false, R.drawable.oh_headphones, item.name) { selected = item }
                    }
                }
            }
        }
    }
}
