package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.otohari.core.*

@Composable
internal fun ColumnScope.TrackFilters(initial: SmartRules, favorites: Boolean, cancel: () -> Unit,
                                      advanced: Boolean = false, depth: Int = 0, apply: (SmartRules) -> Unit) {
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
    BackHandler { cancel() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Heading(if (depth > 0) "Rule group · Level $depth" else if (favorites) "Filter favorites" else "Filter tracks")
        Spacer(Modifier.weight(1f))
        Key("Reset") { rules = if (advanced) SmartRules() else rules.copy(filter = TrackFilter()) }
    }
    Column(Modifier.weight(1f).verticalScroll(scroll)) {
        if (!favorites) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Only favorites", Modifier.weight(1f))
            ListeningSwitch(draft.favorites, onCheckedChange = { change(draft.copy(favorites = it)) })
        }
        Heading("Your rating")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (stars in 0..5) Key(if (stars == 0) "Any" else "$stars ★", draft.rating == stars) {
                change(draft.copy(rating = stars))
            }
        }
        if (draft.rating > 0) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Key("At least", !draft.atMost) { change(draft.copy(atMost = false)) }
            Key("At most", draft.atMost) { change(draft.copy(atMost = true)) }
        }
        Heading("Original audio")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in Encoding.entries) Key(option.label, draft.encoding == option) { change(draft.copy(encoding = option)) }
        }
        if (advanced) {
            Spacer(Modifier.height(12.dp))
            Heading("Smart rules")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Key("Match all", !rules.any) { rules = rules.copy(any = false) }
                Key("Match any", rules.any) { rules = rules.copy(any = true) }
            }
            if (depth == 0 && rules.any) Text("Search and the Favorites list still limit the results.", color = muted)
            RuleFields(rules, depth > 0, depth, { editing = it }) { rules = it }
            Spacer(Modifier.height(12.dp))
        }
        if (depth > 0) return@Column
        Heading("Sort by")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in TrackSort.entries.filter { it != TrackSort.Plays || draft.sort == it }) Key(option.label, draft.sort == option) {
                change(draft.copy(sort = option, descending = option in listOf(TrackSort.Added, TrackSort.Plays)))
            }
        }
        if (draft.sort != TrackSort.Default) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Key("Ascending", !draft.descending) { change(draft.copy(descending = false)) }
            Key("Descending", draft.descending) { change(draft.copy(descending = true)) }
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Key("Cancel", click = cancel)
        if (advanced && (depth > 0 || rules.count > 0) && !rules.valid) Text("Check each rule.", color = muted)
        else Key("Apply", true) { apply(if (!rules.valid) rules.copy(any = false) else rules) }
    }
}

@Composable
internal fun RuleFields(rules: SmartRules, allowQuery: Boolean, depth: Int, edit: (Int) -> Unit, update: (SmartRules) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((field, value) in rules.extras) key(field) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (field == Condition.NotFavorite) Text(field.label, Modifier.weight(1f))
                else OutlinedTextField(value, { update(rules.copy(extras = rules.extras + (field to it))) },
                    label = { Text(field.label) }, singleLine = true, isError = value.isNotEmpty() && !field.valid(value),
                    modifier = Modifier.weight(1f))
                Key("Remove") { update(rules.copy(extras = rules.extras - field)) }
            }
        }
        rules.groups.forEachIndexed { index, group ->
            val field = group.extras.keys.singleOrNull()?.takeIf { group.count == 1 }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (field != null) {
                    val value = group.extras.getValue(field)
                    OutlinedTextField(value, { update(rules.replacing(index, group.copy(extras = mapOf(field to it)))) },
                        label = { Text(field.label) }, singleLine = true, isError = value.isNotEmpty() && !field.valid(value),
                        modifier = Modifier.weight(1f))
                } else {
                    Column(Modifier.weight(1f)) {
                        Text("Group ${index + 1} · " + if (group.any) "Match any" else "Match all")
                        Text(group.summary, color = muted, maxLines = 2)
                    }
                }
                Key("Edit") { edit(index) }
                Key("Remove") { update(rules.replacing(index, null)) }
            }
        }
        val choices = Condition.entries.filter {
            (it != Condition.NotFavorite || it !in rules.extras) && (depth < 7 || it !in rules.extras) && (it != Condition.Query || allowQuery && rules.scope?.query.isNullOrEmpty()) &&
                (it != Condition.Formats || Condition.Without !in rules.extras) &&
                (it != Condition.Without || Condition.Formats !in rules.extras)
        }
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
