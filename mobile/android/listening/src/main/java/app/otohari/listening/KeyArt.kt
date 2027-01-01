package app.otohari.listening

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.otohari.core.PlayerTile

/** Paint only the moving cap. DeckButton keeps the full touch target, haptics and semantics. */
@Composable
internal fun ArtKeyFace(tile: PlayerTile, art: String, pressed: Boolean, focused: Boolean,
                        active: Boolean, content: @Composable (Color) -> Unit) {
    val round = art == "chrome" || art == "bakelite"
    val aspect = when {
        round -> Modifier.aspectRatio(1f)
        tile.appearance.buttonOrientation == "horizontal" -> Modifier.aspectRatio(1.75f)
        tile.appearance.buttonOrientation == "vertical" -> Modifier.aspectRatio(.73f)
        else -> Modifier.fillMaxSize()
    }
    val foreground = parseHexColor(tile.appearance.buttonIconColor) ?: when (art) {
        "chrome" -> Color(0xff10141a)
        "bakelite" -> Color(0xffffe0a7)
        "enamel" -> Color(0xfffff6e8)
        "neon" -> Color(0xffadfff8)
        "print" -> Color(0xff211916)
        else -> Color(0xff221738)
    }
    val focus = if (focused) Modifier.border(2.dp, lettering, RoundedCornerShape(if (round) 50 else 12)) else Modifier
    Box(Modifier.fillMaxSize().padding(2.dp), contentAlignment = Alignment.Center) {
        BoxWithConstraints(aspect.then(focus).graphicsLayer {
            if (pressed) {
                scaleX = .96f
                scaleY = .96f
                translationY = minOf(2.dp.toPx(), size.height * .05f)
            }
        }.keyMaterial(art, active), contentAlignment = Alignment.Center) {
            val unit = minOf(maxWidth, maxHeight)
            val inset = unit * if (round) .14f else .10f
            val width = maxWidth - inset * 2f
            val height = maxHeight
            Box(Modifier.fillMaxSize().padding(horizontal = inset, vertical = unit * .09f)
                .padding(bottom = unit * .05f), contentAlignment = Alignment.Center) {
                KeyLegend(tile, width, height, foreground, content)
            }
        }
    }
}

// Cache the light stops and stepped silhouette for each face. Progress ticks should
// not allocate gradients or re-create the pixel outline while a song is playing.
private fun Modifier.keyMaterial(art: String, active: Boolean) = drawWithCache {
    val unit = size.minDimension
    val w = size.width
    val h = size.height
    val draw: DrawScope.() -> Unit = when (art) {
        "chrome", "bakelite" -> {
            val metal = art == "chrome"
            val rim = Brush.verticalGradient(listOf(Color(0xfff5e6c7), Color(0xff674b36), Color(0xff271b19)))
            val face = if (metal) Brush.sweepGradient(listOf(
                Color(0xff999fa4), Color(0xfff5f6f4), Color(0xffa7acb0), Color(0xffe3e0d9),
                Color(0xff93989e), Color(0xfffafafa), Color(0xffadb2b6), Color(0xffe1ded8),
                Color(0xff999fa4)
            )) else Brush.radialGradient(listOf(Color(0xff75422a), Color(0xff482317), Color(0xff261411)),
                center = Offset(w * .38f, h * .22f), radius = unit.coerceAtLeast(1f) * .68f)
            val sheen = Brush.verticalGradient(listOf(Color(0x98ffffff), Color(0x06ffffff), Color(0x48000000)))
            val disc: DrawScope.() -> Unit = {
                drawCircle(Color(0xff100d0e), unit * .5f)
                val at = center.copy(y = h * .474f)
                drawCircle(rim, unit * .47f, at)
                drawCircle(Color(0xff160f0e), unit * .44f, at)
                drawCircle(face, unit * .414f, at)
                if (metal) {
                    for (i in 1..16) drawCircle(Color(0x1c38383e), unit * .024f * i, at, style = Stroke(unit * .005f))
                } else {
                    repeat(48) { i ->
                        rotate(7.5f * i, at) {
                            drawLine(Color(0x8e130806), at.copy(y = unit * .065f), at.copy(y = unit * .127f),
                                unit * .016f, StrokeCap.Round)
                        }
                    }
                    drawCircle(Color(0x780f0603), unit * .34f, at, style = Stroke(unit * .022f))
                }
                drawCircle(sheen, unit * .399f, at, style = Stroke(unit * .024f))
            }
            disc
        }
        "enamel" -> {
            val lacquer = Brush.verticalGradient(
                0f to Color(0xffff6049), .43f to Color(0xffd5232a), .47f to Color(0xffaa1119),
                .86f to Color(0xffdb2726), 1f to Color(0xff75161c))
            val glint = Brush.verticalGradient(listOf(Color(0xaffff0c6), Color.Transparent, Color(0x4cffb7a1)))
            val cap: DrawScope.() -> Unit = {
                drawRoundRect(Color(0xff300c15), cornerRadius = CornerRadius(unit * .24f))
                val top = Offset(unit * .038f, unit * .018f)
                val span = Size(w - unit * .076f, h - unit * .122f)
                drawRoundRect(lacquer, top, span, CornerRadius(unit * .21f))
                drawRoundRect(glint, top, span, CornerRadius(unit * .21f), style = Stroke(unit * .03f))
            }
            cap
        }
        "neon" -> {
            val plate = Brush.linearGradient(listOf(Color(0xff33215d), Color(0xff08192d), Color(0xff291439)))
            val glow: DrawScope.() -> Unit = {
                drawRoundRect(plate, cornerRadius = CornerRadius(unit * .28f))
                val inset = Offset(unit * .086f, unit * .086f)
                val span = Size(w - 2 * inset.x, h - 2 * inset.y)
                val radius = CornerRadius(unit * .20f)
                drawRoundRect(Color(0x2422fff1), inset, span, radius, style = Stroke(unit * .165f))
                drawRoundRect(Color(0x5922fff1), inset, span, radius, style = Stroke(unit * .084f))
                drawRoundRect(Color(0xff94fff8), inset, span, radius, style = Stroke(unit * .032f))
            }
            glow
        }
        "print" -> {
            val stamp: DrawScope.() -> Unit = {
                val black = Color(0xff211916)
                val span = Size(w - unit * .10f, h - unit * .12f)
                val radius = CornerRadius(unit * .085f)
                drawRoundRect(black, Offset(unit * .10f, unit * .12f), span, radius)
                drawRoundRect(black, size = span, cornerRadius = radius)
                drawRoundRect(Color(0xffffcc52), Offset(unit * .045f, unit * .045f),
                    Size(w - unit * .19f, h - unit * .21f), CornerRadius(unit * .05f))
            }
            stamp
        }
        else -> {
            val p = unit / 16f
            fun step(left: Float, top: Float, right: Float, bottom: Float) = Path().apply {
                moveTo(left + p, top)
                lineTo(right - p, top)
                lineTo(right - p, top + p)
                lineTo(right, top + p)
                lineTo(right, bottom - p)
                lineTo(right - p, bottom - p)
                lineTo(right - p, bottom)
                lineTo(left + p, bottom)
                lineTo(left + p, bottom - p)
                lineTo(left, bottom - p)
                lineTo(left, top + p)
                lineTo(left + p, top + p)
                close()
            }
            val base = step(0f, 0f, w, h)
            val bevel = step(p, p, w - p, h - p)
            val light = step(p, p, w - p, h - p * 3)
            val cap = step(2 * p, 2 * p, w - p, h - p * 3)
            val pixel: DrawScope.() -> Unit = {
                drawPath(base, Color(0xff23183e))
                drawPath(bevel, Color(0xff7954ad))
                drawPath(light, Color(0xfff8ebff))
                drawPath(cap, Color(0xffcfaffe))
            }
            pixel
        }
    }
    onDrawBehind {
        if (unit <= 0f) return@onDrawBehind
        draw()
        if (active) {
            val from = Offset(w / 2 - unit * .106f, unit * .16f)
            val to = Offset(w / 2 + unit * .106f, from.y)
            drawLine(Color(0xff221518), from, to, unit * .079f, StrokeCap.Round)
            drawLine(Color(0xffffa437), from, to, unit * .045f, StrokeCap.Round)
        }
    }
}
