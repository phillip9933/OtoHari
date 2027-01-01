package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.*

internal class PlaylistCreation {
    var smart by mutableStateOf(false)
    var name by mutableStateOf("")
    var editing by mutableStateOf(false)
    val saving = mutableStateOf(false)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistEditorSheet(target: Pin?, close: () -> Unit,
                                 content: @Composable ColumnScope.(PlaylistCreation) -> Unit) {
    val creation = remember(target?.key) { PlaylistCreation() }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || !creation.saving.value })
    ModalBottomSheet(onDismissRequest = { if (!creation.saving.value) close() },
        sheetState = sheet, containerColor = panel, contentColor = lettering) {
        Column(Modifier.fillMaxWidth().then(if (creation.editing) Modifier.fillMaxHeight(.87f) else Modifier)
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            content(creation)
        }
    }
}

@Composable
internal fun NewPlaylistForm(form: PlaylistCreation, session: DroppedNeedle.Session,
                             grouped: Boolean, loading: Boolean, failed: Boolean, message: String,
                             expired: () -> Unit, close: () -> Unit, retry: () -> Unit,
                             regular: (String) -> Unit, smart: (String, AccountRules?, Map<String, String>?) -> Unit) {
    val busy by form.saving
    val name = form.name.trim()
    val valid = name.isNotEmpty() && name.none(Char::isISOControl) && (!form.smart || name.toByteArray().size <= 200)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("New playlist", Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf("Regular", "Smart").forEachIndexed { index, title ->
                SegmentedButton(selected = form.smart == (index == 1), enabled = !busy,
                    shape = SegmentedButtonDefaults.itemShape(index, 2), colors = phoneSegmentColors(),
                    onClick = { form.smart = index == 1 }) { Text(title) }
            }
        }
        Text(if (form.smart) "Songs update automatically based on your rules."
            else "Add songs yourself. Saves to DroppedNeedle.", color = muted, style = MaterialTheme.typography.bodyMedium)
        OutlinedTextField(form.name, { form.name = it }, singleLine = true, enabled = !busy,
            label = { Text("Playlist name") }, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth(), isError = name.isNotEmpty() && !valid)
        if (name.isNotEmpty() && !valid)
            Text(if (name.any(Char::isISOControl)) "Remove control characters from the name."
                else "Shorten the playlist name.", color = MaterialTheme.colorScheme.error)
        if (message.isNotEmpty()) Text(message, color = MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = close, enabled = !busy) { Text("Cancel") }
            PrimaryButton(enabled = !busy && valid, onClick = {
                if (form.smart) smart(name, null, null) else regular(name)
            }) {
                Text(if (busy) "Creating…" else if (form.smart) "Set rules" else "Create playlist")
            }
        }
        if (form.smart) {
            when {
                loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                failed -> TextButton(onClick = retry) { Text("Retry account playlists") }
                grouped -> {
                    HorizontalDivider(color = muted.copy(alpha = .25f))
                    Text("DroppedNeedle", style = MaterialTheme.typography.titleSmall)
                    TextButton(enabled = valid, onClick = { smart(name, AccountRules(), null) }) {
                        Text("Advanced rules")
                    }
                    if (session.libraryAccess != null && !session.offlineOnly)
                        NspButton(session, expired) { smart(it.title, it.rules, it.artists) }
                }
            }
        }
    }
}
