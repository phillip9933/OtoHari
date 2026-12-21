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
internal fun VisualChoices(player: LibraryPlayer, phoneMenu: Boolean = false,
                           fullVisual: ((Visualizer) -> Unit)? = null, open: (() -> Unit)? = null) {
    val language = LocalLanguage.current.active
    val mode by player.preferences.visualizer.collectAsState()
    val spinCD by player.preferences.spinCD.collectAsState()
    val speed by player.preferences.recordSpeed.collectAsState()
    var speeds by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    MenuAction(!phoneMenu, R.drawable.oh_chart_no_axes_combined,
        if (open == null) "Visuals" else language[InterfaceLabel.PlaybackVisual], fullVisual == null && mode != Visualizer.None) { selecting = true }
    if (speeds) AlertDialog(
        onDismissRequest = { speeds = false }, title = { Text(language[InterfaceLabel.VisualSpeed]) },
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
        confirmButton = { Key(language[InterfaceLabel.Back]) { speeds = false } }
    ) else if (selecting) AlertDialog(
        onDismissRequest = { selecting = false },
        title = { Text(language[InterfaceLabel.PlaybackVisual]) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (fullVisual == null && mode.turntable) Key(language[InterfaceLabel.VisualSpeed] + " · " + speed.title) { speeds = true }
                if (fullVisual != null) Text(language[InterfaceLabel.VisualFull], color = muted)
                else if (mode != Visualizer.None) Text(language[InterfaceLabel.VisualReplace], color = muted)
                if (fullVisual == null && mode.disc) Key((if (spinCD) "✓  " else "") + language[InterfaceLabel.VisualSpin], spinCD) {
                    player.preferences.setSpinCD(!spinCD)
                }
                val choices = Visualizer.entries.filter { it.audioReactive }
                val styles = if (fullVisual != null) choices else listOf(Visualizer.None) + choices +
                    Visualizer.entries.filter { !it.audioReactive && it != Visualizer.None }
                styles.forEach { style ->
                    if (style == choices.first()) Text(language[InterfaceLabel.VisualLive], color = muted)
                    if (style == Visualizer.Walnut) Text(language[InterfaceLabel.VisualDecks], color = muted)
                    val selected = fullVisual == null && mode == style
                    Key((if (selected) "✓  " else "") + style.label(language), selected) {
                        if (fullVisual != null) {
                            player.preferences.rememberSignal(style)
                            fullVisual(style)
                        } else player.preferences.setVisualizer(style)
                        selecting = false
                        open?.invoke()
                    }
                }
            }
        },
        confirmButton = { Key(language[InterfaceLabel.Close]) { selecting = false } }
    )
}

@Composable
internal fun FullVisual(account: DroppedNeedle.Session, library: LibraryPlayer, track: Track,
                        mode: Visualizer, playing: Boolean, active: Boolean, television: Boolean,
                        change: (Visualizer) -> Unit, close: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = close)
    val language = LocalLanguage.current.active
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                PlayerVisual(account, library, track, mode, Modifier.aspectRatio(1f), active)
            }
            Text(track.title, Modifier.padding(top = 12.dp), color = lettering, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontSize = 20.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
            Text(track.artist, color = muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EntryKey(language[InterfaceLabel.Close], television, click = close)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                LabeledKey(mode.label(language) + "  ›", language[InterfaceLabel.VisualNext] + " · " + mode.label(language), false) { change(mode.nextSignal) }
            }
            TransportKey(if (playing) language[InterfaceLabel.Pause] else language[InterfaceLabel.Play],
                if (playing) Transport.Pause else Transport.Play, click = library::toggle)
        }
    }
}

@Composable
internal fun PlayerVisual(account: DroppedNeedle.Session, player: LibraryPlayer, track: Track, selected: Visualizer,
                          modifier: Modifier, active: Boolean, interactive: Boolean = true, artwork: PlayerTile? = null) {
    val language = LocalLanguage.current.active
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
        .semantics { contentDescription = mode.label(language) }, contentAlignment = Alignment.Center) {
        if (paused || unavailable) {
            Cover(account, track, Modifier.fillMaxSize(), player.downloads)
            if (unavailable) Text(language[InterfaceLabel.VisualMissing], Modifier.align(Alignment.BottomCenter)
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
            Text(mode.label(language), Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), color = Color(0xffd2daed), fontSize = 13.sp)
        }
    }
}
