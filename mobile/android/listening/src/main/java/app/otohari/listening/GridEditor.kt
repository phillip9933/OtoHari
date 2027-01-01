package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.otohari.core.*
import app.otohari.playback.PlaybackPreferences

internal val LocalFollowArm = staticCompositionLocalOf { true }
private val LocalDeckWindow = staticCompositionLocalOf<DeckWindow?> { null }

/** Shared by the library and editor. The native corner preview already paints
 * its surface in PhoneGridFrame, outside the display cutout. */
@Composable
internal fun BoxScope.GridSampleBackdrop(grid: PlayerGrid, finish: PlayerFinish, corner: Boolean) {
    if (corner) {
        SkinTexture(requireNotNull(grid.skin).surface, Modifier.matchParentSize())
        return
    }
    if (finish == PlayerFinish.Frosted) {
        Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(
            Color(0xff393058), Color(0xff101527), Color(0xff204343)))))
    } else FinishBackground(finish)
    GridBackgroundOverlay(grid, library = null, track = null, Modifier.matchParentSize(), isEditor = true)
}

@Composable
internal fun DeckPlacement(content: @Composable () -> Unit) {
    val window = LocalDeckWindow.current
    if (window == null) {
        content()
        return
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val dx = maxWidth / 30
        val dy = maxHeight / 40
        // Center the visible part after clipping the built-in transport and rotating.
        val width = if (window.vertical && window.cropped) .82f else 1f
        val height = if (!window.vertical && window.cropped) .82f else 1f
        val side = minOf(minOf(maxWidth, maxHeight),
            dx * (window.right - window.left) / width, dy * (window.bottom - window.top) / height)
        val x = (dx * (window.left + window.right) - side * width) / 2
        val y = (dy * (window.top + window.bottom) - side * height) / 2
        Box(Modifier.absoluteOffset(x, y).size(side), contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
internal fun PlayerCanvas(grid: PlayerGrid, modifier: Modifier, tiles: List<PlayerTile> = grid.displayTiles,
                          headings: Boolean = true, protectCutout: Boolean = false, draw: @Composable (PlayerTile) -> Unit) {
    val art = grid.item(PlayerField.Artwork)
    CompositionLocalProvider(LocalDeckKeys provides grid.needsToggle, LocalDeckWindow provides grid.deckWindow,
        LocalClassicWalnut provides art?.takeIf { it.artwork.classicWalnut },
        LocalPlayerSkin provides grid.skin, LocalFollowArm provides grid.studio.followArm) {
        WithPalette(skinPalette(grid.skin?.surface)) {
            if (protectCutout) {
                // Fill the window with the scene. Only the listener's overlays avoid the camera cutout.
                Box(modifier) {
                    draw(requireNotNull(grid.item(PlayerField.Fireplace)))
                    CanvasTiles(tiles.filterNot { it.field == PlayerField.Fireplace },
                        Modifier.fillMaxSize().displayCutoutPadding(), headings, draw, paintSurface = false)
                }
            } else CanvasTiles(tiles, modifier, headings, draw)
        }
    }
}

@Composable
private fun CanvasTiles(source: List<PlayerTile>, modifier: Modifier, headings: Boolean, draw: @Composable (PlayerTile) -> Unit,
                        paintSurface: Boolean = true) {
    BoxWithConstraints(modifier.clipToBounds()) {
        val dx = maxWidth / 30
        val dy = maxHeight / 40
        val skin = LocalPlayerSkin.current
        val art = source.firstOrNull { it.field == PlayerField.Artwork }
        val tiles = remember(source) { source.filterNot { art != null && it.rim != null } }
        val coverInset = if (skin != null) {
            if (paintSurface && !LocalLandscapeDeck.current && skin.surface != "theme") SkinTexture(skin.surface, Modifier.fillMaxSize().zIndex(-300f))
            SkinCard(tiles, skin.card)
        } else 0.dp
        val lcd = skin?.lcdCard
        val card = remember(tiles, lcd) { if (lcd == null) null else TrackCardBounds.of(tiles) }
        // Render an inherited display as one uninterrupted surface. Explicit
        // overrides in a different color retain their own distinct bezel.
        LcdGlass(remember(tiles, card, lcd) {
            if (card == null) tiles else tiles.filterNot { it in card && it.lcd == lcd }
        })
        for (tile in tiles.sortedWith(compareBy({ it.layer }, { it.zIndex ?: 0 }))) key(tile.id) {
            val panelTint = if (card != null && tile in card) lcd else null
            Box(Modifier.absoluteOffset(dx * tile.x, dy * tile.y).size(dx * tile.w, dy * tile.h)
                .zIndex(((tile.layer * 100) + (tile.zIndex ?: 0)).toFloat())
                .clipToBounds(), contentAlignment = Alignment.Center) {
                // Leave the full hit area for small controls and editor drag handles.
                val heading = tile.heading
                if (headings && heading != null && !tile.backdrop && dy * tile.h - tile.contentPadding.dp * 2 >= 72.dp) {
                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(heading, color = muted, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.heightIn(max = 22.dp))
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { SkinTile(tile, coverInset, panelTint, draw) }
                    }
                } else SkinTile(tile, coverInset, panelTint, draw)
            }
        }
        // Keep both measurement and input local to the artwork. The saved slot
        // remains available when detaching, even after moving the whole section.
        if (art != null) for (tile in source) if (tile.rim != null) key(tile.id) {
            val frame = requireNotNull(art.rimFor(tile, skin, maxWidth.value, maxHeight.value, framing = studioFraming))
            val centerX = frame.cx.dp
            val centerY = frame.cy.dp
            val side = frame.size.dp
            val sign = if (tile.rim == "above") 1f else -1f
            val angle = sign * (abs(tile.clampedCurveAngle).takeIf { it >= 1f } ?: 110f)
            val arc = remember(sign) {
                androidx.compose.foundation.shape.GenericShape { bounds, _ ->
                    val m = bounds.width
                    val outer = androidx.compose.ui.geometry.Rect(0f, 0f, m, m)
                    arcTo(outer, if (sign > 0) 180f else 0f, 180f, true)
                    arcTo(outer.deflate(.14f * m), if (sign > 0) 0f else 180f, -180f, false)
                    close()
                }
            }
            Box(Modifier.absoluteOffset(centerX - side / 2, centerY - side / 2).size(side)
                .zIndex(60f).clip(arc)) {
                draw(tile.copy(curveAngle = angle, padding = 0, backgroundTint = null, backgroundOpacity = null,
                    cornerRadius = null, borderHalfSteps = null, appearance = tile.appearance.copy(lcdPanel = null, fractionalPadding = null)))
            }
        }
    }
}

private enum class EditorOrigin { Library, Add, Edit, Bar }

@Composable
internal fun GridEditor(prefs: PlaybackPreferences, initialProfile: LayoutTarget, television: Boolean,
                        onFullPreview: (PhoneHeaderMode) -> Unit = {}, fromPlayer: Boolean = false, close: () -> Unit) {
    // Changing example text survives returning to the inspector but never edits a draft.
    var sample by remember { mutableStateOf(CaptionSample.Standard) }
    CompositionLocalProvider(LocalCaptionSample provides sample) {
        GridEditorPage(prefs, initialProfile, television, fromPlayer, onFullPreview, close) { sample = it }
    }
}

@Composable
private fun GridEditorPage(prefs: PlaybackPreferences, initialProfile: LayoutTarget, television: Boolean, fromPlayer: Boolean,
                           onFullPreview: (PhoneHeaderMode) -> Unit, close: () -> Unit, chooseSample: (CaptionSample) -> Unit) {
    var profile by remember { mutableStateOf(initialProfile) }
    var destination by remember { mutableStateOf<LayoutTarget?>(null) }
    val baseline = remember(profile) { profile.playerGrid(prefs.grids.value, prefs.timeline.value) }
    val restored = remember(profile) { prefs.draft(profile)?.takeUnless { it == baseline } }
    var history by remember(profile) {
        val layout = restored ?: baseline
        val initial = if (!television && profile == LayoutTarget.PhonePortrait) layout.item(PlayerField.Toggle) else null
        mutableStateOf(GridHistory(layout, initial?.id ?: layout.tiles.first().id))
    }
    var editing by remember { mutableStateOf<PlayerTile?>(null) }
    var designer by remember { mutableStateOf(false) }
    // Both preview buttons use the live player frame. A skin draft never enters
    // history or preferences until the listener chooses Use changes.
    var previewGrid by remember(profile) { mutableStateOf<PlayerGrid?>(null) }
    val preview = previewGrid != null
    val previewBack = if (designer) "Back to designer" else "Back to editing"
    var discard by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    var library by remember { mutableStateOf(false) }
    var buttons by remember(profile) { mutableStateOf<PlayerGrid?>(null) }
    var transfer by remember { mutableStateOf(false) }
    var add by remember { mutableStateOf(false) }
    // Keep the picker outside the orientation-dependent content and item detail pane.
    var category by remember(add) { mutableStateOf<ItemCategory?>(null) }
    var returning by remember(add) { mutableStateOf<PlayerField?>(null) }
    var origin by remember(profile) { mutableStateOf(EditorOrigin.Library) }
    // Switching from a skin to the tile’s own artwork or background is part of
    // the same item edit. Cancel discards both changes. Apply makes one undo step.
    var useArtwork by remember(editing?.id, add) { mutableStateOf(false) }
    var useBackground by remember(editing?.id, add) { mutableStateOf(false) }
    val draft = history.grid
    val skin = draft.skin
    val grid = previewGrid ?: if (skin != null && (useArtwork || useBackground)) draft.withSkin(skin.copy(
        media = if (useArtwork) "original" else skin.media,
        surface = if (useBackground) "theme" else skin.surface
    )) else draft
    val deviceTarget = windowTarget(television)
    val nativePreview = preview && deviceTarget == profile
    val previewHeader = when {
        !preview || television -> PhoneHeaderMode.Separate
        nativePreview -> grid.phoneHeader(deviceTarget)
        grid.coverHeader -> PhoneHeaderMode.Cover
        else -> PhoneHeaderMode.Separate
    }
    SideEffect { onFullPreview(previewHeader) }
    val showSampleMenu = !television && preview && grid.displayTiles.any {
        it.field.metadata || it.field == PlayerField.QueuePanel || it.field == PlayerField.UpNext ||
            it.field == PlayerField.Artwork && it.artwork.trackLabel == true
    }
    val current = grid.item(history.selection) ?: grid.tiles.first()
    val lockHint = if (grid.locked(current.field)) "Unlock " +
        PlayerSkin.layers.getValue(current.field.skinLayer) + " in Style to edit this item." else null
    val bar = current.takeIf { it.field.progress } ?: grid.tiles.firstOrNull { it.field.progress }
    val candidate = editing
    var drag by remember { mutableStateOf<PlayerTile?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    val target = drag ?: candidate
    var assigned by remember(candidate?.id, add) { mutableStateOf<PlayerField?>(null) }
    val binding = assigned
    val placement = target?.let {
        val placed = if (add) grid.adding(it) else grid.placing(it)
        if (binding != null && binding != it.field) placed?.changingShortcut(it.field, binding) else placed
    }
    val adjusted = placement != null && !grid.accepts(target)
    val swapping = adjusted && !add
    val display = placement?.tiles ?: if (target == null) grid.tiles else grid.tiles.filterNot { it.id == target.id } + target

    fun replace(next: GridHistory) {
        history = next
        // Undo to the saved or inherited layout must not leave a recovery copy.
        prefs.keepDraft(profile, next.grid.takeUnless { it == baseline })
        editing = null
        designer = false
        add = false
    }
    fun finish(save: Boolean) {
        if (save) prefs.saveGrid(profile, grid) else prefs.keepDraft(profile, null)
        discard = false
        val next = destination
        if (television && next != null) prefs.setLayoutOverride(next.takeUnless { it == LayoutTarget.TV })
        destination = null
        if (next == null) close() else {
            zoom = 1f
            profile = next
        }
    }
    fun leave(next: LayoutTarget? = null) {
        if (next == profile) return
        destination = next
        if (grid != baseline) discard = true else finish(false)
    }
    fun back() {
        when {
            buttons != null -> buttons = null
            library -> library = false
            transfer -> transfer = false
            preview -> previewGrid = null
            designer -> designer = false
            editing != null -> editing = null
            add -> add = false
            else -> leave()
        }
    }
    BackHandler { back() }
    if (designer) {
        SkinDesigner(history.grid, profile, television,
            previewing = preview, preview = { previewGrid = it }, cancel = ::back) { next ->
            zoom = 1f
            replace(history.edit(next))
        }
        if (!preview) return
    }
    buttons?.let { draft ->
        QuickButtons(profile, draft, ::back, { buttons = it }) {
            // Keep the selected slot when its action (and therefore ID) changes.
            val slot = draft.tiles[grid.tiles.indexOf(current)]
            buttons = null
            replace(history.edit(draft, slot.id))
        }
        return
    }
    if (library) {
        LayoutBrowser(prefs, profile, grid, television,
            transfer = { library = false; transfer = true },
            close = { library = false },
            fromPlayer = fromPlayer && !television, recovered = grid != baseline,
            use = { value -> prefs.saveGrid(profile, value); close() }) {
            if (grid != it) replace(history.edit(it, it.tiles.first().id))
            library = false
            zoom = 1f
        }
        return
    }
    if (transfer) {
        LayoutTransfer(grid, television, { transfer = false }) {
            replace(history.edit(it, it.tiles.first().id))
            transfer = false
            previewGrid = it
        }
        return
    }
    if (discard) {
        fun resume() { discard = false; destination = null }
        AlertDialog(onDismissRequest = ::resume, containerColor = panel,
            title = { Text("Save changes to " + profile.title + "?", color = lettering) },
            text = { Text(if (destination == null) "Save before exiting the editor?"
                else "Save before switching to " + destination?.title + "?", color = muted) },
            confirmButton = { PrimaryButton({ finish(true) }) { Text("Save changes") } },
            dismissButton = {
                TextButton({ finish(false) }) { Text("Discard changes", color = warning) }
                TextButton(::resume) { Text("Cancel", color = lettering) }
            })
    }
    if (reset) AlertDialog(onDismissRequest = { reset = false }, title = { Text("Reset " + profile.title + "?") },
        text = { Text("Remove this layout and its draft. " + (profile.fallback?.let {
            "If saved, " + it.title + " will be used instead."
        } ?: "The built-in player will return.")) },
        confirmButton = { Key("Reset layout") { prefs.saveGrid(profile, null); close() } },
        dismissButton = { Key("Cancel") { reset = false } })
    val window = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    val compactTools = !television && !preview && !add && editing == null &&
        with(androidx.compose.ui.platform.LocalDensity.current) {
            window.width < window.height && window.width.toDp() >= 360.dp && window.height.toDp() >= 550.dp && fontScale <= 1.15f
        }
    val narrowPickers = !television && !compactTools && with(LocalDensity.current) {
        window.width.toDp() < 360.dp * fontScale
    }
    val removable = remember(grid, current.id) { grid.removing(current.id) }
    fun removeSelection() {
        removable?.let { result ->
            replace(history.edit(result))
        }
    }
    // Leave hardware Delete and Backspace alone while editing text or in a dialog.
    val keyTarget = remember { FocusRequester() }
    val onCanvas = !preview && !add && editing == null && !reset && !discard && !library && !transfer && !designer
    LaunchedEffect(onCanvas, television) {
        if (onCanvas && !television) keyTarget.requestFocus()
    }
    val canvasKeys = if (!onCanvas) Modifier
        else Modifier.onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            if (key.keyCode != android.view.KeyEvent.KEYCODE_FORWARD_DEL && key.keyCode != android.view.KeyEvent.KEYCODE_DEL) false
            else {
                if (key.action == android.view.KeyEvent.ACTION_DOWN && key.repeatCount == 0) removeSelection()
                true
            }
        }.then(if (television) Modifier else Modifier.focusRequester(keyTarget).focusTarget())
    Column(Modifier.fillMaxSize().then(canvasKeys), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (preview) {
            if (television) EditorBack(previewBack, true, ::back)
            else if (grid.immersive) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                EditorBack(previewBack, false, ::back)
                Spacer(Modifier.weight(1f))
                if (showSampleMenu) CaptionSampleMenu(chooseSample)
            }
        } else if (editing == null && !add) {
            val forced by prefs.layoutOverride.collectAsState()
            if (compactTools) PhoneEditorHeader(history, restored != null, ::replace) { previewGrid = grid }
            if (!television) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    EditorChoice("Screen", profile.title, LayoutTarget.entries.map { it.title }, Modifier.weight(1f),
                        compact = narrowPickers,
                        extra = { dismiss ->
                            HorizontalDivider(color = muted.copy(alpha = .3f))
                            DropdownMenuItem(text = { Text(if (forced != null) "Use automatic layout" else "Always use this layout", color = lettering) },
                                onClick = { dismiss(); prefs.setLayoutOverride(if (forced == null) profile else null) })
                            DropdownMenuItem(text = { Text("Reset layout", color = warning) },
                                onClick = { dismiss(); reset = true })
                        }) { leave(LayoutTarget.entries[it]) }
                    EditorChoice("Selected item", current.editorTitle, grid.tiles.map { it.editorTitle },
                        Modifier.weight(1f), compact = narrowPickers) { history = history.select(grid.tiles[it].id) }
                    if (!narrowPickers) SecondaryButton({ designer = true }, Modifier.heightIn(min = 52.dp),
                        shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Icon(painterResource(R.drawable.oh_palette), null, Modifier.size(18.dp), tint = lettering)
                        Spacer(Modifier.width(4.dp))
                        Text("Style", color = lettering)
                    }
                }
            }
            if (!compactTools) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(::back) { Text("Exit", color = warning) }
                if (television) Text(profile.title, color = lime)
                if (narrowPickers) {
                    val showLabel = with(LocalDensity.current) { window.width.toDp() >= 300.dp * fontScale }
                    if (showLabel) TextButton({ designer = true }, Modifier.heightIn(min = 48.dp)) { Text("Style", color = lettering) }
                    else IconButton({ designer = true }, Modifier.size(48.dp)) {
                        Icon(painterResource(R.drawable.oh_palette), "Style", tint = lettering)
                    }
                }
                Spacer(Modifier.weight(1f))
                PrimaryButton({ finish(true) }) { Text("Apply layout") }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(::back, Modifier.editorEntry(television && candidate != null)) { Text("Cancel", color = lettering) }
                Text(candidate?.editorTitle ?: "Add item", Modifier.weight(1f), color = lime,
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (candidate != null) PrimaryButton({
                    if (placement != null) replace(history.edit(placement, binding?.id ?: candidate.id))
                }, enabled = placement != null) { Text(if (swapping) "Swap items" else "Apply item") }
            }
        }
        val canvas: @Composable (Modifier) -> Unit = { modifier ->
            val pinch = if (television || preview) Modifier else Modifier.pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                        if (event.changes.count { it.pressed } >= 2) {
                            val ratio = event.calculateZoom()
                            if (ratio.isFinite()) zoom = (zoom * ratio).coerceIn(1f, 3f)
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            BoxWithConstraints(modifier.then(pinch), contentAlignment = Alignment.Center) {
                val scale = if (preview) 1f else zoom
                val ratio = profile.ratio
                val width = if (nativePreview) maxWidth else minOf(maxWidth, maxHeight * ratio) * scale
                val height = if (nativePreview) maxHeight else width / ratio
                val gesture = if (television || preview || candidate != null || add) Modifier else Modifier.pointerInput(grid) {
                    var initial: PlayerTile? = null
                    var resize = false
                    var shift = Offset.Zero
                    var cellWidth = 1f
                    var cellHeight = 1f
                    detectDragGesturesAfterLongPress(onDragStart = { at ->
                        // A pinch can resize the same canvas between two drags.
                        cellWidth = size.width / 30f
                        cellHeight = size.height / 40f
                        val x = at.x / cellWidth
                        val y = at.y / cellHeight
                        shift = Offset.Zero
                        val onCaption = grid.tiles.any { it.rim != null &&
                            grid.rimFrame(it, size.width.toFloat(), size.height.toFloat(),
                                profile.sampleDensity(size.width.toFloat()).coerceIn(.05f * density, density))?.contains(at.x, at.y) == true }
                        initial = if (onCaption) null else grid.tiles.sortedWith(
                            compareByDescending<PlayerTile> { it.layer }.thenByDescending { it.zIndex ?: 0 }
                        ).firstOrNull { it.rim == null && x >= it.x && x < it.x + it.w && y >= it.y && y < it.y + it.h }?.takeUnless { grid.locked(it.field) }
                        initial?.let { tile ->
                            resize = history.selection == tile.id && x >= tile.x + tile.w * .70f && y >= tile.y + tile.h * .65f
                            history = history.select(tile.id)
                        }
                    }, onDrag = { change, amount ->
                        change.consume()
                        shift += amount
                        drag = initial?.dragged((shift.x / cellWidth).roundToInt(), (shift.y / cellHeight).roundToInt(), resize)
                    }, onDragCancel = { drag = null }, onDragEnd = {
                        drag?.let { grid.placing(it) }?.let { replace(history.edit(it)) }
                        drag = null
                    })
                }
                Box(Modifier.horizontalScroll(rememberScrollState()).verticalScroll(rememberScrollState())) {
                    val finish = display.firstOrNull { it.field == PlayerField.Artwork }?.playerFinish ?: PlayerFinish.Theme
                    val frosted = finish == PlayerFinish.Frosted
                    WithPalette(if (frosted) PlayerFinish.Graphite.palette else finish.palette) {
                        val outline = if (nativePreview && !television) Modifier else Modifier.border(1.dp, muted.copy(alpha = .65f))
                        val windowSkin = LocalLandscapeDeck.current
                        val corner = grid.phoneHeader(profile) == PhoneHeaderMode.Corner
                        val base = if (windowSkin) Modifier else Modifier.background(ink)
                        Box(Modifier.size(width, height).then(outline).then(base).then(gesture)) {
                            val surface = if (preview || television) Modifier else Modifier.editorGuides(lettering)
                            // Match the library thumbnail when fitting a different screen here.
                            // A native-size preview keeps the device's accessibility settings.
                            val device = LocalDensity.current
                            val sample = if (television || nativePreview || width.value <= 0) device else {
                                val base = if (profile.wide) 720f else 360f
                                Density(device.density * (width.value / base).coerceIn(.05f, 1f), 1f)
                            }
                            CompositionLocalProvider(LocalDensity provides sample, LocalLandscapeDeck provides corner) {
                                if (!windowSkin) GridSampleBackdrop(grid, finish, corner)
                                PlayerCanvas(grid, Modifier.fillMaxSize().then(surface), if (preview) grid.displayTiles else display, headings = preview) { tile ->
                                    val keycap = tile.skinDeckKey(display.firstOrNull { it.field == PlayerField.Artwork }?.artwork, grid.skin)
                                    SampleTile(tile, keycap, preview, tile.id == (binding?.id ?: target?.id ?: current.id),
                                        target?.id == tile.id && placement == null, !television && !add && editing == null, phone = !television,
                                        selectable = editing == null && !add, locked = grid.locked(tile.field)) {
                                        if (!preview && editing == null && !add) {
                                            if (!television && current.id == tile.id && !grid.locked(tile.field)) editing = current
                                            else history = history.select(tile.id)
                                        }
                                    }
                                }
                            }
                            if (drag != null && (swapping || placement == null)) {
                                Surface(Modifier.align(Alignment.Center), shape = RoundedCornerShape(10.dp),
                                    color = if (swapping) lime else warning, contentColor = ink) {
                                    Text(if (swapping) "Swap" else "Occupied", Modifier.padding(horizontal = 12.dp, vertical = 5.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
        val controls: @Composable (Modifier) -> Unit = { modifier ->
            key(add, candidate?.id) {
                Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    when {
                        candidate != null -> {
                            if (grid.locked(candidate.field)) Text("Unlock " + PlayerSkin.layers.getValue(candidate.field.skinLayer) +
                                " in Style to edit this item.", color = warning)
                            else if (placement == null) Text(if (add) "No room here. Move or resize this item, or cancel and make space first."
                                else "Check for overlap, group size or items outside the grid.", color = warning)
                            else if (add && adjusted) Text("Applying this item will shorten the queue panel.", color = lime)
                            if (!add && candidate.field in shortcutFields && !grid.locked(candidate.field)) {
                                val choices = remember(grid, candidate.field) {
                                    shortcutFields.filter { grid.changingShortcut(candidate.field, it) != null }
                                }
                                val action = binding ?: candidate.field
                                EditorChoice("Button action", action.title, choices.map { it.title }) { assigned = choices[it] }
                                if (action != candidate.field && grid.item(action) != null)
                                    Text("This swaps ${action.title} and ${candidate.field.title}. Each button keeps its position and finish.", color = muted)
                            }
                            if (!grid.locked(candidate.field)) TileControls(candidate, grid,
                                grid.item(candidate.id)?.customTitle != null, { useArtwork = true }, { useBackground = true }) { editing = it }
                            if (!add) grid.removing(candidate.id)?.let { result ->
                                TextButton({ replace(history.edit(result)) }) {
                                    Icon(painterResource(R.drawable.oh_trash), null, tint = warning, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Remove " + candidate.editorTitle, color = warning)
                                }
                            }
                        }
                        add -> {
                            EditorAddItems(grid, television, category, { category = it; returning = null }, returning) {
                                returning = it
                                editing = grid.suggestedItem(it) ?: grid.newTile(it)
                            }
                        }
                        else -> {
                            if (television) EntryKey("Layout library", origin == EditorOrigin.Library, selected = true) { origin = EditorOrigin.Library; library = true }
                            else PhoneEditorTools({ add = true }, { editing = current }, current.editorTitle,
                                lockHint != null, removable != null, ::removeSelection, { buttons = grid }, { library = true }, { previewGrid = grid })
                            if (restored != null && !history.canUndo) Text("Recovered draft", color = lime)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (television) Key("Preview") { previewGrid = grid }
                                if (history.canUndo) Key("Undo") { replace(history.undo()) }
                                if (history.canRedo) Key("Redo") { replace(history.redo()) }
                            }
                            if (!television) Text(lockHint ?: if (current.rim != null)
                                "This text moves with the artwork. Tap again to edit the curve."
                                else "Tap again to edit. Hold to move or resize. Pinch to zoom.", color = muted, fontSize = 12.sp)
                            if (television) {
                                Text(current.editorTitle + "  ·  " + current.w + " × " + current.h, color = lime)
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    EntryKey("Edit item", origin == EditorOrigin.Edit, selected = true) { origin = EditorOrigin.Edit; editing = current }
                                    EntryKey("Add item", origin == EditorOrigin.Add) { origin = EditorOrigin.Add; add = true }
                                    EntryKey("Style", grid.hasCustomBackground) { designer = true }
                                    grid.removing(current.id)?.let { result -> Key("Remove") { replace(history.edit(result)) } }
                                }
                                if (bar != null) EntryKey(LocalLanguage.current.active[InterfaceLabel.Timeline],
                                    origin == EditorOrigin.Bar) { origin = EditorOrigin.Bar; editing = bar }
                                Heading("Select item")
                                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    for (tile in grid.tiles) Key(tile.editorTitle, tile == current) { history = history.select(tile.id) }
                                }
                                Heading("Layout on this device")
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    LayoutTarget.entries.forEach { option ->
                                        Key(if (option == LayoutTarget.TV) "Automatic" else option.title, profile == option) {
                                            leave(option)
                                        }
                                    }
                                }
                                Key("Reset layout") { reset = true }
                            }
                        }
                    }
                }
            }
        }
        if (preview && !television && !grid.immersive) {
            val icon = Modifier.size(48.dp).padding(13.dp)
            PhoneGridFrame(grid, previewHeader, fitSample = !nativePreview, header = {
                PhoneGridHeader(grid, back = { PlaybackIcon(previewBack, R.drawable.oh_chevron_down, click = ::back) },
                    output = { TransportGlyph(Transport.Cast, lettering, icon, false) },
                    queue = { Icon(painterResource(R.drawable.oh_list_music), null, icon, lettering) },
                    sample = { if (showSampleMenu) CaptionSampleMenu(chooseSample) })
            }) { canvas(Modifier.fillMaxSize()) }
        } else if (preview) canvas(Modifier.fillMaxSize())
        else if (compactTools) {
            key(profile) { canvas(Modifier.weight(1f).fillMaxWidth()) }
            PhoneEditorFooter({ add = true }, { editing = current }, current.editorTitle,
                lockHint, removable != null, ::removeSelection, { buttons = grid }, ::back, { library = true }, { finish(true) })
        }
        else if (deviceTarget.wide) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            canvas(Modifier.weight(1.2f).fillMaxHeight())
            controls(Modifier.weight(1f).fillMaxHeight())
        } else {
            canvas(Modifier.weight(if (!television && !add && candidate == null) 2.95f else .80f).fillMaxWidth())
            controls(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
internal fun windowTarget(television: Boolean): LayoutTarget {
    val size = androidx.compose.ui.platform.LocalWindowInfo.current.containerSize
    return with(androidx.compose.ui.platform.LocalDensity.current) {
        LayoutTarget.automatic(size.width.toDp().value, size.height.toDp().value, television)
    }
}

@Composable
internal fun BackdropControls(grid: PlayerGrid, change: (PlayerGrid) -> Unit) {
    EditorProperties("Background treatment") {
        val current = grid.effectiveBackground
        EditorChoice("Treatment", current.title, GridBackground.entries.map { it.title }) {
            val next = GridBackground.entries[it]
            grid.withBackground(treatment = next.key.takeUnless { next == GridBackground.Theme })?.let(change)
        }
        val dimVal = grid.backdropDim ?: if (current in listOf(GridBackground.AlbumBlur, GridBackground.AlbumGradient, GridBackground.Mesh)) 35 else 0
        EditorSlider(
            label = "Backdrop dim",
            value = dimVal.toFloat(),
            range = 0f..100f,
            display = if (grid.backdropDim == null) "Auto ($dimVal%)" else "$dimVal%",
            onReset = if (grid.backdropDim != null) { { grid.withBackground(dim = null)?.let(change) } } else null
        ) { next ->
            grid.withBackground(dim = next.roundToInt().coerceIn(0, 100))?.let(change)
        }
        val blurVal = grid.backdropBlur ?: 50
        EditorSlider(
            label = "Backdrop blur",
            value = blurVal.toFloat(),
            range = 0f..100f,
            display = if (grid.backdropBlur == null) "Auto ($blurVal%)" else "$blurVal%",
            onReset = if (grid.backdropBlur != null) { { grid.withBackground(blur = null)?.let(change) } } else null
        ) { next ->
            grid.withBackground(blur = next.roundToInt().coerceIn(0, 100))?.let(change)
        }
        Text("Applies behind all tiles on the Now Playing canvas.", color = muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun CollapsibleSection(
    title: String,
    initiallyExpanded: Boolean = true,
    summary: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember(title) { mutableStateOf(initiallyExpanded) }
    Surface(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        color = panel,
        contentColor = lettering,
        border = BorderStroke(1.dp, muted.copy(alpha = .18f)),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .semantics {
                        heading()
                        stateDescription = if (expanded) "Expanded" else "Collapsed"
                    },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = lime, style = MaterialTheme.typography.titleMedium)
                    if (!expanded && !summary.isNullOrBlank()) {
                        Text(summary, color = muted, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                Icon(
                    painterResource(R.drawable.oh_chevron_down),
                    contentDescription = if (expanded) "Collapse $title" else "Expand $title",
                    modifier = Modifier.size(18.dp).rotate(if (expanded) 180f else 0f),
                    tint = muted
                )
            }
            AnimatedVisibility(expanded) {
                Column(
                    Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
            }
        }
    }
}

@Composable
internal fun EditorSlider(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    display: String,
    onReset: (() -> Unit)? = null,
    onValueChange: (Float) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = lettering)
            Text(display, color = lime, style = MaterialTheme.typography.bodySmall)
            if (onReset != null) {
                TextButton(onClick = onReset, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)) {
                    Text("Reset", color = muted, style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        Slider(
            value = value.coerceIn(range.start, range.endInclusive),
            onValueChange = onValueChange,
            valueRange = range,
            colors = SliderDefaults.colors(
                thumbColor = lime,
                activeTrackColor = lime,
                inactiveTrackColor = muted.copy(alpha = 0.28f)
            )
        )
    }
}

@Composable
private fun TileControls(tile: PlayerTile, grid: PlayerGrid, hadTitle: Boolean,
                         useArtwork: () -> Unit, useBackground: () -> Unit, change: (PlayerTile) -> Unit) {
    if (tile.rim == null) CollapsibleSection(
        title = "Arrange",
        initiallyExpanded = false,
        summary = "${tile.w} × ${tile.h} · Column ${tile.x + 1} · Row ${tile.y + 1}"
    ) {
        val options = remember(grid, tile) { grid.itemAlignments(tile) }
        if (options.isNotEmpty()) {
            EditorChoice("Align on canvas", "Column ${tile.x + 1} · Row ${tile.y + 1}", options.map { it.first }) {
                change(options[it].second)
            }
        }
        Step("Width", tile.w, 1..(30 - tile.x)) { change(tile.copy(w = it)) }
        Step("Height", tile.h, 1..(40 - tile.y)) { change(tile.copy(h = it)) }
        HorizontalDivider(color = muted.copy(alpha = .2f))
        Step("Column", tile.x + 1, 1..(31 - tile.w)) { change(tile.copy(x = it - 1)) }
        Step("Row", tile.y + 1, 1..(41 - tile.h)) { change(tile.copy(y = it - 1)) }
        val width = tile.appearance.contentWidth ?: 100
        EditorSlider("Content width", width.toFloat(), 20f..100f, "$width%",
            onReset = tile.appearance.contentWidth?.let { { change(tile.copy(appearance = tile.appearance.copy(contentWidth = null))) } }) {
            change(tile.copy(appearance = tile.appearance.copy(contentWidth = it.roundToInt().takeUnless { value -> value == 100 })))
        }
        EditorSlider("Padding", tile.contentPadding, 0f..32f, "${tile.contentPadding} dp",
            onReset = if (tile.contentPadding > 0) { { change(tile.withPadding(0.0)) } } else null) {
            change(tile.withPadding((it * 2).roundToInt() / 2.0))
        }
        EditorChoice("Horizontal alignment", tile.align.name, TileAlign.entries.map { it.name }) {
            change(tile.copy(align = TileAlign.entries[it]))
        }
        val vertical = listOf("Automatic", "Top", "Center", "Bottom")
        val positions = listOf(null, "start", "center", "end")
        EditorChoice("Vertical alignment", vertical[positions.indexOf(tile.appearance.vAlign)], vertical) {
            change(tile.copy(appearance = tile.appearance.copy(vAlign = positions[it])))
        }
        HorizontalDivider(color = muted.copy(alpha = .2f))
        val z = tile.zIndex ?: 0
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Stacking order  $z", Modifier.weight(1f))
            if (z != 0) {
                TextButton(onClick = { change(tile.copy(zIndex = null)) }) { Text("Reset", color = muted) }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                onClick = { change(tile.copy(zIndex = (z - 1).coerceIn(-50, 50))) },
                modifier = Modifier.weight(1f),
                enabled = z > -50
            ) { Text("Send backward") }
            SecondaryButton(
                onClick = { change(tile.copy(zIndex = (z + 1).coerceIn(-50, 50))) },
                modifier = Modifier.weight(1f),
                enabled = z < 50
            ) { Text("Bring forward") }
        }
    }
    val field = tile.field
    val glass = grid.skin?.lcdCard != null && TrackCardBounds.of(grid.tiles)?.contains(tile) == true
    if (field.button) {
        if (glass) Text("This button matches the LCD card. Change the card finish to style it separately.", color = muted)
        ButtonProperties(tile, grid.skin, glass, change)
    } else if (field.metadata) ArtChoices(tile, change)
    if (field.canFollowRim) {
        val angle = tile.clampedCurveAngle
        val modes = listOf("Straight", "Arch", "Bowl")
        val mode = when {
            tile.rim != null -> "On artwork"
            abs(angle) < 1 -> "Straight"
            angle > 0 -> "Arch"
            else -> "Bowl"
        }
        EditorChoice("Text curve", mode, modes) {
            change(tile.copy(rim = null, curveAngle = listOf(null, 90f, -90f)[it], curveRadius = null))
        }
        if (grid.item(PlayerField.Artwork) != null) {
            val available = listOf(null, "above", "below").filter { side ->
                side == null || grid.tiles.none { it.id != tile.id && it.rim == side }
            }
            EditorChoice("Follow artwork edge", tile.rim?.propertyTitle() ?: "Off",
                available.map { it?.propertyTitle() ?: "Off" }) {
                change(tile.copy(rim = available[it]))
            }
            if (tile.rim != null) {
                Text("Moves with the artwork. Choose Off to return to this text’s grid position.", color = muted)
                val bend = abs(tile.clampedCurveAngle).takeIf { it >= 1f } ?: 110f
                EditorSlider("Arc length", bend, 1f..180f, "${bend.roundToInt()}°") {
                    change(tile.copy(curveAngle = it.roundToInt().toFloat()))
                }
                EditorSlider("Distance from center", tile.clampedCurveRadius.coerceAtMost(1f), .6f..1f,
                    "${(tile.clampedCurveRadius.coerceAtMost(1f) * 100).roundToInt()}%") {
                    change(tile.copy(curveRadius = it))
                }
            }
        }
    }
    if (field.supportsLcd && tile.rim == null && tile.rotary != true) {
        EditorChoice("LCD panel", tile.lcd?.title ?: "None", LcdPanel.choices) {
            change(tile.copy(appearance = tile.appearance.copy(lcdPanel = LcdPanel.entries.getOrNull(it - 1))))
        }
        if (glass) Text("The LCD card sets the display style. To use a separate style, change the track card in Style.", color = muted)
        else if (tile.lcd != null) Text("Touching items of the same color share one display. Choose None to restore the original style.", color = muted)
    }
    if (field.adjustable) EditorProperties(if (field.progress) "Playback bar" else "Volume") {
        val styles = if (field.progress) SeekStyle.entries.map { it.title } else listOf("Slider")
        val selected = if (tile.rotary == true) "Rotary knob" else if (field.progress) tile.timeline.style.title else "Slider"
        EditorChoice(if (field.progress) "Seek style" else "Volume style", selected, styles + "Rotary knob") {
            change(when {
                it == styles.size -> tile.copy(rotary = true)
                field.progress -> tile.withSeekStyle(SeekStyle.entries[it])
                else -> tile.copy(rotary = false, knobOnly = false)
            })
        }
        if (tile.rotary == true) {
            if (field == PlayerField.Volume) EditorSwitch("Knob only", tile.knobOnly) { change(tile.copy(knobOnly = it)) }
            EditorSwitch("Listening room", tile.knobStyle == "listening-room") {
                change(tile.copy(knobStyle = if (it) "listening-room" else null))
            }
            AppearanceChoices("Knob sizing", listOf("fixed", "fill"), tile.appearance.iconMode) {
                change(tile.copy(appearance = tile.appearance.copy(iconMode = it)))
            }
            if (tile.appearance.iconMode != "fill") Step("Diameter", tile.diameter, 12..512) { change(tile.copy(knobSize = it)) }
            if (field.progress) TimeSettings(tile.timeline) { change(tile.copy(timeline = it)) }
        } else if (field.progress) {
            if (glass || tile.lcd != null)
                Text("The LCD hides your selected bar style until you remove the display.", color = muted)
            TimelineDetails(tile.timeline, tile = tile) { change(tile.copy(timeline = it)) }
            if (tile.showsFader) {
                val levels = listOf(0, 25, 50, 75, 100)
                EditorChoice("Fader background", "${tile.appearance.faderOpacity ?: 100}%", levels.map { "$it%" }) {
                    change(tile.copy(appearance = tile.appearance.copy(faderOpacity = levels[it])))
                }
            }
        }
    }
    if (field.adjustable) EditorProperties("Control colors") {
        val look = tile.appearance
        val modes = listOf("Hardware finish", "Follow theme", "Custom")
        val keys = listOf(null, "theme", "custom")
        EditorChoice("Colors", modes[keys.indexOf(look.controlColorMode)], modes) {
            change(tile.copy(appearance = look.copy(controlColorMode = keys[it])))
        }
        if (look.controlColorMode == "custom") {
            val dial = tile.rotary == true
            KeyColor(if (dial) "Knob face" else "Slider rail", look.controlFaceColor) {
                change(tile.copy(appearance = look.copy(controlFaceColor = it)))
            }
            KeyColor(if (dial) "Knob indicator" else "Slider indicator", look.controlIndicatorColor) {
                change(tile.copy(appearance = look.copy(controlIndicatorColor = it)))
            }
        }
    }
    if (!LocalTelevision.current && (field.button || tile.rotary == true || tile.artwork.hasTransport)) {
        EditorProperties("Touch") {
            AppearanceChoices("Haptic feedback", listOf("off", "soft", "firm"), tile.appearance.buttonHaptics) {
                change(tile.copy(appearance = tile.appearance.copy(buttonHaptics = it)))
            }
        }
    }
    if (hadTitle || field == PlayerField.UpNext || field == PlayerField.Text) EditorProperties("Content") {
        if (hadTitle || field == PlayerField.UpNext) {
            OutlinedTextField(tile.sectionTitle, { if (it.length <= 64) change(tile.copy(sectionTitle = it)) },
                Modifier.fillMaxWidth(), label = { Text("Section title") }, placeholder = { Text(field.title) }, singleLine = true)
        }
        if (field == PlayerField.UpNext) EditorSwitch("Show upcoming tracks", tile.preview) { change(tile.copy(preview = it)) }
        if (field == PlayerField.Text) CaptionEditor(tile, change)
    }
    if (field == PlayerField.Lyrics) EditorProperties("Lyrics") {
        val options = listOf("In artwork", "Full screen")
        EditorChoice("Display", options[if (tile.lyricsMode == LyricsMode.Sheet) 1 else 0], options) {
            change(tile.copy(lyricsMode = if (it == 0) LyricsMode.Artwork else LyricsMode.Sheet))
        }
        Text("If there isn’t room over the artwork, lyrics open full screen.", color = muted,
            style = MaterialTheme.typography.bodySmall)
    }
    if (field.ambient) EditorProperties(field.title) { AmbientControls(tile, change) }
    if (field == PlayerField.Artwork) {
        val media = grid.skin?.media ?: "original"
        if (media != "original") EditorProperties("Artwork") {
            Text("Using " + media.propertyTitle() + " from the layout.", color = muted)
            if (media == "realistic") RecordArtwork(tile, change)
            SecondaryButton(useArtwork, Modifier.fillMaxWidth()) { Text("Use original artwork settings") }
        } else ArtworkProperties(tile, grid.skin, useBackground, change)
    }
    if (!field.button && field.canLabel && tile.rim == null) {
        CollapsibleSection("Details", initiallyExpanded = false, summary = tile.buttonLabel ?: "Label") {
            if (field.canChooseIcon) IconProperties(tile, change)
            LabelProperties(tile, change)
        }
    }
    if (tile.rim != null) {
        AppearanceChoices("Text size", listOf("small", "normal", "large"), tile.appearance.textSize) {
            change(tile.copy(appearance = tile.appearance.copy(textSize = it)))
        }
        return
    }
    if (field.metadata) CollapsibleSection(
        title = "Typography & Curve",
        initiallyExpanded = true,
        summary = buildString {
            append((tile.infoStyle ?: InfoStyle.Plain).name)
            if (abs(tile.clampedCurveAngle) >= 1f) append(" · ${tile.clampedCurveAngle.roundToInt()}° arc")
        }
    ) {
        EditorChoice("Text style", (tile.infoStyle ?: InfoStyle.Plain).name, InfoStyle.entries.map { it.name }) {
            change(tile.copy(infoStyle = InfoStyle.entries[it]))
        }
        AppearanceChoices("Text size", listOf("small", "normal", "large"), tile.appearance.textSize) {
            change(tile.copy(appearance = tile.appearance.copy(textSize = it)))
        }
        val weightLabel = TileFontWeight.entries.firstOrNull { it.key == tile.fontWeight }?.title ?: "Automatic"
        EditorChoice("Font weight", weightLabel, listOf("Automatic") + TileFontWeight.entries.map { it.title }) {
            change(tile.copy(fontWeight = TileFontWeight.entries.getOrNull(it - 1)?.key))
        }
        val spacing = tile.clampedLetterSpacing ?: if (tile.infoStyle == InfoStyle.Engraved) 1f else 0f
        EditorSlider(
            label = "Letter spacing",
            value = spacing,
            range = PlayerTile.MIN_LETTER_SPACING..PlayerTile.MAX_LETTER_SPACING,
            display = if (tile.letterSpacing == null) "Auto" else String.format(java.util.Locale.US, "%.1f sp", spacing),
            onReset = if (tile.letterSpacing != null) { { change(tile.copy(letterSpacing = null)) } } else null
        ) { next ->
            val stepped = (next * 2f).roundToInt() / 2f
            change(tile.copy(letterSpacing = stepped.coerceIn(PlayerTile.MIN_LETTER_SPACING, PlayerTile.MAX_LETTER_SPACING)))
        }
        EditorSwitch("Marquee scroll", tile.marquee == true) { change(tile.copy(marquee = it)) }
        EditorSwitch("Text shadow", tile.textShadow == true) { change(tile.copy(textShadow = it)) }
        EditorSwitch("Text outline", tile.textOutline == true) { change(tile.copy(textOutline = it)) }
        EditorSwitch("Vertical text", tile.appearance.textOrientation == "vertical") {
            change(tile.copy(appearance = tile.appearance.copy(textOrientation = if (it) "vertical" else "horizontal")))
        }
        val limits = listOf("Unlimited") + (1..8).map { it.toString() }
        EditorChoice("Maximum lines", limits[tile.maxLines], limits) { change(tile.copy(maxLines = it)) }
        if (tile.maxLines > 1) EditorSwitch("Reserve all lines", tile.appearance.reserveLines == true) {
            change(tile.copy(appearance = tile.appearance.copy(reserveLines = it)))
        }
        HorizontalDivider(color = muted.copy(alpha = .2f))
        if (tile.rim == null) {
            val angle = tile.clampedCurveAngle
            val angleLabel = when {
                abs(angle) < 1f -> "0° (Straight)"
                angle > 0f -> "+${angle.roundToInt()}° (Top arc)"
                else -> "${angle.roundToInt()}° (Bottom arc)"
            }
            EditorSlider(
                label = "Curve angle",
                value = angle,
                range = PlayerTile.MIN_CURVE_ANGLE..PlayerTile.MAX_CURVE_ANGLE,
                display = angleLabel,
                onReset = if (abs(angle) >= 1f || tile.curveAngle != null) { { change(tile.copy(curveAngle = null, curveRadius = null)) } } else null
            ) { next ->
                val snapped = if (abs(next) < 3f) 0f else (next / 5f).roundToInt() * 5f
                change(tile.copy(curveAngle = snapped.coerceIn(PlayerTile.MIN_CURVE_ANGLE, PlayerTile.MAX_CURVE_ANGLE)))
            }
            if (abs(angle) >= 1f) {
                val radius = tile.clampedCurveRadius
                EditorSlider(
                    label = "Curve radius",
                    value = radius,
                    range = PlayerTile.MIN_CURVE_RADIUS..PlayerTile.MAX_CURVE_RADIUS,
                    display = String.format(java.util.Locale.US, "%.2f×", radius),
                    onReset = if (tile.curveRadius != null) { { change(tile.copy(curveRadius = null)) } } else null
                ) { next ->
                    val stepped = (next * 20f).roundToInt() / 20f
                    change(tile.copy(curveRadius = stepped.coerceIn(PlayerTile.MIN_CURVE_RADIUS, PlayerTile.MAX_CURVE_RADIUS)))
                }
            }
        }
    }
    CollapsibleSection(
        title = "Box & Style",
        initiallyExpanded = false,
        summary = buildString {
            append("${tile.cornerRadius ?: 6}dp radius")
            tile.backgroundOpacity?.let { append(" · $it% fill") }
            if (tile.borderDp > 0f) append(" · ${tile.borderWidth}dp border")
        }
    ) {
        Step("Corner radius (dp)", tile.cornerRadius ?: 6, 0..48) { change(tile.copy(cornerRadius = it)) }
        KeyColor("Background tint", tile.backgroundTint) { change(tile.copy(backgroundTint = it)) }
        val opacity = tile.backgroundOpacity ?: if (tile.backgroundTint != null) 100 else 0
        EditorSlider(
            label = "Background opacity",
            value = opacity.toFloat(),
            range = 0f..100f,
            display = if (tile.backgroundOpacity == null && tile.backgroundTint == null) "Off" else "$opacity%",
            onReset = if (tile.backgroundOpacity != null) { { change(tile.copy(backgroundOpacity = null)) } } else null
        ) { next ->
            change(tile.copy(backgroundOpacity = next.roundToInt().coerceIn(0, 100)))
        }
        if (grid.skin != null) {
            Step("Border width (dp)", tile.borderHalfSteps ?: 0, 0..16, (tile.borderWidth ?: 0).toString()) {
                change(tile.copy(borderHalfSteps = it))
            }
        } else {
            Step("Border width (dp)", tile.borderDp.toInt(), 0..6) { change(tile.copy(borderHalfSteps = it * 2)) }
        }
    }
    val activeVisibility = TileVisibility.entries.firstOrNull { it.key == tile.visibility } ?: TileVisibility.Always
    CollapsibleSection(
        title = "Visibility",
        initiallyExpanded = false,
        summary = activeVisibility.title
    ) {
        EditorChoice("Show item", activeVisibility.title, TileVisibility.entries.map { it.title }) {
            val next = TileVisibility.entries[it]
            change(tile.copy(visibility = next.key.takeUnless { next == TileVisibility.Always }))
        }
        Text(
            when (activeVisibility) {
                TileVisibility.Always -> "Always shown on the Now Playing screen."
                TileVisibility.WhenPlaying -> "Shown only while playback is active."
                TileVisibility.WhenLyricsHidden -> "Hidden when inline lyrics are open over artwork."
                TileVisibility.WhenOnline -> "Hidden when using offline-only mode."
            },
            color = muted,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
internal fun RecordArtwork(tile: PlayerTile, change: (PlayerTile) -> Unit) {
    val art = tile.artwork
    EditorChoice("Record artwork", if (art.fullRecord) "Full record" else "Center label", listOf("Center label", "Full record")) {
        change(tile.copy(artwork = art.copy(recordCoverage = if (it == 0) "label" else "full")))
    }
}

@Composable
private fun ArtworkProperties(tile: PlayerTile, skin: PlayerSkin?, useBackground: () -> Unit, change: (PlayerTile) -> Unit) {
    val art = tile.artwork
    fun update(next: GridArtwork) = change(tile.copy(artwork = next))
    EditorProperties("Artwork") {
        val styles = listOf("cover", "turntable", "cassette", "cd")
        val labels = listOf("Cover", "Turntable", "Cassette", "CD")
        EditorChoice("Style", labels[styles.indexOf(art.style ?: "cover").coerceAtLeast(0)], labels) {
            update(art.copy(style = styles[it]).compatibleColors())
        }
        if (art.style == "cassette") {
            val types = listOf("original", "portable", "deck")
            val names = listOf("Original", "Portable", "Silver deck")
            EditorChoice("Cassette player", names[types.indexOf(art.cassette ?: "original").coerceAtLeast(0)], names) {
                update(art.copy(cassette = types[it]))
            }
            EditorChoice("Orientation", if (art.vertical) "Vertical" else "Horizontal", listOf("Horizontal", "Vertical")) {
                update(art.copy(orientation = if (it == 0) "horizontal" else "vertical"))
            }
        }
        if (art.style == "cd") {
            EditorChoice("CD player", if (art.cd == "portable") "Portable" else "Clear lid", listOf("Clear lid", "Portable")) {
                update(art.copy(cd = if (it == 0) "clear" else "portable"))
            }
        }
        if (art.hasTransport) {
            EditorChoice("Media label", if (art.trackLabel) "Track details" else "Album artwork", listOf("Album artwork", "Track details")) {
                update(art.copy(mediaLabel = if (it == 0) "artwork" else "track"))
            }
        }
        if (art.style == "turntable") {
            RecordArtwork(tile, change)
            val designs = listOf("classic", "listening-room", "halo")
            val names = listOf("Classic", "Listening Room", "Halo")
            EditorChoice("Turntable", names[designs.indexOf(art.deckDesign ?: "classic")], names) {
                update(art.copy(deckDesign = designs[it]))
            }
            EditorChoice("Tonearm", names[designs.indexOf(art.armDesign ?: "classic")], names.take(2)) {
                update(art.copy(armDesign = designs[it]))
            }
        }
        EditorSwitch("Allow controls over artwork", art.behind == true) { update(art.copy(behind = it)) }
        Text("In Visuals, choose Use layout or cover to see this design during playback.", color = muted,
            style = MaterialTheme.typography.bodySmall)
    }
    if (art.style == "cd" || art.style == "turntable") EditorProperties("Motion") {
        val motion = when {
            art.spin == false -> "Stationary"
            art.spin == true || art.style == "turntable" && art.rpm != null -> "Spin"
            else -> "Device default"
        }
        EditorChoice("Rotation", motion, listOf("Device default", "Spin", "Stationary")) {
            update(when (it) {
                0 -> if (art.style == "cd") art.copy(spin = null) else art.copy(spin = null, rpm = null)
                else -> art.copy(spin = it == 1)
            })
        }
        if (art.style == "turntable" && art.spin != false) {
            val speeds = RecordSpeed.choices.drop(1)
            EditorChoice("Speed", art.speed?.title ?: "Device speed", listOf("Device speed") + speeds.map { it.title }) {
                update(art.copy(rpm = speeds.getOrNull(it - 1)?.rpm, spin = true))
            }
        }
    }
    EditorProperties("Finish & colors") {
        if (art.style in listOf("cd", "cassette", "turntable")) {
            AppearanceChoices("Artwork finish", listOf("theme", "graphite", "silver", "walnut", "ivory", "cobalt", "berry"), art.finish) {
                change(if ("background" in skin?.locks.orEmpty()) tile.copy(artwork = art.copy(finish = it)) else tile.withArtworkFinish(it))
            }
        }
        if ("background" in skin?.locks.orEmpty()) Text("Unlock Background in Style to change the player finish.", color = muted)
        else if (skin != null && skin.surface != "theme") {
            Text("The ${skin.surface} background takes priority.", color = muted)
            SecondaryButton(useBackground, Modifier.fillMaxWidth()) { Text("Use artwork background") }
        } else {
            tile.extendMaterial?.let { material ->
                EditorSwitch("Extend " + material.key + " across player", tile.finishLinked) { change(tile.extendingFinish(it)) }
            }
            EditorChoice("Background finish", (tile.playerFinish ?: PlayerFinish.Theme).title, PlayerFinish.entries.map { it.title }) {
                change(tile.withBackground(PlayerFinish.entries[it]))
            }
        }
        if (art.hasTransport) {
            KeyColor("Player housing", art.deckColor) { update(art.copy(deckColor = it)) }
            if (art.style == "cassette") KeyColor("Cassette shell", art.tapeColor) { update(art.copy(tapeColor = it)) }
        }
    }
}

internal fun String.propertyTitle() = replace('-', ' ').replaceFirstChar { it.uppercase() }

@Composable
private fun IconProperties(tile: PlayerTile, change: (PlayerTile) -> Unit) {
    val look = tile.appearance
    val choices = TileAppearance.glyphs
    val current = if (tile.playIcon) "play" else look.glyph ?: "default"
    EditorChoice("Icon", current.propertyTitle(), choices.map { it.propertyTitle() }) { i ->
        val value = choices[i]
        val play = value == "play" && tile.field.centerKey
        change(tile.copy(playIcon = play, appearance = look.copy(
            glyph = value.takeUnless { play || it == "default" },
            showLabel = if (value == "none" && tile.field.button) true else look.showLabel
        )))
    }
    if (tile.field.metadata && current !in listOf("none", "default"))
        Step("Icon size", tile.iconSize ?: 18, 12..64) { change(tile.copy(iconSize = it)) }
}

@Composable
private fun LabelProperties(tile: PlayerTile, change: (PlayerTile) -> Unit) {
    val look = tile.appearance
    fun set(next: TileAppearance) = change(tile.copy(appearance = next))
    val textOnly = tile.field.button && look.glyph == "none"
    EditorSwitch("Show label", look.showLabel == true || textOnly) { visible ->
        set(look.copy(showLabel = visible, glyph = look.glyph.takeUnless { !visible && textOnly }))
    }
    if (look.showLabel == true || textOnly) {
        OutlinedTextField(look.labelName.orEmpty(), { if (it.length <= 64) set(look.copy(labelName = it.ifBlank { null })) },
            Modifier.fillMaxWidth(), label = { Text("Label") }, placeholder = { Text(tile.displayTitle) }, singleLine = true)
        if (!textOnly) AppearanceChoices("Label position", listOf("above", "below"), look.labelPosition) {
            set(look.copy(labelPosition = it))
        }
    }
}

@Composable
private fun ButtonProperties(tile: PlayerTile, skin: PlayerSkin?, glass: Boolean, change: (PlayerTile) -> Unit) {
    val look = tile.appearance
    fun set(next: TileAppearance) = change(tile.copy(appearance = next))
    val inherits = tile.inheritsFinish(skin)
    EditorProperties("Icon & label") {
        LabelProperties(tile, change)
        if (tile.field.canChooseIcon) IconProperties(tile, change)
        if (tile.field == PlayerField.Transport) {
            EditorSwitch("Outline play icon", tile.playIcon) { change(tile.copy(playIcon = it)) }
        }
    }
    if (!glass) {
        if (inherits) {
            Text("Using Playback finish · " + skin?.keyFor(tile.field)?.propertyTitle(), color = muted)
            SecondaryButton({ set(look.copy(customKey = true)) }, Modifier.fillMaxWidth()) { Text("Customize this button") }
        } else if (tile.field.skinLayer == "controls" && tile.individualKey && skin != null) {
            TextButton({ change(tile.copy(keyArt = null, appearance = look.copy(
                customKey = false, buttonColor = null, buttonIconColor = null))) }) { Text("Match playback") }
        }
        ArtChoices(tile, change)
        if (!inherits && tile.keyArt == null) {
            CollapsibleSection("Button style", initiallyExpanded = false,
                summary = tile.buttonStyle?.key?.propertyTitle() ?: "Follow player") {
                ButtonStyleSwatches(tile, change)
            }
        }
    }
    if ((glass || inherits) && look.glyph == "none") return
    CollapsibleSection("Details", initiallyExpanded = false, summary = if (glass || inherits) "Icon sizing" else "Sizing & colors") {
        if (look.glyph != "none") {
            AppearanceChoices("Icon sizing", listOf("fixed", "fill"), look.iconMode) { set(look.copy(iconMode = it)) }
            if (look.iconMode != "fill") Step(if (tile.field == PlayerField.Rating) "Star size" else "Icon size",
                tile.iconSize ?: if (tile.field.centerKey) 28 else 24, 12..64) { change(tile.copy(iconSize = it)) }
        }
        if (!glass && !inherits) {
            if (tile.keyArt == null) {
                EditorChoice("Base material", tile.buttonFinish?.key?.propertyTitle() ?: "Automatic",
                    listOf("Automatic") + DeckKeyFinish.entries.map { it.key.propertyTitle() }) {
                    change(tile.copy(buttonFinish = DeckKeyFinish.entries.getOrNull(it - 1)))
                }
                KeyColor("Key color", look.buttonColor) { set(look.copy(buttonColor = it)) }
            }
            if (tile.keyArt !in listOf("chrome", "bakelite") && (tile.keyArt != null ||
                tile.buttonStyle !in listOf(DeckKeyStyle.Round, DeckKeyStyle.GlassRound))) {
                AppearanceChoices("Key shape", listOf("vertical", "horizontal"), look.buttonOrientation) {
                    set(look.copy(buttonOrientation = it))
                }
            }
            KeyColor("Icon color", look.buttonIconColor) { set(look.copy(buttonIconColor = it)) }
        }
    }
}

@Composable
private fun AppearanceChoices(title: String, options: List<String>, current: String?, set: (String?) -> Unit) {
    EditorChoice(title, current?.propertyTitle() ?: "Automatic", listOf("Automatic") + options.map { it.propertyTitle() }) {
        set(options.getOrNull(it - 1))
    }
}

@Composable
internal fun KeyColor(title: String, value: String?, mixed: Boolean = false, set: (String?) -> Unit) {
    val palette = listOf("Pearl" to "#eeeeea", "Silver" to "#bec8cc", "Slate" to "#505c62",
        "Bronze" to "#8f5936", "Gold" to "#cba85f", "Onyx" to "#171a1b", "Teal" to "#247976", "Orange" to "#c76722", "Red" to "#a32d25",
        "Blue" to "#335b70", "Cream" to "#fff2d9", "Black" to "#191b20")
    val selected = if (mixed) "Mixed" else palette.firstOrNull { it.second.equals(value, true) }?.first ?: value ?: "Automatic"
    var input by remember(title, value) { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        EditorChoice(title, selected, listOf("Automatic", "Hex color…") + palette.map { it.first }, Modifier.weight(1f)) {
            if (it == 1) input = value ?: "#" else set(palette.getOrNull(it - 2)?.second)
        }
        value?.let { ColorSample(it) }
    }
    input?.let { raw ->
        val hex = raw.trim().removePrefix("#")
        val valid = hex.length == 6 && hex.all { it in "0123456789abcdefABCDEF" }
        val accept = { if (valid) { input = null; set("#" + hex.lowercase()) } }
        OutlinedTextField(raw, { if (it.length <= 7) input = it }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Hex color") }, placeholder = { Text("#RRGGBB") },
            trailingIcon = { if (valid) ColorSample("#$hex") },
            isError = hex.length >= 6 && !valid)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton({ input = null }) { Text(LocalLanguage.current.active[InterfaceLabel.Cancel]) }
            PrimaryButton(enabled = valid, onClick = accept) { Text("Use color") }
        }
    }
}

@Composable
private fun ColorSample(hex: String) {
    val rgb = hex.removePrefix("#").toIntOrNull(16) ?: return
    val shape = androidx.compose.foundation.shape.CircleShape
    Box(Modifier.size(24.dp).background(Color(rgb or 0xff000000.toInt()), shape).border(1.dp, muted, shape))
}

@Composable
private fun Step(label: String, n: Int, range: IntRange, display: String = n.toString(), change: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("$label  $display", Modifier.weight(1f))
        IconButton({ change(n - 1) }, enabled = n > range.first,
            modifier = Modifier.semantics { contentDescription = "Decrease $label"; stateDescription = display }) { Text("−") }
        IconButton({ change(n + 1) }, enabled = n < range.last,
            modifier = Modifier.semantics { contentDescription = "Increase $label"; stateDescription = display }) { Text("+") }
    }
}

@Composable
internal fun SampleTile(tile: PlayerTile, deckKey: DeckKey?, preview: Boolean, selected: Boolean,
                        invalid: Boolean, handle: Boolean, phone: Boolean = false, selectable: Boolean = true,
                        locked: Boolean = false, choose: () -> Unit) {
    var focus by remember { mutableStateOf(false) }
    val color = when { invalid -> warning; selected || focus -> lime; phone -> muted.copy(alpha = .28f); else -> muted }
    val shape = RoundedCornerShape((tile.cornerRadius ?: 6).dp)
    val modifier = if (tile.rim != null && !preview) Modifier
        .then(if (selectable) Modifier.clickable(onClick = choose) else Modifier)
        .semantics { contentDescription = tile.editorTitle; this.selected = selected }
        .drawBehind {
            if (selected) {
                val diameter = size.width * .94f
                val inset = (size.width - diameter) * .5f
                drawArc(color, if (tile.rim == "above") 194f else 14f, 152f, false, Offset(inset, inset),
                    androidx.compose.ui.geometry.Size(diameter, diameter), style = androidx.compose.ui.graphics.drawscope.Stroke(1.dp.toPx()))
            }
        }
    else if (preview) Modifier.testTag("preview-" + tile.id).tileBoxStyle(tile) else Modifier.padding(1.dp).tileBoxStyle(tile)
        .border(if (selected || focus) 2.dp else 1.dp, color, shape)
        .background(if (phone) Color.Transparent else if (focus) lime else panel, shape).onFocusChanged { focus = it.isFocused }
        .then(if (selectable) Modifier.clickable(onClick = choose) else Modifier).semantics {
            contentDescription = tile.editorTitle
            this.selected = selected
            if (locked) stateDescription = "Locked"
        }
    Box(Modifier.fillMaxSize().then(modifier).padding(tile.contentPadding.dp), contentAlignment = Alignment.Center) {
        TileContent(tile) {
            if (tile.field == PlayerField.Fireplace) Fireplace(tile, active = false)
            else if (tile.field == PlayerField.Clock) PlayerClock(tile, active = false)
            else if (tile.field == PlayerField.Vu) StereoVu()
            else if (tile.field == PlayerField.Artwork) {
                val mode = tile.artwork.mode(tile.playerFinish)
                val skin = LocalPlayerSkin.current
                if (skin != null && skin.media != "original") SkinArtwork(skin, tile)
                else if (mode.turntable) DeckPlacement { SampleTurntable(mode, tile.artwork) }
                else if (mode.disc || mode.cassette) DeckPlacement { SampleDeck(mode, tile.artwork, Modifier.aspectRatio(1f)) }
                else if (phone) SampleSunset(if (tile.fadedCover) Modifier.fillMaxSize().phoneCoverFade()
                    else Modifier.aspectRatio(1f))
                else Box(Modifier.aspectRatio(1f).background(Brush.linearGradient(listOf(Color(0xff6154ab),
                    Color(0xff152745), Color(0xff499db6))), shape), contentAlignment = Alignment.Center) {
                    Text("♫", fontSize = if (preview) 68.sp else 30.sp, color = Color.White)
                }
            } else if ((phone || preview) && tile.rotary == true) {
                DialFace(tile, .38f, if (tile.field == PlayerField.Volume) "38%" else tile.timeline.stamp(84000, 222000))
            } else if ((phone || preview) && tile.field == PlayerField.Volume) {
                Rail(SeekStyle.Standard, .38f, 0f, emptyList(), false, Modifier.fillMaxWidth(), tile = tile)
            } else if ((phone || preview) && tile.field.progress) {
                Box(Modifier.background(if (tile.showsFader)
                    Color(0xff1b2328).copy(alpha = (tile.appearance.faderOpacity ?: 100) / 100f) else Color.Transparent, shape)) {
                    PlaybackBarPreview(tile.timeline, tile = tile)
                }
            } else if (tile.field == PlayerField.TrackInfo && (phone || preview)) {
                Column(Modifier.fillMaxSize()) {
                    for (part in tile.displayTiles()) Box(Modifier.weight(part.h.toFloat()).fillMaxWidth()) {
                        StyledPlayerCaption(part, part.sampleCaption(), television = false, animateMarquee = preview)
                    }
                }
            } else if (tile.field.metadata && (phone || preview || abs(tile.clampedCurveAngle) >= 1f)) {
                StyledPlayerCaption(tile, tile.sampleCaption(), television = false, animateMarquee = preview)
            } else if (phone) PhoneTileSample(tile, deckKey, preview)
            else {
                val text = if (!preview) tile.displayTitle else when (tile.field) {
                    PlayerField.Toggle, PlayerField.Play -> if (tile.playIcon) "▷" else "▶"
                    PlayerField.Pause -> "Ⅱ"
                    PlayerField.Previous -> "◀◀"
                    PlayerField.Next -> "▶▶"
                    PlayerField.UpNext -> tile.displayTitle + if (tile.preview) LocalCaptionSample.current.nextRows else ""
                    PlayerField.QueuePanel -> "Play queue\n\n♫   " + LocalCaptionSample.current.title + LocalCaptionSample.current.nextRows
                    PlayerField.Elapsed -> "1:24"
                    PlayerField.Duration -> "3:42"
                    PlayerField.Remaining -> "−2:18"
                    else -> tile.sampleCaption()
                }
                if (preview && deckKey != null) DeckFaceplate(deckKey) { fg ->
                    if (tile.field == PlayerField.Levels) {
                        val size = if (tile.appearance.iconMode == "fill") Modifier.fillMaxSize(.58f) else Modifier.size((tile.iconSize ?: 24).dp)
                        TransportGlyph(Transport.Visuals, fg, size.aspectRatio(1f), false)
                    } else Text(text, fontSize = 13.sp, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else if (preview && tile.field.metadata) StyledPlayerCaption(tile, text, television = false, animateMarquee = true)
                else Text(text,
                    textAlign = if (!preview) TextAlign.Center else when (tile.align) {
                        TileAlign.Start -> TextAlign.Start
                        TileAlign.Center -> TextAlign.Center
                        TileAlign.End -> TextAlign.End
                    }, fontSize = if (preview) 15.sp else 10.sp, lineHeight = if (preview) 17.sp else 11.sp,
                    fontWeight = FontWeight.Bold, maxLines = when {
                        tile.field == PlayerField.QueuePanel || tile.field == PlayerField.UpNext -> 8
                        tile.maxLines == 0 -> Int.MAX_VALUE
                        else -> tile.maxLines
                    },
                    overflow = TextOverflow.Ellipsis, color = if (focus) ink else if (preview) lettering else color)
            }
        }
        if (selected && handle && !preview && tile.rim == null) {
            val foreground = MaterialTheme.colorScheme.onPrimary
            val grip = Modifier.align(Alignment.BottomEnd).size(18.dp).background(color)
            if (locked) GroupLockIcon(true, foreground, grip) else Canvas(grip) {
                val s = size.minDimension
                fun line(x: Float, y: Float, x2: Float, y2: Float) =
                    drawLine(foreground, Offset(x * s, y * s), Offset(x2 * s, y2 * s), 1.dp.toPx())
                line(.24f, .76f, .76f, .24f)
                line(.24f, .76f, .24f, .5f)
                line(.24f, .76f, .5f, .76f)
                line(.76f, .24f, .5f, .24f)
                line(.76f, .24f, .76f, .5f)
            }
        }
    }
}
