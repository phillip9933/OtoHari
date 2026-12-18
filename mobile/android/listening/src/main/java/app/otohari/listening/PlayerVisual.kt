package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.delay

@Composable
internal fun VisualChoices(player: LibraryPlayer, compact: Boolean = false, phoneMenu: Boolean = false, open: (() -> Unit)? = null) {
    val mode by player.preferences.visualizer.collectAsState()
    val spinCD by player.preferences.spinCD.collectAsState()
    val speed by player.preferences.recordSpeed.collectAsState()
    var speeds by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    val deck = LocalDeckKey.current
    if (deck != null) TransportKey("Playback visualizer", Transport.Visuals, active = mode != Visualizer.None,
        glyph = deck.tile?.iconSize) { selecting = true }
    else if (LocalPhoneGridButton.current != null) TransportKey("Visuals", Transport.Visuals, active = mode != Visualizer.None) { selecting = true }
    else if (compact) PlaybackIcon("Visuals", R.drawable.oh_audio_lines, active = mode != Visualizer.None) { selecting = true }
    else MenuAction(!phoneMenu, R.drawable.oh_chart_no_axes_combined, if (open == null) "Visuals" else "Playback visualizer", mode != Visualizer.None) { selecting = true }
    if (speeds) AlertDialog(
        onDismissRequest = { speeds = false }, title = { Text("Record speed") },
        text = {
            val scroll = androidx.compose.foundation.lazy.rememberLazyListState(
                initialFirstVisibleItemIndex = (RecordSpeed.choices.indexOf(speed) - 2).coerceAtLeast(0))
            androidx.compose.foundation.lazy.LazyColumn(Modifier.width(264.dp).height(300.dp), state = scroll) {
                items(RecordSpeed.choices.size) { i ->
                    val option = RecordSpeed.choices[i]
                    Key((if (option == speed) "✓  " else "") + option.title, option == speed) {
                        player.preferences.setRecordSpeed(option)
                        speeds = false
                        selecting = false
                        open?.invoke()
                    }
                }
            }
        },
        confirmButton = { Key("Back") { speeds = false } }
    ) else if (selecting) AlertDialog(
        onDismissRequest = { selecting = false },
        title = { Text("Playback visualizer") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (mode.turntable) Key("Record speed · " + speed.title) { speeds = true }
                if (mode != Visualizer.None) Text("Overrides the artwork in your player layout.", color = muted)
                if (mode.disc) Key(if (spinCD) "Spin CD · On" else "Spin CD · Off", spinCD) {
                    player.preferences.setSpinCD(!spinCD)
                }
                Visualizer.entries.forEach { style ->
                    Key((if (mode == style) "✓  " else "") + style.title, mode == style) {
                        player.preferences.setVisualizer(style)
                        selecting = false
                        open?.invoke()
                    }
                }
            }
        },
        confirmButton = { Key("Close") { selecting = false } }
    )
}

@Composable
internal fun PlayerVisual(account: DroppedNeedle.Session, player: LibraryPlayer, track: Track, selected: Visualizer,
                          modifier: Modifier, active: Boolean, interactive: Boolean = true, artwork: PlayerTile? = null) {
    val layout = if (selected == Visualizer.None) artwork?.artwork else null
    val mode = layout?.mode(artwork?.playerFinish) ?: selected
    if (mode == Visualizer.None || !active) {
        Cover(account, track, modifier, player.downloads)
        return
    }
    if (!mode.audioReactive) {
        MechanicalArtwork(account, player, track, mode, modifier, interactive, layout)
        return
    }
    val paths = remember(mode, track) { mutableStateOf(emptyList<LightPath>()) }
    var unavailable by remember(mode, track) { mutableStateOf(false) }
    var paused by remember(mode, track) { mutableStateOf(false) }
    LaunchedEffect(player, mode, track) {
        val trace = VisualTrace(mode)
        var waiting = 0
        try {
            while (true) {
                paused = !player.player.isPlaying
                if (paused) player.stopVisuals()
                val values = if (paused) null else player.visualSample(mode.bands)
                trace.sample(values)
                if (trace.size == 0) {
                    paths.value = emptyList()
                    waiting = if (paused) 0 else waiting + 125
                    unavailable = waiting >= 1600
                    delay(if (paused) 300 else 125)
                } else {
                    unavailable = false
                    waiting = 0
                    val reduced = coroutineContext[MotionDurationScale]?.scaleFactor == 0f
                    if (!reduced) {
                        paths.value = trace.paths(0.6)
                        delay(60)
                    }
                    paths.value = trace.paths()
                    delay(if (reduced) 500 else 65)
                }
            }
        } finally { player.stopVisuals() }
    }
    val brushes = remember {
        Light.entries.associateWith { light ->
            Brush.horizontalGradient(light.colors.map { Color(it or 0xff000000.toInt()) }, 65f, 935f)
        }
    }
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xff070b15))
        .semantics { contentDescription = mode.title }, contentAlignment = Alignment.Center) {
        if (paused || unavailable) {
            Cover(account, track, Modifier.fillMaxSize(), player.downloads)
            if (unavailable) Text("Audio levels unavailable", Modifier.align(Alignment.BottomCenter)
                .background(Color.Black.copy(alpha = .8f)).padding(8.dp), color = Color.White, fontSize = 13.sp)
        } else {
            Canvas(Modifier.fillMaxSize()) {
                val unit = size.minDimension / 1000f
                scale(unit, unit, Offset.Zero) {
                    for (line in paths.value) {
                        val brush = brushes.getValue(line.light)
                        val path = Path()
                        line.points.forEachIndexed { index, point ->
                            if (index == 0) path.moveTo(point.x.toFloat(), point.y.toFloat())
                            else path.lineTo(point.x.toFloat(), point.y.toFloat())
                        }
                        val width = line.width.toFloat()
                        val opacity = line.alpha.toFloat()
                        val dash = line.dash.toFloat()
                        val effect = if (dash == 0f) null else PathEffect.dashPathEffect(floatArrayOf(.68f * dash, .32f * dash))
                        if (line.light != Light.White) drawPath(path, brush, opacity * .105f, style = Stroke(width + 16f))
                        drawPath(path, brush, opacity, style = Stroke(width, pathEffect = effect))
                        if (line.fill > 0) {
                            line.base?.let { base ->
                                path.lineTo(line.points.last().x.toFloat(), base.toFloat())
                                path.lineTo(line.points.first().x.toFloat(), base.toFloat())
                            }
                            path.close()
                            drawPath(path, brush, line.fill.toFloat())
                        }
                    }
                }
            }
            if (mode == Visualizer.Stereo) {
                Text("L", Modifier.align(Alignment.TopStart).fillMaxHeight(.79f).wrapContentHeight().padding(start = 12.dp), color = Color.White)
                Text("R", Modifier.align(Alignment.BottomStart).fillMaxHeight(.79f).wrapContentHeight().padding(start = 12.dp), color = Color.White)
            }
            Text(mode.title, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), color = Color(0xffd2daed), fontSize = 13.sp)
        }
    }
}
