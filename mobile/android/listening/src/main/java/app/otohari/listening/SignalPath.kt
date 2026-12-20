package app.otohari.listening

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.runtime.*
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.StreamInfo
import app.otohari.playback.playbackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Pull file metadata only when requested. Never attach the current decoder to another song. */
@Composable
internal fun SignalPath(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, current: Boolean, phoneMenu: Boolean = false) {
    var expanded by remember(track.id) { mutableStateOf(false) }
    val title = if (current) "Signal path" else "Audio quality"
    MenuAction(!phoneMenu, R.drawable.oh_audio_lines, if (expanded) "Hide " + title.lowercase() else title, expanded) { expanded = !expanded }
    if (expanded) SignalDetails(session, player, track, current)
}

@Composable
internal fun QualityBadge(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, active: Boolean, television: Boolean) {
    SignalShortcut(session, player, track, television) { open, show ->
        var focused by remember { mutableStateOf(false) }
        val stream = currentStream(player, track, active && !open)
        Box(Modifier.fillMaxSize().onFocusChanged { focused = it.isFocused }
            .clickable(onClickLabel = "Signal path", role = Role.Button, onClick = show),
            contentAlignment = Alignment.Center) {
            Text(stream?.format?.ifBlank { null } ?: "Audio quality", color = if (focused) lime else muted,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun SignalShortcut(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, television: Boolean,
                            button: @Composable (open: Boolean, show: () -> Unit) -> Unit) {
    val occurrence by player.occurrence.collectAsState()
    var open by remember(occurrence) { mutableStateOf(false) }
    button(open) { open = true }
    if (!open) return
    ReportDialog("Signal path", { open = false }, television) {
        Text(track.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        SignalDetails(session, player, track, current = true)
    }
}

@Composable
private fun ReportDialog(title: String, close: () -> Unit, television: Boolean, content: @Composable ColumnScope.() -> Unit) {
    val focus = remember { FocusRequester() }
    val scroll = rememberScrollState()
    AlertDialog(onDismissRequest = close, title = { Text(title) },
        text = { Column(Modifier.verticalScroll(scroll), content = content) },
        confirmButton = {
            // The report is read-only. Allow a remote to scroll it without losing Close.
            // The dialog can start in touch mode even when the TV remote opened it.
            val target = if (television) Modifier.focusProperties { canFocus = true } else Modifier
            Box(target.focusRequester(focus).onPreviewKeyEvent {
                val direction = when (it.key) {
                    Key.DirectionDown -> 1
                    Key.DirectionUp -> -1
                    else -> return@onPreviewKeyEvent false
                }
                if (it.type == KeyEventType.KeyDown) scroll.dispatchRawDelta(direction * scroll.viewportSize * .7f)
                true
            }) { Key("Close", click = close) }
            LaunchedEffect(Unit) { withFrameNanos { }; focus.requestFocus() }
        })
}

@Composable
private fun currentStream(player: LibraryPlayer, track: Track, active: Boolean): StreamInfo? {
    val token by player.occurrence.collectAsState()
    val route = player.speakers?.state?.collectAsState()?.value?.generation
    var stream by remember(player, track.id, token, route) { mutableStateOf(player.streamInfo.takeIf { player.current?.id == track.id }) }
    LaunchedEffect(player, track.id, token, active, route) {
        while (active) {
            stream = player.streamInfo.takeIf { player.current?.id == track.id }
            delay(1000)
        }
    }
    return stream
}

@Composable
private fun DeliveryDetails(stream: StreamInfo) {
    stream.delivery?.let { delivery ->
        Text("Stream profile · " + delivery.profile, color = muted)
        Text("Requested quality · " + delivery.requested, color = muted)
        delivery.response?.let { Text("DN response · " + it, color = muted) }
    }
}

@Composable
private fun SignalDetails(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, current: Boolean) {
    val offline by player.preferences.offlineOnly.collectAsState()
    var source by remember(session, track, offline) { mutableStateOf("Checking library…") }
    LaunchedEffect(session, track, offline) {
        val remote = try { session.libraryAudio(track) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { null }
        // The decoder may be playing a transcode. Only library tags describe the original file.
        source = remote ?: run {
            val saved = player.downloads?.downloaded(listOf(track.id))?.firstOrNull()
            TrackReport(track, saved).codec?.let { "$it · Local metadata" } ?: "Unavailable"
        }
    }
    Heading("Library file")
    Text(source, color = muted)
    if (!current) return
    val speaker = player.speakers?.state?.collectAsState()?.value?.destination
    if (speaker != null) {
        Heading("Network speaker")
        Text(speaker)
        currentStream(player, track, true)?.let { stream ->
            Text(stream.source, color = muted)
            DeliveryDetails(stream)
            Text("Sent to receiver · " + stream.format, color = muted)
        }
        Text("The receiver decodes the audio. Its output format is unavailable.", color = muted)
        return
    }
    val eq by player.preferences.equalizer.collectAsState()
    val stream = currentStream(player, track, true)
    Heading(stream?.source ?: "Playback")
    Text(stream?.format?.takeIf { it.isNotBlank() } ?: "Format unavailable", color = muted)
    if (stream != null) DeliveryDetails(stream)
    val speed by player.preferences.speed.collectAsState()
    val settings = eq.effective
    Heading("Audio processing")
    Text("Playback speed · " + speedLabel(speed), color = muted)
    Text("Equalizer · " + if (settings.enabled) "On" else "Off", color = muted)
    Text("ReplayGain setting · " + settings.gain.name, color = muted)
    Heading(eq.output?.let { "Last detected · " + it.name } ?: "Audio output")
    Text(eq.output?.format?.takeIf { it.isNotBlank() } ?: "Output format unavailable", color = muted)
    Text("Android or your receiver may convert this signal again.", color = muted)
}

// Keep the selected file stable if playback advances while the listener reads.
@Composable
internal fun trackDetailsAction(session: DroppedNeedle.Session, player: LibraryPlayer, song: Track, television: Boolean): () -> Unit {
    var selected by remember(session) { mutableStateOf<Track?>(null) }
    selected?.let { track ->
        ReportDialog("Track details", { selected = null }, television) { TrackFacts(session, player, track, television) }
    }
    return { selected = song }
}

@Composable
private fun Fact(label: String, value: String?) {
    if (value == null) return
    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, Modifier.weight(0.43f), color = muted)
        Text(value, Modifier.weight(0.57f))
    }
}

@Composable
private fun TrackFacts(session: DroppedNeedle.Session, player: LibraryPlayer, track: Track, television: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val storage = player.downloads?.status?.collectAsState()?.value
    val saved = remember(storage?.songs, track.id) { storage?.songs?.find { it.track.id == track.id } }
    val offline by player.preferences.offlineOnly.collectAsState()
    var loaded by remember(session, track, saved, offline) { mutableStateOf<TrackReport?>(null) }
    var checking by remember(session, track, saved, offline) { mutableStateOf(!session.offlineOnly) }
    var canCurate by remember(session, track, offline) { mutableStateOf(false) }
    var confirmRemove by remember(track.id) { mutableStateOf(false) }
    var removing by remember(track.id) { mutableStateOf(false) }
    var removedReceipt by remember(track.id) { mutableStateOf<RemovalReceipt?>(null) }
    var removalMessage by remember(track.id) { mutableStateOf("") }
    LaunchedEffect(session, track, saved, offline) {
        if (!session.offlineOnly) {
            loaded = try { session.trackReport(track, saved?.track) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { null }
            if (!television) {
                canCurate = try { session.libraryPermissions().canCurate }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { false }
            }
        }
        checking = false
    }
    val info = loaded ?: remember(track, saved) { TrackReport(track, saved?.track) }
    val occurrence by player.occurrence.collectAsState()
    val current = remember(player, occurrence, track.id) { player.current?.id == track.id }
    val stream = if (current) currentStream(player, track, true) else null
    Text(track.title, style = androidx.compose.material3.MaterialTheme.typography.titleLarge)
    if (loaded == null) Text(when {
        checking -> "Checking library…"
        session.offlineOnly -> "Offline · Showing details on this device"
        else -> "Library details unavailable · Showing details on this device"
    }, color = muted)
    Fact("Artist", info.artist)
    Fact("Album", info.album)
    Fact("Album artist", info.albumArtist)
    Fact("Genre", info.genre)
    val plays by produceState<Long?>(null, session, track.id, offline) {
        value = try { session.serverPlays(track) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { null }
    }
    Fact("Server plays", plays?.toString())
    Fact("Year", info.year?.toString())
    Fact("Disc", info.disc?.toString())
    Fact("Track", info.number?.toString())
    Fact("Added to library", info.added?.let {
        java.text.DateFormat.getDateInstance().format(java.util.Date((it * 1000).toLong()))
    })
    Spacer(Modifier.height(12.dp))
    Heading("Library file")
    Fact("Media provider", "DroppedNeedle")
    val duration = info.duration?.let { (it * 1000).toLong() } ?: player.duration.takeIf { current && it > 0 }
    Fact("Duration", duration?.let { TimelineOptions(showElapsed = false).stamp(0, it) })
    Fact("Codec or container", info.codec)
    Fact("Bitrate", info.bitrate?.let { "$it kbps" })
    Fact("Sample rate", info.sampleRate?.let { "$it Hz" })
    Fact("Bit depth", info.depth?.let { "$it-bit" })
    Fact("Channels", info.channels?.toString())
    Fact("File size", info.bytes?.let { android.text.format.Formatter.formatFileSize(context, it) })
    if (storage?.ready == true) {
        Fact("Offline copy", saved?.playbackSource ?: "Not saved")
        Fact("Size on device", saved?.let { android.text.format.Formatter.formatFileSize(context, it.bytes) })
    }
    if (stream != null) {
        Spacer(Modifier.height(12.dp))
        Heading("Current playback")
        SignalShortcut(session, player, track, television) { _, show ->
            Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Open signal path", onClick = show)
                .padding(vertical = 8.dp)) {
                Fact(stream.source, stream.format.ifBlank { "Format unavailable" })
                Text("Signal path", color = lime)
            }
        }
    }
    if (!television && !session.offlineOnly && canCurate) {
        Spacer(Modifier.height(14.dp))
        Heading("Library file management")
        if (removalMessage.isNotEmpty()) Text(removalMessage, color = lime)
        val receipt = removedReceipt
        if (receipt == null) {
            Key(if (removing) "Removing…" else "Remove file from DN library…") {
                if (!removing) confirmRemove = true
            }
        } else if (receipt.removalId != null) {
            Key(if (removing) "Restoring…" else "Put back") {
                if (removing) return@Key
                removing = true
                scope.launch {
                    try {
                        removalMessage = try {
                            val msg = session.putBackRemoval(receipt)
                            removedReceipt = null
                            msg
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { "Couldn’t restore file from recycle bin. Check DroppedNeedle." }
                    } finally { removing = false }
                }
            }
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { if (!removing) confirmRemove = false },
            title = { Text("Remove file from DN library?") },
            text = {
                Text(
                    "Moves “${track.title}” (${info.codec ?: track.format ?: "audio"}) to DroppedNeedle’s recycle bin for everyone on this server. " +
                        "This is separate from offline downloads on this device, and you can put the file back right after or from DroppedNeedle."
                )
            },
            dismissButton = { Key("Cancel") { confirmRemove = false } },
            confirmButton = {
                Key("Move to recycle bin") {
                    if (removing) return@Key
                    confirmRemove = false
                    removing = true
                    removalMessage = ""
                    scope.launch {
                        try {
                            val receipt = try { session.removeLibraryTrack(track) }
                                catch (e: CancellationException) { throw e }
                                catch (_: Exception) { null }
                            if (receipt != null) {
                                removedReceipt = receipt
                                removalMessage = receipt.message
                            } else {
                                removalMessage = "Couldn’t remove file (it may have changed on DroppedNeedle). Reopen to check."
                            }
                        } finally { removing = false }
                    }
                }
            },
        )
    }
}
