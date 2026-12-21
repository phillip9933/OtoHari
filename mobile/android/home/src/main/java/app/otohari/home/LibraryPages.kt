package app.otohari.home

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import app.otohari.core.AppLanguage
import app.otohari.core.InterfaceLabel
import app.otohari.core.LibraryBlock
import app.otohari.core.Destination
import app.otohari.core.ShelfDisplay

private val libraryPages = listOf(Destination.Playlists, Destination.Artists, Destination.Albums,
    Destination.Tracks, Destination.Genres, Destination.Favorites)

data class LibraryPageDisplay(val grid: Boolean, val columns: Int, val compact: Boolean = false) {
    init { require(columns in 1..6) }
    val width get() = if (grid) columns else 1

    internal fun stored() = ShelfDisplay(grid, columns, density =
        if (compact) ShelfDisplay.Density.Compact else ShelfDisplay.Density.Normal).encode()

    internal fun forPage(page: Destination) =
        if (page == Destination.Genres) copy(grid = false, columns = 1) else this
}

private fun displayFor(page: Destination, value: String?): LibraryPageDisplay {
    val saved = ShelfDisplay.decode(value)
    return if (saved != null) LibraryPageDisplay(saved.grid, saved.columns,
        saved.density == ShelfDisplay.Density.Compact).forPage(page)
    else when (page) {
        Destination.Albums, Destination.Artists -> LibraryPageDisplay(true, 3)
        Destination.Playlists -> LibraryPageDisplay(true, 2)
        Destination.Tracks, Destination.Favorites -> LibraryPageDisplay(false, 2)
        else -> LibraryPageDisplay(false, 1)
    }
}

/** Full categories are independent of the preview shelves on the Library landing page. */
class LibraryPagePreferences(private val prefs: SharedPreferences, private val owner: String?) {
    private fun key(page: Destination) = "$owner.library.page." + page.name
    var settings by mutableStateOf(libraryPages.associateWith { page ->
        displayFor(page, owner?.let { runCatching { prefs.getString(key(page), null) }.getOrNull() })
    })
        private set

    operator fun get(page: Destination) = settings[page] ?: displayFor(page, null)

    fun save(edits: Map<Destination, LibraryPageDisplay>) {
        val changes = edits.filterKeys { it in libraryPages }.mapValues { (page, display) -> display.forPage(page) }
            .filter { (page, display) -> settings[page] != display }
        if (changes.isEmpty()) return
        if (owner != null) prefs.edit {
            for ((page, display) in changes) putString(key(page), display.stored())
        }
        settings = settings + changes
    }

    fun toggle(page: Destination) {
        val current = settings[page] ?: return
        save(mapOf(page to current.copy(grid = !current.grid)))
    }
}

@Composable
fun rememberLibraryPages(home: HomeModel): LibraryPagePreferences {
    val context = LocalContext.current.applicationContext
    val owner = home.storageKey
    return remember(home, owner) { LibraryPagePreferences(context.getSharedPreferences("home", Context.MODE_PRIVATE), owner) }
}

@Composable
internal fun LibraryPages(draft: Map<Destination, LibraryPageDisplay>, language: AppLanguage, change: (Map<Destination, LibraryPageDisplay>) -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var page by rememberSaveable { mutableStateOf(Destination.Albums) }
    val display = draft[page] ?: displayFor(page, null)
    fun edit(next: LibraryPageDisplay) = change(draft + (page to next))
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().padding(top = 12.dp), shape = RoundedCornerShape(12.dp), contentColor = colors.onBackground) {
        Column {
            Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = language[if (expanded) InterfaceLabel.SignalExpanded else InterfaceLabel.SignalCollapsed] }
                .heightIn(min = 50.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(language[InterfaceLabel.BoardPages], Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                Icon(painterResource(LocalLayoutIcons.current.down), null,
                    Modifier.size(16.dp).rotate(if (expanded) 180f else 0f), tint = colors.onSurfaceVariant)
            }
            if (expanded) Column(Modifier.padding(horizontal = 12.dp)) {
                HorizontalDivider()
                fun name(of: Destination) = language[LibraryBlock.entries.first { it.destination == of }.heading]
                PageChoice(language[InterfaceLabel.BoardPage], name(page), libraryPages, ::name) { page = it }
                LibraryDisplayFields(page, display, language, ::edit)
            }
        }
    }
}

@Composable
fun LibraryDisplayFields(page: Destination, display: LibraryPageDisplay, language: AppLanguage, edit: (LibraryPageDisplay) -> Unit) {
    if (page != Destination.Genres) {
        PageChoice(language[InterfaceLabel.BoardDisplay], if (display.grid) language[InterfaceLabel.BoardGrid] else language[InterfaceLabel.BoardList], listOf(true, false),
            { if (it) language[InterfaceLabel.BoardGrid] else language[InterfaceLabel.BoardList] }) { edit(display.copy(grid = it)) }
        if (display.grid) LibraryGridColumns(display.columns, language) { edit(display.copy(columns = it)) }
    }
    PageToggle(language[InterfaceLabel.BoardCompact], display.compact) { edit(display.copy(compact = it)) }
}

@Composable
internal fun PageToggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().toggleable(checked, role = Role.Switch, onValueChange = change)
        .heightIn(min = 50.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        val colors = MaterialTheme.colorScheme
        Switch(checked, onCheckedChange = null, colors = SwitchDefaults.colors(
            checkedTrackColor = colors.tertiary, checkedThumbColor = colors.onTertiary,
            uncheckedTrackColor = colors.surfaceContainerHigh, uncheckedThumbColor = colors.onSurfaceVariant,
            uncheckedBorderColor = androidx.compose.ui.graphics.Color.Transparent))
    }
}

@Composable
fun LibraryGridColumns(columns: Int, language: AppLanguage, resize: (Int) -> Unit) {
    PageChoice(language[InterfaceLabel.BoardColumns], columns.toString(), (1..6).toList(), { it.toString() }, resize)
}

@Composable
internal fun <T> PageChoice(label: String, title: String, values: List<T>, text: (T) -> String, change: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Box {
            TextButton({ open = true }, Modifier.semantics { contentDescription = "$label, $title" }) {
                Text(title)
                Icon(painterResource(LocalLayoutIcons.current.down), null, Modifier.size(16.dp))
            }
            DropdownMenu(open, { open = false }) {
                for (value in values) DropdownMenuItem(text = { Text(text(value)) },
                    onClick = { open = false; change(value) })
            }
        }
    }
}
