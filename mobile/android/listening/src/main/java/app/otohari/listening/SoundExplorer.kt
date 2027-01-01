package app.otohari.listening

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.otohari.core.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal enum class SoundTool(val title: InterfaceLabel) {
    Clock(InterfaceLabel.EarClock), Journey(InterfaceLabel.EarJourney), Map(InterfaceLabel.EarMap)
}

@Composable
internal fun SoundChoices(status: SoundStatus, choose: (SoundTool) -> Unit) {
    val lang = LocalLanguage.current.active
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tool in SoundTool.entries) {
            if (tool == SoundTool.Map && status.mapped == 0) continue
            if (LocalTelevision.current) Key(lang[tool.title]) { choose(tool) }
            else SecondaryButton({ choose(tool) }, Modifier.weight(1f), contentPadding = PaddingValues(5.dp)) {
                Text(lang[tool.title])
            }
        }
    }
    if (status.indexing) Text(lang[InterfaceLabel.EarPending], color = muted)
}

private enum class Operation { Load, Inspect, Journey, Mix }

@Composable
internal fun ColumnScope.SoundExplorer(account: DroppedNeedle.Session, tool: SoundTool, seed: Track?,
    tv: Boolean, expired: () -> Unit, play: (List<Track>, Int) -> Unit, close: () -> Unit) {
    val lang = LocalLanguage.current.active
    var clock by remember { mutableStateOf<ListeningClock?>(null) }
    var map by remember { mutableStateOf<AlbumMap?>(null) }
    var point by remember { mutableStateOf(Offset(.5f, .5f)) }
    var region by remember { mutableIntStateOf(-1) }
    var albums by remember { mutableStateOf(emptyList<SoundAlbum>()) }
    var chosen by remember { mutableStateOf(emptyList<String>()) }
    var from by remember { mutableStateOf(seed) }
    var to by remember { mutableStateOf<Track?>(null) }
    var steps by remember { mutableIntStateOf(7) }
    var route by remember { mutableStateOf<SonicRoute?>(null) }
    var picking by remember { mutableStateOf<Boolean?>(null) }
    var tracks by remember { mutableStateOf(emptyList<Track>()) }
    var adding by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf(if (tool == SoundTool.Journey) null else Operation.Load) }
    var failed by remember { mutableStateOf<Operation?>(null) }
    var empty by remember { mutableStateOf(false) }
    val busy = operation != null
    fun resetTracks() { route = null; tracks = emptyList(); failed = null; empty = false }
    fun inspect(at: Offset, index: Int = -1) {
        resetTracks()
        point = at
        region = index
        albums = emptyList()
        chosen = emptyList()
        operation = Operation.Inspect
    }
    fun back() {
        if (picking != null) picking = null
        else if (tool == SoundTool.Clock && tracks.isNotEmpty()) resetTracks()
        else close()
    }
    if (!tv) PhoneEdgeBack(Triple(tool, picking, adding))
    if (adding) {
        PlaylistTools(account, PlaylistTool.Add(tracks), null, tv, expired, { _, _ -> }) { adding = false }
        return
    }
    BackHandler { back() }
    LaunchedEffect(operation, point) {
        val work = operation ?: return@LaunchedEffect
        failed = null
        empty = false
        try {
            when (work) {
                Operation.Load -> if (tool == SoundTool.Clock) {
                    val data = account.listeningClock()
                    ensureActive()
                    clock = data
                    empty = data.mixes.isEmpty()
                } else {
                    val data = account.albumMap()
                    ensureActive()
                    map = data
                    empty = data.points.isEmpty()
                }
                Operation.Journey -> {
                    val songs = account.sonicJourney(requireNotNull(from).id, requireNotNull(to).id, steps)
                    ensureActive()
                    route = songs
                    tracks = songs.tracks
                }
                Operation.Inspect -> {
                    val data = requireNotNull(map)
                    val ids = withContext(Dispatchers.Default) { data.nearby(point.x, point.y) }
                    val rows = account.inspectAlbums(ids)
                    ensureActive()
                    albums = rows
                    chosen = rows.map { it.pin.id }
                    empty = rows.isEmpty()
                }
                Operation.Mix -> {
                    val songs = account.mapTracks(chosen)
                    ensureActive()
                    tracks = songs
                    empty = songs.isEmpty()
                }
            }
        } catch (e: CancellationException) { throw e }
          catch (_: SessionExpired) { ensureActive(); expired() }
          catch (_: Exception) { ensureActive(); failed = work }
        ensureActive()
        operation = null
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (tv) Key(lang[InterfaceLabel.Back], click = ::back)
        else AlbumIcon(lang[InterfaceLabel.Back], R.drawable.oh_arrow_left, raised = false, click = ::back)
        Text(lang[tool.title], color = headingInk, style = MaterialTheme.typography.titleLarge)
    }
    if (picking != null) {
        SoundSeedPicker(account, tv, expired) { song ->
            if (picking == true) from = song else to = song
            picking = null
            resetTracks()
        }
        return
    }
    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = if (tv) 24.dp else LocalDockInset.current + 16.dp)) {
        if (tool == SoundTool.Journey) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!busy) {
                    Key(lang[InterfaceLabel.EarFrom] + (from?.let { " · " + it.title } ?: "")) { picking = true }
                    Key(lang[InterfaceLabel.EarTo] + (to?.let { " · " + it.title } ?: "")) { picking = false }
                    if (from != null && to != null && from?.id != to?.id)
                        Key(lang[InterfaceLabel.EarSwap]) { val first = from; from = to; to = first; resetTracks() }
                    Text(lang[InterfaceLabel.EarSteps], color = muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (n in listOf(5, 7, 12, 16)) Key(n.toString(), steps == n) { resetTracks(); steps = n }
                    }
                    if (from != null && to != null && from?.id != to?.id && tracks.isEmpty() && failed == null) {
                        PrimaryButton({ operation = Operation.Journey }) { Text(lang[InterfaceLabel.EarBuild]) }
                    }
                }
            }
        }
        clock?.let { data ->
            item { ClockBars(data.hours) }
            if (tracks.isEmpty()) items(data.mixes) { mix ->
                Column {
                    if (mix.current) Text(lang[InterfaceLabel.EarPeriod], color = lime)
                    Key(mix.name + " · " + mix.tracks.size) { tracks = mix.tracks }
                }
            }
        }
        map?.takeIf { it.points.isNotEmpty() }?.let { data ->
            item {
                MapPlot(data, point, region, !busy, ::inspect)
            }
            if (albums.isNotEmpty() && !busy) item {
                Text(lang[InterfaceLabel.EarPick], color = muted)
                if (chosen.isNotEmpty() && tracks.isEmpty() && failed == null)
                    PrimaryButton({ operation = Operation.Mix }) { Text(lang[InterfaceLabel.EarMakeMix] + " · " + chosen.size) }
            }
        }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (empty) item { Text(lang[clock?.reason ?: InterfaceLabel.EarNone], color = muted) }
        failed?.let { retry -> item {
            Text(lang[InterfaceLabel.EarFailed], color = warning)
            Key(lang[InterfaceLabel.Retry]) { operation = retry }
        } }
        if (tracks.isNotEmpty()) item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PrimaryButton({ play(tracks, 0) }) { Text(lang[InterfaceLabel.Play]) }
                SecondaryButton({ adding = true }) { Text(lang[InterfaceLabel.QueueToPlaylist]) }
            }
        }
        if (!busy && albums.isNotEmpty()) {
            item { Text(lang[InterfaceLabel.EarRegion], color = headingInk) }
            items(albums, key = { it.pin.id }) { item ->
                val id = item.pin.id
                SoundAlbumRow(account, item, id in chosen) {
                    resetTracks()
                    chosen = if (id in chosen) chosen - id else chosen + id
                }
            }
        }
        itemsIndexed(tracks) { index, track ->
            route?.smoothness?.getOrNull(index)?.let { value ->
                val label = if (route?.weakest == index) InterfaceLabel.EarJump else InterfaceLabel.EarSmooth
                Text(lang[label] + " · $value%", color = muted, style = MaterialTheme.typography.bodySmall)
            }
            if (tv) Key(track.title + " · " + track.artist) { play(tracks, index) }
            else TextButton({ play(tracks, index) }, Modifier.fillMaxWidth()) {
                Cover(account, track, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)))
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text(track.title, color = lettering)
                    Text(track.artist, color = muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ClockBars(hours: List<Int>) {
    val label = LocalLanguage.current.active[InterfaceLabel.EarHours]
    val color = lime
    val high = hours.max().coerceAtLeast(1)
    val summary = hours.mapIndexed { i, v -> "$i:00 · $v" }.joinToString(", ")
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = headingInk)
        Canvas(Modifier.fillMaxWidth().height(105.dp).semantics { contentDescription = summary }) {
            val slot = size.width / 24
            hours.forEachIndexed { i, count ->
                val h = size.height * count / high
                drawRect(color, Offset(slot * i, size.height - h), Size(slot * .76f, h))
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            listOf("00", "06", "12", "18", "24").forEach { Text(it, color = muted) }
        }
    }
}

@Composable
private fun MapPlot(map: AlbumMap, point: Offset, region: Int, enabled: Boolean, inspect: (Offset, Int) -> Unit) {
    val lang = LocalLanguage.current.active
    val accent = lime
    val marker = lettering
    val places = remember(map) {
        map.regions.ifEmpty {
            (map.points.indices step maxOf(1, map.points.size / 16)).take(16).map { map.points[it] }
                .mapIndexed { i, p -> SoundRegion((i + 1).toString(), p.x, p.y) }
        }
    }
    val step = maxOf(1, (map.points.size + 5999) / 6000)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(lang[InterfaceLabel.EarExplore], color = muted)
        Canvas(Modifier.fillMaxWidth().heightIn(max = 340.dp).aspectRatio(1.4f)
            .clip(RoundedCornerShape(16.dp)).background(panel)
            .pointerInput(enabled) {
                if (enabled) detectTapGestures { tap -> inspect(Offset(tap.x / size.width, tap.y / size.height), -1) }
            }) {
            for (i in map.points.indices step step) {
                val p = map.points[i]
                val color = if (p.tag == 255) marker else androidx.compose.ui.graphics.lerp(accent, marker, (p.tag % 6) * .12f)
                drawCircle(color.copy(alpha = .78f), 2.4.dp.toPx(), Offset(p.x * size.width, p.y * size.height))
            }
            drawCircle(marker, 14.dp.toPx(), Offset(point.x * size.width, point.y * size.height), style = Stroke(2.dp.toPx()))
        }
        if (enabled) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            fun move(to: Int) {
                val index = to.mod(places.size)
                val p = places[index]
                inspect(Offset(p.x, p.y), index)
            }
            Key(lang[InterfaceLabel.Previous]) { move(if (region < 0) -1 else region - 1) }
            Text(places.getOrNull(region)?.label ?: lang[InterfaceLabel.EarRegion], Modifier.weight(1f), color = lettering)
            Key(lang[InterfaceLabel.Next]) { move(region + 1) }
        }
    }
}
