package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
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
    val television = LocalTelevision.current
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Key("Back", click = close)
            Heading("Saved filters")
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = close)
            Text("Saved filters", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
    }
    if (!model.filtersAvailable) { Text("These sections couldn’t be read. Your saved data is unchanged.", color = muted); return }
    LazyColumn(Modifier.weight(1f), state = state, verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Save a search or filter as a section on Home or Library. It updates as your music changes.", color = muted)
                if (model.filters.size < 64) {
                    Heading("New section")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (kind in SectionKind.entries) {
                            if (television) Key(kind.name) { draft = FilteredSection(kind = kind) }
                            else SecondaryButton(onClick = { draft = FilteredSection(kind = kind) },
                                shape = RoundedCornerShape(12.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(kind.name)
                            }
                        }
                    }
                } else Text("64 sections saved. Delete one to add another.", color = muted)
            }
        }
        items(model.filters, key = { it.key }) { item ->
            val places = listOfNotNull(item.home?.let { "Home" }, item.library?.let { "Library" })
            val subtitle = item.kind.name + " · " + places.joinToString(" and ").ifEmpty { "Hidden" }
            if (television) {
                Column {
                    Heading(item.name)
                    Text(subtitle, color = muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Key("Edit") { draft = item }
                        Key("Delete") { removal = item }
                    }
                }
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(item.name, color = lettering, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(subtitle, color = muted, style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SecondaryButton(onClick = { draft = item }, shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text("Edit") }
                            TextButton(onClick = { removal = item }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    removal?.let { item ->
        AlertDialog(onDismissRequest = { removal = null }, title = { Text("Delete “" + item.name + "”?") },
            text = { Text("This removes the section from Home and Library on this device. Your music stays in DN.") },
            confirmButton = {
                if (television) Key("Delete") { failed = !model.saveFilters(model.filters - item); removal = null }
                else TextButton(onClick = { failed = !model.saveFilters(model.filters - item); removal = null }) {
                    Text("Delete", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                if (television) Key("Cancel") { removal = null }
                else TextButton(onClick = { removal = null }) { Text("Cancel") }
            })
    }
}

/** Add to the surrounding layout draft only. Cancelling either editor leaves the saved boards intact. */
@Composable
internal fun NewLayoutFilter(model: HomeModel, rows: List<FilteredSection>, home: Boolean, update: (List<FilteredSection>) -> Unit) {
    val language = LocalLanguage.current.active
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
        Text(language[InterfaceLabel.BoardNewFilter], style = MaterialTheme.typography.titleMedium)
    }
    if (choosing) AlertDialog(onDismissRequest = { choosing = false }, title = { Text(language[InterfaceLabel.BoardNewFilter]) },
        text = {
            Column {
                for (kind in SectionKind.entries) TextButton(modifier = Modifier.fillMaxWidth(), onClick = {
                    draft = FilteredSection(kind = kind, library = null).placed(home, SectionSlot())
                    choosing = false
                }) { Text(language[when (kind) {
                    SectionKind.Songs -> InterfaceLabel.SearchSongs
                    SectionKind.Artists -> InterfaceLabel.NavArtists
                    SectionKind.Albums -> InterfaceLabel.NavAlbums
                }]) }
            }
        }, confirmButton = { TextButton({ choosing = false }) { Text(language[InterfaceLabel.Cancel]) } })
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
    val television = LocalTelevision.current
    val state = rememberLazyListState()
    var editing by remember { mutableStateOf(false) }
    if (editing) {
        TrackFilters(row.rules, row.favoritesOnly, { editing = false }, advanced = true) {
            update(row.copy(rules = it))
            editing = false
        }
        return
    }
    val saveLabel = if (layoutDraft) "Add section" else "Save section"
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Key("Cancel", click = cancel)
            Text(row.kind.name, Modifier.weight(1f).padding(horizontal = 10.dp), color = lime)
            if (row.valid) Key(saveLabel, true, save)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false, click = cancel)
            Text(row.kind.name, Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (row.valid) PrimaryButton(onClick = save, modifier = Modifier.heightIn(min = 42.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Text(saveLabel, fontWeight = FontWeight.Bold)
            }
        }
    }
    LazyColumn(Modifier.weight(1f), state = state, verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 8.dp, bottom = 20.dp)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(row.name, { update(row.copy(name = it)) }, label = { Text("Section name") },
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(row.query, { update(row.copy(query = it)) }, label = { Text("Search text (optional)") },
                    shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(), singleLine = true)
            }
        }
        item {
            if (row.kind == SectionKind.Songs) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (row.favoritesOnly) {
                        if (television) Key("Within Favorites · Remove restriction") { update(row.copy(favoritesOnly = false)) }
                        else SecondaryButton(onClick = { update(row.copy(favoritesOnly = false)) }, shape = RoundedCornerShape(12.dp)) {
                            Text("Within Favorites · Remove restriction")
                        }
                    }
                    if (television) Key("Filter and sort") { editing = true }
                    else SecondaryButton(onClick = { editing = true }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(R.drawable.oh_sliders_horizontal), null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Filter and sort")
                    }
                    if (row.rules.count > 0) Text(row.rules.summary, color = muted, style = MaterialTheme.typography.bodySmall)
                    val filter = row.rules.filter
                    if (filter.sort != TrackSort.Default) Text(filter.sort.label + if (filter.descending) " ↓" else " ↑", color = lime)
                }
            } else CollectionFilters(row, television, update)
        }
        if (layoutDraft) item { Text("Save the layout to keep this section.", color = muted) }
        else item { Heading("Show on this device") }
        if (!layoutDraft) for (home in listOf(true, false)) item {
            val language = LocalLanguage.current.active
            FilterPosition(row, home, if (home) model.layout.shelves.map { model.layout.title(it, language) }
                else model.library.visible.map { model.library.label(it, language) },
                { label, click ->
                    if (television) Key(label, click = click)
                    else SecondaryButton(onClick = click, shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) { Text(label) }
                }, language[if (home) InterfaceLabel.Home else InterfaceLabel.Library], language, !television, update)
        }
        if (!row.valid) item { Text(if (row.name.isBlank()) "Enter a section name." else "Check your filters. Use up to 100 characters for the name and 150 for search.", color = muted) }
    }
}

@Composable
private fun CollectionFilters(row: FilteredSection, television: Boolean, update: (FilteredSection) -> Unit) {
    val filter = row.rules.filter
    fun change(next: TrackFilter) = update(row.copy(rules = row.rules.copy(filter = next)))
    @Composable fun choice(label: String, selected: Boolean, click: () -> Unit) {
        if (television) Key(label, selected, click)
        else FilterChip(selected, click, label = { Text(label) }, border = null, colors = phoneChipColors())
    }
    val gap = Arrangement.spacedBy(6.dp)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (row.kind == SectionKind.Artists) FlowRow(horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (scope in ArtistScope.entries) choice(scope.label(LocalLanguage.current.active), row.scope == scope) { update(row.copy(scope = scope)) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Only favorites", Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.titleMedium)
            ListeningSwitch(filter.favorites, { change(filter.copy(favorites = it)) })
        }
        Heading("Your rating")
        FlowRow(horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (n in 0..5) choice(if (n == 0) "Any" else "$n ★", filter.rating == n) { change(filter.copy(rating = n)) }
        }
        if (filter.rating > 0) Row(horizontalArrangement = gap) {
            choice("At least", !filter.atMost) { change(filter.copy(atMost = false)) }
            choice("At most", filter.atMost) { change(filter.copy(atMost = true)) }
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
                shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(), singleLine = true,
                isError = formats.isNotEmpty() && !Condition.Formats.valid(formats))
            if (formats.isNotBlank()) Row(horizontalArrangement = gap) {
                choice("Include", !exclude) { formats(formats, false) }
                choice("Exclude", exclude) { formats(formats, true) }
            }
        }
        Heading("Sort by")
        FlowRow(horizontalArrangement = gap, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (order in SectionOrder.entries.filter { it.supports(row.kind) }) choice(order.label, row.order == order) {
                update(row.copy(order = order, rules = row.rules.copy(filter = filter.copy(descending = order != SectionOrder.Name && order != SectionOrder.Artist))))
            }
        }
        Row(horizontalArrangement = gap) {
            choice("Ascending", !filter.descending) { change(filter.copy(descending = false)) }
            choice("Descending", filter.descending) { change(filter.copy(descending = true)) }
        }
    }
}
