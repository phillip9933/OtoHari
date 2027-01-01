package app.otohari.listening

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.pow
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.otohari.core.InterfaceLabel
import app.otohari.core.ParametricEQ
import app.otohari.playback.LibraryPlayer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.log10

@Composable internal fun PeakProfile(library: LibraryPlayer) {
    val state by library.preferences.parametric.collectAsState()
    val (saved, enabled) = state
    val language = LocalLanguage.current.active
    var editing by remember(library) { mutableStateOf(false) }
    Text("Shape a specific range of sound with up to ten filters. Save a profile for all your outputs on this device.",
        color = muted, style = MaterialTheme.typography.bodySmall)
    SecondaryButton(onClick = { editing = true }, modifier = Modifier.fillMaxWidth()) {
        Text(language[InterfaceLabel.PeakTitle])
    }
    if (saved != null) DownloadToggle(language[InterfaceLabel.PeakUse], enabled) {
        library.setParametric(saved, it)
    }
    if (editing) key(library) {
        PeakEditor(saved, { editing = false }) { profile, use ->
            library.setParametric(profile, use)
            editing = false
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun PeakEditor(saved: ParametricEQ?, close: () -> Unit, save: (ParametricEQ, Boolean) -> Unit) {
    val context = LocalContext.current
    val language = LocalLanguage.current.active
    var text by remember { mutableStateOf(saved?.exportAPO() ?: "Preamp: 0 dB\nFilter 1: ON PK Fc 1000 Hz Gain 0 dB Q 1") }
    var oversized by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var activate by remember { mutableStateOf(false) }
    var advanced by remember { mutableStateOf(false) }
    val parsed = remember(text) { runCatching { ParametricEQ.importAPO(text) } }
    val eq = parsed.getOrNull()?.takeUnless { oversized }
    ModalBottomSheet(onDismissRequest = close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = panel, contentColor = lettering) {
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(language[InterfaceLabel.PeakTitle], Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text("Try a small boost near 80 Hz for bass or 3 kHz for clearer vocals. Changes are a draft until you save.",
                color = muted, style = MaterialTheme.typography.bodyMedium)
            TextButton(enabled = eq != null, onClick = { advanced = !advanced }) {
                Text(if (advanced) "Show filter controls" else "Import or edit Equalizer APO text")
            }
            if (advanced) {
                Text(language[InterfaceLabel.PeakHint], style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(text, {
                    oversized = !ParametricEQ.fitsProfile(it)
                    if (!oversized) text = it
                    copied = false
                }, modifier = Modifier.fillMaxWidth(), isError = eq == null,
                    label = { Text("Equalizer APO") }, minLines = 3, maxLines = 6,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
            }
            if (eq == null) {
                val issue = parsed.exceptionOrNull() as? ParametricEQ.Problem
                val line = issue?.line?.takeIf { it > 0 }?.let { language[InterfaceLabel.PeakLine] + " " + it + " · " }.orEmpty()
                Text(if (oversized) language[InterfaceLabel.PeakOverflow] else line + language[InterfaceLabel.PeakInvalid],
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
            } else {
                if (advanced) FilterCurve(eq)
                else PeakSliders(eq) {
                    text = it.exportAPO()
                    copied = false
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ProfileValue(language[InterfaceLabel.PeakActive], eq.activeFilterCount.toString())
                    ProfileValue(language[InterfaceLabel.PeakPreamp], "%.1f dB".format(eq.preampDB))
                    if (eq.headroomDB > 0) ProfileValue(language[InterfaceLabel.PeakHeadroom], "%.1f dB".format(eq.headroomDB))
                }
                Text(language[InterfaceLabel.PeakScope], style = MaterialTheme.typography.bodySmall, color = muted)
                DownloadToggle("Use this profile after saving", activate) { activate = it }
                PrimaryButton(onClick = { save(eq, activate) }, modifier = Modifier.fillMaxWidth()) {
                    Text(language[InterfaceLabel.PeakSave])
                }
                SecondaryButton(onClick = {
                    context.getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText("Equalizer APO", eq.exportAPO()))
                    copied = true
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(language[if (copied) InterfaceLabel.PeakCopied else InterfaceLabel.PeakCopy])
                }
            }
            TextButton(onClick = close, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(language[InterfaceLabel.Cancel])
            }
        }
    }
}

@Composable private fun ProfileValue(title: String, value: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, Modifier.weight(1f), color = muted, style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
internal fun PeakSliders(profile: ParametricEQ, change: (ParametricEQ) -> Unit) {
    var selected by remember { mutableIntStateOf(profile.bands.firstOrNull()?.number ?: 1) }
    val bands = profile.bands
    val current = bands.find { it.number == selected } ?: bands.firstOrNull()
    fun edit(band: ParametricEQ.Band) = change(profile.replacing(band))
    FilterCurve(profile, current?.takeIf { it.enabled }, ::edit)
    if (current?.enabled == true) Text("Drag the point left or right for frequency and up or down for gain. The line shows all active filters.",
        color = muted, style = MaterialTheme.typography.bodySmall)
    if (current != null) PhoneChoice("Filter", bands, current, {
        "Filter " + it.number + " · " + it.hz.roundToInt() + " Hz" + if (it.enabled) "" else " · Off"
    }) { selected = it.number }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        TextButton(enabled = bands.size < 10, onClick = {
            val number = (1..10).first { i -> bands.none { it.number == i } }
            selected = number
            change(ParametricEQ(profile.preampDB, bands + ParametricEQ.Band(number, true, 1000.0, 0.0, 1.0)))
        }) { Text("Add filter") }
        if (current != null) TextButton(onClick = {
            val left = bands - current
            selected = left.firstOrNull()?.number ?: 1
            change(ParametricEQ(profile.preampDB, left))
        }) { Text("Remove filter") }
    }
    if (current != null) {
        DownloadToggle("Use filter " + current.number, current.enabled) { edit(current.copy(enabled = it)) }
        val hz = current.hz
        val range = when { hz < 250 -> "Bass"; hz < 4000 -> "Mids"; else -> "Treble" }
        PeakSlider("Frequency", "$range · " + hz.roundToInt() + " Hz", log10(hz / 20.0).toFloat(), 0f..3f) {
            edit(current.copy(hz = (20 * 10.0.pow(it.toDouble())).roundToInt().coerceIn(20, 20000).toDouble()))
        }
        PeakSlider("Gain", "%.1f dB".format(current.gainDB), current.gainDB.toFloat(), -12f..12f) {
            edit(current.copy(gainDB = (it * 10).roundToInt() / 10.0))
        }
        PeakSlider("Focus (Q)", "%.1f".format(current.q), log10(current.q).toFloat(), -1f..log10(20f)) {
            edit(current.copy(q = (10.0.pow(it.toDouble()) * 10).roundToInt().coerceIn(1, 200) / 10.0))
        }
        Text("Gain boosts or cuts the selected frequency. Higher Q affects a narrower range.",
            color = muted, style = MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
    PeakSlider("Preamp", "%.1f dB".format(profile.preampDB), profile.preampDB.toFloat(), -12f..12f) {
        change(ParametricEQ((it * 10).roundToInt() / 10.0, bands))
    }
    Text("Lower the preamp to leave room for boosts.", color = muted, style = MaterialTheme.typography.bodySmall)
}

@Composable private fun PeakSlider(label: String, reading: String, value: Float, range: ClosedFloatingPointRange<Float>,
                                   update: (Float) -> Unit) {
    Column {
        ProfileValue(label, reading)
        Slider(value, update, Modifier.fillMaxWidth().ownHorizontalDrag().semantics {
            contentDescription = label
            stateDescription = reading
        }, valueRange = range)
    }
}

private fun ParametricEQ.replacing(band: ParametricEQ.Band) =
    ParametricEQ(preampDB, bands.map { if (it.number == band.number) band else it })

/** Keep the axes stable during a drag. Only the draft changes until the user saves it. */
@Composable internal fun FilterCurve(eq: ParametricEQ, selected: ParametricEQ.Band? = null,
                                     commit: (ParametricEQ.Band) -> Unit = {}) {
    var moving by remember(eq, selected) { mutableStateOf<ParametricEQ.Band?>(null) }
    val original = remember(eq) { eq.filterResponse }
    val span = maxOf(if (selected != null) 12.0 else 6.0, ceil(original.maxOf { abs(it.db) } / 3.0) * 3.0)
    val handle = moving ?: selected
    val response = remember(eq, moving) { moving?.let { eq.replacing(it).filterResponse } ?: original }
    val low = response.minOf { it.db }
    val high = response.maxOf { it.db }
    val pad = if (selected != null) 10.dp else 2.dp
    val drag = if (selected == null) Modifier else Modifier
        .semantics { contentDescription = "Filter point " + selected.number }
        .pointerInput(eq, selected) {
            val margin = pad.toPx()
            val half = (size.height / 2f - margin).coerceAtLeast(1f)
            val width = (size.width - 2 * margin).coerceAtLeast(1f)
            val origin = Offset(margin + width * (log10(selected.hz / 20.0) / 3).toFloat(),
                size.height / 2f - half * (selected.gainDB / span).toFloat())
            awaitEachGesture {
                val down = awaitFirstDown()
                if ((down.position - origin).getDistance() > 24.dp.toPx()) return@awaitEachGesture
                down.consume()
                try {
                    while (true) {
                        val p = awaitPointerEvent().changes.singleOrNull() ?: break
                        if (p.isConsumed || p.id != down.id) break
                        val delta = p.position - down.position
                        if (moving != null || delta.getDistance() >= viewConfiguration.touchSlop) {
                            val hz = selected.hz * 10.0.pow(3.0 * delta.x / width)
                            val gain = selected.gainDB - delta.y * span / half
                            moving = selected.copy(hz = hz.coerceIn(20.0, 20000.0).roundToInt().toDouble(),
                                gainDB = (gain * 10).roundToInt().coerceIn(-120, 120) / 10.0)
                        }
                        p.consume()
                        if (!p.pressed) {
                            moving?.let(commit)
                            break
                        }
                    }
                } finally { moving = null }
            }
        }
    val ink = MaterialTheme.colorScheme.primary
    val grid = muted
    val language = LocalLanguage.current.active
    Surface(color = phoneRaised, contentColor = lettering, shape = RoundedCornerShape(16.dp)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(language[InterfaceLabel.PeakResponse] + " · 48 kHz", style = MaterialTheme.typography.titleSmall)
            Text("%.1f … %.1f dB".format(if (abs(low) < 0.05) 0.0 else low, if (abs(high) < 0.05) 0.0 else high),
                color = muted, style = MaterialTheme.typography.bodySmall)
            if (handle != null) Text("Filter " + handle.number + " · " + handle.hz.roundToInt() +
                " Hz · " + "%.1f dB".format(handle.gainDB), style = MaterialTheme.typography.titleSmall)
            Canvas(Modifier.fillMaxWidth().height(if (handle != null) 148.dp else 96.dp).clipToBounds().then(drag)) {
                val inset = pad.toPx()
                val width = size.width - 2 * inset
                val mid = size.height / 2
                for (i in 0..3) {
                    val x = inset + width * i / 3
                    drawLine(grid.copy(alpha = .22f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
                drawLine(grid.copy(alpha = .52f), Offset(0f, mid), Offset(size.width, mid), 1.dp.toPx())
                val curve = Path()
                response.forEachIndexed { index, point ->
                    val x = inset + width * (log10(point.hz / 20.0) / 3.0).toFloat()
                    val y = mid - (mid - inset) * (point.db / span).toFloat()
                    if (index == 0) curve.moveTo(x, y) else curve.lineTo(x, y)
                }
                drawPath(curve, ink, style = Stroke(2.dp.toPx()))
                if (handle != null) {
                    val center = Offset(inset + width * (log10(handle.hz / 20.0) / 3).toFloat(),
                        mid - (mid - inset) * (handle.gainDB / span).toFloat())
                    drawCircle(ink.copy(alpha = .24f), 10.dp.toPx(), center)
                    drawCircle(ink, 6.dp.toPx(), center)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                for (tick in listOf("20 Hz", "200", "2k", "20k")) Text(tick, color = muted, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
