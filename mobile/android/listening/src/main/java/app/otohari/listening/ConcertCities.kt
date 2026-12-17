package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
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
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Key("Cancel") { if (!saving) close(false) }
        Text("Concert cities", Modifier.weight(1f), color = lime)
        if (draft?.dirty == true && !saving && notice.isEmpty()) Key("Save to DN", true, ::save)
    }
    when {
        notice.isNotEmpty() -> { Text(notice); Key("Reload") { revision++ } }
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
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(if (television) 16.dp else 10.dp)) {
        item { Text("Find concerts near these cities on all devices using your DroppedNeedle account.", color = muted) }
        item {
            if (draft.full) Text("50 cities selected. Remove a city to add another.")
            else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(text, { text = it; query = "" }, Modifier.weight(1f), singleLine = true,
                        label = { Text("Find a city") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }))
                    Key("Search", click = ::search)
                }
                if (text.isNotEmpty() && text.trim().length !in 2..100) Text("Enter 2–100 characters.", color = muted)
                if (query.isNotEmpty()) when {
                    error -> Text("City search unavailable. Try again.")
                    results == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    results?.isEmpty() == true -> Text("No cities found.")
                }
            }
        }
        if (!draft.full) items(results.orEmpty()) { match ->
            if (draft.contains(match.city)) Text(match.label + " · Added", color = muted)
            else Key("Add " + match.label) {
                update(draft.add(match.city))
                expanded = match.city.id
                query = ""
                text = ""
            }
        }
        item { Heading("Cities · " + draft.items.size + " of 50") }
        items(draft.items, key = { it.id.toString() }) { city ->
            val active = expanded == city.id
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
        }
        if (draft.dirty && draft.items.size > 4) item { Key("Save to DN", true, save) }
    }
}
