package app.otohari.listening

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import app.otohari.core.*
import app.otohari.playback.PlaybackPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

private typealias ReadTheme = suspend () -> ThemeCopy?

@Composable
internal fun ThemeLibrary(prefs: PlaybackPreferences, television: Boolean, cancelImport: () -> Unit,
                          onBrowse: (Boolean) -> Unit = {},
                          catalog: suspend () -> List<ReadTheme> = {
                              CommunityTheme.list().map { item -> suspend { item.preview() } }
                          }, builtIns: @Composable (List<ThemeCopy>) -> Unit) {
    val active by prefs.theme.collectAsState()
    var saved by remember(prefs) { mutableStateOf(prefs.themeCopies()) }
    var manage by remember { mutableStateOf(false) }
    var community by remember { mutableStateOf(false) }
    var remote by remember { mutableStateOf(emptyList<ThemeCopy>()) }
    var remaining by remember { mutableStateOf<List<ReadTheme>?>(null) }
    var request by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    var returning by remember { mutableStateOf<String?>(null) }
    var preview by remember { mutableStateOf<ThemeCopy?>(null) }
    var undo by remember { mutableStateOf<Pair<DeviceTheme, DeviceTheme>?>(null) }

    // Only the Community tab contacts the public gallery. Commit a page after it has finished.
    LaunchedEffect(community, request) {
        if (!community || !loading) return@LaunchedEffect
        try {
            val source = remaining ?: catalog()
            val page = source.take(10)
            val items = page.mapNotNull { read ->
                try { read() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            ensureActive()
            issue = when {
                source.isEmpty() -> "No community themes yet."
                items.size != page.size -> "Some themes couldn’t be loaded or verified."
                else -> ""
            }
            if (remaining != null) remote = remote + items
            else if (items.isNotEmpty() || source.isEmpty()) remote = items
            else if (remote.isNotEmpty()) return@LaunchedEffect // Keep the previous catalog together.
            remaining = source.drop(page.size)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { issue = "Community unavailable. Saved themes are on this device." }
        finally { if (isActive) loading = false }
    }

    fun browse(showCommunity: Boolean) {
        if (community == showCommunity) return
        cancelImport()
        notice = ""
        preview = null
        returning = null
        community = showCommunity
        onBrowse(community)
        loading = community && remaining == null
    }
    if (television) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Key("On device", !community) { browse(false) }
        Key("Community", community) { browse(true) }
    } else SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        listOf("On device", "Community").forEachIndexed { index, label ->
            SegmentedButton(selected = community == (index == 1),
                shape = SegmentedButtonDefaults.itemShape(index, 2),
                colors = phoneSegmentColors(),
                onClick = { browse(index == 1) }) { Text(label) }
        }
    }
    LaunchedEffect(active) { if (undo?.second != active) undo = null }
    undo?.takeIf { it.second == active }?.let { previous ->
        LibraryOption("Undo theme change", television) { cancelImport(); prefs.selectTheme(previous.first); undo = null }
    }
    if (notice.isNotEmpty()) Text(notice, color = muted)
    if (!community) {
        builtIns(saved)
        if (active.custom != null && saved.none { it.theme == active }) {
            LibraryOption("Save theme copy", television) {
                val copy = ThemeCopy.local(active)
                if (copy != null && prefs.saveThemeCopy(copy)) {
                    saved = prefs.themeCopies()
                    notice = "Theme saved on this device."
                } else notice = "Couldn’t save this theme. Check available space."
            }
        }
        if (saved.isNotEmpty()) {
            if (television) Text("Saved themes", style = MaterialTheme.typography.titleMedium)
            else TextButton(onClick = { manage = !manage }) {
                Text("Manage saved themes")
                Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_chevron_down),
                    if (manage) "Collapse" else "Expand", Modifier.size(18.dp).rotate(if (manage) 180f else 0f))
            }
        }
    } else {
        fun refresh() { remaining = null; loading = true; request++ }
        if (!television) {
            val uri = androidx.compose.ui.platform.LocalUriHandler.current
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(modifier = Modifier.weight(1f, fill = false), onClick = {
                    try { uri.openUri("https://phillip9933.github.io/OtoHari-Community/") }
                    catch (_: IllegalArgumentException) { issue = "No browser available." }
                }) {
                    Text("Open OtoHari Community", Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(6.dp))
                    Icon(painterResource(R.drawable.oh_external_link), null, Modifier.size(18.dp))
                }
                TextButton(onClick = ::refresh, enabled = !loading, modifier = Modifier.widthIn(max = 128.dp)) {
                    Icon(painterResource(R.drawable.oh_refresh_cw), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Refresh")
                }
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (issue.isNotEmpty()) Text(issue, color = muted)
        if (television && !loading) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!remaining.isNullOrEmpty()) Key("Load more") { loading = true; request++ }
            Key("Refresh", click = ::refresh)
        }
    }
    preview?.let { item ->
        val local = saved.find { it.id == item.id }
        var removing by remember(item) { mutableStateOf(false) }
        var error by remember(item) { mutableStateOf("") }
        ThemeReview(television, { preview = null }) {
            Text(item.name, style = MaterialTheme.typography.titleLarge)
            Text(item.credit, color = muted)
            ThemeScene(if (LocalTelevision.current) item.theme.resolve(false) else item.theme.phonePalette(false), item.theme.custom)
            if (error.isNotEmpty()) Text(error, color = warning)
            when {
                removing -> {
                    Text("Remove the saved copy? Your current theme will stay the same.")
                    if (television) EntryKey("Cancel", true) { removing = false }
                    else TextButton(onClick = { removing = false }, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
                    ThemeCommand("Remove copy", television, destructive = true) {
                        if (prefs.removeThemeCopy(item.id)) {
                            val index = saved.indexOf(local)
                            saved = prefs.themeCopies()
                            returning = saved.getOrNull(minOf(index, saved.lastIndex))?.id
                            preview = null
                        } else error = "Couldn’t remove this copy."
                    }
                }
                local == null -> ThemeCommand("Download", television) {
                    if (prefs.saveThemeCopy(item)) {
                        saved = prefs.themeCopies()
                        error = ""
                    }
                    else error = "Couldn’t save this theme. Check available space."
                }
                local.theme != item.theme -> Text("This version differs from your saved copy. Open it from On device.")
                else -> {
                    if (active != item.theme) ThemeCommand("Apply theme", television) {
                        undo = active to item.theme
                        prefs.selectTheme(item.theme)
                        preview = null
                    } else Text("Current theme")
                    if (!community) LibraryOption("Remove from device", television, destructive = true) { removing = true; error = "" }
                }
            }
            if (television) EntryKey("Close", !removing && local != null && (local.theme != item.theme || active == item.theme)) { preview = null }
            else if (!removing) TextButton(onClick = { preview = null }, modifier = Modifier.fillMaxWidth()) { Text("Close") }
        }
        if (television) return
    }
    val choices = if (community) remote else if (television || manage) saved else emptyList()
    for (pair in choices.chunked(2)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (item in pair) key(item.id) {
                val checked = item.theme == active
                var focus by remember { mutableStateOf(false) }
                val focusTarget = remember { androidx.compose.ui.focus.FocusRequester() }
                if (television && returning == item.id) LaunchedEffect(item.id) {
                    withFrameNanos { }
                    focusTarget.requestFocus()
                    returning = null
                }
                Surface(onClick = {
                    cancelImport()
                    notice = ""
                    if (television) returning = item.id
                    preview = item
                }, modifier = Modifier.focusRequester(focusTarget).weight(1f).onFocusChanged { focus = it.isFocused }.semantics { selected = checked },
                    border = if (television || focus) null else BorderStroke(if (checked) 2.dp else 1.dp,
                        if (checked) lime else MaterialTheme.colorScheme.outlineVariant),
                    shape = RoundedCornerShape(12.dp), color = if (focus) lime else panel,
                    contentColor = if (focus) ink else lettering) {
                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        ThemeScene(if (LocalTelevision.current) item.theme.resolve(false) else item.theme.phonePalette(false), item.theme.custom)
                        Text(item.name, style = MaterialTheme.typography.titleMedium)
                        Text(item.credit, style = MaterialTheme.typography.bodySmall)
                        if (checked) Text("Current theme")
                        else if (community && saved.any { it.id == item.id }) Text("Downloaded")
                    }
                }
            }
            if (pair.size == 1) Spacer(Modifier.weight(1f))
        }
    }
    if (!television && community && !loading && !remaining.isNullOrEmpty()) {
        SecondaryButton(onClick = { loading = true; request++ }, modifier = Modifier.fillMaxWidth()) {
            Text("Load more")
        }
    }
}

@Composable
private fun LibraryOption(label: String, television: Boolean, destructive: Boolean = false, action: () -> Unit) {
    if (television) Key(label, click = action)
    else TextButton(onClick = action, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(label, color = if (destructive) warning else lime)
    }
}

@Composable
private fun ThemeReview(television: Boolean, close: () -> Unit, content: @Composable () -> Unit) {
    if (television) {
        // Stay in the settings window so the TV remote never loses keyboard focus to a dialog.
        androidx.activity.compose.BackHandler(onBack = close)
        Surface(shape = RoundedCornerShape(20.dp), color = panel, contentColor = lettering) {
            Column(Modifier.widthIn(max = 540.dp).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    } else Dialog(onDismissRequest = close) {
        Surface(shape = RoundedCornerShape(20.dp), color = panel, contentColor = lettering) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
    }
}

@Composable
private fun ThemeCommand(label: String, television: Boolean, destructive: Boolean = false, action: () -> Unit) {
    if (television) EntryKey(label, !destructive, click = action)
    else PrimaryButton(onClick = action, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        colors = if (destructive) ButtonDefaults.buttonColors(warning, MaterialTheme.colorScheme.onError)
            else ButtonDefaults.buttonColors(actionFill, actionInk)) { Text(label) }
}
