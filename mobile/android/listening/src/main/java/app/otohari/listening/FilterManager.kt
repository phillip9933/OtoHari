package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import app.otohari.home.FilterPosition
import app.otohari.home.HomeModel

@Composable
internal fun ColumnScope.FilterManager(model: HomeModel, initial: FilteredSection?, close: () -> Unit) {
    var draft by remember { mutableStateOf(initial) }
    var removal by remember { mutableStateOf<FilteredSection?>(null) }
    var failed by remember { mutableStateOf(false) }
    val state = rememberLazyListState()
    fun back() {
        failed = false
        if (draft == null || initial != null) close() else draft = null
    }
    BackHandler { back() }
    if (failed) Text("Couldn’t save the sections on this device.")
    val row = draft
    if (row != null) {
        FilterForm(model, row, ::back, { draft = it }) {
            val rows = if (model.filters.any { it.id == row.id })
                model.filters.map { if (it.id == row.id) row else it } else model.filters + row
            if (model.saveFilters(rows)) back() else failed = true
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Key("Back", click = close)
        Heading("Saved filters")
    }
    if (!model.filtersAvailable) { Text("These sections couldn’t be read. Your saved data is unchanged."); return }
    LazyColumn(Modifier.weight(1f), state = state, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item {
            Text("Save a search or filter as a section on Home or Library. It updates as your music changes.", color = muted)
            if (model.filters.size < 64) {
                Heading("New section")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (kind in SectionKind.entries) Key(kind.name) { draft = FilteredSection(kind = kind) }
                }
            } else Text("64 sections saved. Delete one to add another.")
        }
        items(model.filters, key = { it.key }) { item ->
            Column {
                Heading(item.name)
                val places = listOfNotNull(item.home?.let { "Home" }, item.library?.let { "Library" })
                Text(item.kind.name + " · " + places.joinToString(" and ").ifEmpty { "Hidden" }, color = muted)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key("Edit") { draft = item }
                    Key("Delete") { removal = item }
                }
            }
        }
    }
    removal?.let { item ->
        AlertDialog(onDismissRequest = { removal = null }, title = { Text("Delete “" + item.name + "”?") },
            text = { Text("This removes the section from Home and Library on this device. Your music stays in DN.") },
            confirmButton = { Key("Delete") { failed = !model.saveFilters(model.filters - item); removal = null } },
            dismissButton = { Key("Cancel") { removal = null } })
    }
}

/** Add to the surrounding layout draft only. Cancelling either editor leaves the saved boards intact. */
@Composable
internal fun NewLayoutFilter(model: HomeModel, rows: List<FilteredSection>, home: Boolean, update: (List<FilteredSection>) -> Unit) {
    if (rows.size >= 64) {
        Text("64 sections saved. Delete one to add another.")
        return
    }
    var choosing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf<FilteredSection?>(null) }
    val colors = MaterialTheme.colorScheme
    SecondaryButton(onClick = { choosing = true }, shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.onSurfaceVariant.copy(alpha = .12f).compositeOver(colors.surface),
            contentColor = colors.onBackground),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 11.dp)) {
        Text("New filtered section", style = MaterialTheme.typography.titleMedium)
    }
    if (choosing) AlertDialog(onDismissRequest = { choosing = false }, title = { Text("New filtered section") },
        text = {
            Column {
                for (kind in SectionKind.entries) TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    draft = FilteredSection(kind = kind, library = null).placed(home, SectionSlot())
                    choosing = false
                }) { Text(kind.name) }
            }
        }, confirmButton = { TextButton({ choosing = false }) { Text("Cancel") } })
    draft?.let { row ->
        Dialog(onDismissRequest = { draft = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp)) {
                    FilterForm(model, row, { draft = null }, { draft = it }, layoutDraft = true) {
                        update(rows + row)
                        draft = null
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.FilterForm(model: HomeModel, row: FilteredSection, cancel: () -> Unit,
                                   update: (FilteredSection) -> Unit, layoutDraft: Boolean = false, save: () -> Unit) {
    val state = rememberLazyListState()
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        TrackFilters(row.rules, row.favoritesOnly, { editing = false }, advanced = true) {
            update(row.copy(rules = it))
            editing = false
        }
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Key("Cancel", click = cancel)
        Text(row.kind.name, Modifier.weight(1f).padding(horizontal = 10.dp), color = lime)
        if (row.valid) Key(if (layoutDraft) "Add section" else "Save section", true, save)
    }
    LazyColumn(Modifier.weight(1f), state = state, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            OutlinedTextField(row.name, { update(row.copy(name = it)) }, label = { Text("Section name") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(row.query, { update(row.copy(query = it)) }, label = { Text("Search text (optional)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
        }
        item {
            if (row.kind == SectionKind.Songs) {
                if (row.favoritesOnly) Key("Within Favorites · Remove restriction") { update(row.copy(favoritesOnly = false)) }
                Key("Filter and sort") { editing = true }
                if (row.rules.count > 0) Text(row.rules.summary, color = muted)
                val filter = row.rules.filter
                if (filter.sort != TrackSort.Default) Text(filter.sort.label + if (filter.descending) " ↓" else " ↑")
            } else CollectionFilters(row, update)
        }
        if (layoutDraft) item { Text("Save the layout to keep this section.", color = muted) }
        else item { Heading("Show on this device") }
        if (!layoutDraft) for (home in listOf(true, false)) item {
            FilterPosition(row, home, if (home) model.layout.shelves.map { it.title } else model.library.visible.map { it.title },
                { label, click -> Key(label, click = click) }, if (home) "Home" else "Library", update)
        }
        if (!row.valid) item { Text(if (row.name.isBlank()) "Enter a section name." else "Check your filters. Use up to 100 characters for the name and 150 for search.") }
    }
}

@Composable
private fun CollectionFilters(row: FilteredSection, update: (FilteredSection) -> Unit) {
    val filter = row.rules.filter
    fun change(next: TrackFilter) = update(row.copy(rules = row.rules.copy(filter = next)))
    val gap = Arrangement.spacedBy(6.dp)
    Column(verticalArrangement = gap) {
        if (row.kind == SectionKind.Artists) FlowRow(horizontalArrangement = gap) {
            for (scope in ArtistScope.entries) Key(scope.title, row.scope == scope) { update(row.copy(scope = scope)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Only favorites", Modifier.weight(1f))
            ListeningSwitch(filter.favorites, { change(filter.copy(favorites = it)) })
        }
        Heading("Your rating")
        FlowRow(horizontalArrangement = gap) {
            for (n in 0..5) Key(if (n == 0) "Any" else "$n ★", filter.rating == n) { change(filter.copy(rating = n)) }
        }
        if (filter.rating > 0) Row(horizontalArrangement = gap) {
            Key("At least", !filter.atMost) { change(filter.copy(atMost = false)) }
            Key("At most", filter.atMost) { change(filter.copy(atMost = true)) }
        }
        if (row.kind == SectionKind.Albums) {
            val formats = row.rules.extras.values.firstOrNull().orEmpty()
            val exclude = Condition.Without in row.rules.extras
            fun formats(value: String, without: Boolean) {
                val field = if (without) Condition.Without else Condition.Formats
                val fields = if (value.isBlank()) emptyMap() else mapOf(field to value.split(',').joinToString(",") { it.trim() })
                update(row.copy(rules = row.rules.copy(extras = fields)))
            }
            OutlinedTextField(formats, { formats(it, exclude) }, label = { Text("Formats (optional), e.g. flac,mp3") },
                modifier = Modifier.fillMaxWidth(), singleLine = true, isError = formats.isNotEmpty() && !Condition.Formats.valid(formats))
            if (formats.isNotBlank()) Row(horizontalArrangement = gap) {
                Key("Include", !exclude) { formats(formats, false) }
                Key("Exclude", exclude) { formats(formats, true) }
            }
        }
        Heading("Sort by")
        FlowRow(horizontalArrangement = gap) {
            for (order in SectionOrder.entries.filter { it.supports(row.kind) }) Key(order.label, row.order == order) {
                update(row.copy(order = order, rules = row.rules.copy(filter = filter.copy(descending = order != SectionOrder.Name && order != SectionOrder.Artist))))
            }
        }
        Row(horizontalArrangement = gap) {
            Key("Ascending", !filter.descending) { change(filter.copy(descending = false)) }
            Key("Descending", filter.descending) { change(filter.copy(descending = true)) }
        }
    }
}
