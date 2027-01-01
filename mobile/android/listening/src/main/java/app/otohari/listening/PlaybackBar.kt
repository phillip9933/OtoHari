package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import app.otohari.core.*
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.RadioStatus
import app.otohari.playback.WaveformProgress
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlin.math.*

private val example = List(112) { abs(sin(it * .13) * cos(it * .39) * .71 + sin(it * .033) * .22).toFloat() }

@Composable
internal fun TimelineDetails(options: TimelineOptions, tile: PlayerTile? = null, change: (TimelineOptions) -> Unit) {
    PlaybackBarPreview(options, tile)
    if (options.style == SeekStyle.Waveform)
        Text("Waveforms load after playback starts. Saved audio is used first. Reading a stream can use extra data.", color = muted)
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
internal fun PlaybackBarPreview(options: TimelineOptions, tile: PlayerTile? = null) {
    TimelineFrame(options, 84000, 222000, tile) {
        val inset = if (tile != null && !LocalTelevision.current) 6.dp else 0.dp
        Rail(options.style, .38f, .72f, example, true, Modifier.weight(1f).padding(horizontal = inset), tile = tile)
    }
}

@Composable
private fun RowScope.TimeLabel(text: String, compact: Boolean = false) {
    if (text.isNotEmpty()) Text(text, fontSize = 12.sp, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
        lineHeight = if (compact) 14.sp else LocalTextStyle.current.lineHeight,
        modifier = Modifier.widthIn(max = 155.dp).padding(start = 8.dp))
}

internal data class PlaybackWaveform(val peaks: List<Float> = emptyList(), val status: String? = null) {
    val complete get() = peaks.isNotEmpty() && status == null
}

internal fun WaveformProgress.display() = when (this) {
    is WaveformProgress.Reading -> PlaybackWaveform(status = percent?.let { "Reading audio · $it%" }
        ?: if (bytes > 0) "Reading · ${bytes / 1024} KB" else "Reading audio…")
    is WaveformProgress.Decoding -> PlaybackWaveform(prefix, "Analyzing · ${prefix.size * 100 / WaveformProgress.BINS}%")
}

// Custom layouts may have both a seek bar and a timeline. Decode once per visible player.
@Composable
internal fun waveformPeaks(library: LibraryPlayer, track: Track, length: Long, active: Boolean,
                           requested: Boolean = true): PlaybackWaveform {
    if (!requested) return PlaybackWaveform()
    // Keep the completed rail across transient inactivity, but never let the
    // next queue entry inherit the previous song's peaks.
    val occurrence by library.occurrence.collectAsState()
    val prepared by library.mediaPrepared.collectAsState()
    val validLength = length in 1..3600000L
    var waveform by remember(library, track.id, occurrence) { mutableStateOf(PlaybackWaveform(status = "Loading waveform…")) }
    if (waveform.complete) return waveform
    var preview by remember(library, track.id, occurrence) { mutableStateOf<PlaybackWaveform?>(null) }
    if (!active) return preview ?: if (waveform.peaks.isNotEmpty()) waveform else PlaybackWaveform()
    if (!prepared) return PlaybackWaveform(status = if (library.playbackFailed) "No waveform" else "Play for waveform")
    if (!validLength) return PlaybackWaveform(
        status = if (length <= 0L && library.player.playbackState == androidx.media3.common.Player.STATE_BUFFERING)
            "Loading waveform…" else "No waveform"
    )
    // A complete DN envelope can fill the rail while a higher-resolution local scan
    // is still reading. Never save these 80 bins as a 112-bin device measurement.
    LaunchedEffect(library, track.id, occurrence) {
        if (preview != null) return@LaunchedEffect
        val values = library.serverWaveform(track)
        if (values.isNotEmpty() && library.occurrence.value == occurrence) preview = PlaybackWaveform(values)
    }
    LaunchedEffect(library, track.id, occurrence, active, prepared, validLength) {
        if (waveform.status == "No waveform") {
            waveform = PlaybackWaveform(status = "Loading waveform…")
        }
        val saved = library.hasLocalWaveformSource(track.id)
        suspend fun analyze(savedOnly: Boolean): Boolean = coroutineScope {
            // Conflate decoder callbacks on the worker. Only this occurrence writes Compose state.
            val progress = MutableStateFlow<WaveformProgress?>(
                if (waveform.peaks.isNotEmpty()) WaveformProgress.Decoding(waveform.peaks) else null
            )
            val updates = launch {
                progress.collect { if (it != null) waveform = it.display() }
            }
            val result = try {
                library.waveform(track, savedOnly) { update ->
                    // Network and decoding overlap. Never swap a measured graph back to text.
                    if (update is WaveformProgress.Decoding || progress.value !is WaveformProgress.Decoding)
                        progress.value = update
                }
            } finally { updates.cancel() }
            if (library.occurrence.value == occurrence && library.current?.id == track.id) {
                waveform = PlaybackWaveform(result, if (result.isEmpty()) "No waveform" else null)
            }
            result.isNotEmpty()
        }
        val complete = analyze(savedOnly = false)
        // A temporary buffer, playback cache or manual download can arrive
        // after the first attempt. Retry once without opening a new stream.
        if (!complete && !saved) {
            library.awaitLocalWaveformSource(track.id)
            if (library.occurrence.value != occurrence) return@LaunchedEffect
            waveform = PlaybackWaveform(status = "Loading waveform…")
            analyze(savedOnly = true)
        }
    }
    return preview ?: waveform
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SeekRow(library: LibraryPlayer, track: Track, touch: Boolean, seekable: Boolean,
                     position: Long, length: Long, bufferedPosition: Long, active: Boolean, options: TimelineOptions, peaks: PlaybackWaveform, tile: PlayerTile? = null) {
    val player = library.player
    val haptics = LocalHapticFeedback.current
    val radio by library.radioStatus.collectAsState()
    val occurrence = library.occurrence.collectAsState().value
    var drag by remember(track, occurrence) { mutableStateOf<Float?>(null) }
    var lastDetent by remember(track, occurrence) { mutableIntStateOf(-1) }
    val detents = remember(options.style, peaks.peaks) {
        if (options.style == SeekStyle.Waveform) waveformDetents(peaks.peaks) else emptyList()
    }
    val progress = if (length > 0) (position.toFloat() / length).coerceIn(0f, 1f) else 0f
    val buffered = if (length > 0) (bufferedPosition.toFloat() / length).coerceIn(progress, 1f) else 0f
    val shown = drag ?: progress
    val target = drag?.let { (it * length).toLong() } ?: position
    val elapsed = TimelineOptions().stamp(target, length)
    val description = if (options.style == SeekStyle.Waveform && (peaks.complete || peaks.status != null)) "$elapsed, ${peaks.status ?: "Song waveform"}" else elapsed
    val animate = active && player.isPlaying && drag == null
    TimelineFrame(options, target, length, tile) {
        if (touch && seekable) key(occurrence) {
            Slider(value = shown, onValueChange = { next ->
                drag = next
                if (detents.isNotEmpty()) {
                    val step = detentIndex(next, detents)
                    if (lastDetent != -1 && step != lastDetent) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    lastDetent = step
                }
            },
                modifier = Modifier.weight(1f).semantics { contentDescription = "Track position"; stateDescription = description },
                thumb = { Spacer(Modifier.size(12.dp)) },
                track = { Rail(options.style, shown, buffered, peaks, animate, Modifier.fillMaxWidth(), tile = tile) },
                onValueChangeFinished = {
                    drag?.let {
                        if (library.occurrence.value == occurrence && library.current == track)
                            library.seekPosition((it * library.duration).toLong())
                    }
                    drag = null
                    lastDetent = -1
                })
        } else if (!touch && seekable && radio != RadioStatus.Finding) {
            TelevisionSeek(library, progress, elapsed, options.style, buffered, peaks, animate, tile = tile)
        } else Rail(options.style, progress, buffered, peaks, animate,
            Modifier.weight(1f).semantics { contentDescription = description }, tile = tile)
    }
}

@Composable
private fun TimelineFrame(options: TimelineOptions, target: Long, length: Long, tile: PlayerTile?,
                          rail: @Composable RowScope.() -> Unit) {
    val label = options.stamp(target, length)
    val below = !LocalTelevision.current && tile != null && tile.w >= 20 && tile.h >= 3 &&
        !tile.showsFader && tile.appearance.controlColorMode == null && label.isNotEmpty()
    if (!below) {
        if (tile == null || LocalTelevision.current || label.isEmpty()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                rail()
                TimeLabel(label)
            }
            return
        }
        // Inline times share a fixed cell with the scrubber. Leave a finger-width
        // rail plus the thumb insets before fitting the selected timestamps.
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val railWidth = minOf(60.dp, maxWidth * .45f)
            val stampWidth = minOf(155.dp, maxWidth - railWidth)
            // Keep the original type metrics and thumb position on roomy decks.
            // Fit the stamp only when its natural size would crowd the rail.
            val natural = rememberTextMeasurer().measure(label, LocalTextStyle.current.copy(fontSize = 12.sp), maxLines = 1).size
            val fits = with(LocalDensity.current) {
                natural.width.toDp() + 8.dp <= stampWidth && natural.height.toDp() <= maxHeight
            }
            val smallest = with(LocalDensity.current) { 10.dp.toSp().value.coerceAtMost(11f).sp }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                rail()
                if (fits) TimeLabel(label)
                else Text(label, modifier = Modifier.widthIn(max = stampWidth).padding(start = 8.dp),
                    autoSize = TextAutoSize.StepBased(minFontSize = smallest, maxFontSize = 12.sp, stepSize = .25.sp),
                    lineHeight = 1.17.em, letterSpacing = 0.sp, color = muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        return
    }
    // Keep the slider's touch area even when a short screen leaves less than 56 dp.
    Box(Modifier.fillMaxWidth().height(56.dp), contentAlignment = Alignment.Center) {
        Row(Modifier.fillMaxWidth().offset(y = (-8).dp), verticalAlignment = Alignment.CenterVertically, content = rail)
        Row(Modifier.fillMaxWidth().offset(y = 10.dp).padding(horizontal = 6.dp)) {
            if (options.elapsed) Text(options.copy(showDuration = false, showRemaining = false).stamp(target, length),
                fontSize = 12.sp, lineHeight = 14.sp, color = muted, maxLines = 1)
            Spacer(Modifier.weight(1f))
            TimeLabel(options.copy(showElapsed = false).stamp(target, length), compact = true)
        }
    }
}

/**
 * Sorted fractional landmarks in [0f, 1f] for subtle tactile waveform scrubbing:
 * prominent local energy peaks spaced at least several bins apart, plus quarter marks
 * (or 10% marks when waveform peaks are not yet decoded).
 */
internal fun waveformDetents(peaks: List<Float>): List<Float> {
    if (peaks.size < 8) return List(11) { it / 10f }
    val low = peaks.minOrNull() ?: 0f
    val high = peaks.maxOrNull() ?: 0f
    val span = high - low
    val marks = mutableListOf(0f, 0.25f, 0.5f, 0.75f, 1f)
    if (span >= 0.08f) {
        val threshold = low + span * 0.62f
        val minGap = maxOf(4, peaks.size / 16)
        var lastPeak = -minGap
        for (i in 1 until peaks.lastIndex) {
            val v = peaks[i]
            if (v >= threshold && v >= peaks[i - 1] && v > peaks[i + 1] && i - lastPeak >= minGap) {
                val frac = i.toFloat() / (peaks.size - 1)
                if (marks.none { abs(it - frac) < 0.045f }) {
                    marks.add(frac)
                    lastPeak = i
                }
            }
        }
    }
    return marks.sorted()
}

internal fun detentIndex(fraction: Float, detents: List<Float>): Int {
    if (detents.isEmpty()) return -1
    var idx = 0
    for (i in detents.indices) {
        if (fraction >= detents[i] - 0.008f) idx = i else break
    }
    return idx
}

@Composable
internal fun Rail(style: SeekStyle, progress: Float, buffered: Float, waveform: PlaybackWaveform,
                  animate: Boolean, modifier: Modifier, color: Color = lime, tile: PlayerTile? = null) {
    val status = waveform.status
    if (style != SeekStyle.Waveform || status == null || waveform.peaks.isNotEmpty()) {
        Rail(style, progress, buffered, waveform.peaks, animate, modifier, color,
            partial = style == SeekStyle.Waveform && status != null, tile = tile)
        return
    }
    // Keep the seek target, time labels and surrounding custom tiles in place.
    Box(modifier.height(30.dp)) {
        Text(status, Modifier.fillMaxWidth().padding(bottom = 12.dp),
            color = color, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Rail(style, progress, buffered, emptyList(), false,
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(12.dp), color, tile = tile)
    }
}

@Composable
internal fun Rail(style: SeekStyle, progress: Float, buffered: Float, peaks: List<Float>,
                  animate: Boolean, modifier: Modifier, color: Color = lime, partial: Boolean = false,
                  tile: PlayerTile? = null) {
    var phase by remember { mutableFloatStateOf(0f) }
    if (animate && style == SeekStyle.Animated) LaunchedEffect(Unit) {
        while (coroutineContext[MotionDurationScale]?.scaleFactor != 0f) {
            withFrameNanos { phase = (it % 1200000000L) / 1200000000f }
            delay(32)
        }
    }
    val controls = tile?.controlColors()
    val played = controls?.indicator ?: color
    val unplayed = controls?.face ?: color.copy(alpha = .22f)
    val loaded = controls?.let { it.indicator.copy(alpha = .45f).compositeOver(it.face) }
    val mark = controls?.face ?: if (color == ink) lime else ink
    Canvas(modifier.height(30.dp)) {
        val width = size.width
        val mid = size.height / 2
        if (width < 2 || mid <= 0f) return@Canvas
        val x = progress.coerceIn(0f, 1f) * width
        val end = buffered.coerceIn(0f, 1f) * width
        val unit = minOf(1.dp.toPx(), mid / 12)
        if (controls != null && tile?.field == PlayerField.Volume) {
            drawLine(controls.face, Offset(0f, mid), Offset(width, mid), 6 * unit, StrokeCap.Round)
            drawCircle(controls.face, 9 * unit, Offset(x, mid))
            drawCircle(played, 7 * unit, Offset(x, mid))
            return@Canvas
        }
        fun colorAt(at: Float) = when {
            at <= x -> played
            at <= end -> loaded ?: color.copy(alpha = .55f)
            else -> unplayed
        }
        fun segment(at: Float, height: Float, thickness: Float) {
            // Follow-theme indicators may match the player backdrop.
            if (controls != null && at <= x) drawLine(unplayed,
                Offset(at, mid - height - unit), Offset(at, mid + height + unit), thickness)
            drawLine(colorAt(at), Offset(at, mid - height), Offset(at, mid + height), thickness)
        }
        fun line(a: Float, b: Float, thickness: Float, paint: Color) {
            if (b > a) drawLine(paint, Offset(a, mid), Offset(b, mid), thickness * unit, StrokeCap.Round)
        }
        when {
            style == SeekStyle.Waveform && peaks.isNotEmpty() -> {
                val stride = width / if (partial) WaveformProgress.BINS else peaks.size
                if (partial) {
                    val from = peaks.size * stride
                    line(from, width, 3f, unplayed)
                    line(from, x, 3f, played)
                }
                peaks.forEachIndexed { i, peak ->
                    val at = (i + .5f) * stride
                    val h = (if (peak <= 0f) .8f else 1.2f + 9.8f * peak) * unit
                    segment(at, h, maxOf(1f, stride * .68f))
                }
            }
            style == SeekStyle.Meter || style == SeekStyle.Lcd -> {
                val lcd = style == SeekStyle.Lcd
                val count = (width / (unit * if (lcd) 5 else 7)).roundToInt().coerceIn(8, 128)
                val stride = width / count
                if (lcd) drawRoundRect(played.copy(alpha = .09f), cornerRadius = CornerRadius(3 * unit))
                for (i in 0 until count) {
                    val at = stride * (i + .5f)
                    val h = (if (lcd) 7 else if (i % 5 == 0) 10 else 5) * unit
                    segment(at, h, stride * if (lcd) .76f else .46f)
                }
            }
            else -> {
                if (controls != null && style != SeekStyle.Animated) line(0f, x, if (style == SeekStyle.Fader) 7f else 5f, unplayed)
                line(x, width, 3f, unplayed)
                line(x, end, 3f, loaded ?: color.copy(alpha = .4f))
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
                    if (controls != null) drawPath(path, unplayed, style = Stroke(4.5f * unit, cap = StrokeCap.Round))
                    drawPath(path, played, style = Stroke(2.5f * unit, cap = StrokeCap.Round))
                } else {
                    if (style == SeekStyle.Glow) {
                        line(0f, x, 15f, played.copy(alpha = .08f))
                        line(0f, x, 8f, played.copy(alpha = .22f))
                    }
                    line(0f, x, if (style == SeekStyle.Fader) 5f else 3f, played)
                }
            }
        }
        if (style == SeekStyle.Fader) {
            if (controls != null) drawRoundRect(unplayed, Offset(x - 7 * unit, mid - 12 * unit),
                Size(14 * unit, 24 * unit), CornerRadius(3 * unit))
            drawRoundRect(played, Offset(x - 6 * unit, mid - 11 * unit), Size(12 * unit, 22 * unit), CornerRadius(2 * unit))
            drawLine(mark, Offset(x, mid - 8 * unit), Offset(x, mid + 8 * unit), 2 * unit)
        } else if (style == SeekStyle.Standard || style == SeekStyle.Glow || style == SeekStyle.Animated || peaks.isEmpty() && style == SeekStyle.Waveform) {
            if (controls != null) drawCircle(unplayed, 6 * unit, Offset(x, mid))
            drawCircle(played, 5 * unit, Offset(x, mid))
        } else {
            if (controls != null) drawLine(unplayed, Offset(x, mid - 12 * unit), Offset(x, mid + 12 * unit), 4 * unit)
            drawLine(played, Offset(x, mid - 12 * unit), Offset(x, mid + 12 * unit), 2 * unit)
        }
    }
}
