package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.delay
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.ensureActive

private class SoundStart(val station: Station, val play: LibraryPlayer.PlayRequest, val queue: List<Track>)

@Composable
internal fun ColumnScope.ByEar(account: DroppedNeedle.Session, player: LibraryPlayer, current: Track?,
                               initial: Track?, television: Boolean, expired: () -> Unit,
                               play: (List<Track>, Int) -> Unit, station: (Pin) -> Unit, close: () -> Unit) {
    var seed by remember { mutableStateOf(initial) }
    var choosing by remember { mutableStateOf(initial == null) }
    var attempt by remember { mutableIntStateOf(0) }
    val selected = seed
    val search = choosing || selected == null
    val scroll = remember(selected, attempt) { LazyListState() }
    var matches by remember(selected, attempt) { mutableStateOf<List<SoundMatch>?>(null) }
    var message by remember(selected, attempt) { mutableStateOf("") }
    var tuned by remember(selected, attempt) { mutableStateOf<String?>(null) }
    var starting by remember(tuned, search) { mutableStateOf<SoundStart?>(null) }
    var notice by remember(tuned, search) { mutableStateOf("") }
    val change = remember { FocusRequester() }
    var restoreChoice by remember { mutableStateOf(false) }

    fun back() {
        if (starting != null) starting = null
        else if (choosing && selected != null) {
            choosing = false
            restoreChoice = television
        } else close()
    }
    BackHandler { back() }
    LaunchedEffect(starting) {
        val request = starting ?: return@LaunchedEffect
        notice = ""
        try {
            val tracks = request.station.next(account, emptyList())
            ensureActive()
            if (starting !== request || !player.acceptPlay(request.play)) return@LaunchedEffect
            if (player.queue !== request.queue) notice = "Queue changed. Start radio again to replace it."
            else if (tracks.isEmpty()) notice = "No playable library tracks for this station."
            else player.startStation(request.station, tracks)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { ensureActive(); notice = "Couldn’t start this station. Try again." }
        finally { if (isActive && starting === request) starting = null }
    }
    LaunchedEffect(selected, attempt) {
        if (selected == null) return@LaunchedEffect
        try {
            val rows = account.soundMatches(selected.id)
            ensureActive()
            matches = rows
            tuned = rows.firstOrNull()?.track?.id
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (e: SoundUnavailable) { ensureActive(); message = e.message.orEmpty() }
          catch (_: Exception) { ensureActive(); message = "Couldn’t load songs. Check the connection to DN." }
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Key("Back", click = ::back)
            Text("By ear", Modifier.weight(1f), color = lime, style = MaterialTheme.typography.titleLarge)
            if (!search) Box(Modifier.focusRequester(change)) {
                Key("Change song") { starting = null; choosing = true }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon("Back", R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text("By ear", Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!search) SecondaryButton(onClick = { starting = null; choosing = true },
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Text("Change song")
            }
        }
    }
    if (choosing || selected == null) {
        SoundSeedPicker(account, television, expired) {
            if (selected?.id != it.id) seed = it
            choosing = false
            restoreChoice = television
        }
        return
    }
    if (restoreChoice) LaunchedEffect(Unit) {
        withFrameNanos { }
        change.requestFocus()
        restoreChoice = false
    }
    if (television) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(account, selected.albumId, Modifier.size(58.dp))
            Column(Modifier.weight(1f)) {
                Text(selected.title, maxLines = 1)
                Text(selected.artist, color = muted, maxLines = 1)
            }
        }
    } else {
        Surface(Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = RoundedCornerShape(14.dp),
            color = panel, border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
            Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Cover(account, selected.albumId, Modifier.size(58.dp).clip(RoundedCornerShape(10.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Similar to", color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                    Text(selected.title, color = lettering, style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(selected.artist, color = muted, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
    if (starting != null) LinearProgressIndicator(Modifier.fillMaxWidth())
    else if (current != null) StationControls(player, byEarSong = current)
    if (notice.isNotEmpty()) Text(notice, color = muted)
    val rows = matches
    when {
        message.isNotEmpty() -> {
            Text(message, color = muted)
            if (television) Key("Retry") { attempt++ }
            else SecondaryButton(onClick = { attempt++ }, shape = RoundedCornerShape(12.dp)) { Text("Retry") }
        }
        rows == null -> {
            if (television) Text("Finding matches…")
            else Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Finding matches…", color = muted)
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        rows.isEmpty() -> Text("No analyzed songs sound close to this one yet.", color = muted)
        else -> key(selected) {
            LazyColumn(Modifier.weight(1f), state = scroll, verticalArrangement = Arrangement.spacedBy(if (television) 8.dp else 10.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
                itemsIndexed(rows, key = { _, row -> row.track.id }) { index, row ->
                    val song = row.track
                    val isSelected = tuned == song.id
                    val playKey = remember { FocusRequester() }
                    if (television) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Cover(account, song.albumId, Modifier.size(48.dp))
                            MusicRow(song.title, listOf(song.artist, row.closeness).filter(String::isNotEmpty).joinToString(" · "), isSelected,
                                Modifier.focusProperties { if (isSelected) down = playKey }) {
                                tuned = song.id
                            }
                        }
                        if (isSelected) {
                            var compare by remember { mutableStateOf(false) }
                            if (row.tags.isNotEmpty()) Text(row.tags.joinToString(" · "), color = muted)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.focusRequester(playKey)) { Key("Play") { play(rows.map { it.track }, index) } }
                                song.soundRadio?.let { pin ->
                                    Key(if (starting != null) "Cancel" else "Start radio") {
                                        starting = if (starting != null) null
                                            else SoundStart(Station(pin), player.requestPlay(), player.queue)
                                    }
                                    Key("Browse radio") { station(pin) }
                                }
                                Key(if (compare) "Hide comparison" else "Compare sound") { compare = !compare }
                            }
                            if (compare) SoundChart(account, selected, song, expired)
                        }
                    } else {
                        val border = if (isSelected) BorderStroke(1.dp, lime.copy(alpha = .55f))
                            else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel, border = border) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth().clickable { tuned = song.id },
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Cover(account, song.albumId, Modifier.size(50.dp).clip(RoundedCornerShape(8.dp)))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(song.title, color = if (isSelected) lime else lettering,
                                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(listOf(song.artist, row.closeness).filter(String::isNotEmpty).joinToString(" · "),
                                            color = muted, style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Icon(painterResource(if (isSelected) R.drawable.oh_chevron_down else R.drawable.oh_chevron_right),
                                        null, Modifier.size(18.dp), tint = muted)
                                }
                                if (isSelected) {
                                    var compare by remember { mutableStateOf(false) }
                                    if (row.tags.isNotEmpty()) Text(row.tags.joinToString(" · "), color = muted, style = MaterialTheme.typography.bodySmall)
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        PrimaryButton(onClick = { play(rows.map { it.track }, index) },
                                            modifier = Modifier.heightIn(min = 42.dp),
                                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                                            Icon(painterResource(R.drawable.oh_play_filled), null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("Play", fontWeight = FontWeight.Bold)
                                        }
                                        song.soundRadio?.let { pin ->
                                            SecondaryButton(onClick = {
                                                starting = if (starting != null) null
                                                    else SoundStart(Station(pin), player.requestPlay(), player.queue)
                                            }, shape = RoundedCornerShape(12.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                                Icon(painterResource(R.drawable.oh_radio), null, Modifier.size(16.dp))
                                                Spacer(Modifier.width(6.dp))
                                                Text(if (starting != null) "Cancel" else "Start radio")
                                            }
                                            SecondaryButton(onClick = { station(pin) }, shape = RoundedCornerShape(12.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                                Text("Browse radio")
                                            }
                                        }
                                        SecondaryButton(onClick = { compare = !compare }, shape = RoundedCornerShape(12.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                                            Icon(painterResource(R.drawable.oh_audio_lines), null, Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(if (compare) "Hide comparison" else "Compare sound")
                                        }
                                    }
                                    if (compare) SoundChart(account, selected, song, expired)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Search state belongs to the picker so cancelling keeps the chosen match and its queue order. */
@Composable
private fun ColumnScope.SoundSeedPicker(account: DroppedNeedle.Session, television: Boolean,
                                       expired: () -> Unit, choose: (Track) -> Unit) {
    var text by remember { mutableStateOf("") }
    val term = text.trim()
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    var loading by remember(term) { mutableStateOf(false) }
    var failed by remember(term) { mutableStateOf(false) }
    var results by remember(term) { mutableStateOf<List<Track>?>(null) }
    var attempt by remember(term) { mutableIntStateOf(0) }
    fun submit() {
        keyboard?.hide()
        if (!loading && results == null) {
            attempt++
        }
    }
    if (television) LaunchedEffect(Unit) {
        withFrameNanos { }
        field.requestFocus()
    }
    LaunchedEffect(term, attempt) {
        if (term.length < 2) return@LaunchedEffect
        failed = false
        if (attempt == 0) delay(250)
        loading = true
        try {
            val songs = account.soundSeeds(term)
            ensureActive()
            results = songs
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { ensureActive(); failed = true }
        finally { if (isActive) loading = false }
    }
    Text("Pick a library song to find similar music.", color = muted, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { text = it }, singleLine = true, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).focusRequester(field).remoteSearchNavigation(television),
            label = { Text("Song or artist") }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }))
        if (television) Key(if (failed) "Retry" else "Search", click = ::submit)
        else PrimaryButton(onClick = ::submit, modifier = Modifier.heightIn(min = 52.dp)) {
            Text(if (failed) "Retry" else "Search", fontWeight = FontWeight.Bold)
        }
    }
    val songs = results
    when {
        term.length < 2 -> Text("Enter at least two characters.", color = muted, style = MaterialTheme.typography.bodySmall)
        failed -> Text("Couldn’t load songs. Check the connection to DN.", color = muted)
        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        songs == null -> Unit
        songs.isEmpty() -> Text("No library matches.", color = muted)
        else -> key(term) {
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
                itemsIndexed(songs, key = { _, song -> song.id }) { _, song ->
                    if (television) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Cover(account, song.albumId, Modifier.size(48.dp))
                            MusicRow(song.title, song.artist, false) { keyboard?.hide(); choose(song) }
                        }
                    } else {
                        Surface(onClick = { keyboard?.hide(); choose(song) }, modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp), color = panel,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)) {
                            Row(Modifier.fillMaxWidth().padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Cover(account, song.albumId, Modifier.size(48.dp).clip(RoundedCornerShape(8.dp)))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(song.title, color = lettering, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(song.artist, color = muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SoundChart(session: DroppedNeedle.Session, seed: Track, song: Track, expired: () -> Unit) {
    var plot by remember(seed, song) { mutableStateOf<SoundComparison?>(null) }
    var failed by remember(seed, song) { mutableStateOf(false) }
    LaunchedEffect(seed, song) {
        try { plot = session.compareSound(seed.id, song.id) }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { failed = true }
    }
    val data = plot
    if (data == null) { Text(if (failed) "Sound comparison unavailable." else "Comparing…"); return }
    val accent = lime
    val axis = muted
    val blue = if (ink.luminance() > .5f) Color(0xFF00477D) else Color(0xFF79CFFF)
    Text(seed.title, color = lime, maxLines = 1)
    Text(song.title, color = blue, maxLines = 1)
    Canvas(Modifier.fillMaxWidth().height(104.dp).padding(vertical = 6.dp)) {
        drawLine(axis, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), alpha = .3f)
        fun trace(values: List<Float>, color: Color) {
            val path = Path()
            values.forEachIndexed { index, value ->
                val y = size.height * (1f - value)
                if (index == 0) path.moveTo(0f, y) else path.lineTo(index * size.width / values.lastIndex, y)
            }
            drawPath(path, color, alpha = .82f, style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
        }
        trace(data.seed, accent)
        trace(data.match, blue)
    }
    Text("DN sound measurements on the same scale. Overlap shows where the two songs are alike.", color = muted)
}
