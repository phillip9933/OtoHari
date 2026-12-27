package app.otohari.listening

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlin.math.roundToInt

/** Browsing designs and trying finishes never writes to a playback preference.
 * Accepting the whole design becomes one undoable edit in the layout editor. */
@Composable
internal fun SkinDesigner(original: PlayerGrid, profile: LayoutTarget, television: Boolean, keepLayout: Boolean,
                          previewing: Boolean, preview: (PlayerGrid) -> Unit,
                          cancel: () -> Unit, use: (PlayerGrid) -> Unit) {
    val drafts = remember(original) { mutableStateMapOf<Pair<SkinPreset?, Boolean>, GridHistory>() }
    var preset by remember { mutableStateOf<SkinPreset?>(null) }
    var full by remember { mutableStateOf(!keepLayout) }
    var tab by remember { mutableIntStateOf(0) }
    var layer by remember { mutableStateOf("controls") }
    // Retain all design variants and the selected layer while GridEditor previews the draft.
    if (previewing) return
    val choice = preset
    val id = choice to (full && choice != null)
    val base = remember(id, original) {
        GridHistory(when {
            choice == null -> original
            full -> choice.create(profile.wide)
            else -> original.withSkin((original.skin ?: PlayerSkin()).restyled(choice.design))
        })
    }
    val history = drafts[id] ?: base
    val grid = history.grid
    val skin = grid.skin ?: PlayerSkin()
    fun change(next: PlayerGrid) { drafts[id] = history.edit(next) }
    fun update(next: PlayerSkin) = change(grid.withSkin(next))
    fun select(next: String) { layer = next; tab = 2 }
    val scale = LocalDensity.current.fontScale
    val size = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val wide = windowTarget(television).wide
    val short = with(LocalDensity.current) { !wide && size.height.toDp() < 640.dp }
    val crowded = with(LocalDensity.current) { size.width.toDp() < 352.dp * scale }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 332.dp * scale
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (compact) IconButton(cancel, Modifier.editorEntry(television)) {
                    Icon(painterResource(R.drawable.oh_x), "Cancel", tint = lettering)
                } else TextButton(cancel, Modifier.editorEntry(television)) { Text("Cancel", color = lettering) }
                Column(Modifier.weight(1f)) {
                    Text("Skin designer", color = lettering, maxLines = 1,
                        style = MaterialTheme.typography.titleMedium, overflow = TextOverflow.Ellipsis)
                    Text(profile.title, color = muted, maxLines = 2,
                        style = MaterialTheme.typography.labelMedium, overflow = TextOverflow.Ellipsis)
                }
                IconButton({ preview(grid) }) {
                    Icon(painterResource(R.drawable.oh_eye), "Preview", tint = lettering)
                }
                PrimaryButton({ use(grid) }, contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 14.dp)) {
                    Text("Use skin")
                }
            }
        }
        val canvas: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier.clip(RoundedCornerShape(18.dp)).background(panel), contentAlignment = Alignment.Center) {
                BoxWithConstraints(Modifier.aspectRatio(profile.ratio).clip(RoundedCornerShape(9.dp))
                    .pointerInput(grid) {
                        detectTapGestures { position ->
                            val x = position.x * 30 / size.width
                            val y = position.y * 40 / size.height
                            select(grid.tiles.sortedWith(compareByDescending<PlayerTile> { it.layer }
                                .thenByDescending { it.zIndex ?: 0 })
                                .firstOrNull { x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }
                                ?.field?.skinLayer ?: "background")
                        }
                    }) {
                    LayoutSample(grid, profile, Modifier.fillMaxSize(), phone = !television)
                    if (tab != 0) {
                        val dx = maxWidth / 30
                        val dy = maxHeight / 40
                        grid.tiles.filter { it.field.skinLayer == layer }.forEach {
                            Spacer(Modifier.absoluteOffset(dx * it.x, dy * it.y).size(dx * it.w, dy * it.h)
                                .border(1.dp, actionFill, RoundedCornerShape(4.dp)))
                        }
                    }
                }
            }
        }
        val inspector: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                SkinTabs(tab) { tab = it }
                // Keep the selected design and history in reach when the controls scroll.
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(choice?.title ?: if (tab == 0) "Player skins" else "My layout",
                        Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (tab == 0) TextButton({ preset = null }, Modifier.semantics { selected = choice == null }) {
                        Text("My layout", color = lime)
                    } else {
                        HistoryAction("Undo", history.canUndo) { drafts[id] = history.undo() }
                        HistoryAction("Redo", history.canRedo) { drafts[id] = history.redo() }
                    }
                }
                // Hold the scope steady while browsing and switching between designs.
                // On very short windows leave the scope in the scroll area for reachability.
                val pinScope = with(LocalDensity.current) { size.height.toDp() > 340.dp * scale }
                if (tab == 0 && pinScope) {
                    SkinScope(listOf("Full design", "Keep my layout"), if (full) 0 else 1) { full = it == 0 }
                    Spacer(Modifier.height(8.dp))
                }
                key(tab, if (tab == 2) layer else null) {
                    Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        when (tab) {
                            0 -> {
                                if (!pinScope) SkinScope(listOf("Full design", "Keep my layout"), if (full) 0 else 1) { full = it == 0 }
                                Text(if (full) "Start from a complete layout you can edit."
                                    else "Change only the surface and key finish.",
                                    color = muted, style = MaterialTheme.typography.bodySmall)
                                val columns = if (scale > 1.25f) 2 else 3
                                SkinPreset.entries.chunked(columns).forEach { row ->
                                    SkinRow(row.map { it.title }, row.indexOf(choice), { preset = row[it] }, columns) { i ->
                                        val sample = remember(row[i], profile) { row[i].create(profile.wide) }
                                        LayoutSample(sample, profile, Modifier.heightIn(max = if (short) 118.dp else 154.dp)
                                            .aspectRatio(profile.ratio).clip(RoundedCornerShape(8.dp)), phone = !television)
                                    }
                                }
                                if (grid.skin != null) SecondaryButton({ change(grid.withSkin(null)) }) {
                                    Text("Remove skin · keep positions")
                                }
                            }
                            1 -> {
                                Text("Choose a layer to edit. Lock a group to prevent changes.",
                                    color = muted, style = MaterialTheme.typography.bodySmall)
                                Column {
                                    for ((key, name) in PlayerSkin.layers) {
                                        val locked = key in skin.locks
                                        LayerRow(key, name, grid, skin, { select(key) }) {
                                            update(skin.copy(locks = if (locked) skin.locks - key else skin.locks + key))
                                        }
                                    }
                                }
                            }
                            else -> {
                                EditorChoice("Layer", PlayerSkin.layers.getValue(layer), PlayerSkin.layers.values.toList()) {
                                    select(PlayerSkin.layers.keys.elementAt(it))
                                }
                                if (layer in skin.locks) SecondaryButton({ update(skin.copy(locks = skin.locks - layer)) }) {
                                    Text("Unlock " + PlayerSkin.layers.getValue(layer))
                                } else if (layer != "background" && grid.tiles.none { it.field.skinLayer == layer }) {
                                    Text("Use Add item in the layout editor to add this layer.", color = muted)
                                } else {
                                    LayerStyle(grid, skin, layer, crowded, ::change, ::update)
                                    if (layer != "background") MoveLayer(grid, layer, ::change)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                }
            }
        }
        if (wide) Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            canvas(Modifier.weight(1f).fillMaxHeight())
            inspector(Modifier.weight(1.2f).fillMaxHeight())
        } else {
            canvas(Modifier.weight(1f).fillMaxWidth())
            inspector(Modifier.weight(if (scale > 1.25f || short) 2f else 1.45f).fillMaxWidth())
        }
    }
}

@Composable
private fun MoveLayer(grid: PlayerGrid, layer: String, change: (PlayerGrid) -> Unit) {
    val moves = remember(grid, layer) { listOf(-1 to 0, 0 to -1, 1 to 0, 0 to 1).map { grid.moveLayer(layer, it.first, it.second) } }
    if (moves.all { it == null }) {
        Text("No room to move this group. Resize items in the layout editor to make space.", color = muted,
            style = MaterialTheme.typography.bodySmall)
        return
    }
    EditorProperties("Move together") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            moves.forEachIndexed { i, next ->
                IconButton({ next?.let(change) }, enabled = next != null) {
                    Icon(painterResource(R.drawable.oh_arrow_left), listOf("Move left", "Move up", "Move right", "Move down")[i],
                        Modifier.rotate(i * 90f), tint = if (next == null) muted.copy(alpha = .4f) else lettering)
                }
            }
        }
    }
}

private fun String.skinName() = when (this) {
    "realistic" -> "Vinyl"
    "cd" -> "CD"
    "tape" -> "Cassette"
    else -> replaceFirstChar { it.uppercase() }
}

@Composable
private fun LayerStyle(grid: PlayerGrid, skin: PlayerSkin, layer: String, crowded: Boolean, change: (PlayerGrid) -> Unit,
                       update: (PlayerSkin) -> Unit) {
    when (layer) {
        "background" -> {
            PlayerSkin.surfaces.chunked(if (crowded) 2 else 4).forEach { row ->
                SkinRow(row.map { it.skinName() }, row.indexOf(skin.surface),
                    { update(skin.copy(surface = row[it])) }) {
                    SkinTexture(row[it], Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(7.dp)))
                }
            }
            if (skin.surface == "theme") BackdropControls(grid, change)
        }
        "media" -> {
            val tile = grid.item(PlayerField.Artwork) ?: return
            PlayerSkin.mediaTypes.chunked(3).forEach { row ->
                SkinRow(row.map { it.skinName() }, row.indexOf(skin.media), { update(skin.copy(media = row[it])) }) { i ->
                    Box(Modifier.size(62.dp).clip(RoundedCornerShape(7.dp))) {
                        SkinArtwork(skin.copy(media = row[i]), tile)
                    }
                }
            }
            if (skin.media == "original") Text("Uses the existing artwork settings in Edit item.", color = muted)
            else EditorProperties("Artwork") {
                EditorSlider("Cover zoom", skin.zoom.toFloat(), 100f..200f, skin.zoom.toString() + "%") {
                    update(skin.copy(zoom = it.roundToInt()))
                }
                if (skin.media in listOf("tape", "cd", "realistic"))
                    EditorSwitch("Spin while playing", skin.spin) { update(skin.copy(spin = it)) }
                if (skin.media == "realistic") EditorSwitch("Picture disc", tile.artwork.fullRecord) {
                    grid.putting(tile.copy(artwork = tile.artwork.copy(recordCoverage = if (it) "full" else "label")))?.let(change)
                }
            }
        }
        "card" -> {
            PlayerSkin.cards.chunked(3).forEach { row ->
                SkinRow(row.map { it.skinName() }, row.indexOf(skin.card), { update(skin.copy(card = row[it])) }, 3) {
                    val frame = Modifier.fillMaxWidth().height(44.dp)
                    if (row[it] == "none") Box(frame, contentAlignment = Alignment.Center) {
                        Icon(painterResource(R.drawable.oh_minus), null, tint = muted)
                    } else CardSample(row[it], frame)
                }
            }
            val names = InfoStyle.entries.map { it.name }
            val current = grid.tiles.filter { it.field.metadata }.map { it.infoStyle?.name ?: "Follow player" }.distinct()
            EditorChoice("Track lettering", current.singleOrNull() ?: "Mixed", names) {
                change(grid.skin(text = InfoStyle.entries[it]))
            }
        }
        "controls" -> {
            var center by remember { mutableStateOf(false) }
            SkinScope(listOf("Playback keys", "Play / pause"), if (center) 1 else 0) { center = it == 1 }
            val active = if (center) skin.center else skin.keys
            val tile = grid.transportKeys.firstOrNull { it.field.centerKey }
            PlayerSkin.finishes.chunked(if (crowded) 2 else 4).forEach { row ->
                SkinRow(row.map { it.skinName() }, row.indexOf(active), {
                    update(if (center) skin.copy(center = row[it]) else skin.copy(keys = row[it]))
                }) { i ->
                    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        if (row[i] == "original") Icon(painterResource(R.drawable.oh_play_filled), null, tint = lettering)
                        else DeckFaceplate(DeckKey(DeckKeyStyle.Round, null, tile, row[i], skin.depth, skin.lamp)) {
                            Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(16.dp), tint = it)
                        }
                    }
                }
            }
            if (center) TextButton({ update(skin.copy(center = null)) }, enabled = skin.center != null) {
                Text("Match playback keys")
            }
            val finish = skin.center ?: skin.keys
            if (finish != "original" || skin.keys != "original") EditorProperties("Touch response") {
                if (finish != "original") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(74.dp)) {
                            DeckButton(DeckKey(DeckKeyStyle.Round, null, tile, finish, skin.depth, skin.lamp),
                                "Test button travel", click = {}) {
                                Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(20.dp), tint = it)
                            }
                        }
                        Text("Press to try the feel", Modifier.padding(start = 12.dp), color = muted)
                    }
                    if (finish !in listOf("flat", "glass"))
                        EditorSwitch("Indicator light", skin.lamp) { update(skin.copy(lamp = it)) }
                }
                EditorSlider("Key travel", skin.depth.toFloat(), 0f..5f, skin.depth.toString()) {
                    update(skin.copy(depth = it.roundToInt()))
                }
            }
            if (grid.transportKeys.any { it.appearance.buttonColor != null })
                Text("Individual button colors take priority. Change them in Edit item.", color = muted)
        }
        "shortcuts" -> Text("Move shortcuts together here. Use Edit item to customize each button.", color = muted)
    }
}

@Composable
private fun SkinTabs(tab: Int, choose: (Int) -> Unit) {
    Box {
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = muted.copy(alpha = .22f))
        Row(Modifier.fillMaxWidth()) {
            listOf("Designs", "Layers", "Style").forEachIndexed { index, title ->
                val current = index == tab
                Box(Modifier.weight(1f).heightIn(min = 48.dp).semantics { selected = current }
                    .clickable(role = Role.Tab) { choose(index) }, contentAlignment = Alignment.Center) {
                    Text(title, Modifier.padding(vertical = 8.dp), color = if (current) lime else muted,
                        style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
                    if (current) Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth(.66f)
                        .height(3.dp).background(lime, RoundedCornerShape(3.dp)))
                }
            }
        }
    }
}

@Composable
private fun HistoryAction(title: String, enabled: Boolean, act: () -> Unit) {
    TextButton(act, enabled = enabled, contentPadding = PaddingValues(horizontal = 8.dp),
        modifier = Modifier.heightIn(min = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = lime, disabledContentColor = muted.copy(alpha = .55f))) {
        Text(title)
    }
}

@Composable
private fun SkinScope(names: List<String>, current: Int, choose: (Int) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Row(Modifier.fillMaxWidth().background(phoneRaised, shape).padding(3.dp)) {
        names.forEachIndexed { i, title ->
            val active = current == i
            Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                .background(if (active) panel else Color.Transparent)
                .semantics { selected = active }.clickable(role = Role.RadioButton) { choose(i) }
                .padding(horizontal = 5.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center) {
                if (active) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(16.dp), tint = lime)
                else Spacer(Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(title, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center,
                    color = if (active) lettering else muted)
            }
        }
    }
}

@Composable
private fun LayerRow(layer: String, name: String, grid: PlayerGrid, skin: PlayerSkin,
                     open: () -> Unit, toggle: () -> Unit) {
    val locked = layer in skin.locks
    val count = grid.tiles.count { it.field.skinLayer == layer }
    val summary = when (layer) {
        "media" -> skin.media.skinName()
        "background" -> skin.surface.skinName()
        "controls" -> skin.keys.skinName()
        "card" -> skin.card.skinName()
        else -> if (count == 1) "1 item" else "$count items"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 64.dp).clickable(role = Role.Button, onClick = open)
            .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(42.dp).clip(RoundedCornerShape(9.dp)).background(phoneRaised),
                contentAlignment = Alignment.Center) {
                val art = grid.item(PlayerField.Artwork)
                when {
                    layer == "media" && art != null -> SkinArtwork(skin, art)
                    layer == "card" && skin.card != "none" -> CardSample(skin.card, Modifier.size(38.dp, 28.dp))
                    layer == "background" -> SkinTexture(skin.surface)
                    layer == "controls" && skin.keys != "original" ->
                        DeckFaceplate(DeckKey(DeckKeyStyle.Round, null, skinKey = skin.keys)) {
                            Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(14.dp), tint = it)
                        }
                    else -> Icon(painterResource(when (layer) {
                        "controls" -> R.drawable.oh_play
                        "media" -> R.drawable.oh_disc_3
                        "card" -> R.drawable.oh_panel_bottom
                        else -> R.drawable.oh_layout_grid
                    }), null, Modifier.size(21.dp), tint = muted)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(name, color = lettering, style = MaterialTheme.typography.titleSmall)
                Text(if (layer != "background" && count == 0) "No items" else summary, color = muted,
                    style = MaterialTheme.typography.bodySmall)
            }
            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
        }
        IconToggleButton(locked, { toggle() }, Modifier.semantics {
            contentDescription = (if (locked) "Unlock " else "Lock ") + name
            stateDescription = if (locked) "Locked" else "Unlocked"
        }) {
            val color = if (locked) lime else muted
            Canvas(Modifier.size(22.dp)) {
                val u = size.width / 24
                drawRoundRect(color, Offset(4 * u, 10 * u), Size(16 * u, 11 * u), CornerRadius(2 * u),
                    style = Stroke(1.8f * u))
                val shackle = Path().apply {
                    moveTo(7 * u, 10 * u)
                    lineTo(7 * u, 7 * u)
                    cubicTo(7 * u, .6f * u, 17 * u, .6f * u, 17 * u, 7 * u)
                    if (locked) lineTo(17 * u, 10 * u)
                }
                drawPath(shackle, color, style = Stroke(1.8f * u, cap = StrokeCap.Round))
                if (locked) drawCircle(color, 1.6f * u, Offset(12 * u, 15.5f * u))
            }
        }
    }
    HorizontalDivider(Modifier.padding(start = 54.dp), color = muted.copy(alpha = .18f))
}

@Composable
private fun SkinRow(names: List<String>, current: Int, choose: (Int) -> Unit, columns: Int = names.size,
                    sample: @Composable (Int) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        names.forEachIndexed { i, name ->
            val active = i == current
            val shape = RoundedCornerShape(12.dp)
            var focus by remember { mutableStateOf(false) }
            Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(shape)
                .onFocusChanged { focus = it.isFocused }.semantics { selected = active }
                .clickable(role = Role.RadioButton) { choose(i) },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().clip(shape).background(phoneRaised)
                    .border(if (focus) 3.dp else 2.dp, if (focus) lettering else if (active) lime else Color.Transparent, shape)
                    .padding(5.dp), contentAlignment = Alignment.Center) {
                    sample(i)
                    if (active) Icon(painterResource(R.drawable.oh_check), null,
                        Modifier.align(Alignment.TopEnd).size(18.dp).background(actionFill, RoundedCornerShape(9.dp))
                            .padding(3.dp), tint = actionInk)
                }
                Text(name, Modifier.padding(top = 5.dp, bottom = 2.dp), textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.labelMedium, color = if (active) lime else lettering)
            }
        }
        repeat(columns - names.size) { Spacer(Modifier.weight(1f)) }
    }
}
