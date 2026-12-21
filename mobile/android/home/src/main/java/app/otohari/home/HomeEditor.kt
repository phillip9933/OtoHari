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
    language: AppLanguage = AppLanguage.en,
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
            if (raw == null) message = language[InterfaceLabel.HomeNoPins]
            else {
                val allowSmart = model.canSaveSmart
                review = withContext(Dispatchers.Default) { EarlierPins.review(raw, draft, allowSmart, downloads()) }
            }
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            message = language[InterfaceLabel.HomePinError]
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
        if (!phone || id == ShelfDisplay.PINS) button(if (selected == id) language[InterfaceLabel.BoardCloseDisplay] else display.summary(language)) {
            selected = if (selected == id) null else id
        }
        if (selected == id) ShelfOptions(id, display, button, language, phone) { value ->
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
            Text(language[InterfaceLabel.HomePinned], style = MaterialTheme.typography.titleMedium)
            options(ShelfDisplay.PINS)
            if (readEarlier != null && model.canPin && model.canSaveMixes) {
                Column(Modifier.fillMaxWidth().bringIntoViewRequester(pinReview)) {
                    val found = review
                    if (found == null) {
                        // Keep the row in place while the local WebView opens.
                        Text(language[InterfaceLabel.HomePinHint])
                        if (reading) button(language[InterfaceLabel.HomeCancelLookup]) { reading = false }
                        else button(language[InterfaceLabel.HomeReviewPins]) { message = null; reading = true }
                    } else {
                        Text(language[InterfaceLabel.HomeNewPins] + " · " + found.pins.size + "   " + language[InterfaceLabel.HomeMixes] + " · " + found.mixes.size)
                        Text(language[InterfaceLabel.HomeDeviceLists] + " · " + found.smart.size)
                        if (found.skipped > 0) Text(language[InterfaceLabel.HomeSkippedHint])
                        Text(language[InterfaceLabel.HomeExisting] + " · " + found.existing + "   " + language[InterfaceLabel.HomeSkipped] + " · " + found.skipped)
                        Text((found.pins.map { it.title } + found.mixes.map { it.title } + found.smart.map { it.title }).distinct().take(5).joinToString(" · "))
                        if (found.pins.isNotEmpty() || found.mixes.isNotEmpty() || found.smart.isNotEmpty()) button(language[InterfaceLabel.HomeAddDraft]) {
                            draft = found.addingTo(draft)
                            review = null
                            message = language[InterfaceLabel.HomePinAdded]
                        }
                        val choices = found.playlistPins
                        if (choices.isNotEmpty() && found.pins.size + found.mixes.size + found.smart.size > 1) {
                            var choosing by remember(found) { mutableStateOf(false) }
                            Box {
                                button(language[InterfaceLabel.HomeAddOne]) { choosing = true }
                                DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                                    choices.forEach { pin ->
                                        DropdownMenuItem(text = { Text(pin.title) }, onClick = {
                                            choosing = false
                                            draft = found.addingPlaylistsTo(draft, only = pin)
                                            review = null
                                            message = language[InterfaceLabel.HomePinAdded]
                                        })
                                    }
                                }
                            }
                        }
                        button(language[InterfaceLabel.HomeDismissReview]) { review = null }
                    }
                    message?.let { Text(it) }
                }
            }
        }
        if (pinsOnly && draft.pins.isEmpty()) item { Text(language[InterfaceLabel.PinRemoveAll]) }
        itemsIndexed(draft.pins, key = { _, pin -> "pin:" + pin.key }) { index, pin ->
            val subtitle = pin.caption(language, includeKind = true)
            if (phone) PhoneSectionRow(pin.title, index, draft.pins.size, false,
                move = { draft = draft.move(pin, it) }, settings = null, remove = { draft = draft.toggle(pin) },
                subtitle = subtitle, language = language)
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
                if (index > 0) control(language[InterfaceLabel.PinUp], -1)
                if (index < draft.pins.lastIndex) control(language[InterfaceLabel.PinDown], 1)
                control(language[InterfaceLabel.UnpinShort], 0)
            }
        }
    }
    if (pinsOnly) {
        @Composable fun title() {
            Text(language[InterfaceLabel.PinArrange], color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.headlineSmall)
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (!phone) {
                title()
                Spacer(Modifier.weight(1f))
                val cancel = remember { FocusRequester() }
                Box(Modifier.focusRequester(cancel)) { button(language[InterfaceLabel.Cancel]) { close(false) } }
                if (pendingPin != null && draft.pins.isEmpty()) LaunchedEffect(Unit) {
                    withFrameNanos { }
                    cancel.requestFocus()
                    pendingPin = null
                }
                Spacer(Modifier.width(10.dp))
                if (!changed) button(language[InterfaceLabel.PinSave], ::save)
            } else {
                TextButton(onClick = { close(false) }) { Text(language[InterfaceLabel.Cancel]) }
                Spacer(Modifier.weight(1f))
                Button(enabled = !changed, onClick = ::save, colors = layoutSaveColors(), modifier = Modifier.heightIn(min = 48.dp)) { Text(language[InterfaceLabel.PinSave]) }
            }
        }
        if (phone) title()
        if (changed) Text(language[InterfaceLabel.PinDraftChanged])
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll,
            contentPadding = PaddingValues(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(if (phone) 0.dp else 14.dp)) { pinned() }
        return
    }
    if (phone) PhoneLayoutActions(language, !changed, { close(false) }, ::save)
    else Row(verticalAlignment = Alignment.CenterVertically) {
        button(language[InterfaceLabel.Cancel]) { close(false) }
        Spacer(Modifier.weight(1f))
        Text(language[InterfaceLabel.SavedEditHome], style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.weight(1f))
        button(language[InterfaceLabel.HomeSaveLayout], ::save)
    }
    if (changed) Text(language[InterfaceLabel.PinDraftChanged])
    if (phone && failed) Text(language[InterfaceLabel.PinSaveError])
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = scroll, verticalArrangement = Arrangement.spacedBy(if (phone) 0.dp else 14.dp),
        contentPadding = PaddingValues(vertical = if (phone) 0.dp else 12.dp)) {
        if (phone) {
            item(key = "home-header") { PhoneLayoutTitle(language[InterfaceLabel.BoardHome], language) }
            val available = if (model.filtersAvailable) filters else emptyList()
            val changeFilters: (List<FilteredSection>) -> Unit = { if (model.filtersAvailable) filters = it }
            stickyHeader(key = "current-heading") {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background),
                    verticalAlignment = Alignment.CenterVertically) {
                    PhoneLayoutHeading(language[InterfaceLabel.BoardCurrent], Modifier.weight(1f))
                    if (scroll.firstVisibleItemIndex > 0) TextButton(onClick = {
                        scope.launch { scroll.animateScrollToItem(0) }
                    }) { Text(language[InterfaceLabel.BoardTop]) }
                }
            }
            phoneHomeRows(draft, available, selected, { selected = it }, { draft = it }, changeFilters, button, showRequests, language) { options(it) }
            item(key = "section-picker") {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(if (showPins) language[InterfaceLabel.BoardPins] else language[InterfaceLabel.BoardAdd], Modifier.weight(1f),
                        style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                    Button(onClick = { selected = null; query = ""; showPins = !showPins },
                        colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceContainerHigh, MaterialTheme.colorScheme.onSurface),
                        modifier = Modifier.widthIn(max = 172.dp).heightIn(min = 48.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(if (showPins) language[InterfaceLabel.BoardAdd] else language[InterfaceLabel.BoardPins])
                    }
                }
                if (!showPins) HomePanelPicker(panel, model.filtersAvailable, language, ::choose)
            }
            if (showPins) {
                sharing()
                pinned()
            } else {
                if (panel == HomePanel.Filters && model.filtersAvailable) item {
                    filterCreator?.invoke(filters, true, changeFilters)
                }
                phoneHomeChoices(panel, draft, available, query, { query = it }, { draft = it }, changeFilters, showRequests, language)
            }
            return@LazyColumn
        }
        sharing()
        item(key = "categories") {
            Text(language[InterfaceLabel.BoardChoose], style = MaterialTheme.typography.titleMedium)
            FlowRow(horizontalArrangement = gap) {
                for (group in ShelfCategory.entries) {
                    val count = group.shelves.count { it in draft.shelves }
                    button(if (category == group) language[InterfaceLabel.BoardClose].replace("{title}", group.label(language)) else group.label(language) + " · " + count + "/" + group.shelves.size) {
                        category = group.takeUnless { it == category }
                    }
                }
            }
        }
        category?.let { group ->
            if (group == ShelfCategory.Recommendations) item {
                Text(language[InterfaceLabel.BoardHomeCharts])
            }
            items(group.shelves, key = { "choice:" + it.key }) { shelf ->
                val included = shelf in draft.shelves
                button(language[if (included) InterfaceLabel.HomeRemoveSection else InterfaceLabel.HomeAddSection]
                    .replace("{title}", shelf.label(language))) {
                    draft = draft.toggle(shelf)
                    if (selected == shelf.key) selected = null
                }
            }
        }
        pinned()
        if (failed) item { Text(language[InterfaceLabel.PinSaveError]) }
        if (model.filtersAvailable) {
            filterPositions(filters, true, draft.shelves.map { draft.title(it, language) }, button, language) { filters = it }
        }
        item { Text(language[InterfaceLabel.BoardHomeSections], style = MaterialTheme.typography.titleMedium) }
        itemsIndexed(draft.shelves, key = { _, shelf -> shelf.key }) { index, shelf ->
            HorizontalDivider()
            Text(draft.title(shelf, language), Modifier.padding(top = 10.dp), color = MaterialTheme.colorScheme.primary)
            FlowRow(horizontalArrangement = gap) {
                RenameHomeShelf(draft, shelf, button, language) { draft = it }
                if (index > 0) button(language[InterfaceLabel.PinUp]) { draft = draft.move(shelf, -1) }
                if (index < draft.shelves.lastIndex) button(language[InterfaceLabel.PinDown]) { draft = draft.move(shelf, 1) }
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
        item { button(language[InterfaceLabel.HomeSaveLayout], ::save) }
    }
}

@Composable
internal fun RenameHomeShelf(draft: HomeLayout, shelf: HomeShelf, button: Control, language: AppLanguage, edit: (HomeLayout) -> Unit) {
    var editingTitle by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    button(language[InterfaceLabel.HomeRename]) {
        title = draft.titles[shelf].orEmpty()
        editingTitle = true
    }
    if (editingTitle) AlertDialog(onDismissRequest = { editingTitle = false },
        title = { Text(language[InterfaceLabel.HomeHeading]) },
        text = { OutlinedTextField(title, { if (it.length <= 64) title = it }, singleLine = true,
            label = { Text(shelf.label(language)) }, supportingText = { Text(language[InterfaceLabel.HomeHeadingHint]) }) },
        confirmButton = { button(language[InterfaceLabel.HomeApply]) { edit(draft.renamed(shelf, title)); editingTitle = false } },
        dismissButton = { button(language[InterfaceLabel.Cancel]) { editingTitle = false } })
}

@Composable
internal fun ShelfOptions(id: String, display: ShelfDisplay?, button: Control, language: AppLanguage,
                          phone: Boolean, previewByDefault: Boolean = true, change: (ShelfDisplay?) -> Unit) {
    val current = display ?: ShelfDisplay.suggested(id).copy(preview = previewByDefault)
    fun grid(value: Boolean) = language[if (value) InterfaceLabel.BoardGrid else InterfaceLabel.BoardList]
    val period = ShelfDisplay.supportsPeriod(id)
    if (phone) {
        Column(Modifier.fillMaxWidth()) {
            PageToggle(language[InterfaceLabel.BoardPreview], current.preview) { change(current.copy(preview = it)) }
            if (period) PageChoice(language[InterfaceLabel.ExplorePeriod], current.period.label(language),
                ChartPeriod.entries, { it.label(language) }) { change(current.copy(period = it)) }
            if (current.preview) {
                PageChoice(language[InterfaceLabel.BoardDisplay], grid(current.grid), listOf(false, true), ::grid) {
                    change(current.copy(grid = it))
                }
                val counts = (1..6).toList()
                PageChoice(language[InterfaceLabel.BoardWidth], current.width.toString(), counts, Int::toString) {
                    change(current.resize(it))
                }
                PageChoice(language[InterfaceLabel.BoardRows], current.rows.toString(), counts, Int::toString) {
                    change(current.copy(rows = it))
                }
                PageChoice(language[InterfaceLabel.BoardDensity], current.density.text(language),
                    ShelfDisplay.Density.entries, { it.text(language) }) { change(current.copy(density = it)) }
            }
            if (display != null) TextButton({ change(null) }) { Text(language[InterfaceLabel.BoardResetDisplay]) }
        }
        return
    }
    val gap = Arrangement.spacedBy(6.dp)
    Column(verticalArrangement = gap) {
        FlowRow(horizontalArrangement = gap) {
            button(language[if (current.preview) InterfaceLabel.BoardHide else InterfaceLabel.BoardPreview]) {
                change(current.copy(preview = !current.preview))
            }
            if (display != null) button(language[InterfaceLabel.BoardResetDisplay]) { change(null) }
        }
        if (period) {
            Text(language[InterfaceLabel.ExplorePeriod])
            FlowRow(horizontalArrangement = gap) {
                for (value in ChartPeriod.entries) {
                    button((if (value == current.period) "✓ " else "") + value.label(language)) { change(current.copy(period = value)) }
                }
            }
        }
        if (current.preview) {
            FlowRow(horizontalArrangement = gap) {
                for (value in listOf(false, true)) {
                    button((if (current.grid == value) "✓ " else "") + grid(value)) { change(current.copy(grid = value)) }
                }
            }
            for (columns in listOf(true, false)) {
                Text(language[if (columns) InterfaceLabel.BoardWidth else InterfaceLabel.BoardRows])
                FlowRow(horizontalArrangement = gap) {
                    val selected = if (columns) current.width else current.rows
                    for (n in 1..6) button((if (n == selected) "✓ " else "") + n) {
                        change(if (columns) current.resize(n) else current.copy(rows = n))
                    }
                }
            }
            Text(language[InterfaceLabel.BoardDensity])
            FlowRow(horizontalArrangement = gap) {
                for (value in ShelfDisplay.Density.entries)
                    button((if (value == current.density) "✓ " else "") + value.text(language)) { change(current.copy(density = value)) }
            }
        }
    }
}

private fun ShelfDisplay.Density.text(language: AppLanguage) = language[when (this) {
    ShelfDisplay.Density.Compact -> InterfaceLabel.BoardDense
    ShelfDisplay.Density.Normal -> InterfaceLabel.BoardNormal
    ShelfDisplay.Density.Spacious -> InterfaceLabel.BoardRoomy
}]

internal fun ShelfDisplay?.summary(language: AppLanguage): String {
    if (this == null) return language[InterfaceLabel.BoardStandard]
    if (!preview) return language[InterfaceLabel.BoardHeading]
    return language[if (grid) InterfaceLabel.BoardGrid else InterfaceLabel.BoardList] +
        " · $width × $rows · " + density.text(language)
}
