package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.*

@Composable
internal fun ListeningSettings(session: DroppedNeedle.Session, television: Boolean, expired: () -> Unit, close: () -> Unit) {
    var original by remember { mutableStateOf<ListeningPreferences?>(null) }
    var draft by remember { mutableStateOf<ListeningPreferences?>(null) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var confirm by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    var mixStatus by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun refreshMix() {
        if (busy || refreshing) return
        refreshing = true
        mixStatus = "Requesting a refresh…"
        scope.launch {
            try { mixStatus = session.refreshPersonalMix().message }
            catch (e: CancellationException) { throw e }
            catch (_: SessionExpired) { expired() }
            catch (_: Exception) { mixStatus = "Couldn’t confirm the refresh. Try again later." }
            finally { refreshing = false }
        }
    }
    fun request(save: Boolean) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try {
                if (save) {
                    session.saveListeningPreferences(checkNotNull(original), checkNotNull(draft))
                    ensureActive()
                    close()
                } else {
                    original = null
                    draft = null
                    val value = session.listeningPreferences()
                    ensureActive()
                    original = value
                    draft = value
                    if (value == null) notice = "Manage listening preferences in DroppedNeedle on this server."
                }
            } catch (e: CancellationException) { throw e }
              catch (_: SessionExpired) { expired() }
              catch (_: AnswerChanged) { notice = "Preferences changed on another device. Reload to see them." }
              catch (_: Exception) { notice = "Couldn’t verify listening preferences. Reload to check." }
              finally { busy = false }
        }
    }
    LaunchedEffect(session) { request(false) }
    BackHandler { if (!busy || original == null) close() }
    val value = draft
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (!television) {
            SubpageHeader(
                title = "Listening preferences",
                backLabel = "Cancel",
                back = { if (!busy || original == null) close() },
                eyebrow = "Account",
                backIcon = R.drawable.oh_x,
                trailing = {
                    if (!busy && !refreshing && notice.isEmpty() && value != null && original != value) {
                        PrimaryButton(onClick = {
                            if (value.flags[ListeningOption.Mix] == true && original?.flags?.get(ListeningOption.Mix) == false)
                                confirm = true
                            else request(true)
                        }) {
                            Text("Save to DN")
                        }
                    }
                }
            )
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Key("Cancel") { if (!busy || original == null) close() }
                if (!busy && !refreshing && notice.isEmpty() && value != null && original != value)
                    Key("Save to DN", true) {
                        if (value.flags[ListeningOption.Mix] == true && original?.flags?.get(ListeningOption.Mix) == false)
                            confirm = true
                        else request(true)
                    }
            }
            Heading("Listening preferences")
        }
        when {
            busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
            notice.isNotEmpty() -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (television) {
                    Text(notice)
                    Key("Reload") { request(false) }
                    LibraryRatingSharingSection(session, television, expired)
                } else {
                    ListeningCard {
                        Text(notice, color = lettering)
                        SecondaryButton(onClick = { request(false) }) { Text("Reload") }
                    }
                    LibraryRatingSharingSection(session, television, expired)
                }
            }
            value != null -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Changes apply to your DroppedNeedle account on all devices.", color = muted)
                if (!television) {
                    if (value.visibility != null || value.source != null) {
                        ListeningCard {
                            value.visibility?.let { visibility ->
                                Text("Now Playing visibility", Modifier.semantics { heading() }, color = lime,
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                PhoneChoice("Now Playing visibility", PlayVisibility.entries,
                                    visibility, { it.title }) { draft = value.copy(visibility = it) }
                            }
                            if (value.visibility != null && value.source != null) {
                                HorizontalDivider(color = muted.copy(alpha = 0.28f))
                            }
                            value.source?.let { source ->
                                Text("Discovery listening source", Modifier.semantics { heading() }, color = lime,
                                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                                PhoneChoice("Discovery listening source", DiscoverySource.entries,
                                    source, { it.title }) { draft = value.copy(source = it) }
                            }
                        }
                    }
                    val scrobbling = ListeningOption.entries.filter {
                        it in value.flags && it != ListeningOption.Mix && it != ListeningOption.Year
                    }
                    if (scrobbling.isNotEmpty() || value.customScrobbling != null || ListeningOption.Year in value.flags) {
                        ListeningCard {
                            Text("Scrobbling", Modifier.semantics { heading() }, color = lime,
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            value.customScrobbling?.let { active ->
                                Text(if (active) "DN forwards plays to custom scrobble servers." else "No custom scrobble servers are active.",
                                    color = muted, style = MaterialTheme.typography.bodySmall)
                                WebDetail(session.scrobbleServersPage, "Manage scrobble servers in DN", false)
                            }
                            for (option in scrobbling + listOf(ListeningOption.Year)) {
                                val enabled = value.flags[option] ?: continue
                                fun toggle(on: Boolean) { draft = value.copy(flags = value.flags + (option to on)) }
                                Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = ::toggle)
                                    .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text(option.title, Modifier.weight(1f).padding(end = 10.dp), color = lettering)
                                    ListeningSwitch(enabled, onCheckedChange = null)
                                }
                            }
                        }
                    }
                    if (ListeningOption.Mix in value.flags) {
                        val mixEnabled = value.flags.getValue(ListeningOption.Mix)
                        ListeningCard {
                            Text("Personal mix", Modifier.semantics { heading() }, color = lime,
                                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Row(Modifier.fillMaxWidth().toggleable(mixEnabled, role = Role.Switch, onValueChange = { on ->
                                draft = value.copy(flags = value.flags + (ListeningOption.Mix to on))
                            }).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(ListeningOption.Mix.title, Modifier.weight(1f).padding(end = 10.dp), color = lettering)
                                ListeningSwitch(mixEnabled, onCheckedChange = null)
                            }
                            if (value.approval != null) {
                                Text("Current approval · " + value.approval, color = muted, style = MaterialTheme.typography.bodySmall)
                            }
                            Text("Refresh uses your connected ListenBrainz account.", color = muted, style = MaterialTheme.typography.bodySmall)
                            SecondaryButton(onClick = ::refreshMix, enabled = !refreshing) {
                                Text("Refresh personal mix")
                            }
                            if (mixStatus.isNotEmpty()) Text(mixStatus, color = muted, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                } else {
                    if (value.visibility != null) {
                        Text("Now Playing visibility", style = MaterialTheme.typography.titleMedium)
                        for (option in PlayVisibility.entries) {
                            val selected = option == value.visibility
                            Key((if (selected) "✓ " else "") + option.title, selected) { draft = value.copy(visibility = option) }
                        }
                    }
                    value.source?.let { source ->
                        Text("Discovery listening source", style = MaterialTheme.typography.titleMedium)
                        for (item in DiscoverySource.entries)
                            Key((if (source == item) "✓ " else "") + item.title, source == item) {
                                draft = value.copy(source = item)
                            }
                    }
                    val scrobbling = ListeningOption.entries.filter {
                        it in value.flags && it != ListeningOption.Mix && it != ListeningOption.Year
                    }
                    if (scrobbling.isNotEmpty() || value.customScrobbling != null) {
                        HorizontalDivider()
                        Text("Scrobbling", style = MaterialTheme.typography.titleMedium)
                    }
                    value.customScrobbling?.let { active ->
                        Text(if (active) "DN forwards plays to custom scrobble servers." else "No custom scrobble servers are active.",
                            color = muted)
                        WebDetail(session.scrobbleServersPage, "Manage scrobble servers in DN", true)
                    }
                    for (option in scrobbling + listOf(ListeningOption.Year, ListeningOption.Mix)) {
                        if (option == ListeningOption.Mix && option in value.flags) {
                            HorizontalDivider()
                            Text("Personal mix", style = MaterialTheme.typography.titleMedium)
                        }
                        val enabled = value.flags[option] ?: continue
                        fun toggle(on: Boolean) { draft = value.copy(flags = value.flags + (option to on)) }
                        Key(option.title + if (enabled) " · On" else " · Off", enabled) { toggle(!enabled) }
                        if (option == ListeningOption.Mix && value.approval != null)
                            Text("Current approval · " + value.approval, color = muted)
                    }
                    if (ListeningOption.Mix in value.flags) {
                        Text("Refresh uses your connected ListenBrainz account.", color = muted)
                        Key("Refresh personal mix") { refreshMix() }
                        if (mixStatus.isNotEmpty()) Text(mixStatus, color = muted)
                    }
                }
                LibraryRatingSharingSection(session, television, expired)
            }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("Automatically request your personal mix?") },
        text = { Text("DroppedNeedle can request music from your personal mix on your behalf. Your server may require approval.") },
        confirmButton = { Key("Enable and save") { confirm = false; request(true) } },
        dismissButton = { Key("Cancel") { confirm = false } })
}

@Composable
private fun ListeningCard(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .phonePanel(panel, shape)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f), shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

@Composable
private fun LibraryRatingSharingSection(session: DroppedNeedle.Session, television: Boolean, expired: () -> Unit) {
    if (session.libraryAccess == null || session.offlineOnly) return
    if (television) {
        HorizontalDivider()
        Text("Library ratings", style = MaterialTheme.typography.titleMedium)
        Text("Share one star rating across verified copies of the same recording.", color = muted)
        RatingSharing(session, expired)
    } else {
        ListeningCard {
            Text("Library ratings", Modifier.semantics { heading() }, color = lime,
                style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Share one star rating across verified copies of the same recording.", color = muted,
                style = MaterialTheme.typography.bodySmall)
            RatingSharing(session, expired)
        }
    }
}
