package app.otohari.listening

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.SmartRules
import app.otohari.core.TrackFilter

/** Quick controls share the advanced editor's rules. A DN rule group has its own editor. */
@Composable
internal fun PhoneTrackFilters(rules: SmartRules, apply: (SmartRules) -> Unit, edit: () -> Unit,
                               saveSmart: (() -> Unit)?, addTracks: (() -> Unit)?,
                               favoritesPage: Boolean = false, serverActions: @Composable () -> Unit) {
    val filter = rules.filter
    val existing = remember(rules) { PhoneRuleDraft.from(rules) }
    var draft by rememberSaveable(rules.groups, rules.extras, rules.any, stateSaver = PhoneRuleDraft.saver) {
        mutableStateOf(existing ?: PhoneRuleDraft())
    }
    val pending = existing != null && draft != existing
    fun update(next: TrackFilter) {
        val quick = rules.copy(filter = next)
        if (quick.count == 0) apply(quick.copy(any = false))
        else if (quick.valid) apply(quick)
    }
    var more by remember(rules) { mutableStateOf(false) }
    var options by remember(rules) { mutableStateOf(false) }
    Surface(shape = RoundedCornerShape(12.dp), color = panel, contentColor = lettering, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
            if (!favoritesPage || rules.count > 0 || pending) Row(verticalAlignment = Alignment.CenterVertically) {
                if (!favoritesPage) Row(Modifier.weight(1f).heightIn(min = 48.dp).toggleable(filter.favorites, role = Role.Checkbox,
                    enabled = filter.favorites || rules.copy(filter = filter.copy(favorites = true)).valid,
                    onValueChange = { update(filter.copy(favorites = it)) }),
                    verticalAlignment = Alignment.CenterVertically) {
                    DraftCheck(filter.favorites, onCheckedChange = null)
                    Text("Favorites only", Modifier.padding(start = 6.dp))
                } else Spacer(Modifier.weight(1f))
                if (rules.count > 0 || pending) TextButton(onClick = {
                    draft = PhoneRuleDraft()
                    apply(SmartRules(filter = TrackFilter(sort = filter.sort, descending = filter.descending)))
                }) { Text("Clear filters") }
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                Text("Rating", fontWeight = FontWeight.Medium)
                Row(Modifier.widthIn(max = 240.dp)) {
                    for (stars in 1..5) {
                        val active = filter.rating == stars
                        val next = filter.copy(rating = if (active) 0 else stars, atMost = !active && filter.atMost)
                        IconButton(enabled = active || rules.copy(filter = next).valid,
                            onClick = { update(next) }, modifier = Modifier.weight(1f).height(48.dp).semantics { selected = active }) {
                            Icon(painterResource(if (stars <= filter.rating) R.drawable.oh_star_filled else R.drawable.oh_star),
                                if (stars == 1) "1 star" else "$stars stars", Modifier.size(20.dp), tint = lime)
                        }
                    }
                }
            }
            if (filter.rating > 0) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Key("At least", !filter.atMost) { update(filter.copy(atMost = false)) }
                Key("At most", filter.atMost) { update(filter.copy(atMost = true)) }
            }
            if (existing != null) PhoneRuleEditor(draft) { draft = it }
            else Text(rules.summary, style = MaterialTheme.typography.bodySmall, color = muted)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                if (existing != null) SecondaryButton(onClick = { draft = draft.add() }, enabled = draft.rows.size < 126,
                    shape = RoundedCornerShape(12.dp)) {
                    Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(17.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add rule")
                }
                if (pending) {
                    val next = draft.appliedTo(rules)
                    PrimaryButton(onClick = { apply(next) }, enabled = next.count == 0 || next.valid,
                        shape = RoundedCornerShape(12.dp)) { Text("Apply") }
                    TextButton(onClick = { draft = checkNotNull(existing) }) { Text("Cancel") }
                } else {
                    serverActions()
                    if (saveSmart != null || addTracks != null) Box {
                        TextButton(onClick = { options = true }) {
                            Icon(painterResource(R.drawable.oh_list_music), null, Modifier.size(18.dp))
                            Text("Save playlist", Modifier.padding(start = 6.dp))
                        }
                        ListeningMenu(options, { options = false }) {
                            if (saveSmart != null) DropdownMenuItem(text = { Text("Save as smart playlist") },
                                onClick = { options = false; saveSmart() })
                            if (addTracks != null) DropdownMenuItem(text = { Text("Add all to playlist") },
                                onClick = { options = false; addTracks() })
                        }
                    }
                    if (existing == null) TextButton(onClick = edit) { Text("Edit rule groups") }
                    else Box {
                        AlbumIcon("More filter options", R.drawable.oh_ellipsis_vertical, raised = false) { more = true }
                        ListeningMenu(more, { more = false }) {
                            DropdownMenuItem(text = { Text("Edit rule groups") }, onClick = { more = false; edit() })
                            Text("Original audio", Modifier.padding(horizontal = 12.dp), color = muted)
                            for (format in app.otohari.core.Encoding.entries) {
                                DropdownMenuItem(text = { Text(format.label) }, onClick = {
                                    more = false
                                    update(filter.copy(encoding = format))
                                }, trailingIcon = {
                                    if (format == filter.encoding) Icon(painterResource(R.drawable.oh_check), "Selected", tint = lime)
                                })
                            }
                        }
                    }
                }
            }
        }
    }
}
