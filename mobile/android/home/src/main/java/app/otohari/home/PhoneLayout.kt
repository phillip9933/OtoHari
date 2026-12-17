package app.otohari.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import app.otohari.core.FilteredSection

typealias FilterCreator = @Composable (List<FilteredSection>, Boolean, (List<FilteredSection>) -> Unit) -> Unit

// Resources live in the app shell. Use the same mark and line icons as its navigation bar.
@Immutable
data class LayoutIcons(val symbol: Int, val left: Int, val sliders: Int, val plus: Int, val down: Int)
val LocalLayoutIcons = staticCompositionLocalOf<LayoutIcons> { error("Phone layout icons missing") }

@Composable
internal fun layoutSaveColors() = MaterialTheme.colorScheme.run {
    ButtonDefaults.buttonColors(tertiary, onTertiary)
}

@Composable
internal fun PhoneLayoutActions(canSave: Boolean, cancel: () -> Unit, save: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            Icon(painterResource(LocalLayoutIcons.current.symbol), "OtoHari", Modifier.size(54.dp, 34.dp),
                tint = MaterialTheme.colorScheme.primary)
        }
        TextButton(onClick = cancel, contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text("Cancel", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
        Button(onClick = save, enabled = canSave, modifier = Modifier.heightIn(min = 48.dp),
            colors = layoutSaveColors(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            Text("Save layout", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun PhoneLayoutTitle(title: String) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 5.dp)) {
        Text(title, Modifier.semantics { heading() }, fontSize = 32.sp, lineHeight = 38.sp,
            fontWeight = FontWeight.Bold, color = colors.primary, letterSpacing = (-1).sp)
        Text("Layout on this device", Modifier.padding(top = 16.dp, bottom = 2.dp), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
internal fun PhoneLayoutHeading(title: String) {
    Text(title, Modifier.padding(top = 14.dp, bottom = 9.dp).semantics { heading() },
        fontSize = 18.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
}

@Composable
internal fun PhoneSectionRow(title: String, index: Int, count: Int, expanded: Boolean,
                            move: (Int) -> Unit, settings: (() -> Unit)?, remove: () -> Unit,
                            subtitle: String? = null) {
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
    val controls: @Composable () -> Unit = {
        Row {
            if (count > 1) {
                IconButton({ move(-1) }, Modifier.size(48.dp), enabled = index > 0) {
                    Icon(painterResource(icons.left), "Move $title up", Modifier.size(18.dp).rotate(90f))
                }
                IconButton({ move(1) }, Modifier.size(48.dp), enabled = index + 1 < count) {
                    Icon(painterResource(icons.left), "Move $title down", Modifier.size(18.dp).rotate(-90f))
                }
            }
            if (settings != null) IconButton(settings, Modifier.size(48.dp)) {
                Icon(painterResource(icons.sliders), if (expanded) "Close settings for $title" else "Settings for $title",
                    Modifier.size(18.dp), tint = if (expanded) colors.primary else colors.onSurface)
            }
            IconButton(remove, Modifier.size(48.dp).semantics { contentDescription = if (settings == null) "Unpin $title" else "Remove $title" }) {
                Box(Modifier.size(14.dp, 2.dp).background(colors.onSurface))
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = 56.dp).background(colors.surface, shape)
        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)) {
        val actionsWidth = (1 + (if (settings == null) 0 else 1) + (if (count > 1) 2 else 0)) * 48
        if (maxWidth < actionsWidth.dp + 108.dp * LocalDensity.current.fontScale) {
            Column(Modifier.fillMaxWidth()) {
                label()
                Box(Modifier.align(Alignment.End)) { controls() }
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).padding(end = 8.dp)) { label() }
            controls()
        }
    }
}

@Composable
internal fun PhoneSectionSearch(query: String, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedTextField(query, change, Modifier.fillMaxWidth().padding(vertical = 10.dp),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = colors.surface,
            unfocusedBorderColor = colors.onSurfaceVariant.copy(alpha = .45f),
            unfocusedPlaceholderColor = colors.onSurfaceVariant.copy(alpha = .65f)),
        placeholder = { Text("Find a section") }, singleLine = true, shape = RoundedCornerShape(12.dp))
}

@Composable
internal fun PhoneAddSection(title: String, add: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 49.dp).background(colors.surface)
        .clickable(role = Role.Button, onClick = add)
        .semantics { contentDescription = "Add $title" }.padding(start = 16.dp, end = 17.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = 10.dp, top = 10.dp, bottom = 10.dp), fontWeight = FontWeight.SemiBold)
        Icon(painterResource(LocalLayoutIcons.current.plus), null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
}
