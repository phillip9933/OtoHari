package app.otohari.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun ArrangementEditor(
    current: HomeSetup, undo: HomeSetup?, apply: (HomeSetup) -> Unit, revert: () -> Unit, button: Control,
    transfer: @Composable (String, (String) -> Unit) -> Unit, blocks: List<LibraryBlock>,
    readLayout: (suspend () -> String?)?
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var includeStyles by rememberSaveable { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    var imported by remember(current, blocks, readLayout != null) { mutableStateOf<SavedHome?>(null) }
    var includeLibrary by remember(current, blocks, readLayout != null) { mutableStateOf(false) }
    var reading by remember(current, blocks, readLayout != null) { mutableStateOf(false) }
    var notice by remember(current, blocks, readLayout != null) { mutableStateOf<String?>(null) }
    var invalid by remember(current) { mutableStateOf(false) }
    fun input(raw: String) {
        reading = false
        notice = null
        val text = raw.trimEnd('\n', '\r').removePrefix(HomeSetup.QR_PREFIX)
        val json = text.firstOrNull { !it.isWhitespace() } in listOf('{', '[')
        // Discard pasted board data immediately. Never put a store document in the saved instance state.
        includeLibrary = false
        imported = if (json) SavedHome.read(text, current, blocks) else null
        invalid = if (json) imported == null else text.length > HomeSetup.LIMIT
        code = if (json || invalid) "" else text
    }
    LaunchedEffect(reading, current, blocks, readLayout != null) {
        if (!reading || readLayout == null) return@LaunchedEffect
        try {
            val raw = readLayout()
            if (raw == null) notice = "No earlier Home layout found for this account on this phone."
            else {
                imported = withContext(Dispatchers.Default) { SavedHome.read(raw, current, blocks) }
                if (imported == null) notice = "No supported sections to import. Your draft is unchanged."
            }
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            notice = "Couldn’t read the earlier layout. Your draft is unchanged."
        }
        reading = false
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        button(if (open) "Close layouts" else "Layouts and sharing") {
            open = !open
            input("")
        }
        if (open) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((name, preset) in HomeArrangement.presets) button(name) { input(preset.code) }
            }
            Text("Share this draft", color = MaterialTheme.colorScheme.primary)
            button(if (includeStyles) "✓ Include display settings" else "Include display settings") { includeStyles = !includeStyles }
            SelectionContainer {
                Text(if (includeStyles) current.code else current.order.code, fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary)
            }
            Text("Enter this code on another device to copy the section order. Custom headings, pins, mixes and saved filters stay on each device.",
                style = MaterialTheme.typography.bodyMedium)
            transfer(if (includeStyles) current.code else current.order.code) { value ->
                input(value)
                if (imported == null && current.preview(code) == null) {
                    invalid = true
                    code = ""
                }
            }
            OutlinedTextField(value = code, onValueChange = ::input, singleLine = true,
                modifier = Modifier.fillMaxWidth(), label = { Text("Layout code to preview") })
            if (readLayout != null) {
                button(if (reading) "Cancel review" else "Review earlier Home") {
                    val start = !reading
                    input("")
                    reading = start
                }
                notice?.let { Text(it) }
            }
            val saved = imported
            val proposed = if (includeLibrary) saved?.withLibrary else saved?.setup ?: current.preview(code)
            if (saved?.withLibrary != null) {
                button((if (includeLibrary) "✓ " else "") + "Include Library filters · " + saved.libraryNames.size) {
                    includeLibrary = !includeLibrary
                }
                Text(saved.libraryNames.joinToString(" · "))
            }
            if (saved != null && saved.librarySkipped > 0) Text("Skipped Library filters · " + saved.librarySkipped)
            if (saved != null && saved.filterCount > 0) Text("Saved filters on Home · " + saved.filterCount)
            if (saved != null && (saved.skipped > 0 || saved.customTitles > 0)) {
                Text("Skipped sections · " + saved.skipped + "   Custom headings · " + saved.customTitles)
            }
            when {
                proposed != null -> {
                    if (proposed == current) Text(if (!includeLibrary && saved?.withLibrary != null) "Home unchanged" else "Already using this layout")
                    else {
                        Text(proposed.summary)
                        if (proposed.displays != current.displays) Text("Also changes display settings for the sections shown.")
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (proposed != current) button("Use in draft") {
                            input("")
                            apply(proposed)
                        }
                        button("Cancel") { input("") }
                    }
                }
                invalid || code.isNotBlank() -> Text("Check the layout code or saved Home data and try again.")
                !reading && undo != null -> button("Undo layout", revert)
            }
        }
    }
}
