package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.*

private fun distance(km: Double) = km.toString().removeSuffix(".0") + " km"

@Composable
internal fun ColumnScope.ConcertCities(account: DroppedNeedle.Session, television: Boolean,
                                        expired: () -> Unit, close: (Boolean) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf("") }
    var plan by remember { mutableStateOf<ConcertPlan?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account, revision) {
        notice = ""
        plan = null
        try {
            val current = account.concertCities()
            ensureActive()
            plan = current
            if (current == null) notice = "Manage concert cities in DroppedNeedle on this server."
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { notice = "Couldn’t load concert cities." }
    }
    fun save() {
        val draft = plan ?: return
        if (saving || !draft.dirty || notice.isNotEmpty()) return
        saving = true
        scope.launch {
            try {
                account.saveConcertCities(draft)
                ensureActive()
                close(true)
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: AnswerChanged) { notice = "Cities changed on another device. Reload to review them." }
              catch (_: Exception) { notice = "Couldn’t verify your changes. Reload to check your cities." }
              finally { saving = false }
        }
    }

    BackHandler { if (!saving) close(false) }
    val draft = plan
    if (television) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key("Cancel") { if (!saving) close(false) }
            Text("Concert cities", Modifier.weight(1f), color = lime)
            if (draft?.dirty == true && !saving && notice.isEmpty()) Key("Save to DN", true, ::save)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false) { if (!saving) close(false) }
            Text("Concert cities", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (draft?.dirty == true && !saving && notice.isEmpty()) {
                PrimaryButton(onClick = ::save, modifier = Modifier.heightIn(min = 42.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                    Text("Save to DN", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    when {
        notice.isNotEmpty() -> {
            Text(notice, color = muted)
            if (television) Key("Reload") { revision++ }
            else SecondaryButton(onClick = { revision++ }, shape = RoundedCornerShape(12.dp)) { Text("Reload") }
        }
        draft == null || saving -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> CityPicker(account, television, expired, draft, { plan = it }, ::save)
    }
}

@Composable
private fun ColumnScope.CityPicker(account: DroppedNeedle.Session, television: Boolean,
                                    expired: () -> Unit, draft: ConcertPlan, update: (ConcertPlan) -> Unit, save: () -> Unit) {
    var expanded by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var text by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember(query, attempt) { mutableStateOf<List<CitySuggestion>?>(null) }
    var error by remember(query, attempt) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    fun search() {
        if (text.trim().length !in 2..100) return
        if (!television) focus.clearFocus()
        query = text.trim()
        attempt++
    }
    LaunchedEffect(query, attempt) {
        if (query.isEmpty()) return@LaunchedEffect
        try {
            val matches = account.searchCities(query)
            ensureActive()
            results = matches
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { ensureActive(); error = true }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(),
        contentPadding = PaddingValues(top = 10.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current),
        verticalArrangement = Arrangement.spacedBy(if (television) 16.dp else 10.dp)) {
        item { Text("Find concerts near these cities on all devices using your DroppedNeedle account.", color = muted) }
        item {
            if (draft.full) Text("50 cities selected. Remove a city to add another.", color = muted)
            else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { text = it; query = "" }, Modifier.weight(1f), singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        label = { Text("Find a city") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }))
                    if (television) Key("Search", click = ::search)
                    else PrimaryButton(onClick = ::search, enabled = text.trim().length in 2..100,
                        modifier = Modifier.heightIn(min = 52.dp)) {
                        Text("Search", fontWeight = FontWeight.Bold)
                    }
                }
                if (text.isNotEmpty() && text.trim().length !in 2..100) Text("Enter 2–100 characters.", color = muted)
                if (query.isNotEmpty()) when {
                    error -> Text("City search unavailable. Try again.", color = muted)
                    results == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    results?.isEmpty() == true -> Text("No cities found.", color = muted)
                }
            }
        }
        if (!draft.full) items(results.orEmpty()) { match ->
            if (draft.contains(match.city)) Text(match.label + " · Added", color = muted)
            else {
                val addCity: () -> Unit = {
                    update(draft.add(match.city))
                    expanded = match.city.id
                    query = ""
                    text = ""
                }
                if (television) Key("Add " + match.label, click = addCity)
                else Surface(onClick = addCity, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp), tint = lime)
                        Text("Add " + match.label, Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        item { Heading("Cities · " + draft.items.size + " of 50") }
        items(draft.items, key = { it.id.toString() }) { city ->
            val active = expanded == city.id
            if (television) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Key(city.label + " · " + distance(city.radius), active) { expanded = if (active) null else city.id }
                    if (active) {
                        Text("Concert radius for " + city.name, color = muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (km in draft.radii(city)) {
                                val selected = city.radius == km
                                Key((if (selected) "✓ " else "") + distance(km), selected) { update(draft.resize(city, km)) }
                            }
                            Key("Remove " + city.name) { expanded = null; update(draft.remove(city)) }
                        }
                    }
                }
            } else {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, if (active) lime.copy(alpha = .55f) else MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(Modifier.fillMaxWidth().clickable { expanded = if (active) null else city.id },
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(city.label, color = if (active) lime else lettering, fontWeight = FontWeight.SemiBold)
                                Text(distance(city.radius), color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(painterResource(if (active) R.drawable.oh_chevron_down else R.drawable.oh_chevron_right),
                                null, Modifier.size(18.dp), tint = muted)
                        }
                        if (active) {
                            Text("Concert radius for " + city.name, color = muted, style = MaterialTheme.typography.bodySmall)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                for (km in draft.radii(city)) {
                                    val selected = city.radius == km
                                    FilterChip(selected, onClick = { update(draft.resize(city, km)) },
                                        label = { Text((if (selected) "✓ " else "") + distance(km)) },
                                        border = null, colors = phoneChipColors())
                                }
                            }
                            TextButton(onClick = { expanded = null; update(draft.remove(city)) },
                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp)) {
                                Icon(painterResource(R.drawable.oh_trash), null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                                Spacer(Modifier.width(6.dp))
                                Text("Remove " + city.name, color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        if (draft.dirty && draft.items.size > 4) item {
            if (television) Key("Save to DN", true, save)
            else PrimaryButton(onClick = save, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Text("Save to DN", fontWeight = FontWeight.Bold)
            }
        }
    }
}
