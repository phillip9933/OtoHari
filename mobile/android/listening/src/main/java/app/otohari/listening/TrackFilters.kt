package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*

@Composable
internal fun ColumnScope.TrackFilters(initial: SmartRules, favorites: Boolean, cancel: () -> Unit,
                                      advanced: Boolean = false, depth: Int = 0, apply: (SmartRules) -> Unit) {
    val television = LocalTelevision.current
    var rules by remember(initial) { mutableStateOf(initial) }
    val draft = rules.filter
    fun change(value: TrackFilter) { rules = rules.copy(filter = value) }
    val scroll = rememberScrollState()
    var editing by remember { mutableStateOf<Int?>(null) }
    val index = editing
    if (index != null) {
        GroupEditor(rules, index, depth, { editing = null }) { rules = it }
        return
    }
    @Composable fun choice(label: String, selected: Boolean, action: () -> Unit) {
        if (television) Key(label, selected, action)
        else FilterChip(selected, action, label = { Text(label) }, border = null, colors = phoneChipColors())
    }
    BackHandler { cancel() }
    val title = if (depth > 0) "Rule group · Level $depth" else if (favorites) "Filter favorites" else "Filter tracks"
    val reset: () -> Unit = { rules = if (advanced) SmartRules() else rules.copy(filter = TrackFilter()) }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Heading(title)
            Spacer(Modifier.weight(1f))
            Key("Reset", click = reset)
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Cancel", R.drawable.oh_arrow_left, raised = false, click = cancel)
            Text(title, Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            TextButton(onClick = reset) { Text("Reset", color = lime) }
        }
    }
    Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(if (television) 4.dp else 10.dp)) {
        if (!favorites) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Only favorites", Modifier.weight(1f), color = lettering, style = MaterialTheme.typography.titleMedium)
            ListeningSwitch(draft.favorites, onCheckedChange = { change(draft.copy(favorites = it)) })
        }
        Heading("Your rating")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (stars in 0..5) choice(if (stars == 0) "Any" else "$stars ★", draft.rating == stars) {
                change(draft.copy(rating = stars))
            }
        }
        if (draft.rating > 0) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choice("At least", !draft.atMost) { change(draft.copy(atMost = false)) }
            choice("At most", draft.atMost) { change(draft.copy(atMost = true)) }
        }
        Heading("Original audio")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (option in Encoding.entries) choice(option.label, draft.encoding == option) { change(draft.copy(encoding = option)) }
        }
        if (advanced) {
            Spacer(Modifier.height(6.dp))
            Heading("Smart rules")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                choice("Match all", !rules.any) { rules = rules.copy(any = false) }
                choice("Match any", rules.any) { rules = rules.copy(any = true) }
            }
            if (depth == 0 && rules.any) Text("Search and the Favorites list still limit the results.", color = muted)
            RuleFields(rules, depth > 0, depth, { editing = it }) { rules = it }
            Spacer(Modifier.height(6.dp))
        }
        if (depth > 0) return@Column
        Heading("Sort by")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (option in TrackSort.entries.filter { it != TrackSort.Plays || draft.sort == it }) choice(option.label, draft.sort == option) {
                change(draft.copy(sort = option, descending = option in listOf(TrackSort.Added, TrackSort.Plays)))
            }
        }
        if (draft.sort != TrackSort.Default) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            choice("Ascending", !draft.descending) { change(draft.copy(descending = false)) }
            choice("Descending", draft.descending) { change(draft.copy(descending = true)) }
        }
    }
    val valid = !(advanced && (depth > 0 || rules.count > 0) && !rules.valid)
    if (television) {
        Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Key("Cancel", click = cancel)
            if (!valid) Text("Check each rule.", color = muted)
            else Key("Apply", true) { apply(if (!rules.valid) rules.copy(any = false) else rules) }
        }
    } else {
        HorizontalDivider(Modifier.padding(top = 8.dp), color = muted.copy(alpha = .25f))
        if (!valid) Text("Check each rule.", Modifier.padding(top = 6.dp), color = muted, style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            SecondaryButton(onClick = cancel, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                shape = RoundedCornerShape(12.dp)) { Text("Cancel") }
            PrimaryButton(onClick = { apply(if (!rules.valid) rules.copy(any = false) else rules) },
                enabled = valid, modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text("Apply", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun RuleFields(rules: SmartRules, allowQuery: Boolean, depth: Int, edit: (Int) -> Unit, update: (SmartRules) -> Unit) {
    val television = LocalTelevision.current
    var adding by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((field, value) in rules.extras) key(field) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (field == Condition.NotFavorite) Text(field.label, Modifier.weight(1f), color = lettering)
                else OutlinedTextField(value, { update(rules.copy(extras = rules.extras + (field to it))) },
                    label = { Text(field.label) }, singleLine = true, shape = RoundedCornerShape(12.dp),
                    isError = value.isNotEmpty() && !field.valid(value), modifier = Modifier.weight(1f))
                if (television) Key("Remove") { update(rules.copy(extras = rules.extras - field)) }
                else IconButton(onClick = { update(rules.copy(extras = rules.extras - field)) }) {
                    Icon(painterResource(R.drawable.oh_trash), "Remove", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                }
            }
        }
        rules.groups.forEachIndexed { index, group ->
            val field = group.extras.keys.singleOrNull()?.takeIf { group.count == 1 }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (field != null) {
                    val value = group.extras.getValue(field)
                    OutlinedTextField(value, { update(rules.replacing(index, group.copy(extras = mapOf(field to it)))) },
                        label = { Text(field.label) }, singleLine = true, shape = RoundedCornerShape(12.dp),
                        isError = value.isNotEmpty() && !field.valid(value), modifier = Modifier.weight(1f))
                } else {
                    Surface(Modifier.weight(1f), shape = RoundedCornerShape(12.dp), color = panel,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                        Column(Modifier.padding(10.dp)) {
                            Text("Group ${index + 1} · " + if (group.any) "Match any" else "Match all", fontWeight = FontWeight.SemiBold)
                            Text(group.summary, color = muted, maxLines = 2, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (television) {
                    Key("Edit") { edit(index) }
                    Key("Remove") { update(rules.replacing(index, null)) }
                } else {
                    IconButton(onClick = { edit(index) }) {
                        Icon(painterResource(R.drawable.oh_pencil), "Edit", Modifier.size(20.dp), tint = lettering)
                    }
                    IconButton(onClick = { update(rules.replacing(index, null)) }) {
                        Icon(painterResource(R.drawable.oh_trash), "Remove", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.error)
                    }
                }
            }
        }
        val choices = Condition.entries.filter {
            (it != Condition.NotFavorite || it !in rules.extras) && (depth < 7 || it !in rules.extras) && (it != Condition.Query || allowQuery && rules.scope?.query.isNullOrEmpty()) &&
                (it != Condition.Formats || Condition.Without !in rules.extras) &&
                (it != Condition.Without || Condition.Formats !in rules.extras)
        }
        if (television) {
            if (choices.isNotEmpty()) {
                Key(if (adding) "Cancel adding" else "Add rule") { adding = !adding }
                if (adding) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (field in choices) Key(field.label) {
                        if (field in rules.extras) update(rules.copy(groups = rules.groups + SmartRules(extras = mapOf(field to ""))))
                        else update(rules.copy(extras = rules.extras + (field to if (field == Condition.NotFavorite) "true" else "")))
                        adding = false
                    }
                }
            }
            if (!adding && depth < 7) Key("Add group") { edit(rules.groups.size) }
        } else {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (choices.isNotEmpty()) {
                    SecondaryButton(onClick = { adding = !adding }, shape = RoundedCornerShape(12.dp)) {
                        Icon(painterResource(if (adding) R.drawable.oh_x else R.drawable.oh_plus), null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (adding) "Cancel adding" else "Add rule")
                    }
                }
                if (!adding && depth < 7) {
                    SecondaryButton(onClick = { edit(rules.groups.size) }, shape = RoundedCornerShape(12.dp)) {
                        Text("Add group")
                    }
                }
            }
            if (adding) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                for (field in choices) FilterChip(false, onClick = {
                    if (field in rules.extras) update(rules.copy(groups = rules.groups + SmartRules(extras = mapOf(field to ""))))
                    else update(rules.copy(extras = rules.extras + (field to if (field == Condition.NotFavorite) "true" else "")))
                    adding = false
                }, label = { Text(field.label) }, border = null, colors = phoneChipColors())
            }
        }
    }
}

internal val SmartRules.summary: String get() = buildList {
    if (filter.favorites) add("Favorites")
    if (filter.rating > 0) add((if (filter.atMost) "≤" else "≥") + filter.rating + " ★")
    if (filter.encoding != Encoding.Any) add(filter.encoding.label)
    extras.forEach { (field, value) -> add(if (field == Condition.NotFavorite) field.label else field.label.substringBefore(',') + " " + value) }
    groups.forEach { add("(" + it.summary + ")") }
}.joinToString(if (any) " or " else " and ")

private fun SmartRules.replacing(index: Int, group: SmartRules?) = copy(groups = groups.toMutableList().apply {
    if (group == null) removeAt(index) else if (index == size) add(group) else set(index, group)
})

@Composable
internal fun ColumnScope.GroupEditor(parent: SmartRules, index: Int, depth: Int, close: () -> Unit, update: (SmartRules) -> Unit) {
    TrackFilters(parent.groups.getOrNull(index) ?: SmartRules(), false, close, true, depth + 1) {
        update(parent.replacing(index, it))
        close()
    }
}
