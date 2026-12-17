package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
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
        Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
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
    Surface(shape = MaterialTheme.shapes.large, color = ink) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, maxLines = 2, color = lime, style = MaterialTheme.typography.titleMedium)
            Text(scope + " · Position " + range.number + " of " + range.last)
            if (television) {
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
            }
            var typing by remember { mutableStateOf(!television) }
            val input = remember { FocusRequester() }
            if (!typing) {
                Key("Enter position · $text") { typing = true }
            } else {
                if (television) LaunchedEffect(input) { input.requestFocus() }
                OutlinedTextField(text, { text = it }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    isError = text.isNotEmpty() && text != range.number.toString() && destination == null,
                    modifier = Modifier.fillMaxWidth().focusRequester(input).remoteSearchNavigation(television),
                    label = { Text("New position (" + range.first + "–" + range.last + ")") })
            }
            range.preview(text, language, entry)?.let { Text(it, color = muted, maxLines = 2) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (range.number != range.first) Key(if (range.first == 1) "First" else "After current") {
                    text = range.first.toString()
                }
                if (range.number != range.last) Key("Last") { text = range.last.toString() }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key(language[InterfaceLabel.Cancel], click = cancel)
                if (destination != null) Key("Move to " + range.displayedPosition(destination)) { move(destination) }
            }
        }
    }
}
