package app.otohari.listening

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*

/** Each row comes from the actual geometry, so a shuffle key sitting beside
 * the transport travels with it even though it has a different style scope. */
@Composable
internal fun StackSections(grid: PlayerGrid, band: Set<String>, select: (Set<String>) -> Unit,
                           change: (PlayerGrid) -> Unit) {
    val rows = remember(grid) { grid.stackRows() }
    val skin = grid.skin ?: PlayerSkin()
    val moves = remember(grid) { rows.indices.map { grid.moveStack(it, 1) } }
    Text(if (moves.all { it == null }) "No sections can trade places. Check for locked or overlapping items."
        else "Move a row with all its controls. Locked rows stay in place.",
        color = muted, style = MaterialTheme.typography.bodySmall)
    rows.forEachIndexed { index, ids ->
        val tiles = grid.tiles.filter { it.id in ids }.sortedBy { it.x }
        val locked = tiles.any { grid.locked(it.field) }
        val layer = PlayerSkin.layers.keys.first { key -> tiles.any { it.field.skinLayer == key } }
        val name = if (tiles.size == 1) tiles.first().editorTitle else PlayerSkin.layers.getValue(layer)
        val active = band == ids
        val shape = RoundedCornerShape(14.dp)
        Row(Modifier.fillMaxWidth().clip(shape)
            .background(if (active) lime.copy(alpha = .09f) else phoneRaised)
            .border(if (active) 2.dp else 1.dp, if (active) lime else muted.copy(alpha = .22f), shape)
            .padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).heightIn(min = 60.dp).semantics { selected = active }
                .clickable(role = Role.Button) { select(ids) }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                SectionThumbnail(layer, grid, skin)
                Column(Modifier.padding(horizontal = 8.dp)) {
                    Text(name, color = if (active) lime else lettering, style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (locked || tiles.size > 1) Text(if (locked) "Locked" else tiles.joinToString(" · ") { it.editorTitle },
                        color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            for (up in listOf(true, false)) {
                // Swapping with the preceding row is the same as moving that row down.
                val next = moves.getOrNull(if (up) index - 1 else index)
                val direction = if (up) "up" else "down"
                IconButton({ if (next != null) { select(ids); change(next) } },
                    modifier = Modifier.size(48.dp), enabled = next != null) {
                    Icon(painterResource(R.drawable.oh_arrow_left), "Move section ${index + 1} $direction",
                        Modifier.rotate(if (up) 90f else -90f),
                        tint = if (next != null) lettering else muted.copy(alpha = .42f))
                }
            }
        }
    }
}

private enum class RemixOption(val id: String, val title: String, val layer: String) {
    Surface("surface", "Background", "background"),
    Card("card", "Track card", "card"),
    Keys("keys", "Playback buttons", "controls"),
    Record("record", "Record artwork", "media"),
    Arm("arm", "Tonearm motion", "media");

    fun locked(grid: PlayerGrid): Boolean {
        if (layer in grid.skin?.locks.orEmpty()) return true
        if (this != Card) return false
        val area = TrackCardBounds.of(grid.tiles) ?: return false
        return grid.tiles.any { it in area && grid.locked(it.field) }
    }

    fun applies(grid: PlayerGrid): Boolean {
        val art = grid.item(PlayerField.Artwork)?.artwork
        val media = grid.skin?.media ?: "original"
        return when (this) {
            Surface -> true
            Card -> grid.tiles.any { it.field.skinLayer == layer && it.rim == null }
            Keys -> grid.transportKeys.any { !it.individualKey && (!it.field.centerKey || grid.skin?.center == null) }
            Record -> art != null && (media == "realistic" || (media == "original" && art.style == "turntable"))
            Arm -> art != null && media == "realistic"
        }
    }
}

// Null leaves skin defaults in effect. An explicit empty recipe hides every quick control.
private fun PlayerGrid.exposedOptions() = studio.remix ?: if (skin == null) emptyList() else
    RemixOption.entries.filter { it.applies(this) }.map { it.id }

private fun PlayerGrid.listenerOptions(): List<RemixOption> {
    val exposed = exposedOptions()
    return RemixOption.entries.filter { it.id in exposed && !it.locked(this) && it.applies(this) }
}

internal fun PlayerGrid.hasRemix() = listenerOptions().isNotEmpty()

@Composable
internal fun RemixControls(grid: PlayerGrid, change: (PlayerGrid) -> Unit) {
    var designer by remember { mutableStateOf(!grid.hasRemix()) }
    SkinScope(listOf("Listener", "Designer"), if (designer) 1 else 0) { designer = it == 1 }
    if (!designer) {
        ListenerControls(grid, change)
        TextButton({ designer = true }) { Text("Edit available controls") }
        return
    }
    val studio = grid.studio
    val exposed = grid.exposedOptions()
    Text("Let listeners change", color = lettering, style = MaterialTheme.typography.titleMedium)
    Text("These choices appear in the layout library. The original layout stays intact.",
        color = muted, style = MaterialTheme.typography.bodySmall)
    Column {
        for (option in RemixOption.entries.filter { it.applies(grid) }) {
            if (option.locked(grid)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(option.title, Modifier.weight(1f), color = muted)
                    Text("Locked", color = muted, style = MaterialTheme.typography.labelSmall)
                }
            } else EditorSwitch(option.title, option.id in exposed) { enabled ->
                val next = if (enabled) exposed + option.id else exposed - option.id
                change(grid.withStudio(studio.copy(remix = next)))
            }
        }
    }
    if (grid.transportKeys.isNotEmpty() && !RemixOption.Keys.locked(grid) && !RemixOption.Keys.applies(grid)) {
        Text("Playback buttons use individual finishes. Return the keys to the layout default to let listeners change them.",
            color = muted, style = MaterialTheme.typography.bodySmall)
    }
    if (studio.remix != null) TextButton({ change(grid.withStudio(studio.copy(remix = null))) }) {
        Text("Restore default controls")
    }
    if (grid.hasRemix()) SecondaryButton({ designer = false }, Modifier.fillMaxWidth()) {
        Text("Try listener controls")
    }
}

/** Library and editor use one constrained, non-destructive set of quick changes. */
@Composable
internal fun ListenerControls(grid: PlayerGrid, change: (PlayerGrid) -> Unit) {
    val options = grid.listenerOptions()
    val skin = grid.skin ?: PlayerSkin()
    fun update(next: PlayerSkin) { if (next != skin) change(grid.withSkin(next)) }
    if (options.isEmpty()) Text("Choose the controls to show in Designer.", color = muted)
    options.forEach { option ->
        if (option != RemixOption.Arm) Text(option.title, color = lettering, style = MaterialTheme.typography.titleSmall)
        when (option) {
            RemixOption.Surface, RemixOption.Keys -> BoxWithConstraints(Modifier.fillMaxWidth()) {
                val crowded = maxWidth < 296.dp * LocalDensity.current.fontScale
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (option == RemixOption.Surface) SurfaceSwatches(grid, skin, crowded, change)
                    else {
                        if (grid.transportKeys.any { it.individualKey || (it.field.centerKey && skin.center != null) })
                            Text("Buttons with individual finishes keep their look.", color = muted,
                                style = MaterialTheme.typography.bodySmall)
                        FinishSwatches(skin, skin.keys, null, crowded) { update(skin.copy(keys = it)) }
                    }
                }
            }
            RemixOption.Card -> CardSwatches(skin, ::update)
            RemixOption.Record -> grid.item(PlayerField.Artwork)?.let { tile ->
                SkinScope(listOf("Full disc", "Label only"), if (tile.artwork.fullRecord) 0 else 1) {
                    val art = tile.artwork.copy(recordCoverage = if (it == 0) "full" else "label")
                    grid.putting(tile.copy(artwork = art))?.let(change)
                }
            }
            RemixOption.Arm -> EditorSwitch("Tonearm follows the song", grid.studio.followArm) {
                change(grid.withStudio(grid.studio.copy(followArm = it)))
            }
        }
    }
}
