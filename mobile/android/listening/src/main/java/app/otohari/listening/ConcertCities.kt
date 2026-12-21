package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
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
    val language = LocalLanguage.current.active
    var revision by remember { mutableIntStateOf(0) }
    var notice by remember { mutableStateOf<InterfaceLabel?>(null) }
    var plan by remember { mutableStateOf<ConcertPlan?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(account, revision) {
        notice = null
        plan = null
        try {
            val current = account.concertCities()
            ensureActive()
            plan = current
            if (current == null) notice = InterfaceLabel.CityManage
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { notice = InterfaceLabel.CityLoadFailed }
    }
    fun save() {
        val draft = plan ?: return
        if (saving || !draft.dirty || (notice != null && notice != InterfaceLabel.CityVerifyFailed)) return
        notice = null
        saving = true
        scope.launch {
            try {
                account.saveConcertCities(draft)
                ensureActive()
                close(true)
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: AnswerChanged) { notice = InterfaceLabel.CityConflict }
              catch (_: Exception) { notice = InterfaceLabel.CityVerifyFailed }
              finally { saving = false }
        }
    }

    BackHandler { if (!saving) close(false) }
    val draft = plan
    if (television) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Key(language[InterfaceLabel.Cancel]) { if (!saving) close(false) }
            Text(language[InterfaceLabel.ExploreConcertCities], Modifier.weight(1f), color = lime)
            if (draft?.dirty == true && !saving && notice == null) Key(language[InterfaceLabel.SmartServerSave], true, ::save)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon(language[InterfaceLabel.Cancel], R.drawable.oh_arrow_left, raised = false) { if (!saving) close(false) }
            Text(language[InterfaceLabel.ExploreConcertCities], Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            if (draft?.dirty == true && !saving && notice == null) {
                PrimaryButton(onClick = ::save, modifier = Modifier.heightIn(min = 42.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                    Text(language[InterfaceLabel.SmartServerSave], fontWeight = FontWeight.Bold)
                }
            }
        }
    }
    when {
        notice != null -> {
            notice?.let { Text(language[it], color = muted) }
            if (notice == InterfaceLabel.CityVerifyFailed) {
                if (television) Key(language[InterfaceLabel.CityRetrySave], true, ::save)
                else PrimaryButton(onClick = ::save) { Text(language[InterfaceLabel.CityRetrySave]) }
            } else if (television) Key(language[InterfaceLabel.CityReload]) { revision++ }
            else SecondaryButton(onClick = { revision++ }) { Text(language[InterfaceLabel.CityReload]) }
        }
        draft == null || saving -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> CityPicker(account, television, expired, draft, { plan = it }, ::save)
    }
}

@Composable
private fun ColumnScope.CityPicker(account: DroppedNeedle.Session, television: Boolean,
                                    expired: () -> Unit, draft: ConcertPlan, update: (ConcertPlan) -> Unit, save: () -> Unit) {
    val language = LocalLanguage.current.active
    var expanded by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    var text by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var attempt by remember { mutableIntStateOf(0) }
    var results by remember(query, attempt) { mutableStateOf<List<CitySuggestion>?>(null) }
    var error by remember(query, attempt) { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val list = rememberLazyListState()
    var reveal by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val input = concertCityQuery(text)
    fun search() {
        val term = input ?: return
        if (!television) focus.clearFocus()
        if (query == term && !error) return
        query = term
        attempt++
    }
    LaunchedEffect(text) {
        if (television || input == null) return@LaunchedEffect
        delay(300)
        if (query.isEmpty()) query = input
    }
    LaunchedEffect(reveal) {
        val target = reveal ?: return@LaunchedEffect
        val index = draft.items.indexOfFirst { it.id == target }
        // Search results have closed. Only the help, search and heading precede the cities.
        if (index >= 0) list.scrollToItem(3 + index)
        if (!television || index < 0) reveal = null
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
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
        contentPadding = PaddingValues(top = 10.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current),
        verticalArrangement = Arrangement.spacedBy(if (television) 16.dp else 10.dp)) {
        item { Text(language[InterfaceLabel.CityHelp], color = muted) }
        item {
            if (draft.full) Text(language[InterfaceLabel.CityFull], color = muted)
            else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(text, { text = it; query = "" }, Modifier.weight(1f), singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        label = { Text(language[InterfaceLabel.CityFind]) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { search() }))
                    if (television) Key(language[InterfaceLabel.Search], click = ::search)
                    else SecondaryButton(onClick = ::search, enabled = input != null,
                        modifier = Modifier.heightIn(min = 52.dp)) {
                        Text(language[InterfaceLabel.Search], fontWeight = FontWeight.Bold)
                    }
                }
                if (text.isNotEmpty() && input == null) Text(language[InterfaceLabel.CityLength], color = muted)
                if (query.isNotEmpty()) when {
                    error -> Text(language[InterfaceLabel.CityUnavailable], color = muted)
                    results == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    results?.isEmpty() == true -> Text(language[InterfaceLabel.CityMissing], color = muted)
                }
            }
        }
        if (!draft.full) items(results.orEmpty()) { match ->
            if (draft.contains(match.city)) Text(match.label + " · " + language[InterfaceLabel.CityAdded], color = muted)
            else {
                val addCity: () -> Unit = {
                    focus.clearFocus()
                    update(draft.add(match.city))
                    expanded = match.city.id
                    reveal = match.city.id
                    query = ""
                    text = ""
                }
                if (television) Key(language[InterfaceLabel.HomeAddSection].replace("{title}", match.label), click = addCity)
                else Surface(onClick = addCity, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp), tint = lime)
                        Text(language[InterfaceLabel.HomeAddSection].replace("{title}", match.label), Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
        item { Heading(language[InterfaceLabel.CityCount].replace("{count}", draft.items.size.toString())) }
        items(draft.items, key = { it.id.toString() }) { city ->
            val active = expanded == city.id
            if (television) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val target = remember { FocusRequester() }
                    Box(Modifier.focusRequester(target)) {
                        Key(city.label + " · " + distance(city.radius), active) { expanded = if (active) null else city.id }
                    }
                    if (reveal == city.id) LaunchedEffect(city.id) {
                        target.requestFocus()
                        reveal = null
                    }
                    if (active) {
                        Text(language[InterfaceLabel.CityRadius].replace("{city}", city.name), color = muted)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (km in draft.radii(city)) {
                                val selected = city.radius == km
                                Key((if (selected) "✓ " else "") + distance(km), selected) { update(draft.resize(city, km)) }
                            }
                            Key(language[InterfaceLabel.HomeRemoveSection].replace("{title}", city.name)) { expanded = null; update(draft.remove(city)) }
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
                            Text(language[InterfaceLabel.CityRadius].replace("{city}", city.name), color = muted, style = MaterialTheme.typography.bodySmall)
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
                                Text(language[InterfaceLabel.HomeRemoveSection].replace("{title}", city.name), color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
        if (television && draft.dirty && draft.items.size > 4) item { Key(language[InterfaceLabel.SmartServerSave], true, save) }
    }
}
