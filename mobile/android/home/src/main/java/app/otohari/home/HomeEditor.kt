package app.otohari.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal typealias Control = @Composable (String, () -> Unit) -> Unit

/** One edit session. Leaving without saving never changes the page underneath. */
@Composable
fun ColumnScope.HomeEditor(
    model: HomeModel, button: @Composable (String, () -> Unit) -> Unit,
    transfer: @Composable (String, (String) -> Unit) -> Unit,
    readEarlier: (suspend () -> String?)? = null,
    readLayout: (suspend () -> String?)? = null,
    downloads: () -> List<Track> = { emptyList() },
    phone: Boolean = false,
    filterCreator: FilterCreator? = null,
    pinsOnly: Boolean = false,
    showRequests: Boolean = true,
    close: (saved: Boolean) -> Unit
) {
    val initial = remember(model) { model.layout }
    var draft by remember(model) { mutableStateOf(initial) }
    var reading by remember(model) { mutableStateOf(false) }
    var message by remember(model) { mutableStateOf<String?>(null) }
    var review by remember(model, draft, readEarlier != null) { mutableStateOf<EarlierPins?>(null) }
    val pinReview = remember { BringIntoViewRequester() }
    LaunchedEffect(review, message) {
        if (review != null || message != null) pinReview.bringIntoView()
    }
    LaunchedEffect(reading, model, readEarlier != null, draft) {
        if (!reading) return@LaunchedEffect
        try {
            val raw = checkNotNull(readEarlier).invoke()
            if (raw == null) message = "No earlier pins, mixes or smart playlists found for this account on this device."
            else {
                val allowSmart = model.canSaveSmart
                review = withContext(Dispatchers.Default) { EarlierPins.review(raw, draft, allowSmart, downloads()) }
            }
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            message = "Couldn’t read earlier collections. Your Home is unchanged."
        }
        reading = false
    }
    val originalFilters = remember(model) { model.filters }
    var filters by remember(model) { mutableStateOf(originalFilters) }
    val originalStyles = remember(model) { model.displays }
    var styles by remember(model) { mutableStateOf(originalStyles) }
    var previous by remember(model) { mutableStateOf<HomeSetup?>(null) }
    var applied by remember(model) { mutableStateOf<HomeSetup?>(null) }
    fun useSetup(setup: HomeSetup) {
        draft = setup.order.applyTo(draft).named(setup.titles)
        styles = setup.displays
        setup.filters?.let { filters = it }
    }
    var restoreYear by remember(model) { mutableStateOf(false) }
    var category by remember { mutableStateOf<ShelfCategory?>(null) }
    var selected by remember { mutableStateOf<String?>(null) }
    val gap = Arrangement.spacedBy(6.dp)
    var failed by remember { mutableStateOf(false) }
    val owner = remember(model) { model.storageKey }
    val changed = initial !== model.layout || originalStyles != model.displays || !model.canEdit ||
        owner != model.storageKey || pinsOnly && !model.canPin
    fun save() {
        if (changed) return
        if (filters != originalFilters && (model.filters != originalFilters || !model.saveFilters(filters))) {
            failed = true
            return
        }
        model.saveDraft(draft, styles, restoreYear)
        close(true)
    }
    var query by remember(model) { mutableStateOf("") }
    var panel by remember(model) { mutableStateOf<HomePanel>(HomePanel.Add(ShelfCategory.Library)) }
    var showPins by remember(model) { mutableStateOf(false) }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    fun choose(next: HomePanel) {
        if (panel == next) return
        selected = null
        query = ""
        panel = next
    }
    @Composable fun options(id: String) {
        val display = styles[id]
        if (!phone || id == ShelfDisplay.PINS) button(if (selected == id) "Close display" else display?.label ?: "Display · Standard") {
            selected = if (selected == id) null else id
        }
        if (selected == id) ShelfOptions(id, display, button) { value ->
            styles = if (value == null) styles - id else styles + (id to value)
        }
    }
    fun LazyListScope.sharing() {
        item(key = "sharing") {
            if (!phone) Text("On this device", color = MaterialTheme.colorScheme.primary)
            val current = HomeSetup(HomeArrangement(draft), styles, filters.takeIf { model.filtersAvailable }, draft.titles)
            ArrangementEditor(current, previous.takeIf { current == applied }, { next ->
                previous = current
                applied = next
                useSetup(next)
                selected = null
            }, {
                previous?.let(::useSetup)
                previous = null
                applied = null
                selected = null
            }, button, transfer, model.library.visible, if (changed) null else readLayout)
            if (model.dismissedYear > 0) button(if (restoreYear) "Keep Your Year hidden" else "Restore Your Year banner") {
                restoreYear = !restoreYear
            }
            button("Restore default layout") {
                draft = HomeLayout.restore(pins = draft.pins, recent = model.defaults == null,
                    shelves = model.defaults?.home.orEmpty(), mixes = draft.mixes, smart = draft.smart)
                category = null
                query = ""
                styles = emptyMap()
                selected = null
                restoreYear = false
            }
        }
    }
    var pendingPin by remember(model) {
        mutableStateOf(if (pinsOnly && !phone) draft.pins.firstOrNull()?.key?.let { it to 1 } else null)
    }
    fun LazyListScope.pinned() {
        if (!pinsOnly) item(key = "pinned") {
            Text("Pinned", style = MaterialTheme.typography.titleMedium)
            options(ShelfDisplay.PINS)
            if (readEarlier != null && model.canPin && model.canSaveMixes) {
                Column(Modifier.fillMaxWidth().bringIntoViewRequester(pinReview)) {
                    val found = review
                    if (found == null) {
                        // Keep the row in place while the local WebView opens.
                        Text("Bring over pins, saved mixes and device smart playlists from the earlier app.")
                        if (reading) button("Cancel lookup") { reading = false }
                        else button("Review earlier pins") { message = null; reading = true }
                    } else {
                        Text("New pins · " + found.pins.size + "   Saved mixes · " + found.mixes.size)
                        Text("Device smart playlists · " + found.smart.size)
                        if (found.skipped > 0) Text("Unavailable or unsupported items stay in the earlier app.")
                        Text("Already here · " + found.existing + "   Skipped · " + found.skipped)
                        Text((found.pins.map { it.title } + found.mixes.map { it.title } + found.smart.map { it.title }).distinct().take(5).joinToString(" · "))
                        if (found.pins.isNotEmpty() || found.mixes.isNotEmpty() || found.smart.isNotEmpty()) button("Add to draft") {
                            draft = found.addingTo(draft)
                            review = null
                            message = "Added to draft. Save layout to keep these changes."
                        }
                        button("Dismiss review") { review = null }
                    }
                    message?.let { Text(it) }
                }
            }
        }
        if (pinsOnly && draft.pins.isEmpty()) item { Text("Save to remove all pins from Home.") }
        itemsIndexed(draft.pins, key = { _, pin -> "pin:" + pin.key }) { index, pin ->
            val subtitle = listOf(pin.label, pin.detail).filter { it.isNotBlank() }.joinToString(" · ")
            if (phone) PhoneSectionRow(pin.title, index, draft.pins.size, false,
                move = { draft = draft.move(pin, it) }, settings = null, remove = { draft = draft.toggle(pin) },
                subtitle = subtitle)
            else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = gap) {
                Column(Modifier.weight(1f)) {
                    Text(pin.title, maxLines = 2, style = MaterialTheme.typography.titleMedium)
                    Text(subtitle, maxLines = 2, style = MaterialTheme.typography.bodySmall)
                }
                val target = pendingPin?.takeIf { it.first == pin.key }?.second?.let { step ->
                    when {
                        index + step in draft.pins.indices -> step
                        index - step in draft.pins.indices -> -step
                        else -> 0
                    }
                }
                @Composable fun control(label: String, step: Int) {
                    val focus = remember { FocusRequester() }
                    Box(if (target == step) Modifier.focusRequester(focus) else Modifier) {
                        button(label) {
                            draft = if (step == 0) draft.toggle(pin) else draft.move(pin, step)
                            val next = (index + step).coerceAtMost(draft.pins.lastIndex)
                            if (next >= 0 && pinsOnly) {
                                pendingPin = draft.pins[next].key to step
                                if (scroll.layoutInfo.visibleItemsInfo.none { it.key == "pin:" + draft.pins[next].key })
                                    scroll.requestScrollToItem(next)
                            } else if (pinsOnly) pendingPin = "" to 0
                        }
                    }
                    if (target == step) LaunchedEffect(pendingPin) {
                        withFrameNanos { }
                        focus.requestFocus()
                        pendingPin = null
                    }
                }
                if (index > 0) control("Up", -1)
                if (index < draft.pins.lastIndex) control("Down", 1)
                control("Unpin", 0)
            }
        }
    }
    if (pinsOnly) {
        @Composable fun title() {
            Text("Arrange pins", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.headlineSmall)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!phone) {
                title()
                Spacer(Modifier.weight(1f))
                val cancel = remember { FocusRequester() }
                Box(Modifier.focusRequester(cancel)) { button("Cancel") { close(false) } }
                if (pendingPin != null && draft.pins.isEmpty()) LaunchedEffect(Unit) {
                    withFrameNanos { }
                    cancel.requestFocus()
                    pendingPin = null
                }
                Spacer(Modifier.width(10.dp))
                if (!changed) button("Save", ::save)
            } else {
                TextButton(onClick = { close(false) }) { Text("Cancel") }
                Spacer(Modifier.weight(1f))
                Button(enabled = !changed, onClick = ::save, colors = layoutSaveColors(), modifier = Modifier.heightIn(min = 48.dp)) { Text("Save") }
            }
        }
        if (phone) title()
        if (changed) Text("Home has changed. Reopen the editor to continue.")
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (phone) 0.dp else 14.dp)) { pinned() }
        return
    }
    if (phone) PhoneLayoutActions(!changed, { close(false) }, ::save)
    else Row(verticalAlignment = Alignment.CenterVertically) {
        button("Cancel") { close(false) }
        Spacer(Modifier.weight(1f))
        Text("Edit Home", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.weight(1f))
        button("Save layout", ::save)
    }
    if (changed) Text("Home has changed. Reopen the editor to continue.")
    if (phone && failed) Text("Couldn’t save the layout. Try again.")
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, verticalArrangement = Arrangement.spacedBy(if (phone) 0.dp else 14.dp),
        contentPadding = PaddingValues(vertical = if (phone) 0.dp else 12.dp)) {
        if (phone) {
            item(key = "home-header") { PhoneLayoutTitle("Home layout") }
            val available = if (model.filtersAvailable) filters else emptyList()
            val changeFilters: (List<FilteredSection>) -> Unit = { if (model.filtersAvailable) filters = it }
            stickyHeader(key = "current-heading") {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background),
                    verticalAlignment = Alignment.CenterVertically) {
                    PhoneLayoutHeading("On this screen")
                    Spacer(Modifier.weight(1f))
                    if (scroll.firstVisibleItemIndex > 0) TextButton(onClick = {
                        scope.launch { scroll.animateScrollToItem(0) }
                    }) { Text("Back to top") }
                }
            }
            phoneHomeRows(draft, available, selected, { selected = it }, { draft = it }, changeFilters, button, showRequests) { options(it) }
            item(key = "section-picker") {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (showPins) "Pins & layouts" else "Add sections", Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Button(onClick = { selected = null; query = ""; showPins = !showPins },
                        colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier.widthIn(max = 172.dp).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(if (showPins) "Add sections" else "Pins & layouts")
                    }
                }
                if (!showPins) HomePanelPicker(panel, model.filtersAvailable, ::choose)
            }
            if (showPins) {
                sharing()
                pinned()
            } else {
                if (panel == HomePanel.Filters && model.filtersAvailable) item {
                    filterCreator?.invoke(filters, true, changeFilters)
                }
                phoneHomeChoices(panel, draft, available, query, { query = it }, { draft = it }, changeFilters, showRequests)
            }
            return@LazyColumn
        }
        sharing()
        item(key = "categories") {
            Text("Choose sections", style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = gap) {
                for (group in ShelfCategory.entries) {
                    val count = group.shelves.count { it in draft.shelves }
                    button(if (category == group) "Close " + group.title else group.title + " · " + count + "/" + group.shelves.size) {
                        category = group.takeUnless { it == category }
                    }
                }
            }
        }
        category?.let { group ->
            if (group == ShelfCategory.Recommendations) item {
                Text("Only charts returned by your server appear on Home. Adding one here moves it out of Discover highlights.")
            }
            items(group.shelves, key = { "choice:" + it.key }) { shelf ->
                val included = shelf in draft.shelves
                button((if (included) "Remove " else "Add ") + shelf.title) {
                    draft = draft.toggle(shelf)
                    if (selected == shelf.key) selected = null
                }
            }
        }
        pinned()
        if (failed) item { Text("Couldn’t save the layout. Try again.") }
        if (model.filtersAvailable) {
            filterPositions(filters, true, draft.shelves.map(draft::title), button) { filters = it }
        }
        item { Text("Home sections", style = MaterialTheme.typography.titleMedium) }
        itemsIndexed(draft.shelves, key = { _, shelf -> shelf.key }) { index, shelf ->
            HorizontalDivider()
            Text(draft.title(shelf), Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = gap) {
                RenameHomeShelf(draft, shelf, button) { draft = it }
                if (index > 0) button("Up") { draft = draft.move(shelf, -1) }
                if (index < draft.shelves.lastIndex) button("Down") { draft = draft.move(shelf, 1) }
                button("Remove") { draft = draft.toggle(shelf) }
            }
            if (shelf.shortcut == null) options(shelf.key)
        }
        item {
            HorizontalDivider()
            button(if (draft.recent) "Hide recently added songs" else "Show recently added songs") {
                draft = draft.toggleRecent()
            }
            if (draft.recent) options(ShelfDisplay.RECENT)
        }
        item { button("Save layout", ::save) }
    }
}

@Composable
internal fun RenameHomeShelf(draft: HomeLayout, shelf: HomeShelf, button: Control, edit: (HomeLayout) -> Unit) {
    var editingTitle by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    button("Rename") {
        title = draft.titles[shelf].orEmpty()
        editingTitle = true
    }
    if (editingTitle) AlertDialog(onDismissRequest = { editingTitle = false },
        title = { Text("Home heading") },
        text = { OutlinedTextField(title, { if (it.length <= 64) title = it }, singleLine = true,
            label = { Text(shelf.title) }, supportingText = { Text("Leave blank to use the default heading.") }) },
        confirmButton = { button("Apply") { edit(draft.renamed(shelf, title)); editingTitle = false } },
        dismissButton = { button("Cancel") { editingTitle = false } })
}

@Composable
internal fun ShelfOptions(id: String, display: ShelfDisplay?, button: Control, change: (ShelfDisplay?) -> Unit) {
    val current = display ?: ShelfDisplay.suggested(id)
    val gap = Arrangement.spacedBy(6.dp)
    Column(verticalArrangement = gap) {
        FlowRow(horizontalArrangement = gap) {
            button(if (current.preview) "Hide preview" else "Show preview") { change(current.copy(preview = !current.preview)) }
            if (display != null) button("Use standard") { change(null) }
        }
        if (ShelfDisplay.supportsPeriod(id)) {
            Text("Chart period")
            FlowRow(horizontalArrangement = gap) {
                for (period in ChartPeriod.entries) {
                    button((if (period == current.period) "✓ " else "") + period.title) { change(current.copy(period = period)) }
                }
            }
        }
        if (current.preview) {
            FlowRow(horizontalArrangement = gap) {
                for (grid in listOf(false, true)) {
                    val mark = if (display?.grid == grid) "✓ " else ""
                    button(mark + if (grid) "Grid" else "List") { change(current.copy(grid = grid)) }
                }
            }
            if (display == null) Text("Choose a layout to customize this section.")
            else {
                for (columns in listOf(true, false)) {
                    Text(if (columns) "Columns" else "Preview rows")
                    FlowRow(horizontalArrangement = gap) {
                        val selected = if (columns) current.width else current.rows
                        for (n in 1..6) button((if (n == selected) "✓ " else "") + n) {
                            change(if (columns) current.resize(n) else current.copy(rows = n))
                        }
                    }
                }
                Text("Row density")
                FlowRow(horizontalArrangement = gap) {
                    for (value in ShelfDisplay.Density.entries)
                        button((if (value == current.density) "✓ " else "") + value.name) { change(current.copy(density = value)) }
                }
            }
        }
    }
}
