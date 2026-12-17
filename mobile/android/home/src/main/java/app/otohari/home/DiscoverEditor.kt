package app.otohari.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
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

@Composable
fun ColumnScope.DiscoverEditor(
    model: HomeModel, button: @Composable (String, () -> Unit) -> Unit,
    readEarlier: (suspend () -> String?)? = null, phone: Boolean = false, showRequests: Boolean = true, close: (Boolean) -> Unit
) {
    val owner = model.storageKey
    val initial = remember(model, owner) { model.discover }
    var draft by remember(model, owner) { mutableStateOf(initial) }
    var editingTitle by remember(model, owner) { mutableStateOf<DiscoverBlock?>(null) }
    var heading by remember(model, owner) { mutableStateOf("") }
    var focusHeading by remember(model, owner) { mutableStateOf(false) }
    var undo by remember(model, owner) { mutableStateOf<DiscoverLayout?>(null) }
    var reading by remember(model, owner, draft, readEarlier != null) { mutableStateOf(false) }
    var message by remember(model, owner, draft) { mutableStateOf<String?>(null) }
    var review by remember(model, owner, draft, readEarlier != null) { mutableStateOf<EarlierDiscover?>(null) }

    LaunchedEffect(reading, model, owner, readEarlier != null, draft) {
        if (!reading) return@LaunchedEffect
        try {
            val raw = checkNotNull(readEarlier).invoke()
            if (raw == null) message = "No earlier Discover layout found for this account on this device."
            else review = checkNotNull(withContext(Dispatchers.Default) { EarlierDiscover.read(raw, draft) })
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            message = "Couldn’t read a usable Discover layout. Your draft is unchanged."
        }
        reading = false
    }
    val choices = DiscoverBlock.entries.filter { showRequests || it != DiscoverBlock.Requests }
    SectionEditor("Discover", choices, draft.visible.filter { it in choices }, draft.displays, { it.displayKey },
        { draft.titles[it] ?: if (it.preview?.weekly != null) it.title + " preview" else it.title }, { it.section }, {
            editingTitle = null
            draft = model.defaults?.discover ?: DiscoverLayout()
        }, { if (editingTitle == it) editingTitle = null; draft = draft.toggle(it) },
        { block, step ->
            val moved = draft.move(block, step)
            // Skip a hidden shortcut without removing it from the saved layout.
            val hidden = !showRequests && moved.shortcuts.indexOf(DiscoverBlock.Requests) == draft.shortcuts.indexOf(block)
            draft = if (hidden && !block.section) moved.move(block, step) else moved
        }, { block, display -> draft = draft.style(block, display) },
        button, {
            if (model.storageKey != owner || model.discover != initial) false
            else { model.saveDiscover(editingTitle?.let { draft.renamed(it, heading) } ?: draft); true }
        }, close, phone = phone, chart = { it.recommendation != null }, rename = {
            heading = draft.titles[it].orEmpty()
            editingTitle = it
            focusHeading = true
        },
        editor = { block ->
            if (editingTitle == block) {
                val input = remember(block) { FocusRequester() }
                OutlinedTextField(heading, { if (it.length <= 64) heading = it },
                    Modifier.fillMaxWidth().focusRequester(input), singleLine = true, label = { Text(block.title) })
                Text("Leave blank to use the default heading.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    button("Apply") { draft = draft.renamed(block, heading); editingTitle = null }
                    button("Cancel rename") { editingTitle = null }
                }
                if (focusHeading) LaunchedEffect(input) { input.requestFocus(); focusHeading = false }
            }
        }, custom = {
            if (readEarlier != null) item {
                val candidate = review
                when {
                    reading -> Text("Reading earlier layout…")
                    candidate != null -> {
                        Text("Earlier Discover", style = MaterialTheme.typography.titleMedium)
                        val layout = candidate.layout
                        Text((layout.shortcuts + layout.sections).joinToString(" · ") { layout.titles[it] ?: it.title })
                        if (candidate.skipped > 0) Text("Duplicate or unsupported sections skipped: " + candidate.skipped)
                        Text("This replaces your draft. Save layout to keep it.")
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            button("Use in draft") { editingTitle = null; undo = draft; review = null; draft = layout }
                            button("Dismiss") { review = null }
                        }
                    }
                    else -> {
                        button("Review earlier Discover") { message = null; reading = true }
                        message?.let { Text(it) }
                        undo?.let { previous -> button("Undo import") { editingTitle = null; draft = previous; undo = null } }
                    }
                }
            }
        })
}

@Composable
fun ColumnScope.LibraryEditor(model: HomeModel, button: @Composable (String, () -> Unit) -> Unit,
                              phone: Boolean = false, filterCreator: FilterCreator? = null,
                              pages: LibraryPagePreferences? = null, close: (Boolean) -> Unit) {
    val owner = model.storageKey
    val initial = remember(model, owner) { model.library }
    val original = remember(model, owner) { model.filters }
    var pageDraft by remember(pages) { mutableStateOf(pages?.settings.orEmpty()) }
    var draft by remember(model, owner) { mutableStateOf(initial) }
    var filters by remember(model, owner) { mutableStateOf(original) }
    SectionEditor("Library", LibraryBlock.entries, draft.visible, draft.displays, { it.displayKey },
        { it.title }, { true }, { draft = LibraryLayout() }, { draft = draft.toggle(it) },
        { block, step -> draft = draft.move(block, step) }, { block, display -> draft = draft.style(block, display) },
        button, {
            val ok = model.canEdit && model.storageKey == owner && model.library === initial &&
                (filters == original || (model.filters == original && model.saveFilters(filters)))
            if (ok) {
                model.saveLibrary(draft)
                pages?.save(pageDraft)
            }
            ok
        }, close, phone = phone, filters = if (model.filtersAvailable) filters else emptyList(),
        pageOptions = { if (pages != null) LibraryPages(pageDraft) { pageDraft = it } },
        editFilters = { if (model.filtersAvailable) filters = it },
        filterCreator = filterCreator.takeIf { model.filtersAvailable },
        custom = { if (model.filtersAvailable) filterPositions(filters, false, draft.visible.map { it.title }, button) { filters = it } })
}

@Composable
private fun <T : Any> ColumnScope.SectionEditor(
    title: String, all: List<T>, active: List<T>, displays: Map<T, ShelfDisplay>,
    key: (T) -> String, label: (T) -> String, isSection: (T) -> Boolean,
    defaults: () -> Unit, toggle: (T) -> Unit, move: (T, Int) -> Unit, style: (T, ShelfDisplay?) -> Unit,
    button: Control, apply: () -> Boolean, close: (Boolean) -> Unit, chart: (T) -> Boolean = { false },
    phone: Boolean = false, filters: List<FilteredSection> = emptyList(),
    pageOptions: @Composable () -> Unit = {},
    editFilters: (List<FilteredSection>) -> Unit = {}, filterCreator: FilterCreator? = null,
    rename: ((T) -> Unit)? = null, editor: @Composable (T) -> Unit = {}, custom: LazyListScope.() -> Unit = {}
) {
    var failed by remember { mutableStateOf(false) }
    var charts by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<T?>(null) }
    val gap = Arrangement.spacedBy(6.dp)
    fun save() {
        if (active.isNotEmpty()) {
            if (apply()) close(true) else failed = true
        }
    }
    if (phone) {
        var query by remember { mutableStateOf("") }
        var expanded by remember { mutableStateOf<String?>(null) }
        val library = title == "Library"
        val sectionKeys = active.filter(isSection).associateBy(key)
        val activeFilters = filters.onBoard(false)
        val byKey = activeFilters.associateBy { it.key }
        val order = sectionKeys.keys.toMutableList()
        for (row in activeFilters.asReversed()) order.add(minOf(row.library!!.after, sectionKeys.size), row.key)
        val shortcuts = active.filterNot(isSection).associateBy(key)
        fun matches(text: String) = text.contains(query.trim(), ignoreCase = true)
        PhoneLayoutActions(active.isNotEmpty(), { close(false) }, ::save)
        if (failed) Text("Couldn’t save the layout. Reopen it and try again.", color = MaterialTheme.colorScheme.error)
        if (active.isEmpty()) Text("Add a section to save your layout.")
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "header") {
                PhoneLayoutTitle("$title layout")
                pageOptions()
            }
            for (sections in listOf(true, false)) {
                if (!sections && all.all(isSection)) continue
                val group = if (sections) sectionKeys else shortcuts
                val keys = if (sections) order else shortcuts.keys.toList()
                item { PhoneLayoutHeading(if (!sections) "Shortcuts" else if (library) "Library sections" else "On this screen") }
                itemsIndexed(keys, key = { _, id -> id }) { index, id ->
                    val block = group[id]
                    val filter = byKey[id]
                    val name = block?.let(label) ?: checkNotNull(filter).name
                    PhoneSectionRow(name, index, keys.size, expanded == id, move = { step ->
                        val to = index + step
                        if (to in keys.indices) {
                            if (block != null && keys[to] in group) move(block, step)
                            else editFilters(filters.inBoardOrder(keys.toMutableList().apply { add(to, removeAt(index)) }, false))
                        }
                    }, settings = { expanded = id.takeUnless { id == expanded } }, remove = {
                        if (block != null) toggle(block)
                        if (sections) editFilters(filters.inBoardOrder(keys - id, false))
                        if (expanded == id) expanded = null
                    })
                    if (expanded == id) Column(Modifier.padding(vertical = 8.dp), verticalArrangement = gap) {
                        if (block != null) {
                            if (rename != null) button("Rename") { rename(block) }
                            editor(block)
                            if (sections) ShelfOptions(id, displays[block], button) { style(block, it) }
                        } else if (filter != null) {
                            val slot = checkNotNull(filter.library)
                            val displayKey = if (filter.kind == SectionKind.Songs) "library.tracks" else "library.albums"
                            ShelfOptions(displayKey, slot.display, button) { value ->
                                editFilters(filters.map { if (it.key == id) it.copy(library = slot.copy(display = value)) else it })
                            }
                        }
                    }
                }
            }
            item(key = "add") {
                PhoneLayoutHeading("Add sections")
                filterCreator?.invoke(filters, false, editFilters)
                PhoneSectionSearch(query) { query = it }
            }
            val hidden = all.filter { it !in active && matches(label(it)) }
            val availableFilters = filters.filter { it.library == null && matches(it.name) }
            if (hidden.isEmpty() && availableFilters.isEmpty()) item {
                Text(if (query.isBlank()) "All sections are on this screen." else "No matching sections.")
            }
            itemsIndexed(availableFilters, key = { _, row -> "add:" + row.key }) { _, row ->
                PhoneAddSection(row.name) {
                    editFilters(filters.map { if (row == it) it.copy(library = SectionSlot(sectionKeys.size)) else it })
                }
            }
            for (sections in listOf(true, false)) {
                val choices = hidden.filter { isSection(it) == sections }
                if (!sections && choices.isNotEmpty()) item { PhoneLayoutHeading("Shortcuts") }
                itemsIndexed(choices, key = { _, block -> "add:" + key(block) }) { _, block ->
                    PhoneAddSection(label(block)) { toggle(block) }
                }
            }
            item { button("Restore default layout") { defaults(); expanded = null } }
            if (!library) custom()
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        button("Cancel") { close(false) }
        Text(title, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium)
        if (active.isNotEmpty()) button("Save layout", ::save)
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Text(if (active.isEmpty()) "Add a shortcut or section to save." else "On this device")
            button("Restore default layout") { defaults(); selected = null }
        }
        if (failed) item { Text("Couldn’t save the layout. Try again.") }
        custom()
        for (sections in listOf(false, true)) {
            if (all.none { isSection(it) == sections }) continue
            val visible = active.filter { isSection(it) == sections }
            item { Text(if (sections) "Sections" else "Shortcuts", color = MaterialTheme.colorScheme.primary) }
            itemsIndexed(visible, key = { _, it -> key(it) }) { index, block ->
                HorizontalDivider()
                Text(label(block), Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = gap) {
                    if (rename != null) button("Rename") { rename(block) }
                    if (index > 0) button("Up") { move(block, -1) }
                    if (index < visible.lastIndex) button("Down") { move(block, 1) }
                    button("Remove") { toggle(block); selected = null }
                }
                editor(block)
                if (isSection(block)) {
                    val display = displays[block]
                    button(if (selected == block) "Close display" else display?.label ?: "Display · Standard") {
                        selected = if (selected == block) null else block
                    }
                    if (selected == block) ShelfOptions(key(block), display, button) { style(block, it) }
                }
            }
            val hidden = all.filter { isSection(it) == sections && it !in visible }
            item {
                FlowRow(horizontalArrangement = gap) {
                    for (block in hidden) if (!chart(block)) button("Add " + label(block)) { toggle(block) }
                }
            }
            val choices = hidden.filter(chart)
            if (choices.isNotEmpty()) {
                item {
                    button(if (charts) "Hide recommendation choices" else "Choose individual recommendations") { charts = !charts }
                    if (charts) Text("Only charts returned by your server appear. A separate chart stays out of the combined recommendations.")
                }
                if (charts) itemsIndexed(choices, key = { _, block -> "add:" + key(block) }) { _, block ->
                    button("Add " + label(block)) { toggle(block) }
                }
            }
        }
        if (active.isNotEmpty()) item { button("Save layout", ::save) }
    }
}
