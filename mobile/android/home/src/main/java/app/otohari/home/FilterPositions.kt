package app.otohari.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import app.otohari.core.*

internal fun LazyListScope.filterPositions(rows: List<FilteredSection>, home: Boolean, titles: List<String>, button: Control, language: AppLanguage,
                             update: (List<FilteredSection>) -> Unit) {
    item {
        Text(language[InterfaceLabel.BoardFiltered])
        if (rows.isEmpty()) Text(language[InterfaceLabel.BoardCreateHint])
    }
    items(rows, key = { it.key }) { section ->
        FilterPosition(section, home, titles, button, section.name, language, false) { changed ->
            update(rows.map { if (it.id == changed.id) changed else it })
        }
    }
}

@Composable
fun FilterPosition(section: FilteredSection, home: Boolean, titles: List<String>,
                   button: @Composable (String, () -> Unit) -> Unit, label: String, language: AppLanguage, phone: Boolean, update: (FilteredSection) -> Unit) {
    val slot = section.slot(home)
    val position = minOf(slot?.after ?: 0, titles.size)
    var editing by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            button(language[if (slot == null) InterfaceLabel.BoardInclude else InterfaceLabel.BoardRemove]) {
                update(section.placed(home, if (slot == null) SectionSlot() else null))
                editing = false
            }
            if (slot != null) {
                if (position > 0) button(language[InterfaceLabel.PinUp]) { update(section.placed(home, slot.copy(after = position - 1))) }
                if (position < titles.size) button(language[InterfaceLabel.PinDown]) { update(section.placed(home, slot.copy(after = position + 1))) }
                button(if (editing) language[InterfaceLabel.BoardCloseDisplay] else slot.display.summary(language)) { editing = !editing }
            }
        }
        if (slot != null) {
            Text(if (position == 0) language[if (home) InterfaceLabel.BoardAfterPins else InterfaceLabel.BoardAfterShortcuts]
                else language[InterfaceLabel.BoardAfter].replace("{title}", titles[position - 1]))
            if (editing) ShelfOptions(if (section.kind == SectionKind.Songs) "library.tracks" else "library.albums",
                slot.display, button, language, phone) { update(section.placed(home, slot.copy(display = it))) }
        }
    }
}
