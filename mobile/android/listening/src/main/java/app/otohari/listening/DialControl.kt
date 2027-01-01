package app.otohari.listening

import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import kotlin.math.*

internal data class PlayerControlColors(val face: Color, val indicator: Color)

// A missing mode is the hardware finish. Theme and partial custom pairs follow
// the resolved player colors, including artwork-derived foreground/background.
@Composable
internal fun PlayerTile.controlColors(): PlayerControlColors? {
    val look = appearance
    val mode = look.controlColorMode
    if (mode != "custom" && mode != "theme") return null
    val foreground = lettering
    val background = ink
    return remember(mode, look.controlFaceColor, look.controlIndicatorColor, foreground, background) {
        fun resolve(hex: String?, fallback: Color): Color {
            if (mode != "custom" || hex == null || !hex.startsWith('#') || hex.length != 7) return fallback
            return hex.drop(1).toIntOrNull(16)?.let(::rgb) ?: fallback
        }
        PlayerControlColors(resolve(look.controlFaceColor, foreground), resolve(look.controlIndicatorColor, background))
    }
}

@Composable
internal fun DialFace(tile: PlayerTile, fraction: Float, caption: String, modifier: Modifier = Modifier) {
    val controls = tile.controlColors()
    val accent = controls?.indicator ?: lime
    val base = ink
    val face = panel
    val ticks = tile.knobStyle == "listening-room"
    val progress = fraction.coerceIn(0f, 1f)
    if (LocalClassicWalnut.current != null && tile.field == PlayerField.Volume && tile.knobStyle == null && controls == null) {
        ClassicVolume(tile, progress, caption, modifier)
        return
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val sizing = if (tile.appearance.iconMode == "fill") Modifier.aspectRatio(1f) else Modifier.size(tile.diameter.dp)
        BoxWithConstraints(sizing, contentAlignment = Alignment.Center) {
            val d = minOf(maxWidth, maxHeight).value
            Canvas(Modifier.fillMaxSize()) {
                val r = size.minDimension * .49f
                if (r <= 0f) return@Canvas
                fun point(angle: Float, radius: Float): Offset {
                    val a = Math.toRadians(angle.toDouble())
                    return center + Offset(cos(a).toFloat(), sin(a).toFloat()) * (r * radius)
                }
                val ring = if (ticks) .85f else .93f
                val origin = center - Offset(r * ring, r * ring)
                val bounds = Size(r * ring * 2, r * ring * 2)
                val stroke = Stroke(width = r * .065f, cap = StrokeCap.Round)
                if (controls != null) drawCircle(controls.face, r)
                else drawCircle(Brush.linearGradient(listOf(lerp(face, Color.White, .15f), base, face)), r * (ring - .09f))
                drawArc(accent.copy(alpha = .23f), 135f, 270f, false, origin, bounds, style = stroke)
                if (progress > 0) drawArc(accent, 135f, progress * 270, false, origin, bounds, style = stroke)
                if (ticks) for (i in 0..10) drawCircle(accent.copy(alpha = if (i <= progress * 10) 1f else .35f),
                    r * .028f, point(135f + 27 * i, .97f))
                val a = 135f + 270 * progress
                drawLine(accent, point(a, ring - .24f), point(a, ring - .11f), r * .07f, StrokeCap.Round)
            }
            if (!tile.knobOnly && d >= 32) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val lines = caption.split(" / ")
                if (d >= 80 && lines.size < 3) Text(if (tile.field == PlayerField.Volume) "VOL" else "SEEK",
                    fontSize = 10.sp, lineHeight = 12.sp, color = controls?.indicator ?: muted, maxLines = 1)
                val font = (d * (if (lines.size > 1) .135f else .18f)).coerceIn(8f, 21f)
                for (line in lines) Text(line, fontSize = font.sp, lineHeight = (font + 1).sp,
                    fontWeight = FontWeight.Bold, color = accent, maxLines = 1)
            }
        }
    }
}

@Composable
private fun TouchDial(tile: PlayerTile, progress: Float, caption: (Float) -> String, step: Float,
                      live: Boolean, change: (Float) -> Unit) {
    val current by rememberUpdatedState(progress)
    val update by rememberUpdatedState(change)
    val pulse by rememberUpdatedState(rememberPlayerPulse(tile))
    var pending by remember { mutableStateOf<Float?>(null) }
    val shown = pending ?: progress
    var focused by remember { mutableStateOf(false) }
    val label = caption(shown)
    val sizing = if (tile.appearance.iconMode == "fill") Modifier.aspectRatio(1f) else Modifier.size(maxOf(48, tile.diameter).dp)
    val modifier = sizing
        .onFocusChanged { focused = it.isFocused }
        .onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            val delta = when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> -step
                KeyEvent.KEYCODE_DPAD_RIGHT -> step
                else -> return@onPreviewKeyEvent false
            }
            if (key.action == KeyEvent.ACTION_DOWN) change((current + delta).coerceIn(0f, 1f))
            true
        }.focusable()
        .clearAndSetSemantics {
            contentDescription = tile.field.title
            stateDescription = label.ifEmpty { "${(shown * 100).roundToInt()}%" }
            progressBarRangeInfo = ProgressBarRangeInfo(shown, 0f..1f, if (live) 99 else 0)
            setProgress { change(it.coerceIn(0f, 1f)); true }
        }
        .pointerInput(tile) {
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                val dial = Dial(current.toDouble())
                fun turn(at: Offset): Float = dial.turn((at.x - size.width / 2f).toDouble(),
                    (at.y - size.height / 2f).toDouble()).toFloat()
                turn(down.position)
                // One detent every 15 degrees along the 270-degree sweep.
                var notch = (dial.value * 18).roundToInt()
                try {
                    val finished = drag(down.id) {
                        if (it.id == down.id) {
                            val value = turn(it.position)
                            val next = (dial.value * 18).roundToInt()
                            if (next != notch) {
                                notch = next
                                pulse()
                            }
                            pending = value
                            if (live) update(value)
                            it.consume()
                        }
                    }
                    if (finished && !live && abs(dial.value - dial.start) > .00001)
                        pending?.let(update)
                } finally { pending = null }
            }
        }
    Surface(shape = RoundedCornerShape(10.dp), color = if (focused) panel else Color.Transparent) {
        DialFace(tile, shown, label, modifier)
    }
}

@Composable
internal fun SeekDial(tile: PlayerTile, library: LibraryPlayer, television: Boolean, seekable: Boolean,
                      position: Long, length: Long) {
    val occurrence by library.occurrence.collectAsState()
    val token = occurrence
    val fraction = if (length > 0) (position.toFloat() / length).coerceIn(0f, 1f) else 0f
    val elapsed = tile.timeline.stamp(position, length)
    when {
        !seekable || length !in 1..604800000L -> DialFace(tile, fraction, elapsed, Modifier.semantics { disabled() })
        television -> Row {
            TelevisionSeek(library, fraction, elapsed, SeekStyle.Standard, fraction, PlaybackWaveform(), false, tile)
        }
        else -> key(token) {
            TouchDial(tile, fraction, { tile.timeline.stamp((it * length).toLong(), length) }, 5000f / length, false) { value ->
                if (library.occurrence.value == token) library.seekPosition((value * length).toLong())
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerVolume(library: LibraryPlayer, television: Boolean, tile: PlayerTile? = null) {
    val local by library.preferences.volume.collectAsState()
    val output = library.speakers?.state?.collectAsState()?.value
    val volume = if (output?.destination == null) local else output.volume
    if (volume == null) {
        Text("Use the speaker’s volume controls.", color = muted)
        return
    }
    val level = volume / 100f
    val rotary = tile?.takeIf { it.rotary == true }
    if (television) {
        TelevisionVolume(library, volume, tile)
    } else key(output?.generation) {
        if (rotary != null) {
            TouchDial(rotary, level, { "${(it * 100).roundToInt()}%" }, .01f, true) {
                library.setVolume((it * 100).roundToInt(), output?.generation)
            }
        } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val modifier = Modifier.weight(1f).semantics { contentDescription = "Player volume"; stateDescription = "$volume%" }
            val update: (Float) -> Unit = { library.setVolume((it * 100).roundToInt(), output?.generation) }
            if (tile?.controlColors() == null) Slider(level, update, modifier)
            else Slider(value = level, onValueChange = update, modifier = modifier,
                thumb = { Spacer(Modifier.size(18.dp)) },
                track = { Rail(SeekStyle.Standard, level, 0f, emptyList(), false, Modifier.fillMaxWidth(), tile = tile) })
            Text("$volume%", color = lime, maxLines = 1)
        }
    }
}

@Composable
private fun TelevisionVolume(library: LibraryPlayer, volume: Int, tile: PlayerTile?) {
    val rotary = tile?.takeIf { it.rotary == true }
    var open by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    if (rotary == null && tile?.controlColors() == null) Key("Player volume  ·  $volume%") { open = true }
    else Surface(onClick = { open = true }, shape = RoundedCornerShape(10.dp), color = when {
            focused -> lime
            rotary?.knobOnly == true -> Color.Transparent
            else -> panel
        },
        modifier = Modifier.onFocusChanged { focused = it.isFocused }
            .semantics { contentDescription = "Player volume, $volume%" }) {
        if (rotary != null) DialFace(rotary, volume / 100f, "$volume%", Modifier.padding(4.dp))
        else Rail(SeekStyle.Standard, volume / 100f, 0f, emptyList(), false, Modifier.fillMaxWidth().padding(horizontal = 10.dp), tile = tile)
    }
    if (!open) return
    val focus = remember { FocusRequester() }
    Dialog(onDismissRequest = { open = false }) {
        Surface(shape = RoundedCornerShape(20.dp), color = ink) {
            Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text("Player volume", style = MaterialTheme.typography.titleLarge, color = lime)
                Text("$volume%", style = MaterialTheme.typography.headlineLarge)
                Rail(SeekStyle.Standard, volume / 100f, 0f, emptyList(), false, Modifier.fillMaxWidth(), tile = tile)
                Text("← / →  1%     ↓ / ↑  5%", color = muted)
                Button({ open = false }, Modifier.focusRequester(focus).onPreviewKeyEvent {
                    val key = it.nativeKeyEvent
                    val delta = when (key.keyCode) {
                        KeyEvent.KEYCODE_DPAD_LEFT -> -1
                        KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                        KeyEvent.KEYCODE_DPAD_UP -> 5
                        KeyEvent.KEYCODE_DPAD_DOWN -> -5
                        else -> return@onPreviewKeyEvent false
                    }
                    if (key.action == KeyEvent.ACTION_DOWN)
                        library.setVolume((library.preferences.volume.value + delta).coerceIn(0, 100))
                    true
                }) { Text("Done") }
            }
        }
        LaunchedEffect(Unit) { focus.requestFocus() }
    }
}
