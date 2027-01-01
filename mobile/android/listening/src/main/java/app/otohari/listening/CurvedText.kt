package app.otohari.listening

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.TextPaint
import android.text.TextUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFontFamilyResolver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.scale
import app.otohari.core.ArtworkTheme
import app.otohari.core.GridBackground
import app.otohari.core.InfoStyle
import app.otohari.core.PlayerField
import app.otohari.core.PlayerGrid
import app.otohari.core.PlayerTile
import app.otohari.core.TileAlign
import app.otohari.core.Track
import app.otohari.playback.LibraryPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

internal fun parseHexColor(hex: String?): Color? {
    val clean = hex?.removePrefix("#") ?: return null
    if (clean.length != 6) return null
    val rgb = clean.toIntOrNull(16) ?: return null
    return Color(0xff000000.toInt() or rgb)
}

internal fun tileFontWeight(key: String?, fallback: FontWeight): FontWeight = when (key) {
    "regular" -> FontWeight.Normal
    "medium" -> FontWeight.Medium
    "semibold" -> FontWeight.SemiBold
    "bold" -> FontWeight.Bold
    "heavy" -> FontWeight.ExtraBold
    else -> fallback
}

// Keep the same family, metrics and lighting on the song title, a wrapped caption and a vinyl rim.
// Explicit weight and tracking still take precedence over the material's defaults.
internal data class ArtLettering(
    val family: FontFamily, val weight: FontWeight, val spacing: Float,
    val transform: TextGeometricTransform? = null, val shadow: Shadow? = null
)

private fun letteringFor(name: String, ink: Color, dp: Float): ArtLettering? {
    val edge = if (ink.luminance() > .4f) Color.Black else Color.White
    return when (name) {
        "engraved" -> ArtLettering(FontFamily.SansSerif, FontWeight.SemiBold, 1.5f,
            shadow = Shadow(edge.copy(alpha = .83f), Offset(0f, dp), dp * .45f))
        "slab" -> ArtLettering(FontFamily.Serif, FontWeight.Black, -.18f,
            TextGeometricTransform(scaleX = 1.08f), Shadow(edge.copy(alpha = .46f), Offset(dp, dp), 0f))
        "neon" -> ArtLettering(FontFamily.SansSerif, FontWeight.Medium, .8f,
            shadow = Shadow(ink.copy(alpha = .95f), Offset.Zero, dp * 4.5f))
        "poster" -> ArtLettering(anton, FontWeight.Normal, .38f, TextGeometricTransform(skewX = -.14f))
        "typewriter" -> ArtLettering(plexMono, FontWeight.Normal, .28f)
        "pixel" -> ArtLettering(FontFamily.Monospace, FontWeight.Black, 1f,
            TextGeometricTransform(scaleX = 1.2f), Shadow(edge.copy(alpha = .8f), Offset(dp, dp * 1.5f), 0f))
        else -> null
    }
}

private fun nativeTypeface(fontFamily: FontFamily?, fontWeight: FontWeight): Typeface {
    val base = when (fontFamily) {
        FontFamily.Serif -> Typeface.SERIF
        FontFamily.Monospace -> Typeface.MONOSPACE
        else -> Typeface.DEFAULT
    }
    return if (Build.VERSION.SDK_INT >= 28) {
        Typeface.create(base, fontWeight.weight, false)
    } else {
        Typeface.create(base, if (fontWeight.weight >= 600) Typeface.BOLD else Typeface.NORMAL)
    }
}

/**
 * Crisp Jetpack Compose [Canvas] curved/arc text renderer using Android native [Paint] and
 * [Path.addArc] / `drawTextOnPath`, with optional stroke outline, drop shadow, custom font weight,
 * letter spacing, and TalkBack semantics.
 *
 * Positive [curveAngle] draws a top arc curving downward around a circle/vinyl; negative
 * [curveAngle] draws a bottom arc curving upward while keeping text upright left-to-right.
 */
@Composable
internal fun CurvedText(
    text: String,
    color: Color,
    fontSizeSp: Float,
    curveAngle: Float,
    modifier: Modifier = Modifier,
    curveRadius: Float = 1f,
    fontFamily: FontFamily? = null,
    fontWeight: FontWeight = FontWeight.Normal,
    letterSpacingSp: Float = 0f,
    align: TileAlign = TileAlign.Center,
    textShadow: Boolean = false,
    textOutline: Boolean = false,
    verticalAlign: String? = null,
    art: ArtLettering? = null,
    rim: Boolean = false
) {
    val density = LocalDensity.current
    val fontSizePx = with(density) { fontSizeSp.sp.toPx() }
    val strokePx = with(density) { 2.5.dp.toPx() }
    val shadowOffsetPx = with(density) { 1.5.dp.toPx() }
    val resolved = if (art == null) null else LocalFontFamilyResolver.current.resolve(fontFamily, fontWeight).value as? Typeface
    val typeface = resolved ?: remember(fontFamily, fontWeight) { nativeTypeface(fontFamily, fontWeight) }
    val fillPaint = remember { TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG) }
    val strokePaint = remember { TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG) }
    val shadowPaint = remember { TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG) }
    val arcPath = remember { Path() }
    val shadowPath = remember { Path() }
    val arcRect = remember { RectF() }
    val pathMeasure = remember { PathMeasure() }

    val clampedAngle = curveAngle.coerceIn(PlayerTile.MIN_CURVE_ANGLE, PlayerTile.MAX_CURVE_ANGLE)
    val clampedRadius = curveRadius.coerceIn(PlayerTile.MIN_CURVE_RADIUS, PlayerTile.MAX_CURVE_RADIUS)
    val letterSpacingEm = if (fontSizeSp > 0f) (letterSpacingSp / fontSizeSp).coerceIn(-0.2f, 0.8f) else 0f
    val outlineColor = if (color.luminance() > 0.35f) Color(0xcc090e0b) else Color(0xccfffdf5)

    Canvas(
        modifier
            .fillMaxSize()
            .semantics { contentDescription = text }
    ) {
        if (text.isBlank() || size.width <= 1f || size.height <= 1f) return@Canvas

        fillPaint.reset()
        fillPaint.isAntiAlias = true
        fillPaint.isSubpixelText = true
        fillPaint.color = color.toArgb()
        // A short record can be much smaller than the editor's text size. Leave room for
        // descenders and the contrasting stroke on both sides of the outermost baseline.
        fillPaint.textSize = if (rim) min(fontSizePx, size.width * .087f) else fontSizePx
        fillPaint.typeface = typeface
        fillPaint.textScaleX = art?.transform?.scaleX ?: 1f
        fillPaint.textSkewX = art?.transform?.skewX ?: 0f
        fillPaint.letterSpacing = letterSpacingEm
        fillPaint.textAlign = Paint.Align.LEFT

        val absAngle = abs(clampedAngle).coerceAtLeast(1f)
        val halfAngleRad = (absAngle / 2f) * (PI.toFloat() / 180f)
        val baseRadius = max(size.width * 0.44f, min(size.width, size.height) * 0.45f)
        // The rim frame is already sized by the artwork and the radius control.
        val radius = if (rim) size.width * .44f else (baseRadius * clampedRadius).coerceAtLeast(fontSizePx * 1.25f)
        val cx = size.width / 2f
        val topArc = clampedAngle >= 0f
        val cy = if (rim) size.height / 2f else if (topArc) {
            size.height / 2f + radius * (1f + cos(halfAngleRad)) / 2f
        } else {
            size.height / 2f - radius * (1f + cos(halfAngleRad)) / 2f
        }

        arcRect.set(cx - radius, cy - radius, cx + radius, cy + radius)
        arcPath.reset()
        if (topArc) {
            arcPath.addArc(arcRect, -90f - absAngle / 2f, absAngle)
        } else {
            // Sweep counter-clockwise on the bottom half so text reads left-to-right upright.
            arcPath.addArc(arcRect, 90f + absAngle / 2f, -absAngle)
        }

        pathMeasure.setPath(arcPath, false)
        val pathLength = pathMeasure.length
        if (pathLength <= 1f) return@Canvas

        val availableWidth = (pathLength - strokePx * 2f).coerceAtLeast(1f)
        val fitted = TextUtils.ellipsize(text, fillPaint, availableWidth, TextUtils.TruncateAt.END).toString()
        val textWidth = fillPaint.measureText(fitted)
        val hOffset = when (align) {
            TileAlign.Start -> strokePx
            TileAlign.End -> (pathLength - textWidth - strokePx).coerceAtLeast(0f)
            TileAlign.Center -> ((pathLength - textWidth) / 2f).coerceAtLeast(0f)
        }
        val metrics = fillPaint.fontMetrics
        val vOffset = -(metrics.ascent + metrics.descent) / 2f

        if (verticalAlign == "start" || verticalAlign == "end") {
            // Align the occupied part of the arc, not the empty ends of the path.
            // Curves span at most 180°, so the crest and far endpoint bound this run.
            val first = hOffset / radius - halfAngleRad
            val last = first + textWidth / radius
            val near = if (first <= 0f && last >= 0f) 0f else min(abs(first), abs(last))
            val far = max(abs(first), abs(last))
            val crest = radius * cos(near)
            val edge = radius * cos(far)
            val inset = (metrics.descent - metrics.ascent) / 2f + if (textOutline) strokePx / 2f else 0f
            val top = cy + (if (topArc) -crest else edge) - inset
            val bottom = cy + (if (topArc) -edge else crest) + inset + if (textShadow) shadowOffsetPx else 0f
            val room = size.height - (bottom - top)
            // If the arc is too tall, center the overflow instead of clipping just one end.
            val shift = if (room < 0f) room / 2f - top else if (verticalAlign == "start") -top else size.height - bottom
            arcPath.offset(0f, shift)
        }

        drawIntoCanvas { canvas ->
            val native = canvas.nativeCanvas
            if (textShadow) {
                shadowPaint.set(fillPaint)
                shadowPaint.color = Color.Black.copy(alpha = 0.55f).toArgb()
                shadowPath.set(arcPath)
                shadowPath.offset(0f, shadowOffsetPx)
                native.drawTextOnPath(fitted, shadowPath, hOffset, vOffset, shadowPaint)
            }
            if (textOutline) {
                strokePaint.set(fillPaint)
                strokePaint.style = Paint.Style.STROKE
                strokePaint.strokeWidth = strokePx
                strokePaint.strokeJoin = Paint.Join.ROUND
                strokePaint.strokeCap = Paint.Cap.ROUND
                strokePaint.color = outlineColor.toArgb()
                native.drawTextOnPath(fitted, arcPath, hOffset, vOffset, strokePaint)
            }
            art?.shadow?.let {
                fillPaint.setShadowLayer(it.blurRadius.coerceAtLeast(.5f), it.offset.x, it.offset.y, it.color.toArgb())
            }
            native.drawTextOnPath(fitted, arcPath, hOffset, vOffset, fillPaint)
        }
    }
}

// Wrap and reserve lines before rotating, keeping the original right-to-left column order.
private fun Modifier.verticalCaptionLayout(vertical: Boolean): Modifier = if (!vertical) this else
    layout { measurable, bounds ->
        val content = measurable.measure(
            bounds.copy(
                minWidth = bounds.minHeight, maxWidth = bounds.maxHeight,
                minHeight = bounds.minWidth, maxHeight = bounds.maxWidth
            )
        )
        layout(content.height, content.width) {
            val shift = (content.height - content.width) / 2
            content.placeWithLayer(shift, -shift) { rotationZ = 90f }
        }
    }

/** The editor, compact sample and live player share one text layout for plain and styled tiles. */
@Composable
internal fun StyledPlayerCaption(
    tile: PlayerTile,
    text: String,
    television: Boolean,
    modifier: Modifier = Modifier,
    hearth: Boolean = false,
    animateMarquee: Boolean = true
) {
    val rim = tile.rim != null
    val curved = rim || abs(tile.clampedCurveAngle) >= 1f
    val style = tile.infoStyle ?: InfoStyle.Plain
    val isTitle = tile.field == PlayerField.Title
    val base = if (television) (if (isTitle) 27 else 18) else if (isTitle) 18 else 14
    val font = when (tile.appearance.textSize) {
        "large" -> base + 4
        "small" -> base - 2
        else -> base
    }
    val face = if (rim) Color.Transparent else when (style) {
        InfoStyle.Display -> if (tile.appearance.lcdPanel != null) Color.Transparent else Color(0xff0f1919)
        InfoStyle.Label -> Color(0xffece5d3)
        else -> Color.Transparent
    }
    val fg = if (rim) Color(0xfffff9ea) else when (style) {
        InfoStyle.Display -> if (tile.appearance.lcdPanel != null) lettering else Color(0xffaefcde)
        InfoStyle.Label -> Color(0xff262323)
        InfoStyle.Engraved -> lettering
        else -> if (hearth) Color(0xfffff3dc) else if (isTitle) lime else muted
    }
    val art = tile.typeArt?.let { name ->
        val dp = LocalDensity.current.density
        remember(name, fg, dp) { letteringFor(name, fg, dp) }
    }
    val family = art?.family ?: when (style) {
        InfoStyle.Sleeve -> FontFamily.Serif
        InfoStyle.Display, InfoStyle.Label -> FontFamily.Monospace
        else -> null
    }
    val inset = if (face == Color.Transparent) 0.dp else 8.dp
    val vertical = !rim && tile.appearance.textOrientation == "vertical"
    val weight = tileFontWeight(tile.fontWeight, art?.weight ?: if (isTitle) FontWeight.Bold else FontWeight.Normal)
    val spacingSp = tile.clampedLetterSpacing ?: art?.spacing ?: if (style == InfoStyle.Engraved) 1f else 0f

    BoxWithConstraints(
        modifier
            .fillMaxSize()
            .padding(if (rim) 0.dp else 2.dp)
            .background(face, RoundedCornerShape(5.dp))
            .clipToBounds()
            .verticalCaptionLayout(vertical)
            .padding(horizontal = inset),
        contentAlignment = when (tile.appearance.vAlign) {
            "start" -> Alignment.TopCenter
            "end" -> Alignment.BottomCenter
            else -> Alignment.Center
        }
    ) {
        if (curved) {
            CurvedText(
                text = text,
                color = fg,
                fontSizeSp = font.toFloat(),
                curveAngle = if (rim && abs(tile.clampedCurveAngle) < 1f)
                    (if (tile.rim == "above") 120f else -120f) else tile.clampedCurveAngle,
                curveRadius = tile.clampedCurveRadius,
                fontFamily = family,
                fontWeight = weight,
                letterSpacingSp = spacingSp,
                align = if (rim) TileAlign.Center else tile.align,
                textShadow = tile.textShadow == true,
                textOutline = rim || tile.textOutline == true,
                verticalAlign = if (rim) null else tile.appearance.vAlign,
                art = art,
                rim = rim
            )
        } else {
            // A fixed grid cell can be shorter than one accessibility-sized line. Fit
            // just the height, leaving headroom for glyph descenders and pixel rounding.
            // Long titles still wrap, scroll or ellipsize as requested.
            val density = LocalDensity.current
            val room = constraints.maxHeight
            val fit = !television && constraints.hasBoundedHeight && room > 0 &&
                with(density) { max((font + 2).sp.toPx(), font.sp.toPx() * 1.2f) > room }
            val lineHeight = if (fit) with(density) { (room * .93f).toSp() } else (font + 2).sp
            val fontSize = if (fit) with(density) { min(font.sp.toPx(), room * .80f).toSp() } else font.sp
            val useMarquee = tile.marquee == true && animateMarquee
            // The narrow landscape sleeve can fit a medium title by trading a
            // few points of type. Keep marquee, custom lettering and long-title overflow.
            val fitTitle = if (LocalLandscapeDeck.current && isTitle && style == InfoStyle.Sleeve &&
                !useMarquee && art == null && tile.maxLines == 1 && fontSize.value > 15f)
                TextAutoSize.StepBased(minFontSize = 15.sp, maxFontSize = fontSize, stepSize = .5.sp)
            else null
            val textAlign = when (tile.align) {
                TileAlign.Start -> TextAlign.Start
                TileAlign.Center -> TextAlign.Center
                TileAlign.End -> TextAlign.End
            }
            val maxLines = when {
                useMarquee && tile.maxLines <= 1 -> 1
                tile.maxLines == 0 -> Int.MAX_VALUE
                else -> tile.maxLines
            }
            val minLines = if (useMarquee) 1 else if (tile.appearance.reserveLines == true) tile.maxLines.coerceAtLeast(1) else 1
            val shadow = art?.shadow ?: if (tile.textShadow == true) Shadow(Color.Black.copy(alpha = 0.6f), Offset(0f, 2f), 4f) else null
            val textModifier = if (useMarquee) Modifier.fillMaxWidth().basicMarquee() else Modifier.fillMaxWidth()
            val outlineColor = if (fg.luminance() > 0.35f) Color(0xcc090e0b) else Color(0xccfffdf5)
            val strokePx = with(LocalDensity.current) { 3.dp.toPx() }
            val baseStyle = if (art == null) LocalTextStyle.current else
                LocalTextStyle.current.copy(textGeometricTransform = art.transform)
            val fillStyle = baseStyle.copy(shadow = shadow)

            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (tile.textOutline == true) {
                    Text(
                        text = text,
                        modifier = textModifier,
                        color = outlineColor,
                        fontFamily = family,
                        textAlign = textAlign,
                        minLines = minLines,
                        maxLines = maxLines,
                        softWrap = !useMarquee,
                        fontSize = fontSize,
                        autoSize = fitTitle,
                        lineHeight = lineHeight,
                        letterSpacing = spacingSp.sp,
                        fontWeight = weight,
                        overflow = TextOverflow.Ellipsis,
                        style = baseStyle.copy(drawStyle = Stroke(width = strokePx, join = StrokeJoin.Round))
                    )
                }
                Text(
                    text = text,
                    modifier = textModifier,
                    color = fg,
                    fontFamily = family,
                    textAlign = textAlign,
                    minLines = minLines,
                    maxLines = maxLines,
                    softWrap = !useMarquee,
                    fontSize = fontSize,
                    autoSize = fitTitle,
                    lineHeight = lineHeight,
                    letterSpacing = spacingSp.sp,
                    fontWeight = weight,
                    overflow = TextOverflow.Ellipsis,
                    style = fillStyle
                )
            }
        }
    }
}

/** Applies per-tile corner radius, background tint/opacity, and border width when configured. */
internal fun Modifier.tileBoxStyle(tile: PlayerTile): Modifier = composed {
    val hasBox = tile.cornerRadius != null ||
        tile.backgroundTint != null ||
        tile.backgroundOpacity != null ||
        tile.borderDp > 0f
    if (!hasBox) return@composed this
    val radius = (tile.cornerRadius ?: 6).dp
    val shape = RoundedCornerShape(radius)
    val baseTint = parseHexColor(tile.backgroundTint)
    val opacity = tile.backgroundOpacity
    val fill = when {
        baseTint != null -> baseTint.copy(alpha = ((opacity ?: 100) / 100f).coerceIn(0f, 1f))
        opacity != null -> panel.copy(alpha = (opacity / 100f).coerceIn(0f, 1f))
        else -> null
    }
    var result = this.clip(shape)
    if (fill != null) result = result.background(fill, shape)
    if (tile.borderDp > 0f) result = result.border(tile.borderDp.dp, muted.copy(alpha = 0.48f), shape)
    result
}

private class SampledBackdrop(val cover: Bitmap?, val blur: Bitmap, val primary: Color, val secondary: Color, val accent: Color)

@Composable
internal fun GridBackgroundOverlay(
    grid: PlayerGrid,
    library: LibraryPlayer?,
    track: Track?,
    modifier: Modifier = Modifier,
    isEditor: Boolean = false
) {
    if (!grid.hasCustomBackground) return
    val treatment = grid.effectiveBackground
    val blurPct = grid.backdropBlur ?: 50
    val dimPct = grid.backdropDim ?: when (treatment) {
        GridBackground.AlbumBlur, GridBackground.AlbumGradient, GridBackground.Mesh -> 35
        else -> 0
    }
    val blurDp = (blurPct * 0.45f).dp
    val dimAlpha = (dimPct / 100f).coerceIn(0f, 0.92f)

    val albumId = track?.artworkId.orEmpty()
    var sampled by remember(library, albumId) { mutableStateOf<SampledBackdrop?>(null) }
    if (library != null && albumId.isNotBlank() && treatment in listOf(GridBackground.AlbumBlur, GridBackground.AlbumGradient, GridBackground.Mesh)) {
        LaunchedEffect(library, albumId) {
            try {
                val cover = library.currentArtwork(albumId) ?: return@LaunchedEffect
                sampled = withContext(Dispatchers.Default) {
                    val side = ArtworkTheme.SAMPLE
                    val small = cover.scale(side, side)
                    val pixels = IntArray(side * side)
                    small.getPixels(pixels, 0, side, 0, 0, side, side)
                    val theme = ArtworkTheme.sample(pixels)
                    val blurBitmap = if (theme != null) {
                        Bitmap.createBitmap(theme.backdrop, ArtworkTheme.SIDE, ArtworkTheme.SIDE, Bitmap.Config.ARGB_8888)
                    } else {
                        cover.scale(24, 24)
                    }
                    val colors = theme?.colors
                    SampledBackdrop(
                        cover = cover,
                        blur = blurBitmap,
                        primary = colors?.let { rgb(it.canvas) } ?: Color(0xff1e293b),
                        secondary = colors?.let { rgb(it.surface) } ?: Color(0xff311b3f),
                        accent = colors?.let { rgb(it.accent) } ?: Color(0xff499db6)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                sampled = null
            }
        }
    }

    val primary = sampled?.primary ?: if (isEditor) Color(0xff2c2445) else panel
    val secondary = sampled?.secondary ?: if (isEditor) Color(0xff152745) else ink
    val accent = sampled?.accent ?: if (isEditor) Color(0xff499db6) else lime

    Box(modifier.clipToBounds()) {
        when (treatment) {
            GridBackground.OledBlack -> Box(Modifier.fillMaxSize().background(Color.Black))
            GridBackground.AlbumBlur -> {
                val bmp = if (blurPct <= 10) sampled?.cover ?: sampled?.blur else sampled?.blur
                if (bmp != null) {
                    Image(
                        bmp.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize().then(if (blurPct > 0) Modifier.blur(blurDp) else Modifier),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(Brush.linearGradient(listOf(Color(0xffdc9992), Color(0xff1c4153), Color(0xff131937))))
                            .then(if (blurPct > 0) Modifier.blur(blurDp) else Modifier)
                    )
                }
            }
            GridBackground.AlbumGradient -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Brush.linearGradient(listOf(primary, secondary, accent.copy(alpha = 0.55f))))
                        .then(if (blurPct > 0) Modifier.blur((blurPct * 0.2f).dp) else Modifier)
                )
            }
            GridBackground.Mesh -> {
                Canvas(
                    Modifier
                        .fillMaxSize()
                        .background(secondary)
                        .then(if (blurPct > 0) Modifier.blur((blurPct * 0.25f).dp) else Modifier)
                ) {
                    val r = size.maxDimension * 0.72f
                    drawCircle(
                        brush = Brush.radialGradient(listOf(accent.copy(alpha = 0.65f), Color.Transparent), Offset(size.width * 0.2f, size.height * 0.25f), r),
                        radius = r,
                        center = Offset(size.width * 0.2f, size.height * 0.25f)
                    )
                    drawCircle(
                        brush = Brush.radialGradient(listOf(primary.copy(alpha = 0.85f), Color.Transparent), Offset(size.width * 0.85f, size.height * 0.45f), r),
                        radius = r,
                        center = Offset(size.width * 0.85f, size.height * 0.45f)
                    )
                    drawCircle(
                        brush = Brush.radialGradient(listOf(accent.copy(alpha = 0.4f), Color.Transparent), Offset(size.width * 0.35f, size.height * 0.85f), r),
                        radius = r,
                        center = Offset(size.width * 0.35f, size.height * 0.85f)
                    )
                }
            }
            GridBackground.Theme -> Unit
        }
        if (dimAlpha > 0f) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = dimAlpha)))
        }
    }
}
