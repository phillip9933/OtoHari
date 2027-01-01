package app.otohari.listening

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import app.otohari.playback.LibraryPlayer
import app.otohari.playback.OutputProfile
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import app.otohari.core.SoundSettings
import kotlin.math.abs
import kotlin.math.roundToInt

private fun curveName(sound: SoundSettings) =
    SoundSettings.presets.entries.firstOrNull { it.value == sound.levels }?.key ?: "Custom"

@Composable
internal fun OutputProfiles(library: LibraryPlayer) {
    val prefs = library.preferences
    val eq by prefs.equalizer.collectAsState()
    val offline by prefs.offlineOnly.collectAsState()
    var revision by remember { mutableIntStateOf(0) }
    val rows = remember(prefs, eq, revision) { prefs.outputProfiles() }
    var editing by remember(prefs) { mutableStateOf<Pair<OutputProfile, String>?>(null) }
    Heading("Output EQ")
    Text("Tune the shared sound or save a profile for an output. You can edit saved profiles while disconnected.",
        color = muted, style = MaterialTheme.typography.bodySmall)
    rows.forEach { row ->
        val device = eq.output?.takeIf { it.key == row.id }
        val title = if (row.alias.isEmpty()) device?.name ?: row.title else row.title
        val curve = row.curve ?: eq.defaults
        val summary = listOfNotNull(
            if (device != null) "Last detected" else if (row.preset) "Saved profile" else null,
            if (row.curve == null) "Shared default" else null,
            if (curve.enabled) curveName(curve) else "10-band off",
            row.correction?.model
        ).joinToString(" · ")
        OutputRow(title, summary, row.shared || row.preset) { editing = row to title }
    }
    if (eq.output == null) Text("Play through a device once to give it its own EQ.", color = muted,
        style = MaterialTheme.typography.bodySmall)
    if (prefs.hasListener) TextButton({ editing = OutputProfile.create() to "New profile" }) {
        Icon(painterResource(R.drawable.oh_plus), null, Modifier.size(20.dp))
        Spacer(Modifier.width(6.dp))
        Text("New profile")
    }
    editing?.let { (row, title) ->
        OutputProfileSheet(row, title, eq.defaults, rows.filter { it.preset && it.id != row.id },
            prefs.hasListener, offline, close = { editing = null }) {
            library.saveOutput(it)
            revision++
            editing = null
        }
    }
}

@Composable
private fun OutputRow(title: String, summary: String, generic: Boolean, open: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = open)
        .padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(if (generic) R.drawable.oh_sliders_horizontal else R.drawable.oh_headphones),
            null, Modifier.size(22.dp), tint = lime)
        Column(Modifier.weight(1f)) {
            Text(title, color = lettering, style = MaterialTheme.typography.titleMedium)
            Text(summary, color = muted, style = MaterialTheme.typography.bodySmall)
        }
        Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(20.dp), tint = muted)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OutputProfileSheet(row: OutputProfile, title: String, defaults: SoundSettings,
    presets: List<OutputProfile>, listener: Boolean, offline: Boolean,
    close: () -> Unit, save: (OutputProfile) -> Unit) {
    val device = !row.preset && !row.shared
    var name by remember { mutableStateOf(row.alias) }
    var sound by remember { mutableStateOf(row.curve ?: defaults) }
    var custom by remember { mutableStateOf(row.curve != null) }
    var filter by remember { mutableStateOf(row.correction) }
    var removing by remember { mutableStateOf(false) }
    ModalBottomSheet(onDismissRequest = close, containerColor = panel, contentColor = lettering,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(close) { Text("Cancel") }
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            TextButton({ save(row.edited(name, sound.takeIf { custom }, filter)) },
                enabled = !row.preset || name.isNotBlank()) { Text("Save") }
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())
            .padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(when {
                row.shared -> "Used by outputs without a separate curve. The music preset still applies."
                row.preset -> "Save a sound to copy to an output later. You can also copy its 10-band curve to Shared default."
                else -> "These settings return automatically on this output. The music preset still applies."
            }, color = muted, style = MaterialTheme.typography.bodySmall)
            if (!row.shared) OutlinedTextField(value = name, onValueChange = { name = it.take(48) },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(if (device) "Nickname (optional)" else "Profile name") })
            if (!row.preset && presets.isNotEmpty()) {
                val prompt = if (device) "Copy settings from…" else "Copy 10-band curve from…"
                PhoneChoice(prompt, presets, row, { if (it == row) prompt else it.title }) {
                    sound = it.curve ?: defaults
                    custom = true
                    if (device) filter = it.correction
                }
            }
            if (device) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("Shared default", "This output").forEachIndexed { i, label ->
                        SegmentedButton(selected = custom == (i == 1), colors = phoneSegmentColors(), icon = {},
                            shape = SegmentedButtonDefaults.itemShape(i, 2), modifier = Modifier.heightIn(min = 48.dp),
                            onClick = { custom = i == 1 }) { Text(label) }
                    }
                }
                if (!custom) Text(if (row.curve == null) "Choose This output to set a separate 10-band curve."
                    else "Saving removes the separate curve and restores the shared default.", color = muted)
            }
            if (custom) {
                DownloadToggle("10-band EQ", sound.enabled) { sound = sound.copy(enabled = it) }
                if (sound.enabled) {
                    Text("Output preset")
                    PhoneChoice("Output preset", SoundSettings.presets.keys.toList(), curveName(sound), { it }) {
                        sound = sound.copy(levels = SoundSettings.presets.getValue(it))
                    }
                    GraphicBands(sound.levels) { sound = sound.copy(levels = it) }
                } else Text("Off keeps your curve saved.", color = muted)
            }
            if (!row.shared && listener) {
                HorizontalDivider(color = muted.copy(alpha = .25f))
                HeadphoneControls(title, filter, offline) { filter = it; true }
            }
            if (row.saved) TextButton({ removing = true }) { Text("Remove profile", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (removing) AlertDialog(onDismissRequest = { removing = false },
        title = { Text("Remove profile?") },
        text = { Text(if (device) "This output will use the shared default and lose its custom EQ and correction."
            else "Devices that copied this profile keep their settings.") },
        confirmButton = { TextButton({ save(row.removed()) }) { Text("Remove") } },
        dismissButton = { TextButton({ removing = false }) { Text("Cancel") } })
}

private fun bandName(i: Int): String {
    val hz = SoundSettings.bands[i]
    return if (hz < 1000) "$hz Hz" else "${hz / 1000} kHz"
}

/** Show a local draft during a drag. Persist and prepare audio once, on release. */
@Composable
internal fun GraphicBands(levels: List<Int>, change: (List<Int>) -> Unit) {
    var selected by remember { mutableIntStateOf(5) }
    var draft by remember(levels) { mutableStateOf<Int?>(null) }
    val level = draft ?: levels[selected]
    val latestChange by rememberUpdatedState(change)
    fun set(gain: Int) {
        if (gain in -12..12 && gain != levels[selected]) {
            latestChange(levels.toMutableList().also { it[selected] = gain })
        }
    }
    val ink = lime
    val grid = muted
    val fill = phoneRaised
    Column(Modifier.fillMaxWidth().phonePanel(fill, RoundedCornerShape(16.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.height(176.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.SpaceBetween) {
                for (tick in listOf("+12", "0", "−12")) Text(tick, style = MaterialTheme.typography.labelSmall, color = muted)
            }
            Canvas(Modifier.weight(1f).height(176.dp)
                .semantics {
                    contentDescription = "Equalizer curve, " + bandName(selected)
                    stateDescription = "$level dB"
                    progressBarRangeInfo = ProgressBarRangeInfo(level.toFloat(), -12f..12f, 23)
                    setProgress { set(it.roundToInt().coerceIn(-12, 12)); true }
                }
                .pointerInput(levels) {
                    val pad = 16.dp.toPx()
                    val width = (size.width - 2 * pad).coerceAtLeast(1f)
                    val height = (size.height - 2 * pad).coerceAtLeast(1f)
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val index = ((down.position.x - pad) * levels.lastIndex / width).roundToInt().coerceIn(levels.indices)
                        val origin = levels[index]
                        // Only grab near a handle. Starting in empty chart space still scrolls Settings.
                        if (abs(down.position.y - pad - height * (12 - origin) / 24f) > 24.dp.toPx()) return@awaitEachGesture
                        selected = index
                        down.consume()
                        var gain = origin
                        try {
                            while (true) {
                                val e = awaitPointerEvent()
                                val p = e.changes.firstOrNull { it.id == down.id } ?: break
                                if (p.isConsumed || e.changes.size > 1) break
                                gain = (origin - (p.position.y - down.position.y) * 24f / height).roundToInt().coerceIn(-12, 12)
                                draft = gain
                                p.consume()
                                if (!p.pressed) {
                                    set(gain)
                                    break
                                }
                            }
                        } finally { draft = null }
                    }
                }) {
                val pad = 16.dp.toPx()
                fun point(i: Int, db: Int) = Offset(pad + (size.width - 2 * pad) * i / levels.lastIndex,
                    pad + (size.height - 2 * pad) * (12 - db) / 24f)
                for (db in -12..12 step 6) {
                    drawLine(grid.copy(alpha = if (db == 0) .54f else .17f), point(0, db), point(levels.lastIndex, db), 1.dp.toPx())
                }
                val points = levels.mapIndexed { i, old ->
                    drawLine(grid.copy(alpha = .12f), point(i, 12), point(i, -12), 1.dp.toPx())
                    point(i, if (i == selected) level else old)
                }
                val path = Path().apply {
                    moveTo(points.first().x, points.first().y)
                    for (i in 1..points.lastIndex) {
                        val a = points[i - 1]
                        val b = points[i]
                        val x = (a.x + b.x) / 2
                        cubicTo(x, a.y, x, b.y, b.x, b.y)
                    }
                }
                drawPath(path, ink, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                points.forEachIndexed { i, p ->
                    if (i == selected) drawCircle(ink.copy(alpha = .22f), 14.dp.toPx(), p)
                    drawCircle(ink, (if (i == selected) 8.dp else 5.dp).toPx(), p)
                    if (i != selected) drawCircle(fill, 2.5.dp.toPx(), p)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 20.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            for (label in listOf("Bass", "Mids", "Treble")) Text(label, color = muted, style = MaterialTheme.typography.labelSmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { PhoneChoice("Frequency", levels.indices.toList(), selected, ::bandName) { selected = it } }
            IconButton({ set(level - 1) }, enabled = level > -12) {
                Icon(painterResource(R.drawable.oh_minus), "Decrease " + bandName(selected), Modifier.size(18.dp))
            }
            Text((if (level > 0) "+" else "") + "$level dB", color = ink, style = MaterialTheme.typography.titleSmall)
            IconButton({ set(level + 1) }, enabled = level < 12) {
                Icon(painterResource(R.drawable.oh_plus), "Increase " + bandName(selected), Modifier.size(18.dp))
            }
        }
    }
    Text("Drag a point up or down, or select a frequency and adjust by 1 dB.", color = muted, style = MaterialTheme.typography.bodySmall)
}
