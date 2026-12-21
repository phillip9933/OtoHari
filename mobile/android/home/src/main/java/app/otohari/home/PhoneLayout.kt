package app.otohari.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.AppLanguage
import app.otohari.core.InterfaceLabel
import app.otohari.core.FilteredSection

typealias FilterCreator = @Composable (List<FilteredSection>, Boolean, (List<FilteredSection>) -> Unit) -> Unit

// Resources live in the app shell. Use the same mark and line icons as its navigation bar.
@Immutable
data class LayoutIcons(val symbol: Int, val left: Int, val sliders: Int, val plus: Int, val down: Int, val x: Int, val grip: Int, val more: Int)
val LocalLayoutIcons = staticCompositionLocalOf<LayoutIcons> { error("Phone layout icons missing") }

@Composable
internal fun layoutSaveColors() = MaterialTheme.colorScheme.run {
    ButtonDefaults.buttonColors(tertiary, onTertiary)
}

@Composable
internal fun PhoneLayoutActions(language: AppLanguage, canSave: Boolean, cancel: () -> Unit, save: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
        val narrow = maxWidth < 288.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!narrow) Box(Modifier.weight(1f)) {
                Icon(painterResource(LocalLayoutIcons.current.symbol), "OtoHari", Modifier.size(54.dp, 34.dp),
                    tint = MaterialTheme.colorScheme.primary)
            }
            val actionText = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = FontWeight.SemiBold, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                lineBreak = androidx.compose.ui.text.style.LineBreak.Heading)
            TextButton(onClick = cancel, modifier = if (narrow) Modifier.weight(1f) else Modifier,
                contentPadding = PaddingValues(horizontal = 4.dp)) {
                Text(language[InterfaceLabel.Cancel], style = actionText)
            }
            Button(onClick = save, enabled = canSave,
                modifier = (if (narrow) Modifier.weight(1f) else Modifier).heightIn(min = 48.dp),
                colors = layoutSaveColors(),
                contentPadding = PaddingValues(horizontal = if (narrow) 8.dp else 16.dp, vertical = 12.dp)) {
                Text(language[if (narrow) InterfaceLabel.PinSave else InterfaceLabel.HomeSaveLayout], style = actionText)
            }
        }
    }
}

@Composable
internal fun PhoneLayoutTitle(title: String, language: AppLanguage) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 5.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 360.dp * LocalDensity.current.fontScale
            Text(title, Modifier.semantics { heading() }, fontSize = if (compact) 28.sp else 32.sp,
                lineHeight = if (compact) 34.sp else 38.sp, fontWeight = FontWeight.Bold,
                style = LocalTextStyle.current.copy(lineBreak = androidx.compose.ui.text.style.LineBreak.Heading),
                color = colors.primary, letterSpacing = (-1).sp)
        }
        Text(language[InterfaceLabel.BoardDevice], Modifier.padding(top = 16.dp, bottom = 2.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun PhoneLayoutHeading(title: String, modifier: Modifier = Modifier) {
    Text(title, modifier.padding(top = 14.dp, bottom = 9.dp).semantics { heading() },
        fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun PhoneSectionRow(title: String, index: Int, count: Int, expanded: Boolean,
                            move: (Int) -> Unit, settings: (() -> Unit)?, remove: () -> Unit,
                            subtitle: String? = null, language: AppLanguage = AppLanguage.en) {
    val icons = LocalLayoutIcons.current
    val colors = MaterialTheme.colorScheme
    val top = if (index == 0) 12.dp else 0.dp
    val bottom = if (index == count - 1) 12.dp else 0.dp
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val label: @Composable () -> Unit = {
        Column(Modifier.padding(vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
    var menu by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    val up = language[InterfaceLabel.PinMoveUp].replace("{title}", title)
    val down = language[InterfaceLabel.PinMoveDown].replace("{title}", title)
    val removeLabel = language[if (settings == null) InterfaceLabel.UnpinNamed else InterfaceLabel.HomeRemoveSection].replace("{title}", title)
    val more = language[InterfaceLabel.More] + " · " + title
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
        .background(if (dragging) colors.surfaceContainerHigh else colors.surface, shape)
        .padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (count > 1) {
            // Only the grip consumes vertical drags. Use adjacent moves so filtered
            // sections and hidden server shortcuts keep their existing positions.
            val step = with(LocalDensity.current) { 48.dp.toPx() }
            var distance by remember { mutableFloatStateOf(0f) }
            val drag = rememberDraggableState { delta ->
                distance += delta
                val direction = when {
                    distance >= step -> 1
                    distance <= -step -> -1
                    else -> 0
                }
                if (direction != 0) {
                    if (index + direction in 0 until count) move(direction)
                    distance = 0f
                }
            }
            Box(Modifier.size(48.dp)
                .draggable(drag, Orientation.Vertical,
                    onDragStarted = { distance = 0f; dragging = true },
                    onDragStopped = { distance = 0f; dragging = false })
                .semantics {
                    contentDescription = language[InterfaceLabel.ReorderSection].replace("{title}", title)
                    customActions = buildList {
                        if (index > 0) add(CustomAccessibilityAction(up) { move(-1); true })
                        if (index + 1 < count) add(CustomAccessibilityAction(down) { move(1); true })
                    }
                }, contentAlignment = Alignment.Center) {
                Icon(painterResource(icons.grip), null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
            }
        } else Spacer(Modifier.width(8.dp))
        if (settings == null) {
            Box(Modifier.weight(1f).padding(end = 8.dp)) { label() }
        } else {
            val open = language[if (expanded) InterfaceLabel.BoardCloseSettings else InterfaceLabel.BoardSettings].replace("{title}", title)
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clickable(onClickLabel = open, onClick = settings)
                .semantics { contentDescription = open }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { label() }
                Icon(painterResource(icons.down), null, Modifier.padding(horizontal = 8.dp).size(16.dp)
                    .rotate(if (expanded) 180f else 0f), tint = if (expanded) colors.primary else colors.onSurfaceVariant)
            }
        }
        if (settings == null && count == 1) {
            IconButton(remove, Modifier.size(48.dp).semantics { contentDescription = removeLabel }) {
                Box(Modifier.size(14.dp, 2.dp).background(colors.onSurface))
            }
        } else Box {
            IconButton({ menu = true }, Modifier.size(48.dp)) {
                Icon(painterResource(icons.more), more, Modifier.size(20.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (count > 1) {
                    for (direction in listOf(-1, 1)) {
                        val movingUp = direction < 0
                        DropdownMenuItem(text = { Text(language[if (movingUp) InterfaceLabel.MoveUp else InterfaceLabel.MoveDown]) },
                            leadingIcon = { Icon(painterResource(icons.left), null,
                                Modifier.size(18.dp).rotate(if (movingUp) 90f else -90f)) },
                            modifier = Modifier.semantics { contentDescription = if (movingUp) up else down },
                            enabled = index + direction in 0 until count,
                            onClick = { menu = false; move(direction) })
                    }
                    HorizontalDivider()
                }
                DropdownMenuItem(text = { Text(language[if (settings == null) InterfaceLabel.UnpinShort else InterfaceLabel.BoardRemove], color = colors.error) },
                    leadingIcon = { Box(Modifier.size(14.dp, 2.dp).background(colors.error)) },
                    modifier = Modifier.semantics {
                        contentDescription = removeLabel
                    }, onClick = { menu = false; remove() })
            }
        }
    }
}

@Composable
internal fun PhoneSectionSearch(query: String, language: AppLanguage, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(query, change, Modifier.fillMaxWidth().padding(vertical = 10.dp),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface,
            unfocusedBorderColor = colors.onSurfaceVariant.copy(alpha = .45f),
            unfocusedPlaceholderColor = colors.onSurfaceVariant.copy(alpha = .65f)),
        label = { Text(language[InterfaceLabel.BoardFind]) }, singleLine = true, shape = RoundedCornerShape(12.dp),
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { change("") }) {
                Icon(painterResource(LocalLayoutIcons.current.x), language[InterfaceLabel.ClearSearch], Modifier.size(18.dp))
            } }
        })
}

@Composable
internal fun PhoneAddSection(title: String, language: AppLanguage, add: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 49.dp).background(colors.surface)
        .clickable(role = Role.Button, onClick = add)
        .semantics { contentDescription = language[InterfaceLabel.HomeAddSection].replace("{title}", title) }.padding(start = 16.dp, end = 17.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 10.dp, top = 10.dp, bottom = 10.dp), fontWeight = FontWeight.SemiBold)
        Icon(painterResource(LocalLayoutIcons.current.plus), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
}
