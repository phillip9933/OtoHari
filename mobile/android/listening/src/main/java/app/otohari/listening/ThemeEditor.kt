package app.otohari.listening

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import app.otohari.core.DeviceTheme
import app.otohari.core.ThemeDraft
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun themeFont(face: String?) = when (face) {
    "serif" -> FontFamily.Serif
    "sans" -> FontFamily.SansSerif
    else -> FontFamily.Default
}

@Composable
internal fun ThemeEditor(initial: ThemeDraft, television: Boolean, save: (DeviceTheme) -> Unit, cancel: () -> Unit) {
    var draft by remember(initial) { mutableStateOf(initial) }
    var selected by remember { mutableStateOf("accent") }
    var input by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var qr by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    BackHandler { if (qr != null) qr = null else cancel() }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val code = qr
        if (code != null) {
            Key("Close QR") { qr = null }
            val image by produceState<Bitmap?>(null, code) {
                value = withContext(Dispatchers.Default) { runCatching { renderCode(code) }.getOrNull() }
                if (value == null) { error = "Couldn’t create QR image."; qr = null }
            }
            image?.let {
                Image(it.asImageBitmap(), "Theme QR code", Modifier.weight(1f).fillMaxWidth().padding(12.dp),
                    filterQuality = FilterQuality.None)
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Key("Cancel", click = cancel)
            val theme = draft.applied()
            if (!television) PrimaryButton(onClick = { theme?.let(save) }, enabled = theme != null) { Text("Save & apply") }
            else if (theme != null) Key("Save & apply", true) { save(theme) }
        }
        Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Heading("Custom theme")
            Text("Saving replaces the custom theme for this listener on this device.", color = muted)
            draft.palette?.let { p ->
                val shape = RoundedCornerShape(draft.corners.dp)
                val face = themeFont(draft.typeface)
                Column(Modifier.fillMaxWidth().background(rgb(p.canvas)).padding(draft.spacing.dp)
                    .background(rgb(p.surface), shape).border(1.dp, rgb(p.line), shape).padding(draft.spacing.dp)) {
                    Text("Now playing", color = rgb(p.muted), fontFamily = face)
                    Text(draft.name, color = rgb(p.heading), fontFamily = face, style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(6.dp))
                    Text("▶  Play", Modifier.background(rgb(p.action), shape).padding(8.dp),
                        color = rgb(p.onAction), fontFamily = face)
                }
            }
            draft.issue?.let { Text(it, color = warning) }
            OutlinedTextField(draft.name, { if (it.length <= 40) draft = draft.copy(name = it) },
                Modifier.fillMaxWidth(), label = { Text("Theme name") }, singleLine = true)
            if (!television) {
                Text("Color", style = MaterialTheme.typography.titleMedium)
                PhoneChoice("Color", ThemeDraft.labels.keys.toList(), selected, { ThemeDraft.labels.getValue(it) }) { selected = it }
            } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemeDraft.labels.forEach { (key, title) ->
                    Key(title, key == selected) { selected = key }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val color = draft.color(selected)
                Box(Modifier.size(44.dp).border(1.dp, muted).background(color?.let(::rgb) ?: panel))
                OutlinedTextField(draft.colors[selected].orEmpty(), {
                    if (it.length <= 7) draft = draft.copy(colors = draft.colors + (selected to it))
                }, Modifier.weight(1f), singleLine = true, label = { Text(ThemeDraft.labels.getValue(selected) + " · #RRGGBB") })
            }
            draft.color(selected)?.let { rgb ->
                for ((channel, shift) in listOf("Red" to 16, "Green" to 8, "Blue" to 0)) {
                    ThemeStep(channel, (rgb shr shift) and 255, 0..255, 8) { draft = draft.withChannel(selected, shift, it) }
                }
            }
            if (!television) {
                Text("Typeface", style = MaterialTheme.typography.titleMedium)
                PhoneChoice("Typeface", ThemeDraft.fonts, draft.typeface, { it.replaceFirstChar { c -> c.uppercase() } }) {
                    draft = draft.copy(typeface = it)
                }
            } else FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemeDraft.fonts.forEach { face ->
                    Key(face.replaceFirstChar { it.uppercase() }, draft.typeface == face) { draft = draft.copy(typeface = face) }
                }
            }
            ThemeStep("Corners", draft.corners, 0..24) { draft = draft.copy(corners = it) }
            ThemeStep("Spacing", draft.spacing, 8..24) { draft = draft.copy(spacing = it) }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Key("Reset edits") { draft = initial; error = "" }
                draft.json?.let { json ->
                    Key("Show QR") { qr = json }
                    if (!television) Key("Share theme") {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, json)
                        runCatching { context.startActivity(Intent.createChooser(send, "Share theme")) }
                            .onFailure { error = "Couldn’t open sharing." }
                    }
                }
            }
            if (!television) draft.json?.let { json ->
                var showJson by remember { mutableStateOf(false) }
                TextButton(onClick = { showJson = !showJson }) {
                    Text(if (showJson) "Hide theme JSON" else "Show theme JSON")
                }
                if (showJson) {
                    SelectionContainer {
                        Text(json, Modifier.fillMaxWidth().background(panel, RoundedCornerShape(12.dp)).padding(12.dp),
                            fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            Heading("Import a theme")
            OutlinedTextField(input, { input = it.take(ThemeDraft.LIMIT + 1)
                error = if (it.length > ThemeDraft.LIMIT) "Theme exceeds 4,096 characters." else "" }, Modifier.fillMaxWidth(), maxLines = 4,
                label = { Text("Paste OtoHari theme JSON") })
            Key("Preview import") {
                val imported = ThemeDraft.read(input)
                if (imported != null) { draft = imported; input = ""; error = ""; scope.launch { scroll.scrollTo(0) } }
                else error = "Check the theme. Use OtoHari v1 JSON up to 4,096 characters."
            }
            if (error.isNotEmpty()) Text(error, color = warning)
        }
    }
}

@Composable
private fun ThemeStep(title: String, value: Int, limits: IntRange, increment: Int = 1, change: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("$title · $value", Modifier.weight(1f))
        LabeledKey("−", description = "Decrease $title") { change((value - increment).coerceIn(limits)) }
        LabeledKey("+", description = "Increase $title") { change((value + increment).coerceIn(limits)) }
    }
}
