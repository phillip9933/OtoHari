package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.util.Locale

private enum class PreferencePrompt { Save, Discard, Reload }

@Composable
internal fun ReleasePreferencesScreen(session: DroppedNeedle.Session, editions: Boolean, expired: () -> Unit, close: () -> Unit) {
    key(session, editions) {
        var saved by remember { mutableStateOf<ReleasePreferences?>(null) }
        var draft by remember { mutableStateOf<ReleasePreferences?>(null) }
        var busy by remember { mutableStateOf(false) }
        var notice by remember { mutableStateOf("") }
        var prompt by remember { mutableStateOf<PreferencePrompt?>(null) }
        val scope = rememberCoroutineScope()
        val dirty = saved != draft
        val title = if (editions) "Edition preferences" else "Release types"

        fun request(save: Boolean) {
            if (busy || (save && !dirty)) return
            busy = true
            notice = ""
            scope.launch {
                try {
                    val next = if (save) session.saveReleasePreferences(checkNotNull(saved), checkNotNull(draft))
                        else session.releasePreferences(editions)
                    ensureActive()
                    if (next != null) {
                        saved = next
                        draft = next
                        if (save) notice = "Server preferences saved."
                    } else notice = "These settings aren’t available on this server."
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SessionExpired) {
                    expired()
                } catch (_: AnswerChanged) {
                    notice = "Settings changed on the server. Reload to see the latest values."
                } catch (_: Exception) {
                    notice = if (save) "Couldn’t confirm the save. Your edits are still here."
                        else "Couldn’t load preferences. Check your connection and administrator access."
                } finally {
                    busy = false
                }
            }
        }

        fun back() {
            if (busy && saved != null) return
            if (dirty) prompt = PreferencePrompt.Discard else close()
        }

        LaunchedEffect(Unit) { request(false) }
        Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxSize(), color = ink, contentColor = lettering) {
                Column(Modifier.safeDrawingPadding().fillMaxWidth().padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = ::back, enabled = !busy || saved == null) { Text("Close") }
                        PrimaryButton(onClick = { prompt = PreferencePrompt.Save }, enabled = dirty && !busy) { Text("Save") }
                    }
                    if (busy && saved == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                    if (notice.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(notice, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                            if (saved == null || dirty) TextButton(onClick = {
                                if (dirty) prompt = PreferencePrompt.Reload else request(false)
                            }) { Text("Reload") }
                        }
                    }
                    val value = draft
                    val original = saved
                    if (value == null || original == null) {
                        PhoneSettingTitle(title)
                        if (busy) Text("Loading server preferences…", color = muted)
                    } else {
                        ServerPreferenceForm(title, original, value) {
                            if (!busy) { draft = it; notice = "" }
                        }
                    }
                }
            }
        }
        if (busy && saved != null) {
            Dialog(onDismissRequest = {}) {
                Surface(shape = MaterialTheme.shapes.extraLarge) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp))
                        Text("Updating server preferences…")
                    }
                }
            }
        }
        prompt?.let { action ->
            AlertDialog(onDismissRequest = { prompt = null },
                title = { Text(when (action) {
                    PreferencePrompt.Save -> "Save for everyone?"
                    PreferencePrompt.Discard -> "Discard changes?"
                    PreferencePrompt.Reload -> "Reload server preferences?"
                }) },
                text = { Text(when (action) {
                    PreferencePrompt.Save -> "This changes " + title.lowercase() + " for everyone on this DroppedNeedle server."
                    PreferencePrompt.Discard -> "Your unsaved edits will be lost."
                    PreferencePrompt.Reload -> "Reloading replaces your edits with the current server settings."
                }) },
                confirmButton = {
                    TextButton(onClick = {
                        prompt = null
                        if (action == PreferencePrompt.Discard) close() else request(action == PreferencePrompt.Save)
                    }) {
                        Text(when (action) {
                            PreferencePrompt.Save -> "Save to server"
                            PreferencePrompt.Discard -> "Discard"
                            PreferencePrompt.Reload -> "Reload"
                        })
                    }
                },
                dismissButton = { TextButton(onClick = { prompt = null }) { Text("Cancel") } })
        }
    }
}

private fun preferenceName(value: String) = when (value) {
    "ep" -> "EP"
    "spokenword" -> "Spoken word"
    "dj-mix" -> "DJ mix"
    "promotion" -> "Promotional"
    "cd", "dvd", "sacd", "dat" -> value.uppercase()
    "minidisc" -> "MiniDisc"
    else -> value.replaceFirstChar { it.uppercase() }
}

private enum class PriorityList(val title: String, val add: String) {
    Status("Release statuses", "Add release status"),
    Format("Formats", "Add format"),
    Country("Countries", "Add country");

    fun values(prefs: ReleasePreferences) = when (this) {
        Status -> prefs.statusOrder
        Format -> prefs.formatOrder
        Country -> prefs.countries
    }

    fun update(prefs: ReleasePreferences, values: List<String>) = when (this) {
        Status -> prefs.copy(statusOrder = values)
        Format -> prefs.copy(formatOrder = values)
        Country -> prefs.copy(countries = values)
    }

    fun choices(saved: ReleasePreferences, language: AppLanguage): Map<String, String> {
        val options = when (this) {
            Status -> ReleasePreferences.statusOptions
            Format -> ReleasePreferences.formatOptions
            Country -> ReleasePreferences.countryOptions
        }
        if (this != Country) return (options + values(saved)).associateWith(::preferenceName)
        val locale = Locale.forLanguageTag(language.name)
        val names = linkedMapOf("XW" to "Worldwide (XW)", "XE" to "Europe (XE)", "XU" to "Unknown country (XU)")
        (options + values(saved)).distinct().filter { it !in names }.map { code ->
            val label = Locale.forLanguageTag("und-" + code).getDisplayCountry(locale)
            code to if (label.isBlank() || label == code) code else "$label ($code)"
        }.sortedBy { it.second }.forEach { (code, label) -> names[code] = label }
        return names
    }
}

@Composable
private fun ServerPreferenceForm(title: String, saved: ReleasePreferences, value: ReleasePreferences,
                                 edit: (ReleasePreferences) -> Unit) {
    var priority by remember { mutableStateOf(PriorityList.Status) }
    var adding by remember { mutableStateOf(false) }
    val language = LocalLanguage.current.active
    val choices = remember(priority, saved, language) { priority.choices(saved, language) }
    val order = priority.values(value)
    fun change(next: List<String>) = edit(priority.update(value, next))

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            PhoneSettingTitle(title)
            Text(if (value.editions) "DroppedNeedle uses these priorities for everyone on this server. Put preferred editions first."
                else "Choose which releases appear in searches and on artist pages for everyone on this server.", color = muted)
        }
        if (value.editions) {
            item {
                PreferenceHeading("Priority list")
                PhoneChoice("Priority list", PriorityList.entries, priority, { it.title }) { priority = it }
                if (order.isEmpty()) Text(if (priority == PriorityList.Country) "Store region, then worldwide."
                    else "No preference.", Modifier.padding(vertical = 12.dp), color = muted)
            }
            itemsIndexed(order) { index, identifier ->
                val label = choices[identifier] ?: identifier
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text((index + 1).toString(), Modifier.padding(end = 10.dp), color = muted)
                    Text(label, Modifier.weight(1f))
                    for (direction in listOf(-1, 1)) {
                        val next = index + direction
                        val action = if (direction < 0) "up" else "down"
                        IconButton(enabled = next in order.indices, onClick = {
                            change(order.toMutableList().apply { add(next, removeAt(index)) })
                        }) {
                            Icon(painterResource(R.drawable.oh_chevron_down), "Move $label $action",
                                Modifier.size(20.dp).rotate(if (direction < 0) 180f else 0f))
                        }
                    }
                    IconButton(onClick = { change(order.toMutableList().apply { removeAt(index) }) }) {
                        Icon(painterResource(R.drawable.oh_x), "Remove $label", Modifier.size(20.dp), tint = warning)
                    }
                }
                HorizontalDivider()
            }
            item {
                TextButton(onClick = { adding = true }, enabled = priority == PriorityList.Country || order.size < 32) {
                    Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(18.dp))
                    Text(priority.add, Modifier.padding(start = 6.dp))
                }
                PreferenceHeading("Edition selection")
                Text("Release date", Modifier.padding(vertical = 6.dp))
                PhoneChoice("Release date", (ReleasePreferences.dateOptions + value.date + saved.date).distinct(),
                    value.date, ::preferenceName) { edit(value.copy(date = it)) }
                Text("Version", Modifier.padding(vertical = 6.dp))
                PhoneChoice("Version", (ReleasePreferences.versionOptions + value.version + saved.version).distinct(),
                    value.version, ::preferenceName) { edit(value.copy(version = it)) }
                value.manageUnconfirmed?.let { on ->
                    PreferenceSwitch("Apply edition management to unconfirmed matches", on, enabled = true) {
                        edit(value.copy(manageUnconfirmed = it))
                    }
                }
            }
            preferenceTypes("Types to avoid", ReleasePreferences.avoidOptions, saved.avoidTypes, value.avoidTypes, 32) {
                edit(value.copy(avoidTypes = it))
            }
        } else {
            preferenceTypes("Primary types", ReleasePreferences.primaryOptions, saved.primaryTypes, value.primaryTypes) {
                edit(value.copy(primaryTypes = it))
            }
            preferenceTypes("Secondary types", ReleasePreferences.secondaryOptions, saved.secondaryTypes, value.secondaryTypes) {
                edit(value.copy(secondaryTypes = it))
            }
        }
    }
    if (adding) PriorityPicker(priority, choices, order, { adding = false }) {
        change(order + it)
        adding = false
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.preferenceTypes(
    title: String, options: List<String>, saved: List<String>, selected: List<String>, limit: Int = Int.MAX_VALUE,
    change: (List<String>) -> Unit,
) {
    val all = (options + saved + selected).distinct()
    item { PreferenceHeading(title) }
    items(all) { key ->
        val on = key in selected
        PreferenceSwitch(preferenceName(key), on, on || selected.size < limit) { enabled ->
            val next = if (enabled) selected + key else selected - key
            // Returning to the saved set also restores the original order.
            change(if (next.toSet() == saved.toSet()) saved else next)
        }
    }
}

@Composable
private fun PreferenceHeading(title: String) {
    Text(title, Modifier.padding(top = 18.dp, bottom = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium, color = lime)
}

@Composable
private fun PreferenceSwitch(label: String, on: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = change),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f).padding(end = 8.dp))
        DraftCheck(checked = on, onCheckedChange = null, enabled = enabled)
    }
    HorizontalDivider()
}

@Composable
private fun PriorityPicker(priority: PriorityList, choices: Map<String, String>, selected: List<String>,
                           close: () -> Unit, add: (String) -> Unit) {
    var filter by remember { mutableStateOf("") }
    val query = filter.trim().lowercase()
    val matches = choices.filter { (value, label) ->
        value !in selected && (value + " " + label).contains(query, ignoreCase = true)
    }
    val country = priority == PriorityList.Country
    val custom = if (country) query.uppercase() else query
    val valid = if (country) filter.trim().matches(Regex("[a-zA-Z]{2}"))
        else custom.isNotBlank() && custom.toByteArray().size <= 64 && custom.none(Char::isISOControl)
    val allowCustom = valid && custom !in selected && custom !in choices && choices.values.none { it.equals(query, true) }
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = panel, contentColor = lettering) {
            Column(Modifier.padding(18.dp).imePadding()) {
                Text(priority.add, style = MaterialTheme.typography.titleLarge)
                OutlinedTextField(filter, { filter = it.take(128) }, Modifier.padding(vertical = 8.dp).fillMaxWidth(),
                    label = { Text(if (country) "Country or code" else "Search or enter a value") }, singleLine = true)
                LazyColumn(Modifier.weight(1f, fill = false)) {
                    if (allowCustom) item { TextButton(onClick = { add(custom) }) { Text("Use custom value “$custom”") } }
                    items(matches.keys.toList()) { value ->
                        TextButton(onClick = { add(value) }, modifier = Modifier.fillMaxWidth()) {
                            Text(choices.getValue(value), Modifier.fillMaxWidth())
                        }
                    }
                    if (matches.isEmpty() && !allowCustom) item { Text("No available choices match.", color = muted) }
                }
                TextButton(onClick = close, modifier = Modifier.align(Alignment.End)) { Text("Cancel") }
            }
        }
    }
}
