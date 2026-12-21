package app.otohari.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*

internal sealed class HomePanel {
    object Filters : HomePanel()
    data class Add(val category: ShelfCategory) : HomePanel()

    fun label(language: AppLanguage) = when (this) {
        Filters -> language[InterfaceLabel.BoardFiltered]
        is Add -> category.label(language)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomePanelPicker(panel: HomePanel, filters: Boolean, language: AppLanguage, select: (HomePanel) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, { expanded = it }, Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        OutlinedTextField(value = panel.label(language), onValueChange = {}, readOnly = true, singleLine = true,
            label = { Text(language[InterfaceLabel.BoardCategory]) }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable))
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            @Composable fun option(item: HomePanel) {
                DropdownMenuItem(text = { Text(item.label(language), fontWeight = if (panel == item) FontWeight.Bold else FontWeight.Normal) },
                    modifier = Modifier.semantics { selected = panel == item },
                    onClick = { expanded = false; select(item) })
            }
            if (filters) option(HomePanel.Filters)
            for (category in ShelfCategory.entries) option(HomePanel.Add(category))
        }
    }
}

internal fun LazyListScope.phoneHomeRows(
    draft: HomeLayout, filters: List<FilteredSection>, selected: String?, select: (String?) -> Unit,
    edit: (HomeLayout) -> Unit, editFilters: (List<FilteredSection>) -> Unit,
    button: Control, showRequests: Boolean, language: AppLanguage, display: @Composable (String) -> Unit
) {
    val builtIn = draft.shelves.associateBy { it.key }
    val active = filters.onBoard(true)
    val byKey = active.associateBy { it.key }
    val order = filters.sectionKeys(builtIn.keys.toList(), true)
    // Keep a hidden imported shortcut in the stored order so filter offsets survive.
    val visible = order.filter { showRequests || it != HomeShelf.Requests.key }
    if (visible.isEmpty() && !draft.recent) item { Text(language[InterfaceLabel.BoardEmpty]) }
    itemsIndexed(visible, key = { _, key -> key }) { index, key ->
        val shelf = builtIn[key]
        val filter = byKey[key]
        val name = if (shelf != null) draft.title(shelf, language) else checkNotNull(filter).name
        Column {
            PhoneSectionRow(name, index, visible.size, selected == key, move = { step ->
                val target = visible.getOrNull(index + step)
                if (target != null) {
                    val from = order.indexOf(key)
                    val to = order.indexOf(target)
                    if (shelf != null && target in builtIn) edit(draft.move(shelf, to - from))
                    else editFilters(filters.inBoardOrder(order.toMutableList().apply {
                        this[from] = target
                        this[to] = key
                    }, true))
                }
            }, settings = { select(key.takeUnless { selected == key }) }, remove = {
                if (shelf != null) edit(draft.toggle(shelf))
                editFilters(filters.inBoardOrder(order - key, true))
                if (selected == key) select(null)
            }, language = language)
            if (selected == key) Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (shelf != null) {
                    RenameHomeShelf(draft, shelf, button, language, edit)
                    if (shelf.shortcut == null) display(key)
                } else if (filter != null) {
                    val slot = checkNotNull(filter.home)
                    val id = if (filter.kind == SectionKind.Songs) "library.tracks" else "library.albums"
                    ShelfOptions(id, slot.display, button, language, true) { value ->
                        editFilters(filters.map { if (it.key == key) it.copy(home = slot.copy(display = value)) else it })
                    }
                }
            }
        }
    }
    // Recently added tracks are rendered after all movable rows, independently of the album shelf.
    if (draft.recent) item(key = ShelfDisplay.RECENT) {
        val key = ShelfDisplay.RECENT
        PhoneSectionRow(language[InterfaceLabel.HomeRecentSongs], 0, 1, selected == key, move = {},
            settings = { select(key.takeUnless { selected == key }) }, remove = {
                edit(draft.toggleRecent())
                if (selected == key) select(null)
            }, language = language)
        if (selected == key) display(key)
    }
}

internal fun LazyListScope.phoneHomeChoices(
    panel: HomePanel, draft: HomeLayout, filters: List<FilteredSection>, search: String, change: (String) -> Unit,
    edit: (HomeLayout) -> Unit, editFilters: (List<FilteredSection>) -> Unit, showRequests: Boolean, language: AppLanguage
) {
    val query = search.trim()
    fun matches(name: String) = name.contains(query, ignoreCase = true)
    item(key = "home-search") { PhoneSectionSearch(search, language, change) }
    if (panel == HomePanel.Filters) {
        val saved = filters.filter { it.home == null && matches(it.name) }
        if (saved.isEmpty()) item { Text(if (query.isEmpty()) language[InterfaceLabel.BoardMissing] else language[InterfaceLabel.BoardNoMatch]) }
        items(saved, key = { "choice:" + it.key }) { section ->
            PhoneAddSection(section.name, language) {
                val order = filters.sectionKeys(draft.shelves.map { it.key }, true)
                val next = filters.map { if (it.id == section.id) it.copy(home = SectionSlot()) else it }
                editFilters(next.inBoardOrder(order + section.key, true))
            }
        }
        return
    }
    if (panel is HomePanel.Add) {
        val category = panel.category
        val available = category.shelves.filter {
            (showRequests || it != HomeShelf.Requests) && it !in draft.shelves && (matches(it.label(language)) || matches(draft.title(it, language)) || matches(it.title))
        }
        val recent = category == ShelfCategory.Library && !draft.recent && matches(language[InterfaceLabel.HomeRecentSongs])
        if (!recent && available.isEmpty()) {
            item { Text(if (query.isEmpty()) language[InterfaceLabel.BoardAllHome] else language[InterfaceLabel.BoardNoMatch]) }
            return
        }
        if (category == ShelfCategory.Recommendations) item {
            Text(language[InterfaceLabel.BoardHomeCharts],
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp))
        }
        items(available, key = { "choice:" + it.key }) { shelf ->
            PhoneAddSection(draft.title(shelf, language), language) { edit(draft.toggle(shelf)) }
        }
        if (recent) item { PhoneAddSection(language[InterfaceLabel.HomeRecentSongs], language) { edit(draft.toggleRecent()) } }
    }
}
