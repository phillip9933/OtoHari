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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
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

// Only completed results belong to a visit. A radio request is cancelled
// when the listener opens another page, including Now Playing and the queue.
internal class ByEarVisit(initial: Track?) {
    var seed by mutableStateOf(initial)
        private set
    var scroll = LazyListState()
        private set
    var matches by mutableStateOf<List<SoundMatch>?>(null)
    var tuned by mutableStateOf<String?>(null)
        private set
    enum class Control { Play, Browse }
    var restoreFocus: Control? = null
    var compare by mutableStateOf(false)
    var plot by mutableStateOf<SoundComparison?>(null)

    fun select(id: String?) {
        if (tuned == id) return
        tuned = id
        compare = false
        plot = null
    }

    fun choose(song: Track) {
        if (seed?.id == song.id) return
        seed = song
        matches = null
        scroll = LazyListState()
        select(null)
    }
}

@Composable
internal fun ColumnScope.ByEar(account: DroppedNeedle.Session, player: LibraryPlayer, current: Track?,
                               visit: ByEarVisit, television: Boolean, expired: () -> Unit,
                               play: (List<Track>, Int) -> Unit, station: (Pin) -> Unit, close: () -> Unit,
                               dock: (@Composable ColumnScope.() -> Unit)?) {
    val language = LocalLanguage.current.active
    val selected = visit.seed
    var choosing by remember { mutableStateOf(selected == null) }
    var attempt by remember { mutableIntStateOf(0) }
    val search = choosing || selected == null
    val tuned = visit.tuned
    var message by remember(selected, attempt) { mutableStateOf("") }
    var starting by remember(tuned, search) { mutableStateOf<SoundStart?>(null) }
    var notice by remember(tuned, search) { mutableStateOf("") }
    val change = remember { FocusRequester() }
    var restoreChoice by remember { mutableStateOf(false) }
    var tool by remember(account) { mutableStateOf<SoundTool?>(null) }
    var status by remember(account) { mutableStateOf<SoundStatus?>(null) }
    LaunchedEffect(account, account.offlineOnly) {
        status = null
        if (!account.offlineOnly && player.downloads?.online != false) try {
            val result = account.soundStatus()
            ensureActive()
            status = result.takeIf { it.enabled }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { /* Keep the 3.5 By Ear experience. */ }
    }
    val active = tool
    if (active != null && !account.offlineOnly) {
        SoundExplorer(account, active, selected ?: current, television, expired, play) { tool = null }
        dock?.invoke(this)
        return
    }


    fun back() {
        if (starting != null) starting = null
        else if (choosing && selected != null) {
            choosing = false
            restoreChoice = television
        } else close()
    }
    if (!television) PhoneEdgeBack(Triple(selected?.id, search, starting != null))
    BackHandler { back() }
    LaunchedEffect(starting) {
        val request = starting ?: return@LaunchedEffect
        notice = ""
        try {
            val tracks = request.station.next(account, emptyList())
            ensureActive()
            if (starting !== request || !player.acceptPlay(request.play)) return@LaunchedEffect
            if (player.queue !== request.queue) notice = language[InterfaceLabel.EarQueueChanged]
            else if (tracks.isEmpty()) notice = language[InterfaceLabel.ExploreStationEmpty]
            else player.startStation(request.station, tracks)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { ensureActive(); notice = language[InterfaceLabel.ExploreStationError] }
        finally { if (isActive && starting === request) starting = null }
    }
    LaunchedEffect(selected, attempt) {
        if (selected == null || visit.matches != null) return@LaunchedEffect
        try {
            val rows = account.soundMatches(selected.id, place = selected.membership)
            ensureActive()
            visit.matches = rows
            visit.select(rows.firstOrNull()?.track?.id)
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (e: SoundUnavailable) { ensureActive(); message = language[e.label] }
          catch (_: Exception) { ensureActive(); message = language[InterfaceLabel.EarFailed] }
    }
    if (television) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Key(language[InterfaceLabel.Back], click = ::back)
            Text(language[InterfaceLabel.DiscoverByEar], Modifier.weight(1f), color = lime, style = MaterialTheme.typography.titleLarge)
            if (!search) Box(Modifier.focusRequester(change)) {
                Key(language[InterfaceLabel.EarChange]) { starting = null; choosing = true }
            }
        }
    } else {
        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumIcon(language[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = ::back)
            Text(language[InterfaceLabel.DiscoverByEar], Modifier.weight(1f).semantics { heading() }, color = lettering,
                style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            val chooseSong = { starting = null; choosing = true }
            if (!search && androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f) {
                AlbumIcon(language[InterfaceLabel.EarChange], R.drawable.oh_search, click = chooseSong)
            } else if (!search) SecondaryButton(onClick = chooseSong,
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Text(language[InterfaceLabel.EarChange])
            }
        }
    }
    if (!choosing || selected == null) status?.let { available ->
        SoundChoices(available) { starting = null; tool = it }
    }
    if (choosing || selected == null) {
        SoundSeedPicker(account, television, expired) {
            visit.choose(it)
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
    @Composable fun summary() {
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
                        Text(language[InterfaceLabel.EarSimilar], color = lime, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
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
    }
    val rows = visit.matches
    if (television) summary()
    @Composable fun ColumnScope.results() {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = visit.scroll,
            verticalArrangement = Arrangement.spacedBy(if (television) 8.dp else 10.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 20.dp + if (television) 0.dp else LocalDockInset.current)) {
            if (!television) item { summary() }
            if (rows.isNullOrEmpty()) item {
                when {
                    message.isNotEmpty() -> {
                        Text(message, color = muted)
                        if (television) Key(language[InterfaceLabel.Retry]) { attempt++ }
                        else SecondaryButton(onClick = { attempt++ }, shape = RoundedCornerShape(12.dp)) { Text(language[InterfaceLabel.Retry]) }
                    }
                    rows == null -> {
                        if (television) Text(language[InterfaceLabel.EarFinding])
                        else Column(Modifier.padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(language[InterfaceLabel.EarFinding], color = muted)
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                    else -> Text(language[InterfaceLabel.EarEmpty], color = muted)
                }
            } else {
                itemsIndexed(rows, key = { _, row -> row.track.id }) { index, row ->
                    val song = row.track
                    val isSelected = tuned == song.id
                    val playKey = remember { FocusRequester() }
                    if (television) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Cover(account, song.albumId, Modifier.size(48.dp))
                            MusicRow(song.title, listOf(song.artist, row.closeness(language)).filter(String::isNotEmpty).joinToString(" · "), isSelected,
                                Modifier.focusProperties { if (isSelected) down = playKey }) {
                                visit.select(song.id)
                            }
                        }
                        if (isSelected) {
                            var compare by visit::compare
                            if (row.tags.isNotEmpty()) Text(row.tags.joinToString(" · "), color = muted)
                            val browse = remember { FocusRequester() }
                            visit.restoreFocus?.let { control ->
                                LaunchedEffect(song.id, control) {
                                    withFrameNanos { }
                                    val target = if (control == ByEarVisit.Control.Browse && song.soundRadio != null) browse else playKey
                                    target.requestFocus()
                                    visit.restoreFocus = null
                                }
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(Modifier.focusRequester(playKey)) { Key(language[InterfaceLabel.Play]) { play(rows.map { it.track }, index) } }
                                song.soundRadio?.let { pin ->
                                    Key(if (starting != null) language[InterfaceLabel.Cancel] else language[InterfaceLabel.EarStart]) {
                                        starting = if (starting != null) null
                                            else SoundStart(Station(pin), player.requestPlay(), player.queue)
                                    }
                                    Box(Modifier.focusRequester(browse)) {
                                        Key(language[InterfaceLabel.EarBrowse]) { station(pin) }
                                    }
                                }
                                Key(if (compare) language[InterfaceLabel.EarHide] else language[InterfaceLabel.EarCompare]) { compare = !compare }
                            }
                            if (compare) SoundChart(account, selected, song, visit, expired)
                        }
                    } else {
                        val border = if (isSelected) BorderStroke(1.dp, lime.copy(alpha = .55f))
                            else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = panel, border = border) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(Modifier.fillMaxWidth().semantics { this.selected = isSelected }
                                    .clickable(role = Role.Button) { visit.select(song.id) },
                                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Cover(account, song.albumId, Modifier.size(50.dp).clip(RoundedCornerShape(8.dp)))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(song.title, color = if (isSelected) lime else lettering,
                                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(listOf(song.artist, row.closeness(language)).filter(String::isNotEmpty).joinToString(" · "),
                                            color = muted, style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                    Icon(painterResource(if (isSelected) R.drawable.oh_chevron_down else R.drawable.oh_chevron_right),
                                        null, Modifier.size(18.dp), tint = muted)
                                }
                                if (isSelected) {
                                    var compare by visit::compare
                                    if (row.tags.isNotEmpty()) Text(row.tags.joinToString(" · "), color = muted, style = MaterialTheme.typography.bodySmall)
                                    SoundActions(song.soundRadio, starting != null, compare,
                                        play = { play(rows.map { it.track }, index) }, open = station,
                                        toggle = { compare = !compare }) { pin ->
                                        starting = if (starting != null) null
                                            else SoundStart(Station(pin), player.requestPlay(), player.queue)
                                    }
                                    if (compare) SoundChart(account, selected, song, visit, expired)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    if (dock == null) results()
    else BrowseDock(LocalInterface.current.floating, dock) { results() }
}

@Composable
private fun SoundActions(pin: Pin?, starting: Boolean, compare: Boolean, play: () -> Unit, open: (Pin) -> Unit,
                         toggle: () -> Unit, start: (Pin) -> Unit) {
    val language = LocalLanguage.current.active
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 300.dp || androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.15f
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton(onClick = play, modifier = if (compact) Modifier.size(48.dp) else Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 8.dp)) {
                Icon(painterResource(R.drawable.oh_play_filled), if (compact) language[InterfaceLabel.Play] else null,
                    Modifier.size(18.dp))
                if (!compact) Text(language[InterfaceLabel.Play], Modifier.padding(start = 4.dp), fontWeight = FontWeight.Bold)
            }
            if (pin != null) {
                val title = language[if (starting) InterfaceLabel.Cancel else InterfaceLabel.EarStart]
                if (compact) AlbumIcon(title, if (starting) R.drawable.oh_x else R.drawable.oh_radio) { start(pin) }
                else SecondaryButton(onClick = { start(pin) }, modifier = Modifier.weight(1.45f),
                    shape = RoundedCornerShape(12.dp), contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)) {
                    Text(title)
                }
                AlbumIcon(language[InterfaceLabel.EarBrowse], R.drawable.oh_list_music) { open(pin) }
            }
            AlbumIcon(language[if (compare) InterfaceLabel.EarHide else InterfaceLabel.EarCompare],
                R.drawable.oh_audio_lines, active = compare, click = toggle)
        }
    }
}

/** Search state belongs to the picker so cancelling keeps the chosen match and its queue order. */
@Composable
internal fun ColumnScope.SoundSeedPicker(account: DroppedNeedle.Session, television: Boolean,
                                       expired: () -> Unit, choose: (Track) -> Unit) {
    val language = LocalLanguage.current.active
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
    Text(language[InterfaceLabel.EarChoose], color = muted, style = MaterialTheme.typography.bodyMedium)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(text, { text = it }, singleLine = true, shape = RoundedCornerShape(12.dp),
            modifier = Modifier.weight(1f).focusRequester(field).remoteSearchNavigation(television),
            label = { Text(language[InterfaceLabel.EarQuery]) }, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { submit() }))
        if (television) Key(if (failed) language[InterfaceLabel.Retry] else language[InterfaceLabel.Search], click = ::submit)
        else PrimaryButton(onClick = ::submit, modifier = Modifier.heightIn(min = 52.dp)) {
            Text(if (failed) language[InterfaceLabel.Retry] else language[InterfaceLabel.Search], fontWeight = FontWeight.Bold)
        }
    }
    val songs = results
    when {
        term.length < 2 -> Text(language[InterfaceLabel.EarShort], color = muted, style = MaterialTheme.typography.bodySmall)
        failed -> Text(language[InterfaceLabel.EarFailed], color = muted)
        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
        songs == null -> Unit
        songs.isEmpty() -> Text(language[InterfaceLabel.EarNoResults], color = muted)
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
private fun SoundChart(session: DroppedNeedle.Session, seed: Track, song: Track, visit: ByEarVisit, expired: () -> Unit) {
    val language = LocalLanguage.current.active
    var failed by remember(seed, song) { mutableStateOf(false) }
    LaunchedEffect(seed, song) {
        if (visit.plot != null) return@LaunchedEffect
        try {
            val chart = session.compareSound(seed.id, song.id)
            ensureActive()
            if (visit.seed?.id == seed.id && visit.tuned == song.id) visit.plot = chart
        }
        catch (e: CancellationException) { throw e }
        catch (_: SessionExpired) { expired() }
        catch (_: Exception) { failed = true }
    }
    val data = visit.plot
    if (data == null) { Text(if (failed) language[InterfaceLabel.EarChartFailed] else language[InterfaceLabel.EarComparing], color = muted); return }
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
    Text(language[InterfaceLabel.EarChart], color = muted)
}
