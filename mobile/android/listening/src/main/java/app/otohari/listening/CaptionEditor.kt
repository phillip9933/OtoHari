package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.CaptionField
import app.otohari.core.InterfaceLabel
import app.otohari.core.PlayerTile
import app.otohari.core.PlayerField

/** Display-only examples shared with the Community editor. No real queue or artwork access. */
internal enum class CaptionSample(val label: String, val title: String, val artist: String, val album: String) {
    Standard("Standard", "Midnight Lines", "Mira", "After Hours"),
    Long("Long title", "A bright new morning in a small room overlooking the Pacific",
        "North Pier and The Sunseekers", "The longest day"),
    Symbols("Special characters", "Soft Focus", "Ink & Glass", "Live"),
    Missing("Missing tags", "Unknown track", "Unknown artist", "No cover");

    val position get() = ordinal + 1
    val nextRows get() = entries.drop(position).take(2).joinToString("") { "\n0" + it.position + "   " + it.title }

    fun caption(tile: PlayerTile): String = when (tile.field) {
        PlayerField.Elapsed -> "1:24"
        PlayerField.Duration -> "3:42"
        PlayerField.Remaining -> "−2:18"
        else -> tile.caption(title, artist, album, ordinal, entries.size, 84000, 222000)
    }
}

internal val LocalCaptionSample = compositionLocalOf { CaptionSample.Standard }

@Composable
internal fun PlayerTile.sampleCaption() = LocalCaptionSample.current.caption(this)

@Composable
internal fun CaptionSampleMenu(choose: (CaptionSample) -> Unit) {
    val sample = LocalCaptionSample.current
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, contentPadding = PaddingValues(horizontal = 8.dp),
            modifier = Modifier.heightIn(min = 48.dp).testTag("player-sample-text").semantics {
                contentDescription = "Sample text"
                stateDescription = sample.label
            }) {
            Text("Aa", fontFamily = FontFamily.Serif, color = lettering, maxLines = 1,
                style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(4.dp))
            Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(16.dp), tint = lettering)
        }
        ListeningMenu(open, { open = false }) {
            for (entry in CaptionSample.entries) {
                val active = entry == sample
                DropdownMenuItem(
                    text = { Text(entry.label, color = if (active) lime else lettering) },
                    modifier = Modifier.semantics { selected = active },
                    trailingIcon = if (active) {
                        { Icon(painterResource(R.drawable.oh_check), null, Modifier.size(18.dp), tint = lime) }
                    } else null,
                    onClick = { open = false; choose(entry) })
            }
        }
    }
}

@Composable
internal fun CaptionEditor(tile: PlayerTile, change: (PlayerTile) -> Unit) {
    val language = LocalLanguage.current.active
    val tv = LocalTelevision.current
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    var input by rememberSaveable(tile.id, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(tile.template, TextRange(tile.template.length)))
    }
    var menu by remember { mutableStateOf(false) }
    var resumeEditing by remember { mutableStateOf(false) }
    var tooLong by remember { mutableStateOf(false) }

    fun edit(next: TextFieldValue) {
        tooLong = next.text.length > CaptionField.LIMIT
        if (tooLong) return
        input = next
        if (next.text != tile.template) change(tile.copy(template = next.text))
    }
    LaunchedEffect(resumeEditing) {
        if (resumeEditing) {
            // Wait until the pop-up has returned focus to the host window.
            withFrameNanos { }
            field.requestFocus()
            keyboard?.show()
            resumeEditing = false
        }
    }
    OutlinedTextField(input, ::edit, Modifier.fillMaxWidth().focusRequester(field),
        label = { Text(language[InterfaceLabel.CaptionCustom]) },
        minLines = 2, maxLines = 5, isError = tooLong)
    if (tooLong) Text(language[InterfaceLabel.CaptionLimit],
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = warning)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f, fill = false)) {
            TextButton(onClick = { menu = true }) {
                Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(language[InterfaceLabel.CaptionInsert], color = lime)
            }
            ListeningMenu(menu, { menu = false }) {
                CaptionField.entries.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(language[option.label], color = lettering) },
                        trailingIcon = { Text(option.token, color = muted) },
                        modifier = Modifier.editorEntry(tv && menu && option == CaptionField.Title),
                        onClick = {
                            menu = false
                            val range = input.selection
                            val result = option.insert(input.text, range.start, range.end)
                            if (result == null) tooLong = true
                            else edit(TextFieldValue(result, TextRange(range.min + option.token.length)))
                            resumeEditing = !tv
                        })
                }
            }
        }
        Spacer(Modifier.width(10.dp))
        Text("${input.text.length}/${CaptionField.LIMIT}", color = muted, style = MaterialTheme.typography.bodySmall)
    }
    Text(language[InterfaceLabel.CaptionPreview], color = muted, style = MaterialTheme.typography.labelSmall)
    Text(tile.sampleCaption(),
        color = lettering, maxLines = 4, overflow = TextOverflow.Ellipsis)
}
