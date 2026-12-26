package app.otohari.listening

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.*

@Composable
internal fun VisualChoices(
    player: LibraryPlayer, phoneMenu: Boolean = false,
    fullVisual: ((Visualizer) -> Unit)? = null,
    open: (() -> Unit)? = null
) {
    val language = LocalLanguage.current.active
    val mode by player.preferences.visualizer.collectAsState()
    var selecting by remember { mutableStateOf(false) }
    if (phoneMenu) {
        val value = if (fullVisual == null) mode.label(language) else language[InterfaceLabel.FullScreen]
        PlayerVisualizerRow(value) { selecting = true }
    } else MenuAction(true, R.drawable.oh_chart_no_axes_combined,
        if (open == null) "Visuals" else language[InterfaceLabel.PlaybackVisual],
        fullVisual == null && mode.audioReactive) { selecting = true }
    if (selecting) VisualizerPickerDialog(
        player, if (fullVisual == null) mode else Visualizer.None, fullVisual,
        onClose = { selecting = false }, onSelected = { open?.invoke() }
    )
}

// Artwork finishes belong to the layout editor. Every way into the live picker
// uses the same list as the next-style shortcut, including full-screen playback.
@Composable
private fun VisualizerPickerDialog(
    player: LibraryPlayer, mode: Visualizer, fullVisual: ((Visualizer) -> Unit)?,
    onClose: () -> Unit, onSelected: () -> Unit = {}
) {
    val language = LocalLanguage.current.active
    val palette by player.preferences.visualPalette.collectAsState()
    val speed by player.preferences.visualSpeed.collectAsState()
    var oldSchool by remember(mode) { mutableStateOf(mode in Visualizer.oldSchool) }
    var customize by remember { mutableStateOf(false) }
    fun choose(style: Visualizer) {
        if (fullVisual == null) player.preferences.setVisualizer(style)
        else {
            player.preferences.rememberSignal(style)
            fullVisual(style)
        }
        onClose()
        onSelected()
    }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.safeDrawingPadding().padding(14.dp).widthIn(max = 560.dp).heightIn(max = 760.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = panel,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(language[InterfaceLabel.PlaybackVisual], Modifier.weight(1f), color = lettering,
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    SubpageCircleButton(language[InterfaceLabel.Close], R.drawable.oh_x, click = onClose)
                }
                val labels = listOf(language[InterfaceLabel.VisualImmersive], language[InterfaceLabel.VisualOldSchool])
                if (LocalTelevision.current) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        labels.forEachIndexed { index, name ->
                            Key(name, oldSchool == (index == 1)) { oldSchool = index == 1 }
                        }
                    }
                } else SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    labels.forEachIndexed { index, name ->
                        SegmentedButton(
                            selected = oldSchool == (index == 1),
                            onClick = { oldSchool = index == 1 },
                            colors = phoneSegmentColors(),
                            shape = SegmentedButtonDefaults.itemShape(index, labels.size)
                        ) { Text(name) }
                    }
                }
                val scroll = key(oldSchool) { rememberScrollState() }
                Column(Modifier.weight(1f, fill = false).verticalScroll(scroll),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (fullVisual == null && mode.audioReactive) {
                        SecondaryButton({ choose(Visualizer.None) }, Modifier.fillMaxWidth()) {
                            Text(language[InterfaceLabel.VisualNone])
                        }
                    } else if (mode == Visualizer.None) {
                        Text(language[if (fullVisual != null) InterfaceLabel.VisualFull else InterfaceLabel.VisualReplace],
                            color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    SecondaryButton({ customize = !customize }, Modifier.fillMaxWidth()) {
                        Text(language[InterfaceLabel.VisualOptions], Modifier.weight(1f))
                        Icon(painterResource(R.drawable.oh_chevron_down), null,
                            Modifier.size(20.dp).rotate(if (customize) 180f else 0f))
                    }
                    if (customize) PaletteAndSpeedCard(palette, speed, player.preferences::setVisualPalette,
                        player.preferences::setVisualSpeed)
                    val columns = if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f) 1 else 2
                    val styles = if (oldSchool) Visualizer.oldSchool else Visualizer.immersive
                    for (pair in styles.chunked(columns)) {
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (style in pair) {
                                VisualPreviewCard(style, style.label(language), mode == style, lime,
                                    Modifier.weight(1f).fillMaxHeight()) { choose(style) }
                            }
                            if (pair.size < columns) Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteAndSpeedCard(
    palette: VisualPalette,
    speed: VisualSpeed,
    onSelectPalette: (VisualPalette) -> Unit,
    onSelectSpeed: (VisualSpeed) -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    val outline = MaterialTheme.colorScheme.outlineVariant
    Column(
        Modifier.fillMaxWidth()
            .phonePanel(phoneRaised, shape)
            .border(1.dp, outline.copy(alpha = 0.7f), shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        val language = LocalLanguage.current.active
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(language[InterfaceLabel.VisualPaletteName], color = muted, style = MaterialTheme.typography.labelSmall)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (option in VisualPalette.entries) {
                    val active = palette == option
                    FilterChip(
                        selected = active,
                        onClick = { onSelectPalette(option) },
                        label = { Text(option.title, maxLines = 1) },
                        leadingIcon = {
                            val primaryDot = option.primaryArgb?.let(::Color) ?: lime
                            val secondaryDot = option.secondaryArgb?.let(::Color)
                            Box(
                                Modifier.size(12.dp).clip(CircleShape)
                                    .background(
                                        if (secondaryDot != null) Brush.linearGradient(listOf(primaryDot, secondaryDot))
                                        else SolidColor(primaryDot)
                                    )
                                    .border(1.dp, (if (active) actionInk else lettering).copy(alpha = 0.25f), CircleShape)
                            )
                        },
                        colors = phoneChipColors(),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = active,
                            borderColor = outline.copy(alpha = 0.65f),
                            selectedBorderColor = actionFill
                        )
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(language[InterfaceLabel.VisualMotionSpeed], color = muted, style = MaterialTheme.typography.labelSmall)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                for (option in VisualSpeed.entries) {
                    val active = speed == option
                    FilterChip(
                        selected = active,
                        onClick = { onSelectSpeed(option) },
                        label = { Text(option.title, maxLines = 1) },
                        colors = phoneChipColors(),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = active,
                            borderColor = outline.copy(alpha = 0.65f),
                            selectedBorderColor = actionFill
                        )
                    )
                }
            }
        }
    }
}

@Composable
private fun VisualPreviewCard(
    style: Visualizer,
    title: String,
    selected: Boolean,
    accent: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val cardColor = if (selected) accent.copy(alpha = 0.12f).compositeOver(phoneRaised) else phoneRaised
    val borderColor = if (selected) accent else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
    Surface(
        onClick = onClick,
        modifier = modifier.semantics { this.selected = selected },
        shape = RoundedCornerShape(14.dp),
        color = cardColor,
        border = BorderStroke(if (selected) 2.dp else 1.dp, borderColor)
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(Modifier.fillMaxWidth().aspectRatio(1.6f).clip(RoundedCornerShape(10.dp))) {
                VisualPreviewSwatch(style)
                if (selected) {
                    Box(
                        Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp)
                            .background(actionFill, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(painterResource(R.drawable.oh_check), null, Modifier.size(14.dp), tint = actionInk)
                    }
                }
            }
            Text(title, color = if (selected) accent else lettering,
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun VisualPreviewSwatch(mode: Visualizer) {
    // Still frames from the shader. Never run a second GPU renderer in the picker.
    val assets = LocalContext.current.assets
    val preview by produceState<ImageBitmap?>(null, mode) {
        value = withContext(Dispatchers.IO) {
            try {
                assets.open("visuals/${mode.sceneIndex}.png").use { BitmapFactory.decodeStream(it)?.asImageBitmap() }
            } catch (_: java.io.IOException) { null }
        }
    }
    preview?.let { Image(it, null, Modifier.fillMaxSize().testTag("visual-preview"), contentScale = ContentScale.Crop) }
}

@Composable
internal fun FullVisual(account: DroppedNeedle.Session, library: LibraryPlayer, track: Track,
                        mode: Visualizer, playing: Boolean, active: Boolean, television: Boolean,
                        change: (Visualizer) -> Unit, close: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = close)
    val language = LocalLanguage.current.active
    val activeMode = mode.signal(library.preferences.lastSignal)
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                PlayerVisual(account, library, track, activeMode, Modifier.aspectRatio(1f), active, fullVisual = change)
            }
            Text(track.title, Modifier.padding(top = 12.dp), color = lettering, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, fontSize = 20.sp,
                fontWeight = FontWeight.Bold)
            Text(track.artist, color = muted, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EntryKey(language[InterfaceLabel.Close], television, click = close)
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                LabeledKey(language[InterfaceLabel.VisualNext], language[InterfaceLabel.VisualNext] + " · " + activeMode.label(language), false) { change(activeMode.nextSignal) }
            }
            TransportKey(if (playing) language[InterfaceLabel.Pause] else language[InterfaceLabel.Play],
                if (playing) Transport.Pause else Transport.Play, click = library::toggle)
        }
    }
}

@Composable
internal fun PlayerVisual(account: DroppedNeedle.Session, player: LibraryPlayer, track: Track, selected: Visualizer,
                          modifier: Modifier, active: Boolean, interactive: Boolean = true, artwork: PlayerTile? = null,
                          fullVisual: ((Visualizer) -> Unit)? = null) {
    val language = LocalLanguage.current.active
    val layout = if (selected == Visualizer.None) artwork?.artwork else null
    val mode = (layout?.mode(artwork?.playerFinish) ?: selected).upgraded
    if (mode == Visualizer.None || !active) {
        Cover(account, track, modifier, player.downloads)
        return
    }
    if (!mode.audioReactive) {
        MechanicalArtwork(account, player, track, mode, modifier, interactive, layout)
        return
    }
    val surface = if (interactive && !LocalTelevision.current) {
        var selecting by remember(player, mode) { mutableStateOf(false) }
        if (selecting) VisualizerPickerDialog(player, mode, fullVisual, onClose = { selecting = false })
        // Observe the hold without taking the initial touch from track or queue swipes.
        modifier.pointerInput(mode, track.id) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                held.consume()
                selecting = true
            }
        }.semantics {
            onLongClick(language[InterfaceLabel.PlaybackVisual]) { selecting = true; true }
        }
    } else modifier
    LiveCanvasVisualizer(account, player, track, mode, surface, language)
}

/** Audio-time peak caps, shared by all bands regardless of the display refresh rate. */
internal class VisualBandPeaks {
    private val peaks = FloatArray(8)
    private val remaining = FloatArray(8)

    fun reset() {
        peaks.fill(0f)
        remaining.fill(0f)
    }

    fun step(bands: FloatArray, dt: Float, reducedMotion: Boolean): FloatArray {
        for (i in peaks.indices) {
            val level = bands[i]
            if (reducedMotion || level >= peaks[i]) {
                peaks[i] = level
                remaining[i] = if (reducedMotion) 0f else .18f
            } else {
                val decayTime = (dt - remaining[i]).coerceAtLeast(0f)
                remaining[i] = (remaining[i] - dt).coerceAtLeast(0f)
                peaks[i] = (peaks[i] - .62f * decayTime).coerceAtLeast(level)
            }
        }
        return peaks.copyOf()
    }
}

internal class LiveVisualFrame(
    val bands: FloatArray = FloatArray(8),
    val bars: FloatArray = FloatArray(24),
    val peaks: FloatArray = FloatArray(24),
    val trails: List<FloatArray> = emptyList(),
    val historyRows: List<FloatArray> = emptyList(),
    val phase: Float = 0f,
    val time: Float = 0f,
    val bass: Float = 0f,
    val mid: Float = 0f,
    val treble: Float = 0f,
    val energy: Float = 0f,
    val centroid: Float = 0.5f,
    val beatPulse: Float = 0f,
    val reducedMotion: Boolean = false,
    val heldBands: FloatArray = bands
)

@Composable
private fun LiveCanvasVisualizer(
    account: DroppedNeedle.Session,
    player: LibraryPlayer,
    track: Track,
    mode: Visualizer,
    modifier: Modifier,
    language: AppLanguage
) {
    val activeMode = mode.upgraded
    val accelerated = LocalView.current.isHardwareAccelerated
    var useGpu by remember(activeMode, accelerated) { mutableStateOf(accelerated) }
    var frame by remember(activeMode, track) { mutableStateOf<LiveVisualFrame?>(null) }
    var unavailable by remember(activeMode, track) { mutableStateOf(false) }
    var paused by remember(activeMode, track) { mutableStateOf(false) }
    val accent = lime
    val visualPalette by player.preferences.visualPalette.collectAsState()
    val visualSpeed by player.preferences.visualSpeed.collectAsState()
    val currentSpeed by rememberUpdatedState(visualSpeed)

    LaunchedEffect(player, activeMode, track) {
        val smoothedBands = FloatArray(8)
        val bandPeaks = VisualBandPeaks()
        val bars = FloatArray(24)
        val peaks = FloatArray(24)
        val peakHold = FloatArray(24)
        val peakVelocity = FloatArray(24)
        val history = ArrayDeque<FloatArray>()
        var phase = 0f
        var time = 0f
        var prevBass = 0f
        var beatPulse = 0f
        var waitingMs = 0f
        var lastNanos = 0L

        fun resetState() {
            smoothedBands.fill(0f)
            bandPeaks.reset()
            bars.fill(0f)
            peaks.fill(0f)
            peakHold.fill(0f)
            peakVelocity.fill(0f)
            history.clear()
            prevBass = 0f
            beatPulse = 0f
            frame = null
        }

        fun step(values: DoubleArray, dt: Float, reduced: Boolean) {
            for (i in 0 until 8) {
                val target = values[i].toFloat().coerceIn(0f, 1f)
                smoothedBands[i] = if (reduced) target else {
                    val rate = if (target > smoothedBands[i]) 0.48f else 0.18f
                    smoothedBands[i] + (target - smoothedBands[i]) * (1f - (1f - rate).pow((dt * 60f).coerceIn(0.25f, 4f)))
                }
            }
            for (i in 0 until 24) {
                val pos = (i / 23f) * 7f
                val left = pos.toInt().coerceIn(0, 6)
                val u = pos - left
                val smoothU = u * u * (3f - 2f * u)
                val level = (smoothedBands[left] + (smoothedBands[left + 1] - smoothedBands[left]) * smoothU)
                    .pow(1.12f).coerceIn(0f, 1f)
                bars[i] = level
                if (reduced) {
                    peaks[i] = level
                } else if (level >= peaks[i]) {
                    peaks[i] = level
                    peakHold[i] = 0.22f
                    peakVelocity[i] = 0f
                } else if (peakHold[i] > 0f) {
                    peakHold[i] = (peakHold[i] - dt).coerceAtLeast(0f)
                } else {
                    peakVelocity[i] += 1.9f * dt
                    peaks[i] = (peaks[i] - peakVelocity[i] * dt).coerceAtLeast(level)
                }
            }
            history.addFirst(smoothedBands.copyOf())
            while (history.size > if (reduced) 1 else 26) history.removeLast()
            val bass = (smoothedBands[0] + smoothedBands[1]) * 0.5f
            val mid = (smoothedBands[2] + smoothedBands[3] + smoothedBands[4]) / 3f
            val treble = (smoothedBands[5] + smoothedBands[6] + smoothedBands[7]) / 3f
            val energy = (bass * 0.45f + mid * 0.35f + treble * 0.20f).coerceIn(0f, 1f)
            var weightSum = 0f
            var weightedPos = 0f
            for (b in 0 until 8) {
                val wBand = smoothedBands[b]
                weightSum += wBand
                weightedPos += wBand * (b / 7f)
            }
            val centroid = if (weightSum > 0.001f) (weightedPos / weightSum).coerceIn(0f, 1f) else 0.5f
            val kick = ((bass - prevBass) * 3.4f).coerceIn(0f, 1f)
            prevBass = bass
            beatPulse = if (reduced) (bass * 0.7f) else max(beatPulse * (1f - dt * 4.5f).coerceIn(0f, 1f), kick)
            if (!reduced) {
                val speedScale = currentSpeed.multiplier
                phase = (phase + dt * speedScale * (1.1f + 2.6f * energy)) % (PI.toFloat() * 200f)
                time += dt * speedScale * (0.66f + 0.78f * energy + 0.34f * beatPulse)
            }
            frame = LiveVisualFrame(
                bands = smoothedBands.copyOf(),
                bars = bars.copyOf(),
                peaks = peaks.copyOf(),
                trails = history.take(6),
                historyRows = history.toList(),
                phase = phase,
                time = time,
                bass = bass,
                mid = mid,
                treble = treble,
                energy = energy,
                centroid = centroid,
                beatPulse = beatPulse,
                reducedMotion = reduced,
                heldBands = bandPeaks.step(smoothedBands, dt, reduced)
            )
        }

        try {
            while (true) {
                val reduced = coroutineContext[MotionDurationScale]?.scaleFactor == 0f
                paused = !player.player.isPlaying
                if (paused) {
                    player.stopVisuals()
                    resetState()
                    waitingMs = 0f
                    unavailable = false
                    lastNanos = 0L
                    delay(300)
                    continue
                }
                val values = player.visualSample(true)?.takeIf {
                    it.size == 8 && it.all { v -> v.isFinite() && v in 0.0..1.0 }
                }
                if (values == null) {
                    // Keep the context and its last frame through short gaps between audio callbacks.
                    if (waitingMs >= 250f) resetState()
                    waitingMs += 125f
                    unavailable = waitingMs >= 1600f
                    lastNanos = 0L
                    delay(125)
                    continue
                }
                unavailable = false
                waitingMs = 0f
                if (reduced) {
                    step(values, 0.5f, reduced = true)
                    lastNanos = 0L
                    delay(500)
                } else {
                    withFrameNanos { now ->
                        // Keep a stable animation budget on high refresh rate displays.
                        if (lastNanos != 0L && now - lastNanos < 15_000_000L) return@withFrameNanos
                        val dt = if (lastNanos == 0L) 1f / 60f else ((now - lastNanos) / 1e9f).coerceIn(0.004f, 0.08f)
                        lastNanos = now
                        step(values, dt, reduced = false)
                    }
                }
            }
        } finally {
            player.stopVisuals()
        }
    }

    val fallback = activeMode.canvasStyle
    val backdrop = vibeBackdrop(fallback)
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(backdrop)
            .semantics { contentDescription = activeMode.label(language) },
        contentAlignment = Alignment.Center
    ) {
        val current = frame
        if (paused || unavailable || current == null) {
            Cover(account, track, Modifier.fillMaxSize(), player.downloads)
            if (unavailable) {
                Text(
                    language[InterfaceLabel.VisualMissing],
                    Modifier.align(Alignment.BottomCenter).background(Color.Black.copy(alpha = .8f)).padding(8.dp),
                    color = Color.White,
                    fontSize = 13.sp
                )
            }
        } else if (useGpu) {
            key(activeMode, track.id) {
                var ready by remember { mutableStateOf(false) }
                if (!ready) VisualPreviewSwatch(activeMode)
                AndroidView(
                    factory = { context ->
                        VisualSceneView(context, activeMode.sceneIndex, onReady = { ready = true },
                            onFailure = { useGpu = false })
                    },
                    modifier = Modifier.fillMaxSize(),
                    update = { it.present(current, visualPalette, accent.toArgb()) }
                )
            }
        } else {
            Canvas(Modifier.fillMaxSize()) {
                when (fallback) {
                    Visualizer.WinampBars -> drawWinampBars(current, accent, visualPalette)
                    Visualizer.PhosphorScope -> drawPhosphorScope(current, visualPalette)
                    Visualizer.PlasmaFlow -> drawPlasmaFlow(current, accent, visualPalette)
                    Visualizer.AmbientHalo -> drawAmbientHalo(current, accent, visualPalette)
                    else -> drawVibeVisualizer(fallback, current, accent, visualPalette)
                }
            }
        }
    }
}

private fun DrawScope.drawWinampBars(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val palettePrimary = palette.primaryArgb?.let(::Color)
    val paletteSecondary = palette.secondaryArgb?.let(::Color)
    val paletteGlow = palette.glowArgb?.let(::Color)
    val padX = size.width * 0.06f
    val padTop = size.height * 0.11f
    val padBottom = size.height * 0.15f
    val chartW = size.width - padX * 2f
    val chartH = (size.height - padTop - padBottom).coerceAtLeast(1f)
    val count = frame.bars.size
    val slotW = chartW / count
    val barW = (slotW * 0.72f).coerceAtLeast(3f)
    val segments = 22
    val segStep = chartH / segments
    val segH = (segStep * 0.70f).coerceAtLeast(2f)

    // Subtle scanline backdrop
    for (s in 0 until segments) {
        val y = padTop + s * segStep
        drawLine(Color.White.copy(alpha = 0.025f), Offset(padX, y), Offset(size.width - padX, y), 1f)
    }

    for (i in 0 until count) {
        val x = padX + i * slotW + (slotW - barW) * 0.5f
        val litCount = (frame.bars[i] * segments).roundToInt().coerceIn(0, segments)
        for (seg in 0 until segments) {
            val y = padTop + chartH - (seg + 1) * segStep + (segStep - segH) * 0.5f
            val ratio = seg.toFloat() / (segments - 1)
            val color = if (palettePrimary != null && paletteSecondary != null && paletteGlow != null) {
                when {
                    ratio >= 0.78f -> paletteGlow
                    ratio >= 0.54f -> lerp(palettePrimary, paletteGlow, (ratio - 0.54f) / 0.24f)
                    else -> lerp(paletteSecondary, palettePrimary, ratio / 0.54f)
                }
            } else {
                when {
                    ratio >= 0.78f -> Color(0xffff4757)
                    ratio >= 0.54f -> lerp(Color(0xffffb324), Color(0xffff5f38), (ratio - 0.54f) / 0.24f)
                    else -> lerp(Color(0xff2ee660), lerp(Color(0xffd7f542), accent, 0.22f), ratio / 0.54f)
                }
            }
            if (seg < litCount) {
                drawRoundRect(color.copy(alpha = 0.22f), Offset(x - 1.5f, y - 1f), Size(barW + 3f, segH + 2f), CornerRadius(2f))
                drawRoundRect(color, Offset(x, y), Size(barW, segH), CornerRadius(1.5f))
            } else {
                drawRoundRect(Color.White.copy(alpha = 0.045f), Offset(x, y), Size(barW, segH), CornerRadius(1.5f))
            }
        }
        val peakSeg = (frame.peaks[i] * (segments - 1)).coerceIn(0f, (segments - 1).toFloat())
        val peakY = padTop + chartH - (peakSeg + 1f) * segStep + (segStep - segH) * 0.5f
        val peakColor = paletteGlow?.let { lerp(Color(0xfff1f6ff), it, 0.35f) } ?: Color(0xfff1f6ff)
        drawRoundRect(peakColor, Offset(x, peakY), Size(barW, (segH * 0.85f).coerceAtLeast(2.5f)), CornerRadius(1.5f))
    }
    drawLine(Color.White.copy(alpha = 0.16f), Offset(padX, padTop + chartH + 4f), Offset(size.width - padX, padTop + chartH + 4f), 1.5f)
}

private fun DrawScope.drawPhosphorScope(frame: LiveVisualFrame, palette: VisualPalette) {
    val palettePrimary = palette.primaryArgb?.let(::Color)
    val paletteSecondary = palette.secondaryArgb?.let(::Color)
    val paletteGlow = palette.glowArgb?.let(::Color)
    val padX = size.width * 0.06f
    val padY = size.height * 0.12f
    val w = size.width - padX * 2f
    val h = size.height - padY * 2f
    val cy = size.height * 0.5f
    val gridColor = (paletteSecondary ?: Color(0xff1e5238)).copy(alpha = if (paletteSecondary != null) 0.22f else 0.36f)
    val axisColor = (palettePrimary ?: Color(0xff2c7a52)).copy(alpha = if (palettePrimary != null) 0.36f else 0.5f)
    val lissajousColor = paletteSecondary ?: Color(0xff2ce68a)
    val bloomColor = paletteGlow ?: Color(0xff24f08c)
    val beamColor = palettePrimary ?: Color(0xff42ffa0)
    val coreColor = paletteGlow?.let { lerp(Color(0xfff4f8eb), it, 0.28f) } ?: Color(0xffd8ffeb)
    val trailColor = paletteSecondary ?: Color(0xff19a660)

    // CRT graticule
    for (step in 1..7) {
        val gx = padX + w * (step / 8f)
        drawLine(gridColor, Offset(gx, padY), Offset(gx, size.height - padY), 1f)
    }
    for (step in 1..5) {
        val gy = padY + h * (step / 6f)
        drawLine(gridColor, Offset(padX, gy), Offset(size.width - padX, gy), 1f)
    }
    drawLine(axisColor, Offset(padX, cy), Offset(size.width - padX, cy), 1.2f)

    // Lissajous ambient loop behind waveform
    val lissajous = Path()
    val rx = w * (0.14f + 0.18f * frame.bass)
    val ry = h * (0.14f + 0.22f * frame.mid)
    for (i in 0..72) {
        val t = (i / 72f) * PI.toFloat() * 2f
        val lx = size.width * 0.5f + sin(t * 2f + frame.phase * 0.7f) * rx
        val ly = cy + sin(t * 3f + frame.treble * 2.2f + frame.phase * 0.45f) * ry
        if (i == 0) lissajous.moveTo(lx, ly) else lissajous.lineTo(lx, ly)
    }
    drawPath(lissajous, lissajousColor.copy(alpha = 0.14f + 0.14f * frame.energy), style = Stroke(3.5f))

    // Phosphor waveform + decaying trails
    val samples = 96
    for (age in frame.trails.indices.reversed()) {
        val bands = frame.trails[age]
        val decay = (1f - age / 6f).coerceIn(0.15f, 1f)
        val path = Path()
        for (i in 0..samples) {
            val t = i / samples.toFloat()
            val x = padX + t * w
            val window = sin(t * PI).toFloat().pow(0.45f)
            var signal = 0f
            for (b in 0 until 8) {
                val freq = 1.5f + b * 1.45f
                val amp = bands[b] * (0.44f - b * 0.032f)
                signal += sin(t * PI.toFloat() * 2f * freq + frame.phase * (1f + b * 0.18f) - age * 0.35f) * amp
            }
            val y = (cy - signal * window * (h * 0.38f)).coerceIn(padY, size.height - padY)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (age == 0) {
            drawPath(path, bloomColor.copy(alpha = 0.22f), style = Stroke(12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, beamColor.copy(alpha = 0.72f), style = Stroke(4.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, coreColor, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        } else {
            drawPath(path, trailColor.copy(alpha = decay * 0.32f), style = Stroke(2.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

private fun DrawScope.drawPlasmaFlow(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val primary = palette.primaryArgb?.let(::Color) ?: accent
    val secondary = palette.secondaryArgb?.let(::Color)
    val glow = palette.glowArgb?.let(::Color)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val minDim = size.minDimension

    // Multi-layered swirling plasma color fields
    val orb1 = Offset(cx + cos(frame.phase * 0.55f) * minDim * 0.22f, cy + sin(frame.phase * 0.42f) * minDim * 0.18f)
    val orb2 = Offset(cx + cos(frame.phase * 0.38f + 2.1f) * minDim * 0.24f, cy + sin(frame.phase * 0.62f + 1.1f) * minDim * 0.20f)
    val orb3 = Offset(cx + sin(frame.phase * 0.48f + 4.0f) * minDim * 0.18f, cy + cos(frame.phase * 0.51f + 3.0f) * minDim * 0.22f)

    drawCircle(
        Brush.radialGradient(listOf((glow ?: Color(0xff9333ea)).copy(alpha = 0.38f + frame.bass * 0.32f), Color.Transparent), orb1, minDim * (0.45f + frame.bass * 0.25f)),
        minDim * (0.45f + frame.bass * 0.25f),
        orb1
    )
    drawCircle(
        Brush.radialGradient(listOf((secondary ?: Color(0xff06b6d4)).copy(alpha = 0.34f + frame.mid * 0.30f), Color.Transparent), orb2, minDim * (0.42f + frame.mid * 0.24f)),
        minDim * (0.42f + frame.mid * 0.24f),
        orb2
    )
    drawCircle(
        Brush.radialGradient(listOf(primary.copy(alpha = 0.28f + frame.treble * 0.30f), Color.Transparent), orb3, minDim * (0.38f + frame.treble * 0.24f)),
        minDim * (0.38f + frame.treble * 0.24f),
        orb3
    )

    // Harmonic MilkDrop-style ribbons
    val ribbonColors = if (secondary != null && glow != null) {
        listOf(
            listOf(secondary, glow, primary),
            listOf(primary, lerp(primary, secondary, 0.5f), secondary),
            listOf(glow, primary, secondary)
        )
    } else {
        listOf(
            listOf(Color(0xff38bdf8), Color(0xffa855f7), Color(0xfff472b6)),
            listOf(primary, Color(0xff52f6b9), Color(0xff38bdf8)),
            listOf(Color(0xffff8a65), Color(0xfff472b6), Color(0xff818cf8))
        )
    }
    val points = 72
    for (layer in 0..2) {
        val path = Path()
        val baseY = size.height * (0.58f - layer * 0.11f)
        for (i in 0..points) {
            val t = i / points.toFloat()
            val x = t * size.width
            val bandIdx = (t * 7f).toInt().coerceIn(0, 7)
            val amp = minDim * (0.08f + frame.bands[bandIdx] * 0.18f + frame.bass * 0.08f)
            val y = (baseY +
                sin(t * PI.toFloat() * (2.5f + layer) + frame.phase * (0.85f + layer * 0.2f)) * amp +
                cos(t * PI.toFloat() * (5f + layer * 2) - frame.phase * 1.3f) * amp * 0.45f)
                .coerceIn(minDim * 0.08f, size.height * 0.90f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val brush = Brush.horizontalGradient(ribbonColors[layer])
        drawPath(path, brush, alpha = 0.20f, style = Stroke(14f - layer * 2f, cap = StrokeCap.Round))
        drawPath(path, brush, alpha = 0.85f - layer * 0.15f, style = Stroke(3.6f - layer * 0.5f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.drawAmbientHalo(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val primary = palette.primaryArgb?.let(::Color) ?: accent
    val secondary = palette.secondaryArgb?.let(::Color) ?: Color(0xff74f9eb)
    val glow = palette.glowArgb?.let(::Color) ?: primary
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val c = Offset(cx, cy)
    val maxR = size.minDimension * 0.44f

    // Soft central breathing glow
    val coreR = maxR * (0.48f + 0.36f * frame.bass)
    drawCircle(
        Brush.radialGradient(listOf(glow.copy(alpha = 0.32f + 0.25f * frame.energy), Color.Transparent), c, coreR * 1.4f),
        coreR * 1.4f,
        c
    )

    // Radial petal contour driven by 8 bands
    val steps = 96
    val petalPath = Path()
    for (i in 0..steps) {
        val t = i / steps.toFloat()
        val angle = t * PI.toFloat() * 2f - PI.toFloat() * 0.5f
        val pos = t * 8f
        val left = pos.toInt() % 8
        val u = pos - pos.toInt()
        val band = frame.bands[left] + (frame.bands[(left + 1) % 8] - frame.bands[left]) * (u * u * (3f - 2f * u))
        val petalWave = sin(angle * 8f + frame.phase * 0.6f) * (maxR * 0.045f * (0.4f + frame.treble))
        val r = (maxR * (0.38f + 0.24f * frame.bass + 0.28f * band) + petalWave).coerceIn(maxR * 0.2f, maxR * 0.96f)
        val x = cx + cos(angle) * r
        val y = cy + sin(angle) * r
        if (i == 0) petalPath.moveTo(x, y) else petalPath.lineTo(x, y)
    }
    petalPath.close()
    drawPath(petalPath, primary.copy(alpha = 0.14f + 0.10f * frame.energy))
    drawPath(petalPath, glow.copy(alpha = 0.26f), style = Stroke(12f))
    drawPath(petalPath, primary.copy(alpha = 0.92f), style = Stroke(2.8f))

    // Concentric breathing rings
    val ringRadii = floatArrayOf(
        maxR * (0.24f + 0.10f * frame.bass),
        maxR * (0.46f + 0.12f * frame.mid),
        maxR * (0.70f + 0.14f * frame.treble),
        maxR * (0.88f + 0.10f * frame.energy)
    )
    for (idx in ringRadii.indices) {
        val alpha = (0.82f - idx * 0.18f).coerceIn(0.18f, 0.9f)
        val ringColor = if (idx % 2 == 0) primary else lerp(primary, secondary, 0.45f)
        drawCircle(ringColor.copy(alpha = alpha), ringRadii[idx], c, style = Stroke(3.2f - idx * 0.5f))
    }
}
