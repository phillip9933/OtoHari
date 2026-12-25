package app.otohari.listening

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import app.otohari.core.VisualPalette
import app.otohari.core.Visualizer
import kotlin.math.*

private val VibeObsidian = Color(0xff060a08)
private val VibeDeepSpace = Color(0xff060812)
private val VibeLime = Color(0xffb8ef64)
private val VibeMint = Color(0xff52f6b9)
private val VibeEmerald = Color(0xff1e8f60)
private val VibeCyan = Color(0xff49d5ff)
private val VibeViolet = Color(0xffa855f7)
private val VibeMagenta = Color(0xfff472b6)
private val VibeAmber = Color(0xffffb84d)
private val VibeGold = Color(0xffffd16e)
private val VibeIvory = Color(0xfff4f8eb)

internal fun vibeBackdrop(mode: Visualizer): Color = when (mode.upgraded) {
    Visualizer.PhosphorScope -> Color(0xff050c09)
    Visualizer.FrequencyPeaks, Visualizer.Spectrogram -> VibeObsidian
    Visualizer.Stargate3D, Visualizer.NebulaWarp, Visualizer.GalaxyDrift,
    Visualizer.LaserGrid, Visualizer.FloatingDiscs3D -> VibeDeepSpace
    Visualizer.Kaleidoscope -> Color(0xff080710)
    Visualizer.CoronaHalo -> Color(0xff08060a)
    Visualizer.SilkPhase -> Color(0xff060a0f)
    Visualizer.EmberFlow -> Color(0xff0c0605)
    Visualizer.PrismBloom -> Color(0xff070811)
    else -> Color(0xff070b15)
}

internal fun DrawScope.drawVibeVisualizer(
    mode: Visualizer,
    frame: LiveVisualFrame,
    accent: Color,
    palette: VisualPalette = VisualPalette.Auto
) {
    when (mode.upgraded) {
        Visualizer.Stargate3D -> drawStargate3D(frame, accent, palette)
        Visualizer.NebulaWarp -> drawNebulaWarp(frame, accent, palette)
        Visualizer.FrequencyPeaks -> drawFrequencyPeaks(frame, accent, palette)
        Visualizer.SilkPhase -> drawSilkPhase(frame, accent, palette)
        Visualizer.CoronaHalo -> drawCoronaHalo(frame, accent, palette)
        Visualizer.Kaleidoscope -> drawKaleidoscope(frame, accent, palette)
        Visualizer.GalaxyDrift -> drawGalaxyDrift(frame, accent, palette)
        Visualizer.Spectrogram -> drawSpectrogram(frame, accent, palette)
        Visualizer.LaserGrid -> drawLaserGrid(frame, accent, palette)
        Visualizer.FloatingDiscs3D -> drawFloatingDiscs3D(frame, accent, palette)
        Visualizer.EmberFlow -> drawEmberFlow(frame, accent, palette)
        Visualizer.PrismBloom -> drawPrismBloom(frame, accent, palette)
        else -> Unit
    }
}

internal fun DrawScope.drawVibeSwatch(
    mode: Visualizer,
    accent: Color,
    palette: VisualPalette = VisualPalette.Auto
): Boolean {
    when (mode.upgraded) {
        Visualizer.Stargate3D -> swatchStargate3D(accent, palette)
        Visualizer.NebulaWarp -> swatchNebulaWarp(accent, palette)
        Visualizer.FrequencyPeaks -> swatchFrequencyPeaks(accent, palette)
        Visualizer.SilkPhase -> swatchSilkPhase(accent, palette)
        Visualizer.CoronaHalo -> swatchCoronaHalo(accent, palette)
        Visualizer.Kaleidoscope -> swatchKaleidoscope(accent, palette)
        Visualizer.GalaxyDrift -> swatchGalaxyDrift(accent, palette)
        Visualizer.Spectrogram -> swatchSpectrogram(accent, palette)
        Visualizer.LaserGrid -> swatchLaserGrid(accent, palette)
        Visualizer.FloatingDiscs3D -> swatchFloatingDiscs3D(accent, palette)
        Visualizer.EmberFlow -> swatchEmberFlow(accent, palette)
        Visualizer.PrismBloom -> swatchPrismBloom(accent, palette)
        else -> return false
    }
    return true
}

private data class ResolvedVibeColors(
    val primary: Color,
    val secondary: Color,
    val glow: Color
)

private fun resolveVibeColors(
    palette: VisualPalette,
    defaultPrimary: Color,
    defaultSecondary: Color,
    defaultGlow: Color
): ResolvedVibeColors = if (palette == VisualPalette.Auto) {
    ResolvedVibeColors(defaultPrimary, defaultSecondary, defaultGlow)
} else {
    ResolvedVibeColors(
        primary = palette.primaryArgb?.let(::Color) ?: defaultPrimary,
        secondary = palette.secondaryArgb?.let(::Color) ?: defaultSecondary,
        glow = palette.glowArgb?.let(::Color) ?: defaultGlow
    )
}

private fun lerpf(a: Float, b: Float, t: Float): Float = a + (b - a) * t

private fun sampleBand(bands: FloatArray, t: Float, loop: Boolean = false): Float {
    if (bands.isEmpty()) return 0f
    val clamped = t.coerceIn(0f, 1f)
    val span = if (loop) bands.size.toFloat() else (bands.size - 1).toFloat()
    val pos = clamped * span
    val i0 = pos.toInt().coerceIn(0, bands.lastIndex)
    val i1 = if (loop) (i0 + 1) % bands.size else (i0 + 1).coerceAtMost(bands.lastIndex)
    val u = pos - pos.toInt()
    val smooth = u * u * (3f - 2f * u)
    return lerpf(bands[i0], bands[i1], smooth)
}

private fun spectrogramColor(value: Float, accent: Color, palette: VisualPalette = VisualPalette.Auto): Color {
    val v = value.coerceIn(0f, 1f)
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.35f), VibeMint, Color(0xff0f3524))
    val shadow = if (palette == VisualPalette.Auto) Color(0xff0f3524) else lerp(Color(0xff060c09), colors.glow, 0.35f)
    return when {
        v < 0.22f -> lerp(Color(0xff060c09), shadow, v / 0.22f)
        v < 0.54f -> lerp(shadow, colors.secondary, (v - 0.22f) / 0.32f)
        v < 0.82f -> lerp(colors.secondary, colors.primary, (v - 0.54f) / 0.28f)
        else -> lerp(colors.primary, VibeIvory, (v - 0.82f) / 0.18f)
    }
}

private fun buildPolygonPath(cx: Float, cy: Float, radius: Float, sides: Int, rotation: Float): Path {
    val path = Path()
    for (i in 0 until sides) {
        val a = rotation + i * (2f * PI.toFloat() / sides)
        val x = cx + cos(a) * radius
        val y = cy + sin(a) * radius
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    return path
}

// ---------------------------------------------------------------------------
// 1. Stargate 3D — 10 receding 3D perspective portal rings
// ---------------------------------------------------------------------------
private fun DrawScope.drawStargate3D(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.35f), VibeCyan, VibeEmerald)
    val minDim = size.minDimension
    val swayX = sin(frame.time * 1.15f) * minDim * 0.035f * (0.3f + frame.bass)
    val swayY = cos(frame.time * 0.90f) * minDim * 0.025f * (0.3f + frame.mid)
    val cx = size.width * 0.5f + swayX
    val cy = size.height * 0.5f + swayY
    val center = Offset(cx, cy)

    // Deep wormhole atmospheric bloom
    drawCircle(
        Brush.radialGradient(
            listOf(
                colors.secondary.copy(alpha = 0.24f + 0.22f * frame.bass),
                colors.glow.copy(alpha = 0.14f + 0.12f * frame.energy),
                Color.Transparent
            ),
            center,
            minDim * 0.65f
        ),
        minDim * 0.65f,
        center
    )

    // Subtle radial warp rays on beat
    val rayAlpha = (0.06f + 0.16f * frame.beatPulse + 0.08f * frame.treble).coerceIn(0f, 0.35f)
    for (k in 0 until 8) {
        val a = k * (PI.toFloat() / 4f) + frame.phase * 0.12f
        val inner = minDim * 0.06f
        val outer = minDim * (0.48f + 0.08f * frame.bass)
        drawLine(
            colors.secondary.copy(alpha = rayAlpha),
            Offset(cx + cos(a) * inner, cy + sin(a) * inner),
            Offset(cx + cos(a) * outer, cy + sin(a) * outer),
            strokeWidth = 1.4f
        )
    }

    // 10 receding rings sorted far-to-near
    data class RingSpec(val z: Float, val idx: Int)
    val travel = (frame.time * 0.34f) % 1f
    val rings = (0 until 10).map { idx ->
        val raw = ((idx / 10f) - travel + 1f) % 1f
        RingSpec(0.05f + raw * 0.95f, idx)
    }.sortedByDescending { it.z }

    for ((z, idx) in rings) {
        val persp = 1f / (0.28f + z * 2.05f)
        val band = sampleBand(frame.bands, idx / 9f)
        val radius = (minDim * 0.44f * persp * (1f + frame.bass * 0.16f + band * 0.13f))
            .coerceIn(minDim * 0.04f, minDim * 0.72f)
        val depthFade = ((1f - z) * 1.15f).coerceIn(0f, 1f) * ((z - 0.05f) / 0.09f).coerceIn(0f, 1f)
        val rot = (if (idx % 2 == 0) 1f else -1f) * (frame.phase * 0.24f + frame.mid * 0.65f) + idx * 0.26f
        val color = when {
            z > 0.62f -> lerp(colors.glow, colors.secondary, (1f - z) / 0.38f)
            z > 0.28f -> lerp(colors.secondary, colors.primary, (0.62f - z) / 0.34f)
            else -> lerp(colors.primary, VibeIvory, (0.28f - z) / 0.23f)
        }
        val strokeW = (1.6f + persp * 1.8f).coerceIn(1.2f, 5.5f)
        val alpha = (depthFade * (0.58f + 0.38f * frame.energy)).coerceIn(0.08f, 0.96f)

        if (idx % 2 == 0) {
            val poly = buildPolygonPath(cx, cy, radius, 8, rot)
            drawPath(poly, color.copy(alpha = alpha * 0.20f), style = Stroke(strokeW * 3.4f, join = StrokeJoin.Round))
            drawPath(poly, color.copy(alpha = alpha), style = Stroke(strokeW, join = StrokeJoin.Round))
            // Specular highlight arc on top-left two facets
            val spec = Path()
            for (v in 0..2) {
                val a = rot + (v + 5) * (2f * PI.toFloat() / 8f)
                val px = cx + cos(a) * radius
                val py = cy + sin(a) * radius
                if (v == 0) spec.moveTo(px, py) else spec.lineTo(px, py)
            }
            drawPath(spec, VibeIvory.copy(alpha = alpha * 0.65f), style = Stroke((strokeW * 0.55f).coerceAtLeast(1f), cap = StrokeCap.Round))
        } else {
            drawCircle(color.copy(alpha = alpha * 0.18f), radius, center, style = Stroke(strokeW * 3.2f))
            drawCircle(color.copy(alpha = alpha), radius, center, style = Stroke(strokeW))
            drawArc(
                color = VibeIvory.copy(alpha = alpha * 0.6f),
                startAngle = Math.toDegrees(rot.toDouble()).toFloat() - 35f,
                sweepAngle = 70f,
                useCenter = false,
                topLeft = Offset(cx - radius, cy - radius),
                size = Size(radius * 2f, radius * 2f),
                style = Stroke((strokeW * 0.5f).coerceAtLeast(1f), cap = StrokeCap.Round)
            )
        }
    }

    // Center singularity portal spark
    val coreR = minDim * (0.045f + 0.03f * frame.beatPulse)
    drawCircle(
        Brush.radialGradient(listOf(VibeIvory.copy(alpha = 0.85f), colors.secondary.copy(alpha = 0.35f), Color.Transparent), center, coreR * 2.2f),
        coreR * 2.2f,
        center
    )
}

// ---------------------------------------------------------------------------
// 2. Nebula Warp — MilkDrop Geiss / Fluid Vortex
// ---------------------------------------------------------------------------
private fun DrawScope.drawNebulaWarp(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeViolet)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val center = Offset(cx, cy)
    val minDim = size.minDimension
    val maxR = minDim * 0.48f

    // Glassy chromatic core (kept crisp and focused)
    val coreColor = lerp(colors.secondary, colors.glow, frame.centroid.coerceIn(0f, 1f))
    drawCircle(
        Brush.radialGradient(
            listOf(
                VibeIvory.copy(alpha = 0.35f + 0.25f * frame.beatPulse),
                colors.primary.copy(alpha = 0.26f + 0.20f * frame.bass),
                coreColor.copy(alpha = 0.16f + 0.14f * frame.mid),
                Color.Transparent
            ),
            center,
            maxR * (0.72f + 0.22f * frame.bass)
        ),
        maxR * (0.72f + 0.22f * frame.bass),
        center
    )

    val ribbonBrushes = if (palette == VisualPalette.Auto) {
        listOf(
            Brush.radialGradient(listOf(VibeIvory, VibeLime, VibeCyan), center, maxR),
            Brush.radialGradient(listOf(VibeCyan, VibeMint, VibeViolet), center, maxR),
            Brush.radialGradient(listOf(VibeGold, VibeMagenta, VibeCyan), center, maxR)
        )
    } else {
        listOf(
            Brush.radialGradient(listOf(VibeIvory, colors.primary, colors.secondary), center, maxR),
            Brush.radialGradient(listOf(colors.secondary, colors.glow, colors.primary), center, maxR),
            Brush.radialGradient(listOf(colors.glow, colors.primary, colors.secondary), center, maxR)
        )
    }

    // 6 swirling spiral curl ribbons
    val arms = 6
    val steps = 46
    for (arm in 0 until arms) {
        val baseAngle = arm * (2f * PI.toFloat() / arms) + frame.phase * 0.22f
        val path = Path()
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val band = sampleBand(frame.bands, t)
            val r = maxR * (0.06f + t * (0.86f + 0.10f * frame.bass))
            val curl = sin(t * 5.2f - frame.phase * 0.95f + arm * 0.7f) * (0.24f + 0.34f * frame.mid)
            val ripple = band * 0.28f * sin(t * 9f + frame.phase)
            val theta = baseAngle + t * (2.65f + 1.45f * frame.bass) + curl + ripple
            val x = cx + cos(theta) * r
            val y = cy + sin(theta) * r
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val brush = ribbonBrushes[arm % ribbonBrushes.size]
        drawPath(path, brush, alpha = 0.18f + 0.12f * frame.energy, style = Stroke(11f, cap = StrokeCap.Round))
        drawPath(path, brush, alpha = 0.78f + 0.18f * frame.energy, style = Stroke(2.5f, cap = StrokeCap.Round))
        drawPath(path, VibeIvory, alpha = 0.32f + 0.25f * frame.treble, style = Stroke(1.0f, cap = StrokeCap.Round))
    }

    // 24 drifting stardust filaments
    for (p in 0 until 24) {
        val seed = (p * 0.6180339f) % 1f
        val orbit = ((seed + frame.time * (0.07f + 0.05f * (p % 3))) % 1f)
        val r = maxR * (0.14f + orbit * 0.84f)
        val theta = seed * 2f * PI.toFloat() * 3f + orbit * 2.8f + frame.phase * 0.24f
        val px = cx + cos(theta) * r
        val py = cy + sin(theta) * r
        val tangent = theta + PI.toFloat() * 0.42f
        val streak = minDim * (0.012f + 0.024f * frame.treble + 0.014f * frame.beatPulse)
        val col = if (p % 3 == 0) colors.primary else if (p % 3 == 1) colors.secondary else VibeIvory
        val fade = (sin(orbit * PI.toFloat())).coerceIn(0.15f, 1f)
        drawLine(
            col.copy(alpha = fade * (0.55f + 0.4f * frame.treble)),
            Offset(px - cos(tangent) * streak * 0.5f, py - sin(tangent) * streak * 0.5f),
            Offset(px + cos(tangent) * streak * 0.5f, py + sin(tangent) * streak * 0.5f),
            strokeWidth = 1.8f,
            cap = StrokeCap.Round
        )
    }
}

// ---------------------------------------------------------------------------
// 3. 3D Frequency Peaks — Vibralizer Peaks 3D scrolling ridge topography
// ---------------------------------------------------------------------------
private fun DrawScope.drawFrequencyPeaks(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val yHorizon = h * 0.22f
    val yNear = h * 0.86f
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeMint, VibeEmerald)
    val horizonGlow = if (palette == VisualPalette.Auto) Color(0xff10291c) else lerp(VibeObsidian, colors.glow, 0.20f)
    val ridgeTint = if (palette == VisualPalette.Auto) Color(0xff10261b) else lerp(VibeObsidian, colors.glow, 0.16f)

    // Atmospheric obsidian-emerald glow behind horizon
    drawRect(
        Brush.verticalGradient(
            listOf(Color(0xff060a08), horizonGlow, Color(0xff07100c), Color(0xff050807)),
            startY = 0f,
            endY = h
        )
    )

    val rowCount = 20
    val cols = 32
    val rows = frame.historyRows
    val ridgeXs = Array(rowCount) { FloatArray(cols + 1) }
    val ridgeYs = Array(rowCount) { FloatArray(cols + 1) }

    // Compute 3D perspective vertex grid
    for (row in 0 until rowCount) {
        val z = row / (rowCount - 1f) // 0 = nearest, 1 = farthest
        val persp = 1f / (1f + z * 2.35f)
        val baseY = lerpf(yNear, yHorizon, 1f - persp)
        val halfW = w * lerpf(0.47f, 0.20f, z)
        val histIdx = ((row * (rows.size - 1).coerceAtLeast(0)) / (rowCount - 1)).coerceIn(0, (rows.size - 1).coerceAtLeast(0))
        val spectrum = if (rows.isNotEmpty()) rows[histIdx] else frame.bands

        for (c in 0..cols) {
            val u = c / cols.toFloat()
            val ridgeEnvelope = 0.55f + 0.45f * sin(u * PI.toFloat()).pow(0.65f)
            val valBand = sampleBand(spectrum, u)
            val microPeak = 0.08f * sin(u * 19f + row * 0.6f).absoluteValue * valBand
            val elevation = (valBand * ridgeEnvelope + microPeak) * h * 0.38f * persp
            ridgeXs[row][c] = cx + (u - 0.5f) * 2f * halfW
            ridgeYs[row][c] = (baseY - elevation).coerceIn(h * 0.06f, h * 0.94f)
        }
    }

    // Painter's algorithm: far -> near
    for (row in rowCount - 1 downTo 0) {
        val z = row / (rowCount - 1f)
        val ridge = Path()
        val fill = Path()
        for (c in 0..cols) {
            val x = ridgeXs[row][c]
            val y = ridgeYs[row][c]
            if (c == 0) {
                ridge.moveTo(x, y)
                fill.moveTo(x, y)
            } else {
                ridge.lineTo(x, y)
                fill.lineTo(x, y)
            }
        }
        fill.lineTo(ridgeXs[row][cols], h)
        fill.lineTo(ridgeXs[row][0], h)
        fill.close()

        val fillAlpha = lerpf(0.92f, 0.55f, z)
        val fillTop = lerp(ridgeTint, Color(0xff07110d), z)
        drawPath(
            fill,
            Brush.verticalGradient(listOf(fillTop.copy(alpha = fillAlpha), VibeObsidian.copy(alpha = 0.96f)))
        )

        // Subtle longitudinal wireframe ribs connecting to the row behind
        if (row < rowCount - 1) {
            val ribAlpha = (1f - z) * 0.16f
            for (c in 0..cols step 4) {
                drawLine(
                    colors.secondary.copy(alpha = ribAlpha),
                    Offset(ridgeXs[row][c], ridgeYs[row][c]),
                    Offset(ridgeXs[row + 1][c], ridgeYs[row + 1][c]),
                    strokeWidth = 1f
                )
            }
        }

        val crestColor = when {
            row == 0 -> colors.primary
            z < 0.45f -> lerp(colors.primary, colors.secondary, z / 0.45f)
            else -> lerp(colors.secondary, colors.glow, (z - 0.45f) / 0.55f)
        }
        val lineAlpha = lerpf(0.96f, 0.24f, z.pow(0.8f))
        if (row <= 2) {
            drawPath(ridge, crestColor.copy(alpha = lineAlpha * 0.22f), style = Stroke(7f - row * 1.5f, cap = StrokeCap.Round))
        }
        drawPath(
            ridge,
            crestColor.copy(alpha = lineAlpha),
            style = Stroke(lerpf(2.8f, 1.1f, z), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        if (row == 0) {
            drawPath(ridge, VibeIvory.copy(alpha = 0.55f + 0.3f * frame.energy), style = Stroke(1.1f, cap = StrokeCap.Round))
        }
    }
}

// ---------------------------------------------------------------------------
// 4. Silk Phase Scope — Vibralizer Phase 3D Lissajous silk ribbons
// ---------------------------------------------------------------------------
private fun DrawScope.drawSilkPhase(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.35f), VibeCyan, VibeViolet)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val minDim = size.minDimension
    val radius = minDim * 0.41f

    // Precision studio phase reticle
    val reticle = colors.secondary.copy(alpha = 0.09f)
    drawCircle(reticle, radius * 0.92f, Offset(cx, cy), style = Stroke(1f))
    drawCircle(reticle, radius * 0.52f, Offset(cx, cy), style = Stroke(1f))
    drawLine(reticle, Offset(cx - radius, cy), Offset(cx + radius, cy), 1f)
    drawLine(reticle, Offset(cx, cy - radius), Offset(cx, cy + radius), 1f)

    val rows = frame.historyRows
    val echoCount = rows.size.coerceIn(1, 6)
    val midTint = if (palette == VisualPalette.Auto) VibeMint else lerp(colors.secondary, colors.primary, 0.5f)
    val silkBrush = Brush.linearGradient(listOf(colors.secondary, midTint, colors.primary, VibeIvory))

    for (age in echoCount - 1 downTo 0) {
        val spectrum = if (age < rows.size) rows[age] else frame.bands
        val eBass = (spectrum[0] + spectrum[1]) * 0.5f
        val eMid = (spectrum[2] + spectrum[3] + spectrum[4]) / 3f
        val eTreble = (spectrum[5] + spectrum[6] + spectrum[7]) / 3f

        val decay = 1f - (age / 6f)
        val p0 = frame.phase * 0.55f - age * 0.14f
        val p1 = frame.phase * 0.38f + eTreble * 2.1f - age * 0.11f
        val p2 = frame.phase * 0.85f + eMid * 1.7f

        val path = Path()
        val samples = 112
        for (i in 0..samples) {
            val t = (i / samples.toFloat()) * 2f * PI.toFloat()
            val nx = 0.56f * sin(2f * t + p0) +
                0.28f * (0.3f + eBass) * sin(3f * t - p1) +
                0.16f * eTreble * cos(7f * t + p2)
            val ny = 0.56f * sin(3f * t + p1 + 0.65f) +
                0.28f * (0.3f + eMid) * cos(4f * t + p0) +
                0.16f * eTreble * sin(8f * t - p2)
            val zTilt = 0.90f + 0.14f * cos(t * 2f + frame.phase * 0.4f)
            val px = cx + nx * radius * zTilt * (0.72f + 0.36f * eBass)
            val py = cy + ny * radius * zTilt * (0.72f + 0.36f * eMid)
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()

        if (age == 0) {
            drawPath(path, silkBrush, alpha = 0.18f + 0.14f * frame.mid, style = Stroke(12f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, silkBrush, alpha = 0.88f, style = Stroke(2.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            drawPath(path, VibeIvory, alpha = 0.45f + 0.4f * frame.treble, style = Stroke(1.1f, cap = StrokeCap.Round))
        } else {
            val echoCol = lerp(colors.glow, colors.secondary, decay)
            drawPath(path, echoCol.copy(alpha = decay * 0.34f), style = Stroke(1.8f, cap = StrokeCap.Round))
        }
    }
}

// ---------------------------------------------------------------------------
// 5. Solar Corona — Vibralizer Corona 3D radial flares around eclipse core
// ---------------------------------------------------------------------------
private fun DrawScope.drawCoronaHalo(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, VibeGold, VibeAmber, lerp(VibeLime, accent, 0.3f))
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val center = Offset(cx, cy)
    val minDim = size.minDimension
    val coreR = minDim * (0.145f + 0.04f * frame.bass + 0.02f * frame.beatPulse)
    val maxFlareR = minDim * 0.46f

    // Warm outer solar glow
    drawCircle(
        Brush.radialGradient(
            listOf(
                colors.primary.copy(alpha = 0.38f + 0.24f * frame.energy),
                colors.secondary.copy(alpha = 0.20f + 0.15f * frame.bass),
                colors.glow.copy(alpha = 0.08f),
                Color.Transparent
            ),
            center,
            maxFlareR * 1.1f
        ),
        maxFlareR * 1.1f,
        center
    )

    // Smooth closed plasma corona envelope
    val rays = 72
    val coronaPath = Path()
    val rayEnds = Array(rays) { Offset.Zero }
    for (i in 0 until rays) {
        val t = i / rays.toFloat()
        val angle = t * 2f * PI.toFloat() - PI.toFloat() * 0.5f
        val band = sampleBand(frame.bands, t, loop = true)
        val prominence = (sin(angle * 5f + frame.phase * 0.65f) * cos(angle * 3f - frame.phase * 0.45f)).absoluteValue
        val flareLen = minDim * (0.06f + 0.18f * band + 0.07f * prominence * (0.4f + frame.energy))
        val r = (coreR + flareLen).coerceAtMost(maxFlareR)
        val pt = Offset(cx + cos(angle) * r, cy + sin(angle) * r)
        rayEnds[i] = pt
        if (i == 0) coronaPath.moveTo(pt.x, pt.y) else coronaPath.lineTo(pt.x, pt.y)
    }
    coronaPath.close()

    drawPath(
        coronaPath,
        Brush.radialGradient(
            listOf(VibeIvory.copy(alpha = 0.52f), colors.primary.copy(alpha = 0.38f), colors.secondary.copy(alpha = 0.16f), Color.Transparent),
            center,
            maxFlareR
        )
    )
    drawPath(coronaPath, colors.primary.copy(alpha = 0.28f), style = Stroke(8f, join = StrokeJoin.Round))
    drawPath(coronaPath, VibeIvory.copy(alpha = 0.72f), style = Stroke(1.8f, join = StrokeJoin.Round))

    // Individual radial corona filaments
    for (i in 0 until rays step 2) {
        val angle = (i / rays.toFloat()) * 2f * PI.toFloat() - PI.toFloat() * 0.5f
        val start = Offset(cx + cos(angle) * (coreR * 1.03f), cy + sin(angle) * (coreR * 1.03f))
        val end = rayEnds[i]
        val col = if (i % 4 == 0) VibeIvory else colors.primary
        drawLine(col.copy(alpha = 0.42f + 0.35f * frame.treble), start, end, strokeWidth = 1.4f, cap = StrokeCap.Round)
    }

    // Nested inner plasma ring + 8 harmonic nodes
    val innerR = coreR * 1.24f
    drawCircle(lerp(colors.glow, colors.primary, 0.5f).copy(alpha = 0.55f), innerR, center, style = Stroke(1.6f))
    for (n in 0 until 8) {
        val a = n * (PI.toFloat() / 4f) + frame.phase * 0.45f
        val nx = cx + cos(a) * innerR
        val ny = cy + sin(a) * innerR
        drawCircle(VibeIvory.copy(alpha = 0.75f + 0.2f * frame.bands[n]), 2.4f + frame.bands[n] * 2f, Offset(nx, ny))
    }

    // Deep obsidian eclipse core with sharp rim
    drawCircle(Color(0xff050609), coreR, center)
    drawCircle(colors.secondary.copy(alpha = 0.55f), coreR, center, style = Stroke(4f))
    drawCircle(VibeIvory.copy(alpha = 0.92f), coreR, center, style = Stroke(1.5f))

    // Orbiting corona sparks
    for (s in 0 until 18) {
        val base = s * 0.349f + frame.time * (0.28f + 0.08f * (s % 3))
        val orbitR = coreR * 1.35f + (s % 5) * minDim * 0.036f
        val sx = cx + cos(base) * orbitR
        val sy = cy + sin(base) * orbitR * 0.86f
        drawCircle(colors.primary.copy(alpha = 0.4f + 0.5f * frame.treble), 1.6f + frame.beatPulse * 1.4f, Offset(sx, sy))
    }
}

// ---------------------------------------------------------------------------
// 6. Crystal Kaleidoscope — 8-fold symmetry faceted petals & mirrored arcs
// ---------------------------------------------------------------------------
private fun DrawScope.drawKaleidoscope(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.35f), VibeCyan, VibeViolet)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val center = Offset(cx, cy)
    val minDim = size.minDimension
    val maxR = minDim * 0.45f

    // Subtle jewel ambient center
    val jewelTint = lerp(colors.secondary, colors.glow, frame.centroid.coerceIn(0f, 1f))
    drawCircle(
        Brush.radialGradient(listOf(jewelTint.copy(alpha = 0.26f), Color.Transparent), center, maxR),
        maxR,
        center
    )

    val folds = 8
    val sectorAngle = (2f * PI.toFloat()) / folds
    val baseRot = frame.phase * 0.16f + frame.centroid * 0.6f

    // 3 crystal layers mirrored inside each of the 8 sectors
    val midCrystal = if (palette == VisualPalette.Auto) VibeMint else colors.primary
    val layerColors = listOf(
        lerp(colors.secondary, colors.primary, frame.centroid),
        lerp(midCrystal, colors.glow, 1f - frame.centroid * 0.5f),
        lerp(colors.primary, VibeIvory, 0.4f)
    )

    for (layer in 0..2) {
        val rInner = maxR * (0.14f + layer * 0.18f)
        val rPeak = maxR * (0.38f + layer * 0.21f + frame.bands[(layer * 2) % 8] * 0.14f + frame.beatPulse * 0.06f)
        val rWing = maxR * (0.26f + layer * 0.18f + frame.mid * 0.10f)
        val wingSpread = sectorAngle * (0.28f + 0.14f * sin(frame.phase * 0.7f + layer))
        val layerCol = layerColors[layer]

        for (fold in 0 until folds) {
            val midAngle = baseRot + fold * sectorAngle + (if (layer % 2 == 1) sectorAngle * 0.5f else 0f)
            val pInner = Offset(cx + cos(midAngle) * rInner, cy + sin(midAngle) * rInner)
            val pPeak = Offset(cx + cos(midAngle) * rPeak, cy + sin(midAngle) * rPeak)
            val pLeft = Offset(cx + cos(midAngle - wingSpread) * rWing, cy + sin(midAngle - wingSpread) * rWing)
            val pRight = Offset(cx + cos(midAngle + wingSpread) * rWing, cy + sin(midAngle + wingSpread) * rWing)

            val crystal = Path().apply {
                moveTo(pInner.x, pInner.y)
                lineTo(pLeft.x, pLeft.y)
                lineTo(pPeak.x, pPeak.y)
                lineTo(pRight.x, pRight.y)
                close()
            }
            drawPath(crystal, layerCol.copy(alpha = 0.12f + 0.10f * frame.energy))
            drawPath(crystal, layerCol.copy(alpha = 0.22f), style = Stroke(5.5f, join = StrokeJoin.Miter))
            drawPath(crystal, layerCol.copy(alpha = 0.85f), style = Stroke(1.6f, join = StrokeJoin.Miter))
            // Mirror facet spine
            drawLine(VibeIvory.copy(alpha = 0.45f), pInner, pPeak, strokeWidth = 1.0f)
        }
    }

    // Inner 8-pointed star mandala core
    val star = Path()
    val starOuter = maxR * (0.18f + 0.08f * frame.bass)
    val starInner = starOuter * 0.42f
    for (v in 0 until 16) {
        val a = -baseRot * 1.4f + v * (PI.toFloat() / 8f)
        val r = if (v % 2 == 0) starOuter else starInner
        val px = cx + cos(a) * r
        val py = cy + sin(a) * r
        if (v == 0) star.moveTo(px, py) else star.lineTo(px, py)
    }
    star.close()
    drawPath(star, VibeIvory.copy(alpha = 0.25f))
    drawPath(star, VibeIvory.copy(alpha = 0.90f), style = Stroke(1.5f))
}

// ---------------------------------------------------------------------------
// 7. Spiral Galaxy — 3-arm logarithmic spiral with nebula dust & starfield
// ---------------------------------------------------------------------------
private fun DrawScope.drawGalaxyDrift(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.35f), VibeCyan, VibeViolet)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val center = Offset(cx, cy)
    val minDim = size.minDimension
    val maxR = minDim * 0.46f
    val tiltY = 0.72f
    val diskAngle = -0.24f
    val cosD = cos(diskAngle)
    val sinD = sin(diskAngle)

    fun projectGalaxy(r: Float, theta: Float): Offset {
        val lx = cos(theta) * r
        val ly = sin(theta) * r * tiltY
        return Offset(cx + lx * cosD - ly * sinD, cy + lx * sinD + ly * cosD)
    }

    // Distant halo glow
    drawCircle(
        Brush.radialGradient(
            listOf(
                VibeIvory.copy(alpha = 0.48f + 0.32f * frame.beatPulse),
                colors.primary.copy(alpha = 0.26f + 0.20f * frame.bass),
                colors.secondary.copy(alpha = 0.14f + 0.12f * frame.mid),
                Color.Transparent
            ),
            center,
            maxR * (0.65f + 0.22f * frame.bass)
        ),
        maxR * (0.65f + 0.22f * frame.bass),
        center
    )

    // 3 logarithmic spiral arms
    val arms = 3
    val steps = 40
    val armColors = listOf(colors.secondary, colors.primary, colors.glow)
    for (arm in 0 until arms) {
        val armOffset = arm * (2f * PI.toFloat() / arms) + frame.phase * 0.20f
        val path = Path()
        for (i in 0..steps) {
            val t = i / steps.toFloat()
            val band = sampleBand(frame.bands, t)
            val r = maxR * (0.04f + t * (0.88f + 0.08f * frame.bass))
            val theta = armOffset + t * 3.15f + band * 0.18f
            val pt = projectGalaxy(r, theta)
            if (i == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
        }
        val armCol = armColors[arm]
        drawPath(path, armCol.copy(alpha = 0.14f + 0.10f * frame.energy), style = Stroke(20f, cap = StrokeCap.Round))
        drawPath(path, armCol.copy(alpha = 0.30f + 0.18f * frame.mid), style = Stroke(8f, cap = StrokeCap.Round))
        drawPath(path, lerp(armCol, VibeIvory, 0.55f).copy(alpha = 0.85f), style = Stroke(2.2f, cap = StrokeCap.Round))
    }

    // 84 starfield particles along arms + halo
    for (s in 0 until 84) {
        val arm = s % arms
        val t = ((s * 0.137f) % 1f).coerceIn(0.06f, 0.98f)
        val scatter = ((s * 0.7548f) % 1f - 0.5f) * (0.48f + t * 0.42f)
        val r = maxR * t * (0.94f + 0.10f * frame.bass)
        val theta = arm * (2f * PI.toFloat() / arms) + frame.phase * 0.20f + t * 3.15f + scatter
        val pt = projectGalaxy(r, theta)
        val twinkle = 0.45f + 0.55f * sin(frame.time * (2.5f + s % 4) + s).absoluteValue
        val starCol = when (s % 4) {
            0 -> VibeIvory
            1 -> colors.secondary
            2 -> colors.primary
            else -> if (palette == VisualPalette.Auto) VibeGold else colors.glow
        }
        val starR = (1.1f + (s % 3) * 0.65f + frame.treble * 1.1f) * (0.6f + 0.4f * twinkle)
        drawCircle(starCol.copy(alpha = (0.35f + 0.6f * twinkle) * (1f - t * 0.25f)), starR, pt)
    }

    // Beat-reactive galactic core flare
    val coreR = minDim * (0.045f + 0.03f * frame.bass + 0.025f * frame.beatPulse)
    drawCircle(VibeIvory.copy(alpha = 0.95f), coreR * 0.55f, center)
    val flareLen = coreR * (2.4f + 1.8f * frame.beatPulse)
    drawLine(VibeIvory.copy(alpha = 0.65f), Offset(cx - flareLen, cy), Offset(cx + flareLen, cy), 1.4f, StrokeCap.Round)
    drawLine(VibeIvory.copy(alpha = 0.50f), Offset(cx, cy - flareLen * 0.65f), Offset(cx, cy + flareLen * 0.65f), 1.2f, StrokeCap.Round)
}

// ---------------------------------------------------------------------------
// 8. Hi-res Spectrogram — scrolling waterfall heatmap + live trace overlay
// ---------------------------------------------------------------------------
private fun DrawScope.drawSpectrogram(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.35f), VibeMint, VibeEmerald)
    val padX = size.width * 0.06f
    val padTop = size.height * 0.09f
    val padBottom = size.height * 0.14f
    val areaW = (size.width - padX * 2f).coerceAtLeast(1f)
    val areaH = (size.height - padTop - padBottom).coerceAtLeast(1f)
    val waterfallH = areaH * 0.72f
    val traceTop = padTop + waterfallH + areaH * 0.05f
    val traceH = areaH * 0.23f

    val rows = frame.historyRows
    val rowCount = 24
    val cols = 32
    val cellW = areaW / cols
    val rowH = waterfallH / rowCount

    // Waterfall heatmap: newest row at bottom (just above live trace), scrolling upward
    for (r in 0 until rowCount) {
        val histIdx = if (rows.isEmpty()) 0 else ((r * (rows.size - 1)) / (rowCount - 1)).coerceIn(0, rows.lastIndex)
        val spectrum = if (rows.isNotEmpty()) rows[histIdx] else frame.bands
        val ageFade = 1f - (r / rowCount.toFloat()) * 0.42f
        val y = padTop + waterfallH - (r + 1) * rowH
        for (c in 0 until cols) {
            val u = (c + 0.5f) / cols
            val valBand = sampleBand(spectrum, u)
            val color = spectrogramColor(valBand, accent, palette).copy(alpha = ageFade)
            drawRect(
                color = color,
                topLeft = Offset(padX + c * cellW, y),
                size = Size((cellW - 0.8f).coerceAtLeast(1f), (rowH - 1.1f).coerceAtLeast(1f))
            )
        }
    }

    // Studio border & subtle frequency grid lines
    drawRect(
        colors.secondary.copy(alpha = 0.22f),
        Offset(padX, padTop),
        Size(areaW, waterfallH),
        style = Stroke(1f)
    )
    for (tick in 1..3) {
        val gx = padX + areaW * (tick / 4f)
        drawLine(colors.secondary.copy(alpha = 0.12f), Offset(gx, padTop), Offset(gx, padTop + waterfallH), 1f)
    }

    // Razor-sharp live frequency trace overlay below waterfall
    val baseY = traceTop + traceH
    val tracePath = Path()
    val fillPath = Path()
    val traceSteps = 48
    for (i in 0..traceSteps) {
        val u = i / traceSteps.toFloat()
        val x = padX + u * areaW
        val v = sampleBand(frame.bands, u).pow(1.08f)
        val y = (baseY - v * traceH).coerceIn(traceTop, baseY)
        if (i == 0) {
            tracePath.moveTo(x, y)
            fillPath.moveTo(x, baseY)
            fillPath.lineTo(x, y)
        } else {
            tracePath.lineTo(x, y)
            fillPath.lineTo(x, y)
        }
    }
    fillPath.lineTo(padX + areaW, baseY)
    fillPath.close()

    drawPath(
        fillPath,
        Brush.verticalGradient(listOf(colors.primary.copy(alpha = 0.34f), colors.glow.copy(alpha = 0.05f)), traceTop, baseY)
    )
    drawPath(tracePath, colors.primary.copy(alpha = 0.24f), style = Stroke(7f, cap = StrokeCap.Round))
    drawPath(tracePath, colors.primary, style = Stroke(2.2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(tracePath, VibeIvory.copy(alpha = 0.8f), style = Stroke(0.9f, cap = StrokeCap.Round))
    drawLine(colors.secondary.copy(alpha = 0.35f), Offset(padX, baseY), Offset(padX + areaW, baseY), 1.2f)
}

// ---------------------------------------------------------------------------
// 9. Synthwave Grid — MilkDrop Horizon Grid + segmented bass sun + sky arcs
// ---------------------------------------------------------------------------
private fun DrawScope.drawLaserGrid(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeMagenta)
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val yHorizon = h * 0.45f
    val minDim = size.minDimension

    // Twilight sky backdrop
    drawRect(
        Brush.verticalGradient(
            listOf(Color(0xff060713), Color(0xff140b29), Color(0xff231036)),
            startY = 0f,
            endY = yHorizon
        ),
        topLeft = Offset.Zero,
        size = Size(w, yHorizon)
    )

    // Harmonic sky horizon arcs behind the sun
    for (layer in 0..1) {
        val arcPath = Path()
        val steps = 40
        val ampScale = minDim * (0.05f + 0.10f * (if (layer == 0) frame.mid else frame.treble))
        val baseSkyY = yHorizon * (0.58f - layer * 0.18f)
        for (i in 0..steps) {
            val u = i / steps.toFloat()
            val x = u * w
            val envelope = sin(u * PI.toFloat()).pow(0.7f)
            val valBand = sampleBand(frame.bands, u)
            val y = (baseSkyY - envelope * (valBand * ampScale + sin(u * 10f + frame.phase * (1.1f + layer * 0.4f)) * ampScale * 0.25f))
                .coerceIn(h * 0.06f, yHorizon - 4f)
            if (i == 0) arcPath.moveTo(x, y) else arcPath.lineTo(x, y)
        }
        val arcCol = if (layer == 0) colors.secondary else colors.primary
        drawPath(arcPath, arcCol.copy(alpha = 0.20f), style = Stroke(7f, cap = StrokeCap.Round))
        drawPath(arcPath, arcCol.copy(alpha = 0.78f), style = Stroke(1.8f, cap = StrokeCap.Round))
    }

    // Pulsing segmented bass sun clipped above horizon
    val sunR = minDim * (0.185f + 0.045f * frame.bass + 0.025f * frame.beatPulse)
    val sunCenter = Offset(cx, yHorizon - sunR * 0.14f)
    val sunStops = if (palette == VisualPalette.Auto) {
        listOf(VibeIvory, VibeGold, Color(0xffff5e7e), VibeViolet)
    } else {
        listOf(VibeIvory, colors.primary, colors.glow, colors.secondary)
    }
    clipRect(0f, 0f, w, yHorizon) {
        drawCircle(
            Brush.radialGradient(listOf(colors.glow.copy(alpha = 0.35f + 0.25f * frame.bass), Color.Transparent), sunCenter, sunR * 1.65f),
            sunR * 1.65f,
            sunCenter
        )
        val sunPath = Path().apply {
            addOval(androidx.compose.ui.geometry.Rect(sunCenter.x - sunR, sunCenter.y - sunR, sunCenter.x + sunR, sunCenter.y + sunR))
        }
        clipPath(sunPath) {
            drawRect(
                Brush.verticalGradient(
                    sunStops,
                    startY = sunCenter.y - sunR,
                    endY = sunCenter.y + sunR
                ),
                Offset(sunCenter.x - sunR, sunCenter.y - sunR),
                Size(sunR * 2f, sunR * 2f)
            )
            // Retro horizontal sun cutouts on lower half
            for (stripe in 0..4) {
                val frac = stripe / 5f
                val sy = sunCenter.y + sunR * (0.10f + frac * 0.82f)
                val thickness = sunR * (0.032f + frac * 0.055f)
                drawRect(Color(0xff190d2c), Offset(sunCenter.x - sunR - 2f, sy), Size(sunR * 2f + 4f, thickness))
            }
        }
    }

    // Perspective floor
    drawRect(
        Brush.verticalGradient(
            listOf(Color(0xff120b24), Color(0xff060812)),
            startY = yHorizon,
            endY = h
        ),
        topLeft = Offset(0f, yHorizon),
        size = Size(w, h - yHorizon)
    )

    // Longitudinal perspective rays fanning from vanishing point
    val rayCount = 12
    for (i in -rayCount / 2..rayCount / 2) {
        val norm = i / (rayCount / 2f)
        val bottomX = cx + norm * w * 1.05f
        val col = if (i % 2 == 0) colors.secondary else colors.glow
        drawLine(
            col.copy(alpha = 0.45f + 0.25f * frame.energy),
            Offset(cx, yHorizon),
            Offset(bottomX, h),
            strokeWidth = 1.6f
        )
    }

    // Advancing horizontal perspective lines
    val travel = (frame.time * 0.52f) % 1f
    val gridRows = 11
    for (r in 0 until gridRows) {
        val frac = ((r / gridRows.toFloat()) + travel / gridRows) % 1f
        val y = yHorizon + (h - yHorizon) * (frac * frac)
        val alpha = (0.18f + frac * 0.72f).coerceIn(0f, 0.92f)
        val rowCol = lerp(colors.glow, colors.secondary, frac)
        drawLine(rowCol.copy(alpha = alpha), Offset(0f, y), Offset(w, y), strokeWidth = 1.1f + frac * 1.4f)
    }

    // Glowing horizon laser line
    drawLine(colors.glow.copy(alpha = 0.32f), Offset(0f, yHorizon), Offset(w, yHorizon), strokeWidth = 10f)
    drawLine(colors.secondary.copy(alpha = 0.90f), Offset(0f, yHorizon), Offset(w, yHorizon), strokeWidth = 2.4f)
    drawLine(VibeIvory.copy(alpha = 0.75f), Offset(0f, yHorizon), Offset(w, yHorizon), strokeWidth = 1.0f)
}

// ---------------------------------------------------------------------------
// 10. Floating Discs 3D — Vibralizer Discs 3D (14 depth-sorted harmonic discs)
// ---------------------------------------------------------------------------
private fun DrawScope.drawFloatingDiscs3D(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.35f), VibeCyan, VibeViolet)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val center = Offset(cx, cy)
    val minDim = size.minDimension

    // Soft orbital depth glow
    drawCircle(
        Brush.radialGradient(
            listOf(
                colors.secondary.copy(alpha = 0.22f + 0.18f * frame.bass),
                colors.glow.copy(alpha = 0.10f + 0.10f * frame.energy),
                Color.Transparent
            ),
            center,
            minDim * 0.60f
        ),
        minDim * 0.60f,
        center
    )

    data class DiscSpec(
        val index: Int,
        val z: Float,
        val persp: Float,
        val px: Float,
        val py: Float,
        val radius: Float,
        val tilt: Float,
        val spinDeg: Float,
        val band: Float
    )

    val discCount = 14
    val discs = ArrayList<DiscSpec>(discCount)
    for (i in 0 until discCount) {
        val seed = (i * 0.6180339887f) % 1f
        val z = (0.80f + 0.50f * sin(frame.time * 0.45f + i * 0.92f) - 0.12f * frame.bass).coerceIn(0.22f, 1.40f)
        val persp = 1f / (0.45f + z * 0.95f)
        val dir = if (i % 2 == 0) 1f else -1f
        val orbitAngle = seed * 2f * PI.toFloat() * 3f + frame.time * (0.28f + 0.13f * (i % 3)) * dir + frame.bass * 0.42f
        val orbitR = minDim * (0.12f + 0.26f * seed) * (1f + 0.24f * frame.bass)
        val worldX = cos(orbitAngle) * orbitR
        val worldY = sin(orbitAngle * 0.85f + i * 0.42f) * orbitR * 0.78f
        val px = cx + worldX * persp
        val py = cy + worldY * persp
        val band = sampleBand(frame.bands, i / (discCount - 1f))
        val radius = minDim * (0.072f + 0.052f * ((i % 4) / 3f)) * persp * (0.86f + 0.46f * band + 0.14f * frame.beatPulse)
        val tilt = 0.40f + 0.48f * cos(frame.time * 0.62f + i * 1.15f).absoluteValue
        val spinDeg = Math.toDegrees((frame.phase * (0.45f + 0.15f * (i % 3)) * dir + i * 0.7f).toDouble()).toFloat()
        discs.add(DiscSpec(i, z, persp, px, py, radius, tilt, spinDeg, band))
    }

    // Painter's algorithm: far -> near
    discs.sortByDescending { it.z }

    for (d in discs) {
        val baseCol = when (d.index % 3) {
            0 -> colors.primary
            1 -> colors.secondary
            else -> colors.glow
        }
        val depthFade = (1.14f - d.z * 0.50f).coerceIn(0.24f, 0.94f)
        val discCol = lerp(baseCol, VibeIvory, (1f - d.z).coerceIn(0f, 1f) * 0.18f)
        val rx = d.radius
        val ry = d.radius * d.tilt
        val ovalTopLeft = Offset(-rx, -ry)
        val ovalSize = Size(rx * 2f, ry * 2f)

        withTransform({
            translate(d.px, d.py)
            rotate(d.spinDeg, Offset.Zero)
        }) {
            // Translucent disc body
            drawOval(
                Brush.radialGradient(
                    listOf(
                        discCol.copy(alpha = depthFade * (0.28f + 0.20f * d.band)),
                        discCol.copy(alpha = depthFade * 0.10f),
                        Color.Transparent
                    ),
                    Offset.Zero,
                    rx * 1.05f
                ),
                ovalTopLeft,
                ovalSize
            )
            // Inner harmonic ring & spinning tick
            drawOval(
                discCol.copy(alpha = depthFade * 0.36f),
                Offset(-rx * 0.56f, -ry * 0.56f),
                Size(rx * 1.12f, ry * 1.12f),
                style = Stroke(1.0f)
            )
            drawLine(
                VibeIvory.copy(alpha = depthFade * 0.42f),
                Offset(rx * 0.56f, 0f),
                Offset(rx * 0.96f, 0f),
                strokeWidth = 1.2f,
                cap = StrokeCap.Round
            )
            // Outer rim glow + crisp rim
            val rimStroke = (1.3f + d.persp * 1.1f).coerceIn(1.1f, 3.4f)
            drawOval(discCol.copy(alpha = depthFade * 0.22f), ovalTopLeft, ovalSize, style = Stroke(rimStroke * 2.8f))
            drawOval(discCol.copy(alpha = depthFade * 0.86f), ovalTopLeft, ovalSize, style = Stroke(rimStroke))
            // Crisp specular rim arc
            drawArc(
                color = VibeIvory.copy(alpha = depthFade * 0.82f),
                startAngle = -142f,
                sweepAngle = 92f,
                useCenter = false,
                topLeft = ovalTopLeft,
                size = ovalSize,
                style = Stroke((rimStroke * 0.65f).coerceAtLeast(1f), cap = StrokeCap.Round)
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 11. Ember Flow — Vibralizer Fire (laminar flame ribbons & drifting sparks)
// ---------------------------------------------------------------------------
private fun DrawScope.drawEmberFlow(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(
        palette,
        defaultPrimary = Color(0xffff9a3c),
        defaultSecondary = Color(0xffff4d4d),
        defaultGlow = Color(0xffffe07d)
    )
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val minDim = size.minDimension

    // Warm hearth bloom rising from bottom center
    val hearthCenter = Offset(cx, h * 0.90f)
    drawCircle(
        Brush.radialGradient(
            listOf(
                colors.glow.copy(alpha = 0.26f + 0.18f * frame.bass),
                colors.secondary.copy(alpha = 0.22f + 0.16f * frame.energy),
                Color.Transparent
            ),
            hearthCenter,
            minDim * (0.58f + 0.16f * frame.bass)
        ),
        minDim * (0.58f + 0.16f * frame.bass),
        hearthCenter
    )

    // 7 silky upward laminar flame ribbons
    val ribbons = 7
    val steps = 36
    for (rIdx in 0 until ribbons) {
        val norm = (rIdx - (ribbons - 1) * 0.5f) / ((ribbons - 1) * 0.5f)
        val band = sampleBand(frame.bands, rIdx / (ribbons - 1f))
        val baseX = cx + norm * w * 0.28f
        val yStart = h * 0.93f
        val yEnd = h * (0.14f + 0.14f * norm.absoluteValue - 0.11f * band - 0.05f * frame.beatPulse).coerceIn(0.06f, 0.42f)

        val path = Path()
        for (s in 0..steps) {
            val t = s / steps.toFloat()
            val y = lerpf(yStart, yEnd, t)
            val converge = lerpf(baseX, cx + norm * w * 0.06f, t * 0.72f)
            val swayAmp = minDim * (0.040f + 0.055f * frame.mid + 0.030f * band) * sin(t * PI.toFloat() * 0.85f)
            val sway = sin(t * 4.4f - frame.phase * (1.20f + 0.14f * (rIdx % 3)) + rIdx * 1.05f) * swayAmp
            val ripple = cos(t * 8.5f - frame.phase * 1.75f + rIdx) * minDim * 0.012f * frame.treble * t
            val x = converge + sway + ripple
            if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }

        val flameBrush = Brush.verticalGradient(
            listOf(
                Color.Transparent,
                colors.glow.copy(alpha = 0.88f),
                colors.primary.copy(alpha = 0.94f),
                colors.secondary.copy(alpha = 0.86f)
            ),
            startY = yEnd,
            endY = yStart
        )
        val glowW = 14f + band * 10f
        drawPath(path, flameBrush, alpha = 0.16f + 0.12f * band, style = Stroke(glowW, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(path, flameBrush, alpha = 0.78f + 0.18f * frame.energy, style = Stroke(3.8f + band * 2.0f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawPath(
            path,
            Brush.verticalGradient(
                listOf(Color.Transparent, VibeIvory.copy(alpha = 0.75f), colors.glow.copy(alpha = 0.65f)),
                startY = yEnd,
                endY = yStart
            ),
            alpha = 0.50f + 0.35f * band,
            style = Stroke(1.3f, cap = StrokeCap.Round)
        )
    }

    // 28 drifting glowing ember sparks
    for (s in 0 until 28) {
        val seed = (s * 0.6180339f) % 1f
        val rise = (seed + frame.time * (0.20f + 0.12f * (s % 4)) * (0.7f + 0.6f * frame.energy)) % 1f
        val ey = lerpf(h * 0.92f, h * 0.08f, rise)
        val spread = ((seed * 2.71828f) % 1f) - 0.5f
        val ex = cx + spread * w * (0.62f - 0.24f * rise) +
            sin(rise * 6.5f - frame.phase * 0.85f + s * 0.9f) * minDim * 0.042f
        val fade = sin(rise * PI.toFloat()).coerceIn(0f, 1f)
        val alpha = (fade * (0.48f + 0.48f * frame.treble)).coerceIn(0.08f, 0.96f)
        val col = when (s % 3) {
            0 -> colors.glow
            1 -> colors.primary
            else -> lerp(colors.glow, VibeIvory, 0.45f)
        }
        val sparkR = (1.4f + (s % 3) * 0.7f + frame.beatPulse * 1.3f) * (0.65f + 0.35f * fade)
        drawCircle(col.copy(alpha = alpha * 0.30f), sparkR * 2.8f, Offset(ex, ey))
        drawCircle(col.copy(alpha = alpha), sparkR, Offset(ex, ey))
        if (frame.treble > 0.25f) {
            drawLine(
                col.copy(alpha = alpha * 0.55f),
                Offset(ex, ey),
                Offset(ex, (ey + sparkR * (2.2f + 2.8f * frame.treble)).coerceAtMost(h * 0.95f)),
                strokeWidth = sparkR * 0.85f,
                cap = StrokeCap.Round
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 12. Prism Bloom — MilkDrop Refraction (faceted crystal & chromatic beams)
// ---------------------------------------------------------------------------
private fun DrawScope.drawPrismBloom(frame: LiveVisualFrame, accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.30f), VibeCyan, VibeMagenta)
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val center = Offset(cx, cy)
    val minDim = size.minDimension
    val maxR = minDim * 0.48f

    val spectrum = if (palette == VisualPalette.Auto) {
        listOf(VibeCyan, VibeMint, VibeLime, VibeGold, Color(0xffff6b9d), VibeViolet)
    } else {
        listOf(
            colors.secondary,
            lerp(colors.secondary, colors.primary, 0.5f),
            colors.primary,
            lerp(colors.primary, colors.glow, 0.5f),
            colors.glow,
            lerp(colors.glow, colors.secondary, 0.5f)
        )
    }

    // Volumetric caustic halos behind crystal
    drawCircle(
        Brush.radialGradient(
            listOf(
                VibeIvory.copy(alpha = 0.22f + 0.18f * frame.beatPulse),
                colors.secondary.copy(alpha = 0.20f + 0.16f * frame.bass),
                colors.glow.copy(alpha = 0.12f + 0.10f * frame.mid),
                Color.Transparent
            ),
            center,
            maxR * (0.98f + 0.14f * frame.bass)
        ),
        maxR * (0.98f + 0.14f * frame.bass),
        center
    )
    for (ring in 0..1) {
        val causticR = maxR * (0.50f + ring * 0.26f + frame.bass * 0.10f + frame.mid * 0.06f)
        val ringCol = if (ring == 0) colors.secondary else colors.primary
        drawCircle(ringCol.copy(alpha = 0.14f + 0.14f * frame.energy), causticR, center, style = Stroke(3.6f - ring))
        drawCircle(VibeIvory.copy(alpha = 0.12f + 0.12f * frame.treble), causticR, center, style = Stroke(0.9f))
    }

    // Rotating chromatic refraction light beams
    val rot = frame.phase * 0.20f - PI.toFloat() * 0.5f
    val beamCount = 12
    val prismR = minDim * (0.14f + 0.036f * frame.bass + 0.020f * frame.beatPulse)
    for (b in 0 until beamCount) {
        val t = b / (beamCount - 1f)
        val angle = rot + b * (2f * PI.toFloat() / beamCount) + sin(frame.phase * 0.4f + b) * 0.06f
        val band = sampleBand(frame.bands, t, loop = true)
        val beamLen = maxR * (0.64f + 0.34f * band + 0.12f * frame.beatPulse)
        val col = spectrum[b % spectrum.size]
        val halfSpread = 0.07f + 0.05f * band
        val startR = prismR * 0.72f
        val tipR = beamLen
        val p0 = Offset(cx + cos(angle - 0.02f) * startR, cy + sin(angle - 0.02f) * startR)
        val p1 = Offset(cx + cos(angle + 0.02f) * startR, cy + sin(angle + 0.02f) * startR)
        val p2 = Offset(cx + cos(angle + halfSpread) * tipR, cy + sin(angle + halfSpread) * tipR)
        val p3 = Offset(cx + cos(angle - halfSpread) * tipR, cy + sin(angle - halfSpread) * tipR)
        val wedge = Path().apply {
            moveTo(p0.x, p0.y)
            lineTo(p1.x, p1.y)
            lineTo(p2.x, p2.y)
            lineTo(p3.x, p3.y)
            close()
        }
        drawPath(
            wedge,
            Brush.radialGradient(
                listOf(col.copy(alpha = 0.40f + 0.28f * band), col.copy(alpha = 0.12f), Color.Transparent),
                center,
                tipR
            )
        )
        drawLine(
            lerp(col, VibeIvory, 0.45f).copy(alpha = 0.58f + 0.35f * band),
            Offset(cx + cos(angle) * prismR * 0.85f, cy + sin(angle) * prismR * 0.85f),
            Offset(cx + cos(angle) * tipR * 0.96f, cy + sin(angle) * tipR * 0.96f),
            strokeWidth = 1.6f + band * 1.2f,
            cap = StrokeCap.Round
        )
    }

    // Crisp faceted 6-sided central crystal prism
    val vertices = Array(6) { v ->
        val a = rot + v * (2f * PI.toFloat() / 6f)
        val r = prismR * (if (v % 2 == 0) 1.04f else 0.88f)
        Offset(cx + cos(a) * r, cy + sin(a) * r)
    }
    val apex = Offset(cx + cos(rot + 0.45f) * prismR * 0.20f, cy + sin(rot + 0.45f) * prismR * 0.20f)
    for (v in 0 until 6) {
        val next = (v + 1) % 6
        val facet = Path().apply {
            moveTo(apex.x, apex.y)
            lineTo(vertices[v].x, vertices[v].y)
            lineTo(vertices[next].x, vertices[next].y)
            close()
        }
        val facetCol = spectrum[v % spectrum.size]
        drawPath(facet, lerp(facetCol, VibeIvory, 0.35f).copy(alpha = 0.16f + 0.14f * ((v % 3) / 2f) + 0.10f * frame.energy))
        drawLine(VibeIvory.copy(alpha = 0.45f), apex, vertices[v], strokeWidth = 1.0f)
    }
    val perimeter = Path().apply {
        moveTo(vertices[0].x, vertices[0].y)
        for (v in 1 until 6) lineTo(vertices[v].x, vertices[v].y)
        close()
    }
    drawPath(perimeter, colors.secondary.copy(alpha = 0.32f), style = Stroke(6.5f, join = StrokeJoin.Miter))
    drawPath(perimeter, VibeIvory.copy(alpha = 0.94f), style = Stroke(1.8f, join = StrokeJoin.Miter))
    drawCircle(VibeIvory.copy(alpha = 0.72f + 0.25f * frame.beatPulse), 2.8f + frame.beatPulse * 2.0f, apex)
}

// ---------------------------------------------------------------------------
// Miniature Preview Swatches for the 2-column Picker
// ---------------------------------------------------------------------------
private fun DrawScope.swatchStargate3D(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeEmerald)
    drawRect(VibeDeepSpace)
    val c = Offset(size.width * 0.5f, size.height * 0.5f)
    drawCircle(Brush.radialGradient(listOf(colors.secondary.copy(alpha = 0.32f), Color.Transparent), c, size.height * 0.6f), size.height * 0.6f, c)
    val radii = floatArrayOf(0.42f, 0.31f, 0.21f, 0.12f)
    for ((i, rf) in radii.withIndex()) {
        val r = size.height * rf
        val col = if (i % 2 == 0) colors.secondary else colors.primary
        val alpha = 0.92f - i * 0.16f
        if (i % 2 == 0) {
            drawPath(buildPolygonPath(c.x, c.y, r, 8, i * 0.2f), col.copy(alpha = alpha), style = Stroke(1.8f))
        } else {
            drawCircle(col.copy(alpha = alpha), r, c, style = Stroke(1.6f))
        }
    }
}

private fun DrawScope.swatchNebulaWarp(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeViolet)
    drawRect(VibeDeepSpace)
    val c = Offset(size.width * 0.5f, size.height * 0.5f)
    val maxR = size.height * 0.44f
    drawCircle(Brush.radialGradient(listOf(VibeIvory.copy(alpha = 0.35f), colors.glow.copy(alpha = 0.22f), Color.Transparent), c, maxR), maxR, c)
    for (arm in 0 until 5) {
        val base = arm * (2f * PI.toFloat() / 5f)
        val path = Path()
        for (i in 0..18) {
            val t = i / 18f
            val r = maxR * (0.1f + t * 0.9f)
            val theta = base + t * 2.5f
            val x = c.x + cos(theta) * r
            val y = c.y + sin(theta) * r
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val col = if (arm % 2 == 0) colors.secondary else colors.primary
        drawPath(path, col.copy(alpha = 0.85f), style = Stroke(1.8f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.swatchFrequencyPeaks(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeMint, VibeEmerald)
    drawRect(VibeObsidian)
    val w = size.width
    val h = size.height
    for (row in 4 downTo 0) {
        val z = row / 4f
        val baseY = lerpf(h * 0.84f, h * 0.34f, z)
        val span = w * lerpf(0.9f, 0.5f, z)
        val startX = (w - span) * 0.5f
        val path = Path()
        val heights = floatArrayOf(0.15f, 0.45f, 0.9f, 0.55f, 0.8f, 0.35f, 0.12f)
        for (i in heights.indices) {
            val x = startX + (i / (heights.size - 1f)) * span
            val y = baseY - heights[i] * h * 0.28f * (1f - z * 0.45f)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val col = lerp(colors.primary, colors.glow, z)
        drawPath(path, col.copy(alpha = 0.95f - z * 0.55f), style = Stroke(2.0f - z * 0.8f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.swatchSilkPhase(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeViolet)
    drawRect(Color(0xff060a0f))
    val cx = size.width * 0.5f
    val cy = size.height * 0.5f
    val rx = size.width * 0.34f
    val ry = size.height * 0.36f
    for (echo in 2 downTo 0) {
        val path = Path()
        for (i in 0..48) {
            val t = (i / 48f) * 2f * PI.toFloat()
            val x = cx + sin(2f * t + echo * 0.22f) * rx
            val y = cy + sin(3f * t + 0.5f + echo * 0.16f) * ry
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        val col = if (echo == 0) lerp(colors.secondary, colors.primary, 0.4f) else colors.glow.copy(alpha = 0.35f)
        drawPath(path, col, style = Stroke(if (echo == 0) 2.2f else 1.2f))
    }
}

private fun DrawScope.swatchCoronaHalo(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, VibeGold, VibeAmber, lerp(VibeLime, accent, 0.3f))
    drawRect(Color(0xff08060a))
    val c = Offset(size.width * 0.5f, size.height * 0.5f)
    val coreR = size.height * 0.16f
    drawCircle(Brush.radialGradient(listOf(colors.primary.copy(alpha = 0.45f), Color.Transparent), c, size.height * 0.48f), size.height * 0.48f, c)
    for (i in 0 until 20) {
        val a = i * (2f * PI.toFloat() / 20f)
        val len = size.height * (0.28f + 0.14f * sin(i * 1.9f).absoluteValue)
        drawLine(
            if (i % 2 == 0) colors.primary else VibeIvory,
            Offset(c.x + cos(a) * coreR, c.y + sin(a) * coreR),
            Offset(c.x + cos(a) * len, c.y + sin(a) * len),
            1.6f,
            StrokeCap.Round
        )
    }
    drawCircle(Color(0xff050609), coreR, c)
    drawCircle(VibeIvory, coreR, c, style = Stroke(1.3f))
}

private fun DrawScope.swatchKaleidoscope(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeViolet)
    drawRect(Color(0xff080710))
    val c = Offset(size.width * 0.5f, size.height * 0.5f)
    val rOuter = size.height * 0.42f
    val rMid = size.height * 0.24f
    for (k in 0 until 8) {
        val a = k * (PI.toFloat() / 4f)
        val p = Path().apply {
            moveTo(c.x, c.y)
            lineTo(c.x + cos(a - 0.2f) * rMid, c.y + sin(a - 0.2f) * rMid)
            lineTo(c.x + cos(a) * rOuter, c.y + sin(a) * rOuter)
            lineTo(c.x + cos(a + 0.2f) * rMid, c.y + sin(a + 0.2f) * rMid)
            close()
        }
        val col = if (k % 2 == 0) colors.secondary else colors.primary
        drawPath(p, col.copy(alpha = 0.22f))
        drawPath(p, col.copy(alpha = 0.88f), style = Stroke(1.4f))
    }
}

private fun DrawScope.swatchGalaxyDrift(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeViolet)
    drawRect(VibeDeepSpace)
    val c = Offset(size.width * 0.5f, size.height * 0.5f)
    val maxR = size.height * 0.44f
    drawCircle(Brush.radialGradient(listOf(VibeIvory.copy(alpha = 0.6f), colors.secondary.copy(alpha = 0.2f), Color.Transparent), c, maxR), maxR, c)
    for (arm in 0 until 3) {
        val offset = arm * (2f * PI.toFloat() / 3f)
        val path = Path()
        for (i in 0..18) {
            val t = i / 18f
            val r = maxR * (0.1f + t * 0.9f)
            val theta = offset + t * 2.8f
            val x = c.x + cos(theta) * r
            val y = c.y + sin(theta) * r * 0.72f
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        val col = if (arm == 0) colors.secondary else colors.primary
        drawPath(path, col.copy(alpha = 0.85f), style = Stroke(2.2f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.swatchSpectrogram(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeMint, VibeEmerald)
    drawRect(VibeObsidian)
    val padX = 10f
    val padY = 8f
    val w = size.width - padX * 2f
    val h = size.height - padY * 2f
    val cols = 12
    val rows = 6
    val cw = w / cols
    val rh = (h * 0.74f) / rows
    for (r in 0 until rows) {
        for (c in 0 until cols) {
            val energy = (0.25f + 0.65f * sin(c * 0.6f + r * 0.5f).absoluteValue).coerceIn(0f, 1f)
            drawRect(
                spectrogramColor(energy, accent, palette),
                Offset(padX + c * cw, padY + r * rh),
                Size((cw - 1f).coerceAtLeast(1f), (rh - 1f).coerceAtLeast(1f))
            )
        }
    }
    val trace = Path()
    val base = size.height - padY
    for (c in 0..cols) {
        val u = c / cols.toFloat()
        val x = padX + u * w
        val y = base - sin(u * PI.toFloat() * 2.2f).absoluteValue * (h * 0.22f)
        if (c == 0) trace.moveTo(x, y) else trace.lineTo(x, y)
    }
    drawPath(trace, colors.primary, style = Stroke(1.8f, cap = StrokeCap.Round))
}

private fun DrawScope.swatchLaserGrid(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeMagenta)
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val yH = h * 0.48f
    drawRect(Brush.verticalGradient(listOf(Color(0xff080614), Color(0xff231036))), Offset.Zero, Size(w, yH))
    drawRect(Color(0xff070813), Offset(0f, yH), Size(w, h - yH))
    val sunR = h * 0.24f
    val sunStops = if (palette == VisualPalette.Auto) {
        listOf(VibeGold, Color(0xffff5e7e), VibeViolet)
    } else {
        listOf(colors.primary, colors.glow, colors.secondary)
    }
    clipRect(0f, 0f, w, yH) {
        drawCircle(
            Brush.verticalGradient(
                sunStops,
                startY = yH - sunR,
                endY = yH
            ),
            sunR,
            Offset(cx, yH)
        )
    }
    for (i in -3..3) {
        drawLine(colors.secondary.copy(alpha = 0.7f), Offset(cx, yH), Offset(cx + i * w * 0.24f, h), 1.2f)
    }
    for (r in 1..3) {
        val f = r / 3f
        val y = yH + (h - yH) * f * f
        drawLine(colors.glow.copy(alpha = 0.7f), Offset(0f, y), Offset(w, y), 1.2f)
    }
    drawLine(colors.secondary, Offset(0f, yH), Offset(w, yH), 1.6f)
}

private fun DrawScope.swatchFloatingDiscs3D(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeViolet)
    drawRect(VibeDeepSpace)
    val w = size.width
    val h = size.height
    val specs = listOf(
        Triple(Offset(w * 0.28f, h * 0.38f), Size(h * 0.34f, h * 0.20f), colors.glow),
        Triple(Offset(w * 0.70f, h * 0.44f), Size(h * 0.38f, h * 0.24f), colors.secondary),
        Triple(Offset(w * 0.50f, h * 0.58f), Size(h * 0.52f, h * 0.32f), colors.primary)
    )
    for ((center, dim, col) in specs) {
        val topLeft = Offset(center.x - dim.width * 0.5f, center.y - dim.height * 0.5f)
        drawOval(col.copy(alpha = 0.20f), topLeft, dim)
        drawOval(col.copy(alpha = 0.86f), topLeft, dim, style = Stroke(1.6f))
        drawArc(VibeIvory.copy(alpha = 0.82f), -145f, 90f, false, topLeft, dim, style = Stroke(1.1f, cap = StrokeCap.Round))
    }
}

private fun DrawScope.swatchEmberFlow(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(
        palette,
        defaultPrimary = Color(0xffff9a3c),
        defaultSecondary = Color(0xffff4d4d),
        defaultGlow = Color(0xffffe07d)
    )
    val w = size.width
    val h = size.height
    drawRect(Color(0xff0c0605))
    drawCircle(
        Brush.radialGradient(listOf(colors.secondary.copy(alpha = 0.38f), Color.Transparent), Offset(w * 0.5f, h * 0.9f), h * 0.65f),
        h * 0.65f,
        Offset(w * 0.5f, h * 0.9f)
    )
    for (r in -2..2) {
        val p = Path()
        val bx = w * 0.5f + r * (w * 0.14f)
        for (i in 0..16) {
            val t = i / 16f
            val y = lerpf(h * 0.90f, h * 0.16f, t)
            val x = lerpf(bx, w * 0.5f + r * w * 0.04f, t) + sin(t * 4.5f + r) * (w * 0.04f)
            if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
        }
        drawPath(
            p,
            Brush.verticalGradient(listOf(colors.glow, colors.primary, colors.secondary)),
            alpha = 0.88f,
            style = Stroke(2.2f, cap = StrokeCap.Round)
        )
    }
    drawCircle(colors.glow, 2f, Offset(w * 0.36f, h * 0.28f))
    drawCircle(VibeIvory, 1.5f, Offset(w * 0.62f, h * 0.22f))
}

private fun DrawScope.swatchPrismBloom(accent: Color, palette: VisualPalette) {
    val colors = resolveVibeColors(palette, lerp(VibeLime, accent, 0.3f), VibeCyan, VibeMagenta)
    val w = size.width
    val h = size.height
    val c = Offset(w * 0.5f, h * 0.5f)
    drawRect(Color(0xff070811))
    val rayCols = if (palette == VisualPalette.Auto) {
        listOf(VibeCyan, VibeMint, VibeLime, VibeGold, Color(0xffff6b9d), VibeViolet)
    } else {
        listOf(colors.secondary, colors.primary, colors.glow, colors.secondary, colors.primary, colors.glow)
    }
    for (i in 0 until 6) {
        val a = i * (2f * PI.toFloat() / 6f) - 0.3f
        drawLine(
            rayCols[i].copy(alpha = 0.85f),
            c,
            Offset(c.x + cos(a) * h * 0.48f, c.y + sin(a) * h * 0.48f),
            strokeWidth = 2.0f,
            cap = StrokeCap.Round
        )
    }
    val prism = buildPolygonPath(c.x, c.y, h * 0.22f, 6, -0.3f)
    drawPath(prism, colors.secondary.copy(alpha = 0.24f))
    drawPath(prism, VibeIvory.copy(alpha = 0.92f), style = Stroke(1.5f))
}
