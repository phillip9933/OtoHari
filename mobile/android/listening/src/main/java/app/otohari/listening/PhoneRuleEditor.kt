package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.Condition
import app.otohari.core.SmartRules
import app.otohari.core.TrackFilter

private val ruleFields = linkedMapOf(
    "Song title" to listOf(Condition.NameContains, Condition.NameIs, Condition.NameNot),
    "Audio format" to listOf(Condition.Formats, Condition.Without),
    "Artist" to listOf(Condition.ArtistContains, Condition.ArtistIs, Condition.ArtistNot),
    "Album" to listOf(Condition.AlbumContains, Condition.AlbumIs, Condition.AlbumNot),
    "Genre" to listOf(Condition.Genre, Condition.NotGenre),
    "Release year" to listOf(Condition.Year, Condition.From, Condition.Through),
    "Play count" to listOf(Condition.Plays, Condition.Min, Condition.Max),
    "Last played" to listOf(Condition.Within, Condition.Older),
    "Rating" to listOf(Condition.ExactRating)
)

private fun operatorLabel(field: Condition) = when (field) {
    Condition.NameContains, Condition.ArtistContains, Condition.AlbumContains -> "contains"
    Condition.NameNot, Condition.ArtistNot, Condition.AlbumNot, Condition.NotGenre, Condition.Without -> "is not"
    Condition.From, Condition.Min -> "at least"
    Condition.Through, Condition.Max -> "at most"
    Condition.Within -> "in last (days)"
    Condition.Older -> "not in last (days)"
    else -> "is"
}

private fun Condition.usesNumber() = this in setOf(Condition.Year, Condition.From, Condition.Through,
    Condition.Plays, Condition.Min, Condition.Max, Condition.Within, Condition.Older, Condition.ExactRating)

// Keep an independent child for each predicate, including repeated tests on the same field.
// The enclosing group leaves favorites, star thresholds and search as mandatory constraints.
internal data class PhoneRuleDraft(val rows: List<Pair<Condition, String>> = emptyList(), val any: Boolean = false) {
    fun add() = copy(rows = rows + (Condition.NameContains to ""))
    fun appliedTo(rules: SmartRules): SmartRules {
        if (rows.isEmpty()) return rules.copy(groups = emptyList())
        val children = rows.map { (key, value) -> SmartRules(extras = mapOf(key to value.trim())) }
        return rules.copy(groups = listOf(SmartRules(groups = children, any = any)))
    }

    companion object {
        fun from(rules: SmartRules): PhoneRuleDraft? {
            // Nested or otherwise richer advanced rules stay in the full editor.
            if (rules.any || rules.extras.isNotEmpty()) return null
            if (rules.groups.isEmpty()) return PhoneRuleDraft()
            val group = rules.groups.singleOrNull() ?: return null
            if (group.filter != TrackFilter() || group.extras.isNotEmpty()) return null
            val rows = group.groups.map { child ->
                val (field, value) = child.extras.entries.singleOrNull() ?: return null
                if (child.count != 1 || ruleFields.values.none { field in it }) return null
                field to value
            }
            return PhoneRuleDraft(rows, group.any)
        }
        val saver = listSaver<PhoneRuleDraft, String>(
            save = { draft -> listOf(draft.any.toString()) + draft.rows.flatMap { listOf(it.first.name, it.second) } },
            restore = { data -> PhoneRuleDraft(data.drop(1).chunked(2).map { Condition.valueOf(it.first()) to it.last() },
                data.first().toBoolean()) }
        )
    }
}

@Composable
private fun RuleChoice(label: String, current: String, values: List<String>, modifier: Modifier, choose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        SecondaryButton({ open = true }, Modifier.fillMaxWidth().semantics { contentDescription = "$label, $current" },
            contentPadding = PaddingValues(horizontal = 10.dp), shape = RoundedCornerShape(12.dp)) {
            Text(current, Modifier.weight(1f), color = lettering, fontSize = 14.sp)
            Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(17.dp), tint = muted)
        }
        ListeningMenu(open, { open = false }) {
            values.forEachIndexed { index, text ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; choose(index) })
            }
        }
    }
}

@Composable
internal fun PhoneRuleEditor(draft: PhoneRuleDraft, change: (PhoneRuleDraft) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    if (draft.rows.size > 1) Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)
        .padding(3.dp)) {
        for (any in listOf(false, true)) {
            val active = draft.any == any
            Button({ change(draft.copy(any = any)) }, Modifier.weight(1f).semantics { selected = active },
                colors = ButtonDefaults.buttonColors(if (active) actionFill else Color.Transparent, if (active) actionInk else lettering),
                contentPadding = PaddingValues(horizontal = 4.dp), shape = shape) {
                Text(if (any) "Match any of these" else "Match all of these", fontSize = 13.sp)
            }
        }
    }
    draft.rows.forEachIndexed { index, (field, value) ->
        val choices = ruleFields.entries.first { field in it.value }
        fun replace(condition: Condition, text: String) {
            change(draft.copy(rows = draft.rows.toMutableList().apply { set(index, condition to text) }))
        }
        if (index > 0) Text(if (draft.any) "OR" else "AND", color = muted)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RuleChoice("Field", choices.key, ruleFields.keys.toList(), Modifier.weight(1f)) {
                replace(ruleFields.values.elementAt(it).first(), "")
            }
            RuleChoice("Condition", operatorLabel(field), choices.value.map(::operatorLabel), Modifier.weight(1f)) {
                replace(choices.value[it], value)
            }
        }
        val numeric = field.usesNumber()
        val hint = when (field) {
            Condition.Formats, Condition.Without -> "flac,mp3"
            Condition.ExactRating -> "1–5"
            Condition.Older, Condition.Within -> "Days"
            else -> choices.key
        }
        OutlinedTextField(value, { if (it.length <= 150) replace(field, it) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Value" }, shape = shape,
            placeholder = { Text(hint) },
            keyboardOptions = KeyboardOptions(keyboardType = if (numeric) KeyboardType.Number else KeyboardType.Text),
            isError = value.isNotBlank() && !field.valid(value.trim()),
            trailingIcon = {
                IconButton(onClick = { change(if (draft.rows.size == 1) PhoneRuleDraft()
                    else draft.copy(rows = draft.rows.toMutableList().apply { removeAt(index) })) }) {
                    Icon(painterResource(R.drawable.oh_x), "Remove rule", Modifier.size(18.dp))
                }
            })
    }
}
