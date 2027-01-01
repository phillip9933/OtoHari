package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*

/** One temporary selection per style session. The preview and the list use
 * the same original tile IDs, including numbered captions and compound keys. */
@Composable
internal fun StyleSelection(
    grid: PlayerGrid, selected: Set<String>, select: (Set<String>) -> Unit, change: (PlayerGrid) -> Unit
) {
    val available = remember(grid) { grid.tiles.filterNot { grid.locked(it.field) }.map { it.id }.toSet() }
    if (available.isEmpty()) {
        Text("All items are locked. Unlock a section to edit its items.", color = muted)
        SavedSelections(grid, emptySet(), available, select, change)
        return
    }
    var picking by remember { mutableStateOf(false) }
    if (picking) PickStyleItems(grid, selected, { picking = false }) {
        select(it)
        picking = false
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SecondaryButton({ picking = true }, Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) {
            Text("Choose items")
        }
        if (available == selected) TextButton({ select(emptySet()) }) { Text("Clear selection", color = lime) }
        else TextButton({ select(available) }) { Text("Select all", color = lime) }
    }
    SavedSelections(grid, selected, available, select, change)
    val parts = grid.tiles.filter { it.id in selected && it.id in available }
    if (parts.isEmpty()) {
        Text("Tap the preview or pick a set below. Save a group to use the same selection again. Locked items stay as they are.",
            color = muted, style = MaterialTheme.typography.bodyMedium)
        Column {
            for ((name, tiles) in listOf(
                "LCD items" to grid.tiles.filter { it.rim == null && it.field.supportsLcd && it.rotary != true },
                "Text" to grid.tiles.filter { it.field.metadata },
                "Buttons" to grid.tiles.filter { it.field.button },
                "Repeat and shuffle" to grid.tiles.filter { it.field in setOf(PlayerField.Modes, PlayerField.Repeat, PlayerField.Shuffle) },
                "Transport" to grid.transportKeys,
                "Shortcuts" to grid.tiles.filter { it.field.skinLayer == "shortcuts" && it.field.button }
            )) {
                val ids = tiles.map { it.id }.toSet().intersect(available)
                if (ids.isNotEmpty()) TextButton({ select(ids) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text(name, Modifier.weight(1f), color = lettering)
                    Text(ids.size.toString(), color = muted)
                }
            }
        }
        return
    }
    Text(parts.joinToString(" · ") { it.editorTitle }, color = muted,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodySmall)
    val displays = parts.filter { it.rim == null && it.field.supportsLcd && it.rotary != true }
    val captions = parts.filter { it.field.metadata }
    val currentPanel = grid.skin?.lcdCard
    val panelBounds = if (currentPanel == null) null else TrackCardBounds.of(grid.tiles)
    val buttons = parts.filter { it.field.button && (panelBounds == null || it !in panelBounds) }
    if (displays.isNotEmpty()) {
        val onGrid = parts.filter { it.rim == null }.map { it.id }.toSet()
        val wholeCard = grid.selectedCard(onGrid) != null
        val panels = displays.map {
            it.lcd ?: if (panelBounds != null && it in panelBounds) currentPanel else null
        }.distinct()
        Text(if (wholeCard) "LCD · Full track card" else "LCD panel · " + displays.size,
            color = lettering, style = MaterialTheme.typography.titleSmall)
        val colors = LcdPanel.entries
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth < 296.dp * androidx.compose.ui.platform.LocalDensity.current.fontScale) 2 else 4
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (row in colors.chunked(columns)) {
                    SkinRow(row.map { it.name }, row.indexOf(panels.singleOrNull()), {
                        change(grid.styleDisplay(onGrid, row[it]))
                    }) { i ->
                        val tint = row[i]
                        Box(Modifier.fillMaxWidth().height(40.dp).background(rgb(tint.surface), RoundedCornerShape(8.dp)),
                            contentAlignment = Alignment.Center) {
                            Text("3:42", color = rgb(tint.ink), fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
        Text(if (wholeCard) "One finish covers the card, including its buttons. Other selected displays use the same color."
            else "Matching panels join where their edges touch.",
            color = muted, style = MaterialTheme.typography.bodySmall)
        if (displays.any { it.lcd != null } || wholeCard && currentPanel != null)
            TextButton({ change(grid.styleDisplay(onGrid, null)) }) {
                Text(if (wholeCard && currentPanel != null) "Remove LCD finish" else "Clear selected panels")
            }
    }
    if (captions.isNotEmpty()) {
        val ids = captions.map { it.id }.toSet()
        EditorProperties("Text · " + ids.size) {
            ArtChoices(captions.first(), captions.map { it.typeArt }.distinct().size > 1) { styled ->
                change(grid.styleItems(ids) { it.copy(typeArt = styled.typeArt) })
            }
            if (captions.any { it.rim == null && (it.lcd != null || (panelBounds != null && it in panelBounds)) }) {
                Text("LCD panels keep their own colors.", color = muted, style = MaterialTheme.typography.bodySmall)
            } else {
                val values = listOf("Follow player") + InfoStyle.entries.map { it.name }
                EditorChoice("Text style", captions.common { it.infoStyle?.name ?: values.first() }, values) { i ->
                    change(grid.styleItems(ids) { it.copy(infoStyle = InfoStyle.entries.getOrNull(i - 1)) })
                }
            }
            val sizes = listOf("Small", "Normal", "Large")
            EditorChoice("Text size", captions.common { it.appearance.textSize?.replaceFirstChar(Char::uppercase) ?: "Normal" },
                sizes) { i ->
                change(grid.styleItems(ids) { it.copy(appearance = it.appearance.copy(textSize = sizes[i].lowercase())) })
            }
            val straight = captions.filter { it.rim == null }
            if (straight.size < captions.size)
                Text("Text on the artwork follows its edge. Adjust its distance in Edit item.",
                    color = muted, style = MaterialTheme.typography.bodySmall)
            if (straight.isEmpty()) return@EditorProperties
            val positionsById = straight.map { it.id }.toSet()
            EditorChoice("Horizontal alignment", straight.common { it.align.name }, TileAlign.entries.map { it.name }) { i ->
                change(grid.styleItems(positionsById) { it.copy(align = TileAlign.entries[i]) })
            }
            val vertical = listOf("Automatic", "Top", "Center", "Bottom")
            val positions = listOf(null, "start", "center", "end")
            EditorChoice("Vertical alignment", straight.common { vertical[positions.indexOf(it.appearance.vAlign)] },
                vertical) { i ->
                change(grid.styleItems(positionsById) { it.copy(appearance = it.appearance.copy(vAlign = positions[i])) })
            }
        }
    }
    if (buttons.isNotEmpty()) {
        val ids = buttons.map { it.id }.toSet()
        EditorProperties("Buttons · " + ids.size) {
            val canKeepCenter = buttons.any { it.field.centerKey } && buttons.any { !it.field.centerKey }
            var keepCenter by remember(ids) { mutableStateOf(false) }
            val targets = if (keepCenter) buttons.filterNot { it.field.centerKey } else buttons
            val targetsById = targets.map { it.id }.toSet()
            if (canKeepCenter) EditorSwitch("Keep play / pause finish", keepCenter) { keepCenter = it }
            ArtChoices(targets.first(), targets.map { it.keyArt }.distinct().size > 1) { styled ->
                change(grid.styleItems(targetsById) { it.copy(keyArt = styled.keyArt) })
            }
            val plain = targets.filter { it.keyArt == null }
            if (plain.isNotEmpty()) {
                val faces = plain.map { it.appearance.buttonColor }.distinct()
                KeyColor("Key color", faces.singleOrNull(), mixed = faces.size > 1) { color ->
                    change(grid.styleItems(plain.map { it.id }.toSet()) { it.copy(appearance = it.appearance.copy(buttonColor = color)) })
                }
            }
            if (plain.size < targets.size)
                Text("Choose Layout default to change a finished key’s color or shape.", color = muted,
                    style = MaterialTheme.typography.bodySmall)
            val icons = targets.map { it.appearance.buttonIconColor }.distinct()
            KeyColor("Icon color", icons.singleOrNull(), mixed = icons.size > 1) { color ->
                change(grid.styleItems(targetsById) { it.copy(appearance = it.appearance.copy(buttonIconColor = color)) })
            }
            val originals = plain.filterNot { it.inheritsFinish(grid.skin) }
            if (originals.size < plain.size) {
                Text("Using Playback finish", color = muted, style = MaterialTheme.typography.bodySmall)
                TextButton({ change(grid.styleItems(targetsById) {
                    if (it.inheritsFinish(grid.skin)) it.copy(appearance = it.appearance.copy(customKey = true)) else it
                }) }) { Text("Customize playback buttons") }
            }
            if (originals.isNotEmpty()) {
                val styles = listOf("Follow player") + DeckKeyStyle.entries.map { it.key.propertyTitle() }
                EditorChoice("Button style", originals.common { it.buttonStyle?.key?.propertyTitle() ?: styles.first() }, styles) { i ->
                    change(grid.styleItems(originals.map { it.id }.toSet()) { it.copy(buttonStyle = DeckKeyStyle.entries.getOrNull(i - 1)) })
                }
            }
        }
    }
    if (panelBounds != null && parts.any { it.field.button && it in panelBounds })
        Text("Buttons on the LCD follow its colors.", color = muted, style = MaterialTheme.typography.bodySmall)
    val movable = parts.filter { it.rim == null }
    if (movable.isNotEmpty()) MoveItems(grid, movable, null, change)
}

private fun List<PlayerTile>.common(name: (PlayerTile) -> String) = map(name).distinct().singleOrNull() ?: "Mixed"

@Composable
private fun PickStyleItems(grid: PlayerGrid, initial: Set<String>, cancel: () -> Unit, use: (Set<String>) -> Unit) {
    var chosen by remember { mutableStateOf(initial) }
    val sorted = remember(grid) { grid.tiles.sortedWith(compareBy({ it.y }, { it.x })) }
    AlertDialog(onDismissRequest = cancel, title = { Text("Choose items") }, text = {
        LazyColumn {
            items(sorted, key = { it.id }) { tile ->
                val locked = grid.locked(tile.field)
                val checked = tile.id in chosen
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .toggleable(checked, enabled = !locked, role = Role.Checkbox) {
                        chosen = if (it) chosen + tile.id else chosen - tile.id
                    }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, onCheckedChange = null, enabled = !locked)
                    Text(tile.editorTitle, Modifier.weight(1f).padding(horizontal = 10.dp))
                    if (locked) Text("Locked", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }, confirmButton = { TextButton({ use(chosen) }) { Text("Done (" + chosen.size + ")") } },
        dismissButton = { TextButton(cancel) { Text("Cancel") } })
}

/** Groups save tile IDs, never style copies. Recall intersects the current
 * layout so temporarily locked members will return after unlocking. */
@Composable
private fun SavedSelections(grid: PlayerGrid, selected: Set<String>, available: Set<String>,
                            select: (Set<String>) -> Unit, change: (PlayerGrid) -> Unit) {
    val groups = grid.studio.groups
    if (groups.isEmpty() && selected.isEmpty()) return
    var naming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }
    if (naming) {
        var name by remember { mutableStateOf("") }
        val existing = groups.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
        val locked = existing?.items?.any { it !in available } == true
        val next = remember(grid, selected, name) {
            if (locked || name.isBlank()) null else grid.saveGroup(existing?.name ?: name, selected)
        }
        Dialog(onDismissRequest = { naming = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.padding(horizontal = 16.dp).widthIn(max = 420.dp).fillMaxWidth(),
                color = panel, contentColor = lettering, shape = RoundedCornerShape(20.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Save group", style = MaterialTheme.typography.titleLarge)
                    OutlinedTextField(name, { if (it.length <= 32) name = it }, Modifier.fillMaxWidth(), singleLine = true,
                        shape = RoundedCornerShape(12.dp), label = { Text("Group name") }, isError = name.isNotBlank() && next == null)
                    Text(when {
                        locked -> "This group has locked items. Choose a different name."
                        existing != null -> "Replace the selection in “${existing.name}”?"
                        groups.size >= 12 -> "This layout has 12 groups. Replace one or delete a group first."
                        name.isNotBlank() && next == null -> "Choose a different group name."
                        else -> "Your selection stays with this layout."
                    }, color = muted, style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                        TextButton({ naming = false }) { Text("Cancel") }
                        PrimaryButton({ next?.let(change); naming = false }, enabled = next != null) {
                            Text(if (existing == null) "Save" else "Replace group")
                        }
                    }
                }
            }
        }
    }
    deleting?.let { name ->
        AlertDialog(onDismissRequest = { deleting = null }, title = { Text("Delete “$name”?") },
            text = { Text("The items and their styles will stay in the layout.") },
            confirmButton = { TextButton({ change(grid.removeGroup(name)); deleting = null }) { Text("Delete") } },
            dismissButton = { TextButton({ deleting = null }) { Text("Cancel") } })
    }
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (groups.isNotEmpty()) Text("Saved groups", Modifier.weight(1f), color = lettering,
                style = MaterialTheme.typography.titleSmall)
            if (selected.isNotEmpty()) TextButton({ naming = true }) {
                Icon(painterResource(R.drawable.oh_layout_grid), null, Modifier.size(18.dp), tint = lime)
                Text("Save group", Modifier.padding(start = 8.dp), color = lime)
            }
        }
        groups.forEach { group ->
            val eligible = group.items.intersect(available)
            val active = eligible.isNotEmpty() && eligible == selected
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ select(eligible) }, Modifier.weight(1f).heightIn(min = 48.dp)
                    .semantics { this.selected = active }, enabled = eligible.isNotEmpty()) {
                    if (active) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(18.dp), tint = lime)
                    Text(group.name, Modifier.weight(1f).padding(horizontal = 8.dp),
                        color = if (active) lime else if (eligible.isEmpty()) muted else lettering, maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    Text(when (eligible.size) {
                        0 -> "Locked"
                        group.items.size -> eligible.size.toString()
                        else -> "${eligible.size} of ${group.items.size}"
                    }, color = muted, style = MaterialTheme.typography.labelMedium)
                }
                IconButton({ deleting = group.name }, Modifier.size(48.dp)) {
                    Icon(painterResource(R.drawable.oh_trash), "Delete group ${group.name}", Modifier.size(18.dp), tint = muted)
                }
            }
        }
    }
}
