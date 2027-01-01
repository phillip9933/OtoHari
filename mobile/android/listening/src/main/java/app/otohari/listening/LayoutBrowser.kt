package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.PlaybackPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

private enum class LayoutSource { Device, Community }

@Composable
internal fun LayoutBrowser(prefs: PlaybackPreferences, profile: LayoutTarget, current: PlayerGrid,
                           television: Boolean,
                           transfer: () -> Unit, close: () -> Unit,
                           fromPlayer: Boolean = false, recovered: Boolean = false, use: (PlayerGrid) -> Unit = {},
                           apply: (PlayerGrid) -> Unit) {
    var copies by remember(prefs) { mutableStateOf(prefs.layoutCopies()) }
    val grids by prefs.grids.collectAsState()
    val local = remember(copies, grids, profile) { LayoutChoice.local(profile, grids, copies) }
    var category by remember { mutableStateOf<LayoutCategory?>(null) }
    var preview by remember { mutableStateOf<LayoutChoice?>(null) }
    var finishOnly by remember { mutableStateOf(false) }
    var naming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var source by remember(profile, prefs) { mutableStateOf(LayoutSource.Device) }
    val community = source == LayoutSource.Community
    var request by remember { mutableIntStateOf(0) }
    var catalog by remember(profile) { mutableStateOf<List<CommunityLayout>?>(null) }
    var remote by remember(profile) { mutableStateOf(emptyList<LayoutChoice>()) }
    var next by remember(profile) { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf(false) }
    var galleryMessage by remember { mutableStateOf("") }
    val scroll = rememberLazyGridState()
    var returning by remember { mutableStateOf<String?>(null) }
    fun browse(value: LayoutSource) {
        if (value == source) return
        message = ""
        source = value
        category = null
        pending = value == LayoutSource.Community && catalog == null
    }
    // Session-only previews. Changing source cancels outstanding reads.
    LaunchedEffect(source, request, profile) {
        if (!pending || !community) return@LaunchedEffect
        try {
            galleryMessage = ""
            val designs = catalog ?: CommunityLayout.list(profile).also { catalog = it }
            for (design in designs.drop(next).take(10)) {
                val item = try { design.preview() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                ensureActive()
                if (item != null) remote = remote + item
                next++
            }
            galleryMessage = when {
                designs.isEmpty() -> "No compatible layouts for this screen."
                next > remote.size -> "Some previews couldn’t be verified or loaded."
                else -> ""
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { galleryMessage = "Community unavailable. Your saved layouts are on device." }
        finally { if (isActive) pending = false }
    }
    fun back() {
        val item = preview
        when {
            item != null -> { returning = item.id; preview = null }
            source != LayoutSource.Device -> browse(LayoutSource.Device)
            else -> close()
        }
    }
    BackHandler { back() }
    val choice = preview
    val designs = when {
        community -> remote
        television -> local.sortedBy { !it.removable && it.id.startsWith("preset:") && it.grid.skin != null }
        else -> local
    }
    val shown = designs.filter { category == null || it.category == category }
    val direct = fromPlayer && !recovered
    fun useNow(value: PlayerGrid) {
        // Never overwrite a custom layout without retaining a recoverable copy.
        val old = grids[profile]
        if (old != null && old != value && local.none { it.id != "active" && it.target == profile && it.grid == old }) {
            val copy = LayoutChoice.saved("Previous layout", profile, old)
            if (copy == null || !prefs.saveCopy(copy)) {
                message = "Couldn’t keep your current layout. Free space in the library or choose Customize."
                return
            }
        }
        use(value)
    }
    if (naming) {
        var name by remember { mutableStateOf(choice?.name.orEmpty()) }
        BackHandler { naming = false }
        Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.widthIn(max = 480.dp).fillMaxWidth().padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Save a copy", style = MaterialTheme.typography.titleLarge, color = lettering)
                OutlinedTextField(name, { if (it.length <= 80) name = it }, Modifier.fillMaxWidth(),
                    singleLine = true, label = { Text("Layout name") })
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    Key("Cancel") { naming = false }
                    PrimaryButton(enabled = name.isNotBlank(), onClick = {
                        val item = LayoutChoice.saved(name, profile, choice?.grid ?: current)
                        if (item != null && prefs.saveCopy(item)) {
                            copies = prefs.layoutCopies()
                            category = null
                            message = "Saved " + item.name + " on this device"
                        } else message = "Couldn’t save a copy. Check its name and available library space."
                        naming = false
                    }) { Text("Save copy") }
                }
            }
        }
        return
    }
    if (removing && choice != null) {
        AlertDialog(onDismissRequest = { removing = false }, title = { Text("Remove " + choice.name + "?") },
            text = { Text("Your player and draft will stay as they are.") },
            confirmButton = { Key("Remove copy") {
                message = if (prefs.removeCopy(choice.id)) "Removed copy" else "Couldn’t remove copy"
                copies = prefs.layoutCopies()
                removing = false
                preview = null
            } }, dismissButton = { Key("Cancel") { removing = false } })
    }
    Column(Modifier.fillMaxSize().then(if (fromPlayer) Modifier.padding(horizontal = 14.dp, vertical = 8.dp) else Modifier),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val backLabel = LocalLanguage.current.active[InterfaceLabel.Back]
        if (television) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Key(backLabel, click = ::back)
                Text(choice?.name ?: "Layout library", modifier = Modifier.weight(1f), color = lettering,
                    style = MaterialTheme.typography.titleLarge, maxLines = 2)
                if (choice == null && source == LayoutSource.Device) {
                    Key("Save a copy") { naming = true }
                    Key("Import or share layout", click = transfer)
                }
            }
        } else {
            LayoutBar(choice?.name, source, backLabel, ::back, transfer) { naming = true }
        }
        if (!television && choice != null) {
            val index = shown.indexOfFirst { it.id == choice.id }
            // Keep quick changes local to this review. Saving or downloading a copy
            // still refers to the original design, and Finish only remains independent.
            var remix by remember(choice) { mutableStateOf(choice.grid) }
            val grid = if (finishOnly && choice.grid.hasFinish) current.applyingFinish(choice.grid) else remix
            fun move(step: Int) {
                shown.getOrNull(index + step)?.let {
                    message = ""
                    preview = it
                    if (!it.grid.hasFinish) finishOnly = false
                }
            }
            LayoutReview(choice, index, shown.size, profile, grid, finishOnly,
                direct, community, copies.any { it.id == choice.id }, message,
                ::move, { finishOnly = it }, { remix = it }, { apply(grid) }, { useNow(grid) },
                { removing = true }) {
                if (prefs.saveCopy(choice)) {
                    copies = prefs.layoutCopies()
                    message = "Saved on device"
                } else message = "Couldn’t save. Check available library space."
            }
            return@Column
        }
        if (choice != null) {
            Text(profile.title + " · " + choice.label(profile), color = muted)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val w = minOf(maxWidth, maxHeight * profile.ratio)
                LayoutSample(choice.grid, profile, Modifier.size(w, w / profile.ratio), phone = !television)
            }
            if (choice.grid.hasFinish) {
                Text("Finish only changes the background and playback keys. Your positions and locked sections stay in place.",
                    color = muted, style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EntryKey("Apply to draft", television, selected = true) { apply(choice.grid) }
                if (choice.grid.hasFinish) {
                    Key("Finish only") {
                        apply(current.applyingFinish(choice.grid))
                    }
                }
                if (community && copies.none { it.id == choice.id }) Key("Download") {
                    if (prefs.saveCopy(choice)) {
                        copies = prefs.layoutCopies()
                        message = "Saved on device"
                    } else message = "Couldn’t save. Check available library space."
                } else if (community) Text("On device", color = lime, modifier = Modifier.align(Alignment.CenterVertically))
                else if (choice.removable) Key("Remove copy") { removing = true }
            }
            if (message.isNotEmpty()) Text(message, color = lime)
            return@Column
        }
        if (television) {
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EntryKey("On device", returning == null, source == LayoutSource.Device) { browse(LayoutSource.Device) }
                Key("Community", community) { browse(LayoutSource.Community) }
                Text(profile.title, color = muted)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Key("All", category == null) { category = null }
                for (option in LayoutCategory.entries) Key(option.title, category == option) { category = option }
            }
        } else {
            LayoutTools(source == LayoutSource.Device, category, { category = it }) {
                browse(if (source == LayoutSource.Device) LayoutSource.Community else LayoutSource.Device)
            }
        }
        if (message.isNotEmpty()) Text(message, color = lime)
        if (community) {
            if (pending) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (galleryMessage.isNotEmpty()) Text(galleryMessage, color = muted)
            if (!pending) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (next < (catalog?.size ?: 0)) Key("Load more") { pending = true; request++ }
                Key("Refresh") { catalog = null; next = 0; remote = emptyList(); pending = true; request++ }
            }
        }
        if (!community && !television) FinishDownload(prefs)
        if (shown.isEmpty() && community && !pending && galleryMessage.isEmpty()) Text("No matches in loaded layouts.", color = muted)
        if (source == LayoutSource.Device && shown.isEmpty()) Text("No saved layouts match this style.", color = muted)
        val selected = designs.firstOrNull { it.grid == current }?.id
        LaunchedEffect(category, source) {
            val index = shown.indexOfFirst { it.id == returning }
            if (index >= 0) {
                if (scroll.layoutInfo.visibleItemsInfo.none { it.index == index }) scroll.scrollToItem(index)
                if (!television) returning = null
            } else if (shown.isNotEmpty()) scroll.scrollToItem(0)
        }
        LazyVerticalGrid(GridCells.Adaptive(if (television) 224.dp else if (profile.wide) 164.dp else 134.dp),
            state = scroll, modifier = Modifier.weight(1f), contentPadding = PaddingValues(4.dp, 4.dp, 4.dp, 28.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            items(shown, key = { it.id }) { item ->
                val active = item.id == selected
                var focused by remember { mutableStateOf(false) }
                val shape = RoundedCornerShape(14.dp)
                val focus = if (television && returning == item.id) {
                    // Only request focus once the lazy grid has actually composed this card.
                    val card = remember { FocusRequester() }
                    LaunchedEffect(item.id) {
                        withFrameNanos { }
                        card.requestFocus()
                        returning = null
                    }
                    Modifier.focusRequester(card)
                } else Modifier
                val cardModifier = if (television) {
                    focus.clip(shape).background(panel)
                        .border(if (focused) 4.dp else 1.dp, if (focused || active) lime else MaterialTheme.colorScheme.outlineVariant, shape)
                } else {
                    focus.phonePanel(panel, shape)
                        .border(if (focused) 4.dp else 1.dp, if (focused || active) lime else MaterialTheme.colorScheme.outlineVariant, shape)
                }
                Column(cardModifier
                    .onFocusChanged { focused = it.isFocused }.clickable { message = ""; finishOnly = false; preview = item }
                    .semantics { this.selected = active; role = Role.Button }
                    .padding(if (television) 10.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LayoutSample(item.grid, profile, Modifier.fillMaxWidth().aspectRatio(profile.ratio).clip(RoundedCornerShape(8.dp)), phone = !television)
                    Text(item.name, color = if (active) lime else lettering, fontSize = if (television) 18.sp else 15.sp)
                    val saved = community && copies.any { it.id == item.id }
                    val status = when {
                        active && recovered -> "✓ Draft · "
                        active && item.id == "active" -> "✓ "
                        active -> "✓ In use · "
                        saved -> "On device · "
                        else -> ""
                    }
                    Text(status + item.label(profile), color = muted,
                        fontSize = if (television) 15.sp else 12.sp)
                }
            }
            if (!community && television) item(span = { GridItemSpan(maxLineSpan) }) { FinishDownload(prefs) }
        }
    }
}

@Composable
private fun LayoutBar(preview: String?, source: LayoutSource, backLabel: String,
                      back: () -> Unit, transfer: () -> Unit, copy: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 340.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SubpageBackButton(backLabel, back)
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(preview ?: "Layout library", color = lettering, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = if (preview == null && source == LayoutSource.Device) MaterialTheme.typography.titleMedium
                        else MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                if (preview == null) {
                    val location = when (source) {
                        LayoutSource.Device -> "On device"
                        LayoutSource.Community -> "Community"
                    }
                    Text(location, style = MaterialTheme.typography.bodySmall, color = muted)
                }
            }
            if (preview == null && source == LayoutSource.Device) {
                TextButton(onClick = copy, modifier = Modifier.heightIn(min = 48.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)) {
                    val tint = LocalContentColor.current
                    Canvas(Modifier.size(19.dp).then(if (compact) Modifier.semantics { contentDescription = "Save a copy" } else Modifier)) {
                        val u = size.minDimension / 24f
                        val line = Stroke(width = 2 * u)
                        drawRoundRect(tint, Offset(8*u, 8*u), Size(13*u, 13*u), CornerRadius(2*u), style = line)
                        drawLine(tint, Offset(3*u, 3*u), Offset(16*u, 3*u), 2*u)
                        drawLine(tint, Offset(3*u, 2*u), Offset(3*u, 16*u), 2*u)
                    }
                    if (!compact) {
                        Spacer(Modifier.width(6.dp))
                        Text("Save a copy")
                    }
                }
                SubpageCircleButton("Import or share layout", R.drawable.oh_upload, raised = true, click = transfer)
            }
        }
    }
}

@Composable
private fun LayoutTools(local: Boolean, category: LayoutCategory?, select: (LayoutCategory?) -> Unit, switch: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).padding(end = 8.dp)) {
            FilterChip(selected = category != null, onClick = { open = true },
                label = { Text(category?.title ?: "All styles") },
                leadingIcon = { Icon(painterResource(R.drawable.oh_filter), null, Modifier.size(16.dp)) },
                trailingIcon = { Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(16.dp)) },
                border = null, colors = phoneChipColors())
            ListeningMenu(expanded = open, onDismissRequest = { open = false }) {
                for (option in listOf<LayoutCategory?>(null) + LayoutCategory.entries) {
                    DropdownMenuItem(text = { Text(option?.title ?: "All styles") },
                        modifier = Modifier.semantics { selected = category == option },
                        trailingIcon = {
                            if (category == option) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(18.dp), tint = lime)
                        }, onClick = { open = false; select(option) })
                }
            }
        }
        SecondaryButton(onClick = switch, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
            Icon(painterResource(if (local) R.drawable.oh_users_round else R.drawable.oh_library_big), null, Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(if (local) "Community" else "On device")
        }
    }
}

internal fun LayoutTarget.sampleDensity(width: Float) = (width / (if (wide) 720f else 360f)).coerceAtLeast(.05f)

@Composable
internal fun LayoutSample(grid: PlayerGrid, profile: LayoutTarget, modifier: Modifier, phone: Boolean = false) {
    val artwork = grid.item(PlayerField.Artwork)
    val finish = artwork?.playerFinish ?: PlayerFinish.Theme
    val frosted = finish == PlayerFinish.Frosted
    val corner = grid.phoneHeader(profile) == PhoneHeaderMode.Corner
    BoxWithConstraints(modifier.clearAndSetSemantics {}) {
        // Render the same sample at player scale. Text, dials and deck keys shrink together.
        val density = profile.sampleDensity(constraints.maxWidth.toFloat())
        CompositionLocalProvider(LocalDensity provides Density(density, 1f), LocalLandscapeDeck provides corner) {
            WithPalette(if (frosted) PlayerFinish.Graphite.palette else finish.palette) {
                Box(Modifier.fillMaxSize().background(ink)) {
                    GridSampleBackdrop(grid, finish, corner)
                    PlayerCanvas(grid, Modifier.fillMaxSize()) { tile ->
                        val key = tile.skinDeckKey(artwork?.artwork, grid.skin)
                        SampleTile(tile, key, true, false, false, false, phone = phone) {}
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutReview(item: LayoutChoice, index: Int, count: Int, profile: LayoutTarget,
                         grid: PlayerGrid, finishOnly: Boolean, direct: Boolean, community: Boolean,
                         downloaded: Boolean, message: String, move: (Int) -> Unit, mode: (Boolean) -> Unit,
                         remix: (PlayerGrid) -> Unit, customize: () -> Unit, use: () -> Unit,
                         remove: () -> Unit, download: () -> Unit) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ move(-1) }, enabled = index > 0) {
                Icon(painterResource(R.drawable.oh_chevron_left), "Previous layout")
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(profile.title + " · " + (index + 1) + " of " + count, color = lettering)
                Text(item.label(profile), color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
            }
            IconButton({ move(1) }, enabled = index in 0 until count - 1) {
                Icon(painterResource(R.drawable.oh_chevron_right), "Next layout")
            }
        }
        val latest by rememberUpdatedState(move)
        @Composable fun drawing(modifier: Modifier) {
            BoxWithConstraints(modifier.semantics { contentDescription = "Layout preview" }.pointerInput(item.id) {
                var offset = 0f
                detectHorizontalDragGestures(onDragStart = { offset = 0f }, onDragEnd = {
                    if (kotlin.math.abs(offset) >= 44.dp.toPx()) latest(if (offset < 0) 1 else -1)
                }) { _, dx -> offset += dx }
            }, contentAlignment = Alignment.Center) {
                val width = minOf(maxWidth, maxHeight * profile.ratio)
                Crossfade(grid, label = "Layout preview") { value ->
                    LayoutSample(value, profile, Modifier.size(width, width / profile.ratio), phone = true)
                }
            }
        }
        @Composable fun details(modifier: Modifier) {
            Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (item.grid.hasFinish) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        listOf("Full layout", "Finish only").forEachIndexed { i, label ->
                            SegmentedButton(selected = finishOnly == (i == 1), colors = phoneSegmentColors(), icon = {},
                                shape = SegmentedButtonDefaults.itemShape(i, 2), modifier = Modifier.heightIn(min = 48.dp),
                                onClick = { mode(i == 1) }) { Text(label) }
                        }
                    }
                    Text(if (finishOnly) "Use the background and keys. Keep your artwork, positions and locks."
                        else "Use the artwork, controls and arrangement shown here.",
                        style = MaterialTheme.typography.bodySmall, color = muted)
                }
                if (!finishOnly && item.grid.hasRemix()) {
                    var expanded by remember(item.id) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TextButton({ expanded = !expanded }, Modifier.weight(1f).heightIn(min = 48.dp)) {
                            Icon(painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(18.dp))
                            Text("Remix", Modifier.weight(1f).padding(horizontal = 8.dp))
                            Icon(painterResource(R.drawable.oh_chevron_down),
                                if (expanded) "Hide choices" else "Show choices", Modifier.size(18.dp).rotate(if (expanded) 180f else 0f))
                        }
                        if (grid != item.grid) TextButton({ remix(item.grid) }) { Text("Reset remix") }
                    }
                    if (expanded) ListenerControls(grid, remix)
                }
                if (community && !downloaded) TextButton(download) { Text("Download") }
                else if (community) Text("On device", color = lime)
                else if (item.removable) TextButton(remove) { Text("Remove copy", color = warning) }
                if (message.isNotEmpty()) Text(message, color = lime)
            }
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth >= 440.dp && maxWidth > maxHeight) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    drawing(Modifier.weight(1f).fillMaxHeight())
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        details(Modifier.weight(1f).fillMaxWidth())
                        LayoutActions(direct, customize, use)
                    }
                }
            } else {
                val limit = maxHeight * .40f
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    drawing(Modifier.weight(1f).fillMaxWidth())
                    details(Modifier.heightIn(max = limit).fillMaxWidth())
                    LayoutActions(direct, customize, use)
                }
            }
        }
    }
}

@Composable
private fun LayoutActions(direct: Boolean, customize: () -> Unit, use: () -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (direct) SecondaryButton(customize, Modifier.weight(1f)) { Text("Customize") }
        PrimaryButton(if (direct) use else customize, Modifier.weight(1f)) {
            Text(if (direct) "Apply layout" else "Apply to draft")
        }
    }
}
