package app.otohari.listening

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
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
import kotlinx.coroutines.delay
import kotlin.math.*

private enum class VisualGroup(val title: String, val modes: List<Visualizer>) {
    Artwork("Artwork & Media", listOf(
        Visualizer.None, Visualizer.Walnut, Visualizer.Studio, Visualizer.Ivory,
        Visualizer.Tape, Visualizer.Portable, Visualizer.Deck,
        Visualizer.ClearCD, Visualizer.PortableCD
    )),
    Vibes("Vibes · 3D & MilkDrop", listOf(
        Visualizer.Stargate3D, Visualizer.NebulaWarp, Visualizer.FrequencyPeaks,
        Visualizer.SilkPhase, Visualizer.CoronaHalo, Visualizer.Kaleidoscope,
        Visualizer.GalaxyDrift, Visualizer.Spectrogram, Visualizer.LaserGrid,
        Visualizer.FloatingDiscs3D, Visualizer.EmberFlow, Visualizer.PrismBloom
    )),
    Retro("Retro / Winamp-Inspired", listOf(
        Visualizer.WinampBars, Visualizer.PhosphorScope
    )),
    Modern("Modern Reactive", listOf(
        Visualizer.PlasmaFlow, Visualizer.AmbientHalo
    ))
}

private fun Visualizer.tagline(): String = when (this) {
    Visualizer.None -> "Cover art or active player layout"
    Visualizer.Walnut -> "Warm wood plinth and vinyl platter"
    Visualizer.Studio -> "Dark slate deck with precision arm"
    Visualizer.Ivory -> "Cream turntable finish"
    Visualizer.Tape -> "Classic cassette deck with reels"
    Visualizer.Portable -> "Compact pocket cassette window"
    Visualizer.Deck -> "Brushed silver tape transport"
    Visualizer.ClearCD -> "Transparent lid over spinning disc"
    Visualizer.PortableCD -> "Circular portable disc player"
    Visualizer.Stargate3D -> "Receding 3D perspective portal rings"
    Visualizer.NebulaWarp -> "Swirling spiral curl vortex & stardust"
    Visualizer.FrequencyPeaks -> "Scrolling 3D ridge frequency topography"
    Visualizer.SilkPhase -> "Harmonic Lissajous phase silk ribbons"
    Visualizer.CoronaHalo -> "Radiant solar corona flares & eclipse core"
    Visualizer.Kaleidoscope -> "8-fold mirrored crystalline mandala"
    Visualizer.GalaxyDrift -> "Tilted 3-arm spiral galaxy & starfield"
    Visualizer.Spectrogram -> "Scrolling waterfall heatmap & live trace"
    Visualizer.LaserGrid -> "Perspective synthwave horizon & bass sun"
    Visualizer.FloatingDiscs3D -> "Depth-sorted 3D harmonic discs & orbital drift"
    Visualizer.EmberFlow -> "Luminous laminar flame ribbons & glowing embers"
    Visualizer.PrismBloom -> "Faceted crystal refraction & chromatic beams"
    Visualizer.WinampBars -> "Segmented LED bars with peak caps"
    Visualizer.PhosphorScope -> "Glowing CRT trace with trails"
    Visualizer.Stereo -> "Dual-channel L/R level meters"
    Visualizer.Spectrum -> "Live multi-band frequency bars"
    Visualizer.Mirror -> "Symmetric dual-direction bars"
    Visualizer.History -> "Scrolling stereo level trace"
    Visualizer.PlasmaFlow -> "Swirling bass/treble color ribbons"
    Visualizer.AmbientHalo -> "Breathing concentric accent rings"
    Visualizer.Radial -> "360° circular frequency ring"
    Visualizer.Aurora -> "Layered spectral curtain waves"
    Visualizer.Prism -> "Polygonal harmonic geometry"
}

@Composable
internal fun VisualChoices(player: LibraryPlayer, phoneMenu: Boolean = false,
                           fullVisual: ((Visualizer) -> Unit)? = null, open: (() -> Unit)? = null) {
    val language = LocalLanguage.current.active
    val mode by player.preferences.visualizer.collectAsState()
    val spinCD by player.preferences.spinCD.collectAsState()
    val speed by player.preferences.recordSpeed.collectAsState()
    val visualPalette by player.preferences.visualPalette.collectAsState()
    val visualSpeed by player.preferences.visualSpeed.collectAsState()
    var speeds by remember { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    MenuAction(!phoneMenu, R.drawable.oh_chart_no_axes_combined,
        if (open == null) "Visuals" else language[InterfaceLabel.PlaybackVisual], fullVisual == null && mode != Visualizer.None) { selecting = true }
    if (speeds) RecordSpeedPickerDialog(
        language = language,
        current = speed,
        onSelect = { option ->
            player.preferences.setRecordSpeed(option)
            speeds = false
            selecting = false
            open?.invoke()
        },
        onBack = { speeds = false }
    ) else if (selecting) VisualizerPickerDialog(
        language = language,
        mode = mode,
        fullVisual = fullVisual,
        spinCD = spinCD,
        speed = speed,
        visualPalette = visualPalette,
        visualSpeed = visualSpeed,
        onToggleSpin = { player.preferences.setSpinCD(!spinCD) },
        onOpenSpeed = { speeds = true },
        onSelectPalette = player.preferences::setVisualPalette,
        onSelectSpeed = player.preferences::setVisualSpeed,
        onSelect = { style ->
            if (fullVisual != null) {
                player.preferences.rememberSignal(style)
                fullVisual(style)
            } else {
                player.preferences.setVisualizer(style)
            }
            selecting = false
            open?.invoke()
        },
        onClose = { selecting = false }
    )
}

@Composable
private fun RecordSpeedPickerDialog(
    language: AppLanguage,
    current: RecordSpeed,
    onSelect: (RecordSpeed) -> Unit,
    onBack: () -> Unit
) {
    val scroll = rememberLazyListState(
        initialFirstVisibleItemIndex = (RecordSpeed.choices.indexOf(current) - 2).coerceAtLeast(0)
    )
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.safeDrawingPadding().padding(14.dp).widthIn(max = 420.dp).heightIn(max = 520.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = panel,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SubpageHeader(
                    title = language[InterfaceLabel.VisualSpeed],
                    backLabel = language[InterfaceLabel.Back],
                    back = onBack,
                    eyebrow = language[InterfaceLabel.PlaybackVisual]
                )
                LazyColumn(
                    Modifier.weight(1f, fill = false).heightIn(max = 360.dp),
                    state = scroll,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(RecordSpeed.choices.size) { i ->
                        val option = RecordSpeed.choices[i]
                        val active = option == current
                        Surface(
                            onClick = { onSelect(option) },
                            shape = RoundedCornerShape(12.dp),
                            color = if (active) actionFill else phoneRaised,
                            border = BorderStroke(
                                1.dp,
                                if (active) actionFill else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)
                            ),
                            modifier = Modifier.fillMaxWidth().semantics { selected = active }
                        ) {
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    option.title,
                                    Modifier.weight(1f),
                                    color = if (active) actionInk else lettering,
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                )
                                if (active) Icon(painterResource(R.drawable.oh_check), null, Modifier.size(18.dp), tint = actionInk)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VisualizerPickerDialog(
    language: AppLanguage,
    mode: Visualizer,
    fullVisual: ((Visualizer) -> Unit)?,
    spinCD: Boolean,
    speed: RecordSpeed,
    visualPalette: VisualPalette,
    visualSpeed: VisualSpeed,
    onToggleSpin: () -> Unit,
    onOpenSpeed: () -> Unit,
    onSelectPalette: (VisualPalette) -> Unit,
    onSelectSpeed: (VisualSpeed) -> Unit,
    onSelect: (Visualizer) -> Unit,
    onClose: () -> Unit
) {
    val groups = if (fullVisual != null) listOf(VisualGroup.Vibes, VisualGroup.Retro, VisualGroup.Modern) else VisualGroup.entries
    val accent = lime
    val showCustomizeAtTop = fullVisual != null || mode.audioReactive
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            Modifier.safeDrawingPadding().padding(14.dp).widthIn(max = 560.dp).heightIn(max = 760.dp).fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = panel,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            language[InterfaceLabel.PlaybackVisual],
                            color = lettering,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        val note = when {
                            fullVisual != null -> language[InterfaceLabel.VisualFull]
                            mode != Visualizer.None -> language[InterfaceLabel.VisualReplace]
                            else -> "Choose a deck finish or live audio visualizer"
                        }
                        Text(note, color = muted, style = MaterialTheme.typography.bodySmall)
                    }
                    SubpageCircleButton(language[InterfaceLabel.Close], R.drawable.oh_x, click = onClose)
                }

                if (fullVisual == null && (mode.disc || mode.turntable)) {
                    Surface(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = phoneRaised,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f))
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (mode.disc) {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Switch, onClick = onToggleSpin),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(painterResource(R.drawable.oh_disc_3), null, Modifier.size(20.dp), tint = lime)
                                    Text(language[InterfaceLabel.VisualSpin], Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
                                    ListeningSwitch(checked = spinCD, onCheckedChange = { onToggleSpin() })
                                }
                            }
                            if (mode.turntable) {
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClick = onOpenSpeed),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Icon(painterResource(R.drawable.oh_gauge), null, Modifier.size(20.dp), tint = lime)
                                    Text(language[InterfaceLabel.VisualSpeed], Modifier.weight(1f), color = lettering, fontWeight = FontWeight.Medium)
                                    Text(speed.title, color = lime, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                                    Icon(painterResource(R.drawable.oh_chevron_right), null, Modifier.size(18.dp), tint = muted)
                                }
                            }
                        }
                    }
                }

                Column(
                    Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (showCustomizeAtTop) {
                        PaletteAndSpeedCard(
                            palette = visualPalette,
                            speed = visualSpeed,
                            onSelectPalette = onSelectPalette,
                            onSelectSpeed = onSelectSpeed
                        )
                    }
                    for (group in groups) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                group.title.uppercase(),
                                color = muted,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp
                            )
                            for (pair in group.modes.chunked(2)) {
                                Row(
                                    Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    for (style in pair) {
                                        val isSelected = fullVisual == null && mode.upgraded == style
                                        VisualPreviewCard(
                                            style = style,
                                            title = style.label(language),
                                            tagline = style.tagline(),
                                            selected = isSelected,
                                            accent = accent,
                                            palette = visualPalette,
                                            modifier = Modifier.weight(1f).fillMaxHeight(),
                                            onClick = { onSelect(style) }
                                        )
                                    }
                                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                        if (!showCustomizeAtTop && group == VisualGroup.Vibes) {
                            PaletteAndSpeedCard(
                                palette = visualPalette,
                                speed = visualSpeed,
                                onSelectPalette = onSelectPalette,
                                onSelectSpeed = onSelectSpeed
                            )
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
        Text(
            "Palette & Speed",
            color = lime,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Palette", color = muted, style = MaterialTheme.typography.labelSmall)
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
            Text("Motion speed", color = muted, style = MaterialTheme.typography.labelSmall)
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
    tagline: String,
    selected: Boolean,
    accent: Color,
    palette: VisualPalette,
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
            Box(Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(10.dp))) {
                VisualPreviewSwatch(style, accent, palette, Modifier.fillMaxSize())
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
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    color = if (selected) accent else lettering,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    tagline,
                    color = muted,
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun VisualPreviewSwatch(mode: Visualizer, accent: Color, palette: VisualPalette = VisualPalette.Auto, modifier: Modifier = Modifier) {
    val palettePrimary = palette.primaryArgb?.let(::Color) ?: accent
    val paletteSecondary = palette.secondaryArgb?.let(::Color)
    val paletteGlow = palette.glowArgb?.let(::Color)
    val swatchSpectrum = if (paletteSecondary != null && paletteGlow != null) {
        listOf(paletteSecondary, palettePrimary, paletteGlow, paletteSecondary)
    } else {
        Light.Rainbow.colors.map { Color(it or 0xff000000.toInt()) }
    }
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val cy = h * 0.5f
        when (mode) {
            Visualizer.None -> {
                drawRect(Brush.linearGradient(listOf(Color(0xff1b2530), Color(0xff10161e))))
                drawRoundRect(
                    Brush.linearGradient(listOf(accent.copy(alpha = 0.7f), Color(0xff5ecaff).copy(alpha = 0.55f))),
                    Offset(w * 0.28f, h * 0.16f),
                    Size(w * 0.44f, h * 0.68f),
                    CornerRadius(6f)
                )
                drawCircle(Color.White.copy(alpha = 0.85f), h * 0.1f, Offset(w * 0.5f, cy))
            }
            Visualizer.Walnut, Visualizer.Studio, Visualizer.Ivory -> {
                val deck = when (mode) {
                    Visualizer.Walnut -> listOf(Color(0xff8e5836), Color(0xff4c2717))
                    Visualizer.Ivory -> listOf(Color(0xffefe4ce), Color(0xffbfb39c))
                    else -> listOf(Color(0xff303744), Color(0xff141820))
                }
                drawRect(Brush.linearGradient(deck))
                val cx = w * 0.44f
                drawCircle(Color(0xff141519), h * 0.38f, Offset(cx, cy))
                drawCircle(Color(0xff363942), h * 0.27f, Offset(cx, cy), style = Stroke(1.5f))
                drawCircle(accent, h * 0.14f, Offset(cx, cy))
                drawCircle(Color(0xff141519), 2.5f, Offset(cx, cy))
                drawLine(Color(0xffcfd4db), Offset(w * 0.82f, h * 0.2f), Offset(w * 0.68f, h * 0.74f), 3f, StrokeCap.Round)
            }
            Visualizer.Tape, Visualizer.Portable, Visualizer.Deck -> {
                val shell = when (mode) {
                    Visualizer.Portable -> Color(0xff2c3d4f)
                    Visualizer.Deck -> Color(0xffadb7c2)
                    else -> Color(0xff2b2927)
                }
                drawRect(Color(0xff101318))
                drawRoundRect(shell, Offset(w * 0.12f, h * 0.14f), Size(w * 0.76f, h * 0.72f), CornerRadius(8f))
                drawRoundRect(Color(0xff111317), Offset(w * 0.22f, h * 0.32f), Size(w * 0.56f, h * 0.36f), CornerRadius(4f))
                drawCircle(Color(0xffd8dde6), h * 0.11f, Offset(w * 0.35f, cy))
                drawCircle(Color(0xffd8dde6), h * 0.11f, Offset(w * 0.65f, cy))
            }
            Visualizer.ClearCD, Visualizer.PortableCD -> {
                drawRect(if (mode == Visualizer.ClearCD) Color(0xff161b24) else Color(0xff222a36))
                drawCircle(
                    Brush.sweepGradient(listOf(Color(0xff7dd3fc), Color(0xfff472b6), Color(0xffa7f3d0), Color(0xff7dd3fc)), Offset(w * 0.5f, cy)),
                    h * 0.39f,
                    Offset(w * 0.5f, cy)
                )
                drawCircle(Color(0xff161b24), h * 0.12f, Offset(w * 0.5f, cy))
                drawCircle(Color.White.copy(alpha = 0.6f), h * 0.16f, Offset(w * 0.5f, cy), style = Stroke(1.5f))
            }
            Visualizer.WinampBars -> {
                drawRect(Color(0xff070b15))
                val heights = floatArrayOf(0.45f, 0.78f, 0.92f, 0.64f, 0.85f, 0.52f, 0.74f, 0.40f, 0.62f, 0.32f)
                val peaks = floatArrayOf(0.68f, 0.88f, 0.98f, 0.80f, 0.94f, 0.70f, 0.84f, 0.58f, 0.75f, 0.48f)
                val step = (w - 20f) / heights.size
                for (i in heights.indices) {
                    val x = 12f + i * step
                    val segments = 8
                    val lit = (heights[i] * segments).roundToInt()
                    for (s in 0 until segments) {
                        val y = h - 10f - s * ((h - 18f) / segments)
                        val color = if (paletteSecondary != null && paletteGlow != null) {
                            when {
                                s >= 6 -> paletteGlow
                                s >= 4 -> palettePrimary
                                else -> paletteSecondary
                            }
                        } else {
                            when {
                                s >= 6 -> Color(0xffff4757)
                                s >= 4 -> Color(0xffffb020)
                                else -> Color(0xff3ce864)
                            }
                        }
                        drawRect(
                            if (s < lit) color else Color.White.copy(alpha = 0.08f),
                            Offset(x, y - 3.5f),
                            Size((step - 4f).coerceAtLeast(3f), 3f)
                        )
                    }
                    val py = h - 10f - peaks[i] * (h - 20f)
                    drawRect(Color.White, Offset(x, py), Size((step - 4f).coerceAtLeast(3f), 2.5f))
                }
            }
            Visualizer.PhosphorScope -> {
                drawRect(Color(0xff050c09))
                val gridCol = paletteSecondary?.copy(alpha = 0.35f) ?: Color(0xff1b4d34)
                val beamCol = if (palette == VisualPalette.Auto) Color(0xff38ff9c) else palettePrimary
                val trailCol = paletteSecondary ?: Color(0xff189e5a)
                val coreCol = if (paletteGlow != null) lerp(Color(0xfff4f8eb), paletteGlow, 0.3f) else Color(0xffd2ffe8)
                drawLine(gridCol, Offset(0f, cy), Offset(w, cy), 1f)
                val trail = Path()
                val main = Path()
                for (i in 0..32) {
                    val t = i / 32f
                    val x = 8f + t * (w - 16f)
                    val yTrail = cy - sin(t * PI * 4.5 + 0.5).toFloat() * (h * 0.24f)
                    val yMain = cy - (sin(t * PI * 4.5) * 0.7 + sin(t * PI * 9.0) * 0.3).toFloat() * (h * 0.32f)
                    if (i == 0) { trail.moveTo(x, yTrail); main.moveTo(x, yMain) }
                    else { trail.lineTo(x, yTrail); main.lineTo(x, yMain) }
                }
                drawPath(trail, trailCol.copy(alpha = 0.45f), style = Stroke(3f, cap = StrokeCap.Round))
                drawPath(main, beamCol, style = Stroke(4f, cap = StrokeCap.Round))
                drawPath(main, coreCol, style = Stroke(1.6f, cap = StrokeCap.Round))
            }
            Visualizer.Stereo -> {
                drawRect(Color(0xff070b15))
                val brush = if (paletteSecondary != null && paletteGlow != null) {
                    Brush.horizontalGradient(listOf(paletteSecondary, palettePrimary, paletteGlow))
                } else {
                    Brush.horizontalGradient(listOf(Color(0xff776dff), Color(0xff5ecaff), Color(0xff68ffd5), Color(0xffffce65)))
                }
                drawRoundRect(Color.White.copy(alpha = 0.1f), Offset(14f, h * 0.28f), Size(w - 28f, 9f), CornerRadius(4f))
                drawRoundRect(Color.White.copy(alpha = 0.1f), Offset(14f, h * 0.58f), Size(w - 28f, 9f), CornerRadius(4f))
                drawRoundRect(brush, Offset(14f, h * 0.28f), Size((w - 28f) * 0.78f, 9f), CornerRadius(4f))
                drawRoundRect(brush, Offset(14f, h * 0.58f), Size((w - 28f) * 0.62f, 9f), CornerRadius(4f))
            }
            Visualizer.Spectrum -> {
                drawRect(Color(0xff070b15))
                val bars = floatArrayOf(0.5f, 0.85f, 0.68f, 0.92f, 0.58f, 0.76f, 0.45f, 0.62f, 0.35f)
                val step = (w - 20f) / bars.size
                val brush = Brush.horizontalGradient(swatchSpectrum)
                for (i in bars.indices) {
                    val x = 12f + i * step
                    val bh = bars[i] * (h * 0.65f)
                    drawRoundRect(brush, Offset(x, h * 0.78f - bh), Size((step - 4f).coerceAtLeast(3f), bh), CornerRadius(2f))
                }
            }
            Visualizer.Mirror -> {
                drawRect(Color(0xff070b15))
                val bars = floatArrayOf(0.45f, 0.82f, 0.65f, 0.94f, 0.55f, 0.72f, 0.40f, 0.60f, 0.32f)
                val step = (w - 20f) / bars.size
                val brush = Brush.horizontalGradient(swatchSpectrum)
                for (i in bars.indices) {
                    val x = 12f + i * step
                    val half = bars[i] * (h * 0.38f)
                    drawRoundRect(brush, Offset(x, cy - half), Size((step - 4f).coerceAtLeast(3f), half * 2f), CornerRadius(2f))
                }
            }
            Visualizer.History -> {
                drawRect(Color(0xff070b15))
                val top = Path().apply { moveTo(8f, cy) }
                val bot = Path().apply { moveTo(8f, cy) }
                val heights = floatArrayOf(0.2f, 0.55f, 0.38f, 0.82f, 0.64f, 0.42f, 0.75f, 0.50f, 0.30f)
                for (i in heights.indices) {
                    val x = 8f + i * ((w - 16f) / (heights.size - 1))
                    top.lineTo(x, cy - heights[i] * (h * 0.38f))
                    bot.lineTo(x, cy + heights[i] * 0.85f * (h * 0.38f))
                }
                drawPath(top, paletteSecondary ?: Color(0xff63b8ff), style = Stroke(2.5f, cap = StrokeCap.Round))
                drawPath(bot, paletteGlow ?: Color(0xffff7c92), style = Stroke(2.5f, cap = StrokeCap.Round))
            }
            Visualizer.PlasmaFlow -> {
                drawRect(Color(0xff0b091c))
                val orbA = paletteGlow ?: Color(0xffff4fd8)
                val orbB = paletteSecondary ?: Color(0xff38bdf8)
                val waveColors = if (paletteSecondary != null && paletteGlow != null) {
                    listOf(paletteSecondary, palettePrimary, paletteGlow)
                } else {
                    listOf(Color(0xffa855f7), Color(0xff38bdf8), Color(0xfff472b6))
                }
                drawCircle(
                    Brush.radialGradient(listOf(orbA.copy(alpha = 0.6f), Color.Transparent), Offset(w * 0.32f, h * 0.45f), h * 0.7f),
                    h * 0.7f,
                    Offset(w * 0.32f, h * 0.45f)
                )
                drawCircle(
                    Brush.radialGradient(listOf(orbB.copy(alpha = 0.55f), Color.Transparent), Offset(w * 0.72f, h * 0.55f), h * 0.65f),
                    h * 0.65f,
                    Offset(w * 0.72f, h * 0.55f)
                )
                val wave = Path()
                for (i in 0..24) {
                    val t = i / 24f
                    val x = t * w
                    val y = cy + sin(t * PI * 3.0).toFloat() * (h * 0.2f)
                    if (i == 0) wave.moveTo(x, y) else wave.lineTo(x, y)
                }
                drawPath(wave, Brush.horizontalGradient(waveColors), style = Stroke(3f))
            }
            Visualizer.AmbientHalo -> {
                drawRect(Color(0xff090d16))
                val c = Offset(w * 0.5f, cy)
                drawCircle(Brush.radialGradient(listOf((paletteGlow ?: palettePrimary).copy(alpha = 0.35f), Color.Transparent), c, h * 0.46f), h * 0.46f, c)
                for ((idx, r) in listOf(0.16f, 0.27f, 0.39f).withIndex()) {
                    val ringCol = if (idx == 1 && paletteSecondary != null) paletteSecondary else palettePrimary
                    drawCircle(ringCol.copy(alpha = 0.85f - idx * 0.22f), h * r, c, style = Stroke(2.2f - idx * 0.4f))
                }
            }
            Visualizer.Radial -> {
                drawRect(Color(0xff070b15))
                val c = Offset(w * 0.5f, cy)
                for (i in 0 until 18) {
                    val angle = i * (2 * PI / 18)
                    val len = h * (0.24f + 0.16f * sin(i * 1.4).toFloat().absoluteValue)
                    val color = swatchSpectrum[i % swatchSpectrum.size]
                    drawLine(
                        color,
                        Offset(c.x + cos(angle).toFloat() * (h * 0.13f), c.y + sin(angle).toFloat() * (h * 0.13f)),
                        Offset(c.x + cos(angle).toFloat() * len, c.y + sin(angle).toFloat() * len),
                        2.4f,
                        StrokeCap.Round
                    )
                }
            }
            Visualizer.Aurora -> {
                drawRect(Color(0xff070b15))
                val brush = Brush.horizontalGradient(swatchSpectrum)
                for (layer in 0..2) {
                    val p = Path()
                    val base = h * (0.42f + layer * 0.16f)
                    for (i in 0..20) {
                        val t = i / 20f
                        val y = base - sin(t * PI * 2.5 + layer).toFloat() * (h * 0.12f)
                        if (i == 0) p.moveTo(t * w, y) else p.lineTo(t * w, y)
                    }
                    drawPath(p, brush, alpha = 0.9f - layer * 0.25f, style = Stroke(2.5f))
                }
            }
            Visualizer.Prism -> {
                drawRect(Color(0xff070b15))
                val c = Offset(w * 0.5f, cy)
                val brush = Brush.horizontalGradient(swatchSpectrum)
                for (layer in 0..2) {
                    val poly = Path()
                    val r = h * (0.20f + layer * 0.10f)
                    for (v in 0..6) {
                        val a = v * (2 * PI / 6) + layer * 0.25
                        val x = c.x + cos(a).toFloat() * r
                        val y = c.y + sin(a).toFloat() * r
                        if (v == 0) poly.moveTo(x, y) else poly.lineTo(x, y)
                    }
                    drawPath(poly, brush, alpha = 0.85f - layer * 0.2f, style = Stroke(2.2f))
                }
            }
            Visualizer.Stargate3D, Visualizer.NebulaWarp, Visualizer.FrequencyPeaks,
            Visualizer.SilkPhase, Visualizer.CoronaHalo, Visualizer.Kaleidoscope,
            Visualizer.GalaxyDrift, Visualizer.Spectrogram, Visualizer.LaserGrid,
            Visualizer.FloatingDiscs3D, Visualizer.EmberFlow, Visualizer.PrismBloom -> {
                drawVibeSwatch(mode, accent, palette)
            }
        }
    }
}

@Composable
internal fun FullVisual(account: DroppedNeedle.Session, library: LibraryPlayer, track: Track,
                        mode: Visualizer, playing: Boolean, active: Boolean, television: Boolean,
                        change: (Visualizer) -> Unit, close: () -> Unit) {
    androidx.activity.compose.BackHandler(onBack = close)
    val language = LocalLanguage.current.active
    val activeMode = mode.upgraded
    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.weight(1f, fill = false), contentAlignment = Alignment.Center) {
                PlayerVisual(account, library, track, activeMode, Modifier.aspectRatio(1f), active)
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
                LabeledKey(activeMode.label(language) + "  ›", language[InterfaceLabel.VisualNext] + " · " + activeMode.label(language), false) { change(activeMode.nextSignal) }
            }
            TransportKey(if (playing) language[InterfaceLabel.Pause] else language[InterfaceLabel.Play],
                if (playing) Transport.Pause else Transport.Play, click = library::toggle)
        }
    }
}

private val Visualizer.usesLiveCanvas get() = when (upgraded) {
    Visualizer.WinampBars, Visualizer.PhosphorScope, Visualizer.PlasmaFlow, Visualizer.AmbientHalo,
    Visualizer.Stargate3D, Visualizer.NebulaWarp, Visualizer.FrequencyPeaks, Visualizer.SilkPhase,
    Visualizer.CoronaHalo, Visualizer.Kaleidoscope, Visualizer.GalaxyDrift, Visualizer.Spectrogram,
    Visualizer.LaserGrid, Visualizer.FloatingDiscs3D, Visualizer.EmberFlow, Visualizer.PrismBloom -> true
    else -> false
}

@Composable
internal fun PlayerVisual(account: DroppedNeedle.Session, player: LibraryPlayer, track: Track, selected: Visualizer,
                          modifier: Modifier, active: Boolean, interactive: Boolean = true, artwork: PlayerTile? = null) {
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
    if (mode.usesLiveCanvas) {
        LiveCanvasVisualizer(account, player, track, mode, modifier, language)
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
    val visualPalette by player.preferences.visualPalette.collectAsState()
    val brushes = remember(visualPalette) {
        val primary = visualPalette.primaryArgb?.let(::Color)
        val secondary = visualPalette.secondaryArgb?.let(::Color)
        val glow = visualPalette.glowArgb?.let(::Color)
        Light.entries.associateWith { light ->
            val colors = if (primary != null && secondary != null && glow != null && light != Light.White) {
                when (light) {
                    Light.Cool -> listOf(secondary, primary, glow)
                    Light.Warm -> listOf(glow, primary, secondary)
                    else -> listOf(secondary, glow, primary, secondary)
                }
            } else {
                light.colors.map { Color(it or 0xff000000.toInt()) }
            }
            Brush.horizontalGradient(colors, 65f, 935f)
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
    val beatPulse: Float = 0f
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
    var frame by remember(activeMode, track) { mutableStateOf<LiveVisualFrame?>(null) }
    var unavailable by remember(activeMode, track) { mutableStateOf(false) }
    var paused by remember(activeMode, track) { mutableStateOf(false) }
    val accent = lime
    val visualPalette by player.preferences.visualPalette.collectAsState()
    val visualSpeed by player.preferences.visualSpeed.collectAsState()
    val currentSpeed by rememberUpdatedState(visualSpeed)

    LaunchedEffect(player, activeMode, track) {
        val smoothedBands = FloatArray(8)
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
                time += dt * speedScale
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
                beatPulse = beatPulse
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
                    resetState()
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
                        val dt = if (lastNanos == 0L) 1f / 60f else ((now - lastNanos) / 1e9f).coerceIn(0.004f, 0.05f)
                        lastNanos = now
                        step(values, dt, reduced = false)
                    }
                }
            }
        } finally {
            player.stopVisuals()
        }
    }

    val backdrop = vibeBackdrop(activeMode)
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
        } else {
            Canvas(Modifier.fillMaxSize()) {
                when (activeMode) {
                    Visualizer.WinampBars -> drawWinampBars(current, accent, visualPalette)
                    Visualizer.PhosphorScope -> drawPhosphorScope(current, visualPalette)
                    Visualizer.PlasmaFlow -> drawPlasmaFlow(current, accent, visualPalette)
                    Visualizer.AmbientHalo -> drawAmbientHalo(current, accent, visualPalette)
                    else -> drawVibeVisualizer(activeMode, current, accent, visualPalette)
                }
            }
            Text(
                activeMode.label(language),
                Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                color = Color(0xffd2daed),
                fontSize = 13.sp
            )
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
