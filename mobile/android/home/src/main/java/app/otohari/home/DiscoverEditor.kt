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
    readEarlier: (suspend () -> String?)? = null, phone: Boolean = false, showRequests: Boolean = true,
    language: AppLanguage = AppLanguage.en, close: (Boolean) -> Unit
) {
    val owner = model.storageKey
    val initial = remember(model, owner) { model.discover }
    var draft by remember(model, owner) { mutableStateOf(initial) }
    var editingTitle by remember(model, owner) { mutableStateOf<DiscoverBlock?>(null) }
    var heading by remember(model, owner) { mutableStateOf("") }
    val review = readEarlier?.let { read ->
        earlierBoard(model, draft, language, false, read, button,
            { raw, snapshot -> EarlierDiscover.read(raw, snapshot)?.let { it.layout to it.skipped } },
            { layout -> (layout.shortcuts + layout.sections).map {
                layout.label(it, language) to if (it.section) layout.displays[it].summary(language) else null
            } }
        ) { editingTitle = null; draft = it }
    }
    val choices = DiscoverBlock.entries.filter { showRequests || it != DiscoverBlock.Requests }
    SectionEditor(InterfaceLabel.BoardDiscover, language, choices, draft.visible.filter { it in choices }, draft.displays, { it.displayKey },
        { draft.label(it, language, editor = true) }, { it.section }, {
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
        },
        editor = { block ->
            if (editingTitle == block) BoardHeadingEditor(block.label(language), heading, language, button,
                { heading = it }, { draft = draft.renamed(block, heading); editingTitle = null }, { editingTitle = null })
        }, review = review.takeIf { editingTitle == null })
}

@Composable
private fun BoardHeadingEditor(label: String, heading: String, language: AppLanguage, button: Control,
                               edit: (String) -> Unit, apply: () -> Unit, cancel: () -> Unit) {
    val input = remember { FocusRequester() }
    OutlinedTextField(heading, { if (it.length <= 64) edit(it) },
        Modifier.fillMaxWidth().focusRequester(input), singleLine = true, label = { Text(label) })
    Text(language[InterfaceLabel.HomeHeadingHint], style = MaterialTheme.typography.bodySmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        button(language[InterfaceLabel.HomeApply], apply)
        button(language[InterfaceLabel.BoardCancelRename], cancel)
    }
    LaunchedEffect(input) { input.requestFocus() }
}

// Keep the read and pending draft outside the lazy row so scrolling cannot trigger a second read.
@Composable
private fun <D : Any> earlierBoard(model: HomeModel, draft: D, language: AppLanguage, library: Boolean,
                                   read: suspend () -> String?, button: Control, parse: (String, D) -> Pair<D, Int>?,
                                   rows: (D) -> List<Pair<String, String?>>, use: (D) -> Unit): @Composable () -> Unit {
    val owner = model.storageKey
    var undo by remember(model, owner) { mutableStateOf<Pair<D, D>?>(null) }
    var reading by remember(model, owner, draft) { mutableStateOf(false) }
    var message by remember(model, owner, draft) { mutableStateOf<InterfaceLabel?>(null) }
    var review by remember(model, owner, draft) { mutableStateOf<Pair<D, Int>?>(null) }
    LaunchedEffect(reading, model, owner, draft) {
        if (!reading) return@LaunchedEffect
        try {
            val raw = read()
            if (raw == null) message = InterfaceLabel.BoardNotFound
            else {
                val candidate = withContext(Dispatchers.Default) { checkNotNull(parse(raw, draft)) }
                if (model.storageKey == owner) review = candidate
            }
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            message = InterfaceLabel.BoardUnreadable
        }
        reading = false
    }
    return {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val candidate = review
            when {
                reading -> Text(language[InterfaceLabel.BoardReading])
                candidate != null -> {
                    rows(candidate.first).forEach { (title, display) ->
                        Column {
                            Text(title, style = MaterialTheme.typography.titleMedium)
                            if (display != null) Text(display, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                    if (candidate.second > 0) Text(language[InterfaceLabel.BoardSkipped] + " · " + candidate.second)
                    if (library) Text(language[InterfaceLabel.BoardKeepFilters])
                    Text(language[InterfaceLabel.BoardDraftHint])
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        button(language[InterfaceLabel.BoardUse]) {
                            undo = draft to candidate.first
                            review = null
                            use(candidate.first)
                        }
                        button(language[InterfaceLabel.HomeDismissReview]) { review = null }
                    }
                }
                else -> {
                    button(language[if (library) InterfaceLabel.BoardReviewLibrary else InterfaceLabel.BoardReviewDiscover]) {
                        message = null
                        reading = true
                    }
                    message?.let { Text(language[it]) }
                    undo?.takeIf { it.second == draft }?.let { previous ->
                        button(language[InterfaceLabel.BoardUndo]) { use(previous.first); undo = null }
                    }
                }
            }
        }
    }
}

@Composable
fun ColumnScope.LibraryEditor(model: HomeModel, button: @Composable (String, () -> Unit) -> Unit,
                              phone: Boolean = false, language: AppLanguage = AppLanguage.en, filterCreator: FilterCreator? = null,
                              pages: LibraryPagePreferences? = null, readEarlier: (suspend () -> String?)? = null,
                              close: (Boolean) -> Unit) {
    val owner = model.storageKey
    val initial = remember(model, owner) { model.library }
    val original = remember(model, owner) { model.filters }
    var pageDraft by remember(pages) { mutableStateOf(pages?.settings.orEmpty()) }
    var draft by remember(model, owner) { mutableStateOf(initial) }
    var filters by remember(model, owner) { mutableStateOf(original) }
    var editingTitle by remember(model, owner) { mutableStateOf<LibraryBlock?>(null) }
    var heading by remember(model, owner) { mutableStateOf("") }
    val review = readEarlier?.let { read ->
        earlierBoard(model, draft, language, true, read, button,
            { raw, snapshot -> EarlierLibrary.read(raw, snapshot)?.let { it.layout to it.skipped } },
            { layout -> layout.visible.map { layout.label(it, language) to layout.displays[it].summary(language) } }
        ) { editingTitle = null; draft = it }
    }
    SectionEditor(InterfaceLabel.BoardLibrary, language, LibraryBlock.entries, draft.visible, draft.displays, { it.displayKey },
        { draft.label(it, language) }, { true }, {
            editingTitle = null
            draft = if (phone) LibraryLayout().forPhone(null, false) else LibraryLayout()
        },
        { if (editingTitle == it) editingTitle = null; draft = draft.toggle(it) },
        { block, step -> draft = draft.move(block, step) }, { block, display -> draft = draft.style(block, display) },
        button, {
            val ok = model.canEdit && model.storageKey == owner && model.library === initial &&
                (filters == original || (model.filters == original && model.saveFilters(filters)))
            if (ok) {
                model.saveLibrary(editingTitle?.let { draft.renamed(it, heading) } ?: draft)
                pages?.save(pageDraft)
            }
            ok
        }, close, phone = phone, filters = if (model.filtersAvailable) filters else emptyList(),
        previewByDefault = !draft.linksByDefault,
        pageOptions = { if (pages != null) LibraryPages(pageDraft, language) { pageDraft = it } },
        editFilters = { if (model.filtersAvailable) filters = it },
        filterCreator = filterCreator.takeIf { model.filtersAvailable },
        rename = { heading = draft.titles[it].orEmpty(); editingTitle = it },
        editor = { block ->
            if (editingTitle == block) BoardHeadingEditor(language[block.heading], heading, language, button,
                { heading = it }, { draft = draft.renamed(block, heading); editingTitle = null }, { editingTitle = null })
        }, review = review.takeIf { editingTitle == null },
        custom = { if (model.filtersAvailable) filterPositions(filters, false, draft.visible.map { draft.label(it, language) }, button, language) { filters = it } })
}

@Composable
private fun <T : Any> ColumnScope.SectionEditor(
    title: InterfaceLabel, language: AppLanguage, all: List<T>, active: List<T>, displays: Map<T, ShelfDisplay>,
    key: (T) -> String, label: (T) -> String, isSection: (T) -> Boolean,
    defaults: () -> Unit, toggle: (T) -> Unit, move: (T, Int) -> Unit, style: (T, ShelfDisplay?) -> Unit,
    button: Control, apply: () -> Boolean, close: (Boolean) -> Unit, chart: (T) -> Boolean = { false },
    phone: Boolean = false, filters: List<FilteredSection> = emptyList(),
    previewByDefault: Boolean = true, pageOptions: @Composable () -> Unit = {},
    editFilters: (List<FilteredSection>) -> Unit = {}, filterCreator: FilterCreator? = null,
    rename: ((T) -> Unit)? = null, editor: @Composable (T) -> Unit = {},
    review: (@Composable () -> Unit)? = null, custom: LazyListScope.() -> Unit = {}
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
        val library = title == InterfaceLabel.BoardLibrary
        val sectionKeys = active.filter(isSection).associateBy(key)
        val activeFilters = filters.onBoard(false)
        val byKey = activeFilters.associateBy { it.key }
        val order = filters.sectionKeys(sectionKeys.keys.toList(), false)
        val shortcuts = active.filterNot(isSection).associateBy(key)
        fun matches(text: String) = text.contains(query.trim(), ignoreCase = true)
        PhoneLayoutActions(language, active.isNotEmpty(), { close(false) }, ::save)
        if (failed) Text(language[InterfaceLabel.PinSaveError], color = MaterialTheme.colorScheme.error)
        if (active.isEmpty()) Text(language[InterfaceLabel.BoardNeedsItem])
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "header") {
                PhoneLayoutTitle(language[title], language)
                pageOptions()
            }
            for (sections in listOf(true, false)) {
                if (!sections && all.all(isSection)) continue
                val group = if (sections) sectionKeys else shortcuts
                val keys = if (sections) order else shortcuts.keys.toList()
                item { PhoneLayoutHeading(if (!sections) language[InterfaceLabel.BoardShortcuts] else if (library) language[InterfaceLabel.BoardLibrarySections] else language[InterfaceLabel.BoardCurrent]) }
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
                    }, language = language)
                    if (expanded == id) Column(Modifier.padding(vertical = 8.dp), verticalArrangement = gap) {
                        if (block != null) {
                            if (rename != null) button(language[InterfaceLabel.HomeRename]) { rename(block) }
                            editor(block)
                            if (sections) ShelfOptions(id, displays[block], button, language, phone, previewByDefault) { style(block, it) }
                        } else if (filter != null) {
                            val slot = checkNotNull(filter.library)
                            val displayKey = if (filter.kind == SectionKind.Songs) "library.tracks" else "library.albums"
                            ShelfOptions(displayKey, slot.display, button, language, phone) { value ->
                                editFilters(filters.map { if (it.key == id) it.copy(library = slot.copy(display = value)) else it })
                            }
                        }
                    }
                }
            }
            item(key = "add") {
                PhoneLayoutHeading(language[InterfaceLabel.BoardAdd])
                filterCreator?.invoke(filters, false, editFilters)
                PhoneSectionSearch(query, language) { query = it }
            }
            val hidden = all.filter { it !in active && matches(label(it)) }
            val availableFilters = filters.filter { it.library == null && matches(it.name) }
            if (hidden.isEmpty() && availableFilters.isEmpty()) item {
                Text(if (query.isBlank()) language[InterfaceLabel.BoardAllHere] else language[InterfaceLabel.BoardNoMatch])
            }
            itemsIndexed(availableFilters, key = { _, row -> "add:" + row.key }) { _, row ->
                PhoneAddSection(row.name, language) {
                    val next = filters.map { if (row == it) it.copy(library = SectionSlot()) else it }
                    editFilters(next.inBoardOrder(order + row.key, false))
                }
            }
            for (sections in listOf(true, false)) {
                val choices = hidden.filter { isSection(it) == sections }
                if (!sections && choices.isNotEmpty()) item { PhoneLayoutHeading(language[InterfaceLabel.BoardShortcuts]) }
                itemsIndexed(choices, key = { _, block -> "add:" + key(block) }) { _, block ->
                    PhoneAddSection(label(block), language) { toggle(block) }
                }
            }
            item { button(language[InterfaceLabel.BoardRestore]) { defaults(); expanded = null } }
            if (review != null) item { review() }
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        button(language[InterfaceLabel.Cancel]) { close(false) }
        Text(language[if (title == InterfaceLabel.BoardLibrary) InterfaceLabel.Library else InterfaceLabel.Discover], Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium)
        if (active.isNotEmpty()) button(language[InterfaceLabel.HomeSaveLayout], ::save)
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(vertical = 12.dp)) {
        item {
            Text(if (active.isEmpty()) language[InterfaceLabel.BoardNeedsItem] else language[InterfaceLabel.BoardDevice])
            button(language[InterfaceLabel.BoardRestore]) { defaults(); selected = null }
        }
        if (failed) item { Text(language[InterfaceLabel.PinSaveError]) }
        if (review != null) item { review() }
        custom()
        for (sections in listOf(false, true)) {
            if (all.none { isSection(it) == sections }) continue
            val visible = active.filter { isSection(it) == sections }
            item { Text(if (sections) language[InterfaceLabel.BoardSections] else language[InterfaceLabel.BoardShortcuts], color = MaterialTheme.colorScheme.primary) }
            itemsIndexed(visible, key = { _, it -> key(it) }) { index, block ->
                HorizontalDivider()
                Text(label(block), Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = gap) {
                    if (rename != null) button(language[InterfaceLabel.HomeRename]) { rename(block) }
                    if (index > 0) button(language[InterfaceLabel.PinUp]) { move(block, -1) }
                    if (index < visible.lastIndex) button(language[InterfaceLabel.PinDown]) { move(block, 1) }
                    button(language[InterfaceLabel.BoardRemove]) { toggle(block); selected = null }
                }
                editor(block)
                if (isSection(block)) {
                    val display = displays[block]
                    button(if (selected == block) language[InterfaceLabel.BoardCloseDisplay] else display.summary(language)) {
                        selected = if (selected == block) null else block
                    }
                    if (selected == block) ShelfOptions(key(block), display, button, language, phone) { style(block, it) }
                }
            }
            val hidden = all.filter { isSection(it) == sections && it !in visible }
            item {
                FlowRow(horizontalArrangement = gap) {
                    for (block in hidden) if (!chart(block)) button(language[InterfaceLabel.HomeAddSection].replace("{title}", label(block))) { toggle(block) }
                }
            }
            val choices = hidden.filter(chart)
            if (choices.isNotEmpty()) {
                item {
                    button(if (charts) "Hide recommendation choices" else "Choose individual recommendations") { charts = !charts }
                    if (charts) Text(language[InterfaceLabel.BoardDiscoverCharts])
                }
                if (charts) itemsIndexed(choices, key = { _, block -> "add:" + key(block) }) { _, block ->
                    button(language[InterfaceLabel.HomeAddSection].replace("{title}", label(block))) { toggle(block) }
                }
            }
        }
        if (active.isNotEmpty()) item { button(language[InterfaceLabel.HomeSaveLayout], ::save) }
    }
}
