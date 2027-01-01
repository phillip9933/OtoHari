package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.draw.clipToBounds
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
import androidx.compose.ui.platform.testTag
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlin.math.roundToInt

private enum class StylePage { Sections, Details, Selection, Stack, Remix }

/** Browsing designs and trying finishes never writes to a playback preference.
 * Accepting the whole design becomes one undoable edit in the layout editor. */
@Composable
internal fun SkinDesigner(original: PlayerGrid, profile: LayoutTarget, television: Boolean,
                          previewing: Boolean, preview: (PlayerGrid) -> Unit,
                          cancel: () -> Unit, use: (PlayerGrid) -> Unit) {
    var history by remember(original) { mutableStateOf(GridHistory(original)) }
    var page by remember { mutableStateOf(StylePage.Sections) }
    var layer by remember { mutableStateOf("controls") }
    var picks by remember(original) { mutableStateOf(emptySet<String>()) }
    var band by remember(original) { mutableStateOf(emptySet<String>()) }
    if (previewing) return
    val snapshot = history
    val grid = snapshot.grid
    val skin = grid.skin ?: PlayerSkin()
    val opening = remember(profile) { mutableStateOf(CropOpening()) }
    fun change(next: PlayerGrid) { history = history.edit(next) }
    fun update(next: PlayerSkin) { history = snapshot.edit(grid.withSkin(next)) }
    fun select(next: String) { layer = next; page = StylePage.Details }
    val selected = remember(grid, picks) {
        picks.filterTo(mutableSetOf()) { id -> grid.item(id)?.let { !grid.locked(it.field) } == true }
    }
    BackHandler(page != StylePage.Sections) { page = StylePage.Sections }
    val scale = LocalDensity.current.fontScale
    val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val wide = windowTarget(television).wide
    val short = with(LocalDensity.current) { !wide && window.height.toDp() < 640.dp }
    val crowded = with(LocalDensity.current) { window.width.toDp() < 352.dp * scale }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val compact = maxWidth < 332.dp * scale
            val split = !television && maxWidth < 96.dp + 184.dp * scale
            val tight = split && maxWidth < 154.dp * scale
            val destination = @Composable { modifier: Modifier ->
                Text(profile.title, modifier, color = muted, maxLines = 2,
                    style = if (tight) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium,
                    overflow = TextOverflow.Ellipsis)
            }
            val confirm = @Composable {
                PrimaryButton({ use(grid) }, contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 14.dp)) {
                    Text("Use changes")
                }
            }
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (compact) IconButton(cancel, Modifier.editorEntry(television)) {
                        Icon(painterResource(R.drawable.oh_x), "Cancel", tint = lettering)
                    } else TextButton(cancel, Modifier.editorEntry(television)) { Text("Cancel", color = lettering) }
                    Column(Modifier.weight(1f)) {
                        Text("Player style", color = lettering, maxLines = 1,
                            style = MaterialTheme.typography.titleMedium, overflow = TextOverflow.Ellipsis)
                        if (!split) destination(Modifier)
                    }
                    IconButton({ preview(grid) }) {
                        Icon(painterResource(R.drawable.oh_eye), "Preview", tint = lettering)
                    }
                    if (!split) confirm()
                }
                if (split) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    destination(Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    confirm()
                }
            }
        }
        val canvas: @Composable (Modifier) -> Unit = { modifier ->
            Box(modifier.clip(RoundedCornerShape(18.dp)).background(panel), contentAlignment = Alignment.Center) {
                BoxWithConstraints(Modifier.aspectRatio(profile.ratio).clip(RoundedCornerShape(9.dp))
                    .testTag("skin-group-canvas").pointerInput(grid, profile, page, selected) {
                        detectTapGestures { position ->
                            // Tap positions are local to the scaled preview, not the window.
                            val x = position.x * 30 / this.size.width
                            val y = position.y * 40 / this.size.height
                            val width = size.width.toFloat()
                            val height = size.height.toFloat()
                            val hit = grid.tiles.firstOrNull {
                                it.rim != null && grid.rimFrame(it, width, height, profile.sampleDensity(width))
                                    ?.contains(position.x, position.y) == true
                            } ?: grid.tiles.sortedWith(compareByDescending<PlayerTile> { it.layer }
                                .thenByDescending { it.zIndex ?: 0 })
                                .firstOrNull { it.rim == null && x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }
                            if (page == StylePage.Selection) {
                                if (hit != null && !grid.locked(hit.field))
                                    picks = if (hit.id in selected) selected - hit.id else selected + hit.id
                            } else if (page == StylePage.Stack) {
                                if (hit != null) band = grid.stackRows().firstOrNull { hit.id in it }.orEmpty()
                            } else if (page != StylePage.Remix) select(hit?.field?.skinLayer ?: "background")
                        }
                    }) {
                    CompositionLocalProvider(LocalCropOpening provides opening) {
                        LayoutSample(grid, profile, Modifier.fillMaxSize(), phone = !television)
                    }
                    if (page != StylePage.Sections && page != StylePage.Remix) {
                        val dx = maxWidth / 30
                        val dy = maxHeight / 40
                        grid.tiles.filter {
                            when (page) {
                                StylePage.Selection -> it.id in selected
                                StylePage.Stack -> it.id in band
                                else -> it.field.skinLayer == layer
                            }
                        }.forEach { tile ->
                            if (tile.rim == null) {
                                Spacer(Modifier.absoluteOffset(dx * tile.x, dy * tile.y).size(dx * tile.w, dy * tile.h)
                                    .border(1.dp, actionFill, RoundedCornerShape(4.dp)))
                            } else {
                                val tint = actionFill
                                Canvas(Modifier.fillMaxSize()) {
                                    val frame = grid.rimFrame(tile, size.width, size.height, profile.sampleDensity(size.width))
                                        ?: return@Canvas
                                    val angle = if (tile.rim == "above") 180f else 0f
                                    val radius = frame.size * .43f
                                    drawArc(tint.copy(alpha = .17f), angle, 180f, false,
                                        Offset(frame.cx - radius, frame.cy - radius), Size(radius * 2, radius * 2),
                                        style = Stroke(frame.size * .14f))
                                    drawArc(tint, angle, 180f, false,
                                        Offset(frame.cx - frame.size / 2f, frame.cy - frame.size / 2f),
                                        Size(frame.size, frame.size), style = Stroke(1.dp.toPx()))
                                }
                            }
                        }
                    }
                }
            }
        }
        val inspector: @Composable (Modifier) -> Unit = { modifier ->
            Column(modifier) {
                val tabs = listOf(StylePage.Sections, StylePage.Selection, StylePage.Remix)
                SkinTabs(tabs.indexOf(page).coerceAtLeast(0)) { page = tabs[it] }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (page == StylePage.Details || page == StylePage.Stack) IconButton({ page = StylePage.Sections }) {
                        Icon(painterResource(R.drawable.oh_arrow_left), "All sections", tint = lettering)
                    }
                    Text(when (page) {
                        StylePage.Sections -> "My layout"
                        StylePage.Stack -> "Stack sections"
                        StylePage.Remix -> "Remix controls"
                        StylePage.Details -> PlayerSkin.layers.getValue(layer)
                        StylePage.Selection -> selected.size.toString() + " selected"
                    },
                        Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    HistoryAction("Undo", history.canUndo) { history = history.undo() }
                    HistoryAction("Redo", history.canRedo) { history = history.redo() }
                }
                key(page, if (page == StylePage.Details) layer else null) {
                    ScrollableInspector { viewportHeight ->
                        when (page) {
                            StylePage.Selection -> StyleSelection(grid, selected, { picks = it }, ::change)
                            StylePage.Stack -> StackSections(grid, band, { band = it }, ::change)
                            StylePage.Remix -> RemixControls(grid, ::change)
                            StylePage.Sections -> {
                                if (grid.stackRows().size > 1) {
                                    TextButton({
                                        if (band.isEmpty()) band = grid.stackRows().first()
                                        page = StylePage.Stack
                                    }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                        Icon(painterResource(R.drawable.oh_arrow_down_up), null, Modifier.size(18.dp))
                                        Text("Stack sections", Modifier.weight(1f).padding(horizontal = 10.dp))
                                        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp))
                                    }
                                }
                                Text("Tap a section to style it. Lock it to protect its items.",
                                    color = muted, style = MaterialTheme.typography.bodySmall)
                                Column {
                                    for ((key, name) in PlayerSkin.layers) {
                                        val locked = key in skin.locks
                                        LayerRow(key, name, grid, skin, { select(key) }) {
                                            update(skin.copy(locks = if (locked) skin.locks - key else skin.locks + key))
                                        }
                                    }
                                }
                                if (grid.skin != null) {
                                    TextButton({ change(grid.withSkin(null)) }, enabled = skin.locks.isEmpty()) {
                                        Text("Clear finishes")
                                    }
                                    if (skin.locks.isNotEmpty()) Text("Unlock all sections to clear finishes.", color = muted,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            StylePage.Details -> {
                                if (layer in skin.locks) SecondaryButton({ update(skin.copy(locks = skin.locks - layer)) }) {
                                    Text("Unlock " + PlayerSkin.layers.getValue(layer))
                                } else if (layer != "background" && grid.tiles.none { it.field.skinLayer == layer }) {
                                    Text("Use Add item to fill this section.", color = muted)
                                } else {
                                    LayerStyle(grid, skin, layer, crowded, opening.value, viewportHeight, ::change, ::update)
                                    if (layer != "background") {
                                        val items = grid.tiles.filter { it.field.skinLayer == layer }
                                        TextButton({
                                            picks = items.map { it.id }.toSet()
                                            page = StylePage.Selection
                                        }) { Text("Select these items") }
                                        MoveItems(grid, items, PlayerSkin.layers.getValue(layer), ::change)
                                    }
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
private fun ColumnScope.ScrollableInspector(content: @Composable ColumnScope.(Dp) -> Unit) {
    // Measure the space left below the pinned tabs and Undo row before scrolling.
    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
        val viewportHeight = maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)) { content(viewportHeight) }
    }
}

@Composable
internal fun MoveItems(grid: PlayerGrid, items: List<PlayerTile>, section: String?, change: (PlayerGrid) -> Unit) {
    val ids = remember(items) { items.map { it.id }.toSet() }
    val moves = remember(grid, ids) {
        listOf(-1 to 0, 0 to -1, 1 to 0, 0 to 1).map { grid.moveItems(ids, it.first, it.second) }
    }
    val options = remember(grid, ids) { grid.selectionAlignments(ids) }
    val name = section ?: "selection"
    EditorProperties(if (section == null) "Move selection" else "Move section") {
        if (section != null) Text(items.joinToString(" · ") { it.editorTitle }, color = muted,
            style = MaterialTheme.typography.bodySmall)
        if (options.isNotEmpty()) {
            val x = items.minOf { it.x } + 1
            val y = items.minOf { it.y } + 1
            EditorChoice("Align on canvas", "Column $x · Row $y", options.map { it.first }) { change(options[it].second) }
        }
        if (moves.any { it != null }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                moves.forEachIndexed { i, next ->
                    val direction = listOf("left", "up", "right", "down")[i]
                    IconButton({ next?.let(change) }, enabled = next != null) {
                        Icon(painterResource(R.drawable.oh_arrow_left), "Move $name $direction",
                            Modifier.rotate(i * 90f), tint = if (next == null) muted.copy(alpha = .4f) else lettering)
                    }
                }
            }
        } else if (options.isEmpty()) {
            Text("No room to move. Resize an item or select fewer items.", color = muted,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun String.skinName() = when (this) {
    "realistic" -> "Vinyl"
    "lcd-green" -> "LCD green"
    "lcd-amber" -> "LCD amber"
    "lcd-cyan" -> "LCD cyan"
    "lcd-silver" -> "LCD silver"
    "cd" -> "CD"
    "tape" -> "Cassette"
    else -> replaceFirstChar { it.uppercase() }
}

@Composable
internal fun SurfaceSwatches(grid: PlayerGrid, skin: PlayerSkin, crowded: Boolean, change: (PlayerGrid) -> Unit) {
    val original = grid.item(PlayerField.Artwork)?.playerFinish
    val legacy = skin.surface == "theme" && original != null && original != PlayerFinish.Theme
    if (legacy) Text("Background from artwork · " + original?.title, color = muted)
    PlayerSkin.surfaces.chunked(if (crowded) 2 else 4).forEach { row ->
        SkinRow(row.map { it.skinName() }, if (legacy) -1 else row.indexOf(skin.surface),
            { change(grid.selectSurface(row[it])) }) {
            SkinTexture(row[it], Modifier.fillMaxWidth().height(42.dp).clip(RoundedCornerShape(7.dp)))
        }
    }
}

@Composable
internal fun CardSwatches(skin: PlayerSkin, update: (PlayerSkin) -> Unit) {
    PlayerSkin.cards.chunked(3).forEach { row ->
        SkinRow(row.map { it.skinName() }, row.indexOf(skin.card), { update(skin.copy(card = row[it])) }, 3) {
            val frame = Modifier.fillMaxWidth().height(44.dp)
            if (row[it] == "none") Box(frame, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.oh_minus), null, tint = muted)
            } else Box(frame, contentAlignment = Alignment.Center) {
                CardSample(row[it], Modifier.matchParentSize())
                val tint = LcdPanel.entries.firstOrNull { p -> row[it] == "lcd-" + p.name.lowercase() }
                Text(if (tint == null) "Aa" else "3:42", color = when {
                    tint != null -> rgb(tint.ink)
                    row[it] == "paper" -> Color(0xff241711)
                    row[it] == "amber" -> Color(0xffffbd6c)
                    else -> Color.White
                }, fontFamily = if (tint == null) androidx.compose.ui.text.font.FontFamily.Serif
                    else androidx.compose.ui.text.font.FontFamily.Monospace)
            }
        }
    }
}

@Composable
internal fun FinishSwatches(skin: PlayerSkin, active: String?, tile: PlayerTile?, crowded: Boolean, choose: (String) -> Unit) {
    PlayerSkin.finishes.chunked(if (crowded) 2 else 4).forEach { row ->
        SkinRow(row.map { it.skinName() }, row.indexOf(active), {
            choose(row[it])
        }) { i ->
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                if (row[i] == "original") Icon(painterResource(R.drawable.oh_play_filled), null, tint = lettering)
                else DeckFaceplate(DeckKey(DeckKeyStyle.Round, null, tile, row[i], skin.depth, skin.lamp)) {
                    Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(16.dp), tint = it)
                }
            }
        }
    }
}

@Composable
private fun LayerStyle(grid: PlayerGrid, skin: PlayerSkin, layer: String, crowded: Boolean, opening: CropOpening,
                       viewportHeight: Dp, change: (PlayerGrid) -> Unit, update: (PlayerSkin) -> Unit) {
    when (layer) {
        "background" -> {
            SurfaceSwatches(grid, skin, crowded, change)
            if (skin.surface == "theme") BackdropControls(grid, change)
        }
        "media" -> {
            val tile = grid.item(PlayerField.Artwork) ?: return
            PlayerSkin.mediaTypes.filter { it != "desktop" || skin.media == it }.chunked(3).forEach { row ->
                SkinRow(row.map { it.skinName() }, row.indexOf(skin.media), { update(skin.copy(media = row[it])) }) { i ->
                    Box(Modifier.size(62.dp).clip(RoundedCornerShape(7.dp))) {
                        SkinArtwork(skin.copy(media = row[i]), tile)
                    }
                }
            }
            if (skin.media == "original") {
                if (tile.artwork.style == "turntable") RecordArtwork(tile) { grid.putting(it)?.let(change) }
                Text("Uses the existing artwork settings in Edit item.", color = muted)
            } else EditorProperties("Artwork") {
                if (skin.media in listOf("realistic", "tape", "cd", "meters", "sleeve")) {
                    CoverCrop(skin, opening, viewportHeight, update)
                }
                EditorSlider("Cover zoom", skin.zoom.toFloat(), 100f..200f, skin.zoom.toString() + "%") {
                    update(skin.copy(zoom = it.roundToInt()))
                }
                if (skin.media in listOf("tape", "cd", "realistic"))
                    EditorSwitch("Spin while playing", skin.spin) { update(skin.copy(spin = it)) }
                if (skin.media == "realistic") RecordArtwork(tile) { grid.putting(it)?.let(change) }
            }
        }
        "card" -> {
            Text("Choose a single finish for this card. Individual LCD panels can override it.",
                color = muted, style = MaterialTheme.typography.bodySmall)
            CardSwatches(skin, update)
            val card = grid.tiles.filter { it.field.skinLayer == "card" && it.rim == null }
            val ids = card.map { it.id }.toSet()
            if (card.any { it.lcd != null }) {
                TextButton({ change(grid.withLcd(null, ids)) }) { Text("Clear individual LCD panels") }
            }
            if (skin.lcdCard != null) return
            val names = InfoStyle.entries.map { it.name }
            val current = card.filter { it.field.metadata }.map { it.infoStyle?.name ?: "Follow player" }.distinct()
            EditorChoice("Track lettering", current.singleOrNull() ?: "Mixed", names) {
                val style = InfoStyle.entries[it]
                change(grid.styleItems(ids) { if (it.field.metadata) it.copy(infoStyle = style) else it })
            }
        }
        "controls" -> {
            var center by remember { mutableStateOf(false) }
            SkinScope(listOf("Playback keys", "Play / pause"), if (center) 1 else 0) { center = it == 1 }
            val active = if (center) skin.center else skin.keys
            val relevant = grid.transportKeys.filter { !center || it.field.centerKey || it.field == PlayerField.Transport }
            val individual = relevant.filter { it.individualKey }
            if (individual.isNotEmpty()) {
                Text("Individual finishes take priority. To include a button, choose Match playback in Edit item.",
                    color = muted, style = MaterialTheme.typography.bodySmall)
                if (individual.size == relevant.size) return
            }
            val tile = grid.transportKeys.firstOrNull { it.field.centerKey && !it.individualKey }
            FinishSwatches(skin, active, tile, crowded) {
                update(if (center) skin.copy(center = it) else skin.copy(keys = it))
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
        }
        "shortcuts" -> Text("Use Buttons in the editor to swap actions. Select these items to change their colors together.", color = muted)
    }
}

@Composable
private fun ColumnScope.CoverCrop(skin: PlayerSkin, opening: CropOpening, viewportHeight: Dp, update: (PlayerSkin) -> Unit) {
    val frame = skin.coverWindow(opening.aspect)
    val current by rememberUpdatedState(skin)
    val commit by rememberUpdatedState(update)
    val round = skin.media == "realistic" || skin.media == "cd"
    val side = (viewportHeight - 12.dp).coerceIn(48.dp, 210.dp)
    Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = side).aspectRatio(1f)
        .clipToBounds().testTag("cover-crop"), contentAlignment = Alignment.Center) {
        LocalSkinCover.current(Modifier.fillMaxSize())
        val pan = if (frame.width == 1f && frame.height == 1f) Modifier else Modifier.pointerInput(skin.media, skin.zoom, opening) {
            var base = current
            var applyDrag = commit
            var delta = Offset.Zero
            detectDragGestures(onDragStart = {
                // Keep one history snapshot per gesture, even as the live preview redraws.
                base = current
                applyDrag = commit
                delta = Offset.Zero
            }, onDragCancel = { applyDrag(base) }) { change, offset ->
                change.consume()
                delta += offset
                applyDrag(base.movingCover(delta.x / size.width, delta.y / size.height, opening.aspect))
            }
        }
        Canvas(Modifier.fillMaxSize().then(pan)) {
            val bounds = Rect(Offset(size.width * frame.left, size.height * frame.top),
                Size(size.width * frame.width, size.height * frame.height))
            val outline = Path().apply {
                if (round) addOval(bounds)
                else addRoundRect(RoundRect(bounds, CornerRadius(opening.cornerFraction * bounds.width)))
            }
            drawPath(Path().apply {
                fillType = PathFillType.EvenOdd
                addRect(Rect(Offset.Zero, size))
                addPath(outline)
            }, Color.Black.copy(alpha = .62f))
            drawPath(outline, Color.Black.copy(alpha = .55f), style = Stroke(3.dp.toPx()))
            drawPath(outline, Color.White, style = Stroke(1.5.dp.toPx()))
        }
    }
    Text(if (frame.width == 1f && frame.height == 1f) "Zoom in to choose a smaller area."
        else "Drag the outline to choose the area shown on the player.", color = muted,
        style = MaterialTheme.typography.bodySmall)
    if (frame.width < 1f) EditorSlider("Horizontal position", skin.focusX.toFloat(), 0f..100f, "${skin.focusX}%") {
        update(skin.copy(cropX = it.roundToInt()))
    }
    if (frame.height < 1f) EditorSlider("Vertical position", skin.focusY.toFloat(), 0f..100f, "${skin.focusY}%") {
        update(skin.copy(cropY = it.roundToInt()))
    }
    if (skin.cropX != null || skin.cropY != null || skin.zoom != 100) {
        TextButton({ update(skin.copy(cropX = null, cropY = null, zoom = 100)) }) { Text("Reset crop") }
    }
}

@Composable
private fun SkinTabs(tab: Int, choose: (Int) -> Unit) {
    Box {
        HorizontalDivider(Modifier.align(Alignment.BottomCenter), color = muted.copy(alpha = .22f))
        Row(Modifier.fillMaxWidth()) {
            listOf("Sections", "Select items", "Remix").forEachIndexed { index, title ->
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
internal fun SkinScope(names: List<String>, current: Int, choose: (Int) -> Unit) {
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
internal fun SectionThumbnail(layer: String, grid: PlayerGrid, skin: PlayerSkin) {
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
}

@Composable
private fun LayerRow(layer: String, name: String, grid: PlayerGrid, skin: PlayerSkin,
                     open: () -> Unit, toggle: () -> Unit) {
    val locked = layer in skin.locks
    val count = grid.tiles.count { it.field.skinLayer == layer }
    val summary = when (layer) {
        "media" -> if (skin.media == "original")
            grid.item(PlayerField.Artwork)?.artwork?.style?.propertyTitle() ?: "Cover" else skin.media.skinName()
        "background" -> if (skin.surface == "theme")
            grid.item(PlayerField.Artwork)?.playerFinish?.title ?: "Theme" else skin.surface.skinName()
        "controls" -> skin.keys.skinName()
        "card" -> skin.card.skinName()
        else -> if (count == 1) "1 item" else "$count items"
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 64.dp).clickable(role = Role.Button, onClick = open)
            .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            SectionThumbnail(layer, grid, skin)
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
            GroupLockIcon(locked, if (locked) lime else muted, Modifier.size(22.dp))
        }
    }
    HorizontalDivider(Modifier.padding(start = 54.dp), color = muted.copy(alpha = .18f))
}

@Composable
internal fun GroupLockIcon(locked: Boolean, color: Color, modifier: Modifier) {
    Canvas(modifier) {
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

@Composable
internal fun SkinRow(names: List<String>, current: Int, choose: (Int) -> Unit, columns: Int = names.size,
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
