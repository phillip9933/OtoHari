package app.otohari.listening

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.otohari.core.GridArtwork
import app.otohari.core.PlayerTile

// When finishes are linked, the player's veneer is the plinth. Drawing another
// square of wood inside the artwork tile would interrupt the grain.
internal val LocalClassicWalnut = staticCompositionLocalOf<PlayerTile?> { null }
private val hub = Offset(500f, 500f)
private val joint = Offset(950f, 130f)
private const val vinyl = 440f * .87f
private val brushed = listOf(Color(0xffbfc9c9), Color(0xff667171), Color(0xffe0e9e6),
    Color(0xff798681), Color(0xffbfc9c9))

/** Shared by the preview, the editor and Now Playing. The platter occupies
 * 88% of a centered square, as in the Community builder. Only the cover spins. */
@Composable
internal fun ClassicTurntable(
    modifier: Modifier, layout: GridArtwork, progress: Double, running: Boolean,
    rotation: () -> Float, cover: @Composable (Modifier) -> Unit
) {
    val fraction = if (progress.isFinite()) progress.toFloat().coerceIn(0f, 1f) else 0f
    val arm = animateFloatAsState(16f + fraction * 16.8f,
        tween(450, easing = LinearEasing), label = "Record position")
    val light = actionFill
    Box(modifier, contentAlignment = Alignment.Center) {
        if (LocalClassicWalnut.current?.finishLinked != true) {
            Image(painterResource(R.drawable.walnut_veneer), null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
        }
        Box(Modifier.fillMaxSize(.96f).aspectRatio(1f), contentAlignment = Alignment.Center) {
            Canvas(Modifier.matchParentSize()) {
                scale(size.minDimension / 1000f, pivot = Offset.Zero) { classicPlatter(running) }
            }
            val diameter = vinyl * 2f / 1000f * (if (layout.fullRecord) .96f else .46f)
            cover(Modifier.fillMaxSize(diameter).graphicsLayer { rotationZ = rotation() }.clip(CircleShape))
            Canvas(Modifier.matchParentSize()) {
                scale(size.minDimension / 1000f, pivot = Offset.Zero) {
                    classicVinyl()
                    if (layout.armDesign == "listening-room") roomArm(progress, light) else classicPickup(arm.value)
                }
            }
        }
    }
}

private fun DrawScope.classicPlatter(running: Boolean) {
    val shadow = hub + Offset(0f, 21f)
    drawCircle(Brush.radialGradient(0f to Color(0x90000000), .82f to Color(0x90000000),
        .9f to Color(0x50000000), 1f to Color.Transparent, center = shadow, radius = 501f), 501f, shadow)
    drawCircle(Color(0xff101312), 444f, hub)
    drawCircle(Brush.radialGradient(0f to Color(0xff171a18), .925f to Color(0xff151715),
        1f to Color(0xff313939), center = hub, radius = 440f), 440f, hub)
    // The 150 graduations and the highlights stay still as the sleeve rotates.
    val graduation = Brush.verticalGradient(listOf(Color(0x91a5b2b2), Color(0x006c787d)), 60f, 94f)
    repeat(150) { index ->
        rotate(index * 2.4f, hub) {
            drawLine(graduation, Offset(500f, 60f), Offset(500f, 94f), 3.3f)
        }
    }
    drawCircle(Color(0x40ffffff), 440f, hub, style = Stroke(2f))
    drawCircle(Color(0xff0c0e0d), vinyl + 4f, hub)
    drawCircle(Color(0xff252826), vinyl, hub)
    val lamp = Offset(45f, 945f)
    drawCircle(Color(0xff11171a), 10f, lamp)
    drawCircle(if (running) Color(0xffc4f07a) else Color(0xff626d6b), 7f, lamp)
}

private fun DrawScope.classicVinyl() {
    val centerLabel = vinyl * .46f
    drawCircle(Brush.radialGradient(0f to Color.Transparent, .455f to Color.Transparent,
        .472f to Color(0x85151718), .50f to Color(0x66151718), 1f to Color(0x95151718),
        center = hub, radius = vinyl), vinyl, hub)
    for (r in listOf(.466f, .659f, .843f)) {
        drawCircle(Color(0x62080b09), vinyl * r, hub, style = Stroke(5f))
        drawCircle(Color(0x24c5c8c7), vinyl * r + 4f, hub, style = Stroke(2f))
    }
    val gloss = Brush.sweepGradient(0f to Color.Transparent, .09f to Color(0x26f3f5ef),
        .18f to Color.Transparent, .51f to Color.Transparent, .62f to Color(0x1cf3f5ef),
        .72f to Color.Transparent, 1f to Color.Transparent, center = hub)
    rotate(-74f, hub) {
        drawCircle(gloss, (vinyl + centerLabel) / 2f, hub, style = Stroke(vinyl - centerLabel))
    }
    drawCircle(Color(0xff323536), vinyl - 3f, hub, style = Stroke(5f))
    drawCircle(Color(0x8c070a09), 14f, hub + Offset(0f, 2f))
    drawCircle(Brush.sweepGradient(brushed, hub), 12f, hub)
    drawCircle(Color(0xff444f50), 12f, hub, style = Stroke(2f))
}

private fun DrawScope.classicPickup(angle: Float) {
    drawCircle(Color(0x65000000), 50f, joint + Offset(0f, 7f))
    drawCircle(Color(0xff161b1d), 48f, joint)
    drawCircle(Brush.sweepGradient(brushed, joint), 45f, joint)
    drawCircle(Color(0xff2c3232), 30f, joint)
    translate(joint.x, joint.y) {
        rotate(angle, Offset.Zero) {
            val chrome = Brush.horizontalGradient(listOf(Color(0xff525f65), Color(0xffdae2df),
                Color(0xff849092), Color(0xff30393d)), -8f, 8f)
            drawLine(Color(0x4a000000), Offset(5f, 14f), Offset(5f, 525f), 23f, StrokeCap.Round)
            drawLine(chrome, Offset.Zero, Offset(0f, 524f), 16f, StrokeCap.Round)
            drawRoundRect(Brush.verticalGradient(listOf(Color(0xff606c70), Color(0xffacb8b8),
                Color(0xff40484b), Color(0xff1c2325)), -57f, 23f), Offset(-26f, -57f), Size(52f, 80f), CornerRadius(12f))
            for (i in -3..3) drawLine(Color(0x4c000000), Offset(i * 6f, -55f), Offset(i * 6f, 20f), 2f)
            translate(0f, 527f) {
                rotate(-11f, Offset.Zero) {
                    drawRoundRect(Color(0x69000000), Offset(-21f, -31f), Size(52f, 80f), CornerRadius(9f))
                    drawPath(Path().apply {
                        moveTo(14f, 7f)
                        cubicTo(62f, 1f, 66f, -6f, 64f, -24f)
                    }, Color(0xffb4bfc0), style = Stroke(5f, cap = StrokeCap.Round))
                    drawRoundRect(Color(0xff171e20), Offset(-24f, -38f), Size(48f, 78f), CornerRadius(9f))
                    drawRoundRect(Brush.horizontalGradient(listOf(Color(0xff1d2428), Color(0xff576265),
                        Color(0xff394349), Color(0xff222b31)), -21f, 21f), Offset(-21f, -35f), Size(42f, 72f), CornerRadius(7f))
                    drawRect(Color(0xffda955d), Offset(-9f, 30f), Size(18f, 7f))
                }
            }
        }
    }
}

@Composable
internal fun ClassicVolume(tile: PlayerTile, fraction: Float, caption: String, modifier: Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val sizing = if (tile.appearance.iconMode == "fill") Modifier.fillMaxSize() else Modifier.size(tile.diameter.dp, (tile.diameter + 14).dp)
        BoxWithConstraints(sizing, contentAlignment = Alignment.Center) {
            val label = !tile.knobOnly && maxHeight >= 38.dp && maxWidth >= 32.dp
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Canvas(Modifier.weight(1f).aspectRatio(1f)) {
                    val r = size.minDimension / 2f
                    if (r <= 0f) return@Canvas
                    for (i in 0..20) rotate(-135f + 13.5f * i) {
                        drawLine(Color(0xa2d7caa8), center - Offset(0f, r), center - Offset(0f, r * .83f), r * .035f)
                    }
                    drawCircle(Color(0x8519130f), r * .85f, center + Offset(0f, r * .08f))
                    drawCircle(Brush.sweepGradient(brushed, center), r * .82f)
                    drawCircle(Brush.linearGradient(listOf(Color(0xffbcb9ab), Color(0xff7f7e75), Color(0xff3a3936)),
                        Offset.Zero, Offset(size.width, size.height)), r * .75f)
                    rotate(-135f + 270f * fraction) {
                        drawLine(Color(0xff37312c), center - Offset(0f, r * .67f), center - Offset(0f, r * .41f),
                            r * .13f, StrokeCap.Round)
                    }
                }
                if (label) Text(caption, color = lettering, fontSize = 10.sp, lineHeight = 11.sp, maxLines = 1,
                    fontWeight = FontWeight.Medium)
            }
        }
    }
}

