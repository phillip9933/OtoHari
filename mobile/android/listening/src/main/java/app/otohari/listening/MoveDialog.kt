package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.otohari.core.InterfaceLabel
import app.otohari.core.MoveRange

@Composable
internal fun MoveDialog(title: String, scope: String, range: MoveRange,
                        entry: (Int) -> String, cancel: () -> Unit, move: (Int) -> Unit) {
    val tv = LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_TELEVISION
    Dialog(onDismissRequest = cancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().imePadding().padding(horizontal = 20.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.widthIn(max = 500.dp)) {
                MoveEditor(title, scope, range, entry, cancel, tv, move)
            }
        }
    }
}

@Composable
internal fun MoveEditor(title: String, scope: String, range: MoveRange,
                        entry: (Int) -> String, cancel: () -> Unit, television: Boolean = false, move: (Int) -> Unit) {
    var text by remember { mutableStateOf(if (television) range.number.toString() else "") }
    val language = LocalLanguage.current.active
    val destination = range.index(text)
    androidx.activity.compose.BackHandler(onBack = cancel)
    if (!television) {
        val invalid = text.isNotEmpty() && destination == null
        val hint = language[InterfaceLabel.QueueNewPosition] + " (" + range.first + "–" + range.last + ")"
        val preview = range.preview(text, language, entry)
        val submit = destination?.let {
            language[InterfaceLabel.QueueMoveNumber].replace("{n}", range.displayedPosition(it).toString())
        } ?: language[InterfaceLabel.QueueMoveAction]
        Surface(shape = MaterialTheme.shapes.extraLarge, color = panel, contentColor = lettering) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(language[InterfaceLabel.QueueMoveTo].removeSuffix("…"), Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Column {
                    Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                    Text(scope + " · " + language[InterfaceLabel.QueuePositionOf]
                        .replace("{n}", range.number.toString()).replace("{total}", range.last.toString()),
                        color = muted, style = MaterialTheme.typography.bodyMedium)
                }
                OutlinedTextField(text, { text = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { destination?.let(move) }),
                    isError = invalid, label = { Text(hint) }, shape = MaterialTheme.shapes.medium)
                if (invalid || preview != null) Text(preview ?: language[InterfaceLabel.QueueChooseDifferent],
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = if (invalid) MaterialTheme.colorScheme.error else muted,
                    style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (range.number != range.first) SecondaryButton({ text = range.first.toString() }) {
                        Text(language[if (range.startsAfterCurrent) InterfaceLabel.QueueAfterCurrent else InterfaceLabel.QueueFirst])
                    }
                    if (range.number != range.last) SecondaryButton({ text = range.last.toString() }) {
                        Text(language[InterfaceLabel.QueueLast])
                    }
                }
                HorizontalDivider()
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(cancel, Modifier.heightIn(min = 48.dp)) { Text(language[InterfaceLabel.Cancel]) }
                    PrimaryButton({ destination?.let(move) }, enabled = destination != null) { Text(submit) }
                }
            }
        }
        return
    }
    Surface(shape = MaterialTheme.shapes.large, color = ink) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, maxLines = 2, color = lime, style = MaterialTheme.typography.titleMedium)
            Text(scope + " · " + language[InterfaceLabel.QueuePositionOf]
                .replace("{n}", range.number.toString()).replace("{total}", range.last.toString()))
            val initial = remember { FocusRequester() }
            val preferred = if (range.number == range.last) -1 else 1
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (step in listOf(-10, -1, 1, 10)) {
                    if (range.last - range.first < 10 && kotlin.math.abs(step) == 10) continue
                    Box(if (step == preferred) Modifier.focusRequester(initial) else Modifier) {
                        Key(if (step > 0) "+$step" else step.toString()) { text = range.step(text, step) }
                    }
                }
            }
            LaunchedEffect(initial) {
                // Allow the previous Edit dialog to relinquish window focus.
                withFrameNanos { }
                initial.requestFocus()
            }
            var typing by remember { mutableStateOf(false) }
            val input = remember { FocusRequester() }
            if (!typing) {
                Key(language[InterfaceLabel.QueueEnterPosition] + " · " + text) { typing = true }
            } else {
                LaunchedEffect(input) { input.requestFocus() }
                OutlinedTextField(text, { text = it }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = text.isNotEmpty() && text != range.number.toString() && destination == null,
                    modifier = Modifier.fillMaxWidth().focusRequester(input).remoteSearchNavigation(television),
                    label = { Text(language[InterfaceLabel.QueueNewPosition] + " (" + range.first + "–" + range.last + ")") })
            }
            range.preview(text, language, entry)?.let { Text(it, color = muted, maxLines = 2) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (range.number != range.first) Key(language[if (range.startsAfterCurrent) InterfaceLabel.QueueAfterCurrent else InterfaceLabel.QueueFirst]) {
                    text = range.first.toString()
                }
                if (range.number != range.last) Key(language[InterfaceLabel.QueueLast]) { text = range.last.toString() }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key(language[InterfaceLabel.Cancel], click = cancel)
                if (destination != null) Key(language[InterfaceLabel.QueueMoveNumber].replace("{n}", range.displayedPosition(destination).toString())) { move(destination) }
            }
        }
    }
}
