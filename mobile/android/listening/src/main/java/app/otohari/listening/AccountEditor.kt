package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive

@Composable
internal fun ColumnScope.AccountEditor(session: DroppedNeedle.Session, rules: AccountRules, name: String,
    names: Map<String, String>, message: String, expired: () -> Unit, close: () -> Unit,
    update: (AccountRules, String) -> Unit, save: () -> Unit, destination: Destination? = null, phoneFilter: Boolean = false,
    pickedArtist: (Pin) -> Unit = {}) {
    var preview by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf<Int?>(null) }
    var artists by remember { mutableStateOf(names) }
    val scroll = androidx.compose.foundation.lazy.rememberLazyListState()
    fun change(next: AccountRules) = update(next, name)
    var selected by remember { mutableIntStateOf(-1) }
    val subgroup = rules.groups.getOrNull(selected)
    val editing = subgroup ?: RuleGroup(rules.rules, rules.any)
    fun changeGroup(next: RuleGroup) {
        if (subgroup == null) change(rules.copy(rules = next.rules, any = next.any))
        else change(rules.copy(groups = rules.groups.toMutableList().apply { set(selected, next) }))
    }
    fun replace(index: Int, rule: AccountRule) =
        changeGroup(editing.copy(rules = editing.rules.toMutableList().apply { set(index, rule) }))
    val playlist = destination == null
    val favorites = destination == Destination.Favorites
    val tracks = playlist || destination == Destination.Tracks || favorites
    val checkSound = tracks && !session.offlineOnly
    var soundEnabled by remember(session, checkSound) { mutableStateOf<Boolean?>(null) }
    var measurements by remember(session, checkSound) { mutableStateOf(false) }
    LaunchedEffect(session, checkSound) {
        if (!checkSound) return@LaunchedEffect
        try {
            val status = session.soundStatus()
            ensureActive()
            measurements = true
            soundEnabled = status.enabled
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { soundEnabled = false }
    }
    val soundTags = checkSound && soundEnabled == true
    val needsSound = rules.usesSoundTags && !soundTags
    val needsMeasurements = rules.usesMeasurements && !measurements
    val canApply = rules.valid && !needsSound && !needsMeasurements
    if (preview) {
        SmartPreview(session, SmartRules(), rules, expired) { preview = false }
        return
    }
    picking?.let { index ->
        val rule = editing.rules[index]
        RulePicker(session, rule.field, destination == Destination.Albums, expired, { picking = null }) { pin ->
            if (rule.field.artistID) {
                artists = artists + (pin.id to pin.title)
                pickedArtist(pin)
            }
            replace(index, rule.copy(value = pin.id))
            picking = null
        }
        return
    }
    BackHandler { close() }
    // Beta 2 introduced the library profile and extended rules together.
    val extended = session.libraryAccess != null || rules.extended
    val maximum = if (tracks && extended) 16 else 8
    val fields = RuleField.entries.filter { it.available(destination, extended, soundTags, measurements) }
    val television = LocalTelevision.current
    val styledPhone = phoneFilter || !television
    val title = name.trim()
    val named = !playlist || title.isNotBlank() && title.none(Char::isISOControl) && title.toByteArray().size <= 200
    @Composable fun choice(label: String, selected: Boolean, action: () -> Unit) {
        if (styledPhone) FilterChip(selected, action, label = { Text(label) },
            border = null, colors = phoneChipColors())
        else Key(label, selected, action)
    }
    if (phoneFilter) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = close) { Text("Cancel", color = lettering) }
            Spacer(Modifier.weight(1f))
            PrimaryButton(onClick = save, enabled = canApply) { Text("Apply") }
        }
        Text(when (destination) {
            Destination.Albums -> "Filter albums"
            Destination.Artists -> "Filter artists"
            Destination.Favorites -> "Filter favorites"
            else -> "Filter tracks"
        }, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.headlineSmall, color = lime)
    } else if (styledPhone) {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false, click = close)
            Text(if (playlist) "DN smart playlist" else "Filter rules",
                Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key("Cancel", click = close)
        if (playlist && canApply) Key("Preview tracks") { preview = true }
        if (canApply && named) Key(if (playlist) "Save to DN" else "Apply", true, save)
    }
    if (message.isNotEmpty()) Text(message, color = muted)
    if (needsMeasurements && !needsSound) Text(if (checkSound && soundEnabled == null) "Checking audio measurements…"
        else "Audio measurement rules and sorting require a connection to DN 3.6 or later.", color = muted)
    if (needsSound) Text(if (checkSound && soundEnabled == null) "Checking sound analysis…"
        else "Sound tags need a connection to DN with sound analysis enabled.", color = muted)
    LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 8.dp)) {
        if (favorites) item { Text("Only favorite tracks", color = muted) }
        if (playlist) item {
            OutlinedTextField(name, { update(rules, it) }, label = { Text("Playlist name") },
                singleLine = true, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth(),
                isError = title.isNotEmpty() && !named)
        }
        if (rules.groups.isNotEmpty()) item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choice("Main rules", subgroup == null) { selected = -1 }
                rules.groups.forEachIndexed { i, group ->
                    choice("Group " + (i + 1) + " · " + group.rules.size, selected == i) { selected = i }
                }
            }
            if (subgroup == null) {
                rules.groups.forEachIndexed { i, group -> Text("Group " + (i + 1) + " · " + group.label(artists), color = muted) }
            } else if (rules.count > subgroup.rules.size) {
                Key("Remove group") {
                    rules.removingGroup(selected)?.let { change(it) }
                    selected = -1
                }
            }
        }
        if (!styledPhone || tracks || editing.rules.size > 1) item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                choice("Match all", !editing.any) { changeGroup(editing.copy(any = false)) }
                choice("Match any", editing.any) { changeGroup(editing.copy(any = true)) }
            }
        }
        itemsIndexed(editing.rules) { index, rule ->
            @Composable fun ruleBody() {
                if (styledPhone) {
                    RuleMenus(index, rule, fields) { replace(index, it) }
                } else {
                    Heading((index + 1).toString() + " · " + rule.field.label)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (field in fields) choice(field.label, rule.field == field) {
                            if (field != rule.field) replace(index, field.rule())
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (op in rule.field.operators) choice(op.replace('_', ' ').replaceFirstChar { it.uppercase() }, op == rule.op) {
                            if (op != rule.op) replace(index, rule.withOperator(op))
                        }
                    }
                }
                if (!rule.noValue) when (rule.field) {
                    RuleField.Artist, RuleField.AlbumArtist, RuleField.Genre -> {
                        val pickLabel = if (rule.value.isBlank()) "Choose " + rule.field.label.lowercase()
                            else artists[rule.value].takeIf { rule.field.artistID } ?: rule.value
                        if (styledPhone) SecondaryButton(onClick = { picking = index }, shape = RoundedCornerShape(12.dp)) {
                            Text(pickLabel)
                            Spacer(Modifier.width(6.dp))
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(16.dp))
                        } else Key(pickLabel) { picking = index }
                    }
                    RuleField.SoundTag -> {
                        val tag = SoundTag.entries.find { it.key == rule.value }
                        if (!soundTags || tag == null) Text(tag?.label ?: rule.value, color = muted)
                        else if (styledPhone) PhoneChoice("Rule ${index + 1} sound tag", SoundTag.entries, tag, { it.label }) {
                            replace(index, rule.copy(value = it.key))
                        } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (item in SoundTag.entries) choice(item.label, tag == item) {
                                replace(index, rule.copy(value = item.key))
                            }
                        }
                    }
                    RuleField.Rating -> if (styledPhone) {
                        RuleStars(rule.value.toIntOrNull() ?: 0) { replace(index, rule.copy(value = it.toString())) }
                    } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (n in 1..5) choice("$n ★", rule.value == n.toString()) { replace(index, rule.copy(value = "$n")) }
                    }
                    else -> {
                        RuleNumber(rule.value, when (rule.field) {
                            RuleField.DynamicRange -> "Dynamic range · 0–60"
                            RuleField.LoudnessRange -> "Loudness range · 0–100 LU"
                            RuleField.TruePeak -> "True peak · −60 to 12 dBTP"
                            RuleField.PeakRatio -> "Peak-to-loudness ratio · 0–60 dB"
                            RuleField.Year -> "Year · 1800–2100"
                            RuleField.Duration -> "Seconds · up to 86,400"
                            RuleField.Last, RuleField.Added -> "Days · 1–36,500"
                            else -> if (rule.op == "at_least") "Plays · 1–1,000,000" else "Plays · 0–1,000,000"
                        }, signed = rule.field == RuleField.TruePeak) { replace(index, rule.copy(value = it)) }
                        if (rule.op == "between") RuleNumber(rule.end, "Through", signed = rule.field == RuleField.TruePeak) { replace(index, rule.copy(end = it)) }
                        if (rule.field == RuleField.Last && rule.op == "not_in_last") Text("Includes never played tracks.", color = muted)
                    }
                }
                if (!rule.valid) Text("Complete this rule to continue.", color = muted, style = MaterialTheme.typography.bodySmall)
                if (editing.rules.size > 1 || subgroup == null && rules.groups.isNotEmpty()) {
                    if (styledPhone) TextButton(onClick = {
                        changeGroup(editing.copy(rules = editing.rules.filterIndexed { i, _ -> i != index }))
                    }) { Text("Remove rule", color = MaterialTheme.colorScheme.error) }
                    else Key("Remove rule") {
                        changeGroup(editing.copy(rules = editing.rules.filterIndexed { i, _ -> i != index }))
                    }
                }
            }
            if (styledPhone) {
                Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { ruleBody() }
                }
            } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { ruleBody() }
        }
        item {
            if (rules.count < maximum) {
                val addRule = { changeGroup(editing.copy(rules = editing.rules + (if (favorites) RuleField.Last.rule() else RuleField.Favorite.rule()))) }
                if (styledPhone) SecondaryButton(onClick = addRule, shape = RoundedCornerShape(12.dp)) {
                    Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add rule")
                } else Key("Add rule", click = addRule)
                if (tracks && extended && subgroup == null) Key("Add group") {
                    val first = if (favorites) RuleField.Last.rule() else RuleField.Favorite.rule()
                    selected = rules.groups.size
                    change(rules.copy(groups = rules.groups + RuleGroup(listOf(first), !rules.any)))
                }
            } else Text("DN supports up to $maximum rules.", color = muted)
        }
        if (tracks) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Heading("Sort by")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    AccountRules.sorts.forEach { sort -> choice(sort.label, rules.playlistOrder == null && rules.sort == sort) { change(rules.copy(sort = sort, playlistOrder = null)) } }
                    if (playlist && extended) PlaylistOrder.entries.filter { measurements || it != PlaylistOrder.DynamicRange }.forEach { order ->
                        choice(order.label, rules.playlistOrder == order) { change(rules.copy(sort = TrackSort.Title, playlistOrder = order)) }
                    }
                    if (rules.playlistOrder != PlaylistOrder.Random) choice(if (rules.descending) "Descending" else "Ascending", true) { change(rules.copy(descending = !rules.descending)) }
                }
                if (playlist && rules.playlistOrder == PlaylistOrder.Random) {
                    Text("Preview shuffles matches. The saved playlist can shuffle differently.", color = muted)
                } else if (playlist && rules.playlistOrder != null) {
                    Text("Preview shows matching songs by title. DN applies this order to the saved playlist.", color = muted)
                }
                if (playlist) RuleNumber(rules.limit?.toString().orEmpty(), "Track limit · 1–10,000 (optional)") {
                    change(rules.copy(limit = it.toIntOrNull()))
                }
            }
        }
    }
    if (styledPhone && !phoneFilter) {
        HorizontalDivider(color = muted.copy(alpha = .25f))
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (playlist && canApply) {
                SecondaryButton(onClick = { preview = true }, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    shape = RoundedCornerShape(12.dp)) { Text("Preview tracks") }
            }
            PrimaryButton(onClick = save, enabled = canApply && named,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(if (playlist) "Save to DN" else "Apply", fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun comparisonLabel(op: String) = when (op) {
    "is_unrated" -> "Unrated"
    "in_last" -> "In the last"
    "not_in_last" -> "Not in the last"
    else -> op.replace('_', ' ').replaceFirstChar { it.uppercase() }
}

@Composable
private fun RuleMenus(index: Int, rule: AccountRule, fields: List<RuleField>, replace: (AccountRule) -> Unit) {
    val number = index + 1
    @Composable fun field() {
        PhoneChoice("Rule $number field", fields, rule.field, { it.label }) {
            if (it != rule.field) replace(it.rule())
        }
    }
    @Composable fun comparison() {
        PhoneChoice("Rule $number comparison", rule.field.operators.toList(), rule.op, ::comparisonLabel) {
            if (it != rule.op) replace(rule.withOperator(it))
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (maxWidth >= 276.dp * LocalDensity.current.fontScale) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { field() }
                Box(Modifier.weight(1f)) { comparison() }
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            field()
            comparison()
        }
    }
}

@Composable
private fun RuleStars(value: Int, update: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        if (maxWidth < 240.dp) {
            PhoneChoice("Rating", (1..5).toList(), value, { if (it == 1) "1 star" else "$it stars" }, update)
        } else Row {
            for (stars in 1..5) {
                IconButton(onClick = { update(stars) }, modifier = Modifier.size(48.dp).semantics { selected = value == stars }) {
                    Icon(painterResource(if (stars <= value) R.drawable.oh_star_filled else R.drawable.oh_star),
                        if (stars == 1) "1 star" else "$stars stars", Modifier.size(22.dp), tint = lime)
                }
            }
        }
    }
}

private fun AccountRule.withOperator(next: String): AccountRule {
    val default = field.rule(next)
    return if (noValue || default.noValue) default else default.copy(value = value)
}

@Composable
private fun RuleNumber(value: String, label: String, signed: Boolean = false, update: (String) -> Unit) {
    OutlinedTextField(value, { if (it.length <= 7 && (if (signed) it.removePrefix("-") else it).all { c -> c in '0'..'9' }) update(it) },
        label = { Text(label) }, singleLine = true, shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = if (signed) KeyboardType.Ascii else KeyboardType.Number))
}

@Composable
private fun ColumnScope.RulePicker(session: DroppedNeedle.Session, field: RuleField, albums: Boolean, expired: () -> Unit,
                                  close: () -> Unit, choose: (Pin) -> Unit) {
    val television = LocalTelevision.current
    var term by remember { mutableStateOf("") }
    var cursor by remember { mutableStateOf<String?>(null) }
    var page by remember { mutableStateOf<BrowsePage?>(null) }
    var genres by remember(session, albums) { mutableStateOf<RuleGenres?>(null) }
    val artist = field.artistID
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    BackHandler { close() }
    if (television) {
        Key("Back to rules", click = close)
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back to rules", R.drawable.oh_arrow_left, raised = false, click = close)
            Text("Choose " + field.label.lowercase(), Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        }
    }
    OutlinedTextField(term, { term = it; cursor = null; page = null }, singleLine = true,
        shape = RoundedCornerShape(12.dp),
        label = { Text("Find " + field.label.lowercase()) }, modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp))
    LaunchedEffect(session, artist, albums, if (artist) term else "", cursor, retry) {
        failed = false
        try {
            if (!artist) {
                val index = session.ruleGenres(albums)
                ensureActive()
                genres = index
                return@LaunchedEffect
            }
            if (term.isNotEmpty()) kotlinx.coroutines.delay(300)
            val results = BrowseSource(Destination.Artists, query = term, artistScope = ArtistScope.All)
                .load(session, HomeLayout.restore(), cursor)
            ensureActive()
            page = results
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { expired() }
          catch (_: Exception) { failed = true }
    }
    when {
        failed -> {
            if (television) Key("Retry") { retry++ }
            else SecondaryButton(onClick = { retry++ }, shape = RoundedCornerShape(12.dp)) { Text("Retry") }
        }
        !artist && genres != null -> {
            val matches = remember(genres, term) { requireNotNull(genres).matching(term) }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 8.dp),
                contentPadding = PaddingValues(vertical = 6.dp)) {
                if (matches.isEmpty()) item { Text("No matches", color = muted) }
                itemsIndexed(matches) { _, pin ->
                    val label = listOf(pin.title, pin.detail).filter { it.isNotEmpty() }.joinToString(" · ")
                    if (television) Key(label) { choose(pin) }
                    else Surface(onClick = { choose(pin) }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(label, Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
                            Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                        }
                    }
                }
            }
        }
        page == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        else -> LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 8.dp),
            contentPadding = PaddingValues(vertical = 6.dp)) {
            val results = requireNotNull(page)
            if (results.picks.isEmpty()) item { Text("No matches", color = muted) }
            itemsIndexed(results.picks) { _, pick ->
                if (television) Key(pick.pin.title) { choose(pick.pin) }
                else Surface(onClick = { choose(pick.pin) }, modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp), color = panel,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(pick.pin.title, Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
                        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                    }
                }
            }
            results.next?.let { next ->
                item {
                    if (television) Key("More results") { page = null; cursor = next }
                    else SecondaryButton(onClick = { page = null; cursor = next }, modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)) { Text("More results") }
                }
            }
        }
    }
}
