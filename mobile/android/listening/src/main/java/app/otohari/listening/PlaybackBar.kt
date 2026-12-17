package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus
import kotlinx.coroutines.delay
import kotlin.math.*

private val example = List(112) { abs(sin(it * .13) * cos(it * .39) * .71 + sin(it * .033) * .22).toFloat() }

@Composable
internal fun TimelineDetails(options: TimelineOptions, change: (TimelineOptions) -> Unit) {
    PlaybackBarPreview(options)
    if (options.style == SeekStyle.Waveform)
        Text("Uses saved audio first. Streaming can use extra data to read the song. A line appears if analysis is unavailable.", color = muted)
    TimeSettings(options, change)
}

@Composable
internal fun TimeSettings(options: TimelineOptions, change: (TimelineOptions) -> Unit) {
    @Composable fun flag(label: String, on: Boolean, update: (Boolean) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f))
            ListeningSwitch(on, update, Modifier.semantics { contentDescription = label })
        }
    }
    flag("Elapsed time", options.elapsed) { change(options.copy(showElapsed = it)) }
    flag("Total time", options.duration) { change(options.copy(showDuration = it)) }
    flag("Remaining time", options.remaining) { change(options.copy(showRemaining = it)) }
}

@Composable
internal fun PlaybackBarPreview(options: TimelineOptions) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Rail(options.style, .38f, .72f, example, true, Modifier.weight(1f))
        TimeLabel(options.stamp(84000, 222000))
    }
}

@Composable
private fun RowScope.TimeLabel(text: String) {
    if (text.isNotEmpty()) Text(text, fontSize = 12.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 155.dp).padding(start = 8.dp))
}

// Custom layouts may have both a seek bar and a timeline. Decode once per visible player.
@Composable
internal fun waveformPeaks(library: LibraryPlayer, track: Track, length: Long, active: Boolean): List<Float> {
    if (!active || length !in 1..3600000L) return emptyList()
    val prepared by library.mediaPrepared.collectAsState()
    if (!prepared) return emptyList()
    val occurrence by library.occurrence.collectAsState()
    var peaks by remember(library, track.id, occurrence) { mutableStateOf(emptyList<Float>()) }
    LaunchedEffect(library, track.id, occurrence) { peaks = library.waveform(track) }
    return peaks
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekRow(library: LibraryPlayer, track: Track, touch: Boolean, seekable: Boolean,
                     position: Long, length: Long, bufferedPosition: Long, active: Boolean, options: TimelineOptions, peaks: List<Float>, timesBelow: Boolean = false) {
    val player = library.player
    val radio by library.radioStatus.collectAsState()
    val occurrence = library.occurrence.collectAsState().value
    var drag by remember(track, occurrence) { mutableStateOf<Float?>(null) }
    val progress = if (length > 0) (position.toFloat() / length).coerceIn(0f, 1f) else 0f
    val buffered = if (length > 0) (bufferedPosition.toFloat() / length).coerceIn(progress, 1f) else 0f
    val shown = drag ?: progress
    val target = drag?.let { (it * length).toLong() } ?: position
    val label = options.stamp(target, length)
    val elapsed = TimelineOptions().stamp(target, length)
    val animate = active && player.isPlaying && drag == null
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (touch && seekable) key(occurrence) {
            Slider(value = shown, onValueChange = { drag = it },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Track position"; stateDescription = elapsed },
                thumb = { Spacer(Modifier.size(12.dp)) },
                track = { Rail(options.style, shown, buffered, peaks, animate, Modifier.fillMaxWidth()) },
                onValueChangeFinished = {
                    drag?.let {
                        if (library.occurrence.value == occurrence && library.current == track)
                            library.seekPosition((it * library.duration).toLong())
                    }
                    drag = null
                })
        } else if (!touch && seekable && radio != RadioStatus.Finding) {
            TelevisionSeek(library, progress, elapsed, options.style, buffered, peaks, animate)
        } else Rail(options.style, progress, buffered, peaks, animate,
            Modifier.weight(1f).semantics { contentDescription = elapsed })
        if (!timesBelow) TimeLabel(label)
    }
    if (timesBelow && label.isNotEmpty()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
            if (options.elapsed) Text(options.copy(showDuration = false, showRemaining = false).stamp(target, length),
                fontSize = 12.sp, color = muted)
            Spacer(Modifier.weight(1f))
            TimeLabel(options.copy(showElapsed = false).stamp(target, length))
        }
    }
}

@Composable
internal fun Rail(style: SeekStyle, progress: Float, buffered: Float, peaks: List<Float>,
                  animate: Boolean, modifier: Modifier, color: Color = lime) {
    var phase by remember { mutableFloatStateOf(0f) }
    if (animate && style == SeekStyle.Animated) LaunchedEffect(Unit) {
        while (coroutineContext[MotionDurationScale]?.scaleFactor != 0f) {
            withFrameNanos { phase = (it % 1200000000L) / 1200000000f }
            delay(32)
        }
    }
    val mark = if (color == ink) lime else ink
    Canvas(modifier.height(30.dp)) {
        val width = size.width
        val mid = size.height / 2
        if (width < 2 || mid <= 0f) return@Canvas
        val x = progress.coerceIn(0f, 1f) * width
        val end = buffered.coerceIn(0f, 1f) * width
        val unit = minOf(1.dp.toPx(), mid / 12)
        fun colorAt(at: Float) = when {
            at <= x -> color
            at <= end -> color.copy(alpha = .55f)
            else -> color.copy(alpha = .22f)
        }
        fun line(a: Float, b: Float, thickness: Float, paint: Color) {
            if (b > a) drawLine(paint, Offset(a, mid), Offset(b, mid), thickness * unit, StrokeCap.Round)
        }
        when {
            style == SeekStyle.Waveform && peaks.isNotEmpty() -> {
                val stride = width / peaks.size
                peaks.forEachIndexed { i, peak ->
                    val at = (i + .5f) * stride
                    val h = maxOf(.8f, 11 * peak) * unit
                    drawLine(colorAt(at), Offset(at, mid - h), Offset(at, mid + h), maxOf(1f, stride * .68f))
                }
            }
            style == SeekStyle.Meter || style == SeekStyle.Lcd -> {
                val lcd = style == SeekStyle.Lcd
                val count = (width / (unit * if (lcd) 5 else 7)).roundToInt().coerceIn(8, 128)
                val stride = width / count
                if (lcd) drawRoundRect(color.copy(alpha = .09f), cornerRadius = CornerRadius(3 * unit))
                for (i in 0 until count) {
                    val at = stride * (i + .5f)
                    val h = (if (lcd) 7 else if (i % 5 == 0) 10 else 5) * unit
                    drawLine(colorAt(at), Offset(at, mid - h), Offset(at, mid + h), stride * if (lcd) .76f else .46f)
                }
            }
            else -> {
                line(x, width, 3f, color.copy(alpha = .22f))
                line(x, end, 3f, color.copy(alpha = .4f))
                if (style == SeekStyle.Animated) {
                    val path = Path()
                    var distance = 0f
                    path.moveTo(x, mid)
                    while (distance < x) {
                        distance = minOf(x, distance + 1.5f * unit)
                        val t = ((distance / unit - 2) / 18).coerceIn(0f, 1f)
                        val amplitude = 5 * unit * t * t * (3 - 2 * t)
                        path.lineTo(x - distance, mid - amplitude * sin(2 * PI * (distance / unit / 20 + phase)).toFloat())
                    }
                    drawPath(path, color, style = Stroke(2.5f * unit, cap = StrokeCap.Round))
                } else {
                    if (style == SeekStyle.Glow) {
                        line(0f, x, 15f, color.copy(alpha = .08f))
                        line(0f, x, 8f, color.copy(alpha = .22f))
                    }
                    line(0f, x, if (style == SeekStyle.Fader) 5f else 3f, color)
                }
            }
        }
        if (style == SeekStyle.Fader) {
            drawRoundRect(color, Offset(x - 6 * unit, mid - 11 * unit), Size(12 * unit, 22 * unit), CornerRadius(2 * unit))
            drawLine(mark, Offset(x, mid - 8 * unit), Offset(x, mid + 8 * unit), 2 * unit)
        } else if (style == SeekStyle.Standard || style == SeekStyle.Glow || style == SeekStyle.Animated || peaks.isEmpty() && style == SeekStyle.Waveform) {
            drawCircle(color, 5 * unit, Offset(x, mid))
        } else drawLine(color, Offset(x, mid - 12 * unit), Offset(x, mid + 12 * unit), 2 * unit)
    }
}
