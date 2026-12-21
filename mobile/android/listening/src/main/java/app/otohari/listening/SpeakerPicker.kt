package app.otohari.listening

import android.view.KeyEvent
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import app.otohari.core.InterfaceLabel
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.SpeakerState
import app.otohari.playback.SpeakerRoom
import app.otohari.playback.SpeakerRooms
import app.otohari.playback.SpeakerRoute
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal fun LibraryPlayer.speakerKey(event: KeyEvent): Boolean {
    if (speakers?.connected != true || preview.status.value != null ||
        !player.isCommandAvailable(Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS)) return false
    val up = when (event.keyCode) {
        KeyEvent.KEYCODE_VOLUME_UP -> true
        KeyEvent.KEYCODE_VOLUME_DOWN -> false
        else -> return false
    }
    if (event.action == KeyEvent.ACTION_DOWN) {
        if (up) player.increaseDeviceVolume(0) else player.decreaseDeviceVolume(0)
    }
    return true
}

private fun androidOutput(context: android.content.Context) = android.os.Build.VERSION.SDK_INT >= 34 && runCatching {
    android.media.MediaRouter2.getInstance(context).showSystemOutputSwitcher()
}.getOrDefault(false)

@Composable
internal fun SpeakerButton(library: LibraryPlayer, compact: Boolean = false) {
    SpeakerEntry(library) { state, show ->
        val active = state?.destination
        if (compact) TransportKey(active?.let { "Playing on $it" } ?: "Audio output",
            Transport.Cast, active = active != null, click = show)
        else Key(active?.let { "Playing on $it" } ?: "Audio output", active != null, show)
    }
}

@Composable
private fun SpeakerEntry(library: LibraryPlayer, content: @Composable (SpeakerState?, () -> Unit) -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val television = LocalTelevision.current
    val route = library.speakers
    val state = route?.state?.collectAsState()?.value
    val offline by library.preferences.offlineOnly.collectAsState()
    var open by remember(library) { mutableStateOf(false) }
    fun show() {
        if (route == null && androidOutput(context)) return
        open = true
        if (!television && route != null && activity != null && !offline && !route.connected)
            route.scan(activity)
    }
    content(state, ::show)
    if (open) SpeakerDialog(library) { open = false }
}

// The equalizer retains the previous calibration while playback is stopped.
// Never present that cached route (or a connected but unused device) as active.
private data class LocalOutputInfo(val name: String, val detail: String?)

@Composable
private fun localOutputInfo(library: LibraryPlayer): LocalOutputInfo {
    val player = library.player
    var playing by remember(player) { mutableStateOf(player.isPlaying) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val eq by library.preferences.equalizer.collectAsState()
    if (!playing) return LocalOutputInfo("No active output", "Play a song to see the current audio device.")
    val output = eq.output
    val name = output?.name?.takeUnless { it.isBlank() || it == "Audio output" }
    return LocalOutputInfo(name ?: "Output unavailable", output?.format?.takeIf { it.isNotBlank() })
}

@Composable
internal fun PhoneOutputSettings(library: LibraryPlayer) {
    val language = LocalLanguage.current.active
    SpeakerEntry(library) { state, show ->
        val remote = state?.destination
        val output = if (remote == null) localOutputInfo(library) else LocalOutputInfo(remote, null)
        StoragePanel {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Icon(painterResource(if (remote != null) R.drawable.oh_volume_2 else R.drawable.oh_audio_lines),
                    null, Modifier.size(24.dp), tint = lime)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Current output", style = MaterialTheme.typography.labelLarge, color = muted)
                    Text(output.name, style = MaterialTheme.typography.titleMedium, color = lettering)
                    output.detail?.let { Text(it, color = muted, style = MaterialTheme.typography.bodySmall) }
                }
            }
            SecondaryButton(onClick = show, modifier = Modifier.fillMaxWidth()) {
                TransportGlyph(Transport.Cast, lettering, Modifier.size(20.dp), false)
                Spacer(Modifier.width(8.dp))
                Text(if (remote == null) "Change output" else "Manage speaker")
            }
        }
        StoragePanel {
            if (state?.destination != null) {
                Text(language[InterfaceLabel.Speaker], style = MaterialTheme.typography.titleMedium)
                SpeakerVolumeControls(library, library.speakers, state)
                Text("Speed, equalizer, ReplayGain and fades apply to local playback only.",
                    color = muted, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(language[InterfaceLabel.Volume], style = MaterialTheme.typography.titleMedium)
                PlayerVolume(library, false)
                Text("Adjusts OtoHari only. Use the volume buttons for Android media volume.",
                    color = muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

// Launching from the media card shows controls only. Discovery requires a listener action.
@Composable
internal fun SpeakerDialog(library: LibraryPlayer, close: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val television = LocalTelevision.current
    val route = library.speakers
    val state = route?.state?.collectAsState()?.value
    val offline by library.preferences.offlineOnly.collectAsState()
    val active = state?.destination
    fun system() = androidOutput(context)
    var rooms by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    fun back() {
        if (rooms) rooms = false else close()
    }
    DisposableEffect(route, activity) {
        val lifecycle = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) close()
        }
        lifecycle?.addObserver(observer)
        onDispose {
            lifecycle?.removeObserver(observer)
            route?.dismiss()
        }
    }
    if (!television) {
        val output = localOutputInfo(library)
        SpeakerPhoneSheet(library, route, state, activity, offline, output.name, output.detail,
            android.os.Build.VERSION.SDK_INT >= 34 && route != null, ::system, close)
        return
    }
    val eq by library.preferences.equalizer.collectAsState()
    AlertDialog(onDismissRequest = ::back,
        modifier = Modifier.onPreviewKeyEvent { library.speakerKey(it.nativeKeyEvent) },
        title = { Text(if (rooms) "Sonos rooms" else "Audio output") },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                when {
                    rooms && route != null && !offline -> RoomSettings(route)
                    state?.connecting == true -> {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Connecting to speaker…")
                    }
                    active != null -> {
                        Heading(active)
                        PlayerVolume(library, false)
                        if (state.volume != null) Key(if (state.muted) "Unmute" else "Mute") {
                            if (route.connected && route.state.value.generation == state.generation)
                                library.player.setDeviceMuted(!state.muted, 0)
                        }
                        Text("Stopping the cast leaves playback paused here.", color = muted)
                        if (route.sonos) Key("Sonos rooms") { rooms = true }
                        Key("Stop casting") { route.disconnect() }
                    }
                    state?.confirmGroup != null -> {
                        Text("Play on the whole Sonos group led by " + state.confirmGroup + "?")
                        Key("Play on group") { route.confirm() }
                    }
                    else -> {
                        Heading(eq.output?.name ?: "This device")
                        eq.output?.format?.takeIf { it.isNotBlank() }?.let { Text(it, color = muted) }
                        if (android.os.Build.VERSION.SDK_INT >= 34 && route != null)
                            Key("System audio devices") { if (system()) close() }
                        else Text("Use system media controls for Bluetooth and local outputs.", color = muted)
                        if (route != null && state != null && activity != null && !offline) {
                            HorizontalDivider()
                            Heading("Network speakers")
                            Text("Only select a trusted speaker on your network. Audio travels over the local network without encryption.", color = muted)
                            if (state.scanning) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                                Text("Looking for speakers…")
                            } else Key("Find speakers") { route.scan(activity) }
                            val visible = state.choices.filter { row -> state.hidden.none { it.key == row.key } }
                            for (choice in visible) {
                                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Box(Modifier.weight(1f)) {
                                        Key(choice.name + " · " + choice.kind) { route.select(activity, choice.key) }
                                    }
                                    TextButton({ route.hidden(choice, true) }) { Text("Hide") }
                                }
                            }
                            if (!state.scanning && visible.any { it.kind == "Sonos" })
                                Key("Sonos rooms") { rooms = true }
                            if (state.hidden.isNotEmpty()) {
                                Key("Hidden speakers (" + state.hidden.size + ")", hidden) { hidden = !hidden }
                                if (hidden) for (choice in state.hidden)
                                    Key("Show " + choice.name + " · " + choice.kind) { route.hidden(choice, false) }
                            }
                            state.message?.let { Text(it) }
                        }
                    }
                }
            }
        },
        confirmButton = { Key(if (rooms) "Back" else if (state?.connecting == true || state?.confirmGroup != null) "Cancel" else "Close", click = ::back) })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SpeakerPhoneSheet(
    library: LibraryPlayer, route: SpeakerRoute?, state: app.otohari.playback.SpeakerState?,
    activity: android.app.Activity?, offline: Boolean, outputName: String, outputFormat: String?,
    systemAvailable: Boolean, showSystem: () -> Boolean, close: () -> Unit
) {
    var rooms by remember { mutableStateOf(false) }
    var hidden by remember { mutableStateOf(false) }
    val player = library.player
    var hasTrack by remember(player) { mutableStateOf(library.current != null) }
    var playing by remember(player) { mutableStateOf(player.playWhenReady && player.playbackState != Player.STATE_ENDED) }
    DisposableEffect(player, library) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                hasTrack = library.current != null
                playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    fun back() { if (rooms) rooms = false else close() }
    val scroll = key(rooms) { rememberScrollState() }
    ModalBottomSheet(onDismissRequest = ::back, containerColor = panel, contentColor = lettering,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        dragHandle = { BottomSheetDefaults.DragHandle(width = 36.dp, height = 4.dp, color = muted) },
        modifier = Modifier.onPreviewKeyEvent { library.speakerKey(it.nativeKeyEvent) }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                if (rooms) AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = ::back)
                Text(if (rooms) "Sonos rooms" else "Audio output", Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                AlbumIcon("Close", R.drawable.oh_x, raised = false, click = close)
            }
            Column(Modifier.weight(1f, fill = false).fillMaxWidth().verticalScroll(scroll),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (rooms && route != null && !offline) {
                    RoomSettings(route)
                } else {
                    Text("Current output", Modifier.padding(top = 14.dp), color = muted,
                        style = MaterialTheme.typography.labelLarge)
                    Surface(color = phoneRaised, shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Icon(androidx.compose.ui.res.painterResource(
                                    if (state?.destination != null) R.drawable.oh_volume_2 else R.drawable.oh_smartphone),
                                    null, Modifier.size(22.dp), tint = lime)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(state?.destination ?: outputName, style = MaterialTheme.typography.titleMedium,
                                        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, maxLines = 2,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                    Text(if (state?.destination != null) {
                                        if (!hasTrack) "Connected" else if (playing) "Playing" else "Paused"
                                    } else outputFormat ?: "Device audio",
                                        color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 2)
                                }
                            }
                            if (state?.destination != null) {
                                if (hasTrack) TextButton(onClick = library::toggle,
                                    modifier = Modifier.heightIn(min = 48.dp), enabled = !state.connecting) {
                                    Text(if (playing) "Pause" else "Play")
                                } else Text("Choose a song to play.", Modifier.padding(top = 8.dp), color = muted,
                                    style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.height(6.dp))
                                SpeakerVolumeControls(library, route, state)
                            }
                        }
                    }
                    state?.message?.let { message ->
                        Text(message, color = warning, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (state?.connecting == true) {
                        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                        Text(state.connectingName?.let { "Connecting to $it…" } ?: "Connecting to speaker…",
                            style = MaterialTheme.typography.bodyMedium)
                    }
                    if (state?.confirmGroup != null && route != null) {
                        Text("Play on the whole Sonos group led by " + state.confirmGroup + "?",
                            Modifier.padding(top = 8.dp))
                        PrimaryButton(onClick = route::confirm) { Text("Play on group") }
                    }
                    if (state?.destination != null && route != null) {
                        if (route.sonos) TextButton(onClick = { rooms = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Sonos rooms")
                        }
                        Text("Stopping the cast leaves playback paused here.", color = muted,
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = route::disconnect, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Stop casting", color = warning)
                        }
                    } else {
                        if (systemAvailable) TextButton(onClick = { if (showSystem()) close() },
                            modifier = Modifier.heightIn(min = 48.dp)) { Text("System audio devices") }
                        else Text("Use system media controls for Bluetooth and local outputs.", color = muted,
                            style = MaterialTheme.typography.bodySmall)
                        HorizontalDivider(Modifier.padding(top = 6.dp), color = muted.copy(alpha = .3f))
                        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Text("Available devices", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                            if (route != null && state != null && activity != null && !offline && !state.connecting)
                                AlbumIcon("Find speakers", R.drawable.oh_refresh_cw, raised = false,
                                    click = { route.scan(activity) })
                        }
                        when {
                            offline -> Text("Turn off offline mode to find network speakers.", color = muted)
                            route == null || activity == null || state == null -> Text("Network speakers are unavailable.", color = muted)
                            else -> {
                                Text("Choose a trusted speaker. Audio travels over your local network without encryption.",
                                    color = muted, style = MaterialTheme.typography.bodySmall)
                                if (state.scanning) {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                    Text("Looking for speakers…", color = muted)
                                }
                                val visible = state.choices.filter { row -> state.hidden.none { it.key == row.key } }
                                if (!state.scanning && visible.isEmpty() && state.hidden.isEmpty() && state.message == null)
                                    Text("No speakers found. Tap Find speakers to try again.", color = muted)
                                visible.forEach { choice ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        TextButton(onClick = { route.select(activity, choice.key) },
                                            enabled = !state.connecting && state.confirmGroup == null,
                                            modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                            colors = ButtonDefaults.textButtonColors(contentColor = lettering)) {
                                            Icon(androidx.compose.ui.res.painterResource(R.drawable.oh_volume_2), null,
                                                Modifier.size(20.dp), tint = lime)
                                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                                Text(choice.name, style = MaterialTheme.typography.bodyLarge,
                                                    maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                                Text(choice.kind, color = muted, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                        TextButton(onClick = { route.hidden(choice, true) }, enabled = !state.connecting,
                                            modifier = Modifier.heightIn(min = 48.dp)) { Text("Hide") }
                                    }
                                }
                                if (!state.scanning && visible.any { it.kind == "Sonos" })
                                    TextButton(onClick = { rooms = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                                        Text("Sonos rooms")
                                    }
                                if (state.hidden.isNotEmpty()) {
                                    TextButton(onClick = { hidden = !hidden }, modifier = Modifier.heightIn(min = 48.dp)
                                        .semantics { stateDescription = if (hidden) "Expanded" else "Collapsed" }) {
                                        Text("Hidden speakers (" + state.hidden.size + ")")
                                    }
                                    if (hidden) state.hidden.forEach { choice ->
                                        TextButton(onClick = { route.hidden(choice, false) },
                                            enabled = !state.connecting, modifier = Modifier.heightIn(min = 48.dp)) {
                                            Text("Show " + choice.name + " · " + choice.kind)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SpeakerVolumeControls(library: LibraryPlayer, route: SpeakerRoute?, state: SpeakerState) {
    key(state.generation) {
        state.volume?.let { volume ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Slider(value = (volume / 100f).coerceIn(0f, 1f),
                    onValueChange = { library.setVolume((it * 100).roundToInt(), state.generation) },
                    modifier = Modifier.weight(1f).semantics {
                        contentDescription = "Speaker volume"
                        stateDescription = "$volume%"
                    })
                Text("$volume%", color = lime)
            }
        } ?: Text("Use the speaker’s volume controls.", color = muted)
        if (state.muted) Text("Muted", color = muted, style = MaterialTheme.typography.bodySmall)
        else if (state.volume == 0) Text("Volume is 0%", color = muted,
            style = MaterialTheme.typography.bodySmall)
        if (state.volume != null) TextButton(onClick = {
            if (route?.connected == true && route.state.value.generation == state.generation)
                library.player.setDeviceMuted(!state.muted, 0)
        }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(if (state.muted) "Unmute" else "Mute")
        }
    }
}

@Composable
private fun RoomSettings(route: SpeakerRoute) {
    val scope = rememberCoroutineScope()
    var controls by remember { mutableStateOf<SpeakerRooms?>(null) }
    var rows by remember { mutableStateOf(emptyList<SpeakerRoom>()) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var change by remember { mutableStateOf<Pair<SpeakerRoom, SpeakerRoom?>?>(null) }

    fun update(action: suspend (SpeakerRooms) -> Unit = {}) {
        if (busy) return
        busy = true
        message = ""
        scope.launch {
            try {
                val api = controls ?: route.roomControls().also { controls = it }
                action(api)
                rows = api.list()
                if (rows.isEmpty()) message = "No verified Sonos rooms found."
            } catch (e: CancellationException) { throw e }
              catch (_: Exception) {
                rows = emptyList()
                message = "Couldn’t verify the rooms. Refresh before trying again."
            } finally { busy = false }
        }
    }
    LaunchedEffect(route) { update() }
    if (busy) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    change?.let { (room, leader) ->
        Text(if (leader == null) "Remove " + room.name + " from its group?"
             else "Join " + room.name + " to " + leader.name + "?")
        Text("This can interrupt playback in the room.", color = muted)
        Key("Confirm") {
            change = null
            update { api ->
                api.group(room, leader)
                delay(500)
                message = "Group change sent. Refresh if the speaker is still updating."
            }
        }
        Key("Cancel") { change = null }
        return
    }
    if (message.isNotEmpty()) Text(message)
    Key("Refresh rooms") { update() }
    for (room in rows) key(room.key) {
        HorizontalDivider()
        Heading(room.name)
        Text(when {
            room.group == null -> "Coordinator unavailable"
            room.members == 1 -> "Standalone room"
            room.group == room.key -> "Group coordinator · " + room.members + " rooms"
            else -> "Grouped with " + room.groupName
        }, color = muted)
        room.volume?.let { initial ->
            var level by remember(initial) { mutableFloatStateOf(initial.toFloat()) }
            Text("Room volume · " + level.roundToInt() + "%")
            Slider(level, { level = it }, valueRange = 0f..100f, onValueChangeFinished = {
                val percent = level.roundToInt()
                if (percent != initial) update { it.volume(room, percent) }
            })
        }
        if (room.group != null && (room.group != room.key || room.members == 1)) {
            if (room.group != room.key) Key("Leave group") { change = room to null }
            for (target in rows) if (target.key != room.group && target.key != room.key && target.key in room.leaders)
                Key("Join " + target.name) { change = room to target }
        }
    }
}
