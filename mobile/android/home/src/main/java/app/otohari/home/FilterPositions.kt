package app.otohari.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import app.otohari.core.*

internal fun LazyListScope.filterPositions(rows: List<FilteredSection>, home: Boolean, titles: List<String>, button: Control,
                             update: (List<FilteredSection>) -> Unit) {
    item {
        Text("Filtered sections")
        if (rows.isEmpty()) Text("Create one in Library → Filtered sections.")
    }
    items(rows, key = { it.key }) { section ->
        FilterPosition(section, home, titles, button, section.name) { changed ->
            update(rows.map { if (it.id == changed.id) changed else it })
        }
    }
}

@Composable
fun FilterPosition(section: FilteredSection, home: Boolean, titles: List<String>,
                   button: @Composable (String, () -> Unit) -> Unit, label: String, update: (FilteredSection) -> Unit) {
    val slot = section.slot(home)
    val position = minOf(slot?.after ?: 0, titles.size)
    var editing by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            button(if (slot == null) "Add" else "Remove") {
                update(section.placed(home, if (slot == null) SectionSlot() else null))
                editing = false
            }
            if (slot != null) {
                if (position > 0) button("Up") { update(section.placed(home, slot.copy(after = position - 1))) }
                if (position < titles.size) button("Down") { update(section.placed(home, slot.copy(after = position + 1))) }
                button(if (editing) "Close display" else slot.display?.label ?: "Display · Standard") { editing = !editing }
            }
        }
        if (slot != null) {
            Text(if (position == 0) (if (home) "After pins" else "After shortcuts") else "After " + titles[position - 1])
            if (editing) ShelfOptions(if (section.kind == SectionKind.Songs) "library.tracks" else "library.albums",
                slot.display, button) { update(section.placed(home, slot.copy(display = it))) }
        }
    }
}
