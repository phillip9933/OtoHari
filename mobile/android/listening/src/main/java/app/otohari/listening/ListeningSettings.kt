package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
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
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
        when {
            busy -> LinearProgressIndicator(Modifier.fillMaxWidth())
            notice.isNotEmpty() -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(notice)
                Key("Reload") { request(false) }
                LibraryRatingSharingSection(session, expired)
            }
            value != null -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Changes apply to your DroppedNeedle account on all devices.", color = muted)
                if (value.visibility != null) {
                    Text("Now Playing visibility", style = MaterialTheme.typography.titleMedium)
                    if (!television) PhoneChoice("Now Playing visibility", PlayVisibility.entries,
                        checkNotNull(value.visibility), { it.title }) { draft = value.copy(visibility = it) }
                    else for (option in PlayVisibility.entries) {
                        val selected = option == value.visibility
                        Key((if (selected) "✓ " else "") + option.title, selected) { draft = value.copy(visibility = option) }
                    }
                }
                value.source?.let { source ->
                    Text("Discovery listening source", style = MaterialTheme.typography.titleMedium)
                    if (!television) PhoneChoice("Discovery listening source", DiscoverySource.entries,
                        source, { it.title }) { draft = value.copy(source = it) }
                    else for (item in DiscoverySource.entries)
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
                    WebDetail(session.scrobbleServersPage, "Manage scrobble servers in DN", television)
                }
                for (option in scrobbling + listOf(ListeningOption.Year, ListeningOption.Mix)) {
                    if (option == ListeningOption.Mix && option in value.flags) {
                        HorizontalDivider()
                        Text("Personal mix", style = MaterialTheme.typography.titleMedium)
                    }
                    val enabled = value.flags[option] ?: continue
                    fun toggle(on: Boolean) { draft = value.copy(flags = value.flags + (option to on)) }
                    if (television) Key(option.title + if (enabled) " · On" else " · Off", enabled) { toggle(!enabled) }
                    else Row(Modifier.fillMaxWidth().toggleable(enabled, role = Role.Switch, onValueChange = ::toggle)
                            .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(option.title, Modifier.weight(1f).padding(end = 10.dp))
                        ListeningSwitch(enabled, onCheckedChange = null)
                    }
                    if (option == ListeningOption.Mix && value.approval != null)
                        Text("Current approval · " + value.approval, color = muted)
                }
                if (ListeningOption.Mix in value.flags) {
                    Text("Refresh uses your connected ListenBrainz account.", color = muted)
                    Key("Refresh personal mix") { refreshMix() }
                    if (mixStatus.isNotEmpty()) Text(mixStatus, color = muted)
                }
                LibraryRatingSharingSection(session, expired)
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
private fun LibraryRatingSharingSection(session: DroppedNeedle.Session, expired: () -> Unit) {
    if (session.libraryAccess == null || session.offlineOnly) return
    HorizontalDivider()
    Text("Library ratings", style = MaterialTheme.typography.titleMedium)
    Text("Share one star rating across verified copies of the same recording.", color = muted)
    RatingSharing(session, expired)
}
