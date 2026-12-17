package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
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

private enum class LayoutSource { Device, Earlier, Community }

@Composable
internal fun LayoutBrowser(prefs: PlaybackPreferences, profile: LayoutTarget, current: PlayerGrid,
                           television: Boolean, readEarlier: (suspend (Int) -> EarlierLayouts)?,
                           transfer: () -> Unit, close: () -> Unit, apply: (PlayerGrid) -> Unit) {
    var copies by remember(prefs) { mutableStateOf(prefs.layoutCopies()) }
    val grids by prefs.grids.collectAsState()
    val local = remember(copies, grids, profile) { LayoutChoice.local(profile, grids, copies) }
    var category by remember { mutableStateOf<LayoutCategory?>(null) }
    var preview by remember { mutableStateOf<LayoutChoice?>(null) }
    var naming by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var source by remember(profile, prefs, readEarlier != null) { mutableStateOf(LayoutSource.Device) }
    val community = source == LayoutSource.Community
    val earlier = source == LayoutSource.Earlier
    var previous by remember(profile, prefs) { mutableStateOf(emptyList<LayoutChoice>()) }
    var earlierOffset by remember(profile, prefs) { mutableStateOf<Int?>(0) }
    var skipped by remember(profile, prefs) { mutableIntStateOf(0) }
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
        pending = when (value) {
            LayoutSource.Community -> catalog == null
            LayoutSource.Earlier -> earlierOffset == 0
            LayoutSource.Device -> false
        }
    }
    // Session-only previews. Changing source cancels outstanding reads.
    LaunchedEffect(source, request, profile) {
        if (!pending) return@LaunchedEffect
        if (earlier && readEarlier != null) {
            try {
                message = ""
                val page = readEarlier(earlierOffset ?: return@LaunchedEffect)
                ensureActive()
                previous = previous + page.choices
                skipped += page.skipped
                earlierOffset = page.next
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "Couldn’t read 1.8 layouts on this device." }
            finally { if (isActive) pending = false }
            return@LaunchedEffect
        }
        if (!community) return@LaunchedEffect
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
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        if (choice != null) {
            Text(profile.title + " · " + choice.label(profile), color = muted)
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val w = minOf(maxWidth, maxHeight * profile.ratio)
                LayoutSample(choice.grid, profile, Modifier.size(w, w / profile.ratio), phone = !television)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                EntryKey("Apply to draft", television, selected = true) { apply(choice.grid) }
                if (community && copies.none { it.id == choice.id }) Key("Download") {
                    if (prefs.saveCopy(choice)) {
                        copies = prefs.layoutCopies()
                        message = "Saved on device"
                    } else message = "Couldn’t save. Check available library space."
                } else if (community) Text("On device", color = lime, modifier = Modifier.align(Alignment.CenterVertically))
                else if (earlier) Key("Save a copy") { naming = true }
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
        if (earlier) {
            if (pending) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (earlierOffset != null) Key(if (message.isEmpty()) "Load more" else "Retry") { pending = true; request++ }
            if (skipped > 0) Text("Unsupported layouts skipped · $skipped. Originals kept.", color = muted)
        }
        val designs = when (source) {
            LayoutSource.Community -> remote
            LayoutSource.Earlier -> previous
            LayoutSource.Device -> local
        }
        val shown = designs.filter { category == null || it.category == category }
        if (shown.isEmpty() && community && !pending && galleryMessage.isEmpty()) Text("No matches in loaded layouts.", color = muted)
        if (earlier && shown.isEmpty() && !pending && message.isEmpty()) {
            if (category != null) Text("No matches in loaded layouts.", color = muted)
            else if (skipped == 0) Text("No 1.8 " + (if (profile.wide) "wide" else "portrait") + " layouts for this account on this device.", color = muted)
        }
        if (source == LayoutSource.Device && shown.isEmpty()) Text("No saved layouts match this style.", color = muted)
        val selected = designs.firstOrNull { it.grid.tiles == current.tiles }?.id
        LaunchedEffect(category, source) {
            val index = shown.indexOfFirst { it.id == returning }
            if (index >= 0) {
                if (!television) returning = null
                else if (scroll.layoutInfo.visibleItemsInfo.none { it.index == index }) scroll.scrollToItem(index)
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
                Column(focus.clip(shape).background(panel)
                    .border(if (focused) 4.dp else 1.dp, if (focused || active) lime else muted.copy(alpha = .32f), shape)
                    .onFocusChanged { focused = it.isFocused }.clickable { message = ""; preview = item }
                    .semantics { this.selected = active; role = Role.Button }
                    .padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LayoutSample(item.grid, profile, Modifier.fillMaxWidth().aspectRatio(profile.ratio).clip(RoundedCornerShape(8.dp)), phone = !television)
                    Text(item.name, color = if (active) lime else lettering, fontSize = if (television) 18.sp else 15.sp)
                    val saved = community && copies.any { it.id == item.id }
                    Text((if (active) "✓ Draft · " else if (saved) "On device · " else "") + item.label(profile), color = muted,
                        fontSize = if (television) 15.sp else 12.sp)
                }
            }
            if (source == LayoutSource.Device && !television && readEarlier != null && profile != LayoutTarget.TV) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    TextButton(onClick = { browse(LayoutSource.Earlier) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                        Icon(painterResource(R.drawable.oh_clock_arrow_left), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Import older layouts")
                    }
                }
            }
        }
    }
}

@Composable
private fun LayoutBar(preview: String?, source: LayoutSource, backLabel: String,
                      back: () -> Unit, transfer: () -> Unit, copy: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 340.dp * LocalDensity.current.fontScale
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = back) {
                Icon(painterResource(R.drawable.oh_arrow_left), backLabel, Modifier.size(23.dp), tint = lettering)
            }
            Column(Modifier.weight(1f).padding(end = 6.dp)) {
                Text(preview ?: "Layout library", color = lettering, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = if (preview == null && source == LayoutSource.Device) MaterialTheme.typography.titleMedium
                        else MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
                if (preview == null) {
                    val location = when (source) {
                        LayoutSource.Device -> "On device"
                        LayoutSource.Community -> "Community"
                        LayoutSource.Earlier -> "Earlier layouts"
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
                IconButton(onClick = transfer) {
                    Icon(painterResource(R.drawable.oh_upload), "Import or share layout", Modifier.size(21.dp), tint = lime)
                }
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

@Composable
internal fun LayoutSample(grid: PlayerGrid, profile: LayoutTarget, modifier: Modifier, phone: Boolean = false) {
    val artwork = grid.item(PlayerField.Artwork)
    val finish = artwork?.playerFinish ?: PlayerFinish.Theme
    val frosted = finish == PlayerFinish.Frosted
    BoxWithConstraints(modifier.clearAndSetSemantics {}) {
        // Render the same sample at player scale. Text, dials and deck keys shrink together.
        val base = if (profile.wide) 720f else 360f
        val density = (constraints.maxWidth / base).coerceAtLeast(.05f)
        CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
            WithPalette(if (frosted) PlayerFinish.Graphite.palette else finish.palette) {
                Box(Modifier.fillMaxSize().background(ink)) {
                    if (frosted) Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(
                        androidx.compose.ui.graphics.Color(0xff393058), androidx.compose.ui.graphics.Color(0xff101527),
                        androidx.compose.ui.graphics.Color(0xff204343)))))
                    else FinishBackground(finish)
                    PlayerCanvas(grid, Modifier.fillMaxSize()) { tile ->
                        val key = tile.keyStyle(artwork?.artwork)?.let { DeckKey(it, tile.buttonFinish, tile) }
                        SampleTile(tile, key, true, false, false, false, phone = phone) {}
                    }
                }
            }
        }
    }
}
