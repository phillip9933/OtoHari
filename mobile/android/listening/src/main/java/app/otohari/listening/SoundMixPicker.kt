package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import kotlinx.coroutines.ensureActive
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.StationPhase
import app.otohari.playback.StationStatus
import kotlinx.coroutines.CancellationException

@Composable
internal fun SoundMixPicker(session: DroppedNeedle.Session, library: LibraryPlayer, track: Track,
                            expired: () -> Unit, standalone: Boolean = false, phoneMenu: Boolean = false, done: (Boolean) -> Unit) {
    val running by library.stationStatus.collectAsState()
    val activePattern = running?.station?.patternFor(track.id)
    var pattern by remember(track.id, standalone) {
        mutableStateOf(if (standalone) activePattern ?: SoundPattern.Close else null)
    }
    var retry by remember { mutableIntStateOf(0) }
    if (!standalone) MenuAction(!phoneMenu, R.drawable.oh_shuffle, if (pattern == null) "Sound mix" else "Close sound mix", pattern != null) {
        pattern = if (pattern == null) activePattern ?: SoundPattern.Close else null
    }
    val selected = pattern ?: return
    var tracks by remember(selected, track.id, retry) { mutableStateOf<List<Track>?>(null) }
    val origin = remember(library, selected, track.id, retry) { library.queueID.takeIf { library.current != null } }
    val following by library.listeningAlong.collectAsState()
    val offerAdd = origin != null && running == null && following == null
    val language = LocalLanguage.current.active
    var notice by remember(selected, track.id, retry) { mutableStateOf<String?>(null) }
    var failure by remember(selected, track.id, retry) { mutableStateOf("") }
    LaunchedEffect(selected, track.id, retry) {
        try {
            val songs = Station(selected, track).next(session, emptyList())
            ensureActive()
            tracks = songs
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (e: SoundUnavailable) { ensureActive(); failure = e.message.orEmpty() }
          catch (_: Exception) { ensureActive(); failure = "Couldn’t load sound matches." }
    }
    if (standalone) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(session, track, Modifier.size(60.dp), library.downloads)
            Column(Modifier.weight(1f)) {
                Text("Starting track", color = muted)
                Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(track.artist, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (phoneMenu) PhoneRadioMode(selected) { pattern = it }
    else {
        val initial = remember(track.id) { selected }
        val focus = remember { FocusRequester() }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (option in SoundPattern.entries) {
                Box(if (option == initial) Modifier.focusRequester(focus) else Modifier) {
                    Key(option.label, option == selected) { pattern = option }
                }
            }
        }
        if (standalone) LaunchedEffect(track.id) {
            withFrameNanos { }
            focus.requestFocus()
        }
    }
    Text(selected.hint, color = muted)
    if (running?.station?.pattern != null) Key("Stop adding songs", click = library::finishStation)
    val results = tracks
    when {
        failure.isNotBlank() || results?.isEmpty() == true -> {
            Text(failure.ifBlank { "No matches found. Check that DN has analyzed your library." })
            Key("Retry sound matches") { retry++ }
        }
        results == null -> Text("Finding matches…")
        else -> {
            fun start(index: Int) {
                library.startStation(Station(selected, track), listOf(track) + results, index)
                done(true)
            }
            fun addNext(limit: Int? = null) {
                val fresh = if (limit == null) unqueuedMixTracks(listOf(track) + results, library.queue)
                    else unqueuedMixTracks(results, library.queue, limit)
                notice = when {
                    origin == null || origin != library.manualQueueID -> language[InterfaceLabel.QueueUnavailable]
                    fresh.isEmpty() -> "These songs are already in the queue."
                    library.enqueueQuick(origin, fresh, QueuePlacement.Next) -> { done(false); null }
                    else -> language[InterfaceLabel.QueueUnavailable]
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (phoneMenu) {
                    PrimaryButton(onClick = { start(0) }, modifier = Modifier.heightIn(min = 48.dp),
                        shape = MaterialTheme.shapes.medium, contentPadding = PaddingValues(horizontal = 14.dp)) {
                        Icon(painterResource(R.drawable.oh_play), null, Modifier.size(18.dp))
                        Text("Start radio queue", Modifier.padding(start = 8.dp))
                    }
                    if (offerAdd) {
                        FilledTonalButton(onClick = { addNext() },
                            modifier = Modifier.heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium,
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = lettering),
                            contentPadding = PaddingValues(horizontal = 14.dp)) {
                            Icon(painterResource(R.drawable.oh_list_plus), null, Modifier.size(18.dp))
                            Text("Add next", Modifier.padding(start = 8.dp))
                        }
                        if (results.size > 3) FilledTonalButton(onClick = { addNext(3) },
                            modifier = Modifier.heightIn(min = 48.dp), shape = MaterialTheme.shapes.medium,
                            colors = ButtonDefaults.filledTonalButtonColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, contentColor = lettering),
                            contentPadding = PaddingValues(horizontal = 14.dp)) {
                            Icon(painterResource(R.drawable.oh_list_start), null, Modifier.size(18.dp))
                            Text("Add 3 next", Modifier.padding(start = 8.dp))
                        }
                    }
                } else {
                    Key("Start radio queue") { start(0) }
                    if (offerAdd) {
                        Key("Add next") { addNext() }
                        if (results.size > 3) Key("Add 3 next") { addNext(3) }
                    }
                }
            }
            notice?.let { Text(it, color = muted) }
            Text("Coming up · " + results.size, Modifier.padding(top = 8.dp), color = lime, fontWeight = FontWeight.Bold)
            Text("Choose a song to start the radio queue there.", color = muted)
            results.forEachIndexed { index, song ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Cover(session, song, Modifier.size(48.dp), library.downloads)
                    MusicRow(song.title, song.artist, false) { start(index + 1) }
                }
            }
        }
    }
}

private val SoundPattern.glyph get() = when (this) {
    SoundPattern.Close -> R.drawable.oh_audio_lines
    SoundPattern.Trail -> R.drawable.oh_compass
    SoundPattern.Drift -> R.drawable.oh_radio
    SoundPattern.Artists -> R.drawable.oh_users_round
    SoundPattern.Twofer -> R.drawable.oh_repeat
    SoundPattern.Albums -> R.drawable.oh_disc_3
    SoundPattern.Detour -> R.drawable.oh_shuffle
    SoundPattern.DeepCuts -> R.drawable.oh_search
    SoundPattern.Contrast -> R.drawable.oh_blend
}

@Composable
private fun PhoneRadioMode(selected: SoundPattern, choose: (SoundPattern) -> Unit) {
    var open by remember { mutableStateOf(false) }
    BackHandler(enabled = open) { open = false }
    Surface(onClick = { open = !open }, color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().semantics {
            stateDescription = if (open) "Expanded" else "Collapsed"
        }) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(selected.glyph), null, Modifier.size(22.dp), tint = lime)
            Column(Modifier.weight(1f)) {
                Text("Radio mode", color = muted, style = MaterialTheme.typography.labelMedium)
                Text(selected.label, color = lettering, fontWeight = FontWeight.Bold)
            }
            Icon(painterResource(R.drawable.oh_chevron_down), null, Modifier.size(20.dp).rotate(if (open) 180f else 0f), tint = lettering)
        }
    }
    if (open) Column {
        for (option in SoundPattern.entries) {
            MenuAction(false, if (option == selected) R.drawable.oh_check else option.glyph,
                option.label, option == selected) { open = false; choose(option) }
        }
    }
}

@Composable
internal fun StationControls(library: LibraryPlayer, byEarSong: Track? = null) {
    val language = LocalLanguage.current.active
    val value by library.stationStatus.collectAsState()
    val status = value ?: return
    if (byEarSong != null && !status.station.isSoundRadio) return
    val label = if (byEarSong == null) status.station.label
        else listOf(language[InterfaceLabel.OnStation], byEarSong.title, byEarSong.artist)
            .filter(String::isNotBlank).joinToString(" · ")
    if (!LocalTelevision.current) {
        PhoneStationControls(library, status, label, byEarSong != null)
        return
    }
    Text(when (status.phase) {
        StationPhase.Loading -> language[InterfaceLabel.LoadingSongs] + " · "
        StationPhase.Exhausted -> language[InterfaceLabel.NoMoreMatches] + " · "
        StationPhase.Failed -> language[InterfaceLabel.LoadSongsFailed] + " · "
        StationPhase.Ready -> ""
    } + label, fontSize = 14.sp, color = lime, maxLines = 1, overflow = TextOverflow.Ellipsis)
    LazyRow(Modifier.fillMaxWidth().ownHorizontalDrag(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (status.station.pattern == null) {
            item { Key(language[InterfaceLabel.MoreLikeThis]) { library.steer(StationVote.More) } }
            item { Key(language[InterfaceLabel.NotThis]) { library.steer(StationVote.Less) } }
        }
        item {
            if (byEarSong == null) Key(if (status.station.pattern == null) language[InterfaceLabel.EndStation] else language[InterfaceLabel.EndMix], click = library::finishStation)
            else Key(language[InterfaceLabel.StopRadio]) {
                library.finishStation()
                library.player.pause()
            }
        }
        if (status.phase == StationPhase.Failed || status.phase == StationPhase.Exhausted) item { Key(language[InterfaceLabel.TryAgain]) { library.steer() } }
    }
}

@Composable
private fun PhoneStationControls(library: LibraryPlayer, status: StationStatus, label: String, byEar: Boolean) {
    val language = LocalLanguage.current.active
    val mix = status.station.pattern != null
    val end = language[when {
        byEar -> InterfaceLabel.StopRadio
        mix -> InterfaceLabel.EndMix
        else -> InterfaceLabel.EndStation
    }]
    fun finish() {
        library.finishStation()
        if (byEar) library.player.pause()
    }
    val phase = when (status.phase) {
        StationPhase.Loading -> InterfaceLabel.LoadingSongs
        StationPhase.Exhausted -> InterfaceLabel.NoMoreMatches
        StationPhase.Failed -> InterfaceLabel.LoadSongsFailed
        StationPhase.Ready -> null
    }
    Row(Modifier.fillMaxWidth().phonePanel(panel, MaterialTheme.shapes.medium)
        .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(if (mix) R.drawable.oh_blend else R.drawable.oh_radio), null,
            Modifier.size(20.dp), tint = lime)
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(label, color = lettering, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (phase != null) Text(language[phase], color = muted, style = MaterialTheme.typography.bodySmall)
        }
        if (status.phase == StationPhase.Failed || status.phase == StationPhase.Exhausted) {
            IconButton({ library.steer() }) {
                Icon(painterResource(R.drawable.oh_refresh_cw), language[InterfaceLabel.TryAgain], tint = lime)
            }
        }
        if (mix) IconButton(::finish) {
            Icon(painterResource(R.drawable.oh_x), end, tint = lettering)
        } else Box {
            // Dismiss the menu on track changes and reject delayed taps from the previous song.
            val occurrence by library.occurrence.collectAsState()
            var open by remember(library, occurrence, label) { mutableStateOf(false) }
            val openedFor = occurrence
            fun choose(action: () -> Unit) {
                open = false
                if (library.occurrence.value == openedFor) action()
            }
            IconButton({ open = true }) {
                Icon(painterResource(R.drawable.oh_ellipsis_vertical), language[InterfaceLabel.More] + " · " + label, tint = lettering)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text(language[InterfaceLabel.MoreLikeThis]) },
                    leadingIcon = { Icon(painterResource(R.drawable.oh_thumbs_up), null) },
                    onClick = { choose { library.steer(StationVote.More) } })
                DropdownMenuItem(text = { Text(language[InterfaceLabel.NotThis]) },
                    leadingIcon = { Icon(painterResource(R.drawable.oh_thumbs_down), null) },
                    onClick = { choose { library.steer(StationVote.Less) } })
                HorizontalDivider()
                DropdownMenuItem(text = { Text(end) }, leadingIcon = { Icon(painterResource(R.drawable.oh_x), null) },
                    onClick = { choose(::finish) })
            }
        }
    }
}
