package app.otohari.listening

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Establish a remote landing point only when this panel enters composition.
@Composable
internal fun Modifier.editorEntry(active: Boolean): Modifier {
    if (!active) return this
    val entry = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        entry.requestFocus()
    }
    return focusRequester(entry)
}

/** Match the active listener palette, including custom themes, on every popup. */
@Composable
internal fun ListeningMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest,
        shape = RoundedCornerShape(12.dp), containerColor = panel, content = content)
}

@Composable
internal fun EditorChoice(label: String, value: String, choices: List<String>, modifier: Modifier = Modifier,
                          compact: Boolean = false,
                          extra: (@Composable (dismiss: () -> Unit) -> Unit)? = null, select: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Box(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).phonePanel(phoneRaised, shape)
            .clickable(role = Role.DropdownList, onClickLabel = label) { open = true }
            .padding(horizontal = if (compact) 6.dp else 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            val arrow = @Composable {
                Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(18.dp), tint = muted)
            }
            Column(Modifier.weight(1f)) {
                if (compact) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), color = muted, style = MaterialTheme.typography.labelSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    arrow()
                } else Text(label, color = muted, style = MaterialTheme.typography.labelSmall)
                Text(value, color = lettering, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            if (!compact) arrow()
        }
        val keyboard = LocalInputModeManager.current.inputMode == InputMode.Keyboard
        ListeningMenu(open, { open = false }) {
            choices.forEachIndexed { index, title ->
                DropdownMenuItem(text = { Text(title, color = if (value == title) lime else lettering) },
                    modifier = Modifier.editorEntry(keyboard && open && value == title)
                        .semantics { selected = value == title },
                    trailingIcon = if (value == title) {
                        { Icon(painterResource(R.drawable.oh_check), null, Modifier.size(18.dp), tint = lime) }
                    } else null,
                    onClick = { open = false; select(index) })
            }
            extra?.invoke { open = false }
        }
    }
}
