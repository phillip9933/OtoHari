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

/** The storage format counts preceding built-in shelves, while the editor shows one ordered list.
 * Only rewrite the selected board, keeping each filter’s other position intact. */
internal fun List<FilteredSection>.inBoardOrder(keys: List<String>, home: Boolean): List<FilteredSection> {
    val active = onBoard(home).associateBy { it.key }
    if (active.isEmpty()) return this
    val positions = mutableMapOf<String, SectionSlot>()
    var after = 0
    keys.forEachIndexed { index, key ->
        val slot = active[key]?.slot(home)
        if (slot == null) after++ else positions[key] = slot.copy(after = after, boardIndex = index)
    }
    return map { if (it.slot(home) != null) it.placed(home, positions[it.key]) else it }
}

internal sealed class HomePanel(val title: String) {
    object Filters : HomePanel("Filtered sections")
    data class Add(val category: ShelfCategory) : HomePanel(category.title)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HomePanelPicker(panel: HomePanel, filters: Boolean, select: (HomePanel) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded, { expanded = it }, Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        OutlinedTextField(value = panel.title, onValueChange = {}, readOnly = true, singleLine = true,
            label = { Text("Category") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable))
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            @Composable fun option(item: HomePanel) {
                DropdownMenuItem(text = { Text(item.title, fontWeight = if (panel == item) FontWeight.Bold else FontWeight.Normal) },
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
    button: Control, showRequests: Boolean, display: @Composable (String) -> Unit
) {
    val builtIn = draft.shelves.associateBy { it.key }
    val active = filters.onBoard(true)
    val byKey = active.associateBy { it.key }
    val order = builtIn.keys.toMutableList()
    for (section in active.asReversed()) {
        order.add(minOf(section.home!!.after, draft.shelves.size), section.key)
    }
    // Keep a hidden imported shortcut in the stored order so filter offsets survive.
    val visible = order.filter { showRequests || it != HomeShelf.Requests.key }
    if (visible.isEmpty() && !draft.recent) item { Text("Add a section below to start your layout.") }
    itemsIndexed(visible, key = { _, key -> key }) { index, key ->
        val shelf = builtIn[key]
        val filter = byKey[key]
        val name = if (shelf != null) draft.title(shelf) else checkNotNull(filter).name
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
            })
            if (selected == key) Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (shelf != null) {
                    RenameHomeShelf(draft, shelf, button, edit)
                    if (shelf.shortcut == null) display(key)
                } else if (filter != null) {
                    val slot = checkNotNull(filter.home)
                    val id = if (filter.kind == SectionKind.Songs) "library.tracks" else "library.albums"
                    ShelfOptions(id, slot.display, button) { value ->
                        editFilters(filters.map { if (it.key == key) it.copy(home = slot.copy(display = value)) else it })
                    }
                }
            }
        }
    }
    // Recently added tracks are rendered after all movable rows, independently of the album shelf.
    if (draft.recent) item(key = ShelfDisplay.RECENT) {
        val key = ShelfDisplay.RECENT
        PhoneSectionRow("Recently added songs", 0, 1, selected == key, move = {},
            settings = { select(key.takeUnless { selected == key }) }, remove = {
                edit(draft.toggleRecent())
                if (selected == key) select(null)
            })
        if (selected == key) display(key)
    }
}

internal fun LazyListScope.phoneHomeChoices(
    panel: HomePanel, draft: HomeLayout, filters: List<FilteredSection>, search: String, change: (String) -> Unit,
    edit: (HomeLayout) -> Unit, editFilters: (List<FilteredSection>) -> Unit, showRequests: Boolean
) {
    val query = search.trim()
    fun matches(name: String) = name.contains(query, ignoreCase = true)
    item(key = "home-search") { PhoneSectionSearch(search, change) }
    if (panel == HomePanel.Filters) {
        val saved = filters.filter { it.home == null && matches(it.name) }
        if (saved.isEmpty()) item { Text(if (query.isEmpty()) "No other filtered sections." else "No matching sections.") }
        items(saved, key = { "choice:" + it.key }) { section ->
            PhoneAddSection(section.name) {
                editFilters(filters.map {
                    if (it.id == section.id) it.copy(home = SectionSlot(after = draft.shelves.size, boardIndex = draft.shelves.size + filters.size)) else it
                })
            }
        }
        return
    }
    if (panel is HomePanel.Add) {
        val category = panel.category
        val available = category.shelves.filter {
            (showRequests || it != HomeShelf.Requests) && it !in draft.shelves && (matches(it.title) || matches(draft.title(it)))
        }
        val recent = category == ShelfCategory.Library && !draft.recent && matches("Recently added songs")
        if (!recent && available.isEmpty()) {
            item { Text(if (query.isEmpty()) "All sections in this category are on Home." else "No matching sections.") }
            return
        }
        if (category == ShelfCategory.Recommendations) item {
            Text("Only charts returned by your server appear on Home. Adding one here moves it out of Discover highlights.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp))
        }
        items(available, key = { "choice:" + it.key }) { shelf ->
            PhoneAddSection(draft.title(shelf)) { edit(draft.toggle(shelf)) }
        }
        if (recent) item { PhoneAddSection("Recently added songs") { edit(draft.toggleRecent()) } }
    }
}
